package com.stardust.autojs.runtime.api;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Keep;

import com.stardust.app.GlobalAppContext;
import com.stardust.autojs.engine.ScriptUiTasks;
import com.stardust.autojs.overlay.OverlayRegistry;
import com.stardust.autojs.util.FloatingPermission;
import com.stardust.enhancedfloaty.util.WindowTypeCompat;

import org.opencv.android.Utils;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.io.Closeable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** One per execution. Constructing a Closeable registers it with all three engines. */
@Keep
public final class OpenCvWindowJs implements Closeable {
    private final Context context = GlobalAppContext.get();
    private final WindowManager manager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final int engineId;
    private final String engine;
    // Window state and input are confined to the main thread.
    private final Map<String, Panel> panels = new LinkedHashMap<>();
    private PendingKey pending;
    private volatile boolean closed;

    public OpenCvWindowJs(int engineId, String engine) {
        this.engineId = engineId;
        this.engine = engine;
    }

    private void ui(Runnable action) {
        // Propagate the actual operation error across the bounded UI handoff.
        RuntimeException[] failure = new RuntimeException[1];
        ScriptUiTasks.runAndWait(() -> {
            try {
                if (closed) throw new IllegalStateException("OpenCV 窗口会话已结束");
                action.run();
            } catch (RuntimeException error) {
                failure[0] = error;
            }
        }, 2000);
        if (failure[0] != null) throw failure[0];
    }

    private int dp(int value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    private void checkPermission() {
        if (!FloatingPermission.canDrawOverlays(context)) {
            throw new SecurityException("OpenCV imshow 缺少悬浮窗权限，请手动允许后重试");
        }
    }

    public void show(String name, Mat input) {
        checkPermission();
        // Finish the copy before returning, so callers can mutate/release the Mat.
        Bitmap frame = snapshot(input);
        ui(() -> {
            Panel panel = panels.get(name);
            if (panel != null) {
                panel.update(frame);
                return;
            }
            checkPermission();
            Panel next = new Panel(name, frame);
            manager.addView(next, next.params);
            panels.put(name, next);
            try {
                OverlayRegistry.register(engineId, "opencv", engine, OverlayRegistry.Kind.OTHER, next, manager, true);
            } catch (RuntimeException error) {
                next.remove();
                throw error;
            }
        });
    }

    private Bitmap snapshot(Mat input) {
        if (input == null || input.empty() || input.dims() != 2 ||
                (input.channels() != 1 && input.channels() != 3 && input.channels() != 4)) {
            throw new IllegalArgumentException("imshow 需要非空二维灰度、BGR 或 BGRA 图像");
        }
        double scale = 1, bias = 0;
        switch (input.depth()) {
            case CvType.CV_8U: break;
            case CvType.CV_8S: bias = 128; break;
            case CvType.CV_16U: scale = 1.0 / 256; break;
            case CvType.CV_16S: scale = 1.0 / 256; bias = 128; break;
            case CvType.CV_32F:
            case CvType.CV_64F: scale = 255; break;
            default: throw new IllegalArgumentException("imshow 不支持此深度，请先 convertTo(CV_8U)");
        }
        DisplayMetrics screen = context.getResources().getDisplayMetrics();
        double ratio = Math.min(1, Math.min(screen.widthPixels * .9 / input.cols(),
                screen.heightPixels * .7 / input.rows()));
        Mat resized = new Mat(), bytes = new Mat(), rgba = new Mat();
        try {
            Mat src = input;
            if (ratio < 1) {
                Size size = new Size(Math.max(1, Math.round(input.cols() * ratio)),
                        Math.max(1, Math.round(input.rows() * ratio)));
                Imgproc.resize(input, resized, size, 0, 0, Imgproc.INTER_AREA);
                src = resized;
            }
            if (src.depth() != CvType.CV_8U) {
                src.convertTo(bytes, CvType.CV_8U, scale, bias);
                src = bytes;
            }
            if (src.channels() != 1) {
                Imgproc.cvtColor(src, rgba, src.channels() == 3 ? Imgproc.COLOR_BGR2RGBA : Imgproc.COLOR_BGRA2RGBA);
                src = rgba;
            }
            Bitmap frame = Bitmap.createBitmap(src.cols(), src.rows(), Bitmap.Config.ARGB_8888);
            Utils.matToBitmap(src, frame, true);
            return frame;
        } finally {
            rgba.release();
            bytes.release();
            resized.release();
        }
    }

    public void move(String name, int x, int y) {
        ui(() -> {
            Panel panel = panels.get(name);
            if (panel == null) throw new IllegalArgumentException("OpenCV 窗口不存在：" + name);
            panel.params.x = x;
            panel.params.y = y;
            manager.updateViewLayout(panel, panel.params);
        });
    }

    public void destroy(String name) {
        ui(() -> {
            Panel panel = panels.get(name);
            if (panel != null) panel.remove();
        });
    }

    public void destroyAll() {
        ui(this::clear);
    }

    private void clear() {
        finishKey(-1);
        for (Panel panel : new ArrayList<>(panels.values())) panel.remove();
    }

    @Override public void close() {
        closed = true;
        // Engine teardown can run on an interrupted thread. Never drop cleanup.
        if (Looper.myLooper() == Looper.getMainLooper()) clear();
        else main.post(this::clear);
    }

    private static void requireWorker() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("OpenCV 等待按键不能阻塞 Android 主线程，请在脚本工作线程调用");
        }
    }

    public void showAndWait(String name, Mat input) throws InterruptedException {
        requireWorker();
        show(name, input);
        readKey(0);
    }

    private static final class PendingKey {
        final CountDownLatch done = new CountDownLatch(1);
        int code = -1;
    }

    private void finishKey(int code) {
        if (pending == null) return;
        PendingKey key = pending;
        pending = null;
        key.code = code;
        key.done.countDown();
        for (Panel panel : panels.values()) panel.keyboard(false);
    }

    /** Wait on the script thread only. A tap maps to Enter, the close button to Escape. */
    public int readKey(int delay) throws InterruptedException {
        requireWorker();
        PendingKey key = new PendingKey();
        ui(() -> {
            if (pending != null) throw new IllegalStateException("OpenCV 已有等待中的按键请求");
            if (panels.isEmpty()) {
                key.done.countDown();
                return;
            }
            Panel last = null;
            for (Panel panel : panels.values()) last = panel;
            last.keyboard(true);
            pending = key;
        });
        try {
            if (delay <= 0) key.done.await();
            else if (!key.done.await(delay, TimeUnit.MILLISECONDS)) return -1;
            return key.code;
        } finally {
            // Serialised with the next readKey; never remove a later waiter's focus.
            main.post(() -> { if (pending == key) finishKey(-1); });
        }
    }

    private final class Panel extends LinearLayout {
        final String name;
        final ImageView image;
        final WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowTypeCompat.getWindowType(), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE |
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT);

        Panel(String name, Bitmap frame) {
            super(OpenCvWindowJs.this.context);
            this.name = name;
            params.gravity = Gravity.TOP | Gravity.LEFT;
            params.setTitle("OpenCV · " + name);
            params.x = params.y = dp(16 + 20 * (panels.size() % 5));
            setOrientation(VERTICAL);
            setFocusableInTouchMode(true);
            setBackgroundColor(Color.rgb(26, 29, 34));
            LinearLayout bar = new LinearLayout(context);
            TextView label = new TextView(context);
            label.setText(name);
            label.setSingleLine();
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setTextColor(Color.WHITE);
            label.setGravity(Gravity.CENTER_VERTICAL);
            label.setPadding(dp(10), 0, 0, 0);
            bar.addView(label, new LinearLayout.LayoutParams(0, dp(40), 1));
            TextView close = new TextView(context);
            close.setText("×");
            close.setTextSize(22);
            close.setTextColor(Color.WHITE);
            close.setGravity(Gravity.CENTER);
            close.setContentDescription("关闭 OpenCV 窗口");
            close.setOnClickListener(v -> { finishKey(27); remove(); });
            bar.addView(close, dp(40), dp(40));
            addView(bar, LayoutParams.MATCH_PARENT, dp(40));
            image = new ImageView(context);
            image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            image.setContentDescription("轻触图像发送回车");
            image.setOnClickListener(v -> finishKey(13));
            addView(image);
            update(frame);
        }

        void update(Bitmap frame) {
            // The render thread may still reference the previous frame.
            image.setImageBitmap(frame);
            image.setLayoutParams(new LayoutParams(Math.max(dp(144), frame.getWidth()),
                    Math.max(dp(40), frame.getHeight())));
        }

        void keyboard(boolean enabled) {
            int flag = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            if (enabled == ((params.flags & flag) == 0)) return;
            if (enabled) params.flags &= ~flag;
            else params.flags |= flag;
            manager.updateViewLayout(this, params);
            if (enabled) requestFocus();
        }

        @Override public boolean dispatchKeyEvent(KeyEvent event) {
            if (pending != null && event.getAction() == KeyEvent.ACTION_DOWN) {
                int code = event.getUnicodeChar();
                switch (event.getKeyCode()) {
                    case KeyEvent.KEYCODE_ESCAPE:
                    case KeyEvent.KEYCODE_BACK: code = 27; break;
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_NUMPAD_ENTER: code = 13; break;
                    case KeyEvent.KEYCODE_VOLUME_UP:
                    case KeyEvent.KEYCODE_VOLUME_DOWN: return super.dispatchKeyEvent(event);
                    default: if (code == 0) code = 0x10000 | event.getKeyCode();
                }
                finishKey(code);
                return true;
            }
            return super.dispatchKeyEvent(event);
        }

        void remove() {
            if (getParent() != null) manager.removeViewImmediate(this);
            forget();
        }

        @Override protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            forget();
        }

        void forget() {
            if (panels.get(name) != this) return;
            panels.remove(name);
            image.setImageDrawable(null);
            OverlayRegistry.unregister(this);
            if (panels.isEmpty()) finishKey(-1);
        }
    }
}
