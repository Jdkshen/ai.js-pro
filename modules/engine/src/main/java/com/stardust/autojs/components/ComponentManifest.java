package com.stardust.autojs.components;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 文件形态组件（file-form component）的清单：{@code component.json} → 不可变描述对象。
 *
 * <p>task-148（PoC）：组件的<b>唯一约定</b>落在一个 JSON 文件里，宿主不再需要 APK/PackageManager/
 * 安装步骤 —— 目录里有什么就读什么。这里只做「解析 + 逐字段校验」，不碰 Android API，
 * 因此可以在 JVM 上离线验证（见 tools/fixtures/file-component/README.md）。
 *
 * <p>安全约定（本类强制）：
 * <ul>
 *   <li>{@code id} / {@code version} 会直接当目录名用 ⇒ 只允许 {@code [A-Za-z0-9._-]}，且不许含
 *       {@code ..}（否则可以越出 {@code files/components/}）。</li>
 *   <li>{@code entry.dex} 是<b>组件目录内的相对路径</b>（如 {@code dex/classes.dex}，不许 {@code ..}/绝对路径）；
 *       {@code native.libraries[]} 只收<b>纯文件名</b>（如 {@code libpoc.so}），目录由 loader 按 ABI 规则拼成
 *       {@code lib/<abi>/<name>}。</li>
 *   <li>版本 schema 不匹配直接失败（点名 code），不做「猜字段」兼容 —— 加载器拿到半懂的清单比拿不到更危险。</li>
 * </ul>
 *
 * <p>对现有插件（APK 形态，PluginNativeLoader 那条链）<b>零影响</b>：本类不被任何既有代码引用。
 */
public final class ComponentManifest {

    public static final String FILE_NAME = "component.json";
    public static final int SUPPORTED_SCHEMA = 1;

    /** native.load 取值：由组件自己的 ClassLoader 调 System.loadLibrary（librarySearchPath 生效）。 */
    public static final String LOAD_COMPONENT = "component";
    /** native.load 取值：宿主用绝对路径 System.load（生产可选的兜底值，也是 A/B 对照；组件类能否解析到符号待真机验证）。 */
    public static final String LOAD_HOST = "host";
    /** native.load 取值：组件不含 native 代码。 */
    public static final String LOAD_NONE = "none";

    /** 清单非法：{@link #code} 点名是哪一字段/哪一条规则。 */
    public static final class InvalidManifestException extends IllegalArgumentException {
        public final String code;
        public final String field;

        public InvalidManifestException(String code, String field, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
            this.field = field;
        }

        public InvalidManifestException(String code, String field, String message) {
            this(code, field, message, null);
        }
    }

    public final String id;
    public final String version;
    /** Non-empty only for a single, non-executable file component. */
    public final String resource;
    public final String dexName;
    public final String entryClass;
    public final String pingMethod;
    public final String nativePingMethod;
    /**
     * 生产装配方法名（v1 生产值 = {@code loadDefault(hostCtx, pluginCtx, runtime, scope)}）。
     * 本 PoC 的 loader <b>不调用它</b>（PoC 只做无参 ping/nativePing 探活）；但它必须被解析并报出来，
     * 否则「方案里是必填字段、代码里被静默忽略」就是第二种契约口径。
     */
    public final String entryMethod;
    /** {@link #LOAD_COMPONENT} / {@link #LOAD_HOST} / {@link #LOAD_NONE} */
    public final String nativeLoad;
    /** 可选；非空时库在 {@code lib/<abi>/} 下找，空字符串时在 {@code lib/} 下找。 */
    public final String nativeAbi;
    public final List<String> nativeLibraries;

    private ComponentManifest(String id, String version, String resource, String dexName, String entryClass,
                              String pingMethod, String nativePingMethod, String entryMethod,
                              String nativeLoad, String nativeAbi, List<String> nativeLibraries) {
        this.id = id;
        this.version = version;
        this.resource = resource;
        this.dexName = dexName;
        this.entryClass = entryClass;
        this.pingMethod = pingMethod;
        this.nativePingMethod = nativePingMethod;
        this.entryMethod = entryMethod;
        this.nativeLoad = nativeLoad;
        this.nativeAbi = nativeAbi;
        this.nativeLibraries = Collections.unmodifiableList(nativeLibraries);
    }

    public boolean hasNative() {
        return !LOAD_NONE.equals(nativeLoad) && !nativeLibraries.isEmpty();
    }

    /** 目录内的库相对路径（{@code lib/<abi>/<name>} 或 {@code lib/<name>}）。 */
    public String libraryRelativePath(String libraryName) {
        return nativeAbi == null || nativeAbi.isEmpty()
                ? "lib/" + libraryName
                : "lib/" + nativeAbi + "/" + libraryName;
    }

    public static ComponentManifest parse(String json) {
        if (json == null || json.trim().isEmpty()) {
            throw new InvalidManifestException("MANIFEST_EMPTY", FILE_NAME, "component.json 为空");
        }
        JSONObject root;
        try {
            root = new JSONObject(json);
        } catch (JSONException error) {
            throw new InvalidManifestException("MANIFEST_BAD_JSON", FILE_NAME,
                    "component.json 不是合法 JSON：" + error.getMessage(), error);
        }
        int schema;
        if (!root.has("schema")) {
            throw new InvalidManifestException("MANIFEST_MISSING_SCHEMA", "schema",
                    "component.json 缺少 schema（当前支持的版本是 " + SUPPORTED_SCHEMA + "）");
        }
        schema = root.optInt("schema", -1);
        if (schema != SUPPORTED_SCHEMA) {
            throw new InvalidManifestException("MANIFEST_UNSUPPORTED_SCHEMA", "schema",
                    "不支持的组件清单 schema=" + schema + "（本宿主只认 " + SUPPORTED_SCHEMA + "）");
        }
        String id = requireDirName(root, "id");
        String version = requireDirName(root, "version");

        if (root.has("resource")) {
            String path = requireRelativeFileName(root, "resource", "");
            boolean allowed = ("apk-template".equals(id) && "assets/template.apk".equals(path))
                    || ("yolo-sample".equals(id) && "models/yolo26_160.onnx".equals(path));
            if (!allowed || root.has("entry") || root.has("native")) {
                throw new InvalidManifestException("MANIFEST_BAD_RESOURCE", "resource", "资源组件路径不匹配或带有执行入口");
            }
            return new ComponentManifest(id, version, path, "", "", "", "", "", LOAD_NONE, "",
                    Collections.<String>emptyList());
        }
        if ("apk-template".equals(id) || "yolo-sample".equals(id)) {
            throw new InvalidManifestException("MANIFEST_BAD_RESOURCE", "resource", "此组件只允许安装数据文件");
        }
        JSONObject entry = root.optJSONObject("entry");
        if (entry == null) {
            throw new InvalidManifestException("MANIFEST_MISSING_ENTRY", "entry", "缺少 entry 段（至少要 entry.class）");
        }
        String entryClass = requireJavaClassName(entry, "class");
        String dexName = requireRelativeFileName(entry, "dex", "dex/classes.dex");
        String pingMethod = requireJavaIdentifier(entry, "ping", "ping");
        String nativePingMethod = requireJavaIdentifier(entry, "nativePing", "nativePing");
        String entryMethod = requireOptionalJavaIdentifier(entry, "method");

        String nativeLoad = LOAD_NONE;
        String nativeAbi = "";
        List<String> libraries = new ArrayList<String>();
        JSONObject jsonNative = root.optJSONObject("native");
        if (jsonNative != null) {
            libraries = requireLibraryNames(jsonNative);
            String declaredLoad = jsonNative.optString("load", libraries.isEmpty() ? LOAD_NONE : LOAD_COMPONENT);
            if (!LOAD_COMPONENT.equals(declaredLoad) && !LOAD_HOST.equals(declaredLoad) && !LOAD_NONE.equals(declaredLoad)) {
                throw new InvalidManifestException("MANIFEST_BAD_NATIVE_LOAD", "native.load",
                        "native.load 只能是 " + LOAD_COMPONENT + "/" + LOAD_HOST + "/" + LOAD_NONE + "，实际=" + declaredLoad);
            }
            nativeLoad = declaredLoad;
            if (LOAD_NONE.equals(nativeLoad) && !libraries.isEmpty()) {
                throw new InvalidManifestException("MANIFEST_NATIVE_LOAD_MISMATCH", "native.load",
                        "native.load=none 却声明了 libraries=" + libraries);
            }
            nativeAbi = jsonNative.optString("abi", "").trim();
            if (!nativeAbi.isEmpty() && !SAFE_NAME.matcher(nativeAbi).matches()) {
                throw new InvalidManifestException("MANIFEST_BAD_NATIVE_ABI", "native.abi",
                        "native.abi 只允许 [A-Za-z0-9._-]，实际=" + nativeAbi);
            }
        }
        return new ComponentManifest(id, version, "", dexName, entryClass, pingMethod, nativePingMethod,
                entryMethod, nativeLoad, nativeAbi, libraries);
    }

    /** 读目录里的 component.json 并解析（纯 java.io，不依赖 Android）。 */
    public static ComponentManifest read(File componentDir) throws IOException {
        File file = new File(componentDir, FILE_NAME);
        if (!file.isFile()) {
            throw new InvalidManifestException("MANIFEST_NOT_FOUND", FILE_NAME,
                    "组件目录里没有 " + FILE_NAME + "：" + file.getAbsolutePath());
        }
        byte[] bytes = ComponentArchive.readFile(file, MAX_MANIFEST_BYTES);
        return parse(new String(bytes, Charset.forName("UTF-8")));
    }

    /** 规范化后的清单 JSON（日志/诊断用；字段顺序稳定）。 */
    public String toJsonString() {
        try {
            JSONObject json = new JSONObject();
            json.put("schema", SUPPORTED_SCHEMA);
            json.put("id", id);
            json.put("version", version);
            if (!resource.isEmpty()) {
                json.put("resource", resource);
                return json.toString();
            }
            JSONObject entry = new JSONObject();
            entry.put("dex", dexName);
            entry.put("class", entryClass);
            entry.put("ping", pingMethod);
            entry.put("nativePing", nativePingMethod);
            if (!entryMethod.isEmpty()) {
                entry.put("method", entryMethod);
            }
            json.put("entry", entry);
            if (hasNative() || !LOAD_NONE.equals(nativeLoad)) {
                JSONObject nativeJson = new JSONObject();
                nativeJson.put("load", nativeLoad);
                if (!nativeAbi.isEmpty()) {
                    nativeJson.put("abi", nativeAbi);
                }
                nativeJson.put("libraries", new JSONArray(nativeLibraries));
                json.put("native", nativeJson);
            }
            return json.toString();
        } catch (JSONException error) {
            return "{\"id\":\"" + id + "\",\"version\":\"" + version + "\",\"error\":\"toJson failed\"}";
        }
    }

    // ---------------------------------------------------------------- 校验

    private static final int MAX_MANIFEST_BYTES = 64 * 1024;
    private static final java.util.regex.Pattern SAFE_NAME =
            java.util.regex.Pattern.compile("[A-Za-z0-9._+-]+");
    private static final java.util.regex.Pattern JAVA_IDENTIFIER =
            java.util.regex.Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");
    private static final java.util.regex.Pattern JAVA_CLASS_NAME =
            java.util.regex.Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*");

    private static String requireDirName(JSONObject root, String field) {
        String value = root.optString(field, "").trim();
        if (value.isEmpty()) {
            throw new InvalidManifestException("MANIFEST_MISSING_" + field.toUpperCase(), field,
                    "component.json 缺少 " + field);
        }
        if (!SAFE_NAME.matcher(value).matches() || value.contains("..")) {
            throw new InvalidManifestException("MANIFEST_BAD_" + field.toUpperCase(), field,
                    field + " 会被当作目录名，只允许 [A-Za-z0-9._-] 且不许含 \"..\"，实际=" + value);
        }
        return value;
    }

    private static String requireJavaClassName(JSONObject entry, String field) {
        String value = entry.optString(field, "").trim();
        if (value.isEmpty()) {
            throw new InvalidManifestException("MANIFEST_MISSING_ENTRY_CLASS", "entry." + field,
                    "缺少 entry." + field + "（组件入口类全名，如 com.example.ComponentEntry）");
        }
        if (!JAVA_CLASS_NAME.matcher(value).matches()) {
            throw new InvalidManifestException("MANIFEST_BAD_ENTRY_CLASS", "entry." + field,
                    "entry." + field + " 必须是点分 Java 类名，实际=" + value);
        }
        return value;
    }

    private static String requireJavaIdentifier(JSONObject entry, String field, String fallback) {
        String value = entry.optString(field, fallback).trim();
        if (!JAVA_IDENTIFIER.matcher(value).matches()) {
            throw new InvalidManifestException("MANIFEST_BAD_ENTRY_METHOD", "entry." + field,
                    "entry." + field + " 必须是合法 Java 方法名，实际=" + value);
        }
        return value;
    }

    private static String requireOptionalJavaIdentifier(JSONObject entry, String field) {
        String value = entry.optString(field, "").trim();
        if (value.isEmpty()) {
            return "";
        }
        if (!JAVA_IDENTIFIER.matcher(value).matches()) {
            throw new InvalidManifestException("MANIFEST_BAD_ENTRY_METHOD", "entry." + field,
                    "entry." + field + " 必须是合法 Java 方法名，实际=" + value);
        }
        return value;
    }

    private static String requireRelativeFileName(JSONObject entry, String field, String fallback) {
        String value = entry.optString(field, fallback).trim();
        if (value.isEmpty()) {
            throw new InvalidManifestException("MANIFEST_MISSING_ENTRY_DEX", "entry." + field,
                    "entry." + field + " 为空");
        }
        if (value.startsWith("/") || value.indexOf('\\') >= 0 || value.indexOf("..") >= 0
                || value.startsWith("./") || value.endsWith("/") || value.indexOf("//") >= 0) {
            throw new InvalidManifestException("MANIFEST_BAD_ENTRY_DEX", "entry." + field,
                    "entry." + field + " 必须是组件目录内的相对路径（不含 .. / 绝对路径 / 反斜杠），实际=" + value);
        }
        return value;
    }

    private static List<String> requireLibraryNames(JSONObject jsonNative) {
        List<String> libraries = new ArrayList<String>();
        JSONArray array = jsonNative.optJSONArray("libraries");
        if (array == null) {
            return libraries;
        }
        for (int i = 0; i < array.length(); i++) {
            String name = array.optString(i, "").trim();
            if (name.isEmpty()) {
                throw new InvalidManifestException("MANIFEST_BAD_LIBRARY_NAME", "native.libraries",
                        "native.libraries[" + i + "] 为空");
            }
            if (!name.endsWith(".so") || name.contains("/") || name.contains("..")
                    || !SAFE_NAME.matcher(name).matches()) {
                throw new InvalidManifestException("MANIFEST_BAD_LIBRARY_NAME", "native.libraries",
                        "native.libraries[" + i + "] 必须是纯文件名且以 .so 结尾（不含目录/..），实际=" + name);
            }
            libraries.add(name);
        }
        return libraries;
    }
}
