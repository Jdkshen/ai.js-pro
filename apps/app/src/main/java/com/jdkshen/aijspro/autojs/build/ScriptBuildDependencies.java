package com.jdkshen.aijspro.autojs.build;

import com.jdkshen.aijspro.ui.editor.StudioProjectImports;
import com.stardust.autojs.components.ComponentPluginAliases;

import com.stardust.autojs.script.JavaScriptSource;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Static JS references shared by the three packaging routes. Does not execute project
 * code or install npm packages. Directory projects keep their full (filtered) tree.
 * Loose scripts only bring along positively identified, in-tree dependencies.
 */
public final class ScriptBuildDependencies {
    private static final int MAX_FILES = 2000, MAX_REFS = 10000, MAX_MESSAGES = 24;
    private static final long SOURCE_BYTES = 4L * 1024 * 1024;
    private static final String[] SUFFIXES = {"", ".js", ".json", ".mjs", ".cjs", ".node"};
    private final File root;
    private final LinkedHashSet<String> files = new LinkedHashSet<>();
    private final LinkedHashSet<String> scripts = new LinkedHashSet<>();
    private final Set<String> components = new LinkedHashSet<>();
    private final Set<String> warnings = new LinkedHashSet<>();
    private final Set<String> missing = new LinkedHashSet<>();
    private final ArrayDeque<File> queue = new ArrayDeque<>();
    private long remaining = SOURCE_BYTES;
    private int references, dynamic;
    private boolean limited;
    private JSONObject requiredPackages;
    private JSONObject scriptConfigs;
    private final Set<String> externalPlugins = new LinkedHashSet<>();
    private boolean images, node, quickJs;

    private ScriptBuildDependencies(File root) throws IOException {
        this.root = root.getCanonicalFile();
    }

    public static ScriptBuildDependencies analyze(File directory, String entry) throws IOException {
        ScriptBuildDependencies plan = new ScriptBuildDependencies(directory);
        File first = plan.resolve(plan.root, entry.replace('\\', '/'));
        if (first == null || !first.isFile()) throw new IOException("项目内找不到脚本入口：" + entry);
        plan.include(first, true);
        File project = new File(plan.root, "project.json");
        if (project.isFile() && project.equals(project.getCanonicalFile()) && project.length() < 1024 * 1024) {
            try {
                JSONObject config = new JSONObject(plan.read(project));
                File main = plan.resolve(plan.root, config.optString("main", "main.js").replace('\\', '/'));
                if (first.equals(main)) {
                    plan.engine(config.optString("engine"));
                    plan.scriptConfigs = config.optJSONObject("scripts");
                }
            } catch (JSONException invalid) {
                plan.dynamic++;
            }
        }
        File manifest = plan.resolve(plan.root, "package.json");
        if (manifest != null && manifest.isFile() && manifest.length() < 256 * 1024) {
            try {
                JSONObject pkg = new JSONObject(plan.read(manifest));
                plan.requiredPackages = pkg.optJSONObject("dependencies");
                // Preserve Node's module mode, but never import an unrelated neighbour as project.json.
                if (pkg.has("type") || pkg.has("imports") || plan.requiredPackages != null) {
                    plan.include(manifest, false);
                }
            } catch (JSONException invalid) {
                plan.warn("package.json 无法解析，请核对 Node.js 模块声明。");
            }
        }
        while (!plan.queue.isEmpty() && !plan.limited) plan.scan(plan.queue.removeFirst());
        if (plan.limited) plan.warn("静态检查已达到预算，请核对依赖或使用完整项目。");
        if (plan.dynamic > 0) plan.warn("存在动态引用，请用项目目录打包，并显式添加所需组件。");
        return plan;
    }

    public static boolean script(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".js") || lower.endsWith(".mjs") || lower.endsWith(".cjs");
    }

    public JSONArray entries() {
        return new JSONArray(scripts);
    }

    Set<String> inferredComponents() { return components; }
    public boolean complete() { return !limited && dynamic == 0 && missing.isEmpty(); }
    public boolean usesImages() { return images || components.contains("ocr"); }
    public boolean usesNode() { return node; }
    public boolean usesQuickJs() { return quickJs; }

    private void engine(String name) {
        node |= JavaScriptSource.ENGINE_NODE24.equals(name) || "node24".equalsIgnoreCase(name)
                || "node".equalsIgnoreCase(name) || "nodejs".equalsIgnoreCase(name);
        quickJs |= JavaScriptSource.ENGINE_QUICKJS.equals(name) || "quickjs".equalsIgnoreCase(name);
    }

    public JSONObject summary() throws JSONException {
        return new JSONObject().put("scriptCount", scripts.size()).put("resourceCount", files.size() - scripts.size())
                .put("components", new JSONArray(components)).put("complete", complete())
                .put("dynamicReferences", dynamic).put("missing", new JSONArray(missing))
                .put("usesImages", usesImages()).put("usesNode", usesNode()).put("usesQuickJs", usesQuickJs())
                .put("externalPlugins", new JSONArray(externalPlugins))
                .put("warnings", new JSONArray(warnings));
    }

    /** Do not copy a neighbouring project, output folders or signing keys when compiling one loose script. */
    public void copyTo(File destination) throws IOException {
        File targetRoot = destination.getCanonicalFile();
        for (String name : files) {
            File source = resolve(root, name);
            File target = new File(targetRoot, name).getCanonicalFile();
            if (source == null || !source.isFile() || !target.getPath().startsWith(targetRoot.getPath() + File.separator)
                    || !target.getParentFile().isDirectory() && !target.getParentFile().mkdirs()) {
                throw new IOException("单文件项目无法收集依赖：" + name);
            }
            try (FileInputStream in = new FileInputStream(source);
                 FileOutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[65536];
                for (int n; (n = in.read(buffer)) >= 0;) out.write(buffer, 0, n);
            }
        }
    }

    private String relative(File file) {
        return file.getPath().substring(root.getPath().length() + 1).replace(File.separatorChar, '/');
    }

    private File resolve(File base, String path) throws IOException {
        if (path.isEmpty() || path.length() > 1024 || path.indexOf('\0') >= 0 || path.indexOf(':') >= 0
                || path.indexOf('\\') >= 0 || new File(path).isAbsolute()) return null;
        File child = new File(base, path).getCanonicalFile();
        if (!child.getPath().startsWith(root.getPath() + File.separator)) return null;
        String name = relative(child).toLowerCase(Locale.ROOT);
        if (name.equals("project.json") || name.startsWith(".") || name.contains("/.")
                || name.endsWith(".jks") || name.endsWith(".keystore") || name.endsWith(".p12")
                || name.endsWith(".key") || name.endsWith(".pem")) return null;
        return child;
    }

    private void include(File file, boolean module) {
        String name = relative(file);
        if (module && !script(name) && !name.toLowerCase(Locale.ROOT).endsWith(".json")) {
            if (name.toLowerCase(Locale.ROOT).endsWith(".node")) node = true;
            dynamic++; // Native modules and non-JS loaders are opaque.
        }
        if (files.size() >= MAX_FILES) { limited = true; return; }
        files.add(name);
        if (module && script(name) && scripts.add(name)) queue.add(file);
    }

    private void warn(String message) {
        if (warnings.size() < MAX_MESSAGES) warnings.add(message);
    }

    private void absent(File script, String specifier) {
        if (missing.size() < MAX_MESSAGES) missing.add(relative(script) + " → " + shortPath(specifier));
    }

    private static String shortPath(String path) {
        return path.length() <= 128 ? path : path.substring(0, 128) + "…";
    }

    private String read(File file) throws IOException {
        if (file.length() > remaining) { limited = true; return ""; }
        try (FileInputStream input = new FileInputStream(file); ByteArrayOutputStream data = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            for (int count; (count = input.read(buffer)) >= 0;) {
                remaining -= count;
                if (remaining < 0) { limited = true; return ""; }
                data.write(buffer, 0, count);
            }
            return new String(data.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private File moduleFile(File folder, String path) throws IOException {
        for (String suffix : SUFFIXES) {
            File file = resolve(folder, path + suffix);
            if (file != null && file.isFile()) return file;
        }
        return null;
    }

    private File module(File base, String path) throws IOException {
        File file = moduleFile(base, path);
        if (file != null) return file;
        File dir = resolve(base, path);
        if (dir == null || !dir.isDirectory()) return null;
        File manifest = resolve(dir, "package.json");
        if (manifest != null && manifest.isFile()) {
            include(manifest, false);
            try {
                JSONObject pkg = new JSONObject(read(manifest));
                if (pkg.has("exports")) {
                    dynamic++;
                    warn(relative(manifest) + " 使用条件导出，请用完整项目打包。");
                }
                String main = pkg.optString("main", "");
                if (!main.isEmpty()) {
                    file = moduleFile(dir, main);
                    if (file == null) file = moduleFile(dir, main + "/index");
                    if (file != null) return file;
                }
            } catch (JSONException invalid) {
                warn("无法解析模块入口：" + relative(manifest));
            }
        }
        return moduleFile(dir, "index");
    }

    private void dependency(File from, String spec) throws IOException {
        if (spec.startsWith("./") || spec.startsWith("../")) {
            File file = module(from.getParentFile(), spec);
            if (file != null) include(file, true);
            else absent(from, spec);
            return;
        }
        if (spec.startsWith("node:")) { node = true; return; }
        if (spec.isEmpty() || spec.startsWith("/") || spec.contains(":") || spec.contains("..")) {
            dynamic++;
            return;
        }
        // Bare specifiers may be host modules (e.g. ui, images) or Node built-ins.
        // Resolve installed packages only, never fetch arbitrary package names.
        for (File base = from.getParentFile(); base != null; base = base.getParentFile()) {
            File modules = resolve(base, "node_modules");
            if (modules != null && modules.isDirectory()) {
                File file = module(modules, spec);
                if (file != null) { include(file, true); return; }
            }
            if (base.equals(root)) break;
        }
        String api = spec.startsWith("@autojs/") ? spec.substring("@autojs/".length()) : spec;
        if (imageApi(api) || "image".equals(api) || "media_projection".equals(api)) images = true;
        if ("ocr".equals(api) || "$ocr".equals(api)) {
            components.add("ocr");
            return;
        }
        if (requiredPackages != null && !relative(from).contains("node_modules/")) {
            int end = spec.indexOf('/');
            if (end > 0 && spec.startsWith("@")) end = spec.indexOf('/', end + 1);
            String name = end < 0 ? spec : spec.substring(0, end);
            if (requiredPackages.has(name)) {
                File folder = resolve(root, "node_modules/" + name);
                if (folder == null || !folder.isDirectory()) {
                    absent(from, "node_modules/" + name + "（请先安装项目依赖）");
                } else {
                    dynamic++;
                    warn("请核对模块的条件导出或子路径：" + shortPath(spec));
                }
            }
        }
    }

    private static boolean imageApi(String token) {
        switch (token) {
            case "imgui": case "ImGui": case "$imgui": case "drawing": case "$drawing":
            case "images": case "$images": case "opencv": case "$opencv": case "OpenCV":
            case "ocr": case "$ocr": case "yolo": case "$yolo": case "ImageWrapper":
            case "captureScreen": case "requestScreenCapture": case "findImage": case "findColor":
            case "findMultiColors": case "findColorInRegion": case "findColorEquals":
            case "matchTemplate": case "findImageInRegion": case "detectsColor": case "readImage":
            case "findColorEqualsInRegion": case "findMultiColorsAll":
            case "findColorSync": case "findMultiColorsSync": case "findImageSync": case "matchTemplateSync":
                return true;
            default: return false;
        }
    }

    private static boolean pluginSpec(String spec) {
        return "plugins".equals(spec) || "@autojs/plugins".equals(spec);
    }

    private void plugin(String name) {
        String id = ComponentPluginAliases.idForPackage(name);
        if (id != null) components.add(id);
        else if ("org.autojs.autojspro.plugin.mlkit.ocr".equals(name)
                || "com.hraps.ocr".equals(name) || "com.hraps.ocr32".equals(name)
                || "com.tomato.ocr".equals(name)) components.add("ocr");
        else if (externalPlugins.size() < MAX_MESSAGES && externalPlugins.add(shortPath(name))) {
            warn("外部插件须在目标设备单独安装：" + shortPath(name));
        }
    }

    private void scan(File from) throws IOException {
        String source = read(from);
        String name = relative(from);
        engine(JavaScriptSource.engineFromDirective(source));
        node |= name.toLowerCase(Locale.ROOT).endsWith(".node.js");
        quickJs |= name.toLowerCase(Locale.ROOT).endsWith(".quickjs.js");
        JSONObject config = scriptConfigs == null ? null : scriptConfigs.optJSONObject(name);
        if (config != null) engine(config.optString("engine"));
        List<String> imports = new ArrayList<>(), assets = new ArrayList<>();
        scanTokens(source, imports, assets, 0);
        collectFiles(from, imports, assets);
    }

    private void scanTokens(String source, List<String> imports, List<String> assets, int depth) {
        StudioProjectImports.scan(source, new StudioProjectImports.Visitor() {
            // A bounded lookbehind keeps memory independent of the number of JS tokens.
            final String[] prev = {"", "", "", "", "", "", "", "", "", "", "", ""};
            final Map<String, String> constants = new HashMap<>();
            final Set<String> loaders = new LinkedHashSet<>();
            @Override public boolean visit(String path) {
                if (path == null) dynamic++;
                else if (++references > MAX_REFS) limited = true;
                else imports.add(path);
                return !limited;
            }

            boolean pluginModule(int i) {
                return "plugins".equals(prev[i]) || "$plugins".equals(prev[i]) || loaders.contains(prev[i])
                        || (")".equals(prev[i]) && pluginSpec(StudioProjectImports.literal(prev[i+1]))
                        && "(".equals(prev[i+2]) && "require".equals(prev[i+3]));
            }

            @Override public void token(String token) {
                if (limited) return;
                String value = StudioProjectImports.literal(token);
                if (imageApi(token) || value != null && (value.startsWith("org.opencv.")
                        || value.contains("opencv-cascades/") || value.equals("@autojs/opencv"))) images = true;
                if ("$ocr".equals(token) || ("ocr".equals(prev[0]) && (".".equals(token) || "[".equals(token)))) {
                    components.add("ocr");
                }
                if (("eval".equals(prev[0]) || "Function".equals(prev[0])) && "(".equals(token)) dynamic++;
                if (token.startsWith("`") && token.contains("${")) template(token, imports, assets, depth);
                if ("image".equals(token) && ".".equals(prev[0]) && "$autojs".equals(prev[1])) images = true;
                if (value != null && "[".equals(prev[0]) && ("globalThis".equals(prev[1])
                        || "global".equals(prev[1]) || "$autojs".equals(prev[1]))) {
                    if (imageApi(value) || "image".equals(value)) images = true;
                    if ("ocr".equals(value) || "$ocr".equals(value)) components.add("ocr");
                }
                if ("=".equals(prev[0]) && !prev[1].isEmpty() && Character.isJavaIdentifierStart(prev[1].charAt(0))) {
                    constants.remove(prev[1]);
                    if (value != null && value.length() <= 1024 && constants.size() < MAX_MESSAGES * 4) {
                        constants.put(prev[1], value);
                    }
                    if (("plugins".equals(token) || "$plugins".equals(token)) && loaders.size() < MAX_MESSAGES) {
                        loaders.add(prev[1]);
                    }
                }
                if ("=".equals(prev[1]) && ("+".equals(token) || ".".equals(token)
                        || "?".equals(token) || "|".equals(token) || "&".equals(token))) constants.remove(prev[2]);
                if (")".equals(token) && pluginSpec(StudioProjectImports.literal(prev[0]))
                        && "(".equals(prev[1]) && "require".equals(prev[2]) && "=".equals(prev[3])
                        && loaders.size() < MAX_MESSAGES) loaders.add(prev[4]);
                if ("from".equals(prev[0]) && "import".equals(prev[2]) && pluginSpec(value)
                        && loaders.size() < MAX_MESSAGES) loaders.add(prev[1]);
                if (")".equals(token) && "(".equals(prev[1]) && "require".equals(prev[2])
                        && constants.containsKey(prev[0])) {
                    if (++references > MAX_REFS) limited = true;
                    else imports.add(constants.get(prev[0]));
                }
                if ("(".equals(prev[1])) {
                    String function = prev[2];
                    String receiver = prev[4];
                    boolean member = ".".equals(prev[3]);
                    String api = receiver.startsWith("$") ? receiver.substring(1) : receiver;
                    boolean plugin = member && "load".equals(function) && pluginModule("?".equals(receiver) ? 5 : 4)
                            || "]".equals(function) && "load".equals(StudioProjectImports.literal(prev[3]))
                            && "[".equals(receiver) && pluginModule(5);
                    boolean child = member && "engines".equals(api) && "execScriptFile".equals(function);
                    if (!child && ("execScriptFile".equals(function) || "execScript".equals(function))) dynamic++;
                    boolean nativeCode = member && "runtime".equals(api)
                            && ("loadDex".equals(function) || "loadJar".equals(function));
                    if (nativeCode || member && "engines".equals(api) && "execAutoFile".equals(function)) dynamic++;
                    if (plugin || child || nativeCode || member && ("files".equals(api) && ("read".equals(function)
                            || "readBytes".equals(function)) || "images".equals(api) && "read".equals(function))) {
                        String path = StudioProjectImports.literal(prev[0]);
                        if (path == null) path = constants.get(prev[0]);
                        if (++references > MAX_REFS) limited = true;
                        else if (path == null || !")".equals(token) && !",".equals(token)) {
                            if (plugin || child) dynamic++;
                            else if (!nativeCode) warn("资源路径动态生成，单文件打包时请核对所需文件。");
                        }
                        else if (plugin) plugin(path);
                        else {
                            assets.add(path);
                            if (child && (!script(path) || ",".equals(token) || path.startsWith("/")
                                    || path.contains(":"))) dynamic++;
                        }
                    }
                }
                System.arraycopy(prev, 0, prev, 1, prev.length - 1);
                prev[0] = token;
            }
        });
    }

    // Interpolations are expressions, plain text in a template is not an API call.
    // Bound nesting and fail closed for ambiguous or unfinished expressions.
    private void template(String token, List<String> imports, List<String> assets, int depth) {
        if (depth >= 3) { dynamic++; return; }
        int start = -1, braces = 0;
        char quote = 0;
        for (int i = 1; i < token.length() - 1; i++) {
            char c = token.charAt(i);
            if (c == '\\') { i++; continue; }
            if (start < 0) {
                if (c == '$' && token.charAt(i + 1) == '{') {
                    start = i + 2;
                    i++;
                    braces = 1;
                }
            } else if (quote != 0) {
                if (quote == c) quote = 0;
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '{') {
                braces++;
            } else if (c == '}' && --braces == 0) {
                if (++references > MAX_REFS) { limited = true; return; }
                scanTokens(token.substring(start, i), imports, assets, depth + 1);
                start = -1;
            }
        }
        if (start >= 0) dynamic++;
    }

    private void collectFiles(File from, List<String> imports, List<String> assets) throws IOException {
        for (String spec : imports) {
            dependency(from, spec);
            if (limited) break;
        }
        for (String path : assets) {
            if (limited) break;
            if (path.startsWith("/") || path.contains(":") || path.isEmpty()) continue;
            File file = resolve(root, path);
            if (file == null || !file.isFile()) file = resolve(from.getParentFile(), path);
            if (file != null && file.isFile()) include(file, script(file.getName()));
            else {
                if (script(path)) dynamic++;
                warn("未找到本地资源，若非运行时生成请补齐：" + relative(from) + " → " + shortPath(path));
            }
        }
    }
}
