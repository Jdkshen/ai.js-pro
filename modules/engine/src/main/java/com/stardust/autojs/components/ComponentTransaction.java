package com.stardust.autojs.components;

import com.stardust.autojs.components.ComponentDownloader.Catalog.Entry;
import com.stardust.autojs.components.ComponentDownloader.Result;
import com.stardust.autojs.components.ComponentRelease.Trust;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.stardust.autojs.components.ComponentRelease.error;

/**
 * One commit point for all authenticated releases in this installation. Published version
 * directories are immutable. Before the snapshot rename only the old group is visible.
 * After it the new group is visible even when legacy marker projection is interrupted.
 * The previous set is pinned for one explicit compare-and-swap rollback.
 */
public final class ComponentTransaction {
    private static final String SNAPSHOT = ".releases.json";
    private static final int MAX_METADATA = 2 * 1024 * 1024;
    private ComponentTransaction() { }

    static final class Snapshot {
        final String revision;
        final String previousRevision;
        final String owner;
        final Map<String, ComponentRelease> current;
        final Map<String, ComponentRelease> previous;
        // Once taken over, a component remains signed-only even after deactivation and GC.
        final Set<String> managed;

        Snapshot(String revision, String previousRevision, String owner, Map<String, ComponentRelease> current,
                 Map<String, ComponentRelease> previous, Set<String> managed) {
            this.revision = revision;
            this.previousRevision = previousRevision;
            this.owner = owner;
            this.current = current;
            this.previous = previous;
            this.managed = new LinkedHashSet<>(managed);
            this.managed.addAll(current.keySet());
        }

        Snapshot advance(String id, Map<String, ComponentRelease> next) {
            return new Snapshot(UUID.randomUUID().toString(), revision, id, next, current, managed);
        }

        boolean requiresSignature(String id, Trust trust) {
            return managed.contains(id) || trust.required(id);
        }

        String version(String id) {
            ComponentRelease r = current.get(id);
            return r == null ? null : r.version;
        }

        boolean retained(String id, String version) {
            ComponentRelease r = previous.get(id);
            return r != null && r.version.equals(version);
        }

        private JSONArray encode(Map<String, ComponentRelease> releases) throws Exception {
            JSONArray array = new JSONArray();
            for (ComponentRelease r : releases.values()) array.put(new JSONObject(r.record));
            return array;
        }

        void commit(File root) {
            try {
                JSONObject document = new JSONObject();
                document.put("schema", 1);
                document.put("revision", revision);
                document.put("previousRevision", previousRevision);
                document.put("managed", new JSONArray(managed));
                document.put("owner", owner);
                document.put("current", encode(current));
                document.put("previous", encode(previous));
                String json = document.toString();
                if (json.getBytes(StandardCharsets.UTF_8).length > MAX_METADATA) throw error("GROUP_LIMIT", owner);
                ComponentAtomicFiles.writeText(new File(root, SNAPSHOT), json);
            } catch (ComponentException known) {
                throw known;
            } catch (Exception bad) {
                throw new ComponentException("COMPONENT_GROUP_COMMIT", "无法写入组件激活记录", bad);
            }
        }
    }

    private static Map<String, ComponentRelease> records(JSONArray array) throws Exception {
        Map<String, ComponentRelease> map = new LinkedHashMap<>();
        for (int i = 0; i < array.length(); i++) {
            ComponentRelease row = new ComponentRelease(array.getJSONObject(i));
            if (map.put(row.id, row) != null) throw error("GROUP_CORRUPT", row.id);
        }
        return map;
    }

    static Snapshot snapshot(File root) {
        File file = new File(root, SNAPSHOT);
        if (root == null || !file.exists()) {
            return new Snapshot("", "", "", Collections.emptyMap(), Collections.emptyMap(), Collections.emptySet());
        }
        try {
            JSONObject json = new JSONObject(new String(ComponentArchive.readFile(file, MAX_METADATA), StandardCharsets.UTF_8));
            if (json.getInt("schema") != 1) throw error("GROUP_CORRUPT", "未知记录格式");
            String revision = json.getString("revision");
            Map<String, ComponentRelease> previous = records(json.getJSONArray("previous"));
            // Original schema 1 kept the previous records but not their revision. Bind that
            // target to this exact commit until it is superseded by a newly written snapshot.
            String prior = json.has("previousRevision") ? json.getString("previousRevision")
                    : previous.isEmpty() ? "" : "legacy-" + revision;
            if (revision.isEmpty() || (!previous.isEmpty() && (prior.isEmpty() || prior.equals(revision)))) {
                throw error("GROUP_CORRUPT", "无效的快照修订号");
            }
            Set<String> managed = new LinkedHashSet<>();
            if (json.has("managed")) {
                JSONArray ids = json.getJSONArray("managed");
                for (int i = 0; i < ids.length(); i++) managed.add(ids.getString(i));
            }
            return new Snapshot(revision, prior, json.getString("owner"),
                    records(json.getJSONArray("current")), previous, managed);
        } catch (Exception bad) {
            // A corrupt snapshot cannot safely be replaced by per-ID projections.
            throw new ComponentException("COMPONENT_GROUP_CORRUPT", "组件激活记录不可读，保留文件供恢复", bad);
        }
    }

    static void requireLegacy(File root, String id) {
        requireLegacy(root, id, Trust.HOST);
    }

    static void requireLegacy(File root, String id, Trust trust) {
        if (snapshot(root).managed.contains(id)
                || (trust.required(id) && !root.getName().matches("\\.prepare-[0-9a-f-]{36}"))) {
            throw error("SIGNATURE_REQUIRED", id + " 必须按签名组件更新");
        }
    }

    /** Verify the running host's current revocations even for an offline load after an app update. */
    static void checkPublisher(File root, String id, String version) {
        checkPublisher(root, id, version, Trust.HOST);
    }

    static void checkPublisher(File root, String id, String version, Trust trust) {
        Snapshot state = snapshot(root);
        ComponentRelease r = state.current.get(id);
        if (r == null && !state.requiresSignature(id, trust)) return;
        if (r == null || !r.version.equals(version)) throw error("SIGNATURE_REQUIRED", id);
        checkPublisher(state, r, new HashSet<>(), trust);
    }

    private static void checkPublisher(Snapshot state, ComponentRelease r, Set<String> visited, Trust trust) {
        if (!visited.add(r.id)) return;
        trust.verify(r);
        for (String id : r.dependencies.keySet()) {
            ComponentRelease child = state.current.get(id);
            if (child == null || !r.dependencies.get(id).includes(child.versionCode)) {
                throw error("DEPENDENCY_CONFLICT", id);
            }
            checkPublisher(state, child, visited, trust);
        }
    }

    /** Component detail source indication. No catalog claims are trusted before activation. */
    public static String sourceLabel(File root, ComponentDescriptor descriptor) {
        Snapshot state = snapshot(root);
        ComponentRelease r = state.current.get(descriptor.id());
        if (state.requiresSignature(descriptor.id(), Trust.HOST)) {
            if (r == null || !r.version.equals(descriptor.version())) return "缺少所需的发布者签名";
            try { checkPublisher(root, descriptor.id(), descriptor.version()); }
            catch (ComponentException bad) { return "发布者校验失败 · " + bad.code; }
            return "已验签 · " + r.publisher + "/" + r.keyId;
        }
        if ("source=zip".equals(descriptor.readySource())) return "手动导入 · 未验签";
        if (OnDemandAssets.supported(descriptor.id())) return "内置资源锁";
        if ("source=download".equals(descriptor.readySource())) return "目录下载 · SHA-256 校验";
        return "本地组件";
    }

    static Result download(File root, ComponentCatalogSources.Candidate candidate, String abi, int app,
                           ComponentDownloader.ProgressListener listener, Trust trust) {
        long start = System.currentTimeMillis();
        List<Entry> order = ComponentRelease.plan(candidate, trust, abi, app);
        String id = candidate.entry.id;
        Snapshot before = snapshot(root);
        List<String> messages = new ArrayList<>();
        String group = ".prepare-" + UUID.randomUUID();
        File work = new File(root, group);
        // Hold a per-stage lease across network work. A second process must not clean a live stage.
        ComponentProvisionState.Lease lease = ComponentProvisionState.tryAcquire(root, group);
        if (lease == null) throw error("GROUP_BUSY", id);
        long transferred = 0;
        try {
            long total = 0;
            for (Entry entry : order) total += entry.sizeBytes;
            if (!ComponentDownloader.hasEnoughDownloadSpace(root.getUsableSpace(), total)) {
                return Result.fail(id, candidate.entry.version, ComponentDownloader.CODE_DISK_FULL,
                        "签名组件组预留空间不足", "释放空间后重试", start, messages);
            }
            long completed = 0;
            for (Entry entry : order) {
                ComponentCancellation.check();
                Result last = null;
                List<String> attachments = entry.resolvedDownloadUrls(ComponentDownloader.baseUrlOf(candidate.catalogUrl));
                int remaining = attachments.size();
                for (String url : attachments) {
                    ComponentCancellation.check();
                    ComponentDownloader.Request request = ComponentDownloader.Request.of(entry.id, entry.version,
                            url, entry.sha256, entry.sizeBytes).versionCode(entry.versionCode)
                            .deviceAbi(abi).appVersionCode(app).route(--remaining > 0);
                    // Progress includes previously retained chunks. Result.bytes only counts new bytes.
                    final long offset = completed;
                    final long expected = total;
                    last = ComponentDownloader.downloadInto(work, root, request,
                            listener == null ? null : (read, ignored) -> listener.onProgress(offset + read, expected));
                    if (last.ok) transferred += last.bytes;
                    if (last.ok || !ComponentDownloader.canSwitchRoute(last.error)) break;
                    messages.add(entry.id + " 附件下载失败：" + last.error);
                }
                if (last == null || !last.ok) {
                    if (last == null) throw error("GROUP_DOWNLOAD", entry.id);
                    return Result.failWith(id, candidate.entry.version, last.error, entry.id + " " + last.message,
                            last.hint, transferred + last.bytes, false, start, last.warnings);
                }
                completed += entry.sizeBytes;
            }
            List<ComponentRelease> releases = new ArrayList<>();
            for (Entry e : order) releases.add(e.release);
            activate(root, work, id, releases, before.revision, abi, app, trust, stage -> { });
            ComponentDownloader.releaseCommittedZips(root, order, messages);
            messages.add("已验签并激活 " + order.size() + " 项，发布者 " + candidate.entry.release.publisher);
            return Result.ok(id, candidate.entry.version,
                    ComponentStore.versionDir(root, id, candidate.entry.version),
                    transferred, true, false, start, messages, candidate.entry.versionCode);
        } finally {
            lease.close();
            ComponentArchive.deleteRecursively(work);
        }
    }

    interface Checkpoint { void reached(String stage); }

    static void activate(File root, File work, String owner, List<ComponentRelease> group,
                         String revision, String abi, int app, Trust trust, Checkpoint probe) {
        ComponentInstaller.withInstallLock(root, () -> {
            Snapshot old = snapshot(root);
            if (!old.revision.equals(revision)) throw error("GROUP_CONFLICT", "等待下载期间组件组已变更");
            Map<String, ComponentRelease> next = new LinkedHashMap<>(old.current);
            boolean changed = false;
            for (ComponentRelease r : group) {
                trust.verify(r);
                r.compatible(abi, app);
                ComponentRelease prior = old.current.get(r.id);
                if (prior != null) {
                    if (prior.versionCode > r.versionCode || !prior.publisher.equals(r.publisher)
                            || (prior.versionCode == r.versionCode && !prior.sha256.equals(r.sha256))) {
                        throw error("GROUP_DOWNGRADE", r.id + " 降级或同版本替换必须拒绝");
                    }
                } else {
                    ComponentDescriptor legacy = ComponentStore.activeOrNull(root, r.id);
                    if (ComponentInstaller.newer(legacy, r.version, r.versionCode)) {
                        throw error("GROUP_DOWNGRADE", r.id);
                    }
                }
                if (prior == null || !prior.signature.equals(r.signature)) changed = true;
                next.put(r.id, r);
                verifyFiles(work, r);
            }
            validateSet(next, trust, abi, app);
            probe.reached("verified");
            for (ComponentRelease r : group) {
                ComponentCancellation.check();
                File target = ComponentStore.versionDir(root, r.id, r.version);
                File staged = ComponentStore.versionDir(work, r.id, r.version);
                if (!target.getParentFile().isDirectory() && !target.getParentFile().mkdirs()) {
                    throw error("GROUP_STAGE", r.id);
                }
                if (target.exists()) {
                    // Never repair in place, even on explicit retry: the old directory may be mapped.
                    verifyFiles(root, r);
                    if (!ComponentIntegrity.sameInventory(target, staged)) throw error("GROUP_IMMUTABLE", r.id);
                } else if (!staged.renameTo(target)) {
                    throw error("GROUP_STAGE", r.id + " 版本目录提交失败");
                }
                probe.reached("moved:" + r.id);
            }
            if (!changed) return null;
            ComponentCancellation.check();
            Snapshot committed = old.advance(owner, next);
            committed.commit(root);
            probe.reached("committed");
            project(root, committed);
            return null;
        });
    }

    /** Immutable preview. The caller must return the instance it inspected, even for an unchanged root. */
    public static final class RollbackPlan {
        public final String owner, currentRevision, targetRevision;
        public final Map<String, String> currentVersions, targetVersions;
        private final Snapshot observed;

        private RollbackPlan(Snapshot state) {
            observed = state;
            owner = state.owner;
            currentRevision = state.revision;
            targetRevision = state.previousRevision;
            currentVersions = versions(state.current);
            targetVersions = versions(state.previous);
        }

        private static Map<String, String> versions(Map<String, ComponentRelease> releases) {
            Map<String, String> versions = new LinkedHashMap<>();
            for (ComponentRelease r : releases.values()) versions.put(r.id, r.version);
            return Collections.unmodifiableMap(versions);
        }

        private boolean matches(Snapshot state) {
            return owner.equals(state.owner) && currentRevision.equals(state.revision)
                    && targetRevision.equals(state.previousRevision)
                    && sameReleases(observed.current, state.current)
                    && sameReleases(observed.previous, state.previous);
        }
    }

    private static boolean sameReleases(Map<String, ComponentRelease> a, Map<String, ComponentRelease> b) {
        if (!a.keySet().equals(b.keySet())) return false;
        for (ComponentRelease r : a.values()) {
            ComponentRelease other = b.get(r.id);
            if (!r.signature.equals(other.signature) || !Arrays.equals(r.canonical(), other.canonical())) return false;
        }
        return true;
    }

    static RollbackPlan rollbackPlan(File root, String id) {
        Snapshot state = snapshot(root);
        if (!state.owner.equals(id) || !state.current.containsKey(id)
                || !state.current.keySet().equals(state.previous.keySet())
                || sameReleases(state.current, state.previous)) {
            throw error("ROLLBACK_CONFLICT", id + " 没有成员一致且可回滚的上一组");
        }
        return new RollbackPlan(state);
    }

    /** Version-only callers cannot disambiguate changes to dependencies alone. */
    static void rollback(File root, String id, String expectedCurrent, String targetVersion,
                         String abi, int app, Trust trust) {
        RollbackPlan plan = rollbackPlan(root, id);
        if (!plan.currentVersions.get(id).equals(expectedCurrent)
                || !plan.targetVersions.get(id).equals(targetVersion) || targetVersion.equals(expectedCurrent)) {
            throw error("ROLLBACK_CONFLICT", id + " 当前版本或上次激活版本不匹配");
        }
        rollback(root, plan, abi, app, trust);
    }

    static ComponentDescriptor rollback(File root, RollbackPlan plan, String abi, int app, Trust trust) {
        // Same lease/lock order as GC. Keep the exclusive lease until the projection is complete.
        try (ComponentUseLease.Lease lease = ComponentUseLease.tryExclusiveForGc(root)) {
            if (lease == null) throw error("GROUP_BUSY", "组件仍在使用，无法回滚");
            return ComponentInstaller.withInstallLock(root, () -> {
                Snapshot old = snapshot(root);
                if (plan == null || !plan.matches(old)) {
                    throw error("ROLLBACK_CONFLICT", "组件当前组或目标组已变更，请重新核对");
                }
                validateSet(old.previous, trust, abi, app);
                List<ComponentProvisionState.Lease> holds = new ArrayList<>();
                try {
                    for (ComponentRelease target : old.previous.values()) {
                        ComponentProvisionState.Lease hold = ComponentProvisionState.tryAcquire(root, target.id);
                        if (hold == null) throw error("GROUP_BUSY", target.id + " 正在更新");
                        holds.add(hold);
                        if (old.current.get(target.id).dataSchema != target.dataSchema) {
                            throw error("ROLLBACK_SCHEMA", target.id + " 数据格式不兼容");
                        }
                        verifyFiles(root, target);
                    }
                    ComponentCancellation.check();
                    Snapshot restored = old.advance(plan.owner, old.previous);
                    restored.commit(root);
                    project(root, restored);
                    return ComponentStore.requireActive(root, plan.owner);
                } finally {
                    for (ComponentProvisionState.Lease hold : holds) hold.close();
                }
            });
        }
    }

    private static void validateSet(Map<String, ComponentRelease> map, Trust trust, String abi, int app) {
        Set<String> done = new HashSet<>();
        for (ComponentRelease release : map.values()) {
            trust.verify(release);
            release.compatible(abi, app);
            checkDeps(map, release, new HashSet<>(), done);
        }
    }

    private static void checkDeps(Map<String, ComponentRelease> map, ComponentRelease r,
                                  Set<String> path, Set<String> done) {
        if (done.contains(r.id)) return;
        if (!path.add(r.id) || path.size() > ComponentRelease.MAX_GROUP) throw error("DEPENDENCY_CYCLE", r.id);
        for (Map.Entry<String, ComponentRelease.Range> dep : r.dependencies.entrySet()) {
            ComponentRelease resolved = map.get(dep.getKey());
            if (resolved == null || !dep.getValue().includes(resolved.versionCode)) {
                throw error("DEPENDENCY_CONFLICT", r.id + " 依赖与激活集合冲突 " + dep.getKey());
            }
            checkDeps(map, resolved, path, done);
        }
        path.remove(r.id);
        done.add(r.id);
    }

    private static void verifyFiles(File root, ComponentRelease r) {
        File dir = ComponentStore.versionDir(root, r.id, r.version);
        try {
            if (!dir.getCanonicalFile().equals(new File(root.getCanonicalFile(), r.id + "/" + r.version))
                    || !ComponentInstaller.verifiedDirectory(dir, r.id, r.version)
                    || !r.sha256.equals(ComponentArchive.readText(new File(dir, ComponentInstaller.ARCHIVE_SHA_MARKER)))) {
                throw error("GROUP_INTEGRITY", r.id);
            }
            ComponentMetadata metadata = ComponentDescriptor.read(dir).metadata();
            String abi = metadata.manifest().nativeAbi;
            if (metadata.versionCode() != r.versionCode || metadata.minAppVersion() != r.minAppVersion
                    || (!abi.isEmpty() && !r.abi.equals(abi))) throw error("GROUP_METADATA", r.id);
        } catch (IOException bad) {
            throw new ComponentException("COMPONENT_GROUP_INTEGRITY", r.id, bad);
        }
    }

    private static void project(File root, Snapshot state) {
        for (ComponentRelease r : state.current.values()) {
            try {
                if (!r.version.equals(ComponentStore.markerVersion(root, r.id, null))) {
                    ComponentAtomicFiles.writeText(ComponentStore.activeFile(root, r.id), r.version);
                }
            } catch (ComponentException failed) {
                ComponentLog.w("ComponentTransaction", "兼容标记将在下次启动修复 " + r.id + " " + failed);
            }
        }
    }

    static void recoverLocked(File root) {
        Snapshot state = snapshot(root);
        project(root, state);
        File[] entries = root.listFiles();
        if (entries == null) return;
        for (File entry : entries) {
            if (entry.isDirectory() && entry.getName().matches("\\.prepare-[0-9a-f-]{36}")
                    && !ComponentProvisionState.isBusy(root, entry.getName())) {
                ComponentArchive.deleteRecursively(entry);
            }
        }
    }

    /** Caller already holds the installer lock. Unpublish the legacy mirror before changing the snapshot. */
    public static void removeLocked(File root, String id) {
        Snapshot state = snapshot(root);
        if (!state.current.containsKey(id)) return;
        for (ComponentRelease r : state.current.values()) {
            if (r.dependencies.containsKey(id)) throw error("DEPENDENCY_IN_USE", id + " 仍被 " + r.id + " 使用");
        }
        File marker = ComponentStore.activeFile(root, id);
        if (marker.exists() && !marker.delete()) throw error("GROUP_REMOVE", id);
        Map<String, ComponentRelease> next = new LinkedHashMap<>(state.current);
        next.remove(id);
        new Snapshot(UUID.randomUUID().toString(), "", "", next, Collections.emptyMap(), state.managed).commit(root);
    }
}
