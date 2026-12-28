package com.stardust.autojs.components;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 组件安装器：{@code zip → 校验 → 解压 → READY → active}，版本目录隔离，跨进程 FileLock。
 *
 * <p>四条原子性语义（照抄 {@code Node24RuntimeFileCache.java:27-44} 的既有做法，不另造）：
 * <ol>
 *   <li><b>先验后落</b>：先把 zip 里的 {@code component.json} 读出来解析校验，清单不合法时<b>一个字节都不写</b>
 *       （PoC {@code FileComponentLoader.installFromZip:128-134} 同规则）；</li>
 *   <li><b>临时目录 + 最后一步写 READY</b>：解压落 {@code <id>/.tmp-<version>-<rand>/}，逐文件校验通过后
 *       才写 {@code READY}，再把临时目录<b>改名</b>成 {@code <version>}（同目录 rename ⇒ 读方永远看不到半成品）；</li>
 *   <li><b>跨进程锁</b>：{@code files/components/.install.lock} 上的 {@link FileLock}
 *       （宿主主进程 / {@code :script} / {@code :node24*} 可能同时首次安装同一个组件）；
 *       同进程内再加一把静态锁 —— FileLock 是「每 JVM」语义，同 JVM 两线程重叠会抛
 *       {@link OverlappingFileLockException}，两级锁一起才是完整的；</li>
 *   <li><b>升级不覆盖旧目录</b>：旧 {@code <version>} 目录<b>不在这里删</b>（已加载的 .so 仍映射着，
 *       删了等于把在用的路径抽走）。真正回收交给 {@link ComponentGc} 在下次进程启动时按 maps 判定。</li>
 * </ol>
 *
 * <p>纯 {@code java.io} + {@code java.util.zip} + {@code java.nio.channels}：不 import android.*，
 * 因此「清单校验 / 解压 / 逐文件 sha / active 切换 / 并发拒绝」都能在 JVM 上跑用例。
 */
public final class ComponentInstaller {

    public static final String TAG = "ComponentInstaller";
    /** READY 里的来源标记（与 PoC 的 {@code source=zip} 同形）。 */
    public static final String SOURCE_ZIP = "zip";
    public static final String ARCHIVE_SHA_MARKER = ".archive-sha256";
    static final String ROLLBACK_PREFIX = ".rollback-";
    private static final int MAX_MANIFEST_BYTES = 64 * 1024;

    /** 同进程串行化（FileLock 只解决跨进程）。 */
    private static final ReentrantLock IN_PROCESS_LOCK = new ReentrantLock();

    private ComponentInstaller() { }

    // ------------------------------------------------------------------ 请求 / 结果

    /** 安装请求（链式 setter，避免一个 8 参构造）。 */
    public static final class InstallRequest {
        public final File root;
        public final File zipFile;
        public String expectedId;
        /** Catalog identity must be checked before extraction or active changes. Null = undeclared. */
        public String expectedVersion;
        public Integer expectedVersionCode;
        /** 宿主 App 的 versionCode；{@code <= 0} 或 minAppVersion<=0 = 不判（离线/旧调用兼容）。 */
        public int appVersionCode;
        /** 设备首选 ABI；null/空 = 不校验 ABI（离线用例/发布侧预检用）。 */
        public String deviceAbi;
        /** 同 version 目录已存在时是否覆盖（默认 false：.so 不可卸载，覆盖升级请 bump version）。 */
        public boolean replaceExisting;
        /** Offline bundled restore must never downgrade an active same/newer component. */
        public boolean preserveSameOrNewer;
        /** Download updates may repair the same release, but must never replace a newer one. */
        public boolean preserveNewer;
        /** READY 里记录的来源，默认 {@code zip}。 */
        public String source = SOURCE_ZIP;
        /** Already verified archive digest, supplied by the downloader; otherwise computed locally. */
        public String archiveSha256;

        public InstallRequest(File root, File zipFile) {
            this.root = root;
            this.zipFile = zipFile;
        }

        public InstallRequest expectedId(String value) {
            this.expectedId = value;
            return this;
        }

        public InstallRequest expectedVersion(String value) { expectedVersion=value; return this; }
        public InstallRequest expectedVersionCode(Integer value) { expectedVersionCode=value; return this; }
        public InstallRequest appVersionCode(int value) { appVersionCode=value; return this; }
        public InstallRequest preserveNewer(boolean value) { preserveNewer=value; return this; }

        public InstallRequest deviceAbi(String value) {
            this.deviceAbi = value;
            return this;
        }

        public InstallRequest replaceExisting(boolean value) {
            this.replaceExisting = value;
            return this;
        }

        public InstallRequest preserveSameOrNewer(boolean value) {
            this.preserveSameOrNewer = value;
            return this;
        }

        public InstallRequest source(String value) {
            this.source = value == null || value.isEmpty() ? SOURCE_ZIP : value;
            return this;
        }

        public InstallRequest archiveSha256(String value) {
            this.archiveSha256 = value;
            return this;
        }
    }

    /** 安装结果（一次安装的全部事实；日志/面板/用例同源）。 */
    public static final class Result {
        public final ComponentDescriptor descriptor;
        public final boolean replaced;
        public final int extractedFiles;
        public final int verifiedHashes;
        public final long elapsedMs;
        /** 如实记录的「这次没校验什么」（例如没声明逐文件 sha）。 */
        public final List<String> warnings;

        Result(ComponentDescriptor descriptor, boolean replaced, int extractedFiles, int verifiedHashes,
               long elapsedMs, List<String> warnings) {
            this.descriptor = descriptor;
            this.replaced = replaced;
            this.extractedFiles = extractedFiles;
            this.verifiedHashes = verifiedHashes;
            this.elapsedMs = elapsedMs;
            this.warnings = Collections.unmodifiableList(warnings);
        }

        public String summary() {
            return "id=" + descriptor.id() + " version=" + descriptor.version()
                    + " files=" + extractedFiles + " sha256Verified=" + verifiedHashes
                    + " replaced=" + replaced + " elapsedMs=" + elapsedMs
                    + " warnings=" + warnings.size();
        }
    }

    /** 在安装锁内执行的动作（GC 复用同一把锁）。 */
    public interface LockedAction<T> {
        T run();
    }

    // ------------------------------------------------------------------ 安装

    public static Result install(File root, File zipFile, String expectedId, boolean replaceExisting,
                                 String deviceAbi) {
        return install(new InstallRequest(root, zipFile).expectedId(expectedId)
                .replaceExisting(replaceExisting).deviceAbi(deviceAbi));
    }

    public static Result install(final InstallRequest request) {
        ComponentCancellation.check();
        if (request == null) {
            throw new ComponentException("INSTALL_BAD_REQUEST", "安装请求为 null");
        }
        final File root = request.root;
        final File zip = request.zipFile;
        if (root == null) {
            throw new ComponentException("INSTALL_BAD_REQUEST", "安装请求缺少组件根目录");
        }
        if (zip == null || !zip.isFile()) {
            throw new ComponentException("ARCHIVE_NOT_FOUND", null,
                    zip == null ? null : zip.getAbsolutePath(),
                    "组件包不存在或不是文件，无法安装");
        }
        if (!root.isDirectory() && !root.mkdirs()) {
            throw new ComponentException("INSTALL_ROOT_FAILED", null, root.getAbsolutePath(),
                    "创建组件根目录失败（检查私有目录权限/磁盘空间）");
        }
        final long started = System.currentTimeMillis();
        return withInstallLock(root, new LockedAction<Result>() {
            @Override
            public Result run() {
                return installLocked(request, started);
            }
        });
    }

    private static Result installLocked(InstallRequest request, long started) {
        File root = request.root;
        File zip = request.zipFile;

        // 1) 先验清单（不落盘）
        byte[] manifestBytes = ComponentArchive.readZipEntry(zip, ComponentManifest.FILE_NAME, MAX_MANIFEST_BYTES);
        ComponentMetadata metadata;
        try {
            metadata = ComponentMetadata.parse(new String(manifestBytes, "UTF-8"));
        } catch (IOException error) {
            throw new ComponentException("COMPONENT_MANIFEST_INVALID", null, zip.getAbsolutePath(),
                    "组件包里的 component.json 不是合法 UTF-8：" + error, error);
        } catch (ComponentManifest.InvalidManifestException error) {
            // 清单层的点名异常（code/field 齐全）统一收成一个类型，调用方只需 catch ComponentException；
            // 原始 code **原样保留**（例如 MANIFEST_BAD_LIBRARY_NAME），不吞、不改写。
            throw new ComponentException(error.code == null ? "COMPONENT_MANIFEST_INVALID" : error.code,
                    null, zip.getAbsolutePath(),
                    "组件包的 component.json 不合法（" + ComponentManifest.FILE_NAME
                            + (error.field == null ? "" : " 字段=" + error.field) + "）：" + error.getMessage(),
                    error);
        }
        String id = metadata.id();
        String version = metadata.version();
        if (request.expectedId != null && !request.expectedId.trim().isEmpty()
                && !request.expectedId.trim().equals(id)) {
            throw new ComponentException("INSTALL_ID_MISMATCH", id, zip.getAbsolutePath(),
                    "组件包 id=" + id + " 与请求的 id=" + request.expectedId + " 不一致");
        }
        if (request.expectedVersion != null && !request.expectedVersion.equals(version)) {
            throw new ComponentException("INSTALL_VERSION_MISMATCH", id, zip.getAbsolutePath(),
                    "组件包 version=" + version + " 与清单 version=" + request.expectedVersion + " 不一致，未安装或激活");
        }
        if (request.expectedVersionCode != null && request.expectedVersionCode.intValue() != metadata.versionCode()) {
            throw new ComponentException("INSTALL_VERSION_CODE_MISMATCH", id, zip.getAbsolutePath(),
                    "组件包 versionCode=" + metadata.versionCode() + " 与清单 versionCode="
                            + request.expectedVersionCode + " 不一致，未安装或激活");
        }
        String declaredAbi = metadata.manifest().nativeAbi;
        String deviceAbi = request.deviceAbi == null ? "" : request.deviceAbi.trim();
        if (!deviceAbi.isEmpty() && !declaredAbi.isEmpty() && !declaredAbi.equals(deviceAbi)) {
            throw new ComponentException("NATIVE_ABI_MISMATCH", id, zip.getAbsolutePath(),
                    "组件只提供 " + declaredAbi + "，本机首选 ABI 是 " + deviceAbi
                            + "；请下载对应 ABI 的组件包（不会静默降级）");
        }
        // The catalogue is a filter, not proof of the downloaded manifest. Check before extraction.
        checkAppVersion(metadata, request.appVersionCode, zip);
        if (!ComponentMetadata.isSafeName(id) || !ComponentMetadata.isSafeName(version)
                || id.startsWith(".") || version.startsWith(".") || ComponentStore.ACTIVE_MARKER.equals(version)) {
            throw new ComponentException("INSTALL_BAD_REQUEST", "组件 id/version 不得使用保留目录名");
        }
        ComponentTransaction.requireLegacy(root, id);
        recoverActiveLocked(root, id);

        if (request.preserveNewer) {
            ComponentDescriptor active = verifiedNewerActive(root, id, version, metadata.versionCode());
            if (active != null) {
                checkAppVersion(active.metadata(), request.appVersionCode, active.versionDir());
                List<String> kept = new ArrayList<String>();
                kept.add("清单版本 " + version + " 低于当前 " + active.version()
                        + "（versionCode=" + active.metadata().versionCode() + "），已保留当前组件，未激活下载包");
                return new Result(active, false, 0, 0, System.currentTimeMillis() - started, kept);
            }
        }
        if (request.preserveSameOrNewer) {
            ComponentDescriptor active = activeForRestore(root, id);
            if (sameOrNewer(active, version, metadata.versionCode())) {
                List<String> kept = new ArrayList<String>();
                kept.add("保留当前相同或较新版本 " + active.version() + "，未覆盖组件文件");
                return new Result(active, false, 0, 0, System.currentTimeMillis() - started, kept);
            }
        }

        File idDir = ComponentStore.idDir(root, id);
        if (!idDir.isDirectory() && !idDir.mkdirs()) {
            throw new ComponentException("INSTALL_ROOT_FAILED", id, idDir.getAbsolutePath(),
                    "创建组件目录失败");
        }
        File target = new File(idDir, version);
        File rollback = new File(idDir, ROLLBACK_PREFIX + version);
        if (target.exists() && !request.replaceExisting) {
            if (request.preserveSameOrNewer) {
                // A previous process may have installed this exact version, or the active marker
                // may have been removed. Reuse only the verified directory, without replacing it.
                ComponentDescriptor existing = ComponentDescriptor.read(target);
                try {
                    byte[] actual = ComponentArchive.readFile(new File(target, ComponentManifest.FILE_NAME),
                            MAX_MANIFEST_BYTES);
                    if (!java.util.Arrays.equals(manifestBytes, actual)) {
                        throw new IllegalStateException("同版本目录的 component.json 与随包组件不同");
                    }
                    ComponentIntegrity.verify(target);
                } catch (Exception error) {
                    throw new ComponentException("BUNDLED_EXISTING_INVALID", id, target.getAbsolutePath(),
                            "已有同版本组件未通过完整性验证，不能自动覆盖：" + error.getMessage(), error);
                }
                List<String> restored = new ArrayList<String>();
                restored.add("复用并激活已校验的组件目录，未覆盖组件文件");
                switchActive(root, id, version, restored);
                return new Result(existing, false, 0, 0, System.currentTimeMillis() - started, restored);
            }
            throw new ComponentException("COMPONENT_VERSION_EXISTS", id, target.getAbsolutePath(),
                    "组件版本目录已存在（version=" + version + "）。已加载的 .so 不能卸载 ⇒ "
                            + "覆盖升级请先 bump component.json 的 version；确要覆盖传 replaceExisting=true"
                            + " 并接受本进程内新旧两份并存");
        }

        // 2) 解压到临时目录（提交前谁都看不到）
        File tmp = new File(idDir, ComponentStore.TMP_PREFIX + version + "-"
                + Long.toHexString(System.nanoTime()));
        List<String> warnings = new ArrayList<String>();
        int files;
        int verified;
        try {
            files = ComponentArchive.extract(zip, tmp);
            // 3) 落地后逐条核对「清单说的东西真的在」
            if (!metadata.manifest().resource.isEmpty() && files != 2) {
                throw new ComponentException("RESOURCE_CONTENTS_INVALID", id, tmp.getAbsolutePath(),
                        "资源组件只能包含清单和声明的资源文件");
            }
            verifyExtracted(tmp, metadata);
            if (!java.util.Arrays.equals(manifestBytes, ComponentArchive.readFile(
                    new File(tmp, ComponentManifest.FILE_NAME), MAX_MANIFEST_BYTES))) {
                throw new ComponentException("INSTALL_EXTRACT_MISMATCH", id, tmp.getAbsolutePath(),
                        "解压后的组件清单与安装前校验的内容不一致");
            }
            verified = verifyHashes(tmp, metadata.files());
            ComponentIntegrity.capture(tmp, metadata.files());
            String archiveSha = request.archiveSha256;
            if (!ComponentMetadata.isSha256Hex(archiveSha)) archiveSha = sha256(zip);
            ComponentArchive.writeText(new File(tmp, ARCHIVE_SHA_MARKER),
                    ComponentMetadata.normalizeSha(archiveSha));
            if (metadata.files().isEmpty()) {
                warnings.add("组件未声明逐文件 SHA-256（component.json 的 files）：本次只做了清单校验 + 解压限额，"
                        + "没有逐文件校验，也没有签名校验");
            }
            // 4) 最后一步写 READY（与 PoC / PluginNativeLoader 同形：version|abi|files|source）
            String readyAbi = declaredAbi.isEmpty() ? "" : declaredAbi;
            ComponentArchive.writeText(new File(tmp, ComponentStore.READY_MARKER),
                    version + "|" + readyAbi + "|" + files + "|source=" + request.source);
        } catch (IOException error) {
            ComponentArchive.deleteRecursively(tmp);
            throw new ComponentException("INSTALL_EXTRACT_MISMATCH", id, tmp.getAbsolutePath(),
                    "解压后无法复核组件清单", error);
        } catch (RuntimeException error) {
            // 任何一步失败都不留半成品：临时目录整个删掉（提交前的目录谁也看不见，删了就干净）
            ComponentArchive.deleteRecursively(tmp);
            throw error;
        }

        // 5) A same-version repair needs two renames. The first name is deterministic so
        // startup can recover exactly this backup even when older .trash-* entries exist.
        ComponentCancellation.check();
        boolean replaced = target.exists();
        // A kill after the second rename can leave both directories. Keep that backup
        // until GC verifies a usable active release, but don't block repair of a broken one.
        if (replaced && rollback.exists() && !move(rollback, trashDir(idDir, version))) {
            ComponentArchive.deleteRecursively(tmp);
            throw new ComponentException("INSTALL_ROLLBACK_FAILED", id, rollback.getAbsolutePath(),
                    "上次替换的备份无法暂存，保留原文件");
        }
        if (replaced && !move(target, rollback)) {
            ComponentArchive.deleteRecursively(tmp);
            throw new ComponentException("INSTALL_COMMIT_FAILED", id, target.getAbsolutePath(),
                    "替换安装：旧版本目录改名失败，已放弃本次安装并保留旧目录");
        }
        if (!move(tmp, target)) {
            if (replaced && !move(rollback, target)) {
                throw new ComponentException("INSTALL_ROLLBACK_FAILED", id, rollback.getAbsolutePath(),
                        "提交失败：无法恢复旧目录，已保留备份");
            }
            ComponentArchive.deleteRecursively(tmp);
            throw new ComponentException("INSTALL_COMMIT_FAILED", id, target.getAbsolutePath(),
                    "提交失败：临时目录改名成版本目录失败");
        }

        // 6) Verify before committing active. When repairing the currently active version
        // the marker already has the correct value; no metadata allocation is necessary.
        ComponentDescriptor descriptor;
        try {
            descriptor = ComponentDescriptor.read(target);
            ComponentCancellation.check();
            if (!version.equals(ComponentStore.activeVersionOrNull(root, id))) {
                switchActive(root, id, version, warnings);
            }
        } catch (RuntimeException error) {
            if (replaced && move(target, tmp)) {
                if (!move(rollback, target)) {
                    move(tmp, target);
                    throw new ComponentException("INSTALL_ROLLBACK_FAILED", id, target.getAbsolutePath(),
                            "无法恢复旧版本目录，已保留备份", error);
                }
                ComponentArchive.deleteRecursively(tmp);
            }
            throw error;
        }
        if (replaced) {
            File trash = trashDir(idDir, version);
            File kept = move(rollback, trash) ? trash : rollback;
            warnings.add("替换安装的旧目录保留至安全 GC（" + kept.getAbsolutePath() + "），重启后生效");
        }
        long elapsed = System.currentTimeMillis() - started;
        Result result = new Result(descriptor, replaced, files, verified, elapsed, warnings);
        ComponentLog.i(TAG, "installed " + result.summary() + " dir=" + target.getAbsolutePath());
        for (String warning : warnings) {
            ComponentLog.w(TAG, "install warning: " + warning);
        }
        return result;
    }

    // ------------------------------------------------------------------ 校验

    private static File trashDir(File idDir, String version) {
        return new File(idDir, ComponentStore.TRASH_PREFIX + version + "-" + Long.toHexString(System.nanoTime()));
    }

    static boolean verifiedDirectory(File dir, String id, String version) {
        if (!dir.isDirectory()) return false;
        try {
            if (!dir.getCanonicalFile().equals(new File(dir.getParentFile().getCanonicalFile(), dir.getName()))) {
                return false;
            }
            ComponentDescriptor descriptor = ComponentDescriptor.readVersion(dir, version);
            if (!id.equals(descriptor.id())) return false;
            ComponentIntegrity.verify(dir);
            return true;
        } catch (Exception invalid) {
            ComponentCancellation.check();
            ComponentLog.w(TAG, "保留无法确认完整性的组件备份 " + dir + ": " + invalid);
            return false;
        }
    }

    /** Called under the install lock, before GC or a new install. Never activate an
     * uncommitted .tmp-* tree or guess which of several legacy backups is newest. */
    static void recoverActiveLocked(File root, String id) {
        if (!ComponentMetadata.isSafeName(id) || id.startsWith(".")) return;
        String version = ComponentStore.activeVersionOrNull(root, id);
        if (version == null || version.startsWith(".")) return;
        File idDir = ComponentStore.idDir(root, id);
        File target = new File(idDir, version);
        if (target.exists()) return;
        File backup = new File(idDir, ROLLBACK_PREFIX + version);
        if (!verifiedDirectory(backup, id, version)) {
            File[] entries = idDir.listFiles();
            if (entries == null) return;
            backup = null;
            for (File candidate : entries) {
                if (!candidate.getName().startsWith(ComponentStore.TRASH_PREFIX + version + "-")
                        || !verifiedDirectory(candidate, id, version)) continue;
                if (backup != null) return;
                backup = candidate;
            }
            if (backup == null) return;
        }
        if (!move(backup, target)) {
            ComponentLog.w(TAG, "无法恢复上次中断的组件安装，保留备份 " + backup);
        } else {
            ComponentLog.i(TAG, "已恢复上次中断的组件安装 " + target);
        }
    }

    /** A zero host code is for offline verification and bundled dependencies of standalone APKs. */
    static void checkAppVersion(ComponentMetadata metadata, int appVersionCode, File source) {
        if (appVersionCode > 0 && appVersionCode < metadata.minAppVersion()) {
            throw new ComponentException(ComponentDownloader.CODE_MIN_APP_VERSION, metadata.id(), source.getAbsolutePath(),
                    "组件包 minAppVersion=" + metadata.minAppVersion()
                            + " 高于本机 appVersionCode=" + appVersionCode
                            + "（宿主版本过低）：请升级 App 后重试；已安装版本未改动");
        }
    }

    static ComponentDescriptor activeForRestore(File root, String id) {
        try {
            return ComponentStore.requireActive(root, id);
        } catch (ComponentException error) {
            if ("COMPONENT_NOT_INSTALLED".equals(error.code)) return null;
            throw error;
        }
    }

    static boolean sameOrNewer(ComponentDescriptor active, String version, int versionCode) {
        if (active == null) return false;
        int installedCode = active.metadata().versionCode();
        if (installedCode > 0 && versionCode > 0 && installedCode != versionCode) {
            return installedCode > versionCode;
        }
        return ComponentStore.compareVersions(active.version(), version) >= 0;
    }

    static boolean newer(ComponentDescriptor active, String version, int versionCode) {
        if (active == null) return false;
        int installedCode = active.metadata().versionCode();
        if (installedCode > 0 && versionCode > 0 && installedCode != versionCode) return installedCode > versionCode;
        return ComponentStore.compareVersions(active.version(), version) > 0;
    }

    static ComponentDescriptor verifiedNewerActive(File root, String id, String version, int versionCode) {
        ComponentDescriptor active = ComponentStore.activeOrNull(root, id);
        if (!newer(active,version,versionCode)) return null;
        try {
            ComponentIntegrity.verify(active.versionDir());
            return active;
        } catch (Exception failure) {
            throw new ComponentException("COMPONENT_INTEGRITY_FAILED",id,active.versionDir().getAbsolutePath(),
                    "已安装较新组件损坏，不能声称保留成功，请修复该版本："+failure,failure);
        }
    }

    /** 「清单声明的 dex / native 库在解压结果里必须真实存在」。 */
    static void verifyExtracted(File versionDir, ComponentMetadata metadata) {
        ComponentManifest manifest = metadata.manifest();
        File dex = new File(versionDir, manifest.dexName);
        if (manifest.resource.isEmpty() && !dex.isFile()) {
            throw new ComponentException("DEX_MISSING", manifest.id, dex.getAbsolutePath(),
                    "组件包里没有清单声明的 dex（entry.dex=" + manifest.dexName + "）");
        }
        if (manifest.hasNative()) {
            for (String name : manifest.nativeLibraries) {
                File lib = new File(versionDir, manifest.libraryRelativePath(name));
                if (!lib.isFile()) {
                    throw new ComponentException("NATIVE_LIBS_MISSING", manifest.id, lib.getAbsolutePath(),
                            "组件缺少清单声明的 native 库：" + name + "（期望 lib/"
                                    + (manifest.nativeAbi.isEmpty() ? "" : manifest.nativeAbi + "/") + name + "）");
                }
            }
        }
        // 解压出来的清单必须与 zip 里读到的一致（防「解压器把文件放错位置」这类静默错位）
        ComponentMetadata extracted;
        try {
            extracted = ComponentMetadata.read(versionDir);
        } catch (ComponentException error) {
            throw new ComponentException("INSTALL_EXTRACT_MISMATCH", manifest.id,
                    versionDir.getAbsolutePath(), "解压后读不到 component.json：" + error.describe(), error);
        }
        if (!manifest.id.equals(extracted.id()) || !manifest.version.equals(extracted.version())) {
            throw new ComponentException("INSTALL_EXTRACT_MISMATCH", manifest.id,
                    versionDir.getAbsolutePath(), "解压后 component.json 的 id/version 与包内清单不一致："
                            + extracted.id() + "@" + extracted.version());
        }
    }

    /**
     * 逐文件 SHA-256 校验（清单 {@code files} 声明了才有）。
     *
     * @return 实际校验的文件数（0 = 清单没声明）
     */
    public static int verifyHashes(File versionDir, Map<String, String> files) {
        if (files == null || files.isEmpty()) {
            return 0;
        }
        String basePath;
        try {
            basePath = versionDir.getCanonicalPath() + File.separator;
        } catch (IOException error) {
            throw new ComponentException("INSTALL_HASH_FAILED", null, versionDir.getAbsolutePath(),
                    "解析组件目录 canonical path 失败：" + error, error);
        }
        int verified = 0;
        for (Map.Entry<String, String> entry : files.entrySet()) {
            ComponentCancellation.check();
            String relative = entry.getKey();
            String expected = ComponentMetadata.normalizeSha(entry.getValue());
            File file = new File(versionDir, relative);
            String path;
            try {
                path = file.getCanonicalPath();
            } catch (IOException error) {
                throw new ComponentException("INSTALL_HASH_FAILED", null, file.getAbsolutePath(),
                        "解析文件 canonical path 失败：" + error, error);
            }
            if (!path.startsWith(basePath)) {
                throw new ComponentException("INSTALL_HASH_FAILED", null, path,
                        "清单 files 的路径越出组件目录：" + relative);
            }
            if (!file.isFile()) {
                throw new ComponentException("INSTALL_MISSING_FILE", null, path,
                        "组件缺少清单 files 声明的文件：" + relative);
            }
            String actual = sha256(file);
            if (!expected.equals(actual)) {
                throw new ComponentException("INSTALL_HASH_MISMATCH", null, path,
                        "组件文件校验失败：" + relative + " 期望 sha256=" + expected + " 实际=" + actual);
            }
            verified++;
        }
        return verified;
    }

    /** 文件 SHA-256（小写 hex）；安装校验与「整包 sha 对照」共用。 */
    public static String sha256(File file) {
        InputStream input = null;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            input = new FileInputStream(file);
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) > 0) {
                ComponentCancellation.check();
                digest.update(buffer, 0, read);
            }
            return toHex(digest.digest());
        } catch (NoSuchAlgorithmException error) {
            throw new ComponentException("INSTALL_HASH_FAILED", null, file.getAbsolutePath(),
                    "本机没有 SHA-256：" + error, error);
        } catch (IOException error) {
            throw new ComponentException("INSTALL_HASH_FAILED", null, file.getAbsolutePath(),
                    "读文件算 SHA-256 失败：" + error, error);
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            text.append(String.format(Locale.ROOT, "%02x", value & 255));
        }
        return text.toString();
    }

    // ------------------------------------------------------------------ active / 锁 / 移动

    public static void switchActive(File root, String id, String version, List<String> warnings) {
        if (!ComponentMetadata.isSafeName(id) || !ComponentMetadata.isSafeName(version)) {
            throw new ComponentException("INSTALL_BAD_REQUEST", "Unsafe component id/version");
        }
        File active = ComponentStore.activeFile(root, id);
        ComponentTransaction.requireLegacy(root, id);
        ComponentAtomicFiles.writeText(active, version);
        ComponentDescriptor descriptor = ComponentStore.requireActive(root, id);
        if (!version.equals(descriptor.version())) {
            throw new ComponentException("INSTALL_VERIFY_FAILED", id, active.getAbsolutePath(),
                    "active read-back differs from committed version " + version);
        }
    }

    /**
     * 在跨进程安装锁内执行动作（安装与启动期 GC 共用）。
     *
     * <p>两级锁：静态对象（同进程串行，因为 FileLock 是每 JVM 语义，同 JVM 重叠会抛
     * {@link OverlappingFileLockException}）+ {@link FileLock}（跨进程）。
     */
    public static <T> T withInstallLock(File root, LockedAction<T> action) {
        if (root == null) {
            throw new ComponentException("INSTALL_BAD_REQUEST", "安装锁请求缺少组件根目录");
        }
        if (!root.isDirectory() && !root.mkdirs()) {
            throw new ComponentException("INSTALL_ROOT_FAILED", null, root.getAbsolutePath(),
                    "创建组件根目录失败（安装锁文件需要写在它下面）");
        }
        if (IN_PROCESS_LOCK.isHeldByCurrentThread()) {
            throw new ComponentException("INSTALL_LOCK_BUSY", "同线程安装锁重入，未重复打开锁文件");
        }
        IN_PROCESS_LOCK.lock();
        try {
            File lockFile = ComponentStore.lockFile(root);
            RandomAccessFile file = null;
            FileLock lock = null;
            long started = System.currentTimeMillis();
            try {
                file = new RandomAccessFile(lockFile, "rw");
                try {
                    lock = file.getChannel().lock();
                } catch (OverlappingFileLockException busy) {
                    throw new ComponentException("INSTALL_LOCK_BUSY", null, lockFile.getAbsolutePath(),
                            "安装锁被同一进程内的其它线程持有（不该发生：静态锁已串行化），本次放弃", busy);
                }
                long waited = System.currentTimeMillis() - started;
                if (waited > 20) {
                    ComponentLog.i(TAG, "waited for install lock " + waited + "ms (" + lockFile.getAbsolutePath() + ")");
                }
                return action.run();
            } catch (IOException error) {
                ComponentCancellation.check();
                throw new ComponentException("INSTALL_LOCK_FAILED", null, lockFile.getAbsolutePath(),
                        "拿安装锁失败：" + error, error);
            } finally {
                if (lock != null) {
                    try {
                        lock.release();
                    } catch (IOException ignored) {
                    }
                }
                if (file != null) {
                    try {
                        file.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        } finally { IN_PROCESS_LOCK.unlock(); }
    }

    /** Nonblocking removal uses the exact same JVM gate as installs/GC, before opening another fd. */
    public static RemovalLock acquireRemovalLock(File root) {
        return tryRemovalLock(root, ComponentStore.LOCK_FILE, IN_PROCESS_LOCK);
    }

    public static final class RemovalLock implements AutoCloseable {
        private final RandomAccessFile file;
        private final FileLock lock;
        private final ReentrantLock gate;
        private boolean closed;
        private RemovalLock(RandomAccessFile file, FileLock lock, ReentrantLock gate) {
            this.file = file; this.lock = lock; this.gate = gate;
        }
        @Override public void close() {
            if (closed) return;
            if (!gate.isHeldByCurrentThread()) throw new IllegalStateException("Removal lock must close on its acquiring thread");
            closed = true;
            try { try { lock.release(); } catch (IOException ignored) { } }
            finally {
                try { file.close(); } catch (IOException ignored) { }
                finally { gate.unlock(); }
            }
        }
    }

    /** Shared mechanics; each lock owner supplies its existing JVM gate, not a second monitor. */
    static RemovalLock tryRemovalLock(File root, String lockName, ReentrantLock gate) {
        if (gate.isHeldByCurrentThread() || !gate.tryLock()) return null;
        RandomAccessFile file = null;
        FileLock lock = null;
        boolean retained = false;
        try {
            if (root == null || !root.isDirectory()) throw new IOException("组件根目录不存在");
            File target = new File(root.getCanonicalFile(), lockName);
            if (!target.getAbsoluteFile().equals(target.getCanonicalFile())
                    || target.exists() && !target.isFile()) throw new IOException("组件锁不是普通文件");
            file = new RandomAccessFile(target, "rw");
            try { lock = file.getChannel().tryLock(); }
            catch (OverlappingFileLockException busy) { return null; }
            if (lock == null) return null;
            retained = true;
            return new RemovalLock(file, lock, gate);
        } catch (IOException failure) {
            throw new ComponentException("COMPONENT_REMOVE_LOCK_FAILED", null,
                    root == null ? null : root.getAbsolutePath(), "无法取得删除锁：" + failure, failure);
        } finally {
            if (!retained) {
                if (lock != null) try { lock.release(); } catch (IOException ignored) { }
                if (file != null) try { file.close(); } catch (IOException ignored) { }
                gate.unlock();
            }
        }
    }

    /** 同目录改名（renameTo 成功即原子可见；失败返回 false 由调用方点名失败，不做静默拷贝退化）。 */
    static boolean move(File from, File to) {
        if (from == null || to == null) {
            return false;
        }
        if (to.exists()) return false;
        return from.renameTo(to);
    }
}
