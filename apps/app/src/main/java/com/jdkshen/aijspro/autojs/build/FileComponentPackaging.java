package com.jdkshen.aijspro.autojs.build;

import com.stardust.autojs.components.ComponentDescriptor;
import com.stardust.autojs.components.ComponentExport;
import com.stardust.autojs.components.ComponentBundledInstaller;
import com.stardust.autojs.components.ComponentMetadata;
import com.stardust.autojs.components.ComponentPluginAliases;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Exports verified file components for an independent APK's own private component root. */
public final class FileComponentPackaging {
    public static final String ASSETS_DIRECTORY = "aijs-components";
    private static final long SOURCE_BUDGET = 4L * 1024 * 1024;
    private static final int MAX_SOURCE_FILES = 2000;

    private FileComponentPackaging() { }

    /** An explicit array (including []) overrides static inference. Dynamic names must be declared. */
    public static Set<String> requestedIds(File project) throws IOException {
        return select(project).ids;
    }

    static final class Selection {
        final Set<String> ids;
        final boolean inferenceComplete;
        Selection(Set<String> ids, boolean complete) {
            this.ids = Collections.unmodifiableSet(ids);
            this.inferenceComplete = complete;
        }
    }

    private static Selection select(File project) throws IOException {
        return select(project, null);
    }

    static Selection select(File project, ScriptBuildDependencies plan) throws IOException {
        try {
            File config = project.isDirectory() ? new File(project, "project.json") : null;
            JSONObject json = config != null && config.isFile() ? new JSONObject(read(config, 1024 * 1024)) : new JSONObject();
            LinkedHashSet<String> ids = new LinkedHashSet<>();
            long[] budget = {0, 0, 0};
            if (json.has("components")) {
                Object raw = json.get("components");
                if (!(raw instanceof JSONArray)) throw new IOException("project.json components 必须是组件 id 数组");
                JSONArray declared = (JSONArray) raw;
                for (int index = 0; index < declared.length(); index++) {
                    Object value = declared.get(index);
                    if (!(value instanceof String)) throw new IOException("components 只能包含组件 id 字符串");
                    addId(ids, (String) value);
                }
            } else {
                JSONObject plugins = json.optJSONObject("plugins");
                if (plugins != null) {
                    java.util.Iterator<String> keys = plugins.keys();
                    while (keys.hasNext()) {
                        String name = keys.next();
                        if (Boolean.FALSE.equals(plugins.opt(name))) continue;
                        String id = ComponentPluginAliases.idForPackage(name);
                        if (id != null) ids.add(id);
                        else if ("org.autojs.autojspro.plugin.mlkit.ocr".equals(name)) ids.add("ocr");
                    }
                }
                if (plan == null) {
                    scan(project, ids, budget, 0);
                } else {
                    ids.addAll(plan.inferredComponents());
                    if (!plan.complete()) budget[2] = 1;
                }
                JSONObject features = json.optJSONObject("features");
                String mode = features == null ? "" : features.optString("builtInOCR");
                if ("disabled".equalsIgnoreCase(mode)) {
                    ids.remove("ocr");
                } else if ("with-default-models".equals(mode) || "with-slim-models".equals(mode)
                        || "with-models".equals(mode)) {
                    ids.add("ocr");
                }
            }
            JSONObject optimization = json.optJSONObject("optimization");
            if (optimization != null && optimization.optBoolean("removeOcr", false)) ids.remove("ocr");
            return new Selection(ids, budget[2] == 0);
        } catch (org.json.JSONException malformed) {
            throw new IOException("项目组件声明无法解析", malformed);
        }
    }

    private static void addId(Set<String> ids, String value) throws IOException {
        String id = ComponentPluginAliases.idForPackage(value);
        if (id == null) id = value;
        if (!ComponentMetadata.isSafeName(id) || id.contains("..")) throw new IOException("不合法的组件 id：" + value);
        ids.add(id);
        if (ids.size() > 64) throw new IOException("声明组件超过 64 个");
    }

    private static void scan(File directory, Set<String> ids, long[] budget, int depth) throws IOException {
        if (depth > 16 || budget[2] != 0) { budget[2] = 1;return; }
        if (directory.isFile()) { scanSource(directory, ids, budget);return; }
        File[] children = directory.listFiles();
        if (children == null) return;
        for (File file : children) {
            String name = file.getName();
            if (file.isDirectory()) {
                if (name.startsWith(".") || name.equals("node_modules") || name.equals("build")
                        || name.equals("APK输出")) continue;
                if (!file.getCanonicalPath().startsWith(directory.getCanonicalPath() + File.separator)) {
                    throw new IOException("组件静态检查拒绝目录外符号链接：" + file);
                }
                scan(file, ids, budget, depth + 1);
            } else if (name.endsWith(".js") || name.endsWith(".mjs") || name.endsWith(".cjs")) {
                scanSource(file, ids, budget);
                if (budget[2] != 0) return;
            }
        }
    }

    private static void scanSource(File file, Set<String> ids, long[] budget) throws IOException {
        if (++budget[0] > MAX_SOURCE_FILES || (budget[1] += file.length()) > SOURCE_BUDGET) { budget[2] = 1;return; }
        String text = read(file, SOURCE_BUDGET);
        for (String id : ComponentPluginAliases.knownIds()) {
            String name = ComponentPluginAliases.packageForId(id);
            if (text.contains("'" + name + "'") || text.contains("\"" + name + "\"")
                    || text.contains("`" + name + "`")) ids.add(id);
            if (text.matches("(?s).*(?:\\bplugins|\\$plugins)\\s*\\.\\s*load\\s*\\(\\s*['\"]" + id + "['\"]\\s*\\).*")) ids.add(id);
        }
        if (text.contains("$ocr") || text.matches("(?s).*require\\s*\\(\\s*['\"]ocr['\"]\\s*\\).*")) ids.add("ocr");
    }

    /** Only declared hashed payload files are exported; READY and private registry markers stay private. */
    public static JSONObject stage(File componentRoot, File project, File workspace) throws IOException {
        return stage(componentRoot, select(project), workspace);
    }

    static JSONObject stage(File componentRoot, Selection selected, File workspace) throws IOException {
        Set<String> ids = selected.ids;
        File destination = new File(workspace, "assets/" + ASSETS_DIRECTORY);
        // A reusable template must never inject another project's component declaration.
        if (destination.exists()) throw new IOException("模板包含未经当前项目声明的组件目录：" + destination);
        if (ids.isEmpty()) {
            try { return new JSONObject().put("components", new JSONArray()).put("inferenceComplete", selected.inferenceComplete); }
            catch (org.json.JSONException impossible) { throw new IOException(impossible); }
        }
        if (!destination.mkdirs()) throw new IOException("无法建立组件产物目录：" + destination);
        try {
            JSONArray records = new JSONArray();
            for (String id : ids) {
                ComponentDescriptor descriptor = ComponentExport.verifiedActive(componentRoot, id);
                ComponentMetadata metadata = descriptor.metadata();
                if (metadata.files().isEmpty()) throw new IOException("组件缺少逐文件 SHA 清单，无法可靠随包：" + id);
                File zip = new File(destination, id + ".zip");
                try (ZipOutputStream output = new ZipOutputStream(new FileOutputStream(zip))) {
                    writeEntry(output, descriptor.versionDir(), "component.json", null);
                    List<String> names = new ArrayList<>(metadata.files().keySet());
                    Collections.sort(names);
                    for (String name : names) writeEntry(output, descriptor.versionDir(), name, metadata.sha256Of(name));
                }
                checkArchiveSize(zip.length());
                records.put(new JSONObject().put("id", id).put("version", descriptor.version())
                        .put("versionCode", metadata.versionCode()).put("asset", ASSETS_DIRECTORY + "/" + id + ".zip")
                        .put("sizeBytes", zip.length()).put("sha256", sha256(zip)).put("abi", descriptor.manifest().nativeAbi));
            }
            JSONObject manifest = new JSONObject().put("schema", 1).put("components", records);
            try (FileOutputStream output = new FileOutputStream(new File(destination, "manifest.json"))) {
                output.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
            }
            // Extra diagnostics are returned to the build report, not added to the runtime manifest.
            return new JSONObject(manifest.toString()).put("inferenceComplete", selected.inferenceComplete);
        } catch (Exception failure) {
            throw failure instanceof IOException ? (IOException) failure : new IOException("文件组件随包失败：" + failure.getMessage(), failure);
        }
    }

    static void checkArchiveSize(long bytes) throws IOException {
        if (bytes <= 0 || bytes > ComponentBundledInstaller.MAX_ARCHIVE_BYTES) {
            throw new IOException("随包组件 ZIP 超过恢复器大小限制：" + bytes);
        }
    }

    /** Check final produced libraries, rather than assuming project.json requested ABIs were produced. */
    public static void verifyProducedAbis(File workspace, JSONObject staged) throws IOException {
        JSONArray components = staged.optJSONArray("components");
        if (components == null || components.length() == 0) return;
        LinkedHashSet<String> produced = new LinkedHashSet<>();
        File[] abiDirs = new File(workspace, "lib").listFiles();
        if (abiDirs != null) for (File dir : abiDirs) if (dir.isDirectory()) {
            File[] files = dir.listFiles();
            if (files != null) for (File file : files) if (file.isFile() && file.getName().endsWith(".so")) { produced.add(dir.getName());break; }
        }
        for (int i = 0; i < components.length(); i++) {
            JSONObject component = components.optJSONObject(i);
            if (component == null) continue;
            String abi = component.optString("abi", "");
            if (!abi.isEmpty() && (produced.size() != 1 || !produced.contains(abi))) {
                throw new IOException("组件 " + component.optString("id") + " 仅支持 " + abi + "，实际产物 ABI=" + produced
                        + "；请将项目目标架构设为 " + abi);
            }
        }
    }

    private static void writeEntry(ZipOutputStream output, File root, String relative, String expected) throws Exception {
        File file = new File(root, relative);
        if (!file.getCanonicalPath().startsWith(root.getCanonicalPath() + File.separator)
                || !file.isFile() || relative.startsWith("/") || relative.contains("\\")) {
            throw new IOException("组件文件越界或缺失：" + relative);
        }
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        ZipEntry entry = new ZipEntry(relative);entry.setTime(0);output.putNextEntry(entry);
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[65536];int count;
            while ((count = input.read(buffer)) >= 0) { output.write(buffer, 0, count);digest.update(buffer, 0, count); }
        }
        output.closeEntry();
        if (expected != null && !hex(digest.digest()).equalsIgnoreCase(expected)) {
            throw new IOException("组件文件 SHA 不匹配，停止打包：" + relative);
        }
    }

    static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[65536];int count;
            while ((count = input.read(buffer)) >= 0) digest.update(buffer, 0, count);
        }
        return hex(digest.digest());
    }
    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return result.toString();
    }
    private static String read(File file, long max) throws IOException {
        if (file.length() > max) throw new IOException("文件超过读取预算：" + file);
        try (FileInputStream input = new FileInputStream(file);ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];int count;
            while ((count = input.read(buffer)) >= 0) {
                if (output.size() + count > max) throw new IOException("文件超过读取预算：" + file);
                output.write(buffer, 0, count);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
