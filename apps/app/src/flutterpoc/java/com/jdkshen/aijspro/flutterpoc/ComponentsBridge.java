package com.jdkshen.aijspro.flutterpoc;

import android.app.Activity;
import android.os.Environment;
import android.util.Log;

import com.jdkshen.aijspro.Pref;
import com.jdkshen.aijspro.mcp.ToolkitFileComponentRemover;
import com.stardust.autojs.components.ComponentApkTemplate;
import com.stardust.autojs.components.ComponentAutoProvisioner;
import com.stardust.autojs.components.ComponentPluginAliases;
import com.stardust.autojs.components.ComponentDescriptor;
import com.stardust.autojs.components.ComponentException;
import com.stardust.autojs.components.ComponentInstaller;
import com.stardust.autojs.components.ComponentMetadata;
import com.stardust.autojs.components.ComponentRegistry;
import com.stardust.autojs.components.ComponentRuntime;
import com.stardust.autojs.components.ComponentStore;
import com.stardust.autojs.project.ProjectConfig;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 「组件管理」桥（task-145 / T2：APK 条目桶的**只读列举 + 一键裁剪**；
 * task-153：追加**文件形态组件**的列表/安装/停用，见 {@code componentsFile*}）。
 *
 * <p>这不是新造的一套「组件」概念：页面上列的四个组件就是打包链路里**真实存在**的四样东西，
 * 裁剪开关也是 {@code project.json} 里**既有**的键（{@code optimization.removeOcr} /
 * {@code optimization.removeOpenCv} / {@code features.nodejs}）。本类只做三件事：</p>
 *
 * <ol>
 *   <li>{@code componentsList}：**只读**扫一遍本机 App 安装包（{@code sourceDir} 的 zip 条目），
 *       按与打包链路相同的判据把条目归到组件，算出**未压缩**大小（unzip -l 的 size 列，与
 *       打包页「大小构成」同源），并读 {@code project.json} 得出「会不会随包」；</li>
 *   <li>{@code componentsTrim}：把某个组件的开关写回 {@code project.json}（**只动那一个键**，
 *       其余键逐字保留；带 revision CAS，避免与别处的保存互相覆盖）；</li>
 *   <li>写回后重新跑一遍 {@code componentsList}，把最新状态一起返回（页面不用二次请求）。</li>
 * </ol>
 *
 * <p><b>本类里有两个「组件」概念，不是同一件东西（task-153 补上后半边，改代码前先分清）</b>：</p>
 * <ul>
 *   <li>上面四个 = <b>宿主 APK 安装包里的条目桶</b>（{@code lib/**} / {@code assets/**}），判据是
 *       {@link #componentOf(String)}，开关写回 {@code project.json}（{@code componentsList} /
 *       {@code componentsTrim}）；</li>
 *   <li>{@code componentsFileList} / {@code componentsFileInstall} / {@code componentsFileDeactivate}
 *       处理的是<b>文件形态组件</b>：{@code <filesDir>/components/<id>/<version>/} 那一套真实目录
 *       （契约与布局见 {@link ComponentStore}，实例有 {@code ocr} / {@code apkbuilder} 等）。
 *       <b>刻意不做</b>下载器与文件选择器：安装源是**调用方给的绝对路径**（白名单见
 *       {@link #componentZip(Activity, String)}），停用 = 删 {@code <id>/active}
 *       （目录保留在磁盘，用户可通过独立 remove 工具显式删除）。</li>
 * </ul>
 *
 * <p>判据（与谁对齐，写在这里免得两处漂移）：</p>
 * <ul>
 *   <li>OCR：{@code lib/**} 下名字含 {@code ppocr} / {@code mlkit} 的 so，外加名字含
 *       {@code mlkit-google-ocr-models} 的任何条目与 {@code assets/modules/__ocr__.js}
 *       —— 即 {@code ApkBuilder.pruneDisabledPackagingAssets} 剪掉的那几类；</li>
 *   <li>OpenCV：{@code lib/**} 下名字含 {@code opencv} 的 so —— 即
 *       {@code optimization.removeOpenCv} / {@code NativeLibPolicy} 丢弃的那一类；</li>
 *   <li>Node.js：{@code assets/node24/**} 与 {@code assets/source-engine-upgrade/**} ——
 *       即 {@code ApkBuilder} 在 {@code features.nodejs=disabled} 时删掉的两个目录；</li>
 *   <li>运行时模板：{@code assets/template.apk} 这一条（只读展示，没有裁剪开关）。</li>
 * </ul>
 *
 * <p><b>刻意排除 {@code assets/sample/**}</b>：内置示例里有一堆文件名带「OCR」的示例脚本
 * （如 {@code 截屏并识别文字(MLKitOCR).js}），它们是用户可读的示例、不是组件资产；
 * 打包页的 {@link ApkSizeBreakdown#bucketOf} 按条目名归桶会把它们算进 OCR 桶，
 * 本页的口径与之**不同**（不是子集）：打包页的 OCR 桶收的是名字带 mlkit 的示例脚本，
 * 而 {@code __ocr__.js} 因为名字里没有 mlkit/ppocr 反而落进「引擎与模板」桶。
 * 两个数字都真实，只是回答的问题不同；本页的判据就是这里写的这一份。</p>
 *
 * <p><b>只统计本机 App 安装包</b>：{@code assets/template.apk} 作为**独立一行**展示大小，
 * 不展开它内部的条目（展开需要把 16MB 解压到临时文件，未做）。</p>
 *
 * <p>线程：{@code PocBridge} 把这 5 个方法全部丢到后台读线程执行（{@code componentsList} /
 * {@code componentsTrim} / {@code componentsFileList} 走 CATALOG_READER；{@code componentsFileInstall} /
 * {@code componentsFileDeactivate} 走独立的 COMPONENT_READER，见 {@code PocBridge.readerFor}），
 * 本类自己不碰 Looper、不弹 UI。安装是**秒级**操作（解压 + 逐文件 sha256），调用方不得放主线程。</p>
 */
final class ComponentsBridge {

    private static final String TAG = "GlassFlutterPoc";

    static final String METHOD_LIST = "componentsList";
    static final String METHOD_TRIM = "componentsTrim";
    /** task-153：文件形态组件（{@code files/components/<id>/}）—— 与上面两个不同源，见类注释。 */
    static final String METHOD_FILE_LIST = "componentsFileList";
    static final String METHOD_FILE_INSTALL = "componentsFileInstall";
    static final String METHOD_FILE_DEACTIVATE = "componentsFileDeactivate";
    /** task-156：**只读**自动下载状态（默认没有任何副作用；{@code retry:true} 才请求一次重试下载）。 */
    static final String METHOD_AUTO_STATUS = "componentsAutoStatus";

    /** 组件 id（与 Dart 侧 components_logic.dart 的常量一一对应，改名要两边一起改）。 */
    static final String ID_OCR = "ocr";
    static final String ID_OPENCV = "opencv";
    static final String ID_NODEJS = "nodejs";
    static final String ID_TEMPLATE = "template";

    private static final String[] IDS = {ID_OCR, ID_OPENCV, ID_NODEJS, ID_TEMPLATE};

    /** Node 运行时资源前缀：与 ApkBuilder 里 {@code features.nodejs=disabled} 的删除对象逐字一致。 */
    private static final String NODE_MODULES_PREFIX = "assets/node24/";
    private static final String NODE_RUNTIME_PREFIX = "assets/source-engine-upgrade/";
    /** 打包运行时模板（签到 app assets 里的那一个）。 */
    private static final String TEMPLATE_ENTRY = "assets/template.apk";
    /** 示例脚本目录：组件统计一律跳过（见类注释）。 */
    private static final String SAMPLE_PREFIX = "assets/sample/";

    private static final String KEY_OPTIMIZATION = "optimization";
    private static final String KEY_FEATURES = "features";
    private static final String KEY_REMOVE_OCR = "removeOcr";
    private static final String KEY_REMOVE_OPENCV = "removeOpenCv";
    private static final String KEY_NODEJS = "nodejs";
    /** {@code features.nodejs} 的「不要 Node 运行时」取值（与 Node24PackagingAssets.requiresRuntime 对齐）。 */
    private static final String NODEJS_DISABLED = "disabled";

    private ComponentsBridge() {
    }

    // ---------------------------------------------------------------- 分发

    static Object execute(Activity activity, String method, JSONObject args) throws Exception {
        JSONObject values = args == null ? new JSONObject() : args;
        switch (method) {
            case METHOD_LIST:
                return list(activity, values);
            case METHOD_TRIM:
                return trim(activity, values);
            // task-153：文件形态组件（真实目录那一套；安装/停用是写操作，但由 PocBridge 丢到后台 reader）
            case METHOD_FILE_LIST:
                return fileList(activity, values);
            case METHOD_FILE_INSTALL:
                return fileInstall(activity, values);
            case METHOD_FILE_DEACTIVATE:
                return fileDeactivate(activity, values);
            // task-156：自动下载（首次 $ocr 触发的那个后台任务的）状态；未传 retry 时纯只读
            case METHOD_AUTO_STATUS:
                return autoStatus(activity, values);
            default:
                throw new UnsupportedOperationException("POC 尚未实现组件桥方法：" + method);
        }
    }

    // ------------------------------------------------------------ 组件定义

    /** 一个组件的静态定义（判据 + 文案 + 开关映射）；动态部分（大小/状态）在 {@link #item} 里填。 */
    private static final class Definition {
        final String id;
        final String name;
        final String desc;
        final String pathPattern;
        final String toggleKey;
        /** true = 有可写的裁剪开关；false = 只读展示。 */
        final boolean removable;
        /** project.json 里「不随包」时 {@code toggleKey} 要写的值（字符串/布尔）。 */
        final Object trimValue;

        Definition(String id, String name, String desc, String pathPattern,
                   String toggleKey, boolean removable, Object trimValue) {
            this.id = id;
            this.name = name;
            this.desc = desc;
            this.pathPattern = pathPattern;
            this.toggleKey = toggleKey;
            this.removable = removable;
            this.trimValue = trimValue;
        }
    }

    private static final List<Definition> DEFINITIONS = buildDefinitions();

    private static List<Definition> buildDefinitions() {
        List<Definition> defs = new ArrayList<>();
        defs.add(new Definition(ID_OCR, "内建 OCR",
                "ppocr 与 mlkit 文字识别模型/原生库（关闭后产物里 $ocr 会点名报错）",
                "lib/**/libppocr*.so · lib/**/libmlkit_google_ocr_pipeline.so · "
                        + "assets/**/mlkit-google-ocr-models/** · assets/modules/__ocr__.js",
                KEY_OPTIMIZATION + "." + KEY_REMOVE_OCR, true, Boolean.TRUE));
        defs.add(new Definition(ID_OPENCV, "OpenCV",
                "图像处理原生库（关闭后产物里没有 OpenCV；libquickjs_jni/libppocr 依赖它，见备注）",
                "lib/**/libopencv*.so",
                KEY_OPTIMIZATION + "." + KEY_REMOVE_OPENCV, true, Boolean.TRUE));
        defs.add(new Definition(ID_NODEJS, "Node.js 运行时",
                "Node 引擎（assets/node24 + source-engine-upgrade；关闭后产物不能跑 Node 脚本）",
                NODE_MODULES_PREFIX + "** · " + NODE_RUNTIME_PREFIX + "**",
                KEY_FEATURES + "." + KEY_NODEJS, true, NODEJS_DISABLED));
        defs.add(new Definition(ID_TEMPLATE, "运行时模板",
                "打包用的 template.apk（产物骨架），只读：没有裁剪开关",
                TEMPLATE_ENTRY,
                "", false, null));
        return defs;
    }

    private static Definition definitionOf(String id) {
        for (Definition def : DEFINITIONS) {
            if (def.id.equals(id)) return def;
        }
        return null;
    }

    // ------------------------------------------------------------ componentsList

    private static JSONObject list(Activity activity, JSONObject args) throws Exception {
        File apk = new File(activity.getApplicationInfo().sourceDir);
        if (!apk.isFile()) {
            throw new IOException("读不到本机 App 安装包：" + apk.getPath());
        }
        Tally counts = tally(apk);
        String rawPath = args.optString("path", "").trim();
        ProjectState project = rawPath.isEmpty()
                ? ProjectState.none("未指定工程：按默认口径显示（这些组件默认随包），裁剪按钮不可用")
                : loadProject(activity, rawPath);
        JSONObject data = new JSONObject();
        data.put("projectPath", project.path);
        data.put("projectName", project.name);
        data.put("hasProject", project.hasProject);
        data.put("writable", project.hasProject);
        data.put("readOnlyReason", project.readOnlyReason);
        data.put("revision", project.revision);
        data.put("hostApk", apk.getAbsolutePath());
        data.put("hostApkBytes", apk.length());
        data.put("measuredAt", System.currentTimeMillis());
        data.put("sizeNote", "未压缩口径（unzip -l 的 size 列，与打包页「大小构成」同源）；"
                + "compressedBytes 才是它在本机 APK 里的实际占用");
        JSONArray items = new JSONArray();
        for (Definition def : DEFINITIONS) {
            items.put(item(def, counts.get(def.id), project));
        }
        data.put("items", items);
        return data;
    }

    private static JSONObject item(Definition def, Tally.Entry size, ProjectState project)
            throws Exception {
        JSONObject item = new JSONObject();
        boolean trimmed;
        Object current = null;
        String stateSource = project.hasProject ? "project" : "default";
        if (!def.removable) {
            trimmed = false;
        } else if (project.config == null) {
            // 没有工程：按打包默认口径（三个开关默认都不裁剪）
            trimmed = false;
        } else {
            current = readToggle(project.config, def);
            trimmed = isTrimmed(def, current);
        }
        boolean present = size != null && size.bytes > 0;
        item.put("id", def.id);
        item.put("name", def.name);
        item.put("desc", def.desc);
        item.put("pathPattern", def.pathPattern);
        item.put("sizeBytes", present ? size.bytes : 0L);
        item.put("sizeMiB", ApkSizeBreakdown.toMiB(present ? size.bytes : 0L));
        item.put("compressedBytes", present ? size.compressed : 0L);
        item.put("entries", present ? size.entries : 0);
        item.put("sampleEntries", present ? size.samples : new org.json.JSONArray());
        item.put("installed", ID_TEMPLATE.equals(def.id) ? present : !trimmed);
        item.put("trimmed", trimmed);
        item.put("stateSource", stateSource);
        item.put("readOnly", !def.removable);
        item.put("removable", def.removable && project.hasProject);
        item.put("presentOnDevice", present);
        item.put("toggleKey", def.toggleKey);
        item.put("toggleValue", current == null ? JSONObject.NULL : current);
        item.put("trimValue", def.trimValue == null ? JSONObject.NULL : def.trimValue);
        item.put("restoreValue", JSONObject.NULL);
        item.put("note", noteOf(def, present, trimmed, project));
        return item;
    }

    /** 组件上的补充说明：**只写有证据的话**（0 字节要说清为什么是 0）。 */
    private static String noteOf(Definition def, boolean present, boolean trimmed, ProjectState project) {
        if (ID_TEMPLATE.equals(def.id)) {
            return present ? "" : "本机安装包未内置模板。首次打包可按需下载，也可在组件页预装「APK 运行时模板」。";
        }
        if (!present) {
            if (ID_OCR.equals(def.id)) {
                return "本机 App 里没有 OCR 模型/原生库（OCR 已拆成组件插件），所以体积是 0；"
                        + "开关仍然有效：模板/宿主一旦带 OCR 资产，关闭它就随包剔除";
            }
            return "本机 App 里没有这些资产，所以体积是 0";
        }
        if (!project.hasProject && trimmed) {
            return "未指定工程";
        }
        if (ID_OPENCV.equals(def.id)) {
            return "注意：libquickjs_jni.so 直接依赖 libopencv_java5.so，裁剪后 QuickJS 可能加载失败";
        }
        return "";
    }

    // ------------------------------------------------------------ componentsTrim

    private static JSONObject trim(Activity activity, JSONObject args) throws Exception {
        String id = args.optString("id", "").trim();
        Definition def = definitionOf(id);
        if (def == null) {
            throw new IllegalArgumentException("未知组件：" + (id.isEmpty() ? "（未提供 id）" : id));
        }
        if (!def.removable) {
            throw new IOException(def.name + " 是只读展示项，没有裁剪开关");
        }
        String rawPath = args.optString("path", "").trim();
        if (rawPath.isEmpty()) {
            throw new IOException("裁剪需要指定工程（project.json 所在目录）");
        }
        boolean enabled = args.optBoolean("enabled", true);
        File directory = PocPackaging.projectDir(activity, rawPath);
        File configFile = new File(directory, ProjectConfig.CONFIG_FILE_NAME);
        if (!configFile.isFile()) {
            throw new IOException("工程缺少 project.json：" + directory.getName());
        }
        String expected = args.optString("revision", "").trim();
        String previousRevision = ProjectConfigStore.update(configFile, expected, config -> {
            if (config == null) throw new IOException("工程缺少 project.json：" + directory.getName());
            applyToggle(config, def, enabled);
            return config;
        });
        Log.i(TAG, "C-COMP: trim id=" + def.id + " enabled=" + enabled
                + " key=" + def.toggleKey + " file=" + configFile.getPath());
        JSONObject refreshed = list(activity, args.put("path", directory.getPath()));
        refreshed.put("action", new JSONObject()
                .put("id", def.id)
                .put("enabled", enabled)
                .put("toggleKey", def.toggleKey)
                .put("previousRevision", previousRevision));
        return refreshed;
    }

    /** 把「是否随包」写进 project.json：enabled=true ⇒ 删键（回到默认）；false ⇒ 写裁剪值。 */
    private static void applyToggle(JSONObject config, Definition def, boolean enabled)
            throws Exception {
        String[] parts = def.toggleKey.split("\\.", 2);
        JSONObject target = config.optJSONObject(parts[0]);
        if (target == null) {
            target = new JSONObject();
            config.put(parts[0], target);
        }
        if (enabled) {
            target.remove(parts[1]);
            return;
        }
        target.put(parts[1], def.trimValue);
    }

    private static Object readToggle(JSONObject config, Definition def) {
        String[] parts = def.toggleKey.split("\\.", 2);
        if (parts.length != 2) return null;
        JSONObject target = config.optJSONObject(parts[0]);
        if (target == null || !target.has(parts[1])) return null;
        Object value = target.opt(parts[1]);
        return value == JSONObject.NULL ? null : value;
    }

    /** 与打包链路同一份判据：OCR/OpenCV 看 optimize 布尔位，Node.js 看 features.nodejs=disabled。 */
    private static boolean isTrimmed(Definition def, Object value) {
        if (ID_NODEJS.equals(def.id)) {
            return NODEJS_DISABLED.equalsIgnoreCase(String.valueOf(value));
        }
        return Boolean.TRUE.equals(value);
    }

    // ------------------------------------- 文件形态组件（task-153：files/components/<id>/）

    /**
     * {@code componentsFileList}：列出 {@code <filesDir>/components/<id>/} 下的**文件形态组件**。
     *
     * <p>数据全部来自既有事实层，不新造判据：可用性 = {@link ComponentStore#requireActive}（= {@code active}
     * 标记 + {@code READY} + 清单自洽），版本清单 = {@link ComponentStore#versionNames} /
     * {@link ComponentStore#installedVersions}，坏条目原因 = {@link ComponentException#describe()}，
     * 顶层 {@code problems}/{@code ignored} 就是 {@link ComponentStore#scan} 的原样输出。</p>
     *
     * <p><b>为什么不直接用 {@code scan().activeById} 当列表</b>：「装上了但没激活/装到一半」的目录
     * （{@code <id>/} 下有版本目录、没有 {@code active}，或 active 指向的目录缺 READY）同样要出现在页面上，
     * 否则用户刚解压/刚被停用的组件会**从列表里消失**、没法解释也没法删。所以 id 集合取
     * 「{@code <root>} 下的真实目录 ∪ 扫描到的 active」，未激活的照实给 {@code installed=false} +
     * {@code lastError} 点名。</p>
     */
    private static JSONObject fileList(Activity activity, JSONObject args) throws Exception {
        File root = componentRoot(activity);
        ComponentStore.ScanResult scan = ComponentRegistry.scan(activity);
        List<String> installedIds = scan.ids();
        JSONArray items = new JSONArray();
        for (String id : componentIds(root, activity, installedIds)) {
            items.put(fileItem(activity, root, scan, id));
        }
        JSONObject data = new JSONObject();
        data.put("root", root.getAbsolutePath());
        data.put("deviceAbi", ComponentRegistry.deviceAbi());
        data.put("exists", root.isDirectory());
        data.put("measuredAt", System.currentTimeMillis());
        putItems(data, items, "components", args);
        data.put("problems", new JSONArray(scan.problems));
        data.put("ignored", new JSONArray(scan.ignored));
        data.put("installedIds", new JSONArray(installedIds));
        data.put("note", "installed=true 表示 active 标记有效（本进程可直接加载）；"
                + "sizeBytes = active 版本目录内的文件总字节，totalBytes = 整个 <id>/ 目录（含旧版本，等启动期 GC）");
        return data;
    }

    /** 新页面只读 items，按需省掉序列化后内容重复的兼容别名。 */
    static void putItems(JSONObject data, JSONArray items, String alias, JSONObject args) throws JSONException {
        data.put("items", items);
        if (!args.optBoolean("compact", false)) data.put(alias, items);
    }

    /** 组件根目录（唯一来源：{@link ComponentRegistry#root}，本类不自己拼路径）。 */
    private static File componentRoot(Activity activity) {
        return ComponentRegistry.root(activity);
    }

    /**
     * 页面要列的 id：{@code <root>} 下的真实目录（跳过 {@code .tmp-*}/{@code .trash-*} 安装临时目录）
     * ∪ 扫描到的 active。
     *
     * <p><b>刻意不做 id 白名单过滤</b>（判据只有两条：是目录、不以 '.' 开头）：名字不规范的目录
     * 恰恰是用户需要看到并处理的坏条目 —— {@link ComponentStore#requireActive} 会在
     * {@code lastError} 里点名（{@code COMPONENT_ID_MISMATCH} 之类），页面据此提示重装/删除；
     * 这里如果把它们过滤掉，坏组件就从页面上消失了（比不显示更糟）。</p>
     */
    private static List<String> componentIds(File root, Activity activity, List<String> installedIds) {
        java.util.TreeSet<String> ids = new java.util.TreeSet<>();
        File[] children = root == null ? null : root.listFiles();
        if (children != null) {
            for (File child : children) {
                if (!child.isDirectory()) {
                    continue;
                }
                String name = child.getName();
                if (name.startsWith(".")) {
                    continue;
                }
                ids.add(name);
            }
        }
        if (installedIds != null) {
            ids.addAll(installedIds);
        } else if (children == null) {
            // 状态轮询逐项读取 active。正常列出根目录时，所有已安装组件都已包含在内。
            // 根目录无法枚举时仍尝试从激活记录恢复可用的组件。
            try {
                ids.addAll(ComponentRegistry.installedIds(activity));
            } catch (Throwable error) {
                Log.w(TAG, "C-COMP: componentsAutoStatus 扫描 active 失败", error);
            }
        }
        ids.addAll(ComponentAutoProvisioner.knownIds(activity));
        return visibleComponentIds(ids, root);
    }

    /** Filter every discovery source, including provision snapshots; retain visible broken entries for diagnosis. */
    static List<String> visibleComponentIds(Iterable<String> ids) {
        List<String> visible = new ArrayList<>();
        for (String id : ids) {
            if (id != null && !id.startsWith(".")) visible.add(id);
        }
        return visible;
    }

    /** Keep the lock inode after deletion, but do not present its empty shell as an imported component. */
    static List<String> visibleComponentIds(Iterable<String> ids, File root) {
        List<String> visible = new ArrayList<>();
        for (String id : visibleComponentIds(ids)) {
            if (ComponentPluginAliases.isKnownId(id)
                    || "apk-template".equals(id) || "yolo-sample".equals(id)
                    || !ToolkitFileComponentRemover.isRemovalShell(root, id)) visible.add(id);
        }
        return visible;
    }

    /** 一条文件形态组件的全部事实（字段名与 task-154 前端约定一一对应，改名前先看桥契约文档）。 */
    private static JSONObject fileItem(Activity activity, File root, ComponentStore.ScanResult scan, String id)
            throws Exception {
        File idDir = ComponentStore.idDir(root, id);
        ComponentDescriptor active = scan.get(id);
        List<ComponentDescriptor> installedVersions = ComponentStore.installedVersions(root, id);
        ComponentDescriptor newest = installedVersions.isEmpty()
                ? null : installedVersions.get(installedVersions.size() - 1);
        String activeVersion = ComponentStore.activeVersionOrNull(root, id);
        boolean installed = active != null;

        String lastError = "";
        if (!installed) {
            try {
                ComponentStore.requireActive(root, id);
            } catch (ComponentException error) {
                // 「未安装 / active 指向的目录不在 / 缺 READY / 清单非法」都在这一句里点名（带路径）
                lastError = error.describe();
            } catch (Throwable error) {
                lastError = "[COMPONENT_ACTIVE_UNREADABLE] " + error;
            }
        }
        String pending = installed ? pendingUpgrade(activity, root, id, active.version()) : null;
        File activeDir = installed ? active.versionDir() : null;
        long sizeBytes = installed ? dirBytes(activeDir, null, 0L) : 0L;
        long totalBytes = dirBytes(idDir, activeDir, sizeBytes);

        JSONObject item = new JSONObject();
        item.put("id", id);
        item.put("name", installed ? active.metadata().displayName()
                : "ocr".equals(id) ? "OCR 组件" : "apkbuilder".equals(id) ? "打包组件"
                : "apk-template".equals(id) ? "APK 运行时模板"
                : "yolo-sample".equals(id) ? "YOLO 示例模型"
                : "ffmpeg".equals(id) ? "FFmpeg 音视频组件"
                : "xiangqi".equals(id) ? "象棋组件" : id);
        item.put("version", installed ? active.version() : "");
        item.put("versionCode", installed ? active.metadata().versionCode()
                : (newest == null ? 0 : newest.metadata().versionCode()));
        item.put("installed", installed);
        boolean hasLocalFiles = ToolkitFileComponentRemover.hasLocalFiles(root, id);
        item.put("hasLocalFiles", hasLocalFiles);
        item.put("removable", hasLocalFiles);
        item.put("active", activeVersion == null ? JSONObject.NULL : activeVersion);
        item.put("dir", (installed ? active.versionDir() : idDir).getAbsolutePath());
        item.put("versionDir", installed ? active.versionDir().getAbsolutePath() : "");
        item.put("sizeBytes", sizeBytes);
        item.put("totalBytes", totalBytes);
        item.put("files", installed ? active.readyFiles() : -1);
        item.put("abi", installed ? active.readyAbi() : "");
        item.put("versions", installedVersions.size());
        item.put("versionNames", new JSONArray(ComponentStore.versionNames(root, id)));
        item.put("newestVersion", newest == null ? "" : newest.version());
        item.put("pendingUpgrade", pending == null ? JSONObject.NULL : pending);
        item.put("readyRaw", installed ? active.readyRaw() : "");
        item.put("lastError", lastError);
        String source = installed ? com.stardust.autojs.components.ComponentTransaction.sourceLabel(root, active) : "";
        String note = fileNote(installed, activeVersion, pending, installedVersions.size(), sizeBytes, totalBytes);
        item.put("sourceLabel", source);
        item.put("note", source.isEmpty() ? note : (note.isEmpty() ? source : source + " · " + note));
        // 打包模板只在 apkbuilder 组件上有意义：复用 ComponentApkTemplate 的既有判定（不新造一套）
        item.put("template", ComponentApkTemplate.DEFAULT_APKBUILDER_ID.equals(id) ? templateOf(root, id) : JSONObject.NULL);
        return item;
    }

    /** 组件行上那一句补充说明：**只写有证据的话**（0 字节/没 active/要重启，各有各的原因）。 */
    private static String fileNote(boolean installed, String activeVersion, String pending,
                                   int versions, long sizeBytes, long totalBytes) {
        if (!installed) {
            boolean hasVersions = versions > 0;
            if (!hasVersions && (activeVersion == null || activeVersion.isEmpty())) {
                return "尚未安装：可以立即下载，或在下方从 zip 文件安装";
            }
            if (activeVersion == null || activeVersion.isEmpty()) {
                return "有 " + versions + " 个版本目录但没有 <id>/active ⇒ 未激活（安装未提交，或被停用）；重新安装即可恢复";
            }
            return "active=" + activeVersion + " 但这个版本目录不可用（原因见 lastError）";
        }
        if (pending != null && !pending.isEmpty()) {
            return "磁盘已有新版本 " + pending + "，重启 App 后生效（已加载的 .so 不能卸载）";
        }
        if (sizeBytes <= 0L) {
            return "active 版本目录里没有文件（异常，建议重装该组件）";
        }
        if (versions > 1) {
            return "另有 " + (versions - 1) + " 个版本目录（占用约 "
                    + String.format(Locale.ROOT, "%.1f", ApkSizeBreakdown.toMiB(Math.max(0L, totalBytes - sizeBytes)))
                    + " MiB），运行中与回滚所需版本会保留";
        }
        return "";
    }

    /** 打包模板事实（仅 {@code apkbuilder} 组件）；拿不到时返回 {@code null}（不抛）。 */
    private static Object templateOf(File root, String id) {
        try {
            ComponentApkTemplate.Resolution resolution = ComponentApkTemplate.resolve(root, id);
            JSONObject json = new JSONObject();
            json.put("present", resolution.present);
            json.put("usable", resolution.usable);
            json.put("bytes", resolution.bytes);
            json.put("file", resolution.templateFile == null ? "" : resolution.templateFile.getAbsolutePath());
            json.put("declaredPresent", resolution.declaration.declaredPresent);
            json.put("sha256", resolution.declaration.declaredSha256);
            json.put("reason", resolution.reason);
            return json;
        } catch (Throwable error) {
            Log.w(TAG, "C-COMP: 读打包模板判定失败 id=" + id, error);
            return JSONObject.NULL;
        }
    }

    /**
     * {@code componentsFileInstall {zipPath, id, replace}}：装一个组件 zip（校验 → 解压 → READY → active）。
     *
     * <p><b>失败不抛</b>：一律 {@code {ok:false, code, error, hint, list}}。理由（仓库既有教训）：
     * 桥一抛异常，Dart 侧 {@code catch} 很容易把原因吞掉/变形，真机表现就是「点了没反应」。
     * {@code ok} 落在 data 里之后，前端只有一个判据；外层信封仍是 {@code {ok:true,data:…}}
     * （含义是「桥把这次请求处理完了」，不代表安装成功）。</p>
     *
     * <p>安装源必须在 {@link #componentZip(Activity, String)} 的白名单里（外部存储根 / 脚本目录 /
     * 本 App 私有目录），越界直接点名拒绝；安装本身交给 {@link ComponentRegistry#install}（带跨进程锁）。</p>
     */
    private static JSONObject fileInstall(Activity activity, JSONObject args) throws Exception {
        String rawPath = args.optString("zipPath", "").trim();
        String expectedId = args.optString("id", "").trim();
        boolean replace = args.optBoolean("replace", false);
        File zip;
        try {
            zip = componentZip(activity, rawPath);
        } catch (IOException error) {
            return actionFailure(activity, "INSTALL_BAD_PATH", error.getMessage(),
                    "把组件 zip 放到 /sdcard 下（或本 App 私有目录、脚本目录），再把**绝对路径**填进 zipPath",
                    METHOD_FILE_INSTALL);
        }
        try {
            ComponentInstaller.Result result = ComponentRegistry.install(activity, zip,
                    expectedId.isEmpty() ? null : expectedId, replace);
            JSONObject data = installSuccess(activity, result);
            Log.i(TAG, "C-COMP: componentsFileInstall ok id=" + result.descriptor.id()
                    + " version=" + result.descriptor.version()
                    + " files=" + result.extractedFiles + " sha256Verified=" + result.verifiedHashes
                    + " replaced=" + result.replaced
                    + " dir=" + result.descriptor.versionDir().getAbsolutePath());
            for (String warning : result.warnings) {
                Log.w(TAG, "C-COMP: componentsFileInstall warning: " + warning);
            }
            return data;
        } catch (ComponentException error) {
            return actionFailure(activity, error.code, error.describe(),
                    installHint(error.code, ComponentRegistry.deviceAbi()), METHOD_FILE_INSTALL);
        } catch (Throwable error) {
            return actionFailure(activity, "INSTALL_UNEXPECTED", String.valueOf(error),
                    "未预期的失败（不是组件包格式问题）：把这一行连同 logcat 的 C-COMP 行贴给开发者",
                    METHOD_FILE_INSTALL);
        }
    }

    /** 安装成功的回包（字段与 task-154 前端约定一一对应；{@code list} = 最新列表，页面不用二次请求）。 */
    private static JSONObject installSuccess(Activity activity, ComponentInstaller.Result result) throws Exception {
        ComponentDescriptor descriptor = result.descriptor;
        JSONObject data = new JSONObject();
        data.put("ok", true);
        data.put("id", descriptor.id());
        data.put("name", descriptor.metadata().displayName());
        data.put("version", descriptor.version());
        data.put("versionCode", descriptor.metadata().versionCode());
        data.put("abi", descriptor.readyAbi());
        data.put("files", result.extractedFiles);
        data.put("shaVerified", result.verifiedHashes);
        data.put("replaced", result.replaced);
        data.put("elapsedMs", result.elapsedMs);
        data.put("warnings", new JSONArray(result.warnings));
        data.put("dir", descriptor.versionDir().getAbsolutePath());
        data.put("list", safeFileList(activity));
        return data;
    }

    /**
     * {@code componentsFileDeactivate {id}}：停用 = 删 {@code <id>/active}（立刻不可见；目录留给启动期 GC）。
     *
     * <p>与 install 同一套回包口径：动作结果在 {@code data.ok}/{@code data.removed} 里，
     * 不靠抛异常，失败时给 {@code code}/{@code error}/{@code hint} + 最新 {@code list}。</p>
     */
    private static JSONObject fileDeactivate(Activity activity, JSONObject args) throws Exception {
        String id = args.optString("id", "").trim();
        if (id.isEmpty()) {
            return actionFailure(activity, "DEACTIVATE_BAD_ID", "缺少组件 id（参数 id 为空）",
                    "传入列表里那一行的 id 字段（例如 ocr / apk-template / yolo-sample）", METHOD_FILE_DEACTIVATE);
        }
        if (!ComponentMetadata.isSafeName(id)) {
            return actionFailure(activity, "DEACTIVATE_BAD_ID",
                    "组件 id 不合法（只允许 [A-Za-z0-9._-]、不许含 ..）：" + id,
                    "按列表里给的 id 原样传，不要自己拼路径", METHOD_FILE_DEACTIVATE);
        }
        File root = componentRoot(activity);
        File idDir = ComponentStore.idDir(root, id);
        if (!idDir.isDirectory()) {
            return actionFailure(activity, "DEACTIVATE_UNKNOWN_ID",
                    "组件目录不存在：" + idDir.getAbsolutePath(),
                    "先刷新列表；目录已经被 GC 收掉的组件无需停用，重新安装即可", METHOD_FILE_DEACTIVATE);
        }
        boolean removed;
        try {
            removed = ComponentRegistry.deactivate(activity, id);
        } catch (Throwable error) {
            return actionFailure(activity, "DEACTIVATE_FAILED", String.valueOf(error),
                    "删 <id>/active 失败（权限/文件系统）：稍后重试，仍失败就把这一行贴给开发者",
                    METHOD_FILE_DEACTIVATE);
        }
        Log.i(TAG, "C-COMP: componentsFileDeactivate id=" + id + " removed=" + removed
                + " active=" + ComponentStore.activeFile(root, id).getAbsolutePath());
        JSONObject data = new JSONObject();
        data.put("ok", true);
        data.put("id", id);
        data.put("removed", removed);
        data.put("note", removed
                ? "已停用组件；本机版本文件仍保留，可重新启用或使用删除释放空间。已加载的库需要重启应用后释放"
                : "本来就没有 active 标记（已是停用/未安装状态），本次没有改动");
        data.put("list", safeFileList(activity));
        return data;
    }

    /**
     * {@code componentsAutoStatus {id?, retry?}}：文件形态组件的**自动下载状态**（task-156，**默认只读**）。
     *
     * <p>回答的问题：{@code $ocr} 首次使用触发的那次后台下载「现在到哪一步了 / 为什么没成 / 能不能再试」。
     * 状态机与失败分类的唯一实现是 {@link ComponentAutoProvisioner}，本方法只做「取快照 + 拼回包」，不另立判据。
     *
     * <p><b>回包形状</b>（与 {@code componentsFileList} 同为「items 主键 + 别名」的手法）：
     * <pre>
     * {root, checkedAt, catalogUrl,
     *  items:[{id, state, stage, version, dir, installed, progressBytes, totalBytes, percent, bytes,
     *          shaVerified, fromCache, code, error, hint, retriable, failures, trigger,
     *          retryInMs, nextRetryAt, updatedAt, partial, warnings[], catalogUrl}],
     *  states:[同一数组的别名],
     *  retried:"<触发重试的 id，没重试就是空串>",
     *  error:"<参数/重试请求层面的问题，正常为空串；不是下载状态本身>",
     *  note:"<状态口径一句话>"}
     * </pre>
     *
     * <p><b>唯一的副作用入口是 {@code retry:true}</b>（组件页「重试」按钮）：它只调一次
     * {@link ComponentAutoProvisioner#ensureAsync}（不阻塞、绝不抛、退避期内会被宿主忽略并如实回
     * {@code retryInMs}）。不传 {@code retry} 时本方法**没有任何副作用** —— 页面轮询可以放心调。
     *
     * <p><b>失败不抛</b>（与 {@code componentsFileInstall} 同一口径）：参数问题写进回包的 {@code error}
     * 字段（一句话、带 {@code [CODE]}），不抛异常 —— 桥一抛，Dart 侧很容易把原因吞掉，真机表现是「点了没反应」。
     */
    private static JSONObject autoStatus(Activity activity, JSONObject args) throws Exception {
        JSONObject values = args == null ? new JSONObject() : args;
        File root = componentRoot(activity);
        String idFilter = values.optString("id", "").trim();
        boolean retry = values.optBoolean("retry", false);
        String error = "";
        String retried = "";
        if (retry) {
            if (idFilter.isEmpty()) {
                error = "[AUTO_STATUS_BAD_ID] 重试必须指定组件 id（参数 id 为空）";
            } else if (!ComponentMetadata.isSafeName(idFilter)) {
                error = "[AUTO_STATUS_BAD_ID] 组件 id 不合法（只允许 [A-Za-z0-9._-]、不许含 ..）：" + idFilter;
            } else {
                ComponentAutoProvisioner.ensureAsync(activity, idFilter,
                        ComponentAutoProvisioner.TRIGGER_UI_RETRY);
                retried = idFilter;
            }
        }
        JSONArray items = new JSONArray();
        if (!idFilter.isEmpty()) {
            // 单项查询也支持目录尚未创建的组件，无需先枚举其他组件。
            items.put(ComponentAutoProvisioner.status(activity, idFilter).toJson());
        } else {
            for (String id : componentIds(root, activity, null)) {
                items.put(ComponentAutoProvisioner.status(activity, id).toJson());
            }
        }
        JSONObject data = new JSONObject();
        data.put("root", root.getAbsolutePath());
        data.put("checkedAt", System.currentTimeMillis());
        data.put("catalogUrl", ComponentAutoProvisioner.catalogUrl());
        putItems(data, items, "states", values);
        data.put("retried", retried);
        data.put("error", error);
        data.put("note", "state=idle 表示未装且没在跑（code 非空 = 上次瞬态失败，退避后可再试）；"
                + "downloading/installing = 后台任务在跑；ready = 已装可用；failed = 终态失败（retriable=false，"
                + "重试无意义，按 hint 处理）。retryInMs > 0 表示退避中，此时重试请求会被宿主忽略");
        Log.i(TAG, "C-COMP: componentsAutoStatus items=" + items.length() + " retried=" + retried
                + " error=" + error + " catalog=" + ComponentAutoProvisioner.catalogUrl());
        return data;
    }

    /**
     * 安装源白名单：只允许 ①外部存储根（{@code /sdcard} 规范化后即 {@code /storage/emulated/0}）
     * ②脚本目录根 ③本 App 私有目录（{@code filesDir}/{@code cacheDir}/{@code getExternalFilesDir}）。
     *
     * <p>为什么要有白名单：{@code zipPath} 是**调用方给的字符串**，桥没有鉴权层（进程内），
     * 一旦放开就等于把「任意路径的 zip 解压进私有目录」交出去。口径与 {@code PocPackaging.projectDir}
     * 同源（那条是脚本目录/单文件临时目录），这里多放外部存储根与私有目录 ——
     * 组件包是用户从浏览器/微信存到 {@code /sdcard/Download} 的，本来就是这些位置。</p>
     */
    private static File componentZip(Activity activity, String rawPath) throws IOException {
        if (rawPath == null || rawPath.trim().isEmpty()) {
            throw new IOException("缺少组件包路径（参数 zipPath 为空）");
        }
        File file = new File(rawPath.trim()).getCanonicalFile();
        if (!file.isFile()) {
            throw new IOException("组件包不存在或不是文件：" + file.getAbsolutePath());
        }
        if (!file.canRead()) {
            throw new IOException("组件包读不到（检查存储权限）：" + file.getAbsolutePath());
        }
        if (file.length() <= 0L) {
            throw new IOException("组件包是空文件：" + file.getAbsolutePath());
        }
        List<File> roots = installSourceRoots(activity);
        for (File root : roots) {
            if (within(file, root)) {
                return file;
            }
        }
        StringBuilder allowed = new StringBuilder();
        for (File root : roots) {
            if (allowed.length() > 0) {
                allowed.append(" · ");
            }
            allowed.append(root.getAbsolutePath());
        }
        throw new IOException("组件包路径不在允许范围（允许：" + allowed + "）：" + file.getAbsolutePath());
    }

    /** 允许安装源所在的目录（全部取 canonical；解析失败的条目直接跳过，不猜）。 */
    private static List<File> installSourceRoots(Activity activity) {
        List<File> roots = new ArrayList<>();
        addRoot(roots, Environment.getExternalStorageDirectory());
        try {
            addRoot(roots, new File(Pref.getScriptDirPath()));
        } catch (Throwable ignored) {
            // 脚本目录取不到就不加这一档（外部存储根通常已经覆盖它）
        }
        addRoot(roots, activity.getFilesDir());
        addRoot(roots, activity.getCacheDir());
        addRoot(roots, activity.getExternalFilesDir(null));
        return roots;
    }

    private static void addRoot(List<File> roots, File dir) {
        if (dir == null) {
            return;
        }
        try {
            File canonical = dir.getCanonicalFile();
            if (!roots.contains(canonical)) {
                roots.add(canonical);
            }
        } catch (IOException ignored) {
            // 解析不出 canonical 的目录不作为允许源（保守，不猜）
        }
    }

    /** canonical 后的前缀判据（{@code file} 已在 {@link #componentZip} 里 canonical 过）。 */
    private static boolean within(File file, File root) {
        String path = file.getPath();
        String base = root.getPath();
        return path.equals(base) || path.startsWith(base + File.separator);
    }

    /** 统计目录总字节，同一次清单请求中已统计过的 active 子目录直接计入。 */
    static long dirBytes(File dir, File measuredDir, long measuredBytes) {
        if (dir == null) {
            return 0L;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return 0L;
        }
        long total = 0L;
        for (File child : children) {
            try {
                if (child.equals(measuredDir)) {
                    total += measuredBytes;
                } else if (child.isFile()) {
                    total += child.length();
                } else if (child.isDirectory()) {
                    total += dirBytes(child, null, 0L);
                }
            } catch (Throwable ignored) {
                // 单个条目读失败不影响整行统计
            }
        }
        return total;
    }

    /**
     * 「磁盘有更新版本、本进程仍未生效」：**复用** {@link ComponentRegistry#pendingUpgrade}。
     *
     * <p>基准版本取法：本进程真的装配过这个 id ⇒ 用装配时的版本目录名（{@link ComponentRuntime#loadedVersionDirs}）；
     * 从未装配过（刚装好 / 刚启动）⇒ 用当前 active。后者是为了不把「刚装好的组件」误报成「重启才生效」。</p>
     */
    private static String pendingUpgrade(Activity activity, File root, String id, String activeVersion) {
        if (activeVersion == null || activeVersion.isEmpty()) {
            return null;
        }
        String loaded = loadedVersionOf(root, id);
        try {
            return ComponentRegistry.pendingUpgrade(activity, id, loaded.isEmpty() ? activeVersion : loaded);
        } catch (Throwable error) {
            Log.w(TAG, "C-COMP: pendingUpgrade(" + id + ") 判定失败", error);
            return null;
        }
    }

    /** 本进程已装配的版本名（从 {@link ComponentRuntime#loadedVersionDirs()} 的版本目录名回推）；没有返回空串。 */
    private static String loadedVersionOf(File root, String id) {
        String prefix = ComponentStore.idDir(root, id).getAbsolutePath() + File.separator;
        for (String dir : ComponentRuntime.loadedVersionDirs()) {
            if (dir != null && dir.startsWith(prefix)) {
                String name = new File(dir).getName();
                if (!name.isEmpty()) {
                    return name;
                }
            }
        }
        return "";
    }

    /** 动作失败回包（**不抛**）：{@code ok:false} + 点名 code/error/hint + 最新列表，页面据此提示并刷新。 */
    private static JSONObject actionFailure(Activity activity, String code, String error, String hint,
                                            String method) throws Exception {
        JSONObject data = new JSONObject();
        data.put("ok", false);
        data.put("code", code == null ? "" : code);
        data.put("error", error == null ? "" : error);
        data.put("hint", hint == null ? "" : hint);
        data.put("list", safeFileList(activity));
        Log.w(TAG, "C-COMP: " + method + " failed code=" + code + " error=" + error);
        return data;
    }

    /** 回读最新列表；连列表都读不出来时也不让本次动作的回包消失（把原因放进 {@code listError}）。 */
    private static Object safeFileList(Activity activity) {
        try {
            return fileList(activity, new JSONObject());
        } catch (Throwable error) {
            Log.w(TAG, "C-COMP: 回读文件形态组件列表失败", error);
            try {
                return new JSONObject().put("listError", String.valueOf(error));
            } catch (Throwable ignored) {
                return JSONObject.NULL;
            }
        }
    }

    /** 失败码 → 一句可执行建议（前端直接展示，不用自己翻译 code）。 */
    private static String installHint(String code, String deviceAbi) {
        String effective = code == null ? "" : code;
        switch (effective) {
            case "COMPONENT_MIN_APP_VERSION":
                return "请先升级 AI.js Pro，或选择支持当前宿主版本的组件包";
            case "COMPONENT_VERSION_EXISTS":
                return "该版本目录已存在：勾选「替换安装」（replace=true）重试，或让组件包 bump component.json 的 version 后重新打包";
            case "NATIVE_ABI_MISMATCH":
                return "组件只提供另一种 ABI（本机首选 " + deviceAbi + "）：换对应 ABI 的组件包，本路径不会静默降级";
            case "INSTALL_ID_MISMATCH":
                return "填的 id 与组件包 component.json 的 id 不一致：把 id 留空交给安装器自己认，或改成包里的 id";
            case "ARCHIVE_NOT_FOUND":
                return "路径不对或文件被删：确认 zipPath 指向组件 zip 文件本身（不是目录、不是别的扩展名）";
            case "INSTALL_HASH_MISMATCH":
                return "解出来的文件与清单 files 声明的 sha256 不一致（包损坏或被改过）：重新下载组件包";
            case "INSTALL_MISSING_FILE":
                return "组件包缺清单 files 声明的文件：包不完整，重新下载";
            case "DEX_MISSING":
                return "组件包缺清单 entry.dex 指向的 dex：包不完整，重新下载";
            case "NATIVE_LIBS_MISSING":
                return "组件包缺清单 native.libraries 声明的 so：包不完整，重新下载";
            case "INSTALL_LOCK_BUSY":
            case "INSTALL_LOCK_FAILED":
                return "另一个进程正在安装组件（或上次安装异常退出）：等几秒重试";
            case "INSTALL_ROOT_FAILED":
            case "INSTALL_COMMIT_FAILED":
                return "App 私有目录写不进去（空间不足/权限）：清理磁盘后重试";
            case "COMPONENT_MANIFEST_INVALID":
                return "组件包的 component.json 不合法（字段见 error）：换官方包，或让打包侧修清单";
            default:
                if (effective.startsWith("MANIFEST_")) {
                    return "component.json 的某个字段不合法（code 的 MANIFEST_* 就是字段类别）：换官方包";
                }
                return "按 error 里的 [CODE] 与路径定位；code 为 COMPONENT_* / INSTALL_* 时可在 logcat 搜同一行的 C-COMP";
        }
    }

    // ------------------------------------------------------------ 工程状态

    /** 工程配置的读取结果（没有工程时 config == null）。 */
    private static final class ProjectState {
        String path = "";
        String name = "";
        boolean hasProject;
        String readOnlyReason = "";
        String revision = "";
        JSONObject config;

        static ProjectState none(String reason) {
            ProjectState state = new ProjectState();
            state.readOnlyReason = reason;
            return state;
        }
    }

    private static ProjectState loadProject(Activity activity, String rawPath) throws Exception {
        // 复用 PocPackaging 的路径白名单（脚本目录 / 单文件临时项目），不造第二份安全规则
        File directory = PocPackaging.projectDir(activity, rawPath);
        File configFile = new File(directory, ProjectConfig.CONFIG_FILE_NAME);
        if (!configFile.isFile()) {
            throw new IOException("工程缺少 project.json：" + directory.getName());
        }
        ProjectState state = new ProjectState();
        state.path = directory.getPath();
        state.name = directory.getName();
        state.hasProject = true;
        ProjectConfigStore.Snapshot snapshot = ProjectConfigStore.read(configFile);
        if (snapshot.value == null) throw new IOException("工程缺少 project.json：" + directory.getName());
        state.revision = snapshot.revision;
        state.config = snapshot.value;
        return state;
    }

    // ------------------------------------------------------------ 安装包统计

    /** 一次 zip 遍历把四个组件都数出来，避免每行扫一遍 APK。 */
    private static Tally tally(File apk) throws IOException {
        Tally tally = new Tally();
        try (ZipFile zip = new ZipFile(apk)) {
            java.util.Enumeration<? extends ZipEntry> iterator = zip.entries();
            while (iterator.hasMoreElements()) {
                ZipEntry entry = iterator.nextElement();
                if (entry.isDirectory()) continue;
                String name = normalize(entry.getName());
                long size = entry.getSize();
                long compressed = entry.getCompressedSize();
                if (size < 0) size = 0;
                if (compressed < 0) compressed = 0;
                String id = componentOf(name);
                if (id == null) continue;
                tally.add(id, name, size, compressed);
            }
        }
        return tally;
    }

    /**
     * 条目名 → 组件 id（null = 不属于任何组件）。**唯一判据来源**：页面显示的每一字节都能
     * 用它复核；改名/加条目只改这里。
     */
    static String componentOf(String rawName) {
        String name = normalize(rawName);
        if (name.isEmpty() || name.startsWith(SAMPLE_PREFIX)) return null;
        String lower = name.toLowerCase(Locale.ROOT);
        if (TEMPLATE_ENTRY.equals(name)) return ID_TEMPLATE;
        if (name.startsWith(NODE_MODULES_PREFIX) || name.startsWith(NODE_RUNTIME_PREFIX)) {
            return ID_NODEJS;
        }
        boolean library = name.startsWith("lib/");
        if (library && (lower.contains("ppocr") || lower.contains("mlkit"))) return ID_OCR;
        if (library && lower.contains("opencv")) return ID_OPENCV;
        if (lower.contains("mlkit-google-ocr-models")) return ID_OCR;
        if ("assets/modules/__ocr__.js".equals(name)) return ID_OCR;
        return null;
    }

    private static String normalize(String name) {
        return name == null ? "" : name.replace('\\', '/');
    }

    private static final class Tally {
        final java.util.Map<String, Entry> entries = new java.util.HashMap<>();

        Tally() {
            for (String id : IDS) entries.put(id, new Entry());
        }

        Entry get(String id) {
            return entries.get(id);
        }

        void add(String id, String name, long size, long compressed) {
            Entry entry = entries.get(id);
            if (entry == null) return;
            entry.bytes += size;
            entry.compressed += compressed;
            entry.entries += 1;
            if (entry.samples.length() < 6) entry.samples.put(name);
        }

        static final class Entry {
            long bytes;
            long compressed;
            int entries;
            final JSONArray samples = new JSONArray();
        }
    }
}
