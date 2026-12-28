package com.stardust.autojs.components;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 宿主侧的组件索引/门面：**唯一**把 {@code Context.getFilesDir()} 翻译成 {@code files/components} 的地方。
 *
 * <p>与 {@link ComponentStore} 的分工：Store 是纯逻辑（扫目录、贴版本、判 pending），Registry 只做三件事：
 * <ol>
 *   <li>把 Android 的 {@code Context} 变成根目录（并接管日志出口 {@link ComponentLog}）；</li>
 *   <li>把「资产/安装/回收」串成宿主可调用的静态入口（安装、启动期 GC、诊断 JSON）；</li>
 *   <li>记住「本进程的启动期 GC 只跑一次」（{@link #gcOnStartup}）。</li>
 * </ol>
 *
 * <p><b>与 APK 插件链路完全并存</b>：本类不读 PackageManager、不碰 {@code PluginNativeLoader}、
 * 不被任何既有代码反向依赖 ⇒ 现有 APK 组件的发现/加载/落盘行为逐字不变。
 *
 * <p>不改 {@code ComponentManifest}/{@code ComponentArchive}/{@code FileComponentLoader}/
 * {@code ComponentEntryProbe} 这 4 个 PoC 类（task-148 冻结）；本类只调用它们。
 */
public final class ComponentRegistry {

    public static final String TAG = "ComponentRegistry";

    /** 启动期 GC 的「每进程一次」闸门。 */
    private static final AtomicBoolean GC_STARTED = new AtomicBoolean(false);
    private static volatile String sGcSummary = "";

    static {
        installAndroidSink();
    }

    private ComponentRegistry() { }

    /**
     * 把纯逻辑层的日志出口换到 {@code android.util.Log}（幂等；失败不抛）。
     *
     * <p>为什么要有这一步：{@link ComponentStore}/{@link ComponentInstaller}/{@link ComponentGc} 刻意不
     * import android.*（为了能离线跑用例），但生产上失败必须进 logcat（本仓库既有教训：stdout 里的
     * printStackTrace 设备上看不到）。前缀统一 {@code C-COMP}，与 PoC 的 logcat 行同源可 grep。
     */
    public static void installAndroidSink() {
        ComponentLog.setSink(new ComponentLog.Sink() {
            @Override
            public void log(String level, String tag, String message, Throwable error) {
                String text = ComponentLog.PREFIX + " " + tag + ": " + message;
                try {
                    if ("E".equals(level)) {
                        Log.e(tag, text, error);
                    } else if ("W".equals(level)) {
                        if (error == null) {
                            Log.w(tag, text);
                        } else {
                            Log.w(tag, text, error);
                        }
                    } else if ("I".equals(level)) {
                        Log.i(tag, text);
                    } else {
                        Log.d(tag, text);
                    }
                } catch (Throwable ignored) {
                    // Log 本身不可用时只能放弃（例如极端早期的类初始化），绝不因此让安装/加载失败
                }
            }
        });
    }

    // ------------------------------------------------------------------ 目录 / 索引

    /** 组件根目录 {@code <filesDir>/components}（会尝试建目录；建不出来点名告警，不抛）。 */
    public static File root(Context host) {
        File dir = new File(host.getFilesDir(), ComponentStore.ROOT_DIR);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            ComponentLog.w(TAG, "cannot create components root " + dir.getAbsolutePath());
        }
        return dir;
    }

    /** 扫描并建索引（每次调用都重新扫；组件数量是个位数，缓存反而会带来「列表不刷新」这一类 bug）。 */
    public static ComponentStore.ScanResult scan(Context host) {
        return ComponentStore.scan(root(host));
    }

    /** id → 当前生效组件（扫描结果的只读拷贝）。 */
    public static Map<String, ComponentDescriptor> index(Context host) {
        return scan(host).activeById;
    }

    /** 已安装（active 可用）的组件 id 列表。 */
    public static List<String> installedIds(Context host) {
        return new ArrayList<String>(index(host).keySet());
    }

    /** 当前生效的组件描述；未安装抛 {@code COMPONENT_NOT_INSTALLED}（消息里带期望的 active 绝对路径）。 */
    public static ComponentDescriptor active(Context host, String id) {
        ComponentBundledInstaller.ensureDeclared(host, id);
        File dir = root(host);
        ComponentDescriptor active = ComponentStore.requireActive(dir, id);
        ComponentTransaction.checkPublisher(dir, id, active.version());
        return active;
    }

    /** 当前生效的组件描述；未安装返回 null（「优先文件形态、否则回落 APK」的判定入口）。 */
    public static ComponentDescriptor activeOrNull(Context host, String id) {
        ComponentBundledInstaller.ensureDeclared(host, id);
        File dir = root(host);
        ComponentDescriptor active = ComponentStore.activeOrNull(dir, id);
        if (active != null) {
            try { ComponentTransaction.checkPublisher(dir, id, active.version()); }
            catch (ComponentException bad) { ComponentLog.w(TAG, bad.getMessage()); return null; }
        }
        return active;
    }

    /** 「新版本已下载，重启 App 生效」：磁盘最新版本 ≠ 本进程已加载版本时返回磁盘最新版本。 */
    public static String pendingUpgrade(Context host, String id, String loadedVersion) {
        return ComponentStore.pendingUpgrade(root(host), id, loadedVersion);
    }

    /** 诊断 JSON（组件管理页/日志同源：active 列表 + 坏条目 problems）。 */
    public static String json(Context host) {
        return ComponentStore.toJson(root(host));
    }

    // ------------------------------------------------------------------ 安装 / 卸载 / 回收

    /** 宿主首选 ABI（复用 PoC 的判定，避免两处口径）。 */
    public static String deviceAbi() {
        return FileComponentLoader.primaryAbi();
    }

    /** 宿主 versionCode（{@code <= 0} = 不判 minAppVersion，与 ComponentAutoProvisioner 同语义）。 */
    static int hostAppVersionCode(Context host) {
        try {
            return host.getPackageManager().getPackageInfo(host.getPackageName(), 0).versionCode;
        } catch (Throwable error) {
            ComponentLog.w(TAG, "取宿主 versionCode 失败（按 0 处理 = 不判 minAppVersion）：" + error);
            return 0;
        }
    }

    /**
     * 装一个组件 zip（校验 → 解压 → READY → active）；失败点名。
     *
     * <p>手动 ZIP 安装（Flutter {@code componentsFileInstall} / MCP {@code file_component_install}）
     * 不走目录选条目的 minAppVersion 过滤，所以这里把宿主 versionCode 交给安装器校验；读不到按 0 =
     * 不判（与下载路径同语义）。</p>
     */
    public static ComponentInstaller.Result install(Context host, File zipFile, String expectedId,
                                                   boolean replaceExisting) {
        return ComponentInstaller.install(new ComponentInstaller.InstallRequest(root(host), zipFile)
                .expectedId(expectedId).replaceExisting(replaceExisting).deviceAbi(deviceAbi())
                .appVersionCode(hostAppVersionCode(host)));
    }

    /** Preview both complete snapshots before approving a rollback, including dependency-only updates. */
    public static ComponentTransaction.RollbackPlan rollbackPlan(Context host, String id) {
        return ComponentTransaction.rollbackPlan(root(host), id);
    }

    public static ComponentDescriptor rollback(Context host, ComponentTransaction.RollbackPlan plan) {
        return ComponentTransaction.rollback(root(host), plan, deviceAbi(),
                hostAppVersionCode(host), ComponentRelease.Trust.HOST);
    }

    /** Compatibility entry point for a change of root version only. */
    public static ComponentDescriptor rollback(Context host, String id, String currentVersion, String targetVersion) {
        File dir = root(host);
        ComponentTransaction.rollback(dir, id, currentVersion, targetVersion, deviceAbi(),
                hostAppVersionCode(host), ComponentRelease.Trust.HOST);
        return ComponentStore.requireActive(dir, id);
    }

    /** 卸载 = 删 active 标记（立刻不可见）；目录由 {@link #gcOnStartup} 回收。 */
    public static boolean deactivate(Context host, String id) {
        boolean deactivated = ComponentStore.deactivate(root(host), id);
        if (deactivated) ComponentAutoProvisioner.onDeactivated(host, id);
        return deactivated;
    }

    /**
     * 启动期回收（**每个进程只跑一次**，幂等）。
     *
     * <p>调用方：任意「进程启动早期」的点（例如 Application.onCreate 之后的后台线程、
     * 或第一个脚本执行前的准备阶段）。**必须在后台线程调**——这里会读 maps、遍历目录、删旧版本。
     *
     * <p>判据见 {@link ComponentGc#plan}：active 的不删、本进程已加载的不删、maps 里仍映射的不删；
     * 只有「确定没被映射的旧版本 + 陈旧安装临时目录」才删。读不到 maps 时只会更保守（不误删）。
     */
    public static ComponentGc.Result gcOnStartup(Context host) {
        if (!GC_STARTED.compareAndSet(false, true)) {
            ComponentLog.i(TAG, "gcOnStartup 已在本进程跑过（跳过）：" + sGcSummary);
            return new ComponentGc.Result(new ArrayList<String>(), new ArrayList<String>(),
                    new ArrayList<String>());
        }
        ComponentGc.Result result = ComponentGc.run(root(host), ComponentMaps.procSelf(),
                ComponentRuntime.loadedVersionDirs());
        sGcSummary = result.summary();
        ComponentLog.i(TAG, "gcOnStartup " + sGcSummary);
        return result;
    }

    /** Safe Application.onCreate hook. GC never deletes while another process holds a loader lease. */
    public static void gcOnStartupAsync(Context host) {
        final Context app = host.getApplicationContext() == null ? host : host.getApplicationContext();
        Thread worker = new Thread(new Runnable() {
            @Override public void run() {
                try { gcOnStartup(app); }
                catch (Throwable error) { ComponentLog.w(TAG, "startup GC skipped: " + error); }
            }
        }, "component-startup-gc");
        worker.setDaemon(true);
        worker.start();
    }

    /** 供测试/诊断：本进程启动期 GC 是否已经跑过。 */
    public static boolean gcStarted() {
        return GC_STARTED.get();
    }
}
