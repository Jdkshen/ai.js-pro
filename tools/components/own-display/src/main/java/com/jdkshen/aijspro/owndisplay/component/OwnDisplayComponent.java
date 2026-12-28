package com.jdkshen.aijspro.owndisplay.component;

import android.app.Activity;
import android.app.Application;
import android.app.Presentation;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.drawable.ColorDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.view.Display;
import android.view.Window;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.util.function.Consumer;

/**
 * One private display for a fixed, locally drawn verification card.
 * No caller-supplied display ID, intent, output surface, or content is accepted.
 * The factory is inert. All session calls run on the host's main thread.
 */
public final class OwnDisplayComponent implements AutoCloseable {
    private static boolean inUse; // Main thread only. Never cache a host or a session.

    public static String ping() {
        return "own-display/1.0.0";
    }

    public static Object loadDefault(Context host, Context plugin, Object runtime, Object scope) {
        return OwnDisplayComponent.class;
    }

    private static void requireMain() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            throw new IllegalStateException("请在主线程操作自有屏幕");
        }
    }

    public static OwnDisplayComponent start(Context context) {
        requireMain();
        if (!(context instanceof Activity)) throw new IllegalArgumentException("需要宿主 Activity");
        Activity host = (Activity) context;
        if (host.isFinishing() || host.isDestroyed()) {
            throw new IllegalStateException("宿主页面已关闭");
        }
        if (inUse) throw new IllegalStateException("请先关闭当前自有屏幕");
        OwnDisplayComponent session = new OwnDisplayComponent();
        inUse = true;
        try {
            session.open(host);
            return session;
        } catch (RuntimeException problem) {
            session.close();
            throw new IllegalStateException("自有屏幕创建失败：" + problem.getMessage(), problem);
        } catch (Error problem) {
            session.close();
            throw problem;
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final int uid = Process.myUid();
    private int id = -1;
    private int round;
    private Application application;
    private ImageReader reader;
    private HandlerThread encoder;
    private Handler worker;
    private VirtualDisplay virtual;
    private Presentation presentation;
    private OwnDisplayCard card;
    private byte[] preview;
    private IllegalStateException failure;
    private volatile boolean closed;
    private volatile FramePixels.Stamp drawn;

    private OwnDisplayComponent() {}

    private final Application.ActivityLifecycleCallbacks lifecycle =
            new Application.ActivityLifecycleCallbacks() {
        @Override public void onActivityDestroyed(Activity activity) {
            if (presentation != null && presentation.getOwnerActivity() == activity) close();
        }
        @Override public void onActivityCreated(Activity a, Bundle b) {}
        @Override public void onActivityStarted(Activity a) {}
        @Override public void onActivityResumed(Activity a) {}
        @Override public void onActivityPaused(Activity a) {}
        @Override public void onActivityStopped(Activity a) {}
        @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    };

    private final Runnable timeout = new Runnable() {
        @Override public void run() {
            if (!closed && preview == null) fail("未收到当前轮次的屏幕画面", null);
        }
    };

    private void open(Activity host) {
        application = host.getApplication();
        DisplayManager manager = application.getSystemService(DisplayManager.class);
        if (manager == null) throw new IllegalStateException("系统未提供显示服务");
        encoder = new HandlerThread("OwnDisplay-Preview");
        encoder.start();
        worker = new Handler(encoder.getLooper());
        reader = ImageReader.newInstance(FramePixels.WIDTH, FramePixels.HEIGHT,
                PixelFormat.RGBA_8888, 3);
        reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            @Override public void onImageAvailable(ImageReader source) { readFrame(source); }
        }, worker);

        // Private by default. OWN_CONTENT_ONLY also keeps the display blank when
        // its own window isn't present. Its only destination is this ImageReader.
        virtual = manager.createVirtualDisplay("AI.js Pro · 自有屏幕",
                FramePixels.WIDTH, FramePixels.HEIGHT, FramePixels.DPI, reader.getSurface(),
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
                new VirtualDisplay.Callback() {
                    @Override public void onStopped() { fail("自有屏幕已被系统停止", null); }
                }, main);
        Display display = virtual == null ? null : virtual.getDisplay();
        if (display == null || !display.isValid() || display.getDisplayId() == Display.DEFAULT_DISPLAY
                || (display.getFlags() & Display.FLAG_PRIVATE) == 0) {
            throw new IllegalStateException("未取得有效的私有屏幕");
        }
        id = display.getDisplayId();
        presentation = new Presentation(host, display,
                android.R.style.Theme_Material_Light_NoActionBar_Fullscreen);
        presentation.setOwnerActivity(host);
        presentation.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface dialog) {
                fail("验证卡片已停止显示", null);
            }
        });
        Window window = presentation.getWindow();
        if (window == null) throw new IllegalStateException("无法创建验证窗口");
        window.setWindowAnimations(0);
        window.setBackgroundDrawable(new ColorDrawable(0xfff1f5f8));
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        card = new OwnDisplayCard(presentation.getContext(), uid, id,
                new Consumer<FramePixels.Stamp>() {
                    @Override public void accept(FramePixels.Stamp stamp) { drawn = stamp; }
                });
        presentation.setContentView(card);
        presentation.show();
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        if (!presentation.isShowing()) throw new IllegalStateException("验证窗口未能显示");
        application.registerActivityLifecycleCallbacks(lifecycle);
        main.postDelayed(timeout, 8000);
    }

    public int displayId() { requireMain(); return id; }
    public int ownerUid() { requireMain(); return uid; }
    public int step() { requireMain(); return round; }

    public boolean isAlive() {
        requireMain();
        return !closed && presentation != null && presentation.isShowing()
                && presentation.getDisplay().isValid();
    }

    /** Request a new round. Never wait on the UI thread for the compositor. */
    public void advance() {
        requireMain();
        if (failure != null) throw failure;
        if (!isAlive()) throw new IllegalStateException("自有屏幕已关闭");
        if (round == Integer.MAX_VALUE) throw new IllegalStateException("已达到最大轮次");
        preview = null;
        drawn = null;
        card.setRound(++round);
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, 8000);
    }

    /** Returns null while the requested round has no actual frame, or after normal close. */
    public byte[] frame() {
        requireMain();
        if (failure != null) throw failure;
        return preview == null ? null : preview.clone();
    }

    private void readFrame(ImageReader source) {
        if (closed) return;
        try {
            FramePixels.Stamp stamp;
            int[] pixels;
            try (Image image = source.acquireLatestImage()) {
                stamp = drawn;
                if (image == null || closed || stamp == null) return;
                if (image.getWidth() != FramePixels.WIDTH || image.getHeight() != FramePixels.HEIGHT
                        || image.getFormat() != PixelFormat.RGBA_8888) {
                    throw new IllegalStateException("系统返回了不受支持的图像格式");
                }
                Image.Plane plane = image.getPlanes()[0];
                pixels = FramePixels.read(plane.getBuffer(), plane.getRowStride(),
                        plane.getPixelStride(), stamp);
            }
            if (pixels == null || closed || drawn != stamp) return;
            byte[] encoded = encode(pixels);
            main.post(new Runnable() {
                @Override public void run() {
                    // advance() or close() can run while a previous image is encoding.
                    if (!closed && round == stamp.round) {
                        preview = encoded;
                        main.removeCallbacks(timeout);
                    }
                }
            });
        } catch (RuntimeException problem) {
            main.post(new Runnable() {
                @Override public void run() { fail("无法读取自有屏幕画面", problem); }
            });
        }
    }

    private static byte[] encode(int[] pixels) {
        Bitmap bitmap = Bitmap.createBitmap(pixels, FramePixels.WIDTH, FramePixels.HEIGHT,
                Bitmap.Config.ARGB_8888);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    && out.size() > 0 && out.size() < FramePixels.LIMIT) return out.toByteArray();
            out.reset();
            if (bitmap.compress(Bitmap.CompressFormat.JPEG, 86, out)
                    && out.size() > 0 && out.size() < FramePixels.LIMIT) return out.toByteArray();
            throw new IllegalStateException("无法生成小于 250 KB 的预览");
        } finally {
            bitmap.recycle();
        }
    }

    private void fail(String reason, RuntimeException cause) {
        if (closed) return;
        failure = new IllegalStateException(reason, cause);
        close();
    }

    @Override public void close() {
        requireMain();
        if (closed) return;
        closed = true;
        inUse = false;
        preview = null;
        drawn = null;
        main.removeCallbacks(timeout);
        Presentation dialog = presentation;
        presentation = null;
        card = null;
        try {
            if (application != null) application.unregisterActivityLifecycleCallbacks(lifecycle);
            application = null;
            if (dialog != null) {
                dialog.setOnDismissListener(null);
                dialog.dismiss();
            }
        } finally {
            try {
                if (virtual != null) virtual.release();
                virtual = null;
            } finally {
                // Close on the same queue as acquireLatestImage, never under a live Image.
                ImageReader sink = reader;
                reader = null;
                if (sink != null) {
                    sink.setOnImageAvailableListener(null, null);
                    if (worker == null || !worker.post(new Runnable() {
                        @Override public void run() { sink.close(); }
                    })) sink.close();
                }
                if (encoder != null) encoder.quitSafely();
                encoder = null;
                worker = null;
            }
        }
    }
}
