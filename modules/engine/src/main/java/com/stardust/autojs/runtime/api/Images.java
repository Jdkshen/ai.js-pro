package com.stardust.autojs.runtime.api;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.media.Image;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.app.KeyguardManager;

import androidx.annotation.RequiresApi;

import android.util.Base64;
import android.view.Gravity;

import com.stardust.autojs.annotation.ScriptInterface;
import com.stardust.autojs.annotation.ScriptVariable;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import com.stardust.autojs.core.image.ColorFinder;
import com.stardust.autojs.core.image.ImageMetrics;
import com.stardust.autojs.core.image.FeatureMatcher;
import com.stardust.autojs.core.image.ImageFeatures;
import com.stardust.autojs.core.image.SiftMatcher;
import com.stardust.autojs.core.image.ImageWrapper;
import com.stardust.autojs.core.image.ObjectFrame;
import com.stardust.autojs.core.image.TemplateMatching;
import com.stardust.autojs.core.image.capture.ScreenCaptureFrameLease;
import com.stardust.autojs.core.image.capture.ScreenCaptureRequester;
import com.stardust.autojs.core.image.capture.ScreenCapturer;
import com.stardust.autojs.core.image.capture.AccessibilityScreenCapturer;
import com.stardust.autojs.core.image.capture.AutoCapturePermissionActivity;
import com.stardust.autojs.core.image.capture.AutoCapturePolicy;
import com.stardust.autojs.core.image.capture.ScreenRecordingMonitor;
import com.stardust.autojs.core.image.capture.SelectImageRequests;
import com.stardust.autojs.core.eventloop.EventEmitter;
import com.stardust.autojs.core.looper.Timer;
import com.stardust.autojs.core.opencv.Mat;
import com.stardust.autojs.core.opencv.OpenCVHelper;
import com.stardust.autojs.core.ui.inflater.util.Drawables;
import com.stardust.autojs.core.util.ScriptPromiseAdapter;
import com.stardust.autojs.runtime.ScriptRuntime;
import com.stardust.autojs.runtime.api.remote.RemoteAutomationBridge;
import com.stardust.autojs.runtime.exception.ScriptException;
import com.stardust.concurrent.VolatileDispose;
import com.stardust.pio.UncheckedIOException;
import com.stardust.util.ScreenMetrics;

import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.imgproc.Imgproc;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import com.stardust.autojs.core.image.capture.SharedCaptureRegistry;

/**
 * Created by Stardust on 2017/5/20.
 */
@RequiresApi(api = Build.VERSION_CODES.KITKAT)
public class Images {

    private ScriptRuntime mScriptRuntime;
    private ScreenCaptureRequester mScreenCaptureRequester;
    private ScreenCapturer mScreenCapturer;
    private static final SharedCaptureRegistry<SharedCaptureBackend> SHARED_CAPTURES = new SharedCaptureRegistry<>();
    private SharedCaptureRegistry<SharedCaptureBackend>.Lease mSharedCapture;
    private boolean mAccessibilityCapture;
    private AutoCapturePolicy mAutoCapturePolicy;
    private ScreenRecordingMonitor mRecordingMonitor;
    private final Handler mCaptureMainHandler = new Handler(Looper.getMainLooper());
    private volatile int mCaptureGeneration;
    private int mAutoOrientation;
    private long mNextRecordingCheck;
    private Intent mPendingProjectionConsent;
    private Looper mAutoCaptureLooper;
    /** `images.setImageCaptureCallback(fn)` 注册的 JS 回调（async 截图流）。 */
    private Object mImageCaptureCallback;
    /** QuickJS 引擎用的原始帧监听（不经 JS 回调；消费方负责 recycle）。 */
    private RawImageCaptureListener mRawCaptureListener;
    private ScreenCapturer.ScreenCaptureListener mAsyncCaptureListener;

    /** QuickJS 等无 JS 回调能力的引擎：直接接收 ImageWrapper（所有权交给回调）。 */
    public interface RawImageCaptureListener {
        void onCaptureAvailable(ImageWrapper image);
    }
    private Context mContext;
    private ScreenCaptureFrameLease<Image> mPreCapture;
    private ImageWrapper mPreCaptureImage;

    /** Each streamed image belongs to the caller, independent of mPreCaptureImage. */
    public com.stardust.autojs.execution.ScriptFrameStream openFrameStream(int displayId) {
        com.stardust.autojs.execution.ScriptFrameStream stream =
                new com.stardust.autojs.execution.ScriptFrameStream(mContext, mScriptRuntime.getScriptDisplay(), displayId);
        mScriptRuntime.addCleanable(stream);
        return stream;
    }

    public void closeFrameStream(com.stardust.autojs.execution.ScriptFrameStream stream) {
        stream.close();
        mScriptRuntime.removeCleanable(stream);
    }
    private ScreenMetrics mScreenMetrics;
    private volatile boolean mOpenCvInitialized = false;

    /** PDF §2.18.2：$images.getScreenCaptureOptions() 要报告当初申请的截图方向。 */
    private volatile int mScreenCaptureOrientation = ScreenCapturer.ORIENTATION_AUTO;

    @ScriptVariable
    public final ColorFinder colorFinder;

    public Images(Context context, ScriptRuntime scriptRuntime, ScreenCaptureRequester screenCaptureRequester) {
        mScriptRuntime = scriptRuntime;
        mScreenCaptureRequester = screenCaptureRequester;
        mContext = context;
        mScreenMetrics = mScriptRuntime.getScreenMetrics();
        colorFinder = new ColorFinder(mScreenMetrics);
    }

    @RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
    public synchronized ScriptPromiseAdapter requestScreenCapture(int orientation) {
        return requestScreenCapture(orientation, -1, -1, false);
    }

    /**
     * 与 AI.js Pro 9.3.11 的 `images.requestScreenCapture(options)` / `(width, height)` 同形：
     * `width`/`height` &gt; 0 时按请求尺寸创建捕获面；`async` 时帧走
     * {@link #setImageCaptureCallback(Object)} 的逐帧回调（对应 `images.on("screen_capture")`）。
     */
    @RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
    public synchronized ScriptPromiseAdapter requestScreenCapture(int orientation, int width, int height, boolean async) {
        if (mScriptRuntime.getScriptDisplay() != null) {
            requestDisplayCapture(async);
            ScriptPromiseAdapter ready = new ScriptPromiseAdapter();
            ready.resolve(true);
            return ready;
        }
        ScriptRuntime.requiresApi(21);
        if (mSharedCapture != null) releaseScreenCapturer();
        mScreenCaptureOrientation = orientation;
        mAutoCapturePolicy = null;        mRecordingMonitor = null;
        mPendingProjectionConsent = null;
        final int generation = ++mCaptureGeneration;
        mAccessibilityCapture = false;
        ScriptPromiseAdapter promiseAdapter = new ScriptPromiseAdapter();
        if (mScreenCapturer != null && !mScreenCapturer.isReleased()) {
            mScreenCapturer.setOrientation(orientation);
            attachAsyncCaptureListener(mScreenCapturer, async);
            promiseAdapter.resolve(true);
            return promiseAdapter;
        }
        // A stopped projection cannot be reused with the old consent token.
        if (mScreenCapturer != null) {
            mScreenCapturer.release();
        }
        mScreenCapturer = null;
        mPreCapture = null;
        if (mPreCaptureImage != null) {
            mPreCaptureImage.recycle();
            mPreCaptureImage = null;
        }
        mScreenCaptureRequester.setOnActivityResultCallback((result, data) -> {
            synchronized (Images.this) {
            if (generation != mCaptureGeneration) {
                promiseAdapter.resolve(false);
                return;
            }
            if (result == Activity.RESULT_OK) {
                try {
                    mScreenCapturer = new ScreenCapturer(mContext, data, orientation, ScreenMetrics.getDeviceScreenDensity(),
                            null, width, height, async);
                    attachAsyncCaptureListener(mScreenCapturer, async);
                    promiseAdapter.resolve(true);
                } catch (Exception error) {
                    promiseAdapter.reject(error);
                }
            } else {
                promiseAdapter.resolve(false);
            }
            }
        });
        mScreenCaptureRequester.request();
        return promiseAdapter;
    }

    /**
     * 对齐 Pro：`images.setImageCaptureCallback(fn)` —— async 会话的逐帧回调（fn 在主线程/脚本线程接收 Image）。
     * Pro 的 JS 层用它转发成 `images.emit("screen_capture", image)`。
     */
    public void setImageCaptureCallback(Object callback) {
        mImageCaptureCallback = callback;
        ScreenCapturer capturer = mScreenCapturer;
        if (capturer != null && !capturer.isReleased() && capturer.isAsyncStream()) {
            attachAsyncCaptureListener(capturer, true);
        }
    }

    /** QuickJS 引擎用的内部帧监听；与 {@link #setImageCaptureCallback(Object)} 二选一。 */
    public void setRawImageCaptureListener(RawImageCaptureListener listener) {
        mRawCaptureListener = listener;
        ScreenCapturer capturer = mScreenCapturer;
        if (capturer != null && !capturer.isReleased() && capturer.isAsyncStream()) {
            attachAsyncCaptureListener(capturer, true);
        }
    }

    /** async 截图会话是否处于活动状态（QuickJS 轮询用）。 */
    public boolean isAsyncScreenCaptureActive() {
        ScreenCapturer capturer = mScreenCapturer;
        return capturer != null && !capturer.isReleased() && capturer.isAsyncStream();
    }

    private void attachAsyncCaptureListener(final ScreenCapturer capturer, boolean async) {
        if (!async) {
            capturer.setCaptureListener(null);
            return;
        }
        if (mAsyncCaptureListener == null) {
            mAsyncCaptureListener = image -> {
                final ImageWrapper wrapper;
                try {
                    wrapper = ImageWrapper.ofImage(image);
                } finally {
                    image.close();
                }
                if (wrapper == null) {
                    return;
                }
                RawImageCaptureListener raw = mRawCaptureListener;
                if (raw != null) {
                    // QuickJS 通道：直接交帧，不再走 JS 回调
                    raw.onCaptureAvailable(wrapper);
                    return;
                }
                final Object callback = mImageCaptureCallback;
                if (callback == null) {
                    // 回调还没注册：回收这一帧，等注册后再生效（Pro 的 listener 也是后置注册的）
                    wrapper.recycle();
                    return;
                }
                // 投递到脚本线程（与 events/EventEmitter 同一条路）
                mScriptRuntime.timers.getMainTimer().post(() -> {
                    Object latest = mImageCaptureCallback;
                    if (latest != null) {
                        mScriptRuntime.bridges.callFunction(latest, null, new Object[]{wrapper});
                    } else {
                        wrapper.recycle();
                    }
                });
            };
        }
        capturer.setCaptureListener(mAsyncCaptureListener);
    }

    /**
     * PDF §2.18.2 `$images.getScreenCaptureOptions()`（Pro 8.8.12 新增）：
     * 当前截图配置；**没申请过截图权限时返回 null**。
     */
    @ScriptInterface
    public synchronized Object getScreenCaptureOptions() {
        if (mScriptRuntime.getScriptDisplay() != null) {
            if (!displayCaptureRequested) return null;
            android.util.DisplayMetrics metrics = mScriptRuntime.getScriptDisplay().metrics(mContext);
            return new ScreenCapturer.Options(metrics.widthPixels, metrics.heightPixels,
                    ScreenCapturer.ORIENTATION_AUTO, metrics.densityDpi, false);
        }
        if (mSharedCapture != null) return mSharedCapture.use(SharedCaptureBackend::options);
        ScreenCapturer capturer = mScreenCapturer;
        boolean projectionReady = capturer != null && !capturer.isReleased();
        // 无障碍（录屏兼容）截图通道没有 ScreenCapturer 对象，但同样算"已申请截图权限"
        boolean accessibilityReady = mAccessibilityCapture && AccessibilityScreenCapturer.isAvailable();
        if (!projectionReady && !accessibilityReady) {
            return null;
        }
        if (projectionReady) {
            return capturer.getOptions();
        }
        int orientation = mScreenCaptureOrientation;
        return new ScreenCapturer.Options(
                ScreenMetrics.getOrientationAwareScreenWidth(orientation),
                ScreenMetrics.getOrientationAwareScreenHeight(orientation),
                orientation, ScreenMetrics.getDeviceScreenDensity(), false);
    }

    /** Opt in to sharing the existing session, without reusing its consent Intent. */
    public synchronized String shareScreenCapture() {
        ScriptRuntime.requiresApi(21);
        if (mSharedCapture != null) {
            if (getScreenCaptureOptions() == null) throw new IllegalStateException("共享截图授权已经结束");
            return mSharedCapture.token();
        }
        if (mAutoCapturePolicy != null) throw new IllegalStateException("自动切换截图通道暂不支持共享，请使用普通或无障碍截图");
        if (getScreenCaptureOptions() == null) throw new IllegalStateException("请先成功申请截图权限");
        if (mScreenCapturer != null && mScreenCapturer.isAsyncStream()) {
            throw new IllegalStateException("异步截图流暂不支持共享，请使用同步截图");
        }
        SharedCaptureBackend backend = new SharedCaptureBackend(mScreenCapturer, mScreenCaptureOrientation);
        mSharedCapture = SHARED_CAPTURES.publish(backend);
        // Transfer ownership. Only the last lease is allowed to stop the projection.
        mScreenCapturer = null;
        mAccessibilityCapture = false;
        return mSharedCapture.token();
    }

    /** Call before captureScreen in the child. A token is valid only in this app process. */
    public synchronized boolean useSharedScreenCapture(String token) {
        ScriptRuntime.requiresApi(21);
        if (mSharedCapture != null && mSharedCapture.token().equals(token)) {
            if (getScreenCaptureOptions() == null) throw new IllegalStateException("共享截图授权已经结束");
            return true;
        }
        SharedCaptureRegistry<SharedCaptureBackend>.Lease lease = SHARED_CAPTURES.acquire(token);
        try {
            ScreenCapturer.Options options = lease.use(SharedCaptureBackend::options);
            if (options == null) throw new IllegalStateException("共享截图授权已经结束");
            releaseScreenCapturer();
            mSharedCapture = lease;
            mScreenCaptureOrientation = options.orientation;
            return true;
        } catch (RuntimeException error) {
            lease.close();
            throw error;
        }
    }

    public synchronized boolean isSharedScreenCapture() { return mSharedCapture != null; }
    public static int sharedScreenCaptureSessionCount() { return SHARED_CAPTURES.size(); }

    private static final class SharedCaptureBackend implements AutoCloseable {
        final ScreenCapturer projection;
        final int orientation;
        SharedCaptureBackend(ScreenCapturer projection, int orientation) {
            this.projection = projection;
            this.orientation = orientation;
        }
        ScreenCapturer.Options options() {
            if (projection != null) return projection.isReleased() ? null : projection.getOptions();
            if (!AccessibilityScreenCapturer.isAvailable()) return null;
            return new ScreenCapturer.Options(ScreenMetrics.getOrientationAwareScreenWidth(orientation),
                    ScreenMetrics.getOrientationAwareScreenHeight(orientation), orientation,
                    ScreenMetrics.getDeviceScreenDensity(), false);
        }
        ImageWrapper capture(boolean fresh, long timeoutMillis) {
            if (projection != null) return ImageWrapper.ofImage(projection.capture(fresh, timeoutMillis));
            return ImageWrapper.ofBitmap(new AccessibilityScreenCapturer().capture(timeoutMillis));
        }
        @Override public void close() { if (projection != null) projection.release(); }
    }

    /**
     * PDF §2.18.2 `$images.stopScreenCapture()`（Pro 8.8.12 新增）：释放截图权限；
     * 没申请过就什么都不做。
     */
    @ScriptInterface
    public void stopScreenCapture() {
        releaseScreenCapturer();
    }

    /**
     * PDF §2.18.4 `images.select()`：弹出系统图片选择器（ACTION_GET_CONTENT）。
     * 返回 EventEmitter：成功时依次触发 `process`（Uri）与 `result`（ImageWrapper），
     * 取消/失败时 `result` 为 null；等待期间脚本保持唤醒（与 Pro 相同）。
     */
    @ScriptInterface
    public EventEmitter select() {
        final Timer timer = mScriptRuntime.timers.getTimerForCurrentThread();
        if (timer == null) {
            throw new IllegalStateException("images.select() 需要在脚本线程或 UI 回调中调用");
        }
        final EventEmitter eventEmitter = new EventEmitter(mScriptRuntime.bridges, timer);
        final int waitId = mScriptRuntime.loopers.waitWhenIdle();
        final int requestId = SelectImageRequests.register((image, uri) -> timer.post(() -> {
            try {
                if (uri != null) eventEmitter.emit("process", uri);
                eventEmitter.emit("result", image);
            } finally {
                timer.post(() -> mScriptRuntime.loopers.doNotWaitWhenIdle(waitId));
            }
        }));
        try {
            String process = com.stardust.autojs.execution.ScriptProcessIdentity.suffix(mContext);
            Intent intent = new Intent(":script".equals(process)
                    ? SelectImageRequests.ACTION_SELECT_IMAGE_SCRIPT : SelectImageRequests.ACTION_SELECT_IMAGE);
            intent.setPackage(mContext.getPackageName());
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            intent.putExtra(SelectImageRequests.EXTRA_REQUEST_ID, requestId);
            mContext.startActivity(intent);
            // A background activity launch can be refused without throwing.
            mCaptureMainHandler.postDelayed(() -> SelectImageRequests.cancelPending(requestId), 8000L);
        } catch (RuntimeException unavailable) {
            SelectImageRequests.cancelPending(requestId);
        }
        return eventEmitter;
    }

    /**
     * PDF §2.18.1 `images.getSimilarity(img1, img2, options)`：
     * `type` 支持 `MSSIM`（默认）与 `PNSR`/`PSNR`。
     */
    @ScriptInterface
    public double getSimilarity(ImageWrapper first, ImageWrapper second, String type) {
        String algorithm = type == null || type.trim().isEmpty()
                ? "MSSIM" : type.trim().toUpperCase(java.util.Locale.ROOT);
        switch (algorithm) {
            case "PNSR":
            case "PSNR":
                return ImageMetrics.psnr(first.getBitmap(), second.getBitmap());
            case "MSSIM":
            case "SSIM":
                return ImageMetrics.ssim(first.getBitmap(), second.getBitmap());
            default:
                throw new IllegalArgumentException("不支持的相似度算法: " + type + "（可选 MSSIM / PNSR）");
        }
    }

    @RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
    public boolean requestScreenCaptureBlocking(int orientation) {
        return requestScreenCaptureBlocking(orientation, -1, -1, false);
    }

    @RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
    public boolean requestScreenCaptureBlocking(int orientation, int width, int height, boolean async) {
        if (mScriptRuntime.getScriptDisplay() != null) return requestDisplayCapture(async);
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Blocking screen capture permission cannot run on the main thread");
        }
        VolatileDispose<Boolean> result = new VolatileDispose<>();
        requestScreenCapture(orientation, width, height, async)
                .onResolve(value -> result.setAndNotify(Boolean.TRUE.equals(value)))
                .onReject(error -> result.setAndNotify(false));
        return result.blockedGet();
    }

    private boolean displayCaptureRequested;

    private synchronized boolean requestDisplayCapture(boolean async) {
        if (async) throw new UnsupportedOperationException("虚拟屏只支持同步截图");
        mScriptRuntime.getScriptDisplay().checkAvailable(mContext);
        displayCaptureRequested = true;
        return true;
    }

    public boolean requestAccessibilityScreenCapture() {
        if (mScriptRuntime.getScriptDisplay() != null) return requestDisplayCapture(false);
        requestCaptureAccessibility();
        return enableAccessibilityCapture();
    }

    // Do not hold the capture lock while waiting for foreground consent.
    private void requestCaptureAccessibility() {
        if (Build.VERSION.SDK_INT >= 30 && !AccessibilityScreenCapturer.isAvailable()) {
            mScriptRuntime.accessibilityBridge.requestAccessibilityIfNeeded();
        }
    }

    private synchronized boolean enableAccessibilityCapture() {
        if (Build.VERSION.SDK_INT < 30 || !AccessibilityScreenCapturer.isAvailable()) {
            throw new SecurityException("录屏兼容截图需要 Android 11+，请开启 AI.js Pro 无障碍服务；更新后若已开启，请关闭再开启一次");
        }
        releaseScreenCapturer();
        mAccessibilityCapture = true;
        mScriptRuntime.console.warn("截图通道：无障碍（录屏兼容，整个屏幕；系统限制截图频率，不等同于高速录屏通道）");
        return true;
    }

    public boolean requestAutoScreenCapture(int orientation) {
        if (mScriptRuntime.getScriptDisplay() != null) return requestDisplayCapture(false);
        requestCaptureAccessibility();
        return enableAutoCapture(orientation);
    }

    private synchronized boolean enableAutoCapture(int orientation) {
        enableAccessibilityCapture();
        mScreenCaptureOrientation = orientation;
        mAutoCapturePolicy = new AutoCapturePolicy();
        mRecordingMonitor = new ScreenRecordingMonitor();
        mAutoOrientation = orientation;
        mAutoCaptureLooper = mScriptRuntime.loopers.getServantLooper();
        mNextRecordingCheck = 0;
        final int generation = mCaptureGeneration;
        if (!ScreenRecordingMonitor.isConnected()) {
            mCaptureMainHandler.post(() -> {
                synchronized (Images.this) {
                    if (generation != mCaptureGeneration || mAutoCapturePolicy == null) return;
                }
                try {
                    AutoCapturePermissionActivity.show(mContext);
                } catch (RuntimeException error) {
                    mScriptRuntime.console.warn("无法打开通知权限说明，请在系统设置开启通知使用权");
                }
            });
        }
        mScriptRuntime.console.info("截图通道：自动；录屏状态无法确认时保持无障碍兼容，恢复高速需要系统授权");
        return true;
    }

    /** Advance only at frame boundaries; UI callbacks never change the channel mid-frame. */
    public synchronized void prepareAutoCapture() {
        if (mAutoCapturePolicy == null) return;
        if (mScreenCapturer != null && mScreenCapturer.isReleased()) {
            clearProjectionResources();
            mAccessibilityCapture = true;
            mScriptRuntime.console.warn("高速截图已被系统停止，自动切换为无障碍兼容截图");
        }
        long now = SystemClock.elapsedRealtime();
        if (now < mNextRecordingCheck && mPendingProjectionConsent == null) return;
        mNextRecordingCheck = now + 500;
        AutoCapturePolicy.Recording recording = mRecordingMonitor.snapshot();
        KeyguardManager keyguard = (KeyguardManager) mContext.getSystemService(Context.KEYGUARD_SERVICE);
        if (keyguard != null && keyguard.isKeyguardLocked()) recording = AutoCapturePolicy.Recording.UNKNOWN;
        if (recording == AutoCapturePolicy.Recording.ACTIVE && !mAccessibilityCapture) {
            clearProjectionResources();
            mAccessibilityCapture = true;
            mScriptRuntime.console.info("系统录屏运行中，自动切换为无障碍兼容截图");
        }
        if (mPendingProjectionConsent != null) {
            Intent consent = mPendingProjectionConsent;
            mPendingProjectionConsent = null;
            boolean restored = false;
            if (recording == AutoCapturePolicy.Recording.IDLE) {
                try {
                    clearProjectionResources();
                    mScreenCapturer = new ScreenCapturer(mContext, consent, mAutoOrientation,
                            ScreenMetrics.getDeviceScreenDensity(), new Handler(mAutoCaptureLooper));
                    mAccessibilityCapture = false;
                    restored = true;
                    mScriptRuntime.console.info("截图通道：高速（自动恢复）");
                } catch (RuntimeException error) {
                    mScriptRuntime.console.warn("恢复高速截图失败，保留兼容通道：" + error.getMessage());
                }
            }
            mAutoCapturePolicy.complete(restored);
        }
        if (!mAutoCapturePolicy.update(recording, now, mAccessibilityCapture)) return;
        final int generation = mCaptureGeneration;
        mCaptureMainHandler.post(() -> {
            synchronized (Images.this) {
                if (generation != mCaptureGeneration || mAutoCapturePolicy == null) return;
                if (mRecordingMonitor.snapshot() != AutoCapturePolicy.Recording.IDLE) {
                    mAutoCapturePolicy.complete(false);
                    return;
                }
                mScreenCaptureRequester.setOnActivityResultCallback((result, data) -> {
                    synchronized (Images.this) {
                        if (generation != mCaptureGeneration || mAutoCapturePolicy == null) return;
                        if (result == Activity.RESULT_OK && data != null) {
                            mPendingProjectionConsent = data;
                        } else {
                            mAutoCapturePolicy.complete(false);
                            mScriptRuntime.console.info("已取消恢复高速截图，继续兼容通道");
                        }
                    }
                });
                try {
                    mScriptRuntime.console.info("录屏已结束，申请高速截图授权；取消可继续兼容截图");
                    mScreenCaptureRequester.request();
                } catch (RuntimeException error) {
                    mAutoCapturePolicy.complete(false);
                    mScriptRuntime.console.warn("无法打开截图授权，继续兼容通道：" + error.getMessage());
                }
            }
        });
    }

    public synchronized boolean hasStoppedAutoProjection() {
        return mAutoCapturePolicy != null && mScreenCapturer != null && mScreenCapturer.isReleased();
    }

    public synchronized boolean isAccessibilityScreenCapture() {
        return mAccessibilityCapture;
    }

    public boolean isWindowCaptureAvailable() {
        return mScriptRuntime.getScriptDisplay() == null
                && com.stardust.autojs.core.image.capture.WindowCapture.isAvailable();
    }

    private void requirePrimaryWindowCapture() {
        // WindowCapture enumerates the default display only. A bound script must never
        // silently switch to that display, even when an explicit window ID is supplied.
        if (mScriptRuntime.getScriptDisplay() != null) {
            throw new IllegalStateException("VD_WINDOW_CAPTURE_UNSUPPORTED：虚拟屏请用 images.captureScreen()，未访问主屏窗口");
        }
    }

    public String listCaptureWindows() {
        requirePrimaryWindowCapture();
        return com.stardust.autojs.core.image.capture.WindowCapture.list(mScriptRuntime.uiHandler.getContext());
    }

    public com.stardust.autojs.core.image.capture.WindowCapture.Frame captureWindow(
            int windowId, String packageName, long timeout, boolean screenCoordinates) {
        requirePrimaryWindowCapture();
        return com.stardust.autojs.core.image.capture.WindowCapture.capture(
                mScriptRuntime.uiHandler.getContext(), windowId, packageName, timeout, screenCoordinates);
    }

    public synchronized Bitmap captureAccessibilityScreen(long timeoutMillis) {
        if (!mAccessibilityCapture) throw new IllegalStateException("尚未选择录屏兼容截图通道");
        return new AccessibilityScreenCapturer().capture(timeoutMillis);
    }

    public synchronized AccessibilityScreenCapturer.HardwareFrame captureAccessibilityHardware(long timeoutMillis) {
        if (!mAccessibilityCapture) throw new IllegalStateException("尚未选择录屏兼容截图通道");
        return new AccessibilityScreenCapturer().captureHardware(timeoutMillis);
    }

    /**
     * Returns the current ImageReader frame without creating a Bitmap or Java OpenCV Mat.
     * The caller must copy its plane before requesting another frame.
     */
    @RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
    public synchronized Image captureScreenRaw() {
        return captureScreenRaw(false, ScreenCapturer.DEFAULT_CAPTURE_TIMEOUT_MILLIS);
    }

    @RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
    public synchronized Image captureScreenRaw(boolean fresh, long timeoutMillis) {
        if (RemoteAutomationBridge.isActive() && mScreenCapturer == null) {
            throw new ScriptException("隔离进程暂不支持 captureScreenRaw()（需要本地投屏帧）；"
                    + "请改用 images.captureScreen()");
        }
        ScriptRuntime.requiresApi(21);
        if (mSharedCapture != null) throw new IllegalStateException("共享截图必须使用独立图片，不能获取内部原始帧");
        if (mScreenCapturer == null) {
            throw new SecurityException("No screen capture permission");
        }
        return mScreenCapturer.capture(fresh, timeoutMillis);
    }

    /** Internal native bridge. Use a local frame synchronously, or select the caller's other backend. */
    @RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
    public synchronized <T> T withScreenCaptureFrame(boolean fresh, long timeoutMillis,
            Function<ScreenCaptureFrameLease<Image>, T> action) {
        ScreenCapturer capturer = mScreenCapturer;
        if (capturer == null || mSharedCapture != null || mAccessibilityCapture || capturer.isAsyncStream()) {
            return null;
        }
        return action.apply(capturer.captureFrame(fresh, timeoutMillis));
    }

    @RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
    public synchronized ImageWrapper captureScreen() {
        if (mScriptRuntime.getScriptDisplay() != null) return captureScreen(false, 0);
        if (RemoteAutomationBridge.isActive() && mScreenCapturer == null && mSharedCapture == null) {
            return captureScreenRemote();
        }
        return captureScreen(false, mAccessibilityCapture || mAutoCapturePolicy != null || mSharedCapture != null
                ? 2000 : ScreenCapturer.DEFAULT_CAPTURE_TIMEOUT_MILLIS);
    }

    @RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
    public synchronized ImageWrapper captureScreen(boolean fresh, long timeoutMillis) {
        if (mScriptRuntime.getScriptDisplay() != null) {
            Bitmap bitmap = mScriptRuntime.getScriptDisplay().capture(mContext);
            if (mPreCaptureImage != null) mPreCaptureImage.recycle();
            mPreCaptureImage = ImageWrapper.ofBitmap(bitmap);
            return mPreCaptureImage;
        }
        if (RemoteAutomationBridge.isActive() && mScreenCapturer == null && mSharedCapture == null) {
            return captureScreenRemote();
        }
        ScriptRuntime.requiresApi(21);
        if (mSharedCapture != null) {
            ImageWrapper image = mSharedCapture.use(backend -> backend.capture(fresh, timeoutMillis));
            if (mPreCaptureImage != null) mPreCaptureImage.recycle();
            mPreCaptureImage = image;
            return image;
        }
        prepareAutoCapture();
        if (mAccessibilityCapture) {
            Bitmap bitmap = captureAccessibilityScreen(timeoutMillis);
            if (mPreCaptureImage != null) mPreCaptureImage.recycle();
            mPreCaptureImage = ImageWrapper.ofBitmap(bitmap);
            return mPreCaptureImage;
        }
        if (mScreenCapturer == null) {
            throw new SecurityException("No screen capture permission");
        }
        ScreenCaptureFrameLease<Image> capture;
        try {
            capture = mScreenCapturer.captureFrame(fresh, timeoutMillis);
        } catch (RuntimeException error) {
            if (!hasStoppedAutoProjection()) throw error;
            prepareAutoCapture();
            return captureScreen(fresh, timeoutMillis);
        }
        if (capture == null) return null;
        if (capture == mPreCapture && mPreCaptureImage != null && !mPreCaptureImage.isRecycled()) {
            return mPreCaptureImage;
        }
        ImageWrapper wrapped = ImageWrapper.ofCaptureFrame(capture);
        if (mPreCaptureImage != null) {
            mPreCaptureImage.recycle();
        }
        mPreCapture = capture;
        mPreCaptureImage = wrapped;
        return mPreCaptureImage;
    }

    @RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
    public boolean captureScreen(String path) {
        path = mScriptRuntime.files.path(path);
        ImageWrapper image = captureScreen();
        if (image != null) {
            image.saveTo(path);
            return true;
        }
        return false;
    }

    /**
     * Phase1 P1：:script 进程里的截图走主进程 {@code AutomationHostService.screenshot()}：
     * 主进程把 PNG 写到 :script 的缓存目录（同一 uid 可读），这里解码成 ImageWrapper 返回，
     * 使 {@code images.captureScreen() / images.save() / captureScreen(path)} 保持原 API 形状。
     */
    private ImageWrapper captureScreenRemote() {
        RemoteAutomationBridge.Backend backend = RemoteAutomationBridge.requireBackend();
        File cache = new File(mContext.getCacheDir(),
                "remote-capture-" + SystemClock.elapsedRealtime() + ".png");
        String savedPath = backend.screenshot(cache.getAbsolutePath());
        File file = (savedPath == null || savedPath.trim().isEmpty())
                ? cache : new File(savedPath.trim());
        try {
            Bitmap bitmap = BitmapFactory.decodeFile(file.getAbsolutePath());
            if (bitmap == null) {
                throw new ScriptException("隔离进程截图失败：主进程返回的图片无法解码（路径：" + file.getAbsolutePath() + "）");
            }
            return ImageWrapper.ofBitmap(bitmap);
        } finally {
            // 临时文件及时清理；解码后的 bitmap 已独立于文件。
            if (file.exists()) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }
    }

    public ImageWrapper copy(ImageWrapper image) {
        return image.clone();
    }

    public boolean save(ImageWrapper image, String path, String format, int quality) throws IOException {
        Bitmap.CompressFormat compressFormat = parseImageFormat(format);
        if (compressFormat == null)
            throw new IllegalArgumentException("unknown format " + format);
        Bitmap bitmap = image.getBitmap();
        FileOutputStream outputStream = new FileOutputStream(mScriptRuntime.files.path(path));
        return bitmap.compress(compressFormat, quality, outputStream);
    }

    public static int pixel(ImageWrapper image, int x, int y) {
        if (image == null) {
            throw new NullPointerException("image = null");
        }
        return image.pixel(x, y);
    }

    public static ImageWrapper concat(ImageWrapper img1, ImageWrapper img2, int direction) {
        if (!Arrays.asList(Gravity.LEFT, Gravity.RIGHT, Gravity.TOP, Gravity.BOTTOM).contains(direction)) {
            throw new IllegalArgumentException("unknown direction " + direction);
        }
        int width;
        int height;
        if (direction == Gravity.LEFT || direction == Gravity.TOP) {
            ImageWrapper tmp = img1;
            img1 = img2;
            img2 = tmp;
        }
        if (direction == Gravity.LEFT || direction == Gravity.RIGHT) {
            width = img1.getWidth() + img2.getWidth();
            height = Math.max(img1.getHeight(), img2.getHeight());
        } else {
            width = Math.max(img1.getWidth(), img2.getWidth());
            height = img1.getHeight() + img2.getHeight();
        }
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint();
        if (direction == Gravity.LEFT || direction == Gravity.RIGHT) {
            canvas.drawBitmap(img1.getBitmap(), 0, (height - img1.getHeight()) / 2, paint);
            canvas.drawBitmap(img2.getBitmap(), img1.getWidth(), (height - img2.getHeight()) / 2, paint);
        } else {
            canvas.drawBitmap(img1.getBitmap(), (width - img1.getWidth()) / 2, 0, paint);
            canvas.drawBitmap(img2.getBitmap(), (width - img2.getWidth()) / 2, img1.getHeight(), paint);
        }
        return ImageWrapper.ofBitmap(bitmap);
    }

    public ImageWrapper rotate(ImageWrapper img, float x, float y, float degree) {
        Matrix matrix = new Matrix();
        matrix.postRotate(degree, x, y);
        return ImageWrapper.ofBitmap(Bitmap.createBitmap(img.getBitmap(), 0, 0, img.getWidth(), img.getHeight(), matrix, true));
    }

    public ImageWrapper clip(ImageWrapper img, int x, int y, int w, int h) {
        return ImageWrapper.ofBitmap(Bitmap.createBitmap(img.getBitmap(), x, y, w, h));
    }

    public ImageWrapper read(String path) {
        if (path != null && path.startsWith("asset://")) {
            String assetPath = path.substring("asset://".length());
            try (InputStream input = mContext.getAssets().open(assetPath)) {
                Bitmap bitmap = BitmapFactory.decodeStream(input);
                if (bitmap == null) {
                    throw new IllegalArgumentException("Unable to decode bundled image: " + path);
                }
                return ImageWrapper.ofBitmap(bitmap);
            } catch (IOException error) {
                throw new IllegalArgumentException("Unable to read bundled image: " + path, error);
            }
        }
        path = mScriptRuntime.files.path(path);
        Bitmap bitmap = BitmapFactory.decodeFile(path);
        return ImageWrapper.ofBitmap(bitmap);
    }

    public ImageWrapper fromBase64(String data) {
        return ImageWrapper.ofBitmap(Drawables.loadBase64Data(data));
    }

    public String toBase64(ImageWrapper wrapper, String format, int quality) {
        return Base64.encodeToString(toBytes(wrapper, format, quality), Base64.NO_WRAP);
    }

    public byte[] toBytes(ImageWrapper wrapper, String format, int quality) {
        Bitmap.CompressFormat compressFormat = parseImageFormat(format);
        if (compressFormat == null)
            throw new IllegalArgumentException("unknown format " + format);
        Bitmap bitmap = wrapper.getBitmap();
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        bitmap.compress(compressFormat, quality, outputStream);
        return outputStream.toByteArray();
    }

    public ImageWrapper fromBytes(byte[] bytes) {
        return ImageWrapper.ofBitmap(BitmapFactory.decodeByteArray(bytes, 0, bytes.length));
    }

    private Bitmap.CompressFormat parseImageFormat(String format) {
        switch (format) {
            case "png":
                return Bitmap.CompressFormat.PNG;
            case "jpeg":
            case "jpg":
                return Bitmap.CompressFormat.JPEG;
            case "webp":
                return Bitmap.CompressFormat.WEBP;
        }
        return null;
    }

    public ImageWrapper load(String src) {
        try {
            URL url = new URL(src);
            if (!"http".equalsIgnoreCase(url.getProtocol()) && !"https".equalsIgnoreCase(url.getProtocol())) {
                return null;
            }
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            try (InputStream input = connection.getInputStream()) {
                return ImageWrapper.ofBitmap(BitmapFactory.decodeStream(input));
            } finally {
                connection.disconnect();
            }
        } catch (IOException e) {
            return null;
        }
    }

    public static void saveBitmap(Bitmap bitmap, String path) {
        try {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, new FileOutputStream(path));
        } catch (FileNotFoundException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static Bitmap scaleBitmap(Bitmap origin, int newWidth, int newHeight) {
        if (origin == null) {
            return null;
        }
        int height = origin.getHeight();
        int width = origin.getWidth();
        float scaleWidth = ((float) newWidth) / width;
        float scaleHeight = ((float) newHeight) / height;
        Matrix matrix = new Matrix();
        matrix.postScale(scaleWidth, scaleHeight);
        return Bitmap.createBitmap(origin, 0, 0, width, height, matrix, false);
    }

    public synchronized void releaseScreenCapturer() {
        displayCaptureRequested = false;
        ++mCaptureGeneration;
        mScreenCaptureRequester.cancel();
        mAutoCapturePolicy = null;
        mRecordingMonitor = null;
        mPendingProjectionConsent = null;
        mAccessibilityCapture = false;
        clearProjectionResources();
    }

    private void clearProjectionResources() {
        if (mSharedCapture != null) {
            SharedCaptureRegistry<SharedCaptureBackend>.Lease lease = mSharedCapture;
            mSharedCapture = null;
            lease.close();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && mScreenCapturer != null) {
            mScreenCapturer.release();
            mScreenCapturer = null;
            mPreCapture = null;
            if (mPreCaptureImage != null) {
                mPreCaptureImage.recycle();
                mPreCaptureImage = null;
            }
        }
        if (mPreCaptureImage != null) {
            mPreCaptureImage.recycle();
            mPreCaptureImage = null;
        }
        mPreCapture = null;
    }

    public Point findImage(ImageWrapper image, ImageWrapper template) {
        return findImage(image, template, 0.9f, null);
    }

    public Point findImage(ImageWrapper image, ImageWrapper template, float threshold) {
        return findImage(image, template, threshold, null);
    }

    public Point findImage(ImageWrapper image, ImageWrapper template, float threshold, Rect rect) {
        return findImage(image, template, 0.7f, threshold, rect, TemplateMatching.MAX_LEVEL_AUTO);
    }

    public Point findImage(ImageWrapper image, ImageWrapper template, float weakThreshold, float threshold, Rect rect, int maxLevel) {
        initOpenCvIfNeeded();
        if (image == null)
            throw new NullPointerException("image = null");
        if (template == null)
            throw new NullPointerException("template = null");
        List<TemplateMatching.Match> matches = TemplateMatching.matchImages(image, template, rect,
                weakThreshold, threshold, maxLevel, 1, false);
        if (matches.isEmpty()) return null;
        Point point = matches.get(0).point;
        if (rect != null) {
            point.x += rect.x;
            point.y += rect.y;
        }
        point.x = mScreenMetrics.scaleX((int) point.x);
        point.y = mScreenMetrics.scaleY((int) point.y);
        return point;
    }

    /** One-shot real SIFT API; paths are decoded directly without intermediate script image objects. */
    public String matchSift(Object scene, Object template, String options) {
        initOpenCvIfNeeded();
        try (SiftMatcher matcher = new SiftMatcher(template, options)) {
            return matcher.match(scene, options);
        }
    }

    /** Cached template features; released by ScriptRuntime even if the script omits recycle(). */
    public SiftMatcher createSiftMatcher(Object template, String options) {
        initOpenCvIfNeeded();
        SiftMatcher matcher = new SiftMatcher(template, options);
        matcher.setOnClose(() -> mScriptRuntime.removeCleanable(matcher));
        mScriptRuntime.addCleanable(matcher);
        return matcher;
    }

    /**
     * PDF §2.18.2（第 164 页，v9.2 新增）：{@code $images.detectAndComputeFeatures(img[, options])}。
     *
     * @param scale     缩放比例；<= 0 表示用文档默认值（宽*高 > 1000000 时 0.5，否则 1）
     * @param grayscale 是否先灰度化（文档默认 true）
     * @param method    文档为 SIFT（默认）/ORB；本实现内部统一用 imgproc 角点 + 自写二进制描述子
     * @param region    计算特征的区域，可为 null
     */
    public ImageFeatures detectAndComputeFeatures(ImageWrapper image, double scale, boolean grayscale,
                                                  String method, Rect region) {
        initOpenCvIfNeeded();
        if (image == null) {
            throw new NullPointerException("image = null");
        }
        ImageFeatures features = FeatureMatcher.detect(image.getMat(), scale, grayscale,
                method == null ? "SIFT" : method, region);
        // drawMatches 调试用：保留一份原图引用（不拷贝）。调用方 recycle 掉图片后 drawMatches
        // 会退化为只写一个空图，不会崩。
        features.sourceMat = image.getMat();
        return features;
    }

    /**
     * PDF §2.18.2（第 165 页，v9.2 新增）：{@code $images.matchFeatures(scene, object[, options])}。
     *
     * @param matcher  文档的 matcher 选项（FLANNBASED 默认 / BRUTEFORCE*）：接受但内部统一走汉明距离
     * @param drawPath 文档的 drawMatches 选项：绘制匹配详情到该路径（调试用），可为 null
     * @param ratio    文档的 thredshold 选项：Lowe ratio 阈值，默认 0.7
     * @return 小图在大图中的位置（四边形），未找到返回 null
     */
    public ObjectFrame matchFeatures(ImageFeatures scene, ImageFeatures object, String matcher,
                                     String drawPath, double ratio) {
        if (scene == null) {
            throw new NullPointerException("scene = null");
        }
        if (object == null) {
            throw new NullPointerException("object = null");
        }
        scene.ensureUsable();
        object.ensureUsable();
        List<double[]> pairs = FeatureMatcher.match(scene, object, ratio);
        Point[] corners = FeatureMatcher.estimateFrameCorners(pairs, object.scaledWidth, object.scaledHeight);
        if (corners == null) {
            return null;
        }
        // 场景「缩放后」坐标 -> 原图坐标（再按屏幕度量缩放，与 matchTemplate 一致）
        double inverse = scene.scale == 0 ? 1 : 1.0 / scene.scale;
        Point[] screenCorners = new Point[4];
        for (int i = 0; i < 4; i++) {
            double x = corners[i].x * inverse;
            double y = corners[i].y * inverse;
            screenCorners[i] = new Point(mScreenMetrics.scaleX((int) Math.round(x)),
                    mScreenMetrics.scaleY((int) Math.round(y)));
        }
        if (drawPath != null && !drawPath.isEmpty() && scene.sourceMat != null) {
            try {
                FeatureMatcher.drawMatches(scene.sourceMat, pairs, corners, drawPath);
            } catch (Throwable ignored) {
                // 调试绘制失败不应当让匹配失败
            }
        }
        return new ObjectFrame(screenCorners[0], screenCorners[1], screenCorners[3], screenCorners[2]);
    }

    public List<TemplateMatching.Match> matchTemplate(ImageWrapper image, ImageWrapper template, float weakThreshold, float threshold, Rect rect, int maxLevel, int limit) {
        return matchTemplate(image, template, weakThreshold, threshold, rect, maxLevel, limit, false);
    }

    /**
     * 与 AI.js Pro 9.3.11 一致：`images.matchTemplate(..., {transparentMask: true})` 开启透明掩膜，
     * 模板中全透明（alpha &lt;= 127）的像素不参与匹配；默认算法相应切换为 TM_CCORR_NORMED。
     */
    public List<TemplateMatching.Match> matchTemplate(ImageWrapper image, ImageWrapper template, float weakThreshold, float threshold, Rect rect, int maxLevel, int limit, boolean useTransparentMask) {
        initOpenCvIfNeeded();
        if (image == null)
            throw new NullPointerException("image = null");
        if (template == null)
            throw new NullPointerException("template = null");
        List<TemplateMatching.Match> result = TemplateMatching.matchImages(image, template, rect,
                weakThreshold, threshold, maxLevel, limit, useTransparentMask);
        for (TemplateMatching.Match match : result) {
            Point point = match.point;
            if (rect != null) {
                point.x += rect.x;
                point.y += rect.y;
            }
            point.x = mScreenMetrics.scaleX((int) point.x);
            point.y = mScreenMetrics.scaleY((int) point.y);
        }
        return result;
    }

    public Mat newMat() {
        return new Mat();
    }

    public Mat newMat(Mat mat, Rect roi) {
        return new Mat(mat, roi);
    }

    public void initOpenCvIfNeeded() {
        if (mOpenCvInitialized || OpenCVHelper.isInitialized()) {
            return;
        }
        Activity currentActivity = mScriptRuntime.app.getCurrentActivity();
        Context context = currentActivity == null ? mContext : currentActivity;
        mScriptRuntime.console.info("opencv initializing");
        if (Looper.myLooper() == Looper.getMainLooper()) {
            OpenCVHelper.initIfNeeded(context, () -> {
                mOpenCvInitialized = true;
                mScriptRuntime.console.info(OpenCVHelper.getVersionInfo());
            });
        } else {
            VolatileDispose<Boolean> result = new VolatileDispose<>();
            OpenCVHelper.initIfNeeded(context, () -> {
                mOpenCvInitialized = true;
                result.setAndNotify(true);
                mScriptRuntime.console.info(OpenCVHelper.getVersionInfo());
            });
            result.blockedGet();
        }

    }
}
