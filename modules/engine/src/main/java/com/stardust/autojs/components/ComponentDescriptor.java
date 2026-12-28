package com.stardust.autojs.components;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 「已就绪的组件版本」描述：{@code <filesDir>/components/<id>/<version>/} 这一层的东西全部翻译成 File/字段。
 *
 * <p>与 {@link ComponentMetadata} 的分工：metadata 是「清单里写了什么」（安装前就能拿到），
 * descriptor 是「磁盘上这一个版本目录现在是什么样」（{@link #readyFile()} 存在才算装好）。
 *
 * <p>纯 {@code java.io}：不 import android.*，可在 JVM 上跑（离线用例用它断言 active 切换、
 * libsDir 拼接、READY 解析）。
 */
public final class ComponentDescriptor {

    /**
     * 隐式依赖库：清单写不进去（{@code ComponentManifest} 的库名校验不含 '+'），但运行期必须先 load。
     * 详见 {@link #hostLibraryLoadOrder()}。
     */
    public static final String IMPLICIT_DEPENDENCY_LIB = "libc++_shared.so";

    private final String id;
    private final String version;
    private final File versionDir;
    private final ComponentMetadata metadata;
    private final String readyRaw;
    private final String readyAbi;
    private final int readyFiles;
    private final String readySource;

    private ComponentDescriptor(String id, String version, File versionDir, ComponentMetadata metadata,
                                String readyRaw, String readyAbi, int readyFiles, String readySource) {
        this.id = id;
        this.version = version;
        this.versionDir = versionDir;
        this.metadata = metadata;
        this.readyRaw = readyRaw;
        this.readyAbi = readyAbi;
        this.readyFiles = readyFiles;
        this.readySource = readySource;
    }

    // ------------------------------------------------------------------ 构造

    /** 目录里是否有 {@code READY}（安装完成的唯一标记；安装器是「最后一步写它」）。 */
    public static boolean isReadyDir(File versionDir) {
        return versionDir != null && new File(versionDir, ComponentStore.READY_MARKER).isFile();
    }

    /**
     * 读一个版本目录。失败一律点名（缺 READY / 清单非法 / id 与目录名不一致）。
     *
     * @param versionDir 形如 {@code <root>/<id>/<version>}
     */
    public static ComponentDescriptor read(File versionDir) {
        return readVersion(versionDir, versionDir == null ? "" : versionDir.getName());
    }

    /** The installer also verifies quarantined directories before restoring their real name. */
    static ComponentDescriptor readVersion(File versionDir, String dirVersion) {
        if (versionDir == null || !versionDir.isDirectory()) {
            throw new ComponentException("COMPONENT_VERSION_DIR_MISSING", null,
                    versionDir == null ? null : versionDir.getAbsolutePath(),
                    "组件版本目录不存在");
        }
        File parent = versionDir.getParentFile();
        String dirId = parent == null ? "" : parent.getName();
        File readyFile = new File(versionDir, ComponentStore.READY_MARKER);
        if (!readyFile.isFile()) {
            throw new ComponentException("COMPONENT_NOT_READY", dirId, versionDir.getAbsolutePath(),
                    "组件版本目录没有 " + ComponentStore.READY_MARKER + " 标记（安装未完成或已被破坏）；"
                            + "请重新安装该组件");
        }
        ComponentMetadata metadata = ComponentMetadata.read(versionDir);
        if (!dirId.isEmpty() && !dirId.equals(metadata.id())) {
            throw new ComponentException("COMPONENT_ID_MISMATCH", dirId, versionDir.getAbsolutePath(),
                    "目录名 id=" + dirId + " 与 component.json 的 id=" + metadata.id() + " 不一致");
        }
        if (!dirVersion.equals(metadata.version())) {
            throw new ComponentException("COMPONENT_VERSION_MISMATCH", dirId, versionDir.getAbsolutePath(),
                    "目录名 version=" + dirVersion + " 与 component.json 的 version="
                            + metadata.version() + " 不一致（升级必须换新目录，不许覆盖运行中版本）");
        }
        String readyRaw = "";
        try {
            readyRaw = ComponentArchive.readText(readyFile).trim();
        } catch (Exception error) {
            throw new ComponentException("COMPONENT_READY_UNREADABLE", metadata.id(),
                    readyFile.getAbsolutePath(), "读 READY 标记失败：" + error, error);
        }
        String[] parts = readyRaw.split("\\|");
        if (parts.length < 3 || !metadata.version().equals(parts[0])) {
            throw new ComponentException("COMPONENT_NOT_READY", metadata.id(), readyFile.getAbsolutePath(),
                    "READY version does not match the component manifest");
        }
        ComponentInstaller.verifyExtracted(versionDir, metadata);
        String readyAbi = parts.length > 1 ? parts[1] : "";
        int readyFiles = -1;
        if (parts.length > 2) {
            try {
                readyFiles = Integer.parseInt(parts[2].trim());
            } catch (NumberFormatException ignored) {
                readyFiles = -1;
            }
        }
        String readySource = parts.length > 3 ? parts[3] : "";
        return new ComponentDescriptor(metadata.id(), metadata.version(), versionDir.getAbsoluteFile(),
                metadata, readyRaw, readyAbi, readyFiles, readySource);
    }

    // ------------------------------------------------------------------ 访问器

    public String id() {
        return id;
    }

    public String version() {
        return version;
    }

    public File versionDir() {
        return versionDir;
    }

    public ComponentMetadata metadata() {
        return metadata;
    }

    public ComponentManifest manifest() {
        return metadata.manifest();
    }

    public File componentJsonFile() {
        return new File(versionDir, ComponentManifest.FILE_NAME);
    }

    public File readyFile() {
        return new File(versionDir, ComponentStore.READY_MARKER);
    }

    /** {@code entry.dex} 指向的 dex（也可能是一个含 classes.dex 的 jar —— DexClassLoader 两者都吃）。 */
    public File dexFile() {
        return new File(versionDir, manifest().dexName);
    }

    /** 组件目录（{@code lib/} 的父目录，不是 {@code lib/<abi>}）。 */
    public File libRootDir() {
        return new File(versionDir, "lib");
    }

    /**
     * 组件自己的 native 库目录：清单声明了 {@code native.abi} 时是 {@code lib/<abi>}，否则 {@code lib}。
     *
     * <p>这个路径要作为 {@code DexClassLoader} 的第 3 个参数（librarySearchPath），
     * 组件类里的 {@code System.loadLibrary("x")} 才找得到它自己的 .so
     * （真机已验：nativeLibraryDirectories=[组件 lib 目录, /system/lib64, /system_ext/lib64]）。
     */
    public File libsDir() {
        String abi = manifest().nativeAbi;
        return abi == null || abi.isEmpty() ? new File(versionDir, "lib") : new File(new File(versionDir, "lib"), abi);
    }

    /** 清单声明了 native 库时返回 {@link #libsDir()}，否则 null。 */
    public File libsDirOrNull() {
        return manifest().hasNative() ? libsDir() : null;
    }

    /** 按清单顺序（依赖在前）的绝对路径列表；没有 native 时是空表。 */
    public List<File> nativeLibFiles() {
        List<File> libs = new ArrayList<File>();
        for (String name : manifest().nativeLibraries) {
            libs.add(new File(versionDir, manifest().libraryRelativePath(name)));
        }
        return libs;
    }

    /** 组件 lib 目录里的某个库文件（库名是纯文件名，由清单/隐式依赖给出）。 */
    public File libraryFile(String libraryName) {
        return new File(libsDir(), libraryName);
    }

    /**
     * 宿主按绝对路径 {@code System.load} 的**顺序**：隐式依赖在前，然后才是清单声明顺序。
     *
     * <p>为什么还要「隐式依赖」这一档（两条理由，都不依赖别人先改）：
     * <ol>
     *   <li><b>兼容老清单</b>：{@code ComponentManifest} 的库名校验曾经是 {@code [A-Za-z0-9._-]+}（不含 '+'），
     *       那时 {@code libc++_shared.so} 这类真实依赖<b>写不进</b> {@code native.libraries}
     *       （报 {@code MANIFEST_BAD_LIBRARY_NAME}）。该正则在工作树里已被放宽为
     *       {@code [A-Za-z0-9._+-]+}（{@code ComponentManifest.java:211}，他人改动，非本任务），
     *       但**已经按老口径打出来的组件包**仍然只声明了能过校验的那些库 ⇒ 这条兜底继续有效；</li>
     *   <li><b>与既有 APK 插件路径同口径</b>：插件路径一直是**硬编码先 load c++_shared**
     *       （{@code PluginNativeLoader.java:155} 的 {@code load(..., "libc++_shared.so", "libppocr.so")}），
     *       组件的 {@code DT_NEEDED} 里带 {@code libc++_shared.so} 时顺序错了就是
     *       {@code dlopen failed: library "libc++_shared.so" not found}。</li>
     * </ol>
     * 行为：目录里有 {@code lib/<abi>/libc++_shared.so} 而清单没声明它 ⇒ **先**load 并在日志里点名「隐式依赖」；
     * 清单声明了就以清单顺序为准（去重，不会 load 两遍）。
     *
     * @return 待加载的纯文件名（已去重、按加载顺序）
     */
    public List<String> hostLibraryLoadOrder() {
        java.util.LinkedHashSet<String> ordered = new java.util.LinkedHashSet<String>();
        if (!manifest().hasNative()) {
            return new ArrayList<String>();
        }
        if (libraryFile(IMPLICIT_DEPENDENCY_LIB).isFile()
                && !manifest().nativeLibraries.contains(IMPLICIT_DEPENDENCY_LIB)) {
            ordered.add(IMPLICIT_DEPENDENCY_LIB);
        }
        ordered.addAll(manifest().nativeLibraries);
        return new ArrayList<String>(ordered);
    }

    /** {@code assets/} 目录（纯文件目录，不走 AssetManager）。 */
    public File assetsDir() {
        return new File(versionDir, "assets");
    }

    /** 脚本入口目录 {@code assets/<assetsScriptDir>}。 */
    public File assetsScriptDir() {
        return new File(assetsDir(), metadata.assetsScriptDir());
    }

    /** 清单给了 {@code modelsDir} 且目录存在时返回它，否则 null（由调用方按组件类型决定回退）。 */
    public File modelsDirOrNull() {
        String relative = metadata.modelsDir();
        if (relative == null || relative.isEmpty()) {
            return null;
        }
        File dir = new File(versionDir, relative);
        return dir.isDirectory() ? dir : null;
    }

    /**
     * 组件自己的可写目录（{@code <componentRoot>/.data/<id>/<version>}）。
     *
     * <p>文件形态组件没有自己的沙箱，{@code ComponentContext.getFilesDir()} 指向这里：
     * 宿主 uid 可写，且按版本隔离（换版本不会读到上一版的模型缓存）。运行数据必须位于
     * 不可变的版本目录之外，否则正常写缓存也会破坏安装收据。根下的隐藏目录既不参与组件
     * 枚举，也不会被旧版本 GC 当作组件版本删除；数据保守保留，不自动迁移或删除。
     */
    public File dataDir() {
        File componentRoot = versionDir.getParentFile().getParentFile();
        return new File(new File(new File(componentRoot, ".data"), id), version);
    }

    public String readyRaw() {
        return readyRaw;
    }

    public String readyAbi() {
        return readyAbi;
    }

    /** READY 记录的文件数；解析失败为 -1。 */
    public int readyFiles() {
        return readyFiles;
    }

    public String readySource() {
        return readySource;
    }

    /** 一行日志：{@code id@version dir=... abi=... files=... source=...}。 */
    public String summary() {
        return id + "@" + version
                + " dir=" + versionDir.getAbsolutePath()
                + " abi=" + (readyAbi.isEmpty() ? "<none>" : readyAbi)
                + " files=" + readyFiles
                + " source=" + (readySource.isEmpty() ? "<none>" : readySource);
    }

    public String toJson() {
        try {
            JSONObject json = new JSONObject();
            json.put("id", id);
            json.put("version", version);
            json.put("dir", versionDir.getAbsolutePath());
            json.put("dex", dexFile().getAbsolutePath());
            json.put("native", manifest().hasNative());
            json.put("nativeLoad", manifest().nativeLoad);
            File libs = libsDirOrNull();
            json.put("libsDir", libs == null ? JSONObject.NULL : libs.getAbsolutePath());
            json.put("assetsDir", assetsDir().getAbsolutePath());
            File models = modelsDirOrNull();
            json.put("modelsDir", models == null ? JSONObject.NULL : models.getAbsolutePath());
            json.put("ready", readyRaw);
            json.put("entryMethod", manifest().entryMethod);
            json.put("versionCode", metadata.versionCode());
            return json.toString();
        } catch (JSONException error) {
            return "{\"id\":\"" + id + "\",\"version\":\"" + version + "\",\"error\":\"toJson failed\"}";
        }
    }
}
