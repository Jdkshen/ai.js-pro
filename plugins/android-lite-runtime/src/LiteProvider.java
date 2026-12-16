// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import org.json.*;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.*;

public final class LiteProvider extends ContentProvider {
    private static final String CLIENT = "com.jdkshen.aijspro";
    private static volatile LiteProvider current;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final ExecutorService CLEANER = Executors.newSingleThreadExecutor();
    static final String LEASE = "com.jdkshen.aijspro.lite.lease";
    private String serviceLease;
    private final Rom importer = new Rom();
    private File base;
    private SharedPreferences prefs;
    private Intent keeper;
    private Helper engine;
    private JSONObject regional;
    private final Object controls = new Object();
    private final Object previews = new Object();
    private final GuestSurface surfaces = new GuestSurface();
    private GuestAdmin guestAdmin;
    private GuestNetwork guestNetwork;
    private long networkRevision;
    private String selected, session = "", state = "STOPPED", error = "";
    private boolean boot;
    private final LiteGpu gpu = new LiteGpu();
    private int width, height, dpi, ram;
    private String note = "";

    @Override public boolean onCreate() {
        Context app = getContext();
        boolean embedded = CLIENT.equals(app.getPackageName());
        base = new File(app.getNoBackupFilesDir(), embedded ? "lite" : "i");
        if (!base.isDirectory() && !base.mkdirs()) return false;
        prefs = app.getSharedPreferences(embedded ? "lite_instances" : "instances", Context.MODE_PRIVATE);
        guestAdmin = new GuestAdmin(prefs);
        guestNetwork = new GuestNetwork(app, this::networkChanged);
        selected = prefs.getString("selected", "");
        if (!valid(selected)) selected = first();
        loadProfile();
        keeper = new Intent(app, GuestService.class);
        current = this;
        File[] retired = base.listFiles();
        if (retired != null) for (File file : retired) queueCleanup(file);
        return true;
    }

    // A delayed onDestroy from an earlier stop must not take down a new instance.
    static void stopIfOrphaned(String lease) {
        LiteProvider provider = current;
        if (provider != null) synchronized (provider) {
            if (lease == null || !lease.equals(provider.serviceLease)) return;
            provider.serviceLease = null;
            provider.guestAdmin.clear();
            provider.surfaces.detach();
            if (provider.engine == null) return;
            provider.state = "FAILED";
            provider.error = "轻量 Android 前台服务意外停止";
            try { provider.engine.call("stop", provider.selected); }
            catch (IOException e) { provider.error += " · " + e.getMessage(); }
            finally { provider.releaseRuntime(); }
        }
    }

    private void hold(boolean wanted) {
        if (wanted == (serviceLease != null)) return;
        if (wanted) {
            String lease = UUID.randomUUID().toString();
            if (getContext().startForegroundService(new Intent(keeper).putExtra(LEASE, lease)) == null)
                throw new IllegalStateException("无法启动轻量 Android 前台服务");
            serviceLease = lease;
        } else {
            serviceLease = null;
            getContext().stopService(keeper);
        }
    }

    private boolean valid(String id) {
        return id.matches("i[0-9a-f]{8}") && Files.isDirectory(new File(base,id).toPath(),LinkOption.NOFOLLOW_LINKS)
                && new File(base,id+"/system.img").isFile() && new File(base,id+"/vendor.img").isFile();
    }

    private void removeInstance(String id) throws IOException {
        if (selected.equals(id)) throw new IOException("请先切换到其他实例");
        if (!valid(id)) throw new IOException("找不到实例");
        File retired = new File(base, "trash-" + id + "-" + UUID.randomUUID().toString().replace("-", ""));
        // Commit by rename only. A crash during recursive cleanup must never expose half an instance.
        Files.move(new File(base,id).toPath(), retired.toPath(), StandardCopyOption.ATOMIC_MOVE);
        prefs.edit().remove(id).remove(id+"w").remove(id+"h").remove(id+"d").remove(id+"m")
                .remove("guestAdmin.scale." + id).remove(GuestPhone.KEY + id).apply();
        GuestLocale.clear(prefs, id);
        queueCleanup(retired);
    }

    private void queueCleanup(File retired) {
        if (!base.equals(retired.getParentFile()) || !retired.getName().matches("trash-i[0-9a-f]{8}-[0-9a-f]{32}")) return;
        if (!runtimeInstalled()) return;
        CLEANER.execute(() -> {
            if (!Files.isDirectory(retired.toPath(), LinkOption.NOFOLLOW_LINKS)) return;
            try (Helper cleaner = new Helper(base, runtimeDirectory(), "cleanup.log")) {
                cleaner.call("rmtree", retired.getAbsolutePath());
            } catch (IOException | RuntimeException e) {
                android.util.Log.w("LiteProvider", "实例已移除，残余文件将在下次启动时清理", e);
            }
        });
    }

    private boolean bundledHost() { return CLIENT.equals(getContext().getPackageName()); }
    private boolean runtimeInstalled() {
        return !bundledHost() || LitePayload.installed(getContext());
    }
    private String runtimeDirectory() throws IOException {
        return bundledHost() ? LitePayload.require(getContext()).getAbsolutePath()
                : getContext().getApplicationInfo().nativeLibraryDir;
    }
    private String first() {
        String[] items = base.list();
        if (items != null) for (String id : items) if (valid(id)) return id;
        return "";
    }
    private void loadProfile() {
        width = prefs.getInt(selected+"w",720);
        height = prefs.getInt(selected+"h",1280);
        dpi = prefs.getInt(selected+"d",320);
        ram = prefs.getInt(selected+"m",4096);
    }
    private void select(String id) {
        selected = id;
        prefs.edit().putString("selected",selected).apply();
        loadProfile();
        session = ""; error = ""; state = "STOPPED"; ueventConfigBytes = null;
        currentBootLog = false;
    }
    private File dir() { return new File(base,selected); }
    private File fb() { return new File(dir(),"shared/vinefb"); }
    private boolean active() { return !state.equals("STOPPED") && !state.equals("FAILED"); }
    private boolean installed() { return new File(base,"rom/system.img").isFile() && new File(base,"rom/vendor.img").isFile(); }

    private void create(String label, String mode) throws Exception {
        GuestLocale.validateMode(mode);
        if (!installed()) throw new IOException("请先导入 Android 系统镜像");
        String id = "i"+UUID.randomUUID().toString().substring(0,8);
        Rom.createInstance(base, id);
        prefs.edit().putString(id + GuestLocale.MODE, mode).putString(id,label.isEmpty() ? "Android 13 · " + id.substring(1,5) : label).apply();
        select(id);
    }

    private void beginImport(Bundle extras) throws Exception {
        if (installed()) throw new IOException("系统镜像已安装，可直接新建实例");
        ParcelFileDescriptor src = extras == null ? null : extras.getParcelable("rom");
        if (src == null) throw new IOException("缺少镜像文件");
        ParcelFileDescriptor fd;
        try {
            hold(true);
            fd = src.dup();
        } catch (Exception e) { hold(false); throw e; }
        state = "IMPORTING"; error = ""; note = "校验系统镜像和厂商镜像";
        WORKER.execute(() -> {
            try {
                importer.install(fd, base);
                synchronized (this) { create("", "phone"); note = ""; hold(false); }
            } catch (Exception e) {
                synchronized (this) { state = "FAILED"; error = e.toString(); note = ""; hold(false); }
            }
        });
    }

    private Integer ueventConfigBytes;
    private boolean autoGraphics;
    private boolean currentBootLog;
    private long checkAfter;
    private Boolean storageReady, networkReady, servicesReady;
    private Helper checking;

    // Query the guest's actual primary volume and default network. No periodic polling
    // and no test requests to public servers. Never delay touch handling with a UI-thread dump.
    private synchronized void networkChanged() {
        ++networkRevision;
        networkReady = null;
        checkAfter = 0;
        checkServices();
    }

    private void checkServices() {
        if (!boot || engine == null || !state.equals("RUNNING") || checking == engine
                || SystemClock.elapsedRealtime() < checkAfter) return;
        final Helper currentEngine = engine;
        final String instance = selected;
        final String checkedSession = session;
        final boolean syncLocale = regional == null;
        final boolean inspectUevent = ueventConfigBytes == null;
        final long revision = networkRevision;
        checking = currentEngine;
        WORKER.execute(() -> {
            JSONObject locale = syncLocale
                    ? GuestLocale.sync(getContext(), new File(base, instance), currentEngine, prefs) : null;
            Integer configured = null;
            if (inspectUevent) {
                try { configured = GuestUevent.inspect(new File(base, instance)); }
                catch (IOException ignored) { /* No verified evidence for this boot. */ }
            }
            Boolean storage = null, online = null, services = null;
            try {
                String output = currentEngine.call("exec", instance, "4000", "/system/bin/sh","-c",
                        "dumpsys mount | grep -F -A 1 'VolumeInfo{emulated;0}' | head -2; "
                        + "dumpsys connectivity | grep -E 'Active default network:|NetworkAgentInfo.*InterfaceName: eth0' | head -6"
                        + GuestBootEvidence.SERVICE_PROBE);
                services = GuestBootEvidence.services(output);
                if (output.startsWith("exit=0")) {
                    storage = output.contains("state=MOUNTED") && output.contains("emulated;0");
                    online = guestNetwork.check(new File(base, instance), currentEngine, output).optBoolean("ready");
                }
            } catch (Exception ignored) { /* unknown remains different from false */ }
            synchronized (LiteProvider.this) {
                if (checking == currentEngine) checking = null;
                if (currentEngine == engine && checkedSession.equals(session) && "RUNNING".equals(state)) {
                    if (configured != null) ueventConfigBytes = configured;
                    servicesReady = services;
                    if (locale != null) regional = locale;
                    storageReady = storage;
                    if (revision != networkRevision) {
                        checkAfter = 0;
                        checkServices();
                        return;
                    }
                    networkReady = online;
                    checkAfter = SystemClock.elapsedRealtime() +
                            (Boolean.TRUE.equals(storage) && Boolean.TRUE.equals(online) && Boolean.TRUE.equals(services) ? 60000 : 12000);
                }
            }
        });
    }

    private void releaseRuntime() {
        ++networkRevision;
        guestNetwork.stop();
        guestAdmin.clear();
        surfaces.detach();
        servicesReady = networkReady = storageReady = null; checking = null; checkAfter = 0; regional = null;
        if (engine != null) { engine.close(); engine = null; }
        boot = false; session = ""; hold(false);
    }
    private long lastRefresh;
    private void refresh() {
        lastRefresh = SystemClock.elapsedRealtime();
        if (engine == null) return;
        try {
            Properties p = new Properties();
            p.load(new StringReader(engine.call("status",selected)));
            boot = "1".equals(p.getProperty("boot"));
            switch (p.getProperty("state","error").toLowerCase(Locale.ROOT)) {
                case "booting": state = "STARTING"; break;
                case "running": state = "RUNNING"; currentBootLog = true; autoGraphics = false; break;
                case "paused": state = "PAUSED"; break;
                case "stopped": state = "STOPPED"; releaseRuntime(); break;
                default: throw new IOException(p.getProperty("error","客体启动失败"));
            }
        } catch (Exception e) {
            // Auto can retry a failed GPU boot once. A running session must never
            // be silently restarted, nor should an explicit stop trigger a reboot.
            if (GuestBootEvidence.initAttempted(e)) currentBootLog = true;
            String fatal = !boot && "STARTING".equals(state) ? GuestBootEvidence.firstError(dir(), e) : "";
            if (!fatal.isEmpty() || GuestBootEvidence.preparationFailure(e)) {
                error = GuestBootEvidence.failure(fatal, e);
            } else if (autoGraphics && gpu.usesHardware() && !boot && "STARTING".equals(state)) {
                autoGraphics = false;
                gpu.fallback("硬件模式启动未完成，已切换到软件渲染 · " + GuestBootEvidence.failure("", e));
                try {
                    engine.close(); engine = null;
                    launchEngine(width,height,dpi,ram,"software");
                    return;
                } catch (Exception retry) { error = GuestBootEvidence.failure("", e) + " · 软件重试：" + GuestBootEvidence.failure("", retry); }
            } else error = GuestBootEvidence.failure(fatal, e);
            state = "FAILED"; releaseRuntime();
        }
    }
    private void launchEngine(int w, int h, int d, int m, String graphics) throws IOException {
        currentBootLog = false;
        ueventConfigBytes = null;
        GuestUevent.inspect(dir()); // reject modified managed configs before the native helper can tune them
        guestAdmin.clear();
        surfaces.reset();
        if (fb().exists() && !fb().delete()) throw new IOException("无法清理旧画面");
        engine = new Helper(base, runtimeDirectory());
        engine.call("start",selected,dir().getAbsolutePath(),"width="+w,"height="+h,"dpi="+d,
                "ram_mb="+m,"graphics="+graphics,"refresh=30","boot_timeout=300");
        guestNetwork.start(engine);
    }
    private void start(JSONObject args) throws Exception {
        if (!valid(selected)) throw new IOException("未选择实例");
        if (!runtimeInstalled()) throw new IOException("请先下载虚拟机运行组件");
        int w = args.optInt("width",width), h = args.optInt("height",height);
        int d = args.optInt("dpi",dpi), m = args.optInt("memoryMiB",ram);
        if (w < 240 || w > 4096 || h < 240 || h > 4096 || (long)w*h > 9000000 ||
                d < 80 || d > 960 || (m != 2048 && m != 3072 && m != 4096))
            throw new IOException("显示参数或内存无效");
        if (dir().getUsableSpace() < (new File(dir(),"rootless/rootfs/system/bin/init").isFile() ? 300000000L : 3500000000L))
            throw new IOException("可用空间不足");
        try {
            currentBootLog = false;
            ueventConfigBytes = null;
            hold(true);
            GuestNetwork.prepare(getContext(), dir());
            String mode = args.optString("graphics","auto");
            String graphics = gpu.select(getContext(), mode);
            autoGraphics = "auto".equals(mode);
            launchEngine(w,h,d,m,graphics);
            prefs.edit().putInt(selected+"w",w).putInt(selected+"h",h)
                    .putInt(selected+"d",d).putInt(selected+"m",m).apply();
            loadProfile();
            session = UUID.randomUUID().toString(); state = "STARTING"; error = "";
        } catch (Exception e) { state = "FAILED"; error = e.toString(); releaseRuntime(); throw e; }
    }

    private JSONObject status() throws JSONException {
        checkServices();
        JSONArray list = new JSONArray();
        String[] items = base.list();
        if (items != null) {
            Arrays.sort(items);
            for (String id : items) if (valid(id)) list.put(new JSONObject()
                    .put("id",id).put("name",prefs.getString(id,id)).put("bytes",Rom.TOTAL).put("selected",id.equals(selected)));
        }
        boolean importing = state.equals("IMPORTING");
        boolean frame = engine != null && Frame.available(fb());
        String msg = state.equals("FAILED") ? error : importing ? note : state.equals("PAUSED") ? "已暂停" :
                boot ? "Android 系统已启动" : frame ? "已有画面，等待系统完成启动" :
                engine == null ? "" : "正在准备 Android，首次启动需要解压系统";
        return new JSONObject().put("state",state).put("sessionId",session).put("instanceId",selected)
                .put("localeMode", GuestLocale.mode(prefs, selected))
                .put("ueventConfigBytes", ueventConfigBytes)
                .put("servicesReady", servicesReady)
                .put("health", GuestBootEvidence.health(state, boot, servicesReady, frame))
                .put("networkReady",networkReady).put("storageReady",storageReady)
                .put("network",guestNetwork.describe()).put("guestAppsAvailable",true)
                .put("phoneIntegration",true).put("bluetoothPassthrough",false)
                .put("guestMagiskSupported",false)
                .put("regional",regional).put("fastPreview",true)
                .put("surfacePreview",true).put("surfaceStats",surfaces.status())
                .put("hostRootRequired",false).put("guestRootMode","emulated").put("guestSuBundled",false)
                .put("guestAdminEnabled",guestAdmin.enabled(session))
                .put("gpu", gpu.status(engine == null ? null : fb()))
                .put("guestGraphics",gpu.usesHardware() ? "gfxstream" : "software")
                .put("runtimeInstalled",runtimeInstalled()).put("preview",true).put("imageInstalled",installed()).put("instances",list)
                .put("name",prefs.getString(selected,"")).put("width",width).put("height",height)
                .put("dpi",dpi).put("memoryMiB",ram).put("bootCompleted",boot).put("canPause",boot)
                .put("screenAvailable",frame).put("lastError",error).put("bootMessage",msg)
                .put("archiveDone",importing ? importer.done : 0).put("archiveTotal",importing ? Rom.TOTAL : 0)
                .put("archiveNote",note);
    }

    // The guest protocol takes normalized coordinates. Target the center of each host pixel.
    private synchronized void touch(Helper owner, int action, int x, int y) throws IOException {
        if (owner != engine || !state.equals("RUNNING")) throw new IOException("实例或会话已变化");
        owner.event(selected, "touch " + action + " 0 1 0 " + ((x + 0.5) / width) + " " + ((y + 0.5) / height));
    }

    // Serialize controls, but let the renderer sample between individual pointer events.
    private Bundle pointer(JSONObject a, boolean swipe) throws Exception {
        final Helper owner;
        final int width, height;
        synchronized (this) {
            refresh();
            if (engine == null || !state.equals("RUNNING")) throw new IOException("实例尚未就绪");
            if (!selected.equals(a.optString("instanceId", selected)) || !session.equals(a.optString("sessionId",session)))
                throw new IOException("实例或会话已变化");
            owner = engine;
            width = this.width;
            height = this.height;
        }
        int x = a.getInt(swipe ? "x1" : "x"), y = a.getInt(swipe ? "y1" : "y");
        int x2 = swipe ? a.getInt("x2") : x, y2 = swipe ? a.getInt("y2") : y;
        if (Math.min(x,x2)<0 || Math.min(y,y2)<0 || Math.max(x,x2)>=width || Math.max(y,y2)>=height)
            throw new IOException("坐标越界");
        int duration = swipe ? Math.max(16,Math.min(a.optInt("durationMs",250),2000)) : 40;
        int steps = swipe ? Math.max(2,duration/16) : 1;
        long t = SystemClock.uptimeMillis();
        touch(owner, 0, x, y);
        try {
            for (int i=1; i<=steps; ++i) {
                SystemClock.sleep(Math.max(0,t+duration*i/steps-SystemClock.uptimeMillis()));
                if (swipe) touch(owner, 2, x+(x2-x)*i/steps, y+(y2-y)*i/steps);
            }
        } finally { touch(owner, 1, x2, y2); }
        synchronized (this) {
            if (owner != engine) throw new IOException("实例或会话已变化");
            Bundle result = new Bundle();
            result.putBoolean("dispatched", true);
            result.putString("json", status().toString());
            return result;
        }
    }

    private void requirePreviewTarget(JSONObject args) throws IOException {
        if (engine == null || session.isEmpty() || !session.equals(args.opt("sessionId"))
                || !selected.equals(args.opt("instanceId"))) throw new IOException("实例或会话已变化");
        if (!state.equals("RUNNING") && !state.equals("STARTING")) throw new IOException("实例未运行");
    }

    // The Surface reader runs only on its render worker. It owns a separate
    // sequence cache so an unrelated PNG/JPEG export cannot acknowledge it.
    private GuestSurface.Reader surfaceReader() {
        final File file = fb();
        final boolean hardware = gpu.usesHardware();
        final Context app = getContext();
        final Helper owner = engine;
        return new GuestSurface.Reader() {
            private final LiteGpu capture = new LiteGpu();
            @Override public Frame read(long since) throws IOException {
                if (hardware && !capture.usesHardware()) {
                    try {
                        if (!"gfxstream".equals(capture.select(app, "gfxstream")))
                            throw new IOException("SURFACE_GPU_UNAVAILABLE");
                    } catch (JSONException e) { throw new IOException("SURFACE_GPU_PROBE_FAILED", e); }
                }
                synchronized (LiteProvider.this) {
                    if (owner != engine) throw new IOException("SURFACE_REPLACED");
                }
                if (!Frame.available(file)) throw new IOException("NO_FRAME");
                return capture.previewFrame(file, since);
            }
        };
    }

    private Bundle surfacePreview(String arg, android.view.Surface incoming) throws Exception {
        final GuestSurface.Sink sink;
        final JSONObject args;
        final long since;
        try {
            args = new JSONObject(arg == null ? "{}" : arg);
            since = args.optLong("sinceSeq", -1L);
            if (since < -1 || since > 0xffffffffL) throw new IOException("INVALID_FRAME_SEQ");
            String id = GuestSurface.id(args);
            synchronized (this) {
                requirePreviewTarget(args);
                sink = surfaces.bind(id, args.getInt("width"), args.getInt("height"), incoming,
                        incoming == null ? null : surfaceReader());
                incoming = null; // Bound sink owns this Binder-side Surface from now on.
            }
        } finally { if (incoming != null) GuestSurface.dispose(incoming); }
        Bundle result = surfaces.present(sink, since);
        synchronized (this) {
            requirePreviewTarget(args);
            surfaces.check(sink);
        }
        return result;
    }

    private Bundle preview(JSONObject args) throws Exception {
        final boolean fast = args.optBoolean("fast", false);
        final Helper owner;
        final Frame frame;
        synchronized (this) {
            if (!state.equals("RUNNING") || SystemClock.elapsedRealtime() - lastRefresh >= 250) refresh();
            requirePreviewTarget(args);
            owner = engine;
            if (!Frame.available(fb())) throw new IOException("NO_FRAME");
            frame = gpu.preparePreview(fb(), args.optLong("sinceSeq",-1L), fast);
        }
        Bundle out = LiteGpu.encodePreview(frame, getContext().getCacheDir(), fast);
        try {
            synchronized (this) {
                requirePreviewTarget(args);
                if (owner != engine) throw new IOException("实例或会话已变化");
                gpu.ackPreview(frame, fast);
            }
            out.putString("json", "{}");
            return out;
        } catch (Exception e) {
            ParcelFileDescriptor fd = out.getParcelable(fast ? "jpeg" : "png");
            if (fd != null) fd.close();
            throw e;
        }
    }

    private synchronized Bundle dispatch(String action, JSONObject args, Bundle extras) throws Exception {
        if ("guest_admin".equals(action)) {
            if (!"disable".equals(args.opt("op"))) refresh();
            return guestAdmin.handle(engine, selected, session, state, args);
        }
        // A refresh can initiate GPU fallback. Stop the requested session directly
        // after validating its identity, without implicitly booting another guest.
        if (!action.equals("stop")) refresh();
        Bundle response = new Bundle();
        if (!action.equals("status") && (!selected.equals(args.optString("instanceId",selected)) ||
                !session.equals(args.optString("sessionId",session)))) throw new IOException("实例或会话已变化");
        if (action.equals("install_runtime") && bundledHost()) {
            if (active()) throw new IOException("请先停止实例再更新运行组件");
            ParcelFileDescriptor runtime = extras == null ? null : extras.getParcelable("runtime");
            if (runtime == null) throw new IOException("未收到虚拟机运行组件");
            LitePayload.install(getContext(), runtime);
            if (!runtimeInstalled()) throw new IOException("虚拟机运行组件校验失败");
            File[] retired = base.listFiles();
            if (retired != null) for (File f : retired) queueCleanup(f);
        } else if (action.equals("start") || action.equals("create") || action.equals("select") ||
                action.equals("remove") || action.equals("import") || action.equals("rename")) {
            if (active()) throw new IOException("请先停止当前实例");
            String id = args.optString("id","");
            String name = args.optString("name","").trim();
            if (name.length()>40) throw new IOException("名称过长");
            switch (action) {
                case "start": start(args); break;
                case "create": create(name, args.optString("localeMode", "phone")); break;
                case "import": beginImport(extras); break;
                default:
                    if (!valid(id)) throw new IOException("找不到实例");
                    if (action.equals("select")) select(id);
                    else if (action.equals("rename")) {
                        if (name.isEmpty()) throw new IOException("请输入名称");
                        prefs.edit().putString(id,name).apply();
                    } else removeInstance(id);
            }
        } else if (action.equals("install_apk") || action.equals("push") ||
                action.equals("pull") || action.equals("files")) {
            if (engine == null || !boot || !state.equals("RUNNING")) throw new IOException("请等待客体启动完成");
            if (session.isEmpty() || !session.equals(args.opt("sessionId")) || !selected.equals(args.opt("instanceId")))
                throw new IOException("请明确指定当前实例和会话");
            response.putString("json", status().toString());
            new GuestFiles(dir(), engine, action.equals("install_apk")).run(getContext(), action, args, extras, response);
            return response;
        } else if (action.equals("diagnostics") && valid(selected)) {
            StringBuilder log = new StringBuilder();
            if (engine != null && args.optBoolean("bootLog")) {
                String buffer = args.optBoolean("crash") ? "crash" : (args.optBoolean("system") ? "system" : "main");
                String out = args.optBoolean("storage") ?
                        engine.call("exec", selected, "3000", "/system/bin/logcat", "-d","-b","all","-t","2500","-v","brief",
                                "libfuse:V","FuseDaemon:V","FuseDaemonThread:V","ExternalStorageServiceImpl:I","UserDataPreparer:V","installd:V","vold:W","StorageManagerService:W","PackageManager:W","SystemServer:E","*:S") :
                        engine.call("exec", selected, "3000", "/system/bin/logcat", "-d","-b",buffer,"-t","180","-v","brief");
                response.putString("diag",out.substring(Math.max(0,out.length()-24000)));
                response.putString("json",status().toString());
                return response;
            }
            if (engine != null && args.optBoolean("selfTest")) {
                for (String name : new String[]{"/system/bin/boringssl_self_test64","/system/bin/true"}) {
                    try { log.append(name).append(": ").append(engine.call("exec", selected, "2000", name)).append("\n"); }
                    catch (IOException e) { log.append(e).append("\n"); }
                }
            }
            for (String name : new String[]{"prepare.log","init.log","binderd.log","vine_wl.log","vine_pulse.log","vine_kumquat.log"}) {
                File file = new File(dir(),"rootless/logs/"+name);
                if (!file.isFile() || !file.getCanonicalFile().equals(new File(base.getCanonicalFile(),selected+"/rootless/logs/"+name))) continue;
                try (RandomAccessFile f = new RandomAccessFile(file,"r")) {
                    byte[] buf = new byte[(int)Math.min(5500L,f.length())];
                    f.seek(f.length()-buf.length);
                    f.readFully(buf);
                    log.append("\n---").append(name).append("\n").append(new String(buf,"UTF-8"));
                }
            }
            if (args.optBoolean("libraries")) {
                StringBuilder libs = new StringBuilder();
                for (String file : new String[]{"linkerconfig/bootstrap/ld.config.txt","linkerconfig/default/ld.config.txt","linkerconfig/ld.config.txt", "apex/apex-info-list.xml"}) {
                    File info = new File(dir(),"rootless/rootfs/"+file);
                    libs.append(file).append(" bytes=").append(info.length()).append("\n");
                }
                if (engine != null) for (String name : new String[]{"app_process64","netd","surfaceflinger"}) {
                    try { String line = engine.call("exec",selected,"1800","/system/bin/linker64","--list","/system/bin/"+name);
                         libs.append(name).append(": ").append(line.substring(0,Math.min(470,line.length()))).append("\n"); }
                    catch (IOException e) { libs.append(e).append("\n"); }
                }
                response.putString("diag",libs.toString());
                response.putString("json",status().toString());
                return response;
            }
            File kmsg = new File(dir(),"rootless/rootfs/dev/kmsg");
            if (!currentBootLog) {
                log.append("\n未确认当前实例本次已进入 init，已略过可能属于上次启动的 kmsg。");
            } else if (kmsg.isFile() && kmsg.getCanonicalFile().equals(new File(base.getCanonicalFile(),selected+"/rootless/rootfs/dev/kmsg"))) {
                try (RandomAccessFile f = new RandomAccessFile(kmsg,"r")) {
                    // Keep the first fatal event. A guest reboot loop can bury its cause in repeated messages.
                    byte[] buf = new byte[(int)Math.min(GuestBootEvidence.HEAD_LIMIT,f.length())];
                    f.readFully(buf);
                    String start = new String(buf,"UTF-8");
                    if (args.optBoolean("early")) {
                        StringBuilder early = new StringBuilder();
                        for (String line : start.split("\n")) {
                            if (line.contains("apex") || line.contains("linkerconfig") || line.contains("logwrapper") || line.contains("ptmx"))
                                early.append(line).append("\n");
                        }
                        response.putString("diag",early.substring(0,Math.min(early.length(),18000)));
                        response.putString("json",status().toString());
                        return response;
                    }
                    log.append("\n---kmsg\n").append(GuestBootEvidence.excerpt(f, start));
                }
            }
            response.putString("diag", log.length() == 0 ? "尚无启动日志" : GuestBootEvidence.redact(log.toString()));
        } else if (!action.equals("status")) {
            if (engine == null) throw new IOException("实例未启动");
            switch (action) {
                case "stop":
                    guestAdmin.clear();
                    surfaces.detach();
                    autoGraphics = false; engine.call("stop",selected); refresh(); break;
                case "pause": case "resume":
                    guestAdmin.clear();
                    surfaces.detach();
                    engine.call(action,selected);
                    servicesReady = null;
                    session = UUID.randomUUID().toString();
                    refresh();
                    networkChanged();
                    break;
                case "screen":
                    if (!Frame.available(fb())) throw new IOException("NO_FRAME");
                    response.putParcelable("png",gpu.png(fb(),getContext().getCacheDir())); break;

                case "key":
                    if (!state.equals("RUNNING")) throw new IOException("实例尚未就绪");
                    int code = args.getInt("code");
                    if (code<1 || code>320) throw new IOException("无效按键");
                    engine.event(selected,"key "+code+" 1");
                    engine.event(selected,"key "+code+" 0");
                    response.putBoolean("dispatched",true); break;
                default: throw new IOException("不支持此操作");
            }
        }
        response.putString("json",status().toString());
        return response;
    }

    // Keep potentially long package-manager operations off the preview monitor.
    // The controls queue prevents switching instances in the middle of a user action.
    private Bundle settings(String method, JSONObject args) throws Exception {
        final Helper owner;
        final String instance, pin;
        synchronized (this) {
            refresh();
            requirePreviewTarget(args);
            if (!boot || !"RUNNING".equals(state)) throw new IOException("请等待虚拟机桌面就绪");
            owner = engine;
            instance = selected;
            pin = session;
        }
        Bundle result = "guest_apps".equals(method)
                ? GuestApps.handle(owner, instance, pin, "RUNNING", args)
                : GuestPhone.handle(getContext(), prefs, owner, instance, args);
        synchronized (this) {
            if (owner != engine || !instance.equals(selected) || !pin.equals(session))
                throw new IOException("实例或会话已变化");
        }
        return result;
    }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        PackageManager pm = getContext().getPackageManager();
        int caller = Binder.getCallingUid(), self = android.os.Process.myUid();
        if (CLIENT.equals(getContext().getPackageName())) {
            if (caller != self) throw new SecurityException("仅限应用内部调用");
        } else if (!CLIENT.equals(getCallingPackage()) || pm.checkSignatures(caller,self)
                != PackageManager.SIGNATURE_MATCH) throw new SecurityException("仅限同签名的 AI.js Pro");
        ParcelFileDescriptor runtime = extras == null ? null : extras.getParcelable("runtime");
        ParcelFileDescriptor rom = extras == null ? null : extras.getParcelable("rom");
        ParcelFileDescriptor file = extras == null ? null : extras.getParcelable("fd");
        long token = Binder.clearCallingIdentity();
        try {
            if ("surface_preview".equals(method)) {
                return surfacePreview(arg, extras == null ? null : extras.getParcelable("surface"));
            }
            JSONObject args = new JSONObject(arg == null ? "{}" : arg);
            if ("surface_release".equals(method)) {
                surfaces.release(GuestSurface.id(args));
                Bundle out = new Bundle();
                out.putString("json", "{}");
                return out;
            }
            if ("screen".equals(method) && args.optBoolean("preview")) {
                synchronized (previews) { return preview(args); }
            }
            synchronized (controls) {
                if ("guest_apps".equals(method) || "guest_phone".equals(method)) return settings(method, args);
                if ("tap".equals(method) || "swipe".equals(method)) return pointer(args, "swipe".equals(method));
                return dispatch(method,args,extras);
            }
        }
        catch (Exception e) {
            Bundle b = new Bundle();
            b.putString("error", e.toString());
            return b;
        } finally {
            if (runtime != null) try { runtime.close(); } catch (IOException ignored) {}
            if (rom != null) try { rom.close(); } catch (IOException ignored) {}
            if (file != null) try { file.close(); } catch (IOException ignored) {}
            Binder.restoreCallingIdentity(token);
        }
    }
    @Override public String getType(Uri uri) { return null; }
    @Override public Cursor query(Uri u,String[] p,String s,String[] a,String o) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
}

