package com.stardust.autojs.components;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * 启动期回收（GC）：删掉「已经不是 active、而且确定没被映射」的旧版本目录。
 *
 * <p>为什么只能在进程启动时做：已 {@code System.load} 的 .so 不能被卸载（Android 无 dlclose 公开 API），
 * 目录删了映射还在 —— 那是把在用的路径抽走。所以判定必须满足「本进程还没加载过它」，
 * 而这件事只在进程还冷的时候成立。
 *
 * <p>三条豁免（任何一条命中就保留，理由写进 {@link Result#kept}，不静默）：
 * <ol>
 *   <li>{@code active} 指向的版本（正在用的）；</li>
 *   <li>{@link ComponentRuntime} 报上来的「本进程已加载版本目录」（本进程内可能已经 load 过但 maps 读不到，
 *       例如 maps 不可用 / 读失败时）；</li>
 *   <li>maps 里还有路径落在它下面的（旧版本的库仍映射着）。</li>
 * </ol>
 *
 * <p>另外清两种垃圾：超时的安装临时目录 {@code .tmp-*}（安装崩溃留下的）和 {@code .trash-*}（替换安装的暂存）。
 * 整个流程跑在 {@link ComponentInstaller#withInstallLock} 里，所以不会误删并发安装正在写的临时目录
 * （并发安装要么已经提交、要么还没开始）。
 *
 * <p><b>边界（照实）</b>：maps 只能看本进程；被系统杀掉的进程、别的进程里的映射判不出来 ⇒
 * 跨进程残留只能保守保留（方案 §8-8 同口径）。
 */
public final class ComponentGc {

    public static final String TAG = "ComponentGc";
    /** 安装临时目录的陈旧阈值：超过它才当成「安装崩溃留下的垃圾」。 */
    public static final long STALE_TMP_MS = 10L * 60L * 1000L;

    private ComponentGc() { }

    /** 回收计划（先算后做；用例可以只算不删）。 */
    public static final class Plan {
        public final File root;
        public final List<File> delete;
        /** {@code path ⇐ reason} 形式，一行一条。 */
        public final List<String> kept;

        Plan(File root, List<File> delete, List<String> kept) {
            this.root = root;
            this.delete = Collections.unmodifiableList(delete);
            this.kept = Collections.unmodifiableList(kept);
        }

        public boolean isEmpty() {
            return delete.isEmpty();
        }

        public String summary() {
            return "root=" + (root == null ? "" : root.getAbsolutePath())
                    + " delete=" + delete.size() + " keep=" + kept.size();
        }
    }

    /** 执行结果（删了什么、没删为什么、失败原因）。 */
    public static final class Result {
        public final List<String> deleted;
        public final List<String> kept;
        public final List<String> failed;

        Result(List<String> deleted, List<String> kept, List<String> failed) {
            this.deleted = Collections.unmodifiableList(deleted);
            this.kept = Collections.unmodifiableList(kept);
            this.failed = Collections.unmodifiableList(failed);
        }

        public String summary() {
            return "gc deleted=" + deleted.size() + " kept=" + kept.size() + " failed=" + failed.size();
        }
    }

    /**
     * 计算回收计划（纯函数；不删任何东西）。
     *
     * @param root               组件根目录
     * @param mapsSource         maps 文本来源（null → 当作「查不到」，只会保留不会误删）
     * @param loadedVersionDirs  本进程已加载的版本目录绝对路径（可 null）
     */
    public static Plan plan(File root, ComponentMaps.Source mapsSource, Set<String> loadedVersionDirs) {
        List<File> delete = new ArrayList<File>();
        List<String> kept = new ArrayList<String>();
        File[] idDirs = root == null ? null : root.listFiles();
        if (idDirs == null) {
            return new Plan(root, delete, kept);
        }
        String mapsText = ComponentMaps.text(mapsSource);
        ComponentTransaction.Snapshot group = ComponentTransaction.snapshot(root);
        boolean mapsAvailable = !mapsText.isEmpty();
        long now = System.currentTimeMillis();
        for (File idDir : idDirs) {
            if (!idDir.isDirectory() || idDir.getName().startsWith(".")) {
                continue;
            }
            String activeVersion = group.version(idDir.getName());
            if (activeVersion == null) activeVersion = ComponentStore.markerVersion(root, idDir.getName(), null);
            File[] children = idDir.listFiles();
            if (children == null) {
                continue;
            }
            // A missing active directory can mean a kill between renames. Keep all candidates
            // (including an older version) until an intact active release is available.
            boolean activeReady = activeVersion != null && !activeVersion.startsWith(".")
                    && ComponentDescriptor.isReadyDir(new File(idDir, activeVersion));
            Boolean activeVerified = null;
            for (File child : children) {
                if (!child.isDirectory()) {
                    continue;
                }
                String name = child.getName();
                String abs = child.getAbsolutePath();
                if (group.retained(idDir.getName(), name)) {
                    kept.add(abs + " ⇐ 上一组签名版本");
                    continue;
                }
                if (activeVersion != null && !activeReady) {
                    kept.add(abs + " ⇐ active 目录尚未恢复");
                    continue;
                }
                if (loadedVersionDirs != null && loadedVersionDirs.contains(abs)) {
                    kept.add(abs + " ⇐ 本进程已加载");
                    continue;
                }
                if (ComponentMaps.anyPathUnder(mapsText, abs)) {
                    kept.add(abs + " ⇐ maps 里仍被映射");
                    continue;
                }
                if (name.startsWith(ComponentStore.TMP_PREFIX)) {
                    long age = now - child.lastModified();
                    if (child.lastModified() <= 0 || age >= STALE_TMP_MS) {
                        delete.add(child);
                    } else {
                        kept.add(abs + " ⇐ 新鲜安装临时目录（ageMs=" + age + "）");
                    }
                    continue;
                }
                if (name.startsWith(ComponentStore.TRASH_PREFIX)
                        || name.startsWith(ComponentInstaller.ROLLBACK_PREFIX)) {
                    // Hash a payload at most once, and only when there is a backup to release.
                    if (activeVerified == null) {
                        activeVerified = mapsAvailable && activeReady && ComponentInstaller.verifiedDirectory(
                                new File(idDir, activeVersion), idDir.getName(), activeVersion);
                    }
                    if (!activeVerified) {
                        kept.add(abs + " ⇐ 未确认 active 完整可用，保留替换备份");
                    } else {
                        delete.add(child);
                    }
                    continue;
                }
                if (name.equals(activeVersion)) {
                    kept.add(abs + " ⇐ active");
                    continue;
                }
                if (activeVersion == null) {
                    // 没有 active 标记的 id 目录：可能是安装中断/还没激活。保守保留，等人工或下次安装收口。
                    kept.add(abs + " ⇐ 该组件没有 active 标记，保守保留");
                    continue;
                }
                if (!mapsAvailable) {
                    kept.add(abs + " ⇐ maps 不可用，保守保留");
                    continue;
                }
                delete.add(child);
            }
        }
        return new Plan(root, delete, kept);
    }

    /**
     * 启动期回收（**每个进程只应调用一次**，由 {@link ComponentRegistry#gcOnStartup} 保证）。
     *
     * <p>在安装锁内重新算计划再删（计划与删除之间不能让并发安装改变事实）。
     */
    public static Result run(final File root, final ComponentMaps.Source mapsSource,
                             final Set<String> loadedVersionDirs) {
        if (root == null || !root.isDirectory()) {
            return new Result(new ArrayList<String>(), new ArrayList<String>(), new ArrayList<String>());
        }
        ComponentUseLease.Lease lease = ComponentUseLease.tryExclusiveForGc(root);
        if (lease == null) {
            // A loader in another process prevents deletion but must not prevent restoring
            // an already-active name. Recovery is rename-only, protected by the install lock.
            ComponentInstaller.withInstallLock(root, () -> {
                restoreInterrupted(root);
                return null;
            });
            List<String> kept = new ArrayList<String>();
            kept.add(root.getAbsolutePath() + " ⇐ 本进程或其它进程已加载组件，跳过启动 GC");
            return new Result(new ArrayList<String>(), kept, new ArrayList<String>());
        }
        try {
            return ComponentInstaller.withInstallLock(root, new ComponentInstaller.LockedAction<Result>() {
            @Override
            public Result run() {
                restoreInterrupted(root);
                Plan plan = plan(root, mapsSource, loadedVersionDirs);
                return apply(plan);
            }
            });
        } finally {
            lease.close();
        }
    }

    private static void restoreInterrupted(File root) {
        ComponentTransaction.recoverLocked(root);
        File[] entries = root.listFiles();
        if (entries == null) return;
        for (File dir : entries) {
            if (dir.isDirectory()) ComponentInstaller.recoverActiveLocked(root, dir.getName());
        }
    }

    /** 按计划删除（不重新判定；供 {@link #run} 与用例使用）。 */
    public static Result apply(Plan plan) {
        List<String> deleted = new ArrayList<String>();
        List<String> failed = new ArrayList<String>();
        if (plan == null) {
            return new Result(deleted, new ArrayList<String>(), failed);
        }
        for (File dir : plan.delete) {
            String abs = dir.getAbsolutePath();
            if (ComponentArchive.deleteRecursively(dir)) {
                deleted.add(abs);
            } else {
                failed.add(abs);
            }
        }
        Result result = new Result(deleted, new ArrayList<String>(plan.kept), failed);
        if (!deleted.isEmpty() || !failed.isEmpty()) {
            ComponentLog.i(TAG, result.summary());
            for (String path : deleted) {
                ComponentLog.i(TAG, "gc deleted " + path);
            }
            for (String path : failed) {
                ComponentLog.w(TAG, "gc delete failed（下次启动再试）: " + path);
            }
        }
        return result;
    }
}
