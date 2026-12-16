package com.stardust.autojs.engine.node24;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.view.KeyEvent;
import android.view.WindowInsets;
import android.view.SurfaceControlViewHost;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.Keep;
import androidx.annotation.RequiresApi;

import java.lang.ref.WeakReference;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Script-side endpoint for one Node tab. The Messenger belongs to this attachment,
 * not the Node slot: a late response must never land on a reused slot or a rehost.
 */
@Keep
@RequiresApi(30)
public final class NodeHostedSurface {
    private static final ConcurrentHashMap<String, NodeHostedSurface> live = new ConcurrentHashMap<>();
    private final String ticket;
    private final FrameLayout wrapper;
    private final SnapshotSurfaceView view;
    private final Messenger receiver;
    private final IBinder token;
    private final CountDownLatch first = new CountDownLatch(1);
    private volatile boolean attached;
    private volatile int width;
    private volatile int height;
    private View.OnFocusChangeListener editorListener;
    private boolean editorFocused, editorNotified;

    @SuppressWarnings("deprecation")
    private NodeHostedSurface(FrameLayout area, String ticket) {
        this.ticket = ticket;
        wrapper = new FrameLayout(area.getContext());
        wrapper.setVisibility(View.INVISIBLE);
        view = new SnapshotSurfaceView(area.getContext());
        view.visibilityChanged = this::syncEditor;
        // Keep the embedded input window above the touchable overlay. Otherwise
        // the tab draws correctly but the empty parent consumes all screen taps.
        view.setZOrderOnTop(true);
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        wrapper.addView(view, new FrameLayout.LayoutParams(1, 1));
        area.addView(wrapper, new FrameLayout.LayoutParams(1, 1));
        try {
            token = view.getHostToken();
            if (token == null) throw new IllegalStateException("托管面板尚未连接到窗口");
            receiver = new Messenger(new Receiver(this));
            if (live.putIfAbsent(ticket, this) != null) throw new IllegalStateException("Node 托管已存在");
            wrapper.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) { }
                @Override public void onViewDetachedFromWindow(View v) { retire(); }
            });
        } catch (RuntimeException | Error error) {
            retire();
            area.removeView(wrapper);
            throw error;
        }
    }

    public static NodeHostedSurface open(FrameLayout area, String ticket) {
        if (Looper.myLooper() != Looper.getMainLooper() || !area.isAttachedToWindow()
                || !NodeHostedCommands.valid(ticket)) throw new IllegalStateException("无效的托管面板");
        return new NodeHostedSurface(area, ticket);
    }

    // Called on the existing command channel. No View is read from this thread.
    public static void fillRequest(String ticket, Bundle data) {
        NodeHostedSurface tab = live.get(ticket);
        if (tab == null) throw new IllegalStateException("托管标签已关闭");
        data.putBinder("vhToken", tab.token);
        data.putParcelable("vhClient", tab.receiver);
    }

    private static final class Receiver extends Handler {
        final WeakReference<NodeHostedSurface> tab;
        Receiver(NodeHostedSurface host) {
            super(Looper.getMainLooper());
            tab = new WeakReference<>(host);
        }

        @Override @SuppressWarnings("deprecation")
        public void handleMessage(Message message) {
            Bundle data = message.getData();
            NodeHostedSurface target = tab.get();
            if (data.containsKey("vhEditor")) {
                if (target != null && target == live.get(target.ticket) && target.attached) {
                    target.editorFocused = data.getBoolean("vhEditor");
                    target.syncEditor();
                }
                return;
            }
            SurfaceControlViewHost.SurfacePackage surface = data.getParcelable("vhSurface");
            if (surface == null) return;
            if (target == null || target != live.get(target.ticket) || !target.view.isAttachedToWindow()) {
                surface.release();
                return;
            }
            try {
                int w = data.getInt("vhWidth"), h = data.getInt("vhHeight");
                if (w < 1 || h < 1) throw new IllegalArgumentException("Empty Node surface");
                target.view.setChildSurfacePackage(surface); // SurfaceView owns the package now.
                target.view.backChannel = message.replyTo;
                target.width = w;
                target.height = h;
                target.attached = true;
            } catch (RuntimeException error) {
                surface.release();
                target.attached = false;
                android.util.Log.w("NodeHostedSurface", "Cannot attach Node content", error);
            } finally {
                target.first.countDown();
            }
        }
    }

    public boolean awaitAttached(long ms) throws InterruptedException {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("主线程不能等待托管");
        return first.await(Math.max(0L, ms), TimeUnit.MILLISECONDS) && attached;
    }

    public FrameLayout wrapper() { return wrapper; }
    public SurfaceView content() { return view; }
    public int naturalWidth() { return width; }
    public int naturalHeight() { return height; }

    /** SurfaceView itself is not a text editor. Relay only the focused editor
     * in this attachment, so other tabs can release the shared window focus. */
    public void setEditorListener(View.OnFocusChangeListener listener) {
        if (Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("请在主线程设置 Node 托管输入监听");
        if (editorListener == listener) return;
        if (editorNotified) notifyEditor(false);
        editorListener = listener;
        syncEditor();
    }

    private void syncEditor() {
        boolean wanted = editorFocused && editorListener != null && attached
                && view.isAttachedToWindow() && view.isShown();
        if (wanted != editorNotified) notifyEditor(wanted);
    }

    private void notifyEditor(boolean focused) {
        editorNotified = focused;
        view.acceptBack = focused;
        if (!focused) view.trackingBack = false;
        try {
            if (focused) view.requestFocus();
            editorListener.onFocusChange(view, focused);
        } catch (RuntimeException error) {
            android.util.Log.w("NodeHostedSurface", "Cannot forward editor focus", error);
        }
    }

    /** The child surface belongs to the Node process and is absent from View.draw(Canvas).
     * Supply its natural-size software snapshot for one synchronous draw, keeping the
     * actual tab transform, clipping and stacking. Call again with null in finally. */
    public static void setSnapshot(View view, Bitmap snapshot) {
        if (Looper.myLooper() != Looper.getMainLooper() || !(view instanceof SnapshotSurfaceView))
            throw new IllegalStateException("请在主线程为当前 Node 标签设置截图");
        SnapshotSurfaceView target = (SnapshotSurfaceView) view;
        if (snapshot != null && (snapshot.isRecycled() || !view.isAttachedToWindow()
                || !view.isShown() || view.getWidth() <= 0 || view.getHeight() <= 0))
            throw new IllegalStateException("当前 Node 标签不可见或截图已失效");
        target.snapshot = snapshot;
    }

    private static final class SnapshotSurfaceView extends SurfaceView {
        Bitmap snapshot;
        Runnable visibilityChanged;
        Messenger backChannel;
        boolean acceptBack, trackingBack, imeAtDown;
        boolean wasShown, inputPaused;
        SnapshotSurfaceView(Context context) { super(context); }

        // SurfaceControlViewHost forwards Back to the outer ViewRoot. Only
        // this side has real IME insets. The editor token lives in Node.
        private boolean forwardBack(KeyEvent event) {
            if (event.getKeyCode() != KeyEvent.KEYCODE_BACK || !acceptBack
                    || backChannel == null || !isShown() || !isFocused()) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    WindowInsets insets = getRootWindowInsets();
                    imeAtDown = insets != null && insets.isVisible(WindowInsets.Type.ime());
                    trackingBack = true;
                }
                return trackingBack;
            }
            if (event.getAction() != KeyEvent.ACTION_UP || !trackingBack) return false;
            trackingBack = false;
            if (!event.isCanceled()) {
                Message back = Message.obtain();
                back.what = NodeHostedWindow.BACK;
                back.arg1 = imeAtDown ? 1 : 0;
                try {
                    backChannel.send(back);
                    // Windowless child roots cannot control IME insets on every release.
                    if (imeAtDown && getWindowInsetsController() != null)
                        getWindowInsetsController().hide(WindowInsets.Type.ime());
                } catch (RemoteException disconnected) {
                    backChannel = null;
                }
            }
            return true;
        }

        @Override public boolean dispatchKeyEventPreIme(KeyEvent event) {
            return forwardBack(event) || super.dispatchKeyEventPreIme(event);
        }

        @Override public boolean dispatchKeyEvent(KeyEvent event) {
            return forwardBack(event) || super.dispatchKeyEvent(event);
        }

        @Override public void onVisibilityAggregated(boolean visible) {
            super.onVisibilityAggregated(visible);
            // A new wrapper starts INVISIBLE. Only suspend a surface after
            // it has actually been shown, never during initial attachment.
            if (visible != wasShown && backChannel != null && (!visible || inputPaused)) {
                Message change = Message.obtain();
                change.what = NodeHostedWindow.INPUT_VISIBILITY;
                change.arg1 = visible ? 1 : 0;
                try {
                    backChannel.send(change);
                    inputPaused = !visible;
                } catch (RemoteException disconnected) {
                    backChannel = null;
                }
            }
            wasShown = visible;
            if (visibilityChanged != null) visibilityChanged.run();
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            if (snapshot != null && !canvas.isHardwareAccelerated()) {
                canvas.drawBitmap(snapshot, null, new Rect(0, 0, getWidth(), getHeight()),
                        new Paint(Paint.FILTER_BITMAP_FLAG));
            } else {
                super.dispatchDraw(canvas);
            }
        }
    }

    private void retire() {
        live.remove(ticket, this);
        attached = false;
        editorFocused = false;
        view.visibilityChanged = null;
        view.backChannel = null;
        syncEditor();
        editorListener = null;
        first.countDown();
    }

    public void dispose() {
        retire();
        if (wrapper.getParent() instanceof ViewGroup) ((ViewGroup) wrapper.getParent()).removeView(wrapper);
    }
}
