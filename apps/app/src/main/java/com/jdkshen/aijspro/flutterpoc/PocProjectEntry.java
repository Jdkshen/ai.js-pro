package com.jdkshen.aijspro.flutterpoc;

import com.stardust.autojs.execution.ExecutionConfig;
import com.stardust.autojs.project.ProjectConfig;
import com.stardust.autojs.script.JavaScriptSource;
import com.stardust.autojs.script.ScriptSource;
import com.stardust.pio.PFiles;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;

/** 项目主入口解析与引擎选择。放在 main 源集，定时与意图任务无需加载 Flutter 宿主。 */
public final class PocProjectEntry {
    final File root;
    final String preferredEngine;

    private PocProjectEntry(File directory, JSONObject config) {
        root = directory;
        String engine = preferredEngine(config, entryKey(root, configuredMain(config)));
        preferredEngine = engine.isEmpty() ? null : engine;
    }

    /** 保留 Intent、循环和延迟。松散脚本仍用自身目录和默认引擎。 */
    public static void configure(File file, ScriptSource source, ExecutionConfig config) {
        if (!(source instanceof JavaScriptSource)) return;
        PocProjectEntry entry = find(file);
        if (entry == null) return;
        if (entry.preferredEngine != null) {
            ((JavaScriptSource) source).setPreferredEngine(entry.preferredEngine);
        }
        config.setWorkingDirectory(entry.root.getPath());
    }

    public static File resolve(File directory, JSONObject config) throws IOException {
        File project = directory.getCanonicalFile();
        Object value = config.opt("main");
        String main = value == null || value == JSONObject.NULL ? "main.js" : string(value, "main");
        // main 是相对 scripts key 的写法：./main.js、src\main.js 与 main.js、src/main.js 等价
        // （Android 是 Linux 文件系统，Windows 风格的 \ 不规范化就找不到真实入口）。
        String normalized = com.stardust.autojs.project.ProjectConfig.normalizeEntryKey(main);
        File configured = new File(project, normalized).getCanonicalFile();
        if (configured.isFile()) return configured;

        // Pro Node frontend projects point main at a bundle produced by their APK
        // preparation hook. Before that build, the same-named root .node.js is the
        // development launcher (npm install/start + LoadingActivity + WebActivity).
        // Do not guess main.js or another filename for a broken project config.
        JSONObject scripts = config.optJSONObject("scripts");
        Object build = scripts == null ? null : scripts.opt("build-apk-pre-prepare");
        boolean hasBuildHook = build instanceof String && !((String) build).trim().isEmpty();
        JSONObject info = config.optJSONObject("buildInfo");
        boolean release = info != null && (Boolean.TRUE.equals(info.opt("isRelease"))
                || Boolean.TRUE.equals(info.opt("is_release")) || Boolean.TRUE.equals(info.opt("release")));
        if (!release && hasBuildHook && configured.getName().endsWith(".node.js")
                && configured.getPath().startsWith(project.getPath() + File.separator)
                && !project.equals(configured.getParentFile())
                && new File(project, "package.json").isFile()) {
            File development = new File(project, configured.getName()).getCanonicalFile();
            if (project.equals(development.getParentFile()) && development.isFile()) return development;
        }
        throw new IOException("项目入口文件不存在：" + main);
    }

    /**
     * 从入口文件向上找 project.json，并确认该文件就是项目声明的入口。
     *
     * <p>用 {@link #resolve(File, JSONObject)} 的结果（canonical、含开发期 Node 入口 fallback）
     * 与入口文件比较：只有相等才算项目入口，所以直接运行嵌套入口 {@code src/main.js} 也能拿到
     * 项目根与首选引擎；而项目目录里没被 main 声明的松散兄弟脚本（哪怕是根目录残留的
     * main.js）绝不会被误判成项目入口。坏/缺失的 project.json 不会抛异常，只是不匹配并继续向上。
     *
     * @return 匹配的项目根目录（canonical）；没有匹配返回 null
     */
    static File findProjectRoot(File file) {
        PocProjectEntry entry = find(file);
        return entry == null ? null : entry.root;
    }

    /** Check only the requested project. A neighbouring script does not inherit its staging policy. */
    public static boolean declaresEntry(File directory, File script) throws IOException {
        return matchingConfig(directory.getCanonicalFile(), script.getCanonicalFile()) != null;
    }

    private static JSONObject matchingConfig(File directory, File canonicalScript) {
        File configFile = new File(directory, "project.json");
        if (configFile.isFile() && configFile.length() <= 2L * 1024L * 1024L) {
            try {
                JSONObject config = new JSONObject(PFiles.read(configFile, "UTF-8"));
                if (canonicalScript.equals(resolve(directory, config))) return config;
            } catch (Exception ignored) {
                // 缺失或损坏的项目配置不能阻止直接运行同目录的脚本。
            }
        }
        return null;
    }

    static PocProjectEntry find(File file) {
        if (file == null) return null;
        final File canonical;
        try {
            canonical = file.getCanonicalFile();
        } catch (IOException error) {
            return null;
        }
        File directory = canonical.getParentFile();
        while (directory != null) {
            JSONObject config = matchingConfig(directory, canonical);
            if (config != null) return new PocProjectEntry(directory, config);
            directory = directory.getParentFile();
        }
        return null;
    }

    /**
     * Resolve a project entry engine from the ORIGINAL project root and the entry file path.
     * {@code scripts[...].engine} is keyed by the project-relative path, so the staged copy or an
     * absolute path must never be used for the lookup. Shared by IDE run and packaging prediction.
     *
     * <p>Returns the raw configured value (callers pass it to
     * {@link JavaScriptSource#setPreferredEngine(String)}), or "" when there is no usable
     * project-level preference. Incomplete metadata falls back to the same precedence as
     * {@link ProjectConfig}: script override, project engine, then type=node.
     */
    static String preferredEngine(File directory, JSONObject config, File entryFile) {
        return preferredEngine(config, relativeEntryPath(directory, entryFile));
    }

    /** project.json 的 main 原始值（缺省 main.js），与 runProject / PocProjectEntry.resolve 口径一致。 */
    static String configuredMain(JSONObject config) {
        if (config == null) return "main.js";
        Object value = config.opt("main");
        return value == null || value == JSONObject.NULL ? "main.js" : value.toString();
    }

    /**
     * 把配置 main 规范成 scripts / ProjectConfig.getEngine 使用的入口 key（{@code ./main.js}、
     * {@code src\main.js} → {@code main.js} / {@code src/main.js}）。
     *
     * <p>按项目根 canonical 化后取相对路径；开发期 Node 入口 fallback 到根 main.node.js 时，
     * key 仍是配置里的 main（dist/main.node.js），不能换成实际文件名——那是 scripts 覆盖与
     * 打包端共用的 key。项目根之外或解析失败时退回词法规范化。
     */
    static String entryKey(File root, String configuredMain) {
        if (configuredMain == null) return null;
        String configured = configuredMain.trim();
        if (configured.isEmpty()) return "";
        String lexical = ProjectConfig.normalizeEntryKey(configured);
        if (root != null) {
            try {
                File canonicalRoot = root.getCanonicalFile();
                File entry = new File(canonicalRoot, lexical).getCanonicalFile();
                String relative = relativeEntryPath(canonicalRoot, entry);
                if (relative != null && !relative.isEmpty()) return relative;
            } catch (IOException | RuntimeException ignored) {
                // 词法结果兜底（至少 ./main.js 与 src/main.js 已规范化）。
            }
        }
        return lexical;
    }

    /**
     * 以配置入口的相对路径查 {@link ProjectConfig#getEngine(String)}（RunProject 使用配置 main
     * 的写法，与 ApkBuilder / AssetsProjectLauncher / PocPackaging 打包预判保持同一个 key）。
     */
    static String preferredEngine(JSONObject config, String relativeEntry) {
        if (config == null || relativeEntry == null) return "";
        String relative = ProjectConfig.normalizeEntryKey(relativeEntry);
        if (relative.isEmpty()) return "";
        String engine = null;
        try {
            ProjectConfig project = ProjectConfig.fromJson(config.toString());
            if (project != null) engine = project.getEngine(relative);
        } catch (RuntimeException ignored) {
            // Malformed/incomplete metadata: try the simplified precedence below.
        }
        if (engine == null || engine.trim().isEmpty()) {
            engine = simplifiedPreferredEngine(config, relative);
        }
        return engine == null ? "" : engine.trim();
    }

    private static String relativeEntryPath(File directory, File entryFile) {
        if (directory == null || entryFile == null) return null;
        try {
            String root = directory.getCanonicalPath();
            String path = entryFile.getCanonicalPath();
            String prefix = root.endsWith(File.separator) ? root : root + File.separator;
            if (!path.startsWith(prefix)) return null;
            return path.substring(prefix.length()).replace(File.separatorChar, '/');
        } catch (IOException error) {
            return null;
        }
    }

    private static String simplifiedPreferredEngine(JSONObject config, String relative) {
        JSONObject scripts = config.optJSONObject("scripts");
        JSONObject script = scripts == null ? null : scripts.optJSONObject(relative);
        String scriptEngine = script == null ? "" : script.optString("engine", "").trim();
        if (!scriptEngine.isEmpty()) return scriptEngine;
        String engine = config.optString("engine", "").trim();
        if (!engine.isEmpty()) return engine;
        String type = config.optString("type", "").trim();
        return "node".equalsIgnoreCase(type) || "nodejs".equalsIgnoreCase(type) ? "node" : "";
    }

    private static String string(Object value, String field) throws IOException {
        if (!(value instanceof String) || ((String) value).trim().isEmpty())
            throw new IOException("project.json 的 " + field + " 必须是非空字符串");
        return (String) value;
    }
}
