package com.jdkshen.aijspro.mcp;

import com.stardust.autojs.components.ComponentArchive;
import com.stardust.autojs.components.ComponentAtomicFiles;
import com.stardust.autojs.components.ComponentAutoProvisioner;
import com.stardust.autojs.components.ComponentDownloader;
import com.stardust.autojs.components.ComponentException;
import com.stardust.autojs.components.ComponentInstaller;
import com.stardust.autojs.components.ComponentMetadata;
import com.stardust.autojs.components.ComponentProvisionState;
import com.stardust.autojs.components.ComponentStore;
import com.stardust.autojs.components.ComponentTransaction;
import com.stardust.autojs.components.ComponentUseLease;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/** Explicit user removal, kept in the host rather than in independently packaged engines. */
public final class ToolkitFileComponentRemover {
    private static final String REMOVAL_MARKER = ".removed-by-manager";
    private ToolkitFileComponentRemover() { }

    // Shared with MCP validation. Leading dots denote internal directories/locks;
    // even "." is accepted by the lower-level version-name pattern.
    static boolean isPublicComponentId(String id) {
        return ComponentMetadata.isSafeName(id) && !id.startsWith(".");
    }

    /**
     * Lock order: runtime -> target auto -> download -> install. All acquisitions are nonblocking.
     * The installer/downloader use the same files, so overlapping in-process FileLocks are busy too.
     * Keep every lock inode: deleting a locked directory would let another process lock a new inode.
     */
    static JSONObject remove(File requestedRoot, String id, Runnable clearLocalSession) {
        if (!isPublicComponentId(id)) {
            throw error("COMPONENT_BAD_ID", id, requestedRoot, "组件 id 无效", null);
        }
        try {
            File root = checkedRoot(requestedRoot);
            File target = new File(root, id);
            ordinaryDirectory(target, false, id);
            safeLock(new File(root, ".runtime.lock"), id);
            safeLock(new File(target, ".auto.lock"), id);
            safeLock(ComponentDownloader.lockFile(root), id);
            safeLock(ComponentStore.lockFile(root), id);
            ComponentUseLease.Lease runtime = ComponentUseLease.tryExclusiveForGc(root);
            if (runtime == null) {
                throw error("COMPONENT_IN_USE", id, target,
                        "文件组件已被当前或其它应用进程加载，请停止脚本并重启 AI.js Pro 后再删除", null);
            }
            try (ComponentUseLease.Lease ignored = runtime) {
                ComponentProvisionState.Lease auto = ComponentProvisionState.tryAcquire(root, id);
                if (auto == null) throw busy(id, target);
                try (ComponentProvisionState.Lease autoLease = auto;
                     ComponentInstaller.RemovalLock download = ComponentDownloader.acquireRemovalLock(root)) {
                    if (download == null) throw busy(id, target);
                    try (ComponentInstaller.RemovalLock install = ComponentInstaller.acquireRemovalLock(root)) {
                        if (install == null) throw busy(id, target);
                        return removeLocked(root, target, id, clearLocalSession, autoLease);
                    }
                }
            }
        } catch (ComponentException known) {
            throw known;
        } catch (Exception failure) {
            throw error("COMPONENT_REMOVE_FAILED", id, requestedRoot,
                    "删除未完成，请刷新组件列表查看实际状态：" + failure.getMessage(), failure);
        }
    }

    private static JSONObject removeLocked(File root, File target, String id, Runnable clearLocalSession,
                                          ComponentProvisionState.Lease autoLease) throws Exception {
        ordinaryDirectory(target, true, id);
        List<String> versions = new ArrayList<>(ComponentStore.versionNames(root, id));
        List<File> ownedCaches = new ArrayList<>();
        int retainedCaches = 0;
        File[] rootFiles = root.listFiles();
        if (rootFiles == null) throw new IOException("无法读取组件根目录");
        for (File file : rootFiles) {
            String name = file.getName();
            if (!name.startsWith(".download-" + id + "-")
                    || !(name.endsWith(".zip") || name.endsWith(".part"))) continue;
            // id and version can both contain '-', so a filename prefix does NOT prove ownership.
            String owner = cacheOwner(file);
            if (id.equals(owner)) {
                ownedCaches.add(file);
                if (name.endsWith(".part")) {
                    File identity = new File(file.getPath() + ".identity");
                    if (Files.exists(identity.toPath(), LinkOption.NOFOLLOW_LINKS)) ownedCaches.add(identity);
                }
            } else if (owner == null) retainedCaches++;
        }
        File[] children = target.listFiles();
        if (children == null) throw new IOException("无法读取组件目录");
        long[] removedBytes = {0};
        int removedEntries = 0;
        ComponentTransaction.removeLocked(root, id);
        Files.deleteIfExists(new File(target, REMOVAL_MARKER).toPath());
        // Unpublish first: a crash or IO failure must not leave an active pointer into partial files.
        File active = ComponentStore.activeFile(root, id);
        if (Files.exists(active.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            deleteOwned(active.toPath(), root.toPath(), removedBytes);
            removedEntries++;
        }
        if (clearLocalSession != null) clearLocalSession.run();
        ComponentAutoProvisioner.Status idle = new ComponentAutoProvisioner.Status();
        idle.id = id;
        idle.updatedAt = System.currentTimeMillis();
        ComponentProvisionState.write(root, id, idle.toJson(), autoLease);
        for (File child : children) {
            String name = child.getName();
            if (name.equals(".auto.lock") || name.equals(ComponentProvisionState.STATUS_FILE)
                    || name.equals(ComponentStore.ACTIVE_MARKER) || name.equals(REMOVAL_MARKER)) continue;
            deleteOwned(child.toPath(), root.toPath(), removedBytes);
            removedEntries++;
        }
        for (File cache : ownedCaches) deleteOwned(cache.toPath(), root.toPath(), removedBytes);
        ComponentAtomicFiles.writeText(new File(target, REMOVAL_MARKER), id);
        JSONArray warnings = new JSONArray();
        if (retainedCaches > 0) warnings.put("保留 " + retainedCaches
                + " 个身份无法确认的下载缓存，避免删除名称相似的其它组件断点");
        return new JSONObject().put("id", id).put("installed", false)
                .put("removed", removedEntries > 0 || !ownedCaches.isEmpty())
                .put("removedCount", versions.size()).put("removedVersions", new JSONArray(versions))
                .put("removedEntryCount", removedEntries).put("removedBytes", removedBytes[0])
                .put("cacheRemovedCount", ownedCaches.size()).put("cacheRetainedCount", retainedCaches)
                .put("autoStatus", idle.toJson()).put("warnings", warnings)
                .put("restartMayBeRequired", false);
    }

    /** Physical payload, including malformed/inactive entries, excluding only known manager metadata. */
    public static boolean hasLocalFiles(File root, String id) {
        if (root == null || !isPublicComponentId(id)) return false;
        File dir = new File(root, id);
        if (!Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) return false;
        File[] files = dir.listFiles();
        if (files == null) return false;
        for (File file : files) {
            String name = file.getName();
            if (!name.equals(".auto.lock") && !name.equals(ComponentProvisionState.STATUS_FILE) && !name.equals(REMOVAL_MARKER)) return true;
        }
        return false;
    }

    /** Hide only our completed removal shells; never hide a pre-existing broken component. */
    public static boolean isRemovalShell(File root, String id) {
        if (root == null || !isPublicComponentId(id)) return false;
        try {
            File dir = new File(root, id);
            if (!Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) return false;
            File marker = new File(dir, REMOVAL_MARKER);
            if (!Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS) || marker.length() != id.length()
                    || !id.equals(new String(Files.readAllBytes(marker.toPath()), StandardCharsets.UTF_8))) return false;
            File statusFile = new File(dir, ComponentProvisionState.STATUS_FILE);
            if (!Files.isRegularFile(statusFile.toPath(), LinkOption.NOFOLLOW_LINKS)) return false;
            JSONObject status = ComponentProvisionState.read(root, id);
            if (status == null || !"idle".equals(status.optString("state")) || status.optBoolean("installed", true)
                    || ComponentProvisionState.isBusy(root, id)) return false;
            File[] files = dir.listFiles();
            if (files == null) return false;
            for (File file : files) {
                String name = file.getName();
                if (!name.equals(".auto.lock") && !name.equals(ComponentProvisionState.STATUS_FILE) && !name.equals(REMOVAL_MARKER)) return false;
            }
            return true;
        } catch (Exception invalid) { return false; }
    }

    private static String cacheOwner(File file) {
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            byte[] bytes = ComponentArchive.readZipEntry(file, "component.json", 64 * 1024);
            ComponentMetadata metadata = ComponentMetadata.parse(new String(bytes, StandardCharsets.UTF_8));
            String expected = ".download-" + metadata.id() + "-" + metadata.version();
            return file.getName().equals(expected + ".zip") || file.getName().equals(expected + ".part") ? metadata.id() : null;
        } catch (Exception invalidOrIncomplete) {
            return null;
        }
    }

    private static File checkedRoot(File root) throws IOException {
        if (root == null || root.getParentFile() == null || !ComponentStore.ROOT_DIR.equals(root.getName())) {
            throw new IOException("删除范围必须是应用私有 components 目录");
        }
        ordinaryDirectory(root, false, null);
        if (!root.isDirectory() && !root.mkdirs() && !root.isDirectory()) throw new IOException("无法创建组件根目录");
        File resolved = root.getCanonicalFile();
        ordinaryDirectory(resolved, true, null);
        return resolved;
    }

    private static void ordinaryDirectory(File dir, boolean required, String id) throws IOException {
        if (Files.isSymbolicLink(dir.toPath())
                || Files.exists(dir.toPath(), LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw error("COMPONENT_UNSAFE_PATH", id, dir, "组件目录是符号链接或不是普通目录，未删除", null);
        }
        if (required && !Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) throw new IOException("组件目录不存在");
    }

    private static void safeLock(File file, String id) {
        if (Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw error("COMPONENT_UNSAFE_PATH", id, file, "组件锁文件不是普通文件，未删除", null);
        }
    }

    private static void deleteOwned(Path path, Path root, long[] removedBytes) throws IOException {
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.startsWith(root) || normalized.equals(root)) throw new IOException("删除目标越出组件目录");
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        // walkFileTree does not follow symlinks: delete links themselves, never their targets.
        Files.walkFileTree(path, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (attrs.isRegularFile()) removedBytes[0] += attrs.size();
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static ComponentException busy(String id, File path) {
        return error("COMPONENT_BUSY", id, path, "组件正在下载、安装或清理，请等待完成后再删除", null);
    }
    private static ComponentException error(String code, String id, File path, String text, Throwable cause) {
        return new ComponentException(code, id, path == null ? null : path.getAbsolutePath(), text, cause);
    }
}
