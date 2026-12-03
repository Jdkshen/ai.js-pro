package com.stardust.autojs.components;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 文件形态组件加载器（task-148 PoC）：<b>不装 APK</b>，从 App 私有目录里加载一个组件。
 *
 * <p>约定的组件目录（v1，与方案文档一致）：
 * <pre>
 * &lt;filesDir&gt;/components/&lt;id&gt;/&lt;version&gt;/
 *     component.json          清单（schema/id/version/entry/native）
 *     dex/classes.dex         DexClassLoader 的 dexPath（可以是 .dex，也可以是含 classes.dex 的 jar）
 *     lib/&lt;abi&gt;/*.so          可选的 native 库（DT_NEEDED 依赖在前）
 *     assets/**               可选：普通文件目录（不用 AssetManager.addAssetPath，纯文件读）
 *     READY                   安装完成标记（version|abi|files|source）
 * 同级 &lt;filesDir&gt;/components/&lt;id&gt;/active 记录当前生效的 version。
 * </pre>
 *
 * <p><b>与既有插件链路（APK 形态）零耦合</b>：不读 PackageManager、不改 {@code PluginNativeLoader}
 * （插件仍是 APK，仍按 {@code files/plugins/<pkg>/<ver>/lib} 落盘 + 绝对路径 System.load）。
 * 本类只是新增一条独立分支，不被既有代码引用。
 *
 * <p><b>本形态拿不到什么（硬约束，方案里必须写）</b>：
 * <ol>
 *   <li>组件里若有 Activity/Service/Provider/Receiver 则<b>做不到</b> —— 这些必须由 PackageManager 登记，
 *       纯文件形态没有安装态，系统不解析组件里的 AndroidManifest。</li>
 *   <li>已 {@code System.load} 的 .so <b>无法卸载</b>（Android 无 dlclose 公开 API）⇒ 升级只能换新版本目录
 *       并<b>重启进程</b>；本进程内新旧两份 .so 会同时映射（符号/全局状态可能打架）。</li>
 *   <li>权限只能靠宿主：组件没有自己的 uid，声明不了权限，运行时只能<b>借用宿主</b>已授权的
 *       （存储/无障碍/悬浮窗等）。</li>
 * </ol>
 *
 * <p>证据采集：{@link Result} 里带 {@code mapsHits}（/proc/self/maps 里能否看到组件 .so 的绝对路径，
 * 用于「旧版本已加载 ⇒ 必须重启」的判据）、{@code duplicateLoad}（同路径二次 System.load 的行为）、
 * 以及 {@link #probeDirControl}（librarySearchPath 传 null 的对照实验）。
 */
public final class FileComponentLoader {

    public static final String TAG = "FileComponentLoader";
    /** 私有根目录名：{@code <filesDir>/components}。 */
    public static final String ROOT_DIR = "components";
    /** 标记文件：{@code <root>/<id>/active} 里写着当前生效的 version。 */
    public static final String ACTIVE_MARKER = "active";
    /** 标记文件：{@code <versionDir>/READY}（与 PluginNativeLoader 的 READY 同风格：version|abi|files|source）。 */
    public static final String READY_MARKER = "READY";
    /** odex 输出目录名：{@code <codeCacheDir>/components/<id>/<version>}。 */
    public static final String OPT_DEX_DIR = "components";
    private static final int MAX_LIBS = 64;
    private static final Set<String> LOADED_LIBS = new LinkedHashSet<String>();

    private FileComponentLoader() { }

    // ------------------------------------------------------------------ 目录

    /** 组件私有根：{@code <filesDir>/components}（会自动建）。 */
    public static File root(Context context) {
        File dir = new File(context.getFilesDir(), ROOT_DIR);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            Log.w(TAG, "C-COMP: cannot create components root " + dir.getAbsolutePath());
        }
        return dir;
    }

    /** 某个组件目录的父目录 {@code <root>/<id>}。 */
    public static File componentBase(Context context, String id) {
        return new File(root(context), id);
    }

    /** 指定版本目录 {@code <root>/<id>/<version>}。 */
    public static File versionDir(Context context, String id, String version) {
        return new File(componentBase(context, id), version);
    }

    /** 当前生效目录（读 {@code active} 标记）；没有安装过则 null。 */
    public static File activeDirOrNull(Context context, String id) {
        File base = componentBase(context, id);
        File marker = new File(base, ACTIVE_MARKER);
        if (!marker.isFile()) {
            return null;
        }
        String version;
        try {
            version = ComponentArchive.readText(marker).trim();
        } catch (Exception error) {
            Log.w(TAG, "C-COMP: read active marker failed id=" + id + " : " + error);
            return null;
        }
        if (version.isEmpty() || version.contains("..") || version.indexOf('/') >= 0) {
            Log.w(TAG, "C-COMP: active marker unsafe id=" + id + " version=" + version);
            return null;
        }
        File dir = new File(base, version);
        return new File(dir, ComponentManifest.FILE_NAME).isFile() ? dir : null;
    }

    // ------------------------------------------------------------------ 安装

    /**
     * 解压安装：<b>先验清单、再落盘</b>（清单不合法时一个字节都不写）。
     *
     * <p>落点永远是 {@code <root>/<id>/<version>/}（版本隔离）：同一 version 已存在时默认拒绝
     * （{@code COMPONENT_VERSION_EXISTS}）—— 该版本的 .so 可能已经被 load 进本进程，而 .so 不能卸载；
     * 覆盖安装请 bump component.json 的 version，或显式 {@code replaceExisting=true} 并接受
     * 「重启前新旧两份都在内存里」。
     *
     * @return 解压后的版本目录
     */
    public static File installFromZip(Context context, File zipFile, String id, boolean replaceExisting) {
        String effectiveId = id == null ? "" : id.trim();
        if (effectiveId.isEmpty() || effectiveId.contains("..")
                || effectiveId.indexOf('/') >= 0 || effectiveId.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("安装组件需要合法 id（[A-Za-z0-9._-]，不含路径）：" + id);
        }
        // 1) 先读包里的 component.json（不落盘）
        byte[] manifestBytes = ComponentArchive.readZipEntry(zipFile, ComponentManifest.FILE_NAME, 64 * 1024);
        ComponentManifest manifest = ComponentManifest.parse(
                new String(manifestBytes, Charset.forName("UTF-8")));
        if (!effectiveId.equals(manifest.id)) {
            throw new IllegalArgumentException("组件 id 与清单不一致：请求=" + effectiveId + " 清单=" + manifest.id);
        }
        // 2) 版本目录：已存在 ⇒ 默认拒绝（.so 不可卸载，覆盖会让新旧两份同时存在）
        File base = componentBase(context, manifest.id);
        if (!base.isDirectory() && !base.mkdirs()) {
            throw new IllegalStateException("创建组件目录失败：" + base.getAbsolutePath());
        }
        File versionDir = new File(base, manifest.version);
        if (versionDir.exists()) {
            if (!replaceExisting) {
                throw new IllegalStateException("组件版本目录已存在：" + versionDir.getAbsolutePath()
                        + "（COMPONENT_VERSION_EXISTS）。.so 一旦 load 不能卸载，覆盖升级请先 bump version；"
                        + "确要覆盖传 replaceExisting=true 并接受本进程内新旧两份并存。");
            }
            ComponentArchive.deleteRecursively(versionDir);
        }
        // 3) 解压 + READY + active
        int files = ComponentArchive.extract(zipFile, versionDir);
        String abi = manifest.nativeAbi.isEmpty() ? primaryAbi() : manifest.nativeAbi;
        // READY 的字段形状照抄 PluginNativeLoader:103（versionCode|abi|copied|source），便于日志/排障对齐
        ComponentArchive.writeText(new File(versionDir, READY_MARKER),
                manifest.version + "|" + abi + "|" + files + "|source=zip");
        ComponentArchive.writeText(new File(base, ACTIVE_MARKER), manifest.version);
        Log.i(TAG, "C-COMP: installed id=" + manifest.id + " version=" + manifest.version
                + " files=" + files + " dir=" + versionDir.getAbsolutePath());
        return versionDir;
    }

    public static File installFromZip(Context context, File zipFile, String id) {
        return installFromZip(context, zipFile, id, false);
    }

    // ------------------------------------------------------------------ 探测

    /** 按 {@code active} 标记探测；没有安装过抛 {@code COMPONENT_NOT_INSTALLED}。 */
    public static Result probe(Context context, String id) {
        File dir = activeDirOrNull(context, id);
        if (dir == null) {
            throw new IllegalStateException("组件未安装：" + id + "（COMPONENT_NOT_INSTALLED，期望标记="
                    + new File(componentBase(context, id), ACTIVE_MARKER).getAbsolutePath() + "）");
        }
        return probeDir(context, dir);
    }

    /** 探测指定版本目录（正常路径：DexClassLoader 的 librarySearchPath = 组件 lib 目录）。 */
    public static Result probeDir(Context context, File componentDir) {
        return probeDirInternal(context, componentDir, true);
    }

    /**
     * 对照实验：librarySearchPath 传 <b>null</b>（其余完全相同）。
     *
     * <p>用途：证明「组件类里的 {@code System.loadLibrary("x")} 之所以能找到组件自己的 .so，
     * 是因为第 3 个参数 librarySearchPath 指到了组件 lib 目录」。期望：nativePing 失败，
     * 错误里点名 {@code UnsatisfiedLinkError: dlopen failed: library "libpoc.so" not found}。
     */
    public static Result probeDirControl(Context context, File componentDir) {
        return probeDirInternal(context, componentDir, false);
    }

    private static Result probeDirInternal(Context context, File componentDir, boolean useLibrarySearchPath) {
        ComponentManifest manifest;
        try {
            manifest = ComponentManifest.read(componentDir);
        } catch (Exception error) {
            throw new IllegalStateException("读组件清单失败（" + componentDir.getAbsolutePath() + "）：" + error, error);
        }
        Result result = new Result(manifest, componentDir);
        File idDir = componentDir.getAbsoluteFile().getParentFile();
        File storeRoot = idDir == null ? null : idDir.getParentFile();
        if (storeRoot == null) throw new IllegalStateException("组件目录缺少根目录：" + componentDir);
        ComponentUseLease.retainForProcess(storeRoot);
        ComponentRuntime.requireRestartOnlyIfForeignVersionsMapped(storeRoot, manifest.id, componentDir);
        result.deviceAbi = primaryAbi();
        result.librarySearchPath = useLibrarySearchPath;
        Log.i(TAG, "C-COMP: probe start id=" + manifest.id + " version=" + manifest.version
                + " manifest=" + manifest.toJsonString() + " dir=" + componentDir.getAbsolutePath()
                + " librarySearchPath=" + useLibrarySearchPath);

        // 0) 资产目录（纯文件读，不用 AssetManager.addAssetPath）
        File assetsDir = new File(componentDir, "assets");
        if (assetsDir.isDirectory()) {
            result.assetsDir = assetsDir.getAbsolutePath();
            result.assetsFiles = countFiles(assetsDir);
        }

        // 1) dex
        File dexFile = new File(componentDir, manifest.dexName);
        result.dexPath = dexFile.getAbsolutePath();
        if (!dexFile.isFile()) {
            result.error("DEX_MISSING", "组件目录里没有 dex：" + dexFile.getAbsolutePath()
                    + "（component.json 的 entry.dex=" + manifest.dexName + "，组件目录="
                    + componentDir.getAbsolutePath() + "）");
            return result;
        }

        // 2) 原生库目录 + ABI 校验 + （host 模式）宿主按绝对路径 load
        File libsDir = null;
        boolean nativeUsable = false;
        if (manifest.hasNative()) {
            String libsRelative = manifest.nativeAbi.isEmpty() ? "lib" : "lib/" + manifest.nativeAbi;
            libsDir = new File(componentDir, libsRelative);
            result.libsDir = libsDir.getAbsolutePath();
            if (!manifest.nativeAbi.isEmpty() && !manifest.nativeAbi.equals(primaryAbi())) {
                result.error("NATIVE_ABI_MISMATCH", "组件的 native.abi=" + manifest.nativeAbi
                        + " 与设备首选 ABI=" + primaryAbi() + " 不一致（库目录=" + libsDir.getAbsolutePath()
                        + "）。该组件包不能在本设备用，请下载对应 ABI 的组件包。");
            } else if (!libsDir.isDirectory()) {
                result.error("NATIVE_LIBS_DIR_MISSING", "组件声明了 native 库但目录不存在："
                        + libsDir.getAbsolutePath() + "（component.json 的 native.abi="
                        + (manifest.nativeAbi.isEmpty() ? "<empty>" : manifest.nativeAbi) + "）");
            } else {
                nativeUsable = true;
            }
            if (nativeUsable && ComponentManifest.LOAD_HOST.equals(manifest.nativeLoad)) {
                try {
                    loadHostAbsolute(componentDir, manifest, result);
                } catch (Throwable error) {
                    result.error("NATIVE_HOST_LOAD_FAILED", String.valueOf(error));
                    nativeUsable = false;
                }
            }
        }

        // 3) DexClassLoader：第 3 个参数 librarySearchPath 是「组件用自己的 ClassLoader 解析 .so」的入口
        File optDir = new File(new File(context.getCodeCacheDir(), OPT_DEX_DIR),
                manifest.id + "/" + manifest.version);
        if (!optDir.isDirectory() && !optDir.mkdirs()) {
            Log.w(TAG, "C-COMP: odex dir unavailable " + optDir.getAbsolutePath() + "（DexClassLoader 仍可构造）");
        }
        result.optDexDir = optDir.getAbsolutePath();
        probeWritable(optDir, result);
        ClassLoader componentLoader;
        try {
            componentLoader = new dalvik.system.DexClassLoader(
                    dexFile.getAbsolutePath(),
                    optDir.getAbsolutePath(),
                    (useLibrarySearchPath && libsDir != null) ? libsDir.getAbsolutePath() : null,
                    context.getClassLoader());
        } catch (Throwable error) {
            result.error("DEX_LOADER_FAILED", "构造 DexClassLoader 失败（dex=" + dexFile.getAbsolutePath()
                    + "，optDir=" + optDir.getAbsolutePath() + "，librarySearchPath="
                    + (useLibrarySearchPath && libsDir != null ? libsDir.getAbsolutePath() : "<null>") + "）：" + error);
            return result;
        }
        Log.i(TAG, "C-COMP: DexClassLoader ok dex=" + dexFile.getAbsolutePath()
                + " optDir=" + optDir.getAbsolutePath()
                + " librarySearchPath=" + ((useLibrarySearchPath && libsDir != null)
                        ? libsDir.getAbsolutePath() : "<null>")
                + " parent=" + context.getClassLoader());

        // 4) ping：证明「dex 里的类能加载 + 能被反射调用」
        try {
            result.ping = ComponentEntryProbe.invokeStaticString(
                    componentLoader, manifest.entryClass, manifest.pingMethod);
            result.pingOk = true;
        } catch (ComponentEntryProbe.ProbeException error) {
            result.error(error.code, error.getMessage() + context(componentDir, dexFile));
            Log.w(TAG, "C-COMP: ping failed id=" + manifest.id + " code=" + error.code
                    + " : " + error.getMessage());
        }

        // 5) nativePing：证明「组件自己的 .so 能被加载 + JNI 符号能被解析」
        if (manifest.hasNative() && nativeUsable) {
            try {
                result.nativePing = ComponentEntryProbe.invokeStaticString(
                        componentLoader, manifest.entryClass, manifest.nativePingMethod);
                result.nativeOk = true;
            } catch (ComponentEntryProbe.ProbeException error) {
                result.error(error.code, error.getMessage() + context(componentDir, dexFile));
                Log.w(TAG, "C-COMP: nativePing failed id=" + manifest.id + " code=" + error.code
                        + " : " + error.getMessage());
            }
            // 证据 2c：已映射的 .so 在 /proc/self/maps 里能看到绝对路径吗（升级要重启的判据）
            result.mapsHits = countMapsLines(libsDir);
            // 证据 2b：同一路径再 System.load 一次会怎样（no-op 还是抛）
            result.duplicateLoad = duplicateLoad(libsDir, manifest);
        }
        Log.i(TAG, "C-COMP: probe done id=" + manifest.id + " ping=" + result.ping
                + " native=" + result.nativePing + " ok=" + result.ok()
                + " mapsHits=" + result.mapsHits + " json=" + result.toJson());
        return result;
    }

    /**
     * mode=host：宿主自己用绝对路径 load 组件里的 .so（依赖在前：按 component.json 的 libraries 顺序）。
     *
     * <p>这条路是 A/B 对照：JNI 符号按「声明该 native 方法的类的 ClassLoader」解析，宿主 load 的库
     * 未必能被组件类看见（见 README「未验证边界」）。默认 value 走 mode=component。
     */
    private static void loadHostAbsolute(File componentDir, ComponentManifest manifest, Result result) {
        for (String name : manifest.nativeLibraries) {
            if (result.hostLoaded.size() >= MAX_LIBS) {
                throw new IllegalStateException("组件声明库数量超上限 " + MAX_LIBS + "（目录="
                        + componentDir.getAbsolutePath() + "）");
            }
            File lib = new File(componentDir, manifest.libraryRelativePath(name));
            if (!lib.isFile()) {
                throw new IllegalStateException("组件缺少声明的库：" + name + "（期望路径=" + lib.getAbsolutePath() + "）");
            }
            String abs = lib.getAbsolutePath();
            if (LOADED_LIBS.contains(abs)) {
                result.hostLoaded.add(name + "(already-loaded-in-process)");
                continue;
            }
            // 与 PluginNativeLoader:124 同一手法：私有目录里的 .so 只能用绝对路径 System.load
            System.load(abs);
            LOADED_LIBS.add(abs);
            result.hostLoaded.add(name);
            Log.i(TAG, "C-COMP: System.load(" + abs + ") ok");
        }
    }

    /** 证据 1c：optDir 是否真的可写（写一个小文件再删；失败原因逐字记录）。 */
    private static void probeWritable(File dir, Result result) {
        File probe = new File(dir, ".write-probe");
        try {
            ComponentArchive.writeText(probe, "probe");
            result.optDexDirWritable = probe.isFile();
            if (!probe.delete()) {
                Log.w(TAG, "C-COMP: write-probe could not be removed: " + probe.getAbsolutePath());
            }
        } catch (Throwable error) {
            result.optDexDirWritable = false;
            result.optDexDirWriteError = "写入 " + probe.getAbsolutePath() + " 失败：" + error;
            Log.w(TAG, "C-COMP: optDir not writable " + dir.getAbsolutePath() + " : " + error);
        }
    }

    /** 同路径二次 System.load 的实测行为（记录成一行文本，不改变流程）。 */
    private static String duplicateLoad(File libsDir, ComponentManifest manifest) {
        if (libsDir == null || manifest.nativeLibraries.isEmpty()) {
            return "skipped(no-libs)";
        }
        File lib = new File(libsDir, manifest.nativeLibraries.get(0));
        try {
            System.load(lib.getAbsolutePath());
            return "ok(no-throw) path=" + lib.getAbsolutePath();
        } catch (Throwable error) {
            return "threw=" + error + " path=" + lib.getAbsolutePath();
        }
    }

    /** /proc/self/maps 里含该目录绝对路径的行数（>0 说明 .so 已经映射进本进程）。 */
    private static int countMapsLines(File libsDir) {
        if (libsDir == null) {
            return -1;
        }
        String needle = libsDir.getAbsolutePath();
        FileInputStream in = null;
        try {
            in = new FileInputStream("/proc/self/maps");
            byte[] buffer = new byte[8192];
            StringBuilder text = new StringBuilder();
            int read;
            while ((read = in.read(buffer)) > 0) {
                text.append(new String(buffer, 0, read, Charset.forName("UTF-8")));
            }
            int hits = 0;
            for (String line : text.toString().split("\n")) {
                if (line.contains(needle)) {
                    hits++;
                }
            }
            return hits;
        } catch (IOException error) {
            Log.w(TAG, "C-COMP: read /proc/self/maps failed : " + error);
            return -1;
        } finally {
            if (in != null) {
                try { in.close(); } catch (IOException ignored) { }
            }
        }
    }

    private static int countFiles(File dir) {
        int count = 0;
        File[] children = dir.listFiles();
        if (children == null) {
            return 0;
        }
        for (File child : children) {
            count += child.isDirectory() ? countFiles(child) : 1;
        }
        return count;
    }

    /** 错误消息统一带上绝对路径（方案错误表要求「点名路径 + 原因」）。 */
    private static String context(File componentDir, File dexFile) {
        return "（组件目录=" + componentDir.getAbsolutePath() + "，dex=" + dexFile.getAbsolutePath() + "）";
    }

    // ------------------------------------------------------------------ 脚本入口

    /** 脚本友好：探测并返回 JSON 字符串（Rhino/QuickJS 直接 print）。 */
    public static String probeJson(Context context, String id) {
        return probe(context, id).toJson();
    }

    /** 脚本友好：对照实验（librarySearchPath=null）。 */
    public static String probeControlJson(Context context, String id) {
        File dir = activeDirOrNull(context, id);
        if (dir == null) {
            throw new IllegalStateException("组件未安装：" + id + "（COMPONENT_NOT_INSTALLED，期望标记="
                    + new File(componentBase(context, id), ACTIVE_MARKER).getAbsolutePath() + "）");
        }
        return probeDirControl(context, dir).toJson();
    }

    /** 脚本友好：一条调用完成「解压 → 探测」（真机验证用）。 */
    public static String installAndProbeJson(Context context, String zipPath, String id) {
        installFromZip(context, new File(zipPath), id);
        return probe(context, id).toJson();
    }

    static String primaryAbi() {
        if (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0) {
            return Build.SUPPORTED_ABIS[0];
        }
        return "arm64-v8a";
    }

    // ------------------------------------------------------------------ 结果

    /** 一次探测的结构化结果；{@link #toJson()} 是给脚本/日志看的稳定形状。 */
    public static final class Result {
        public final String id;
        public final String version;
        public final String entryClass;
        /** 生产装配方法名（component.json 的 entry.method）；本 PoC 只记录、不调用。 */
        public final String entryMethod;
        public final String dir;
        public final boolean nativeDeclared;
        public final String nativeLoad;
        public final String nativeAbi;
        public final List<String> nativeLibraries;
        public final List<String> errors = new ArrayList<String>();
        public final List<String> hostLoaded = new ArrayList<String>();

        public String deviceAbi = "";
        public String dexPath = "";
        public String libsDir = "";
        public String optDexDir = "";
        public String assetsDir = "";
        public int assetsFiles;
        /** 证据 1c：optDir（getCodeCacheDir() 子目录）能否真的写进去（真机钉「可写 dex 目录」）。 */
        public boolean optDexDirWritable;
        public String optDexDirWriteError = "";
        public boolean librarySearchPath;
        public int mapsHits = -1;
        public String duplicateLoad = "";
        public String ping;
        public String nativePing;
        public boolean pingOk;
        public boolean nativeOk;

        Result(ComponentManifest manifest, File dir) {
            this.id = manifest.id;
            this.version = manifest.version;
            this.entryClass = manifest.entryClass;
            this.entryMethod = manifest.entryMethod;
            this.dir = dir.getAbsolutePath();
            this.nativeDeclared = manifest.hasNative();
            this.nativeLoad = manifest.nativeLoad;
            this.nativeAbi = manifest.nativeAbi;
            this.nativeLibraries = manifest.nativeLibraries;
        }

        public void error(String code, String message) {
            errors.add("[" + code + "] " + message);
        }

        /** 总体是否通过：ping 成功，且（若声明了 native）nativePing 也成功。 */
        public boolean ok() {
            return pingOk && (!nativeDeclared || nativeOk);
        }

        public String toJson() {
            try {
                JSONObject json = new JSONObject();
                json.put("ok", ok());
                json.put("id", id);
                json.put("version", version);
                json.put("dir", dir);
                json.put("deviceAbi", deviceAbi);
                json.put("entryClass", entryClass);
                json.put("dexPath", dexPath);
                json.put("optDexDir", optDexDir);
                json.put("optDexDirWritable", optDexDirWritable);
                json.put("optDexDirWriteError", optDexDirWriteError);
                json.put("librarySearchPath", librarySearchPath);
                json.put("entryMethod", entryMethod);
                json.put("entryMethodInvoked", false);
                json.put("assetsDir", assetsDir);
                json.put("assetsFiles", assetsFiles);
                json.put("pingOk", pingOk);
                json.put("ping", ping == null ? JSONObject.NULL : ping);
                JSONObject nativeJson = new JSONObject();
                nativeJson.put("declared", nativeDeclared);
                nativeJson.put("load", nativeLoad);
                nativeJson.put("abi", nativeAbi);
                nativeJson.put("libraries", new JSONArray(nativeLibraries));
                nativeJson.put("libsDir", libsDir);
                nativeJson.put("hostLoaded", new JSONArray(hostLoaded));
                nativeJson.put("mapsHits", mapsHits);
                nativeJson.put("duplicateLoad", duplicateLoad);
                nativeJson.put("ok", nativeOk);
                nativeJson.put("ping", nativePing == null ? JSONObject.NULL : nativePing);
                json.put("native", nativeJson);
                json.put("errors", new JSONArray(errors));
                return json.toString();
            } catch (Exception error) {
                return "{\"ok\":false,\"id\":\"" + id + "\",\"errors\":[\"toJson failed: "
                        + String.valueOf(error).replace('"', '\'') + "\"]}";
            }
        }
    }
}
