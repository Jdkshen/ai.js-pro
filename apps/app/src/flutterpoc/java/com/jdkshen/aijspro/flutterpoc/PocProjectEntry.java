package com.jdkshen.aijspro.flutterpoc;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Resolves the IDE run entry without changing the project's APK build entry. */
final class PocProjectEntry {
    private PocProjectEntry() { }

    static File resolve(File directory, JSONObject config) throws IOException {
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
        if (file == null) return null;
        final File canonical;
        try {
            canonical = file.getCanonicalFile();
        } catch (IOException error) {
            return null;
        }
        File directory = canonical.getParentFile();
        while (directory != null) {
            File configFile = new File(directory, "project.json");
            if (configFile.isFile() && configFile.length() <= 2L * 1024L * 1024L) {
                try {
                    JSONObject config = new JSONObject(new String(
                            Files.readAllBytes(configFile.toPath()), StandardCharsets.UTF_8));
                    if (canonical.equals(resolve(directory, config))) return directory;
                } catch (Exception ignored) {
                    // 不是这个文件的合法工程配置：继续向上找；直接运行不能被坏 project.json 打断。
                }
            }
            directory = directory.getParentFile();
        }
        return null;
    }

    private static String string(Object value, String field) throws IOException {
        if (!(value instanceof String) || ((String) value).trim().isEmpty())
            throw new IOException("project.json 的 " + field + " 必须是非空字符串");
        return (String) value;
    }
}
