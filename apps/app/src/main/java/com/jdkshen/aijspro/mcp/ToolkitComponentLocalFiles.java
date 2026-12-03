package com.jdkshen.aijspro.mcp;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Bounded, metadata-only inventory of the paths ToolchainStore.remove actually owns. */
public final class ToolkitComponentLocalFiles {
    private static final int MAX_ENTRIES = 256;
    private static final int MAX_METADATA_BYTES = 256 * 1024;
    private static final int MAX_TOTAL_METADATA_BYTES = 2 * 1024 * 1024;
    private ToolkitComponentLocalFiles() { }

    public static JSONObject inspect(File directory, String id) {
        List<String> versions = new ArrayList<>();
        List<String> temporary = new ArrayList<>();
        Budget budget = new Budget();
        String error = "";
        try {
            if (id == null || !id.matches("[a-z][a-z0-9-]{0,39}") || directory == null)
                throw new IOException("组件仓库参数无效");
            Path root = directory.toPath().toAbsolutePath().normalize();
            if (!hasSymlinkAncestor(root) && ordinaryDirectory(root)) {
                Path versionRoot = root.resolve("versions");
                if (ordinaryDirectory(versionRoot)) {
                    try (DirectoryStream<Path> children = Files.newDirectoryStream(versionRoot)) {
                        for (Path child : children) {
                            if (!budget.visit()) break;
                            if (!ordinaryDirectory(child)) continue;
                            JSONObject metadata = metadata(child.resolve(".toolchain.json"), budget);
                            // Deliberately matches removeLocked: a parseable owned id + directory version.
                            if (metadata != null && id.equals(metadata.optString("id", ""))
                                    && child.getFileName().toString().equals(metadata.optString("version", "")))
                                versions.add(child.getFileName().toString());
                            if (budget.truncated) break;
                        }
                    }
                }
                try (DirectoryStream<Path> children = Files.newDirectoryStream(root)) {
                    for (Path child : children) {
                        if (!budget.visit()) break;
                        String name = child.getFileName().toString();
                        // Reserved prefixes are the same ones cleanupTemporaryPathsLocked removes.
                        if (name.startsWith(".download-") || name.startsWith(".stage-")
                                || name.startsWith(".active-") && name.endsWith(".tmp")) {
                            // A reserved symbolic link is removed as a link, never traversed.
                            if (Files.exists(child, LinkOption.NOFOLLOW_LINKS)) temporary.add(name);
                        }
                    }
                }
            }
        } catch (Exception failure) { error = failure.getMessage() == null ? "本地清单读取失败" : failure.getMessage(); }
        Collections.sort(versions);Collections.sort(temporary);
        boolean removable = !versions.isEmpty() || !temporary.isEmpty();
        try {
            return new JSONObject().put("removable", removable).put("hasLocalFiles", removable)
                    .put("localVersions", new JSONArray(versions)).put("localTemporaryPaths", new JSONArray(temporary))
                    .put("localScanTruncated", budget.truncated).put("localScanError", error)
                    .put("localMetadataBytes", budget.bytes);
        } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    private static boolean ordinaryDirectory(Path path) {
        return !Files.isSymbolicLink(path) && Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS);
    }
    private static boolean hasSymlinkAncestor(Path path) {
        for (Path current = path; current != null; current = current.getParent())
            if (Files.isSymbolicLink(current)) return true;
        return false;
    }
    private static JSONObject metadata(Path path, Budget budget) {
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            long size = Files.size(path);
            if (size > MAX_METADATA_BYTES) return null; // The remover also rejects oversized metadata.
            if (size > MAX_TOTAL_METADATA_BYTES - budget.bytes) { budget.truncated = true;return null; }
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) size);
            try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[8192];int count;
                while ((count = input.read(buffer)) != -1) {
                    budget.bytes += count;
                    if (out.size() + count > MAX_METADATA_BYTES || budget.bytes > MAX_TOTAL_METADATA_BYTES) {
                        budget.truncated = true;return null;
                    }
                    out.write(buffer, 0, count);
                }
            }
            String json = new String(out.toByteArray(), StandardCharsets.UTF_8);
            if (!json.isEmpty() && json.charAt(0) == '\uFEFF') json = json.substring(1);
            return new JSONObject(json);
        } catch (Exception invalidOrChanging) { return null; }
    }
    private static final class Budget {
        int entries;
        int bytes;
        boolean truncated;
        boolean visit() { if (++entries > MAX_ENTRIES) { truncated = true;return false; }return true; }
    }
}
