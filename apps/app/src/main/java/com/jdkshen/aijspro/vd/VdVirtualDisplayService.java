package com.jdkshen.aijspro.vd;

import android.content.Context;
import com.stardust.autojs.execution.ScriptDisplayKey;
import com.stardust.autojs.runtime.api.shizuku.ShellIdleGate;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Binder;
import android.os.ParcelFileDescriptor;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;

import com.jdkshen.aijspro.vd.VdFrameMetadata.Disposition;
import com.jdkshen.aijspro.vd.VdFrameMetadata.Source;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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
 *   POST /input/key     {key: back|home|enter|del|dpad_up|dpad_down|dpad_left|dpad_right|dpad_center}
 *
 * 所有请求必须带 X-VD-Token（status() 经 Binder 返回的 per-service 随机 token）；
 * Origin 请求一律 403，Host 必须是 127.0.0.1/localhost；header ≤ 8 KiB、body ≤ 64 KiB。
 */
public class VdVirtualDisplayService extends IVdVirtualDisplay.Stub {

    // Let Android retire the virtual display's own content instead of transferring
    // it to the user's foreground task. This flag is not in every SDK stub.
    private static final int DISPLAY_FLAGS = displayFlags();
    // Display creation and Display.getFlags() use different sets of constants.
    private static final int REQUEST_FOCUS = VdDisplayPolicy.focusFlags(
            flag(DisplayManager.class, "VIRTUAL_DISPLAY_FLAG_OWN_FOCUS"),
            flag(DisplayManager.class, "VIRTUAL_DISPLAY_FLAG_STEAL_TOP_FOCUS_DISABLED"));
    private static final int FOCUS = VdDisplayPolicy.focusFlags(
            flag(android.view.Display.class, "FLAG_OWN_FOCUS"),
            flag(android.view.Display.class, "FLAG_STEAL_TOP_FOCUS_DISABLED"));
    private static final int TRUSTED = flag(android.view.Display.class, "FLAG_TRUSTED");

    private static int flag(Class<?> type, String name) {
        try {
            return type.getField(name).getInt(null);
        } catch (ReflectiveOperationException | SecurityException unsupported) {
            return 0;
        }
    }

    private static int displayFlags() {
        int flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY;
        try {
            flags |= DisplayManager.class.getField("VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL")
                    .getInt(null);
        } catch (ReflectiveOperationException | SecurityException unsupported) {
            android.util.Log.w("VdDisplay", "Display content removal policy unavailable");
        }
        return flags;
    }

    // Only the Shizuku root owns the slot table. Each child is an independent
    // Binder with its own monitor, output lease, image reader and pointer stream.
    private final int slot;
    private final ShellIdleGate usage;
    private boolean held;
    private final boolean externalProcess;
    // External Shizuku guards its own service. The internal broker binds this once per session.
    private final int authorizedAppUid;
    private final VdVirtualDisplayService[] extraScreens;
    private boolean destroyed;
    private final Context ctx;
    private final int initialWidth, initialHeight, initialDpi, port;
    // All changes to the display, its size and its output lease hold this service's monitor.
    private VdSize attachedSize;

    private volatile DisplayLease vd;
    // A failed resize can fail twice: old release and rollback of the staged
    // display. Keep the latter addressable for the next stop/resize attempt.
    private DisplayLease pendingRollback;
    private HostRegistration host;
    private static final String SHOT_CACHE_HEADERS =
            "Cache-Control: no-store, no-cache, must-revalidate\r\nPragma: no-cache\r\n";
    private final VdImageSnapshotter.Options snapshotOptions;
    private ImageReader reader;
    private volatile VdImageSnapshotter imageSnapshots;
    // Armed only when switching back from a preview that already produced pixels.
    private CountDownLatch readerHandoff;
    // Guarded by the service monitor. Each source attachment has its own epoch.
    private String sourceEpoch;
    private long externalSequence;
    private ExportFrame externalFrame;
    private int lastFrameBytes;
    private long lastFrameObservedUptimeMs;
    private long frames;

   private ServerSocket server;
   private volatile boolean running;
    // Every request on the legacy loopback port must present this per-service secret.
    // It is only handed to this app over the dedicated AIDL call (never in status/HTTP replies).
    private final String httpToken;
    private static final int MAX_HTTP_CLIENTS = 16;
    private final java.util.concurrent.Semaphore httpClients =
            new java.util.concurrent.Semaphore(MAX_HTTP_CLIENTS);

    /**
     * Shizuku 11.0.3 用 Class.newInstance() 起服务 ⇒ **必须有 public 无参构造**（不认 (Context,Bundle)）。
     * 服务跑在 shell 进程里，没有现成 Context ⇒ 用 ActivityThread.systemMain() 拿 system context
     * （app_process 系工具的标准做法；拿不到就让 ctx 为 null，start() 会报明确的 ERR）。
     */
    public VdVirtualDisplayService() {
        this(shellContext(), null);
    }

    /** Called locally by the authenticated broker on its main looper, never via AIDL. */
    @androidx.annotation.Keep
    public static IBinder forInternalAdb(int appUid) {
        VdDisplayIdentity.requireBroker(android.os.Process.myUid(), appUid);
        return forInternalAdb(appUid, new ShellIdleGate());
    }

    @androidx.annotation.Keep
    public static IBinder forInternalAdb(int appUid, ShellIdleGate usage) {
        VdDisplayIdentity.requireBroker(android.os.Process.myUid(), appUid);
        Context base = shellContext();
        if (base == null) throw new IllegalStateException("VD_CONTEXT_UNAVAILABLE");
        return new VdVirtualDisplayService(base, null, appUid, usage);
    }

    // Only the Binder sender owns a temporary transport. A direct local invocation
    // hands ownership to its caller and must not recycle the returned pixels here.
    private final VdFrameReply<Runnable> streamReplies = new VdFrameReply<>(Runnable::run);

    @Override public boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags)
            throws android.os.RemoteException {
        if (authorizedAppUid != -1 && Binder.getCallingUid() != authorizedAppUid) {
            throw new SecurityException("内置 ADB 虚拟屏仅允许已绑定的应用 UID 访问");
        }
        if (code != TRANSACTION_readStreamFrame) return super.onTransact(code, data, reply, flags);
        // The generated Stub writes the Bundle synchronously. After that the Parcel
        // owns its FD or inline copy, including when the client is still decoding it.
        try (VdFrameReply<Runnable>.Scope ignored = streamReplies.begin()) {
            return super.onTransact(code, data, reply, flags);
        }
    }

    private static Context shellContext() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object thread = activityThread.getMethod("currentActivityThread").invoke(null);
            if (thread == null) thread = activityThread.getMethod("systemMain").invoke(null);
            return (Context) activityThread.getMethod("getSystemContext").invoke(thread);
        } catch (Throwable t) {
            android.util.Log.w("VdDisplay", "system context 获取失败: " + t);
            return null;
        }
    }

    public VdVirtualDisplayService(Context context, Bundle args) {
        this(context, args, -1, new ShellIdleGate());
    }

    private VdVirtualDisplayService(Context context, Bundle args, int authorizedAppUid, ShellIdleGate usage) {
        this.usage = usage;
        // Only a dedicated Shizuku UserService owns its process. Never exit the
        // app, a test instance, or the internal broker shared with shell jobs.
        int uid = android.os.Process.myUid();
        externalProcess = authorizedAppUid == -1 && context != null && (uid == 2000 || uid == 0);
        slot = 1;
        this.authorizedAppUid = authorizedAppUid;
        extraScreens = new VdVirtualDisplayService[MAX_SCREENS - 1];
        this.ctx = context;
        VdNativePixels.init(context, authorizedAppUid);
        initialWidth = args != null ? args.getInt("width", 0) : 0;
        initialHeight = args != null ? args.getInt("height", 0) : 0;
        initialDpi = args != null ? args.getInt("dpi", 0) : 0;
       this.port = authorizedAppUid != -1 ? -1 : args != null ? args.getInt("port", 17802) : 17802;
        httpToken = authorizedAppUid == -1 && port > 0 ? VdHttpAuth.newToken() : null;
       VdImageSnapshotter.Options options;
        try {
            options = readSnapshotOptions(args == null ? Bundle.EMPTY : args);
        } catch (IllegalArgumentException invalidOptions) {
            android.util.Log.w("VdDisplay", "VD_FRAME_INVALID_OPTIONS", invalidOptions);
            options = null;
        }
        snapshotOptions = options;
        if (externalProcess) {
            Handler main = new Handler(Looper.getMainLooper());
            main.postDelayed(new Runnable() {
                @Override public void run() {
                    if (usage.retireIfIdle()) destroy();
                    else main.postDelayed(this, 1000);
                }
            }, ShellIdleGate.TIMEOUT_MS);
        }
    }

    private VdVirtualDisplayService(VdVirtualDisplayService root, int slot) {
        this.slot = slot;
        usage = root.usage;
        externalProcess = false;
        authorizedAppUid = root.authorizedAppUid;
        extraScreens = null;
        ctx = root.ctx;
        initialWidth = root.initialWidth;
        initialHeight = root.initialHeight;
        initialDpi = root.initialDpi;
       snapshotOptions = root.snapshotOptions;
       port = -1;
        httpToken = null;
   }

    /** Rebinding a client to an existing service must retain the same screen identities. */
    @Override public synchronized IBinder screen(int requested) {
        if (destroyed) throw new IllegalStateException("VD_SERVICE_DESTROYED");
        if (requested == slot) return this;
        if (extraScreens == null || requested < 2 || requested > MAX_SCREENS) {
            throw new IllegalArgumentException("VD_INVALID_SLOT");
        }
        int index = requested - 2;
        if (extraScreens[index] == null) {
            extraScreens[index] = new VdVirtualDisplayService(this, requested);
        }
        return extraScreens[index];
    }

    private String displayName() {
        return slot == 1 ? "vd2" : "vd2-" + slot;
    }

    // Shizuku 11 has no non-daemon option. Tie the dedicated service to the
    // app's main process. The internal broker already monitors its own owner.
    @Override public synchronized boolean attachHost(IBinder owner) {
        if (!externalProcess || destroyed || owner == null || !owner.isBinderAlive()) return false;
        if (host != null) {
            if (host.owner == owner) return true;
            if (host.owner.isBinderAlive()) return false;
            // Its death notification may be queued. Never orphan screens if
            // registration of the replacement also fails.
        }
        HostRegistration registration = new HostRegistration(owner);
        try {
            owner.linkToDeath(registration, 0);
        } catch (android.os.RemoteException dead) {
            return false;
        }
        unlinkHostLocked();
        host = registration;
        return true;
    }

    private final class HostRegistration implements IBinder.DeathRecipient {
        final IBinder owner;

        HostRegistration(IBinder owner) { this.owner = owner; }

        @Override public void binderDied() {
            synchronized (VdVirtualDisplayService.this) {
                if (host == this) destroy();
            }
        }
    }

    private void unlinkHostLocked() {
        HostRegistration previous = host;
        host = null;
        if (previous != null) {
            try { previous.owner.unlinkToDeath(previous, 0); }
            catch (java.util.NoSuchElementException alreadyGone) { /* Death already delivered. */ }
        }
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

        HandlerThread worker = new HandlerThread("vd-looper-" + slot);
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

    // DisplayManager retains the context used to look up the service. Overriding
    // getPackageName() on an outer ContextWrapper does not change that cached context.
    // Obtain the manager from a real package context so the public API uses the
    // correct platform signature (Handler, Executor, or the older display arguments).
    static Context displayContext(Context base, int uid) {
        if (base == null) throw new IllegalStateException("VD_CONTEXT_UNAVAILABLE");
        // Root has no package of its own. Use the original context and let Android
        // decide whether it supports a root display without a registered package.
        if (uid == 0) return base;
        String[] packages = null;
        try {
            packages = base.getPackageManager().getPackagesForUid(uid);
        } catch (RuntimeException unavailable) {
            android.util.Log.w("VdDisplay", "Cannot enumerate display owner uid=" + uid, unavailable);
        }
        return VdDisplayIdentity.resolveOwner(base, uid, packages);
    }

    // Some platform contexts inherit their parent's AppOps attribution even after
    // createPackageContext(). Only after an explicit package/UID rejection, request
    // a standalone context for the SAME resource-only package, without a parent.
    private static Context independentDisplayContext(Context owner) {
        String name = owner.getPackageName();
        try {
            Class<?> threadClass = Class.forName("android.app.ActivityThread");
            Object thread = threadClass.getMethod("currentActivityThread").invoke(null);
            if (thread == null) return null;
            Object loaded = threadClass.getMethod("peekPackageInfo", String.class, boolean.class)
                    .invoke(thread, name, false);
            if (loaded == null) return null;
            java.lang.reflect.Method create = Class.forName("android.app.ContextImpl")
                    .getDeclaredMethod("createAppContext", threadClass, Class.forName("android.app.LoadedApk"));
            create.setAccessible(true);
            Context fresh = (Context) create.invoke(null, thread, loaded);
            if (fresh == null || (android.os.Build.VERSION.SDK_INT >= 29
                    && !name.equals(fresh.getOpPackageName()))) return null;
            return fresh;
        } catch (ReflectiveOperationException | RuntimeException unsupported) {
            android.util.Log.w("VdDisplay", "Independent owner context unavailable", unsupported);
            return null;
        }
    }

    // One callback per creation attempt, independent of the slot, id and
    // changing reader/surface epochs. A delayed stop cannot retire a successor.
    class DisplayLease extends VirtualDisplay.Callback {
        private VirtualDisplay handle;
        private final int requestedRefreshRate;

        DisplayLease() { this(0); }
        DisplayLease(int requestedRefreshRate) { this.requestedRefreshRate = requestedRefreshRate; }

        // Display policy, not application-rendered FPS. A vendor may round a request.
        float refreshRate() {
            if (handle == null) return -1f;
            try {
                float rate = handle.getDisplay().getRefreshRate();
                return rate > 0 && Float.isFinite(rate) ? rate : -1f;
            } catch (RuntimeException unavailable) {
                return -1f;
            }
        }

        int id() { return handle.getDisplay().getDisplayId(); }
        boolean valid() { return handle.getDisplay().isValid(); }
        void release() { handle.release(); }

        @Override public void onStopped() {
            synchronized (VdVirtualDisplayService.this) {
                if (vd == this) {
                    clearReleasedDisplayLocked();
                } else if (pendingRollback == this) {
                    pendingRollback = null;
                } else return;
                if (vd == null) closeEmptySlotLocked();
            }
        }
    }

    private DisplayLease createVirtualDisplayCompat(android.view.Surface surface, VdSize size, int refreshRate) {
        // onTransact has already checked the client. Context and permission lookups
        // made locally must now see the same service identity as the display server.
        long caller = Binder.clearCallingIdentity();
        int uid = android.os.Process.myUid();
        Context owner = null;
        try {
            owner = displayContext(ctx, uid);
            return VdDisplayIdentity.createForOwner(owner, uid,
                    context -> createOwnedDisplay(context, surface, size, refreshRate),
                    VdVirtualDisplayService::independentDisplayContext);
        } catch (SecurityException denied) {
            if (!VdDisplayIdentity.mismatch(denied)) throw denied;
            throw new SecurityException(denied.getMessage()
                    + " backend=" + (authorizedAppUid == -1 ? "shizuku" : "internal-adb")
                    + " package=" + (owner == null ? "unresolved" : owner.getPackageName()), denied);
        } finally {
            Binder.restoreCallingIdentity(caller);
        }
    }

    private DisplayLease createOwnedDisplay(Context owner, android.view.Surface surface, VdSize size, int refreshRate) {
        int uid = android.os.Process.myUid();
        android.util.Log.i("VdDisplay", "create slot=" + slot + " uid=" + uid
                + " package=" + owner.getPackageName());
        DisplayManager manager = (DisplayManager) owner.getSystemService(Context.DISPLAY_SERVICE);
        if (manager == null) throw new IllegalStateException("VD_DISPLAY_MANAGER_UNAVAILABLE");
        int optionalFlag = trustedCreationFlag(owner);
        return VdDisplayPolicy.create(DISPLAY_FLAGS, optionalFlag, REQUEST_FOCUS, flags -> {
            DisplayLease lease = new DisplayLease(refreshRate);
            // Filtering the producer by physical vsync phase loses most frames from
            // self-paced games on high-refresh panels. Keep the system default here.
            // VdGameTexture coalesces new buffers at the requested preview rate.
            lease.handle = manager.createVirtualDisplay(displayName(), size.getWidth(), size.getHeight(),
                    size.getDpi(), surface, flags, lease, ensureLooper());
            return lease.handle == null ? null : lease;
        });
    }

    private int trustedCreationFlag(Context owner) {
        try {
            if (owner.checkPermission("android.permission.ADD_TRUSTED_DISPLAY",
                    android.os.Process.myPid(), android.os.Process.myUid())
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) return 0;
            return DisplayManager.class.getField("VIRTUAL_DISPLAY_FLAG_TRUSTED").getInt(null);
        } catch (ReflectiveOperationException | SecurityException unsupported) {
            return 0;
        }
    }

    private static boolean hasFlags(VirtualDisplay created, int flags) {
        if (created == null || flags == 0) return false;
        android.view.Display display = created.getDisplay();
        return display != null && display.isValid() && (display.getFlags() & flags) == flags;
    }

    private static boolean focusIsolated(VirtualDisplay created) {
        return TRUSTED != 0 && FOCUS != 0 && hasFlags(created, TRUSTED | FOCUS);
    }

    private VdSize resolveSize(int width, int height, int dpi) {
        return attachedSize == null
                ? VdSize.resolve(width, height, dpi, -1, -1, -1)
                : VdSize.resolve(width, height, dpi, attachedSize.getWidth(),
                        attachedSize.getHeight(), attachedSize.getDpi());
    }

    private String mismatch(VdSize requested) {
        return "ERR VD_EXISTS_SIZE_MISMATCH current=" + attachedSize + " requested=" + requested;
    }

    @Override public synchronized String start() {
        return vd == null ? startSized(initialWidth, initialHeight, initialDpi, false)
                : startSized(0, 0, 0, false);
    }

    @Override public synchronized String startSized(int w, int h, int dpi, boolean force) {
        // Keep an established profile through a resize, and never change it on attach/detach.
        return startLocked(w, h, dpi, force, vd == null ? 0 : vd.requestedRefreshRate);
    }

    @Override public synchronized String startWithRefreshRate(int w, int h, int dpi, int refreshRate) {
        if (refreshRate != GAME_REFRESH_RATE) return "ERR VD_INVALID_REFRESH_RATE";
        if (android.os.Build.VERSION.SDK_INT < 34) return "ERR VD_REFRESH_RATE_UNSUPPORTED";
        return startLocked(w, h, dpi, false, refreshRate);
    }

    private String startLocked(int w, int h, int dpi, boolean force, int refreshRate) {
        if (destroyed) return "ERR VD_SERVICE_DESTROYED";
        final VdSize requested;
        try {
            requested = resolveSize(w, h, dpi);
        } catch (IllegalArgumentException invalid) {
            return "ERR " + invalid.getMessage();
        }
        String cleanup = retryRollbackLocked();
        if (cleanup != null) return cleanup;
        if (vd != null) {
            if (refreshRate != vd.requestedRefreshRate) return "ERR VD_EXISTS_REFRESH_RATE_MISMATCH";
            if (requested.equals(attachedSize)) return "OK " + vd.id();
            if (!force) return mismatch(requested);
        }
        if (!acquireSlot()) return "ERR VD_SERVICE_RETIRED";
        try { return openReaderLocked(requested, false, refreshRate); }
        finally { releaseEmptySlot(); }
    }

    // This slot's monitor protects held. Siblings and command jobs share only the
    // small gate. Do not drop a lease during a resize or surface hand-off.
    private boolean acquireSlot() {
        if (!held) held = usage.acquire();
        return held;
    }

    private void releaseEmptySlot() {
        if (vd == null && pendingRollback == null && held) {
            held = false;
            usage.release();
        }
    }

    /**
     * Stage both the reader and its listener before touching the current output. A failed
     * setSurface must leave the old display, lease and epoch intact for a later retry.
     */
    private String openReaderLocked(VdSize size, boolean detach, int refreshRate) {
        if (snapshotOptions == null) return "ERR VD_FRAME_INVALID_OPTIONS";
        final boolean resized = !detach && vd != null;
        VdImageSnapshotter staged = null;
        DisplayLease created = null;
        try {
            if (Looper.myLooper() == null) Looper.prepare();
            Handler owner = ensureLooper();
            String epoch = UUID.randomUUID().toString();
            ImageReader next = ImageReader.newInstance(size.getWidth(), size.getHeight(),
                    PixelFormat.RGBA_8888, 3);
            try {
                staged = new VdImageSnapshotter(epoch, next, owner, snapshotOptions, snapshot -> {
                    synchronized (VdVirtualDisplayService.this) {
                        if (running && reader == next && snapshot.epoch.equals(sourceEpoch)) {
                            recordFrameLocked(snapshot.jpegBytes(), snapshot.observedUptimeMillis);
                            finishReaderHandoffLocked();
                        }
                    }
                });
            } catch (Throwable error) {
                next.close();  // ownership transfers only after construction
                throw error;
            }

            int id;
            if (detach) {
                id = vd.id();
                vd.handle.setSurface(next.getSurface());
                cancelActiveTouchLocked();
                clearExternalSurfaceLocked();
            } else {
                created = createVirtualDisplayCompat(next.getSurface(), size, refreshRate);
                if (created == null) return "ERR createVirtualDisplay=null";
                id = created.id();
                String failure = replaceDisplayLocked(created, size);
                created = null;
                if (failure != null) return failure;
            }
            reader = next;
            imageSnapshots = staged;
            staged = null;
            resetFrameSourceLocked(epoch);
            running = true;
            // The legacy HTTP protocol has no slot argument. Never bind it for a child.
            if (!detach && slot == 1 && authorizedAppUid == -1) startHttpIfAvailable();
            return detach ? "OK" : "OK " + id + (resized ? " resized=true" : "");
        } catch (Throwable error) {
            android.util.Log.e("VdDisplay", detach ? "detach failed" : "start failed", error);
            if (VdDisplayIdentity.mismatch(error))
                return VdDisplayIdentity.mismatchError(android.os.Process.myUid(), error);
            return (detach ? "ERR VD_SURFACE_SWITCH_FAILED: " : "ERR ") + error;
        } finally {
            if (created != null) rollbackLocked(created);
            if (staged != null) staged.close();
        }
    }

    private void startHttpIfAvailable() {
        try {
            startHttp();
        } catch (Throwable httpError) {
            android.util.Log.w("VdDisplay", "HTTP 未启动（不影响 Binder 通路）: " + httpError);
        }
    }

    /* ---------------- 路线 A：外部 Surface 直通（画中画） ---------------- */

    private android.view.Surface externalSurface;
    private String surfaceOwner = "";

    @Override public synchronized String attachSurface(android.view.Surface surface, int w, int h, int dpi) {
        // Only the legacy API can create a display. A late PiP callback cannot undo stop().
        return attachLocked(surface, w, h, dpi, "legacy", true, 0);
    }

    @Override public synchronized String attachOwnedSurface(android.view.Surface surface, int w, int h,
            int dpi, String owner) {
        return attachLocked(surface, w, h, dpi, owner, false, 0);
    }

    @Override public synchronized String attachOwnedSurfaceOnDisplay(android.view.Surface surface, int w,
            int h, int dpi, String owner, int displayId) {
        if (displayId <= 0) {
            releaseIncoming(surface);
            return "ERR VD_DISPLAY_CHANGED";
        }
        return attachLocked(surface, w, h, dpi, owner, false, displayId);
    }

    private String attachLocked(android.view.Surface surface, int w, int h, int dpi,
            String owner, boolean legacy, int expectedId) {
        DisplayLease created = null;
        try {
            if (destroyed) return "ERR VD_SERVICE_DESTROYED";
            if (owner == null || owner.isEmpty() || owner.length() > 160) return "ERR invalid-owner";
            if (surface == null || !surface.isValid()) return "ERR surface-invalid";
            if (vd == null && !legacy) return "ERR no-display";
            if (expectedId > 0 && vd.id() != expectedId) return "ERR VD_DISPLAY_CHANGED";
            if (w <= 0 || h <= 0 || dpi <= 0) return "ERR VD_INVALID_SIZE";
            final VdSize requested;
            try {
                requested = resolveSize(w, h, dpi);
            } catch (IllegalArgumentException invalid) {
                return "ERR " + invalid.getMessage();
            }
            String epoch = UUID.randomUUID().toString();
            int id;
            if (vd != null) {
                if (!requested.equals(attachedSize)) return mismatch(requested);
                id = vd.id();
                vd.handle.setSurface(surface);
                cancelActiveTouchLocked();
                retireImageSourceLocked();
            } else {
                if (Looper.myLooper() == null) Looper.prepare();
                String cleanup = retryRollbackLocked();
                if (cleanup != null) return cleanup;
                if (!acquireSlot()) return "ERR VD_SERVICE_RETIRED";
                created = createVirtualDisplayCompat(surface, requested, 0);
                if (created == null) return "ERR createVirtualDisplay=null";
                id = created.id();
                vd = created;
                created = null;
                attachedSize = requested;
            }
            android.view.Surface previous = externalSurface;
            externalSurface = surface;
            surfaceOwner = owner;
            releaseIncoming(previous);
            resetFrameSourceLocked(epoch);
            running = true;
            // Attaching a surface must never move unrelated tasks from other displays.
            return "OK " + id;
        } catch (Throwable error) {
            android.util.Log.e("VdDisplay", "attach failed", error);
            if (VdDisplayIdentity.mismatch(error))
                return VdDisplayIdentity.mismatchError(android.os.Process.myUid(), error);
            return "ERR VD_SURFACE_SWITCH_FAILED: " + error;
        } finally {
            if (created != null) rollbackLocked(created);
            releaseEmptySlot();
            releaseIncoming(surface); // No-op when the service took ownership.
        }
    }

    private void cancelActiveTouchLocked() {
        if (touchDisplay >= 0 && touchDownTime > 0) {
            injectTouch(touchDisplay, MotionEvent.ACTION_CANCEL, 0, 0, touchDownTime, SystemClock.uptimeMillis());
        }
        touchDownTime = 0;
        touchDisplay = -1;
    }

    private void clearExternalSurfaceLocked() {
        android.view.Surface previous = externalSurface;
        externalSurface = null;
        surfaceOwner = "";
        releaseIncoming(previous);
    }

    public String detachOwnedSurface(String owner) throws android.os.RemoteException {
        if (owner == null) return "ERR owner-expired";
        return switchToReader(owner);
    }
    public synchronized String touchOwned(String owner,int action,int displayId,int x,int y,long time) throws android.os.RemoteException {
        if (externalSurface == null || !surfaceOwner.equals(owner)) return "ERR owner-expired";
        switch(action) {
            case MotionEvent.ACTION_DOWN: return touchBegin(displayId,x,y,time);
            case MotionEvent.ACTION_MOVE: return touchMove(displayId,x,y,time);
            case MotionEvent.ACTION_UP: return touchEnd(displayId,x,y,time);
            case MotionEvent.ACTION_CANCEL: return touchCancel(displayId,x,y,time);
            default: return "ERR invalid-touch-action";
        }
    }
    /**
     * FLT-04: manual preview multi-touch. Each edge carries the complete pointer snapshot
     * (pointerIds/xs/ys); actionIndex indexes it for POINTER_DOWN / POINTER_UP. A single
     * finger uses the same path with one-element arrays, so the service is stateless about
     * individual fingers and a late edge from an older stream cannot strand one.
     */
    @Override public synchronized String touchOwnedPointers(String owner, int action, int displayId,
            int actionIndex, int[] pointerIds, int[] xs, int[] ys, long time) throws android.os.RemoteException {
        if (externalSurface == null || !surfaceOwner.equals(owner)) return "ERR owner-expired";
        if (vd == null || vd.id() != displayId) return "ERR display-not-owned";
        String invalid = VdTouchRules.snapshotError(attachedSize, action, actionIndex, pointerIds, xs, ys);
        if (invalid != null) return invalid;
        boolean down = action == VdTouchQueue.DOWN;
        if (down) {
            if (commandDisplay == displayId) return "ERR VD_INPUT_BUSY";
            if (activeGesture != null) activeGesture.cancelLocked();
            if (touchDisplay >= 0 && touchDownTime > 0)
                injectTouch(touchDisplay, MotionEvent.ACTION_CANCEL, 0, 0, touchDownTime, SystemClock.uptimeMillis());
            touchDownTime = time > 0 ? time : SystemClock.uptimeMillis();
            touchDisplay = displayId;
        } else if (touchDisplay != displayId || touchDownTime <= 0) {
            return "ERR gesture-not-active";
        }
        long when = Math.max(touchDownTime, time > 0 ? time : SystemClock.uptimeMillis());
        String response = injectTouchSnapshot(displayId, action, actionIndex, pointerIds, xs, ys, touchDownTime, when);
        boolean ends = action == VdTouchQueue.UP || action == VdTouchQueue.CANCEL
                || (action == VdTouchQueue.POINTER_UP && pointerIds.length <= 1);
        if (down && !"OK".equals(response)) { touchDisplay = -1; touchDownTime = 0; }
        else if (ends) { touchDisplay = -1; touchDownTime = 0; }
        return response;
    }
    public synchronized String pushOwnedJpeg(String owner,byte[] jpeg) throws android.os.RemoteException {
        if (externalSurface == null || !surfaceOwner.equals(owner)) return "ERR owner-expired";
        return publishExternalJpeg(jpeg, Source.EXTERNAL_JPEG, SystemClock.uptimeMillis()) != null
                ? "OK" : "ERR VD_FRAME_NO_FRAME";
    }
    @Override public synchronized String previewEpoch(int displayId, String owner) {
        if (!running || vd == null || displayId <= 0 || vd.id() != displayId
                || externalSurface == null || !externalSurface.isValid()
                || !surfaceOwner.equals(owner)) return null;
        return sourceEpoch;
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

    @Override public String detachSurface() {
        return switchToReader(null);
    }

    private String switchToReader(String expectedOwner) {
        final CountDownLatch ready;
        final VdImageSnapshotter selected;
        synchronized (this) {
            if (expectedOwner != null && (externalSurface == null || !expectedOwner.equals(surfaceOwner))) {
                return "ERR owner-expired";
            }
            if (vd == null || externalSurface == null) return "OK";
            boolean hadFrame = externalFrame != null;
            String result = openReaderLocked(attachedSize, true, vd.requestedRefreshRate);
            if (!hadFrame || !"OK".equals(result)) return result;
            selected = imageSnapshots;
            ready = new CountDownLatch(1);
            readerHandoff = ready;
        }
        // Completion follows publication, never a timer-based retry. A still-empty reader
        // is reported by the close receipt. Never return a stale preview JPEG.
        try {
            ready.await(VdSize.HANDOFF_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        synchronized (this) {
            if (readerHandoff == ready) readerHandoff = null;
            return imageSnapshots == selected ? "OK" : "ERR VD_FRAME_SOURCE_CHANGED";
        }
    }

    private void finishReaderHandoffLocked() {
        if (readerHandoff != null) readerHandoff.countDown();
        readerHandoff = null;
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
                vd.id(), source, observedUptimeMs, 0);
        externalFrame = new ExportFrame(jpeg, metadata, Disposition.EXTERNAL_CACHED);
        recordFrameLocked(jpeg.length, observedUptimeMs);
        return metadata;
    }

    /** Count only newly published frames. Exporting a cached JPEG never changes its age. */
    private void recordFrameLocked(int bytes, long observedUptimeMs) {
        frames++;
        lastFrameBytes = bytes;
        lastFrameObservedUptimeMs = observedUptimeMs;
    }

    private void resetFrameSourceLocked(String epoch) {
        if (sourceEpoch != null) VdStreamResult.retire(sourceEpoch);
        sourceEpoch = epoch;
        externalSequence = 0;
        externalFrame = null;
        lastFrameBytes = 0;
        lastFrameObservedUptimeMs = 0;
    }

    /** Revoke the reader now and leave ImageReader cleanup to its owner. */
    private void retireImageSourceLocked() {
        finishReaderHandoffLocked();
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

    /** The old output stays usable until its display has actually been released. */
    synchronized String replaceDisplayLocked(DisplayLease next, VdSize size) {
        if (vd != null) {
            String failure = releaseDisplayOnly();
            if (failure != null) {
                String rollback = rollbackLocked(next);
                return rollback == null ? failure : failure + " rollback=" + rollback;
            }
        }
        vd = next;
        attachedSize = size;
        running = true;
        return null;
    }

    private String rollbackLocked(DisplayLease created) {
        pendingRollback = created;
        return retryRollbackLocked();
    }

    private String retryRollbackLocked() {
        if (pendingRollback == null) return null;
        String failure = releaseLocked(pendingRollback);
        if (failure == null) pendingRollback = null;
        return failure;
    }

    private String releaseLocked(DisplayLease display) {
        try {
            display.release();
            return null;
        } catch (RuntimeException failure) {
            android.util.Log.e("VdDisplay", "Display release failed for slot " + slot, failure);
            return "ERR VD_DISPLAY_RELEASE_FAILED displayId=" + display.id()
                    + " " + failure.getClass().getSimpleName();
        }
    }

    private String releaseDisplayOnly() {
        if (vd == null) return null;
        if (activeGesture != null) activeGesture.cancelLocked();
        cancelActiveTouchLocked();
        String failure = releaseLocked(vd);
        if (failure == null) clearReleasedDisplayLocked();
        return failure;
    }

    private void clearReleasedDisplayLocked() {
        vd = null;
        running = false;
        if (activeGesture != null) activeGesture.cancelLocked();
        touchDownTime = 0;
        touchDisplay = -1;
        retireImageSourceLocked();
        clearExternalSurfaceLocked();
        attachedSize = null;
        resetFrameSourceLocked(null);
        frames = 0;
    }

    /* ---------------- 实时三段式触摸（§4.39） ---------------- */

    private volatile long touchDownTime = 0L;
    private volatile int touchDisplay = -1;
    private android.hardware.input.InputManager inputManager;
    private java.lang.reflect.Method injectInputMethod, eventDisplayMethod, eventGetDisplayMethod;

    public synchronized String touchBegin(int displayId, int x, int y, long downTime) throws android.os.RemoteException {
        if (vd==null || vd.id()!=displayId) return "ERR display-not-owned";
        String invalid = VdTouchRules.coordinateError(attachedSize, x, y);
        if (invalid != null) return invalid;
        if (commandDisplay == displayId) return "ERR VD_INPUT_BUSY";
        if (activeGesture != null) activeGesture.cancelLocked();
        if (touchDisplay>=0) injectTouch(touchDisplay,MotionEvent.ACTION_CANCEL,x,y,touchDownTime,SystemClock.uptimeMillis());
        touchDownTime=downTime>0?downTime:SystemClock.uptimeMillis(); touchDisplay=displayId;
        String response = injectTouch(displayId,MotionEvent.ACTION_DOWN,x,y,touchDownTime,touchDownTime);
        if (!"OK".equals(response)) { touchDisplay=-1; touchDownTime=0; }
        return response;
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
        if(vd==null || vd.id()!=displayId || touchDisplay!=displayId || touchDownTime<=0)
            return "ERR gesture-not-active";
        // CANCEL only ends the stream and its coordinates are ignored; every real edge is
        // validated exactly like the shell tap/swipe paths.
        if (action != MotionEvent.ACTION_CANCEL) {
            String invalid = VdTouchRules.coordinateError(attachedSize, x, y);
            if (invalid != null) return invalid;
        }
        long when=Math.max(touchDownTime,eventTime>0?eventTime:SystemClock.uptimeMillis());
        String result=injectTouch(displayId,action,x,y,touchDownTime,when);
        if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL) { touchDisplay=-1; touchDownTime=0; }
        return result;
    }

    /** FLT-04: build the complete multi-pointer event; actions use VdTouchQueue constants. */
    private String injectTouchSnapshot(int displayId, int action, int actionIndex,
            int[] pointerIds, int[] xs, int[] ys, long downTime, long eventTime) {
        int count = pointerIds.length;
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
        boolean lifted = action == VdTouchQueue.UP || action == VdTouchQueue.POINTER_UP;
        for (int i = 0; i < count; i++) {
            properties[i] = new MotionEvent.PointerProperties();
            properties[i].id = pointerIds[i];
            properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].x = xs[i];
            coords[i].y = ys[i];
            coords[i].pressure = lifted && (action == VdTouchQueue.UP || i == actionIndex) ? 0f : 1f;
            coords[i].size = 1f;
        }
        MotionEvent event = null;
        try {
            int masked = VdTouchRules.motionAction(action, actionIndex);
            event = MotionEvent.obtain(downTime, eventTime, masked, count, properties, coords,
                    0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
            if (event == null) return "ERR VD_TOUCH_UNAVAILABLE";
            return injectOnDisplay(event, displayId);
        } catch (Throwable error) {
            android.util.Log.w("VdTouch", "multi-touch inject failed: " + error);
            return "ERR " + error.getClass().getSimpleName();
        } finally { if (event != null) event.recycle(); }
    }

    /** injectInputEvent(ASYNC) 代替 fork input 进程：单次 97ms -> <5ms。 */
    @android.annotation.SuppressLint("BlockedPrivateApi")
    private String injectTouch(int displayId, int action, int x, int y, long downTime, long eventTime) {
        MotionEvent event=null;
        try {
            event=MotionEvent.obtain(downTime,eventTime,action,(float)x,(float)y,0);
            return injectOnDisplay(event, displayId);
        } finally { if(event!=null) event.recycle(); }
    }

    @android.annotation.SuppressLint("BlockedPrivateApi")
    private String injectOnDisplay(MotionEvent event, int displayId) {
        try {
            if (displayId <= 0 || !matchesDisplay(displayId)) return "ERR VD_DISPLAY_CHANGED";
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
        }
    }

    /** Never silently inject into the default display when the hidden display setter fails. */
    @android.annotation.SuppressLint("BlockedPrivateApi")
    private void setEventDisplayId(MotionEvent event,int displayId) throws Exception {
        if(eventDisplayMethod==null) {
            eventDisplayMethod=Class.forName("android.view.InputEvent").getDeclaredMethod("setDisplayId",int.class);
            eventDisplayMethod.setAccessible(true);
        }
        eventDisplayMethod.invoke(event,displayId);
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            if (eventGetDisplayMethod == null) {
                eventGetDisplayMethod = Class.forName("android.view.InputEvent").getDeclaredMethod("getDisplayId");
                eventGetDisplayMethod.setAccessible(true);
            }
            if (!Integer.valueOf(displayId).equals(eventGetDisplayMethod.invoke(event))) {
                throw new IllegalStateException("VD_DISPLAY_CHANGED");
            }
        }
    }
    // Only one pointer stream can own a display. Never sleep on the display monitor or Binder pool.
    private GestureRun activeGesture;

    @Override @SuppressWarnings("deprecation")
    public String startScriptGesture(int displayId, Bundle request) {
        if (request == null) return "ERR VD_INVALID_GESTURE";
        android.os.IBinder owner = request.getBinder("token");
        android.os.ResultReceiver result = request.getParcelable("completion");
        byte[] bytes = request.getByteArray("strokes");
        if (owner == null || result == null || bytes == null || bytes.length > 512 * 1024)
            return "ERR VD_INVALID_GESTURE";
        VdSize size;
        synchronized (this) {
            if (!matchesDisplay(displayId)) return "ERR VD_DISPLAY_CHANGED";
            size = attachedSize;
        }
        VdGesturePlan plan;
        try {
            plan = new VdGesturePlan(new String(bytes, StandardCharsets.UTF_8), size);
        } catch (org.json.JSONException | IllegalArgumentException invalid) {
            return "ERR VD_INVALID_GESTURE";
        }
        synchronized (this) {
            if (!matchesDisplay(displayId) || attachedSize != size) return "ERR VD_DISPLAY_CHANGED";
            if (pointerBusy(displayId)) return "ERR VD_INPUT_BUSY";
            GestureRun job = new GestureRun(displayId, plan, result, owner);
            try {
                owner.linkToDeath(job, 0);
                activeGesture = job;
                job.start();
                return "OK";
            } catch (android.os.RemoteException | RuntimeException failure) {
                activeGesture = null;
                return "ERR VD_GESTURE_START_FAILED";
            }
        }
    }

    @Override public synchronized String cancelScriptGesture(int displayId, android.os.IBinder token) {
        if (activeGesture != null && activeGesture.display == displayId && activeGesture.owner == token)
            activeGesture.cancelLocked();
        return "OK";
    }

    private final class GestureRun extends Thread implements android.os.IBinder.DeathRecipient, VdGesturePlan.Sink {
        final int display;
        final VdGesturePlan plan;
        final android.os.ResultReceiver result;
        final android.os.IBinder owner;
        private long startAt, down;
        private MotionEvent last;

        GestureRun(int id, VdGesturePlan plan, android.os.ResultReceiver result, android.os.IBinder token) {
            super("VdScriptGesture");
            this.display = id;
            this.plan = plan;
            this.result = result;
            this.owner = token;
        }

        @Override public void binderDied() {
            synchronized (VdVirtualDisplayService.this) { cancelLocked(); }
        }

        void cancelLocked() {
            if (activeGesture != this) return;
            interrupt();
            finishLocked();
        }

        private void finishLocked() {
            if (activeGesture != this) return;
            if (last != null) {
                last.setAction(MotionEvent.ACTION_CANCEL);
                injectOnDisplay(last, display);
                last.recycle();
                last = null;
            }
            activeGesture = null;
        }

        @Override public void run() {
            String error = null;
            try {
                startAt = SystemClock.uptimeMillis();
                plan.play(this);
            } catch (InterruptedException stopped) {
                error = "VD_GESTURE_CANCELLED";
            } catch (RuntimeException failed) {
                error = "VD_GESTURE_FAILED";
                android.util.Log.w("VdTouch", "gesture ended", failed);
            } finally {
                synchronized (VdVirtualDisplayService.this) {
                    if (activeGesture != this) error = "VD_GESTURE_CANCELLED";
                    finishLocked();
                }
                try { owner.unlinkToDeath(this, 0); } catch (java.util.NoSuchElementException ignored) { }
                Bundle response = new Bundle();
                if (error != null) response.putString("error", error);
                result.send(error == null ? 0 : 1, response);
            }
        }

        @Override public void waitUntil(int ms) throws InterruptedException {
            if (isInterrupted()) throw new InterruptedException();
            long delay = startAt + ms - SystemClock.uptimeMillis();
            if (delay > 0) Thread.sleep(delay);
        }

        @Override public void send(VdGesturePlan.Edge edge, int index, java.util.List<VdGesturePlan.Finger> active) {
            int n = active.size();
            int pointer = index << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
            int action = edge == VdGesturePlan.Edge.DOWN
                    ? (n == 1 ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_POINTER_DOWN | pointer)
                    : edge == VdGesturePlan.Edge.UP
                    ? (n == 1 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_POINTER_UP | pointer) : MotionEvent.ACTION_MOVE;
            MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[n];
            MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[n];
            for (int i = 0; i < n; i++) {
                VdGesturePlan.Finger finger = active.get(i);
                properties[i] = new MotionEvent.PointerProperties();
                properties[i].id = finger.id;
                properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
                coords[i] = new MotionEvent.PointerCoords();
                coords[i].x = finger.x;
                coords[i].y = finger.y;
                coords[i].pressure = edge == VdGesturePlan.Edge.UP && index == i ? 0f : 1f;
                coords[i].size = 1f;
            }
            synchronized (VdVirtualDisplayService.this) {
                if (activeGesture != this || !matchesDisplay(display)) throw new IllegalStateException("VD_DISPLAY_CHANGED");
                long now = SystemClock.uptimeMillis();
                if (action == MotionEvent.ACTION_DOWN) down = now;
                MotionEvent event = MotionEvent.obtain(down, now, action, n, properties, coords, 0, 0,
                        1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
                try {
                    String sent = injectOnDisplay(event, display);
                    if (!"OK".equals(sent)) throw new IllegalStateException(sent);
                    if (last != null) last.recycle();
                    last = action == MotionEvent.ACTION_UP ? null : MotionEvent.obtain(event);
                } finally { event.recycle(); }
            }
        }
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
                    vd.id(), Source.IMAGE_READER,
                    snapshot.observedUptimeMillis, snapshot.sourceTimestampNanos);
            return new ExportFrame(jpeg, metadata, Disposition.valueOf(read.disposition));
        }
    }

    // A large frame must not occupy the Binder transaction buffer. A pipe also keeps
    // the image out of shared storage. Bound writers even if the client stops reading:
    // every lease has a write deadline (L-03) so an unread pipe can only occupy one permit
    // for a bounded time instead of permanently exhausting all 3.
    private final java.util.concurrent.Semaphore scriptFrames = new java.util.concurrent.Semaphore(3);

    // A separate process-wide budget across the three slots. Preview backpressure
    // never borrows the slots reserved for legacy screenshot and evidence pipes.
    private static final java.util.concurrent.Semaphore previewCopies = new java.util.concurrent.Semaphore(3);

    private synchronized boolean isStreamSource(int id, VdImageSnapshotter selected, String epoch) {
        return running && vd != null && vd.id() == id && selected == imageSnapshots
                && externalSurface == null && epoch.equals(sourceEpoch);
    }

    @Override public Bundle readStreamFrame(int displayId, int x, int y, int width, int height,
            String knownEpoch, long knownSequence, int timeoutMs, boolean compare) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        final VdImageSnapshotter selected;
        final String epoch;
        synchronized (this) {
            selected = imageSnapshots;
            epoch = sourceEpoch;
            if (displayId <= 0 || selected == null || epoch == null
                    || !isStreamSource(displayId, selected, epoch)
                    || (knownEpoch != null && !knownEpoch.isEmpty() && !epoch.equals(knownEpoch))) {
                return VdStreamResult.error("VD_FRAME_SOURCE_CHANGED");
            }
        }
        if (timeoutMs <= 0) return VdStreamResult.error("VD_FRAME_NO_FRAME");
        if (!previewCopies.tryAcquire()) return VdStreamResult.error("VD_FRAME_BUSY");
        try {
            // Both waiting for the owner and transferring the pixels must be outside
            // the service monitor. The owner's JPEG callback also takes that monitor.
            long after = epoch.equals(knownEpoch) ? knownSequence : 0;
            VdImageSnapshotter.Raw raw = selected.readRaw(x, y, width, height, after, compare,
                    deadline - SystemClock.uptimeMillis(), streamReplies.active());
            // Keep the immutable sender alive even across timeouts, source changes
            // and exceptions during marshalling. Never recycle it via the Bundle.
            if (raw.shared != null) streamReplies.track(raw::release);
            if (!isStreamSource(displayId, selected, epoch)) {
                if (raw.shared == null) raw.release();
                return VdStreamResult.error("VD_FRAME_SOURCE_CHANGED");
            }
            if (raw.error != null) return VdStreamResult.error(raw.error);
            if (SystemClock.uptimeMillis() >= deadline) {
                if (raw.shared == null) raw.release();
                return VdStreamResult.error("VD_FRAME_TIMEOUT");
            }
            Bundle result = raw.shared != null || raw.bitmap == null ? VdStreamResult.reader(raw, epoch)
                    : VdStreamResult.frame(raw.bitmap, epoch, raw.sequence, raw.observed,
                    "IMAGE_READER", x, y, after, compare);
            if (isStreamSource(displayId, selected, epoch)) {
                if (SystemClock.uptimeMillis() < deadline) {
                    if (raw.shared == null && raw.bitmap != null && streamReplies.active())
                        streamReplies.track(() -> VdStreamResult.sent(result));
                    return result;
                }
                if (raw.shared == null) VdStreamResult.discard(result);
                return VdStreamResult.error("VD_FRAME_TIMEOUT");
            }
            if (raw.shared == null) VdStreamResult.discard(result);
            VdStreamResult.retire(epoch); // late comparison after detach may have repopulated it
            return VdStreamResult.error("VD_FRAME_SOURCE_CHANGED");
        } finally {
            previewCopies.release();
        }
    }

    /** Only expose the visible top component of our own secondary display to the script. */
    @SuppressWarnings("deprecation")
    @Override public String foregroundOnDisplay(int displayId) {
        synchronized (this) {
            if (displayId <= 0 || !running || vd == null || vd.id() != displayId) {
                throw new IllegalStateException("VD_DISPLAY_CHANGED");
            }
        }
        if (android.os.Build.VERSION.SDK_INT < 29) return "";
        try {
            android.app.ActivityManager manager = ctx.getSystemService(android.app.ActivityManager.class);
            for (android.app.ActivityManager.RunningTaskInfo task : manager.getRunningTasks(64)) {
                // TaskInfo.displayId is not in the public SDK stubs. Without it never use the first task.
                if (task.getClass().getField("displayId").getInt(task) != displayId) continue;
                if (android.os.Build.VERSION.SDK_INT >= 32 && !task.isVisible()) continue;
                if (task.topActivity == null) return "";
                synchronized (this) {
                    if (!running || vd == null || vd.id() != displayId) {
                        throw new IllegalStateException("VD_DISPLAY_CHANGED");
                    }
                }
                return task.topActivity.flattenToString();
            }
        } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
            return "";
        }
        return "";
    }

    @Override public ParcelFileDescriptor openScriptFrame(int displayId, String epoch, long sequence) {
        if (displayId <= 0 || !scriptFrames.tryAcquire()) throw new IllegalStateException("VD_FRAME_BUSY");
        VdScriptFrameWrite.Permit permit = new VdScriptFrameWrite.Permit(scriptFrames);
        ParcelFileDescriptor[] pipe = null;
        boolean handedOff = false;
        try {
            ExportFrame frame = readJpegForExport(epoch == null ? "" : epoch, sequence);
            if (frame.metadata.displayId != displayId) throw new IOException("VD_DISPLAY_CHANGED");
            pipe = ParcelFileDescriptor.createReliablePipe();
            final ParcelFileDescriptor[] ends = pipe;
            try {
                VdScriptFrameWrite.start("vd-script-frame",
                        new ParcelFileDescriptor.AutoCloseOutputStream(ends[1]), frame.jpeg,
                        () -> closeScriptPipe(ends), permit,
                        VdScriptFrameWrite.DEFAULT_TIMEOUT_MILLIS);
            } catch (Throwable failed) {
                // start() 已经关闭 pipe 两端并恰好释放一次许可，这里不要再清理一遍。
                handedOff = true;
                if (failed instanceof RuntimeException) throw (RuntimeException) failed;
                if (failed instanceof Error) throw (Error) failed;
                throw new IllegalStateException("VD_FRAME_WRITE_FAILED", failed);
            }
            handedOff = true;
            return pipe[0];
        } catch (IOException error) {
            throw new IllegalStateException(error.getMessage(), error);
        } finally {
            if (!handedOff) {
                if (pipe != null) closeScriptPipe(pipe);
                permit.releaseOnce();
            }
        }
    }

    private static void closeScriptPipe(ParcelFileDescriptor[] ends) {
        for (ParcelFileDescriptor end : ends) {
            try { end.close(); } catch (IOException ignored) { }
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
            boolean active = running && vd != null && attachedSize != null;
            json.put("ok", active);
            json.put("slot", slot);
            json.put("servicePid", android.os.Process.myPid());
            if (pendingRollback != null) json.put("pendingReleaseId", pendingRollback.id());
            json.put("trustedDisplay", active && hasFlags(vd.handle, TRUSTED));
            json.put("focusIsolated", active && focusIsolated(vd.handle));
            json.put("displayId", active ? vd.id() : -1);
            json.put("width", active ? attachedSize.getWidth() : -1);
            json.put("height", active ? attachedSize.getHeight() : -1);
            json.put("dpi", active ? attachedSize.getDpi() : -1);
            json.put("requestedRefreshRate", active ? vd.requestedRefreshRate : 0);
            json.put("refreshRate", active ? vd.refreshRate() : -1);
            json.put("previewTargetFps", active ? vd.requestedRefreshRate : 0);
            boolean hasFrame = active && lastFrameBytes > 0;
            json.put("frames", hasFrame ? frames : org.json.JSONObject.NULL);
            json.put("frameBytes", hasFrame ? lastFrameBytes : org.json.JSONObject.NULL);
            json.put("lastFrameAgoMs", hasFrame
                    ? Math.max(0L, SystemClock.uptimeMillis() - lastFrameObservedUptimeMs)
                    : org.json.JSONObject.NULL);
            return json.toString();
        } catch (Throwable t) {
            return "ERR " + t;
        }
    }

    /**
     * Legacy 17802 loopback HTTP token for the same-app MCP client. Deliberately separate
     * from status(): status/vdstatus/vdlist output must never carry it.
     */
    @Override public String httpToken() {
        return httpToken;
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
        try {
            return VdJpegFile.write(path, frame.jpeg, this,
                    () -> running && frame.metadata.epoch.equals(sourceEpoch));
        } catch (Exception error) {
            android.util.Log.e("VdDisplay", "saveJpeg failed: " + path, error);
            if ("VD_FRAME_SOURCE_CHANGED".equals(error.getMessage())) {
                throw new IOException("VD_FRAME_SOURCE_CHANGED", error);
            }
            throw new IOException("VD_FRAME_WRITE_FAILED: " + error.getMessage(), error);
        }
    }

    @Override public synchronized String stopOnDisplay(int displayId) {
        if (!matchesDisplay(displayId)) return "ERR VD_DISPLAY_CHANGED";
        return stop();
    }

    @Override public synchronized String stop() {
        String failure = retryRollbackLocked();
        if (failure == null) failure = releaseDisplayOnly();
        if (failure != null) return failure;
        closeEmptySlotLocked();
        return "OK";
    }

    private void closeEmptySlotLocked() {
        if (vd != null || pendingRollback != null) return;
        try { if (server != null) server.close(); }
        catch (IOException failure) { android.util.Log.w("VdDisplay", "HTTP close failed", failure); }
        server = null;
        releaseEmptySlot();
        // The snapshotter posts its final reader cleanup in clearReleasedDisplayLocked().
        // Drain those queued callbacks before retiring this slot's owner thread.
        if (looperHandler != null) {
            looperHandler.getLooper().quitSafely();
            looperHandler = null;
        }
    }

    /** Only Shizuku teardown retires the entire service. Normal stop() is local to one slot. */
    @Override public synchronized void destroy() {
        if (destroyed) return;
        destroyed = true;
        unlinkHostLocked();
        stop();
        if (extraScreens != null) {
            for (VdVirtualDisplayService child : extraScreens) {
                if (child != null) child.destroy();
            }
        }
        if (externalProcess) {
            // Shizuku's destroy transaction releases the service but does not
            // terminate the user process. Allow the current Binder reply to finish.
            new Handler(Looper.getMainLooper()).post(() -> System.exit(0));
        }
    }

    /* ---------------- 输入注入：走 shell `input -d <displayId>` ---------------- */
    // 原实现用 android.hardware.input.IInputManager / INJECT_INPUT_EVENT_MODE_ASYNC —— 那是 @hide，
    // 编译不过（not in public SDK）。我们本来就跑在 shell uid，直接 `input -d <id>` 更简单也更稳。

    private String displayIdText() {
        try { return vd == null ? "" : String.valueOf(vd.id()); }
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
            int exit = process.waitFor();
            String text = new String(buffer.toByteArray(), "UTF-8").trim();
            if (exit != 0 || text.startsWith("Error:") || text.startsWith("Exception")) {
                return "ERR VD_INPUT_FAILED exit=" + exit + " " + text;
            }
            return text.isEmpty() ? "OK" : text;
        } catch (Throwable t) {
            android.util.Log.e("VdDisplay", "shell fail: " + command + " -> " + t);
            return "ERR " + t;
        }
    }

    // Exclude simultaneous pointer streams, without holding the service lock while input runs.
    private int commandDisplay = -1;

    private boolean pointerBusy(int displayId) {
        return activeGesture != null || touchDisplay >= 0 || commandDisplay == displayId;
    }

    /**
     * FLT-05: tap/swipe/script click/swipe all reach here (the shell input path), so the
     * display bounds are enforced once, under the same monitor that reads attachedSize,
     * before any command is built. Invalid coordinates never spawn a shell.
     */
    private String pointerCommand(int expected, String command, int... xy) {
        final int id;
        synchronized (this) {
            if (!running || vd == null) return "ERR VD_DISPLAY_CHANGED";
            id = vd.id();
            if (id <= 0 || (expected != -1 && expected != id)) return "ERR VD_DISPLAY_CHANGED";
            String invalid = VdTouchRules.coordinateError(attachedSize, xy);
            if (invalid != null) return invalid;
            if (pointerBusy(id)) return "ERR VD_INPUT_BUSY";
            commandDisplay = id;
        }
        try {
            return shell("input -d " + id + " " + command);
        } finally {
            synchronized (this) {
                if (commandDisplay == id) commandDisplay = -1;
            }
        }
    }

    public String tap(int x, int y) throws android.os.RemoteException {
        return pointerCommand(-1, "tap " + x + " " + y, x, y);
    }

    @Override public String tapOnDisplay(int x, int y, int displayId) {
        if (displayId <= 0) return "ERR VD_DISPLAY_CHANGED";
        return pointerCommand(displayId, "tap " + x + " " + y, x, y);
    }

    public String swipe(int x1, int y1, int x2, int y2, int ms) throws android.os.RemoteException {
        if (ms < 0 || ms > 60000) return "ERR VD_INVALID_DURATION";
        return pointerCommand(-1, "swipe " + x1 + " " + y1 + " " + x2 + " " + y2 + " " + ms,
                x1, y1, x2, y2);
    }

    public String key(String k) throws android.os.RemoteException {
        String id = displayIdText();
        if (id.isEmpty()) return "ERR no-display";
        return sendDisplayKey(id, k);
    }

    private synchronized boolean matchesDisplay(int id) {
        return id > 0 && running && String.valueOf(id).equals(displayIdText());
    }

    @Override public String swipeOnDisplay(int x1, int y1, int x2, int y2, int ms, int displayId) {
        if (!matchesDisplay(displayId)) return "ERR VD_DISPLAY_CHANGED";
        if (ms < 0 || ms > 60000) return "ERR VD_INVALID_DURATION";
        return pointerCommand(displayId, "swipe " + x1 + " " + y1 + " " + x2 + " " + y2 + " " + ms,
                x1, y1, x2, y2);
    }

    @Override public String keyOnDisplay(int displayId, String key) {
        if (!matchesDisplay(displayId)) return "ERR VD_DISPLAY_CHANGED";
        return sendDisplayKey(String.valueOf(displayId), key);
    }

    @Override public String keyOwned(String owner, int displayId, String k) {
        synchronized (this) {
            if (externalSurface == null || owner == null || owner.isEmpty() || !owner.equals(surfaceOwner))
                return "ERR owner-expired";
            if (displayId <= 0 || !String.valueOf(displayId).equals(displayIdText()))
                return "ERR display-changed";
        }
        // Never re-resolve the active display after releasing the monitor.
        return sendDisplayKey(String.valueOf(displayId), k);
    }

    private String sendDisplayKey(String id, String k) {
        ScriptDisplayKey key = ScriptDisplayKey.fromWire(k);
        if (key == null) return "ERR VD_UNSUPPORTED_KEY";
        final int target = Integer.parseInt(id);
        if (!matchesDisplay(target)) return "ERR VD_DISPLAY_CHANGED";
        String reply = shell(key.command(target));
        if (key != ScriptDisplayKey.HOME) return reply;
        // Only observe this display. Never launch the phone launcher or repeat HOME.
        return VdHomeResult.verify(reply, new VdHomeResult.Probe() {
            public boolean current() { return matchesDisplay(target); }
            public boolean homeVisible() { return hasVisibleHomeTask(target); }
            public long now() { return SystemClock.elapsedRealtime(); }
            public void pause(long ms) { SystemClock.sleep(ms); }
        });
    }

    @SuppressWarnings("deprecation")
    private boolean hasVisibleHomeTask(int target) {
        if (target <= 0 || android.os.Build.VERSION.SDK_INT < 29) return false;
        try {
            android.app.ActivityManager manager = ctx.getSystemService(android.app.ActivityManager.class);
            for (android.app.ActivityManager.RunningTaskInfo task : manager.getRunningTasks(64)) {
                if (task.getClass().getField("displayId").getInt(task) != target) continue;
                if (android.os.Build.VERSION.SDK_INT >= 32 && !task.isVisible()) continue;
                android.content.Intent base = task.baseIntent;
                return base != null && task.topActivity != null
                        && android.content.Intent.ACTION_MAIN.equals(base.getAction())
                        && (base.hasCategory(android.content.Intent.CATEGORY_HOME)
                            || base.hasCategory(android.content.Intent.CATEGORY_SECONDARY_HOME))
                        && task.topActivity.equals(base.getComponent());
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
        return false;
    }

    /* ---------------- HTTP ---------------- */

    private void startHttp() throws Exception {
        if(server!=null && !server.isClosed()) return;
        // The legacy VD2 port allows input and frame reads. Keep it on this device and
        // require the per-service token (VdHttpAuth) on every request.
        final ServerSocket listening = new ServerSocket(port, 16, java.net.InetAddress.getByName("127.0.0.1"));
        server=listening;
        Thread thread=new Thread(() -> {
            while(!listening.isClosed()) {
                Socket socket;
                try {
                    socket=listening.accept();
                } catch(Throwable error) {
                    if(listening.isClosed()) return;
                    android.util.Log.w("VdDisplay","http accept failed: "+error);
                    return;
                }
                if(!httpClients.tryAcquire()) {
                    try { socket.close(); } catch(Throwable ignored) { }
                    continue;
                }
                DisplayLease accepted = vd;
                try {
                    Thread client=new Thread(() -> {
                        try { serve(socket, listening, accepted); }
                        finally { httpClients.release(); }
                    },"vd-http-client"); client.setDaemon(true); client.start();
                } catch(Throwable spawnFailed) {
                    httpClients.release();
                    try { socket.close(); } catch(Throwable ignored) { }
                    android.util.Log.w("VdDisplay","http client spawn failed: "+spawnFailed);
                }
            }
        },"vd-http");
        thread.setDaemon(true); thread.start();
    }

    // Never allow a request queued on an old listener to stop a replacement.
    synchronized String stopHttp(ServerSocket listener, DisplayLease accepted) {
        if (server != listener || vd != accepted || accepted == null) return "ERR VD_DISPLAY_CHANGED";
        String result = stop();
        if (!"OK".equals(result)) return result;
        // HTTP does not pass through VdHost's system-side verification.
        try {
            if (!accepted.valid()) return "OK";
        } catch (RuntimeException failure) {
            android.util.Log.w("VdDisplay", "HTTP display removal check failed", failure);
        }
        return "ERR VD_DISPLAY_RELEASE_UNCONFIRMED displayId=" + accepted.id();
    }

    private void serve(Socket s, ServerSocket listener, DisplayLease accepted) {
        try {
            s.setSoTimeout(5000);
            InputStream in = s.getInputStream();
            VdHttpAuth.Request request;
            byte[] body;
            try {
                String head = VdHttpAuth.readHead(in);
                // Auth/Origin/Host/size checks happen before a single body byte is read.
                request = VdHttpAuth.parse(head, port, httpToken);
                body = request.contentLength > 0
                        ? VdHttpAuth.readBody(in, request.contentLength) : new byte[0];
            } catch (VdHttpAuth.Rejected rejected) {
                reply(s, rejected.status, "application/json",
                        VdHttpAuth.errorJson(rejected.code).getBytes(StandardCharsets.UTF_8),
                        SHOT_CACHE_HEADERS);
                return;
            }
            String path = request.path;
            String js = new String(body, StandardCharsets.UTF_8);
            if (path.startsWith("/shot")) {
                serveShot(s);
            } else if (path.startsWith("/status")) {
                reply(s,200,"application/json",status().getBytes("UTF-8"));
            } else if (path.equals("/display/stop") || path.startsWith("/display/stop?")) {
                String result = stopHttp(listener, accepted);
                boolean ok = "OK".equals(result);
                String bodyText = ok ? "{\"ok\":true}"
                        : "{\"ok\":false,\"error\":" + org.json.JSONObject.quote(result) + "}";
                reply(s, ok ? 200 : 503, "application/json",
                        bodyText.getBytes(StandardCharsets.UTF_8), SHOT_CACHE_HEADERS);
            } else if (path.startsWith("/input/tap")) {
                reply(s, 200, "application/json", ("{\"result\":\"" + tap(i(js, "x"), i(js, "y")) + "\"}").getBytes("UTF-8"));
            } else if (path.startsWith("/input/swipe")) {
                int ms = i(js, "ms"); if (ms <= 0) ms = 300;
                reply(s, 200, "application/json", ("{\"result\":\"" + swipe(i(js, "x1"), i(js, "y1"), i(js, "x2"), i(js, "y2"), ms) + "\"}").getBytes("UTF-8"));
            } else if (path.startsWith("/input/key")) {
                reply(s, 200, "application/json", ("{\"result\":\"" + key(str(js, "key", "")) + "\"}").getBytes("UTF-8"));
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
            String head = "HTTP/1.1 " + code + " " + VdHttpAuth.reason(code)
                    + "\r\nContent-Type: " + type
                    + "\r\nContent-Length: " + data.length
                    + "\r\nX-Content-Type-Options: nosniff\r\n" + headers
                    + "Connection: close\r\n\r\n";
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
