package com.jdkshen.aijspro.vd;

import android.content.Context;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;

import com.jdkshen.aijspro.vd.VdFrameMetadata.Disposition;
import com.jdkshen.aijspro.vd.VdFrameMetadata.Source;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * vd2 —— 自建虚拟屏的 shell 侧服务（Shizuku UserService，运行在 shell uid）。
 *
 * 为什么不在 App 进程直接建屏：DisplayManager.createVirtualDisplay 需要 CAPTURE_VIDEO_OUTPUT，
 * 只有 shell/系统身份才有（dsh.vd 也是这么干的）。
 *
 * 与 dsh.vd 的差异：尺寸/密度/端口可传，不写死 1200×2652；帧直接来自 ImageReader，不走 screencap。
 *
 * HTTP（默认 :17802，跟 dsh.vd 的 17801 错开）：
 *   GET  /status        {ok,displayId,width,height,dpi,port,frames,lastFrameAgoMs}
 *   GET  /shot          image/jpeg（后台屏刷新；外部 Surface 读缓存；无帧 503）
 *   GET  /display/stop  销毁
 *   POST /input/tap     {x,y}
 *   POST /input/swipe   {x1,y1,x2,y2,ms}
 *   POST /input/key     {key: back|home|enter|del}
 */
public class VdVirtualDisplayService extends IVdVirtualDisplay.Stub {

    private final Context ctx;
    private final int width, height, dpi, port;

    private volatile VirtualDisplay vd;
    private static final String SHOT_CACHE_HEADERS =
            "Cache-Control: no-store, no-cache, must-revalidate\r\nPragma: no-cache\r\n";
    private final VdImageSnapshotter.Options snapshotOptions;
    private ImageReader reader;
    private volatile VdImageSnapshotter imageSnapshots;
    // Guarded by the service monitor. Each source attachment has its own epoch.
    private String sourceEpoch;
    private long externalSequence;
    private ExportFrame externalFrame;
    private int lastFrameBytes;
    private long lastFrameAt;
    private final AtomicInteger frames = new AtomicInteger();

    private ServerSocket server;
    private volatile boolean running;

    /**
     * Shizuku 11.0.3 用 Class.newInstance() 起服务 ⇒ **必须有 public 无参构造**（不认 (Context,Bundle)）。
     * 服务跑在 shell 进程里，没有现成 Context ⇒ 用 ActivityThread.systemMain() 拿 system context
     * （app_process 系工具的标准做法；拿不到就让 ctx 为 null，start() 会报明确的 ERR）。
     */
    public VdVirtualDisplayService() {
        this(shellContext(), null);
    }

    /**
     * createVirtualDisplay 会校验「包名是否属于调用者 uid」（DisplayManagerService 侧）：
     * 我们跑在 Shizuku 的服务进程里，uid 是 shell(2000) 或 root(0)，而 Context 包名却是
     * com.jdkshen.aijspro（uid 10450）⇒ 真机报 SecurityException: packageName must match the owner uid。
     *
     * 解法（.4 交接文档 §8.3 修法 A）：把系统 Context 包一层，按**实际 uid** 换成对应 shell 包名：
     *   uid 0    → "android"（root 视角的系统包名）
     *   uid 2000 → "com.android.shell"
     *   其它     → 保持原包名（正常 app 进程不会走到这里）
     */
    private static Context shellNamedContext(Context base) {
        if (base == null) return null;
        final String name;
        int uid = android.os.Process.myUid();
        if (uid == 2000) name = "com.android.shell";
        else if (uid == 0) name = "android";
        else name = base.getPackageName();
        android.util.Log.i("VdDisplay", "shellNamedContext uid=" + uid + " packageName=" + name);
        return new android.content.ContextWrapper(base) {
            @Override public String getPackageName() { return name; }
            @Override public String getOpPackageName() { return name; }
        };
    }

    private static Context shellContext() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object thread = activityThread.getMethod("systemMain").invoke(null);
            return (Context) activityThread.getMethod("getSystemContext").invoke(thread);
        } catch (Throwable t) {
            android.util.Log.w("VdDisplay", "system context 获取失败: " + t);
            return null;
        }
    }

    public VdVirtualDisplayService(Context context, Bundle args) {
        this.ctx = shellNamedContext(context);
        this.width = args != null ? args.getInt("width", 720) : 720;
        this.height = args != null ? args.getInt("height", 1591) : 1591;
        this.dpi = args != null ? args.getInt("dpi", 320) : 320;
        this.port = args != null ? args.getInt("port", 17802) : 17802;
        VdImageSnapshotter.Options options;
        try {
            options = readSnapshotOptions(args == null ? Bundle.EMPTY : args);
        } catch (IllegalArgumentException invalidOptions) {
            android.util.Log.w("VdDisplay", "VD_FRAME_INVALID_OPTIONS", invalidOptions);
            options = null;
        }
        snapshotOptions = options;
    }

    private static VdImageSnapshotter.Options readSnapshotOptions(Bundle args) {
        long interval = args.containsKey("snapshotIntervalMs") ? args.getLong("snapshotIntervalMs", -1L)
                : VdImageSnapshotter.Options.DEFAULT_INTERVAL_MILLIS;
        long readTimeout = args.containsKey("snapshotReadTimeoutMs") ? args.getLong("snapshotReadTimeoutMs", -1L)
                : VdImageSnapshotter.Options.DEFAULT_READ_TIMEOUT_MILLIS;
        int quality = args.containsKey("snapshotJpegQuality") ? args.getInt("snapshotJpegQuality", -1)
                : VdImageSnapshotter.Options.DEFAULT_JPEG_QUALITY;
        int maxReads = args.containsKey("snapshotMaxConcurrentReads") ? args.getInt("snapshotMaxConcurrentReads", -1)
                : VdImageSnapshotter.Options.DEFAULT_MAX_CONCURRENT_READS;
        return new VdImageSnapshotter.Options(interval, readTimeout, quality, maxReads);
    }

    /**
     * createVirtualDisplay 与 ImageReader 的回调都要 Handler，而 shell 进程的主线程没有 Looper
     * （真机报 handler is null but the current thread is not a looper）。这里起一个专用 Looper 线程。
     */
    private Handler ensureLooper() {
        Handler active = looperHandler;
        if (active != null && active.getLooper().getThread().isAlive()) return active;

        HandlerThread worker = new HandlerThread("vd-looper");
        worker.setDaemon(true);
        worker.start();
        Looper owner = worker.getLooper();
        if (owner == null || owner == Looper.getMainLooper()) {
            throw new IllegalStateException("VD_FRAME_OWNER_UNAVAILABLE");
        }
        looperHandler = new Handler(owner);
        return looperHandler;
    }

    private Handler looperHandler;

    /**
     * 建虚拟屏。优先走「修法 C」（.4 交接文档 §8.10，实测唯一可行）：
     *   DisplayManager.createVirtualDisplay 内部用的是**它自己的 mContext**，所以包装 Context 没用 ✗
     *   （§8.9 更正）。必须直调 DisplayManagerGlobal.createVirtualDisplay(Context, MediaProjection,
     *   VirtualDisplayConfig, Callback, Executor)，把我们那个包名是 com.android.shell / android 的
     *   wrapper Context 作为第一个参数传进去，DMS 才会按 uid 匹配通过。
     * 反射失败（老系统没有 VirtualDisplayConfig）时回退公共 API。
     */
    private android.hardware.display.VirtualDisplay createVirtualDisplayCompat(
            DisplayManager dm, ImageReader reader) throws Exception {
        int flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY;
        try {
            Class<?> configClass = Class.forName("android.hardware.display.VirtualDisplayConfig");
            Class<?> builderClass = Class.forName("android.hardware.display.VirtualDisplayConfig$Builder");
            Object builder = builderClass
                    .getConstructor(String.class, int.class, int.class, int.class)
                    .newInstance("vd2", width, height, dpi);
            builderClass.getMethod("setSurface", android.view.Surface.class)
                    .invoke(builder, reader.getSurface());
            builderClass.getMethod("setFlags", int.class).invoke(builder, flags);
            Object config = builderClass.getMethod("build").invoke(builder);
            Class<?> globalClass = Class.forName("android.hardware.display.DisplayManagerGlobal");
            Object global = globalClass.getMethod("getInstance").invoke(null);
            java.lang.reflect.Method create = globalClass.getMethod("createVirtualDisplay",
                    Context.class,
                    android.media.projection.MediaProjection.class,
                    configClass,
                    Class.forName("android.hardware.display.VirtualDisplay$Callback"),
                    java.util.concurrent.Executor.class);
            Object display = create.invoke(global, ctx, null, config, null, null);
            android.util.Log.i("VdDisplay", "createVirtualDisplayCompat: DisplayManagerGlobal 直调成功，pkg=" + ctx.getPackageName());
            return (android.hardware.display.VirtualDisplay) display;
        } catch (Throwable reflectionError) {
            Throwable cause = reflectionError;
            if (cause instanceof java.lang.reflect.InvocationTargetException && cause.getCause() != null) {
                cause = cause.getCause();
            }
            android.util.Log.w("VdDisplay", "DisplayManagerGlobal 反射建屏失败，回退公共 API: " + cause, cause);
            return dm.createVirtualDisplay("vd2", width, height, dpi, reader.getSurface(),
                    flags, null, ensureLooper());
        }
    }

    public synchronized String start() throws android.os.RemoteException {
        try {
            if (vd != null) return "OK " + vd.getDisplay().getDisplayId();
            if (snapshotOptions == null) return "ERR VD_FRAME_INVALID_OPTIONS";
            // shell 进程的 binder 线程没有 Looper，而 createVirtualDisplay 会检查它 ⇒ 这里先 prepare。
            if (Looper.myLooper() == null) Looper.prepare();
            Handler owner = ensureLooper();
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            ImageReader boundReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3);
            reader = boundReader;
            resetFrameSourceLocked(UUID.randomUUID().toString());
            imageSnapshots = new VdImageSnapshotter(sourceEpoch, boundReader, owner,
                    snapshotOptions, snapshot -> {
                        synchronized (VdVirtualDisplayService.this) {
                            if (running && reader == boundReader && externalSurface == null) {
                                lastFrameBytes = snapshot.jpegBytes();
                                lastFrameAt = System.currentTimeMillis();
                                frames.incrementAndGet();
                            }
                        }
                    });
            vd = createVirtualDisplayCompat(dm, boundReader);
            if (vd == null) { releaseDisplayOnly(); return "ERR createVirtualDisplay=null"; }
            attachedWidth=width; attachedHeight=height; attachedDpi=dpi;
            running = true;
            // HTTP 只是**可选**（给 viewhost / 外部客户端用）。端口被占（真机踩过 EADDRINUSE）
            // 不能让整个 start() 失败 —— Binder 路径才是主通路，虚拟屏已经建好了。
            try {
                startHttp();
            } catch (Throwable httpError) {
                android.util.Log.w("VdDisplay", "HTTP 未启动（不影响 Binder 通路）: " + httpError);
            }
            return "OK " + vd.getDisplay().getDisplayId();
        } catch (Throwable t) {
            releaseDisplayOnly();
            android.util.Log.e("VdDisplay", "start failed", t);
            return "ERR " + t;
        }
    }


    /* ---------------- 路线 A：外部 Surface 直通（画中画） ---------------- */

    private volatile android.view.Surface externalSurface;
    private String surfaceOwner="";
    private volatile int attachedWidth = 0;
    private volatile int attachedHeight = 0;
    private volatile int attachedDpi = 0;

    /**
     * 用调用方给的 Surface 建虚拟屏（零拷贝直通）。
     * 必须带 VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH，否则后续注入到这块 display 的 MotionEvent 会被丢（文档坑 #3）。
     */
    public synchronized String attachSurface(android.view.Surface surface,int w,int h,int dpi) throws android.os.RemoteException {
        return attachOwnedSurface(surface,w,h,dpi,"legacy");
    }
    public synchronized String attachOwnedSurface(android.view.Surface surface,int w,int h,int dpi,String owner) throws android.os.RemoteException {
        try {
            if(owner==null || owner.isEmpty() || owner.length()>160) { releaseIncoming(surface); return "ERR invalid-owner"; }
            if (surface == null || !surface.isValid()) { releaseIncoming(surface); return "ERR surface-invalid"; }
            if (w<=0 || h<=0 || w>8192 || h>8192 || (long)w*h>16777216L || dpi<=0 || dpi>1600) {
                releaseIncoming(surface); return "ERR invalid-display-size";
            }
            // 修法 C（交接文档 §4.6.3）：已经有一块屏就**只换输出 Surface**，不销毁 VirtualDisplay，
            // 这样上一次失败/重建不会把屏上的 App 弄丢（实测失败 pip 后 vdgrab 变成 1170B 纯黑就是这个原因）。
            if (vd != null) {
                try {
                    if(touchDisplay>=0 && touchDownTime>0) {
                        injectTouch(touchDisplay,MotionEvent.ACTION_CANCEL,0,0,touchDownTime,SystemClock.uptimeMillis());
                        touchDisplay=-1; touchDownTime=0;
                    }
                    if (attachedWidth!=w || attachedHeight!=h || attachedDpi!=dpi) vd.resize(w,h,dpi);
                    android.view.Surface previous=externalSurface;
                    vd.setSurface(surface);
                    if(previous!=null && previous!=surface) previous.release();
                    retireImageSourceLocked();
                    externalSurface = surface; surfaceOwner=owner;
                    attachedWidth=w; attachedHeight=h; attachedDpi=dpi;
                    resetFrameSourceLocked(UUID.randomUUID().toString());
                    running = true;
                    startTaskRedirector(vd.getDisplay().getDisplayId());
                    android.util.Log.i("VdDisplay", "attachSurface 复用 displayId=" + vd.getDisplay().getDisplayId());
                    return "OK " + vd.getDisplay().getDisplayId();
                } catch (Throwable reuseError) {
                    android.util.Log.w("VdDisplay", "setSurface 复用失败，退回重建: " + reuseError);
                }
            }
            releaseDisplayOnly();
            vd = createVirtualDisplayOnSurface(surface, w, h, dpi);
            if (vd == null) { releaseIncoming(surface); return "ERR createVirtualDisplay=null"; }
            externalSurface = surface; surfaceOwner=owner;
            resetFrameSourceLocked(UUID.randomUUID().toString());
            attachedWidth=w; attachedHeight=h; attachedDpi=dpi;
            running = true;
            android.util.Log.i("VdDisplay", "attachSurface ok displayId=" + vd.getDisplay().getDisplayId() + " " + w + "x" + h + "@" + dpi);
            startTaskRedirector(vd.getDisplay().getDisplayId());
            return "OK " + vd.getDisplay().getDisplayId();
        } catch (Throwable t) {
            if(externalSurface==surface) releaseDisplayOnly(); else releaseIncoming(surface);
            android.util.Log.e("VdDisplay", "attachSurface failed", t);
            return "ERR " + t;
        }
    }

    public synchronized String detachOwnedSurface(String owner) throws android.os.RemoteException {
        if(!surfaceOwner.equals(owner)) return "ERR owner-expired";
        return detachSurface();
    }
    public synchronized String touchOwned(String owner,int action,int displayId,int x,int y,long time) throws android.os.RemoteException {
        if(!surfaceOwner.equals(owner)) return "ERR owner-expired";
        switch(action) {
            case MotionEvent.ACTION_DOWN: return touchBegin(displayId,x,y,time);
            case MotionEvent.ACTION_MOVE: return touchMove(displayId,x,y,time);
            case MotionEvent.ACTION_UP: return touchEnd(displayId,x,y,time);
            case MotionEvent.ACTION_CANCEL: return touchCancel(displayId,x,y,time);
            default: return "ERR invalid-touch-action";
        }
    }
    public synchronized String pushOwnedJpeg(String owner,byte[] jpeg) throws android.os.RemoteException {
        if (externalSurface == null || !surfaceOwner.equals(owner)) return "ERR owner-expired";
        return publishExternalJpeg(jpeg, Source.EXTERNAL_JPEG, SystemClock.uptimeMillis()) != null
                ? "OK" : "ERR VD_FRAME_NO_FRAME";
    }
    @Override public synchronized Bundle pushOwnedJpegFrame(String owner, byte[] jpeg, long observedUptimeMs) {
        Bundle result = new Bundle();
        if (externalSurface == null || !surfaceOwner.equals(owner)) return result;
        VdFrameMetadata published = publishExternalJpeg(jpeg, Source.PIXEL_COPY, observedUptimeMs);
        if (published != null) {
            result.putString("epoch", published.epoch);
            result.putLong("sequence", published.sequence);
        }
        return result;
    }

    private void releaseIncoming(android.view.Surface surface) {
        if(surface!=null && surface!=externalSurface) try { surface.release(); } catch(Throwable ignored) { }
    }

    public synchronized String detachSurface() throws android.os.RemoteException {
        stopTaskRedirector();
        releaseDisplayOnly();
        externalSurface = null;
        running = false;
        android.util.Log.i("VdDisplay", "detachSurface");
        return "OK";
    }

    /** PixelCopy 推回来的帧：让 /shot 与 vdgrab 在直通模式下依然可用。 */
    public synchronized void pushJpeg(byte[] jpeg) throws android.os.RemoteException {
        if ("legacy".equals(surfaceOwner)) {
            publishExternalJpeg(jpeg, Source.EXTERNAL_JPEG, SystemClock.uptimeMillis());
        }
    }

    private VdFrameMetadata publishExternalJpeg(byte[] jpeg, Source source, long observedUptimeMs) {
        if (jpeg == null || jpeg.length == 0 || !running || vd == null || externalSurface == null
                || sourceEpoch == null) return null;
        VdFrameMetadata metadata = new VdFrameMetadata(sourceEpoch, ++externalSequence,
                vd.getDisplay().getDisplayId(), source, observedUptimeMs, 0);
        externalFrame = new ExportFrame(jpeg, metadata, Disposition.EXTERNAL_CACHED);
        lastFrameBytes = jpeg.length;
        lastFrameAt = System.currentTimeMillis();
        frames.incrementAndGet();
        return metadata;
    }

    private void resetFrameSourceLocked(String epoch) {
        sourceEpoch = epoch;
        externalSequence = 0;
        externalFrame = null;
        lastFrameBytes = 0;
        lastFrameAt = 0;
    }

    /** Revoke the reader now and leave ImageReader cleanup to its owner. */
    private void retireImageSourceLocked() {
        VdImageSnapshotter retired = imageSnapshots;
        ImageReader retiredReader = reader;
        imageSnapshots = null;
        reader = null;
        try {
            if (retired != null) retired.close();
            else if (retiredReader != null) retiredReader.close();
        } catch (RuntimeException error) {
            android.util.Log.w("VdDisplay", "snapshot cleanup failed", error);
        }
    }

    /** 只释放屏幕，不动 HTTP（attachSurface 里用；stop() 才连 HTTP 一起关）。 */
    private void releaseDisplayOnly() {
        running = false;
        retireImageSourceLocked();
        try { if (vd != null) vd.release(); } catch (Throwable ignored) { }
        vd = null;
        android.view.Surface oldSurface=externalSurface;
        externalSurface=null; surfaceOwner="";
        try { if(oldSurface!=null) oldSurface.release(); } catch(Throwable ignored) { }
        attachedWidth=0; attachedHeight=0; attachedDpi=0;
        resetFrameSourceLocked(null);
        touchDownTime=0; touchDisplay=-1;
    }

    /** 反射 DisplayManagerGlobal 建屏到指定 Surface（沿用 createVirtualDisplayCompat 的伪装 Context 方案）。 */
    private android.hardware.display.VirtualDisplay createVirtualDisplayOnSurface(
            android.view.Surface out, int w, int h, int dpi) throws Throwable {
        // 不要再加 1<<5：交接文档说的 VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH 在本 SDK 取不到，
        // 手写 32 会被 DisplayManagerService 当成 SHOW_WHEN_LOCKED_INSECURE，与 PUBLIC 冲突 ⇒
        //   IllegalArgumentException: Public display must not be marked as SHOW_WHEN_LOCKED_INSECURE
        // 实测（K40 / Android 17）不带它也能建屏；注入走 shell input -d <id>，不依赖该 flag。
        int flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY;
        Class<?> configClass = Class.forName("android.hardware.display.VirtualDisplayConfig");
        Class<?> builderClass = Class.forName("android.hardware.display.VirtualDisplayConfig$Builder");
        Object builder = builderClass.getConstructor(String.class, int.class, int.class, int.class)
                .newInstance("vd2", w, h, dpi);
        builderClass.getMethod("setSurface", android.view.Surface.class).invoke(builder, out);
        builderClass.getMethod("setFlags", int.class).invoke(builder, flags);
        Object config = builderClass.getMethod("build").invoke(builder);
        Class<?> globalClass = Class.forName("android.hardware.display.DisplayManagerGlobal");
        Object global = globalClass.getMethod("getInstance").invoke(null);
        java.lang.reflect.Method create = globalClass.getMethod("createVirtualDisplay",
                Context.class,
                android.media.projection.MediaProjection.class,
                configClass,
                Class.forName("android.hardware.display.VirtualDisplay$Callback"),
                java.util.concurrent.Executor.class);
        return (android.hardware.display.VirtualDisplay) create.invoke(global, ctx, null, config, null, null);
    }


    /* ---------------- 方案 B：把跑到物理屏的 task 搬回虚拟屏（§4.22） ---------------- */

    private volatile TaskRedirector redirector;
    private static final String SELF_PACKAGE = "com.jdkshen.aijspro";

    /**
     * 虚拟屏里的 App 内部 startActivity 默认落在 display 0（多 display 经典问题，§4.21.4）。
     * 这里用 shell 身份（uid 2000，不受 hiddenapi 限流）轮询 task 列表，把非自己/非桌面的 task
     * 搬到目标 display。400ms 轮询：会看到物理屏闪一下再回来（彻底的方案要 registerTaskStackListener）。
     */
    private void startTaskRedirector(int targetDisplayId) {
        stopTaskRedirector();
        TaskRedirector worker = new TaskRedirector(targetDisplayId);
        redirector = worker;
        worker.start();
    }

    private void stopTaskRedirector() {
        TaskRedirector worker = redirector;
        redirector = null;
        if (worker != null) { worker.running = false; worker.interrupt(); }
    }

    private static final class TaskRedirector extends Thread {
        private static final int MAX_TASKS = 100;
        private static final long POLL_MS = 400L;
        private final int target;
        volatile boolean running = true;

        TaskRedirector(int target) {
            super("vd-task-redirect");
            setDaemon(true);
            this.target = target;
        }

        @Override
        public void run() {
            Object iatm;
            java.lang.reflect.Method getTasks;
            java.lang.reflect.Method moveTask;
            String homePackage;
            try {
                Class<?> atmClass = Class.forName("android.app.ActivityTaskManager");
                iatm = atmClass.getMethod("getService").invoke(null);
                if (iatm == null) { android.util.Log.w("VdDisplay", "redirect: getService null"); return; }
                // 方法名对不上时把真实签名打出来（§4.29.7），下次直接照抄。
                dumpTaskManagerMethods(iatm);
                // dump 出来的真实签名（1599 实测）：IActivityTaskManager 没有 getTasks[int]，
                // 有 getRecentTasks(int maxNum, int flags, int userId)。
                getTasks = iatm.getClass().getMethod("getRecentTasks", int.class, int.class, int.class);
                // dump 实测（1600）：没有 moveTaskToDisplay(int,int,boolean)，
                // 正确的是 moveRootTaskToDisplay(int taskId, int displayId)（两参，无 onTop）。
                moveTask = iatm.getClass().getMethod("moveRootTaskToDisplay", int.class, int.class);
                homePackage = resolveHomePackage();
            } catch (Throwable error) {
                android.util.Log.w("VdDisplay", "redirect: hidden api unavailable: " + error);
                return;
            }
            android.util.Log.i("VdDisplay", "redirect started target=" + target + " home=" + homePackage);
            while (running) {
                try {
                    Object list = getTasks.invoke(iatm, MAX_TASKS, 0 /* RECENT_IGNORE_UNAVAILABLE */, 0 /* userId */);
                    if (list instanceof java.util.List) {
                        for (Object item : (java.util.List<?>) list) {
                            if (item == null) continue;
                            Class<?> cls = item.getClass();
                            int taskId = (Integer) cls.getMethod("taskId").invoke(item);
                            int displayId;
                            try { displayId = (Integer) cls.getMethod("displayId").invoke(item); } catch (Throwable ignored) { continue; }
                            if (displayId == target) continue;
                            String pkg = null;
                            try {
                                Object top = cls.getMethod("topActivity").invoke(item);
                                if (top != null) {
                                    Object name = top.getClass().getMethod("getPackageName").invoke(top);
                                    if (name != null) pkg = name.toString();
                                }
                            } catch (Throwable ignored) { }
                            if (pkg == null || SELF_PACKAGE.equals(pkg) || pkg.equals(homePackage)) continue;
                            if (!running) return;
                            moveTask.invoke(iatm, taskId, target);
                            android.util.Log.i("VdDisplay", "redirect task=" + taskId + " pkg=" + pkg + " " + displayId + " -> " + target);
                        }
                    }
                } catch (Throwable error) {
                    android.util.Log.w("VdDisplay", "redirect iteration failed: " + error);
                }
                try { Thread.sleep(POLL_MS); } catch (InterruptedException stop) { return; }
            }
            android.util.Log.i("VdDisplay", "redirect stopped");
        }

        /** 把 IActivityTaskManager 里与 task/display 相关的方法签名全打出来（只在启动时打一次）。 */
        private static void dumpTaskManagerMethods(Object iatm) {
            try {
                for (java.lang.reflect.Method method : iatm.getClass().getMethods()) {
                    String name = method.getName();
                    if (!name.contains("ask") && !name.contains("move") && !name.contains("isplay")) continue;
                    android.util.Log.i("VdDisplay", "IATM method: " + name + java.util.Arrays.toString(method.getParameterTypes()));
                }
            } catch (Throwable error) {
                android.util.Log.w("VdDisplay", "dump IATM methods failed: " + error);
            }
        }

        /** 桌面包名：优先用公开 API 查，失败回落到常见桌面名（别写死 AOSP）。 */
        private static String resolveHomePackage() {
            try {
                android.content.Intent home = new android.content.Intent(android.content.Intent.ACTION_MAIN);
                home.addCategory(android.content.Intent.CATEGORY_HOME);
                android.content.Context context = shellContext();
                if (context != null) {
                    // 公开 API（AppGlobals 是 @hide，release javac 会编不过 —— 踩过）。
                    android.content.pm.ResolveInfo info = context.getPackageManager().resolveActivity(home, 0);
                    if (info != null && info.activityInfo != null) return info.activityInfo.packageName;
                }
            } catch (Throwable ignored) { }
            return "com.miui.home";
        }
    }


    /* ---------------- 实时三段式触摸（§4.39） ---------------- */

    private volatile long touchDownTime = 0L;
    private volatile int touchDisplay = -1;
    private android.hardware.input.InputManager inputManager;
    private java.lang.reflect.Method injectInputMethod, eventDisplayMethod;

    public synchronized String touchBegin(int displayId, int x, int y, long downTime) throws android.os.RemoteException {
        if (vd==null || vd.getDisplay().getDisplayId()!=displayId) return "ERR display-not-owned";
        if (touchDisplay>=0) injectTouch(touchDisplay,MotionEvent.ACTION_CANCEL,x,y,touchDownTime,SystemClock.uptimeMillis());
        touchDownTime=downTime>0?downTime:SystemClock.uptimeMillis(); touchDisplay=displayId;
        return injectTouch(displayId,MotionEvent.ACTION_DOWN,x,y,touchDownTime,touchDownTime);
    }
    public synchronized String touchMove(int displayId, int x, int y, long eventTime) throws android.os.RemoteException {
        return touchEdge(displayId,MotionEvent.ACTION_MOVE,x,y,eventTime);
    }
    public synchronized String touchEnd(int displayId, int x, int y, long eventTime) throws android.os.RemoteException {
        return touchEdge(displayId,MotionEvent.ACTION_UP,x,y,eventTime);
    }
    public synchronized String touchCancel(int displayId, int x, int y, long eventTime) throws android.os.RemoteException {
        return touchEdge(displayId,MotionEvent.ACTION_CANCEL,x,y,eventTime);
    }
    private String touchEdge(int displayId,int action,int x,int y,long eventTime) {
        if(vd==null || vd.getDisplay().getDisplayId()!=displayId || touchDisplay!=displayId || touchDownTime<=0)
            return "ERR gesture-not-active";
        long when=Math.max(touchDownTime,eventTime>0?eventTime:SystemClock.uptimeMillis());
        String result=injectTouch(displayId,action,x,y,touchDownTime,when);
        if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL) { touchDisplay=-1; touchDownTime=0; }
        return result;
    }

    /** injectInputEvent(ASYNC) 代替 fork input 进程：单次 97ms -> <5ms。 */
    @android.annotation.SuppressLint("BlockedPrivateApi")
    private String injectTouch(int displayId, int action, int x, int y, long downTime, long eventTime) {
        MotionEvent event=null;
        try {
            event=MotionEvent.obtain(downTime,eventTime,action,(float)x,(float)y,0);
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            setEventDisplayId(event,displayId);
            if(inputManager==null) inputManager=(android.hardware.input.InputManager)ctx.getSystemService(Context.INPUT_SERVICE);
            if(inputManager==null) return "ERR no-input-manager";
            if(injectInputMethod==null) injectInputMethod=Class.forName("android.hardware.input.InputManager")
                .getMethod("injectInputEvent",Class.forName("android.view.InputEvent"),int.class);
            return Boolean.TRUE.equals(injectInputMethod.invoke(inputManager,event,0))?"OK":"ERR inject-rejected";
        } catch(Throwable error) {
            android.util.Log.w("VdTouch","inject failed: "+error);
            return "ERR "+error.getClass().getSimpleName();
        } finally { if(event!=null) event.recycle(); }
    }

    /** Never silently inject into the default display when the hidden display setter fails. */
    @android.annotation.SuppressLint("BlockedPrivateApi")
    private void setEventDisplayId(MotionEvent event,int displayId) throws Exception {
        if(eventDisplayMethod==null) {
            eventDisplayMethod=Class.forName("android.view.InputEvent").getDeclaredMethod("setDisplayId",int.class);
            eventDisplayMethod.setAccessible(true);
        }
        eventDisplayMethod.invoke(event,displayId);
    }
    private static final class ExportFrame {
        final byte[] jpeg;
        final VdFrameMetadata metadata;
        final Disposition disposition;

        ExportFrame(byte[] jpeg, VdFrameMetadata metadata, Disposition disposition) {
            this.jpeg = jpeg;
            this.metadata = metadata;
            this.disposition = disposition;
        }
    }

    /**
     * null epoch permits external cache (HTTP and legacy Binder).
     * An empty epoch requires ImageReader; a specific epoch requires a recent PiP receipt.
     */
    private ExportFrame readJpegForExport(String expectedEpoch, long minimumSequence) throws IOException {
        final VdImageSnapshotter selected;
        synchronized (this) {
            if (!running || vd == null) throw new IOException("VD_FRAME_SOURCE_CHANGED");
            boolean needsPreviewReceipt = expectedEpoch != null && !expectedEpoch.isEmpty();
            if (needsPreviewReceipt && (externalSurface == null || !expectedEpoch.equals(sourceEpoch))) {
                throw new IOException("VD_FRAME_SOURCE_CHANGED");
            }
            if (externalSurface != null) {
                if ("".equals(expectedEpoch)) throw new IOException("VD_FRAME_PREVIEW_NOT_READY");
                ExportFrame frame = externalFrame;
                if (frame == null) throw new IOException("VD_FRAME_NO_FRAME");
                if (expectedEpoch == null) return frame;
                if (!frame.metadata.isAtLeast(expectedEpoch, minimumSequence)) {
                    throw new IOException("VD_FRAME_SOURCE_CHANGED");
                }
                // A concurrent copy from the same lease may have published a newer JPEG.
                // Only the exact receipt is marked as this request's PixelCopy result.
                Disposition disposition = frame.metadata.sequence == minimumSequence
                        ? Disposition.PIXEL_COPY_COMPLETED : Disposition.EXTERNAL_CACHED;
                return new ExportFrame(frame.jpeg, frame.metadata, disposition);
            }
            selected = imageSnapshots;
            if (selected == null) throw new IOException("VD_FRAME_NO_FRAME");
        }

        VdImageSnapshotter.Read read = selected.readLatest();
        if (read.error != null) throw new IOException(read.error);
        LatestFramePump.Snapshot snapshot = read.snapshot;
        byte[] jpeg = snapshot.copyJpeg();
        synchronized (this) {
            if (!running || vd == null || selected != imageSnapshots || !snapshot.epoch.equals(sourceEpoch)) {
                throw new IOException("VD_FRAME_SOURCE_CHANGED");
            }
            VdFrameMetadata metadata = new VdFrameMetadata(snapshot.epoch, snapshot.sequence,
                    vd.getDisplay().getDisplayId(), Source.IMAGE_READER,
                    snapshot.observedUptimeMillis, snapshot.sourceTimestampNanos);
            return new ExportFrame(jpeg, metadata, Disposition.valueOf(read.disposition));
        }
    }

    @Override public Bundle exportJpeg(String path, String expectedEpoch, long minimumSequence) {
        Bundle result = new Bundle();
        try {
            ExportFrame frame = readJpegForExport(expectedEpoch == null ? "" : expectedEpoch, minimumSequence);
            String savedPath = path == null || path.isEmpty() ? null : writeExport(frame, path);
            result.putString("result", success(frame, savedPath));
            Bundle fields = new Bundle();
            for (Map.Entry<String, Object> item : frame.metadata.fields(frame.disposition).entrySet()) {
                Object value = item.getValue();
                String key = item.getKey();
                if (value instanceof Long) fields.putLong(key, (Long) value);
                else if (value instanceof Integer) fields.putInt(key, (Integer) value);
                else if (value instanceof Boolean) fields.putBoolean(key, (Boolean) value);
                else fields.putString(key, (String) value);
            }
            result.putBundle("frame", fields);
        } catch (IOException error) {
            result.putString("result", "ERR " + error.getMessage());
        }
        return result;
    }

    private static String success(ExportFrame frame, String path) {
        return "OK " + frame.jpeg.length + (path == null ? "" : " " + path);
    }

    /** AIDL 里的 grab()：只回一帧的字节数（不传数据，省 Binder 缓冲）。 */
    public String grab() throws android.os.RemoteException {
        try {
            return success(readJpegForExport(null, 0), null);
        } catch (IOException error) {
            return "ERR " + error.getMessage();
        }
    }

    /**
     * 状态（Binder 直连版，不依赖 HTTP 端口）：
     *   {"ok":true,"displayId":15,"width":720,"height":1591,"dpi":320,"frames":12,"frameBytes":61821}
     */
    public synchronized String status() throws android.os.RemoteException {
        try {
            org.json.JSONObject json = new org.json.JSONObject();
            json.put("ok", vd != null);
            json.put("displayId", vd == null ? -1 : vd.getDisplay().getDisplayId());
            // 直通模式用 attach 时传的尺寸（虚拟屏真实尺寸），否则回落到构造参数。
            json.put("width", attachedWidth > 0 ? attachedWidth : width);
            json.put("height", attachedHeight > 0 ? attachedHeight : height);
            json.put("dpi", attachedDpi > 0 ? attachedDpi : dpi);
            json.put("frames", frames.get());
            json.put("frameBytes", lastFrameBytes);
            json.put("lastFrameAgoMs", lastFrameAt == 0 ? -1 : (System.currentTimeMillis() - lastFrameAt));
            return json.toString();
        } catch (Throwable t) {
            return "ERR " + t;
        }
    }

    /** 把最近一帧 JPEG 落盘（Binder 直传，不经 HTTP）。返回 "OK <bytes> <path>" 或 "ERR …"。 */
    public String saveJpeg(String path) throws android.os.RemoteException {
        try {
            ExportFrame frame = readJpegForExport(null, 0);
            return success(frame, writeExport(frame, path));
        } catch (IOException error) {
            return "ERR " + error.getMessage();
        }
    }

    private String writeExport(ExportFrame frame, String path) throws IOException {
        File temporary = null;
        try {
            File target = new File(path).getAbsoluteFile();
            File parent = target.getParentFile();
            if (parent == null || (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory())) {
                throw new IOException("cannot create screenshot output directory");
            }
            temporary = File.createTempFile(".vd-shot-", ".jpg.part", parent);
            try (FileOutputStream out = new FileOutputStream(temporary)) {
                out.write(frame.jpeg);
            }
            // 文件由 shell 进程创建，应用 UID 也需要读取权限。
            boolean chmodOk = temporary.setReadable(true, false);
            synchronized (this) {
                if (!running || !frame.metadata.epoch.equals(sourceEpoch)) {
                    throw new IOException("VD_FRAME_SOURCE_CHANGED");
                }
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            }
            temporary = null;
            android.util.Log.i("VdDisplay", "saveJpeg chmod-readable=" + chmodOk + " " + target.getAbsolutePath());
            return target.getAbsolutePath();
        } catch (Exception error) {
            android.util.Log.e("VdDisplay", "saveJpeg failed: " + path, error);
            if ("VD_FRAME_SOURCE_CHANGED".equals(error.getMessage())) {
                throw new IOException("VD_FRAME_SOURCE_CHANGED", error);
            }
            throw new IOException("VD_FRAME_WRITE_FAILED: " + error.getMessage(), error);
        } finally {
            if (temporary != null && !temporary.delete()) {
                android.util.Log.w("VdDisplay", "could not remove screenshot temporary file");
            }
        }
    }

    public synchronized String stop() throws android.os.RemoteException {
        running=false;
        stopTaskRedirector();
        try { if(server!=null) server.close(); } catch(Throwable ignored) { }
        server=null;
        releaseDisplayOnly();
        return "OK";
    }

    /** Shizuku 销毁钩子：stop() 现在声明了 RemoteException，这里兜住（销毁失败不影响进程退出）。 */
    public void destroy() {
        try { stop(); } catch (Throwable ignored) { }
    }

    /* ---------------- 输入注入：走 shell `input -d <displayId>` ---------------- */
    // 原实现用 android.hardware.input.IInputManager / INJECT_INPUT_EVENT_MODE_ASYNC —— 那是 @hide，
    // 编译不过（not in public SDK）。我们本来就跑在 shell uid，直接 `input -d <id>` 更简单也更稳。

    private String displayIdText() {
        try { return vd == null ? "" : String.valueOf(vd.getDisplay().getDisplayId()); }
        catch (Throwable t) { return ""; }
    }

    private String shell(String command) {
        try {
            ProcessBuilder builder = new ProcessBuilder("/system/bin/sh", "-c", command);
            builder.redirectErrorStream(true);
            Process process = builder.start();
            java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int read;
            while ((read = process.getInputStream().read(chunk)) > 0) buffer.write(chunk, 0, read);
            process.waitFor();
            String text = new String(buffer.toByteArray(), "UTF-8").trim();
            return text.isEmpty() ? "OK" : text;
        } catch (Throwable t) {
            android.util.Log.e("VdDisplay", "shell fail: " + command + " -> " + t);
            return "ERR " + t;
        }
    }

    public String tap(int x, int y) throws android.os.RemoteException {
        String id = displayIdText();
        if (id.isEmpty()) return "ERR no-display";
        return shell("input -d " + id + " tap " + x + " " + y);
    }

    public String swipe(int x1, int y1, int x2, int y2, int ms) throws android.os.RemoteException {
        String id = displayIdText();
        if (id.isEmpty()) return "ERR no-display";
        return shell("input -d " + id + " swipe " + x1 + " " + y1 + " " + x2 + " " + y2 + " " + ms);
    }

    public String key(String k) throws android.os.RemoteException {
        String id = displayIdText();
        if (id.isEmpty()) return "ERR no-display";
        String code = "home".equals(k) ? "KEYCODE_HOME"
                : "enter".equals(k) ? "KEYCODE_ENTER"
                : "del".equals(k) ? "KEYCODE_DEL"
                : "KEYCODE_BACK";
        return shell("input -d " + id + " keyevent " + code);
    }

    /* ---------------- HTTP ---------------- */

    private void startHttp() throws Exception {
        if(server!=null && !server.isClosed()) return;
        final ServerSocket listening=new ServerSocket(port);
        server=listening;
        Thread thread=new Thread(() -> {
            while(!listening.isClosed()) {
                try {
                    Socket socket=listening.accept();
                    Thread client=new Thread(() -> serve(socket),"vd-http-client"); client.setDaemon(true); client.start();
                } catch(Throwable error) {
                    if(listening.isClosed()) return;
                    android.util.Log.w("VdDisplay","http accept failed: "+error);
                    return;
                }
            }
        },"vd-http");
        thread.setDaemon(true); thread.start();
    }

    private void serve(Socket s) {
        try {
            InputStream in = s.getInputStream();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int c, last = 0;
            while (last != 0x0d0a0d0a && (c = in.read()) >= 0) {
                head.write(c); last = (last << 8) | c;
            }
            String h = new String(head.toByteArray(), "UTF-8");
            String[] lines = h.split("\r\n");
            String[] first = lines.length > 0 ? lines[0].split(" ") : new String[]{"GET", "/"};
            String path = first.length > 1 ? first[1] : "/";
            int len = 0;
            for (String l : lines) {
                if (l.toLowerCase().startsWith("content-length:")) {
                    try { len = Integer.parseInt(l.substring(15).trim()); } catch (Throwable ignored) { }
                }
            }
            byte[] body = new byte[len];
            int read = 0;
            while (read < len) {
                int n = in.read(body, read, len - read);
                if (n <= 0) break;
                read += n;
            }
            String js = new String(body, "UTF-8");
            if (path.startsWith("/shot")) {
                serveShot(s);
            } else if (path.startsWith("/status")) {
                reply(s,200,"application/json",status().getBytes("UTF-8"));
            } else if (path.startsWith("/display/stop")) {
                stop();
                reply(s, 200, "application/json", "{\"ok\":true}".getBytes("UTF-8"));
            } else if (path.startsWith("/input/tap")) {
                reply(s, 200, "application/json", ("{\"result\":\"" + tap(i(js, "x"), i(js, "y")) + "\"}").getBytes("UTF-8"));
            } else if (path.startsWith("/input/swipe")) {
                int ms = i(js, "ms"); if (ms <= 0) ms = 300;
                reply(s, 200, "application/json", ("{\"result\":\"" + swipe(i(js, "x1"), i(js, "y1"), i(js, "x2"), i(js, "y2"), ms) + "\"}").getBytes("UTF-8"));
            } else if (path.startsWith("/input/key")) {
                reply(s, 200, "application/json", ("{\"result\":\"" + key(str(js, "key", "back")) + "\"}").getBytes("UTF-8"));
            } else {
                reply(s, 404, "application/json", "{\"error\":\"not found\"}".getBytes("UTF-8"));
            }
        } catch (Throwable ignored) {
        } finally {
            try { s.close(); } catch (Throwable ignored) { }
        }
    }

    private void serveShot(Socket socket) {
        try {
            ExportFrame frame = readJpegForExport(null, 0);
            String headers = SHOT_CACHE_HEADERS + frame.metadata.httpHeaders(frame.disposition);
            reply(socket, 200, "image/jpeg", frame.jpeg, headers);
        } catch (IOException error) {
            String code = error.getMessage();
            int status;
            switch (code) {
                case "VD_FRAME_NO_FRAME":
                case "VD_FRAME_SOURCE_CHANGED":
                case "VD_FRAME_BUSY":
                    status = 503;
                    break;
                case "VD_FRAME_TIMEOUT":
                    status = 504;
                    break;
                default:
                    status = 500;
            }
            byte[] body = ("{\"error\":" + org.json.JSONObject.quote(code) + "}").getBytes(StandardCharsets.UTF_8);
            reply(socket, status, "application/json", body, SHOT_CACHE_HEADERS);
        }
    }

    private static void reply(Socket s, int code, String type, byte[] data) {
        reply(s, code, type, data, "");
    }

    private static void reply(Socket s, int code, String type, byte[] data, String headers) {
        try {
            OutputStream o = s.getOutputStream();
            String head = "HTTP/1.1 " + code + " X\r\nContent-Type: " + type
                    + "\r\nContent-Length: " + data.length + "\r\n" + headers + "Connection: close\r\n\r\n";
            o.write(head.getBytes("UTF-8"));
            o.write(data);
            o.flush();
        } catch (Throwable ignored) { }
    }

    private static int i(String js, String k) {
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\"" + k + "\"\\s*:\\s*(-?\\d+)").matcher(js);
            return m.find() ? Integer.parseInt(m.group(1)) : 0;
        } catch (Throwable t) { return 0; }
    }

    private static String str(String js, String k, String def) {
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\"" + k + "\"\\s*:\\s*\"([^\"]*)\"").matcher(js);
            return m.find() ? m.group(1) : def;
        } catch (Throwable t) { return def; }
    }
}
