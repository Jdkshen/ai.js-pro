package com.stardust.autojs.runtime.api;

import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;

import com.stardust.autojs.R;
import com.stardust.autojs.annotation.ScriptInterface;
import com.stardust.autojs.core.floaty.BaseResizableFloatyWindow;
import com.stardust.autojs.core.floaty.RawWindow;
import com.stardust.autojs.core.graphics.ScriptCanvasView;
import com.stardust.autojs.core.looper.MainThreadCallback;
import com.stardust.autojs.core.ui.JsViewHelper;
import com.stardust.autojs.core.ui.inflater.DynamicLayoutInflater;
import com.stardust.autojs.core.ui.inflater.inflaters.Exceptions;
import com.stardust.autojs.overlay.OverlayRegistry;
import com.stardust.autojs.engine.node24.StudioLiveRoot;
import com.stardust.autojs.runtime.ScriptRuntime;
import com.stardust.autojs.runtime.exception.ScriptInterruptedException;
import com.stardust.autojs.util.FloatingPermission;
import com.stardust.enhancedfloaty.FloatyService;
import com.stardust.enhancedfloaty.FloatyWindow;
import com.stardust.util.UiHandler;
import com.stardust.util.ViewUtil;

import java.util.concurrent.CopyOnWriteArraySet;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.Scriptable;

/**
 * Created by Stardust on 2017/12/5.
 */

public class Floaty {

    private DynamicLayoutInflater mLayoutInflater;
    private Context mContext;
    private UiHandler mUiHandler;
    private CopyOnWriteArraySet<JsWindow> mWindows = new CopyOnWriteArraySet<>();
    private ScriptRuntime mRuntime;

    public Floaty(UiHandler uiHandler, UI ui, ScriptRuntime runtime) {
        mUiHandler = uiHandler;
        mRuntime = runtime;
        mContext = new ContextThemeWrapper(mUiHandler.getContext(), R.style.ScriptTheme);
        mLayoutInflater = ui.getLayoutInflater();
    }

    /** PDF §2.14：`floaty.checkPermission()` —— 当前应用是否有悬浮窗权限（不触发请求）。 */
    @ScriptInterface
    public boolean checkPermission() {
        return FloatingPermission.canDrawOverlays(mUiHandler.getContext());
    }

    /** PDF §2.14：`floaty.requestPermission()` —— 跳到系统悬浮窗权限界面（不阻塞、不等待）。 */
    @ScriptInterface
    public void requestPermission() {
        if (mRuntime.getScriptDisplay() != null) {
            if (!FloatingPermission.canDrawOverlays(mUiHandler.getContext()))
                throw new IllegalStateException("请先在 AI.js Pro 中手动授予悬浮窗权限");
            return;
        }
        FloatingPermission.manageDrawOverlays(mUiHandler.getContext());
    }

    @ScriptInterface
    public JsResizableWindow window(BaseResizableFloatyWindow.ViewSupplier supplier) {
        try {
            if (mRuntime.getScriptDisplay() == null) FloatingPermission.waitForPermissionGranted(mContext);
        } catch (InterruptedException e) {
            throw new ScriptInterruptedException();
        }
        JsResizableWindow window = new JsResizableWindow(supplier);
        addWindow(window);
        return window;
    }

    public JsResizableWindow window(View view) {
        try {
            if (mRuntime.getScriptDisplay() == null) FloatingPermission.waitForPermissionGranted(view.getContext());
        } catch (InterruptedException e) {
            throw new ScriptInterruptedException();
        }

        JsResizableWindow window = new JsResizableWindow((context, parent) -> view);
        addWindow(window);
        return window;
    }

    public JsRawWindow rawWindow(RawWindow.RawFloaty floaty) {
        try {
            if (mRuntime.getScriptDisplay() == null) FloatingPermission.waitForPermissionGranted(mContext);
        } catch (InterruptedException e) {
            throw new ScriptInterruptedException();
        }
        JsRawWindow window = new JsRawWindow(floaty);
        addWindow(window);
        return window;
    }

    public JsRawWindow rawWindow(View view) {
        try {
            if (mRuntime.getScriptDisplay() == null) FloatingPermission.waitForPermissionGranted(mContext);
        } catch (InterruptedException e) {
            throw new ScriptInterruptedException();
        }
        JsRawWindow window = new JsRawWindow((context, parent) -> view);
        addWindow(window);
        return window;
    }

    /** Pro's direct runtime API supplies a scope and a JS view factory. */
    public JsRawWindow rawWindow(Scriptable scope, Function factory) {
        return rawWindow((context, parent) -> suppliedView(scope, factory, context, parent));
    }

    public JsResizableWindow window(Scriptable scope, Function factory) {
        return window((context, parent) -> suppliedView(scope, factory, context, parent));
    }

    private View suppliedView(Scriptable scope, Function factory, Context context, ViewGroup parent) {
        Object value = mRuntime.bridges.callFunction(factory, scope, new Object[]{context, parent});
        return (View) org.mozilla.javascript.Context.jsToJava(value, View.class);
    }

    private static void closeCanvases(View view) {
        if (view instanceof ScriptCanvasView) ((ScriptCanvasView) view).closeCanvas();
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) closeCanvases(group.getChildAt(i));
        }
    }

    private void registerOverlay(View view, WindowManager wm, boolean touchable) {
        if (mRuntime.getScriptDisplay() != null && view != null)
            mRuntime.getScriptDisplay().confirm(view.getContext(), view);
        try {
            OverlayRegistry.register(mRuntime.getEngineId(), "", "rhino",
                    OverlayRegistry.Kind.RHINO_FLOATY, view, wm, touchable);
        } catch (Throwable ignored) {
        }
    }

    private void unregisterOverlay(View view) {
        try {
            OverlayRegistry.unregister(view);
        } catch (Throwable ignored) {
        }
    }

    private synchronized void addWindow(JsWindow window) {
        mWindows.add(window);
    }

    public boolean hasOpenWindows() {
        return !mWindows.isEmpty();
    }

    private synchronized boolean removeWindow(JsWindow window) {
        if (!mWindows.remove(window)) return false;
        if (!hasOpenWindows() && mRuntime.loopers != null) {
            mRuntime.loopers.onLastWindowClosed();
        }
        return true;
    }

    /**
     * 让 {@link FloatyService} 创建窗口。
     *
     * <p>经典 {@code "ui";} 模式脚本运行在主线程上，而窗口创建依赖主线程空闲：
     * 先 post 再阻塞等待会自锁（脚本永久卡在 {@code floaty.rawWindow}）。所以主线程上
     * 就地处理：服务已创建 → 直接 addWindow（创建同步完成）；服务尚未创建 → 用宿主
     * Context 就地创建，并把窗口登记给服务做生命周期管理（服务启动时会跳过已创建窗口）。
     */
    private void requestWindowCreation(FloatyWindow window) {
        if (mRuntime.getScriptDisplay() != null) {
            Context visual = mRuntime.getScriptDisplay().overlayContext(mUiHandler.getContext());
            Runnable attach = () -> {
                window.onCreate(visual, (WindowManager) visual.getSystemService(Context.WINDOW_SERVICE));
                FloatyService.registerWindow(window);
            };
            if (Looper.myLooper() == Looper.getMainLooper()) attach.run();
            else mUiHandler.post(attach);
            return;
        }
        Context context = mUiHandler.getContext();
        if (Looper.myLooper() == Looper.getMainLooper()) {
            startFloatyService(context);
            if (FloatyService.isCreated()) {
                FloatyService.addWindow(window);
            } else {
                window.onCreate(context, (WindowManager) context.getSystemService(Context.WINDOW_SERVICE));
                FloatyService.registerWindow(window);
            }
            return;
        }
        mUiHandler.post(() -> {
            startFloatyService(context);
            if (FloatyService.isCreated()) {
                FloatyService.addWindow(window);
            } else {
                // 隔离脚本进程（android:process=":native"）里 FloatyService 还没创建时，
                // 直接在主 looper 上就地建窗，避免脚本线程永久阻塞在 waitForCreation()。
                window.onCreate(context, (WindowManager) context.getSystemService(Context.WINDOW_SERVICE));
                FloatyService.registerWindow(window);
            }
        });
    }

    private static void startFloatyService(Context context) {
        try {
            context.startService(FloatyService.getServiceIntent(context));
        } catch (Throwable ignored) {
            // Android 8+ 后台启动服务可能被拒；窗口创建本身不依赖这里成功。
        }
    }

    public synchronized void closeAll() {
        for (JsWindow window : mWindows) {
            window.close(false);
        }
        if (hasOpenWindows()) {
            mWindows.clear();
            if (mRuntime.loopers != null) mRuntime.loopers.onLastWindowClosed();
        }
    }

    public interface JsWindow {
        void close(boolean removeFromWindows);
    }

    // A script can obtain a child View directly (e.g. ball.root.setBackground).
    // Only marshal views owned by this runtime. The posted work contains no JS,
    // and uses the same close check and queue as setSize / setPosition.
    public boolean postWindowBackground(View view, Drawable background) {
        if (Looper.myLooper() == Looper.getMainLooper() || mWindows.isEmpty()) return false;
        View root = view.getRootView();
        Runnable update = () -> {
            if (view.getRootView() == root && root.getParent() != null) {
                view.setBackground(background);
            }
        };
        for (JsWindow window : mWindows) {
            if (window instanceof JsRawWindow) {
                JsRawWindow raw = (JsRawWindow) window;
                RawWindow owner = raw.mWindow;
                if (owner != null && owner.getWindowView() == root) {
                    raw.runWithWindow(update);
                    return true;
                }
            } else if (window instanceof JsResizableWindow) {
                JsResizableWindow resizable = (JsResizableWindow) window;
                BaseResizableFloatyWindow owner = resizable.mWindow;
                if (owner != null && owner.getWindowView() == root) {
                    resizable.runWithWindow(update);
                    return true;
                }
            }
        }
        return false;
    }

    public class JsRawWindow implements JsWindow {

        private volatile RawWindow mWindow;
        private boolean mExitOnClose;

        public JsRawWindow(RawWindow.RawFloaty floaty) {
            mWindow = new RawWindow(floaty, this::runWithWindow);
            requestWindowCreation(mWindow);
            RuntimeException exception = mWindow.waitForCreation();
            if (exception != Exceptions.NO_EXCEPTION && exception != null) {
                throw exception;
            }
            boolean touchable = (mWindow.getWindowLayoutParams().flags
                    & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) == 0;
            registerOverlay(mWindow.getWindowView(), mWindow.getWindowManager(), touchable);
            StudioLiveRoot.overlay(mWindow.getContentView(), "rhino", mRuntime.getEngineId(), null);
        }

        public View findView(String id) {
            return JsViewHelper.findViewByStringId(mWindow.getContentView(), id);
        }

        public int getX() {
            return mWindow.getWindowBridge().getX();
        }

        public int getY() {
            return mWindow.getWindowBridge().getY();
        }

        public int getWidth() {
            return mWindow.getWindowView().getWidth();
        }

        public int getHeight() {
            return mWindow.getWindowView().getHeight();
        }

        public void setSize(int w, int h) {
            runWithWindow(() -> {
                        mWindow.getWindowBridge().updateMeasure(w, h);
                        ViewUtil.setViewMeasure(mWindow.getWindowView(), w, h);
                    }
            );
        }

        public void setTouchable(boolean touchable) {
            runWithWindow(() -> mWindow.setTouchable(touchable));
        }

        private void runWithWindow(Runnable r) {
            if (mWindow == null)
                return;
            if (Looper.myLooper() == Looper.getMainLooper()) {
                r.run();
                return;
            }
            // Only the posted callback is an Android UI boundary. The in-place main-thread
            // path above must keep exit() throwing so window.close() stops following JS.
            mUiHandler.post(() -> MainThreadCallback.run(() -> {
                if (mWindow == null)
                    return;
                r.run();
            }, failure -> mRuntime.exit(failure)));
        }

        public void setPosition(int x, int y) {
            runWithWindow(() -> mWindow.getWindowBridge().updatePosition(x, y));
        }

        public void exitOnClose() {
            mExitOnClose = true;
        }

        public void requestFocus() {
            runWithWindow(() -> mWindow.requestWindowFocus());
        }

        public void disableFocus() {
            runWithWindow(() -> mWindow.disableWindowFocus());
        }

        public void close() {
            close(true);
        }

        public void close(boolean removeFromWindows) {
            if (removeFromWindows && !removeWindow(this)) {
                return;
            }
            runWithWindow(() -> {
                unregisterOverlay(mWindow.getWindowView());
                closeCanvases(mWindow.getContentView());
                mWindow.close();
                mWindow = null;
                if (mExitOnClose) {
                    mRuntime.exit();
                }
            });
        }

    }

    public class JsResizableWindow implements JsWindow {

        private View mView;
        private volatile BaseResizableFloatyWindow mWindow;
        private boolean mExitOnClose = false;

        public JsResizableWindow(BaseResizableFloatyWindow.ViewSupplier supplier) {
            mWindow = new BaseResizableFloatyWindow(mContext, (context, parent) -> {
                mView = supplier.inflate(context, parent);
                return mView;
            });
            requestWindowCreation(mWindow);
            RuntimeException exception = mWindow.waitForCreation();
            if (exception != Exceptions.NO_EXCEPTION && exception != null) {
                throw exception;
            }
            boolean touchable = (mWindow.getWindowLayoutParams().flags
                    & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) == 0;
            registerOverlay(mWindow.getRootView(), mWindow.getWindowManager(), touchable);
            StudioLiveRoot.overlay(mView, "rhino", mRuntime.getEngineId(), null);
            // The native decoration button is another outer Android callback.
            runWithWindow(() -> mWindow.setOnCloseButtonClickListener(
                    v -> MainThreadCallback.run(this::close, mRuntime::exit)));
            //setSize(mWindow.getWindowBridge().getScreenWidth() / 2, mWindow.getWindowBridge().getScreenHeight() / 2);
        }

        public View findView(String id) {
            return JsViewHelper.findViewByStringId(mView, id);
        }

        public int getX() {
            return mWindow.getWindowBridge().getX();
        }

        public int getY() {
            return mWindow.getWindowBridge().getY();
        }

        public int getWidth() {
            return mWindow.getRootView().getWidth();
        }

        public int getHeight() {
            return mWindow.getRootView().getHeight();
        }

        public void setSize(int w, int h) {
            runWithWindow(() -> {
                        mWindow.getWindowBridge().updateMeasure(w, h);
                        ViewUtil.setViewMeasure(mWindow.getRootView(), w, h);
                    }
            );
        }


        private void runWithWindow(Runnable r) {
            if (mWindow == null)
                return;
            if (Looper.myLooper() == Looper.getMainLooper()) {
                r.run();
                return;
            }
            // Same boundary as JsRawWindow: contain only the posted UI callback's exit().
            mUiHandler.post(() -> MainThreadCallback.run(() -> {
                if (mWindow == null)
                    return;
                r.run();
            }, failure -> mRuntime.exit(failure)));
        }

        public void setPosition(int x, int y) {
            runWithWindow(() -> mWindow.getWindowBridge().updatePosition(x, y));
        }

        public void setAdjustEnabled(boolean enabled) {
            runWithWindow(() -> mWindow.setAdjustEnabled(enabled));
        }

        public boolean isAdjustEnabled() {
            return mWindow.isAdjustEnabled();
        }

        public void exitOnClose() {
            mExitOnClose = true;
        }

        public void requestFocus() {
            runWithWindow(() -> mWindow.requestWindowFocus());
        }

        public void disableFocus() {
            runWithWindow(() -> mWindow.disableWindowFocus());
        }

        public void close() {
            close(true);
        }

        public void close(boolean removeFromWindows) {
            if (removeFromWindows && !removeWindow(this)) {
                return;
            }
            runWithWindow(() -> {
                unregisterOverlay(mWindow.getRootView());
                closeCanvases(mView);
                mWindow.close();
                mWindow = null;
                if (mExitOnClose) {
                    mRuntime.exit();
                }
            });
        }
    }


}
