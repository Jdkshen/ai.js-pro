package com.stardust.autojs.components;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * {@code component.json} 的<b>生产视图</b>：必填字段仍由冻结的 {@link ComponentManifest} 解析（唯一口径），
 * 本类只在其上补方案 §2.2 的<b>可选扩展字段</b>，缺任何一个都必须能正常工作。
 *
 * <p>为什么不在 {@code ComponentManifest} 里加：那 4 个 PoC 类是 task-148 的冻结资产
 * （行号被方案文档、夹具 README、离线用例三处引用），改它们等于让三份文档同时失真；
 * 而且「加字段不升 schema」本来就是方案给定的兼容规则 —— 扩展字段单独一层最省事。
 *
 * <p>扩展字段（全部可选）：
 * <ul>
 *   <li>{@code displayName} —— UI 行文案；缺省 {@code = id}</li>
 *   <li>{@code versionCode} —— 与今天 {@code plugin.json} 的 versionCode 同义（数字）；缺省 0（只按 version 字符串比）</li>
 *   <li>{@code minAppVersion} —— 低于宿主 versionCode 时由调用方决定是否拒装；本类只解析，不做比较</li>
 *   <li>{@code requiresRestart} —— 缺省 {@code true}（文件形态组件的升级天然要重启，这是诚实缺省）</li>
 *   <li>{@code assetsScriptDir} —— 脚本入口目录（相对 {@code assets/}）；缺省 {@code scripts}</li>
 *   <li>{@code modelsDir} —— 模型目录（相对组件目录）；缺省空 = 由调用方按组件类型决定</li>
 *   <li>{@code files} —— 逐文件 SHA-256（相对路径 → 64 位 hex）；缺省空 = 只做清单校验 + 解压限额</li>
 *   <li>{@code notes} —— 原样沿用 {@code plugins.json} 的 notes</li>
 * </ul>
 *
 * <p>本类**不 import 任何 android.***（可用不带 android.jar 的 classpath 单独编译），因此
 * 「清单解析 + 可选字段校验」这条逻辑可以在纯 JVM 上跑用例（见 task-150 的离线校验脚本）。
 */
public final class ComponentMetadata {

    /** 脚本入口目录缺省值（与 today APK 的 {@code assets/scripts/} 对齐）。 */
    public static final String DEFAULT_ASSETS_SCRIPT_DIR = "scripts";

    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-fA-F]{64}");
    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9._-]+");

    private final ComponentManifest manifest;
    private final String displayName;
    private final int versionCode;
    private final int minAppVersion;
    private final boolean requiresRestart;
    private final String assetsScriptDir;
    private final String modelsDir;
    private final Map<String, String> files;
    private final String notes;

    private ComponentMetadata(ComponentManifest manifest, String displayName, int versionCode,
                              int minAppVersion, boolean requiresRestart, String assetsScriptDir,
                              String modelsDir, Map<String, String> files, String notes) {
        this.manifest = manifest;
        this.displayName = displayName;
        this.versionCode = versionCode;
        this.minAppVersion = minAppVersion;
        this.requiresRestart = requiresRestart;
        this.assetsScriptDir = assetsScriptDir;
        this.modelsDir = modelsDir;
        this.files = Collections.unmodifiableMap(files);
        this.notes = notes;
    }

    // ------------------------------------------------------------------ 访问器

    public ComponentManifest manifest() {
        return manifest;
    }

    public String id() {
        return manifest.id;
    }

    public String version() {
        return manifest.version;
    }

    public String displayName() {
        return displayName;
    }

    public int versionCode() {
        return versionCode;
    }

    public int minAppVersion() {
        return minAppVersion;
    }

    public boolean requiresRestart() {
        return requiresRestart;
    }

    public String assetsScriptDir() {
        return assetsScriptDir;
    }

    /** 相对组件目录的模型目录；空字符串表示「本类不指定」。 */
    public String modelsDir() {
        return modelsDir;
    }

    /** 逐文件 SHA-256（相对路径 → 小写 hex）；只读、可能为空。 */
    public Map<String, String> files() {
        return files;
    }

    public String notes() {
        return notes;
    }

    /** 声明了逐文件 SHA 时返回期望值，否则 null。 */
    public String sha256Of(String relativePath) {
        return files.get(relativePath);
    }

    // ------------------------------------------------------------------ 解析

    /** 解析清单（必填字段委托 {@link ComponentManifest#parse(String)}，可选字段在本类校验）。 */
    public static ComponentMetadata parse(String json) {
        ComponentManifest manifest = ComponentManifest.parse(json);
        JSONObject root;
        try {
            root = new JSONObject(json);
        } catch (JSONException error) {
            throw new ComponentManifest.InvalidManifestException("MANIFEST_BAD_JSON", "component.json",
                    "component.json 不是合法 JSON：" + error.getMessage(), error);
        }
        String displayName = optionalString(root, "displayName", manifest.id);
        int versionCode = optionalInt(root, "versionCode", 0);
        int minAppVersion = optionalInt(root, "minAppVersion", 0);
        boolean requiresRestart = optionalBoolean(root, "requiresRestart", true);
        String assetsScriptDir = optionalRelative(root, "assetsScriptDir", DEFAULT_ASSETS_SCRIPT_DIR);
        String modelsDir = optionalRelative(root, "modelsDir", "");
        Map<String, String> files = optionalFiles(root);
        if (!manifest.resource.isEmpty() && (files.size() != 1 || !files.containsKey(manifest.resource))) {
            throw invalid("MANIFEST_BAD_RESOURCE", "files", "资源组件需要且仅允许一个声明过 SHA-256 的资源");
        }
        String notes = optionalString(root, "notes", "");
        return new ComponentMetadata(manifest, displayName, versionCode, minAppVersion, requiresRestart,
                assetsScriptDir, modelsDir, files, notes);
    }

    /** 读目录里的 {@code component.json}（纯 java.io；失败统一包成点名 {@link ComponentException}）。 */
    public static ComponentMetadata read(File componentDir) {
        File file = new File(componentDir, ComponentManifest.FILE_NAME);
        if (!file.isFile()) {
            throw new ComponentException("COMPONENT_MANIFEST_MISSING",
                    componentDir.getName(), file.getAbsolutePath(),
                    "组件目录里没有 " + ComponentManifest.FILE_NAME + "，该目录不是可加载的组件版本");
        }
        try {
            byte[] bytes = ComponentArchive.readFile(file, 64 * 1024);
            return parse(new String(bytes, "UTF-8"));
        } catch (ComponentManifest.InvalidManifestException error) {
            throw new ComponentException("COMPONENT_MANIFEST_INVALID", componentDir.getName(),
                    file.getAbsolutePath(), "component.json 不合法：" + error.getMessage(), error);
        } catch (IOException error) {
            throw new ComponentException("COMPONENT_MANIFEST_INVALID", componentDir.getName(),
                    file.getAbsolutePath(), "读 component.json 失败：" + error, error);
        }
    }

    /** 诊断 JSON（字段顺序稳定；面板/日志/真机核对都用它）。 */
    public String toJsonString() {
        try {
            JSONObject json = new JSONObject(manifest.toJsonString());
            json.put("displayName", displayName);
            json.put("versionCode", versionCode);
            json.put("minAppVersion", minAppVersion);
            json.put("requiresRestart", requiresRestart);
            json.put("assetsScriptDir", assetsScriptDir);
            if (!modelsDir.isEmpty()) {
                json.put("modelsDir", modelsDir);
            }
            if (!files.isEmpty()) {
                JSONObject jsonFiles = new JSONObject();
                for (Map.Entry<String, String> entry : files.entrySet()) {
                    jsonFiles.put(entry.getKey(), entry.getValue());
                }
                json.put("files", jsonFiles);
            }
            if (!notes.isEmpty()) {
                json.put("notes", notes);
            }
            return json.toString();
        } catch (JSONException error) {
            return "{\"id\":\"" + id() + "\",\"version\":\"" + version() + "\",\"error\":\"toJson failed\"}";
        }
    }

    // ------------------------------------------------------------------ 可选字段

    private static String optionalString(JSONObject root, String name, String fallback) {
        if (!root.has(name) || root.isNull(name)) {
            return fallback;
        }
        Object value = root.opt(name);
        if (!(value instanceof String)) {
            throw invalid("MANIFEST_BAD_OPTIONAL_FIELD", name,
                    name + " 必须是字符串，实际=" + value + "（" + value.getClass().getName() + "）");
        }
        return ((String) value).trim();
    }

    private static int optionalInt(JSONObject root, String name, int fallback) {
        if (!root.has(name) || root.isNull(name)) {
            return fallback;
        }
        Object value = root.opt(name);
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        if (value instanceof String) {
            try {
                return Integer.parseInt(((String) value).trim());
            } catch (NumberFormatException error) {
                throw invalid("MANIFEST_BAD_OPTIONAL_FIELD", name,
                        name + " 必须是整数，实际=" + value);
            }
        }
        throw invalid("MANIFEST_BAD_OPTIONAL_FIELD", name,
                name + " 必须是整数，实际=" + value + "（" + value.getClass().getName() + "）");
    }

    private static boolean optionalBoolean(JSONObject root, String name, boolean fallback) {
        if (!root.has(name) || root.isNull(name)) {
            return fallback;
        }
        Object value = root.opt(name);
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        if (value instanceof String) {
            String text = ((String) value).trim().toLowerCase();
            if ("true".equals(text)) {
                return true;
            }
            if ("false".equals(text)) {
                return false;
            }
        }
        throw invalid("MANIFEST_BAD_OPTIONAL_FIELD", name,
                name + " 必须是布尔，实际=" + value);
    }

    /** 可选的目录相对路径（允许空字符串；非空时不许 ../绝对路径/反斜杠）。 */
    private static String optionalRelative(JSONObject root, String name, String fallback) {
        String value = optionalString(root, name, fallback);
        if (value.isEmpty()) {
            return "";
        }
        if (!isSafeRelativePath(value) || value.endsWith("/")) {
            throw invalid("MANIFEST_BAD_OPTIONAL_FIELD", name,
                    name + " 必须是组件目录内的相对路径（不含 .. / 绝对路径 / 反斜杠 / 结尾斜杠），实际=" + value);
        }
        return value;
    }

    private static Map<String, String> optionalFiles(JSONObject root) {
        Map<String, String> files = new LinkedHashMap<String, String>();
        if (!root.has("files") || root.isNull("files")) {
            return files;
        }
        JSONObject jsonFiles = root.optJSONObject("files");
        if (jsonFiles == null) {
            throw invalid("MANIFEST_BAD_OPTIONAL_FIELD", "files", "files 必须是对象（相对路径 → sha256）");
        }
        Iterator<?> keys = jsonFiles.keys();
        while (keys.hasNext()) {
            String relative = String.valueOf(keys.next());
            if (relative.isEmpty() || !isSafeRelativePath(relative) || relative.endsWith("/")) {
                throw invalid("MANIFEST_BAD_FILES_PATH", "files",
                        "files 的键必须是组件目录内的相对文件路径（不含 .. / 绝对路径 / 反斜杠），实际=" + relative);
            }
            if (ComponentManifest.FILE_NAME.equals(relative) || ComponentStore.READY_MARKER.equals(relative)) {
                // 自引用陷阱：清单自己没法在「装进清单的那一刻」自证（READY 更是安装器最后才写的）。
                // 上游打包器若把这两条列进来，安装时会变成「永远校验不过」的假失败 ⇒ 在解析阶段就点名拒绝。
                throw invalid("MANIFEST_FILES_SELF_REFERENCE", "files",
                        "files 不许列 " + relative + "（" + ComponentManifest.FILE_NAME
                                + " 是清单自己，自引用算不出自己的 sha256；" + ComponentStore.READY_MARKER
                                + " 由安装器最后写入、不在组件包里）");
            }
            Object value = jsonFiles.opt(relative);
            if (!(value instanceof String) || !isSha256Hex((String) value)) {
                throw invalid("MANIFEST_BAD_FILES_SHA", "files",
                        "files[" + relative + "] 必须是 64 位十六进制 SHA-256，实际=" + value);
            }
            files.put(relative, normalizeSha((String) value));
        }
        return files;
    }

    private static ComponentManifest.InvalidManifestException invalid(String code, String field, String message) {
        return new ComponentManifest.InvalidManifestException(code, field, message);
    }

    // ------------------------------------------------------------------ 被安装器/GC 共用的校验工具

    /** 目录名级的安全名：{@code [A-Za-z0-9._-]+} 且不含 {@code ..}（与 PoC 的 SAFE_NAME 同规则）。 */
    public static boolean isSafeName(String value) {
        return value != null && !value.isEmpty() && !value.contains("..") && SAFE_NAME.matcher(value).matches();
    }

    /** 组件目录内的相对路径（禁绝对路径/反斜杠/{@code ..}/{@code //}）。 */
    public static boolean isSafeRelativePath(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        if (value.startsWith("/") || value.startsWith("./") || value.indexOf('\\') >= 0
                || value.indexOf("..") >= 0 || value.indexOf("//") >= 0) {
            return false;
        }
        return true;
    }

    public static boolean isSha256Hex(String value) {
        return value != null && SHA256_HEX.matcher(value).matches();
    }

    /** 统一小写（比较用；JS 侧/发布脚本可能给大写）。 */
    public static String normalizeSha(String value) {
        return value == null ? null : value.toLowerCase(java.util.Locale.ROOT);
    }
}
