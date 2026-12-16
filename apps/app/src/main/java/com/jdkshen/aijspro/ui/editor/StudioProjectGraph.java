package com.jdkshen.aijspro.ui.editor;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Project-local, read-only discovery. Only the selected script, entry and their imports are read. */
public final class StudioProjectGraph {
    private static final int FILE_BYTES = 512 * 1024, TOTAL_BYTES = 4 * FILE_BYTES;
    private static final int MAX_FILES = 64, MAX_DEPTH = 16, MAX_IMPORTS = 512;
    private static final String[] EXTENSIONS = {".js", ".mjs", ".cjs", ".qjs", ".jsx", ".auto", ".ts", ".tsx"};

    public static final class Source {
        public final File file;
        public final String text;
        private Source(Path path, String text) { this.file = path.toFile(); this.text = text; }
    }

    public static final class Result {
        public final File root, entry;
        public final List<Source> sources;
        public final List<String> warnings;
        private Result(StudioProjectGraph graph, Path entry) {
            this.root = graph.root.toFile();
            this.entry = entry.toFile();
            this.sources = Collections.unmodifiableList(graph.sources);
            this.warnings = Collections.unmodifiableList(new ArrayList<>(graph.warnings));
        }
    }

    /** A null source reads active on disk. A non-null source is the editor's unsaved buffer. */
    public static Result scan(File active, String source, File allowedRoot) throws IOException {
        return scan(active, source, allowedRoot, Collections.emptyMap());
    }

    /** Canonical editor buffers override disk content but never replace the explicit active draft. */
    public static Result scan(File active, String source, File allowedRoot, Map<File, String> openBuffers)
            throws IOException {
        if (active == null) throw new IOException("请选择脚本或工程");
        Path path = active.toPath().toAbsolutePath();
        if (Files.isSymbolicLink(path)) throw new IOException("入口不能是符号链接");
        path = source != null && !Files.exists(path) && path.getParent() != null
                ? path.getParent().toRealPath().resolve(path.getFileName()).normalize() : path.toRealPath();
        Path bound = allowedRoot == null ? null : allowedRoot.toPath().toRealPath();
        if (bound != null && !path.startsWith(bound)) throw new IOException("入口超出允许目录");
        boolean dir = Files.isDirectory(path);
        Path folder = dir ? path : path.getParent();
        if (folder == null || folder.getParent() == null) throw new IOException("请选择工程目录");
        boolean config = !dir && isConfig(path.getFileName().toString());
        if (!dir && !config && !script(path)) throw new IOException("请打开脚本、project.json 或 package.json");
        Path root = folder;
        boolean project = dir || config;
        if (!dir && !config) {
            // Never infer the filesystem root as the workspace of an unrelated standalone script.
            Path p = folder;
            for (int i = 0; i <= MAX_DEPTH && p != null && p.getParent() != null; i++, p = p.getParent()) {
                if (regular(p.resolve("project.json")) || regular(p.resolve("package.json"))
                        || openBuffers.containsKey(p.resolve("project.json").toFile())
                        || openBuffers.containsKey(p.resolve("package.json").toFile())) {
                    root = p;
                    project = true;
                    break;
                }
                if (p.equals(bound)) break;
            }
        }
        StudioProjectGraph graph = new StudioProjectGraph(root, path, source, openBuffers);
        boolean currentScript = !dir && !config;
        if (currentScript) {
            // A selected module and the same module reached from main must use one identity.
            Path actual = root;
            for (Path segment : root.relativize(path)) {
                Path child = graph.child(actual, segment.toString());
                if (child == null) throw new IOException("入口文件已移动");
                actual = child;
            }
            path = graph.active = actual;
            graph.add(path, 0);
        }
        Path entry;
        try {
            entry = project ? graph.entry(root, config ? path : null, 0) : path;
        } catch (IOException e) {
            if (!currentScript) throw e;
            graph.warn("未能读取工程入口 · " + e.getMessage());
            entry = null;
        }
        if (entry == null) {
            if (!currentScript) throw new IOException("没有找到工程入口，请直接选择脚本");
            entry = path;
        }
        graph.add(entry, 0);
        graph.visit();
        return new Result(graph, entry);
    }

    private final Path root;
    private Path active;
    private final String draft;
    private final Map<File, String> openBuffers;
    private final List<Source> sources = new ArrayList<>();
    private final Set<String> warnings = new LinkedHashSet<>();
    private final Set<Path> seen = new LinkedHashSet<>();
    private final ArrayDeque<Path> queue = new ArrayDeque<>();
    private final Map<Path, Integer> levels = new HashMap<>();
    private final Map<Path, Map<String, String>> listings = new HashMap<>();
    private int bytes, imports, listed;

    private StudioProjectGraph(Path root, Path active, String draft, Map<File, String> openBuffers) {
        this.root = root;
        this.active = active;
        this.draft = draft;
        this.openBuffers = openBuffers;
    }

    private void warn(String warning) {
        if (warnings.size() < 30) warnings.add(warning);
        else warnings.add("更多提示已省略");
    }

    private static boolean isConfig(String name) {
        return name.equals("project.json") || name.equals("package.json");
    }

    private static boolean script(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        for (String suffix : EXTENSIONS) if (name.endsWith(suffix)) return true;
        return false;
    }

    private static boolean regular(Path path) {
        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
    }

    private boolean available(Path file) {
        return file.equals(active) && draft != null || openBuffers.containsKey(file.toFile()) || regular(file);
    }

    private String read(Path path) throws IOException {
        int limit = Math.min(FILE_BYTES, TOTAL_BYTES - bytes);
        if (limit <= 0) throw new IOException("超过扫描总量 2 MiB");
        String buffer = path.equals(active) && draft != null ? draft : openBuffers.get(path.toFile());
        if (buffer != null) {
            if (buffer.length() > limit) throw new IOException("编辑器内容过大");
            int length = buffer.getBytes(StandardCharsets.UTF_8).length;
            if (length > limit) throw new IOException("编辑器内容过大");
            bytes += length;
            return buffer;
        }
        if (!path.startsWith(root) || !regular(path) || !path.toRealPath().startsWith(root))
            throw new IOException("文件不可读或超出工程目录");
        if (Files.size(path) > limit) throw new IOException("文件过大或超过扫描总量");
        try (InputStream input = Files.newInputStream(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            for (int n; (n = input.read(chunk)) != -1;) {
                if (out.size() + n > limit) throw new IOException("文件过大或超过扫描总量");
                out.write(chunk, 0, n);
            }
            bytes += out.size();
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray())).toString();
        } catch (CharacterCodingException e) {
            throw new IOException("文件不是 UTF-8 编码", e);
        }
    }

    private Path entry(Path folder, Path config, int depth) throws IOException {
        if (depth > 4) throw new IOException("模块入口循环或嵌套过深");
        if (config == null) {
            if (available(folder.resolve("project.json"))) config = folder.resolve("project.json");
            else if (available(folder.resolve("package.json"))) config = folder.resolve("package.json");
        }
        if (config != null) {
            String json = read(config);
            try {
                JSONObject data = new JSONObject(json.startsWith("\ufeff") ? json.substring(1) : json);
                Object main = data.opt("main");
                if (main != null && main != JSONObject.NULL) {
                    if (!(main instanceof String) || ((String) main).trim().isEmpty())
                        throw new IOException(config.getFileName() + " 的 main 必须是非空字符串");
                    Path result = resolve(folder, ((String) main).trim(), depth + 1);
                    if (result == null) throw new IOException(config.getFileName() + " 指定的入口不存在");
                    return result;
                }
            } catch (JSONException e) {
                throw new IOException(config.getFileName() + " 格式有误", e);
            }
        }
        String[] defaults = depth == 0
                ? new String[]{"main.js", "main.node.js", "index.js", "index.mjs", "index.cjs"}
                : new String[]{"index.js", "index.mjs", "index.cjs"};
        for (String name : defaults) if (available(folder.resolve(name))) return child(folder, name);
        for (String name : defaults) {
            Path candidate = child(folder, name);
            if (candidate != null && available(candidate)) return candidate;
        }
        return null;
    }

    // Android shared storage can resolve both "Modules" and "modules", while toRealPath()
    // returns the requested spelling. Only ask for a listing on a miss or a case-folding path.
    private static boolean caseAliasPossible(Path folder, String name) {
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            char alt = Character.isUpperCase(c) ? Character.toLowerCase(c) : Character.toUpperCase(c);
            if (alt != c) {
                Path other = folder.resolve(name.substring(0, i) + alt + name.substring(i + 1));
                return Files.exists(other, LinkOption.NOFOLLOW_LINKS);
            }
        }
        return false;
    }

    // Exact spelling wins. Case recovery is allowed only for a unique sibling, as in ProjectModulePath.
    private Path child(Path folder, String name) throws IOException {
        Path file = folder.resolve(name);
        boolean exists = Files.exists(file, LinkOption.NOFOLLOW_LINKS);
        Map<String, String> index = listings.get(folder);
        if (exists ? index != null || caseAliasPossible(folder, name)
                : !file.equals(active) && !openBuffers.containsKey(file.toFile())) {
            if (index == null) {
                index = new HashMap<>();
                try (DirectoryStream<Path> siblings = Files.newDirectoryStream(folder)) {
                    for (Path sibling : siblings) {
                        if (++listed > 8192) throw new IOException("目录较大，请使用准确的文件名");
                        String current = sibling.getFileName().toString();
                        String key = current.toLowerCase(Locale.ROOT);
                        index.put(key, index.containsKey(key) ? "" : current);
                    }
                }
                listings.put(folder, index);
            }
            String actual = index.get(name.toLowerCase(Locale.ROOT));
            if (actual == null) return null;
            if (actual.isEmpty() && !exists) throw new IOException("模块路径大小写不明确");
            if (!actual.isEmpty()) file = folder.resolve(actual);
        }
        if (Files.isSymbolicLink(file)) throw new IOException("跳过符号链接");
        if (File.separatorChar == '\\' && Files.exists(file)) {
            // On Windows, an exact lookup may succeed with the wrong case or through a junction.
            file = file.toRealPath();
            if (!file.startsWith(root)) throw new IOException("模块超出工程目录");
        }
        return file;
    }

    private Path resolve(Path folder, String spec, int depth) throws IOException {
        if (spec.isEmpty() || spec.length() > 512 || spec.startsWith("/") || spec.contains(":")
                || spec.contains("\\") || spec.indexOf('\0') >= 0) throw new IOException("不支持此模块路径");
        String[] parts = spec.split("/");
        if (parts.length > 48) throw new IOException("模块路径过长");
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.equals(".") || part.isEmpty()) continue;
            if (part.equals("..")) {
                if (folder.equals(root)) throw new IOException("模块超出工程目录");
                folder = folder.getParent();
                continue;
            }
            if (part.equalsIgnoreCase("node_modules") || part.equalsIgnoreCase(".git"))
                throw new IOException("不扫描依赖库或版本目录");
            if (i == parts.length - 1) {
                if (script(folder.resolve(part))) {
                    Path file = child(folder, part);
                    return file != null && available(file) ? file : null;
                }
                for (String ext : EXTENSIONS) {
                    Path file = child(folder, part + ext);
                    if (file != null && available(file)) return file;
                }
            }
            Path next = child(folder, part);
            if (next == null || !Files.isDirectory(next)) return null;
            folder = next;
        }
        return entry(folder, null, depth);
    }

    private void add(Path path, int depth) {
        if (seen.contains(path)) return;
        if (depth > MAX_DEPTH) warn("已达到模块依赖深度上限 16");
        else if (seen.size() >= MAX_FILES) warn("已达到脚本扫描上限 64");
        else {
            seen.add(path);
            queue.add(path);
            levels.put(path, depth);
        }
    }

    private void visit() throws IOException {
        while (!queue.isEmpty()) {
            Path file = queue.remove();
            String name = root.relativize(file).toString();
            String text;
            try {
                text = read(file);
            } catch (IOException e) {
                if (sources.isEmpty()) throw e;
                warn(name + " · " + e.getMessage());
                continue;
            }
            sources.add(new Source(file, text));
            StudioProjectImports.scan(text, spec -> {
                if (++imports > MAX_IMPORTS) {
                    warn("已达到依赖扫描上限 512");
                    return false;
                }
                if (spec == null) warn(name + " · 动态依赖无法静态解析");
                else if (spec.startsWith("./") || spec.startsWith("../")) {
                    if (spec.endsWith(".json")) return true;
                    String ref = spec.length() > 96 ? spec.substring(0, 96) + "…" : spec;
                    try {
                        Path target = resolve(file.getParent(), spec, 1);
                        if (target == null) warn(name + " · 未找到模块 " + ref);
                        else add(target, levels.get(file) + 1);
                    } catch (IOException | IllegalArgumentException e) {
                        warn(name + " · " + ref + " · " + e.getMessage());
                    }
                }
                return true;
            });
        }
    }
}
