import com.stardust.autojs.components.ComponentDownloader;
import com.stardust.autojs.components.ComponentException;
import com.stardust.autojs.components.ComponentInstaller;
import com.stardust.autojs.components.ComponentLog;
import com.stardust.autojs.components.ComponentStore;
import com.stardust.autojs.components.ComponentArchive;
import com.stardust.autojs.components.ComponentManifest;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * task-155：{@link ComponentDownloader} 的 JVM 离线端到端验收（本机 HTTP 服务 + 真 OCR 组件包）。
 *
 * <p><b>为什么要有它</b>：真机联网下载在这条流水线上还没上过机，但「下载→校验→安装→缓存命中→续传→失败码」
 * 这些逻辑全部是纯 {@code java.io/java.net} 的，可以在一台 PC 上用真包 + 本机 HTTP 服务跑完整条链。
 * 它**不**替代真机（DexClassLoader/System.load/命名空间都做不到），但能把「sha 校验 / 大小校验 / 断点续传 /
 * 缓存命中 / 失败码 / 临时文件清理 / 安装后目录形状」钉死在字节级。
 *
 * <p>覆盖（每条都打印 PASS/FAIL）：
 * <ol>
 *   <li>清单：HTTP 拉取 + schema 校验 + 相对 url 解析 + ABI 兼容 + 坏 JSON/404 的 CATALOG_* 失败码；</li>
 *   <li>下载安装：bytes/shaVerified/fromCache 三个事实位 + 装好的目录里 READY/active 正确
 *       + {@code ComponentStore.scan} 能看见该组件；</li>
 *   <li>缓存命中：第二次调用不联网（bytes=0，fromCache=true）；</li>
 *   <li>续传：首个分段只发 256 KiB，重试从断点继续，整包通过大小和摘要校验；</li>
 *   <li>失败面：sha 不符 / 大小不符 / HTTP 404 / ABI 不符（安装器的 NATIVE_ABI_MISMATCH 原样透传，
 *       且「装失败时包保留 ⇒ 重试不再下载」）；</li>
 *   <li>清理：{@link ComponentDownloader#discardPartial}；失败路径不留半成品；</li>
 *   <li>{@link ComponentDownloader#isTransient} 的瞬态/终态口径。</li>
 * </ol>
 *
 * <p>用法：{@code ComponentDownloaderCheck <component.zip> <workDir> [expectSha256]}
 * （正常由 {@code tools/components/verify-downloader-jvm.ps1} 调）。退出码 0 = 全过；1 = 有 FAIL。
 */
public final class ComponentDownloaderCheck {

    private static int checks = 0;
    private static int failures = 0;
    private static final List<String> failed = new ArrayList<String>();

    /** 真 OCR 组件包的已知指纹（task-155 证据；可用第 3 个参数覆盖）。 */
    private static final String DOCUMENTED_SHA =
            "014fb0fd505de70146446df86370713064b2dfbdec73464a29022618f1493bdb";
    private static final long DOCUMENTED_SIZE = 14753207L;

    /** 续传测试：服务端第一次只发这么多就断开。 */
    private static final long TRUNCATE_AFTER_BYTES = 256L * 1024L;

    private static final AtomicLong sTruncateAfter = new AtomicLong(0);
    private static final AtomicBoolean sRangeSeen = new AtomicBoolean(false);
    private static final AtomicLong sRangeStart = new AtomicLong(-1);

    public static void main(String[] args) {
        int exit = 2;
        try {
            exit = run(args);
        } catch (Throwable error) {
            System.out.println("CHECK_CRASH " + error);
            error.printStackTrace(System.out);
            exit = 1;
        }
        System.out.println("SUMMARY checks=" + checks + " failures=" + failures
                + (failed.isEmpty() ? "" : " failed=" + failed));
        System.exit(failures == 0 ? 0 : 1);
    }

    private static int run(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("USAGE ComponentDownloaderCheck <component.zip> <workDir> [expectSha256]");
            return 2;
        }
        File zipFile = new File(args[0]);
        File workDir = new File(args[1]);
        String expectSha = args.length > 2 && !args[2].isEmpty() && !"-".equals(args[2])
                ? args[2].toLowerCase() : DOCUMENTED_SHA;
        if (!zipFile.isFile()) {
            System.out.println("CHECK_FAIL 组件包不存在：" + zipFile.getAbsolutePath());
            return 2;
        }
        if (workDir.exists() && !deleteTree(workDir)) {
            System.out.println("CHECK_FAIL 清不掉工作目录：" + workDir.getAbsolutePath());
            return 2;
        }
        if (!workDir.mkdirs()) {
            System.out.println("CHECK_FAIL 建不出工作目录：" + workDir.getAbsolutePath());
            return 2;
        }

        final byte[] zipBytes = Files.readAllBytes(zipFile.toPath());
        final String zipSha = ComponentInstaller.sha256(zipFile);
        final long zipSize = zipFile.length();
        final String zipName = "ocr-component-1.0.1.zip";

        System.out.println("CHECK_PACK file=" + zipFile.getAbsolutePath() + " bytes=" + zipSize
                + " sha256=" + zipSha);
        check("真包 sha256 == 文档 pin（" + expectSha.substring(0, 16) + "…）", expectSha.equals(zipSha),
                "expected=" + expectSha + " actual=" + zipSha);
        if (DOCUMENTED_SIZE == zipSize) {
            check("真包字节数 == 文档 14753207", true, "");
        } else {
            System.out.println("CHECK_WARN 真包字节数=" + zipSize + " ≠ 文档 " + DOCUMENTED_SIZE
                    + "（包被重建过？以盘上实测为准，不判 FAIL）");
        }

        HttpServer server = startServer(zipBytes, zipSha, zipSize, zipName);
        int port = server.getAddress().getPort();
        String base = "http://127.0.0.1:" + port + "/components/";
        System.out.println("CHECK_SERVER base=" + base);
        try {
            catalogs(base, zipSha, zipSize, zipName);
            downloadAndInstall(workDir, base, zipSha, zipSize, zipName);
            cacheHit(workDir, base, zipSha, zipSize, zipName);
            cacheReactivationAndRepair(workDir, base, zipSha, zipSize, zipName);
            cancelledDownload(workDir, base, zipSha, zipSize, zipName);
            abiMismatchKeepsPackage(workDir, base, zipSha, zipSize, zipName);
            shaMismatchCleansUp(workDir, base, zipSize, zipName);
            sizeMismatchCleansUp(workDir, base, zipSha, zipSize, zipName);
            httpNotFound(workDir, base);
            resumeAfterTruncation(workDir, base, zipSha, zipSize, zipName);
            discardPartial(workDir);
            transientMapping();
            if (args.length > 3 && !args[3].isEmpty()) {
                realCatalog(new File(args[3]), zipSha, zipSize, zipName);
            }
        } finally {
            server.stop(0);
        }
        for (String warning : warnings) {
            System.out.println("CHECK_WARN " + warning);
        }
        return failures == 0 ? 0 : 1;
    }

    // ---------------------------------------------------------------- 场景

    private static void catalogs(String base, String zipSha, long zipSize, String zipName) {
        ComponentDownloader.Catalog catalog = ComponentDownloader.Catalog.fetch(
                base + "components.json", 5000, 10000);
        check("清单 components 条数 == 1", catalog.size() == 1, "actual=" + catalog.size());
        check("清单 schema == 1", catalog.schema == 1, "actual=" + catalog.schema);
        ComponentDownloader.Catalog.Entry entry = catalog.entryOrNull("ocr");
        check("entryOrNull(ocr) 命中", entry != null, "null");
        if (entry == null) {
            return;
        }
        check("清单 version == 1.0.1", "1.0.1".equals(entry.version), "actual=" + entry.version);
        check("清单 versionCode == 2", entry.versionCode == 2, "actual=" + entry.versionCode);
        check("清单 minAppVersion == 465", entry.minAppVersion == 465, "actual=" + entry.minAppVersion);
        check("清单 sha256 与盘上实测一致", zipSha.equals(entry.sha256),
                "manifest=" + entry.sha256 + " disk=" + zipSha);
        check("清单 sizeBytes 与盘上实测一致", zipSize == entry.sizeBytes,
                "manifest=" + entry.sizeBytes + " disk=" + zipSize);
        check("清单 ABI 兼容 arm64-v8a", entry.abiCompatible("arm64-v8a"), "abi=" + entry.abi);
        check("清单 ABI 不兼容 armeabi-v7a", !entry.abiCompatible("armeabi-v7a"), "abi=" + entry.abi);
        check("相对 url 按清单目录解析", (base + zipName).equals(entry.resolvedUrl(base)),
                "resolved=" + entry.resolvedUrl(base));
        check("绝对 url 原样返回",
                "https://example.invalid/x.zip".equals(
                        newEntry("https://example.invalid/x.zip").resolvedUrl(base)),
                "absolute url 被改写了");
        check("entryOrNull(缺 id) == null", catalog.entryOrNull("nope") == null, "非 null");
        check("entryOrNull(ocr, 错误 ABI) == null",
                catalog.entryOrNull("ocr", "armeabi-v7a") == null, "非 null");
        check("清单 generatedAt 非空", catalog.generatedAt != null && !catalog.generatedAt.isEmpty(),
                "actual=" + catalog.generatedAt);

        expectCatalogError("清单 404 ⇒ CATALOG_FETCH_FAILED", base + "missing.json",
                ComponentDownloader.CODE_CATALOG_FETCH_FAILED);
        expectCatalogError("清单 JSON 坏 ⇒ CATALOG_INVALID", base + "bad.json",
                ComponentDownloader.CODE_CATALOG_INVALID);
    }

    private static void downloadAndInstall(File workDir, String base, String zipSha, long zipSize,
                                           String zipName) throws Exception {
        File root = new File(workDir, "components-t3");
        final List<long[]> progress = new ArrayList<long[]>();
        ComponentDownloader.Request request = ComponentDownloader.Request
                .of("ocr", "1.0.1", base + zipName, zipSha, zipSize)
                .deviceAbi("arm64-v8a");
        ComponentDownloader.Result result = ComponentDownloader.download(root, request,
                new ComponentDownloader.ProgressListener() {
                    @Override
                    public void onProgress(long bytesRead, long totalBytes) {
                        progress.add(new long[]{bytesRead, totalBytes});
                    }
                });
        System.out.println("CHECK_RESULT T3 " + result.summary());
        check("T3 下载+安装 ok", result.ok, "error=" + result.error + " message=" + result.message);
        check("T3 bytes == 包大小", result.bytes == zipSize, "bytes=" + result.bytes);
        check("T3 shaVerified", result.shaVerified, "false");
        check("T3 非缓存命中", !result.fromCache, "fromCache=true");
        check("T3 error 为空", result.error.isEmpty(), "error=" + result.error);
        check("T3 dir 非空且存在", result.dir != null && result.dir.isDirectory(),
                "dir=" + (result.dir == null ? "null" : result.dir.getAbsolutePath()));
        if (result.dir != null) {
            check("T3 版本目录里有 READY",
                    new File(result.dir, ComponentStore.READY_MARKER).isFile(), "缺 READY");
            File componentJson = new File(result.dir, "component.json");
            check("T3 版本目录里有 component.json", componentJson.isFile(), "缺 component.json");
            File dex = new File(result.dir, "dex/classes.dex");
            check("T3 版本目录里有 dex/classes.dex", dex.isFile(), "缺 dex");
            String active = ComponentStore.activeVersionOrNull(root, "ocr");
            check("T3 active == 1.0.1", "1.0.1".equals(active), "active=" + active);
            ComponentStore.ScanResult scan = ComponentStore.scan(root);
            check("T3 扫描可见 ocr 组件", scan.activeById.containsKey("ocr"), "scan=" + scan.summary());
            check("T3 扫描无 problems", scan.problems.isEmpty(), "problems=" + scan.problems);
        }
        check("T3 进度回调有被调用", !progress.isEmpty(), "0 次回调");
        if (!progress.isEmpty()) {
            long[] last = progress.get(progress.size() - 1);
            check("T3 最后一次进度 bytesRead == 包大小", last[0] == zipSize, "bytesRead=" + last[0]);
            check("T3 进度 totalBytes == 包大小", last[1] == zipSize, "totalBytes=" + last[1]);
        }
        check("T3 装好后不留 .part",
                !ComponentDownloader.partialFile(root, "ocr", "1.0.1").exists(), "part 还在");
        check("T3 装好后不留 .zip",
                !ComponentDownloader.verifiedZipFile(root, "ocr", "1.0.1").exists(), "zip 还在");
        JSONObject json = new JSONObject(result.toJson());
        check("T3 Result.toJson 可解析且 ok=true", json.optBoolean("ok", false), result.toJson());
    }

    private static void cacheHit(File workDir, String base, String zipSha, long zipSize, String zipName) {
        File root = new File(workDir, "components-t3");
        ComponentDownloader.Result again = ComponentDownloader.download(root,
                "ocr", "1.0.1", base + zipName, zipSha, zipSize, "arm64-v8a", null);
        System.out.println("CHECK_RESULT T4 " + again.summary());
        check("T4 第二次调用 ok", again.ok, "error=" + again.error);
        check("T4 第二次是缓存命中", again.fromCache, "fromCache=false");
        check("T4 第二次没花流量（bytes=0）", again.bytes == 0, "bytes=" + again.bytes);
        check("T4 缓存命中没有 dir 为空", again.dir != null && again.dir.isDirectory(),
                "dir=" + (again.dir == null ? "null" : again.dir.getAbsolutePath()));
    }

    private static void cacheReactivationAndRepair(File workDir, String base, String sha, long size,
                                                   String zipName) throws Exception {
        File root = new File(workDir, "components-t3");
        check("cache deactivate", ComponentStore.deactivate(root, "ocr"), "active missing");
        ComponentDownloader.Result restored = ComponentDownloader.download(root, "ocr", "1.0.1",
                base + zipName, sha, size, "arm64-v8a", null);
        check("cache reactivation succeeds without download", restored.ok && restored.fromCache, restored.summary());
        check("reactivated active contains only version", "1.0.1".equals(
                ComponentArchive.readText(ComponentStore.activeFile(root, "ocr"))), "bad active format");
        check("reactivated descriptor is usable", ComponentStore.activeOrNull(root, "ocr") != null, "null descriptor");

        File version = ComponentStore.versionDir(root, "ocr", "1.0.1");
        File manifest = new File(version, "component.json");
        ComponentArchive.writeText(manifest, "{}");
        ComponentDownloader.Result repaired = ComponentDownloader.download(root, "ocr", "1.0.1",
                base + zipName, sha, size, "arm64-v8a", null);
        check("READY with broken manifest triggers real repair", repaired.ok && !repaired.fromCache,
                repaired.summary());
        check("broken manifest repaired", ComponentStore.activeOrNull(root, "ocr") != null, "null descriptor");

        File dex = new File(version, ComponentManifest.read(version).dexName);
        byte[] original = Files.readAllBytes(dex.toPath());
        byte[] corrupt = original.clone();
        corrupt[corrupt.length - 1] ^= 1;
        Files.write(dex.toPath(), corrupt);
        repaired = ComponentDownloader.download(root, "ocr", "1.0.1", base + zipName,
                sha, size, "arm64-v8a", null);
        check("READY with bad file SHA triggers real repair", repaired.ok && !repaired.fromCache, repaired.summary());
        check("repair restores exact dex bytes", java.util.Arrays.equals(original, Files.readAllBytes(dex.toPath())), "dex differs");
        ComponentDownloader.Request forced = ComponentDownloader.Request.of("ocr", "1.0.1", base + zipName, sha, size)
                .deviceAbi("arm64-v8a").allowReplace(true);
        ComponentDownloader.Result replaced = ComponentDownloader.download(root, forced, null);
        check("explicit replacement bypasses healthy cache", replaced.ok && !replaced.fromCache, replaced.summary());
        int trash = 0;
        for (File child : ComponentStore.idDir(root, "ocr").listFiles()) {
            if (child.getName().startsWith(".trash-")) trash++;
        }
        check("replacement retains old directories for safe GC", trash >= 3, "trash=" + trash);
    }

    private static void cancelledDownload(File workDir, String base, String sha, long size, String zipName) {
        File root = new File(workDir, "components-cancelled");
        ComponentDownloader.Result result;
        try {
            result = ComponentDownloader.download(root, "ocr", "1.0.1", base + zipName, sha, size,
                    "arm64-v8a", (bytes, total) -> { if (bytes > 0) Thread.currentThread().interrupt(); });
        } finally {
            Thread.interrupted();
        }
        check("interrupted download reports named cancellation", !result.ok && "COMPONENT_CANCELLED".equals(result.error),
                result.summary());
        check("cancelled download never activates", ComponentStore.activeVersionOrNull(root, "ocr") == null, "active exists");
    }

    private static void abiMismatchKeepsPackage(File workDir, String base, String zipSha, long zipSize,
                                                String zipName) {
        File root = new File(workDir, "components-t5");
        ComponentDownloader.Request wrongAbi = ComponentDownloader.Request
                .of("ocr", "1.0.1", base + zipName, zipSha, zipSize)
                .deviceAbi("armeabi-v7a");
        ComponentDownloader.Result result = ComponentDownloader.download(root, wrongAbi, null);
        System.out.println("CHECK_RESULT T5 " + result.summary());
        check("T5 ABI 不符 ⇒ ok=false", !result.ok, "ok=true（应该失败）");
        check("T5 ABI 不符 ⇒ 安装器 code 原样透传（NATIVE_ABI_MISMATCH）",
                "NATIVE_ABI_MISMATCH".equals(result.error), "error=" + result.error);
        check("T5 ABI 不符 ⇒ hint 非空", !result.hint.isEmpty(), "hint 为空");
        check("T5 ABI 不符 ⇒ 没有装出 dir", result.dir == null, "dir 非 null");
        check("T5 装失败时包保留（重试不再下载）",
                ComponentDownloader.verifiedZipFile(root, "ocr", "1.0.1").isFile(), "zip 被删了");

        ComponentDownloader.Request rightAbi = ComponentDownloader.Request
                .of("ocr", "1.0.1", base + zipName, zipSha, zipSize)
                .deviceAbi("arm64-v8a");
        ComponentDownloader.Result retry = ComponentDownloader.download(root, rightAbi, null);
        System.out.println("CHECK_RESULT T5-retry " + retry.summary());
        check("T5 重试（正确 ABI）ok", retry.ok, "error=" + retry.error + " message=" + retry.message);
        check("T5 重试没有重新下载（bytes=0）", retry.bytes == 0, "bytes=" + retry.bytes);
        boolean reused = false;
        for (String warning : retry.warnings) {
            reused |= warning.contains("复用");
        }
        check("T5 重试的 warnings 说明复用了已校验包", reused, "warnings=" + retry.warnings);
    }

    private static void shaMismatchCleansUp(File workDir, String base, long zipSize, String zipName) {
        File root = new File(workDir, "components-t6");
        String bogusSha = repeat('0', 64);
        ComponentDownloader.Result result = ComponentDownloader.download(root, "ocr", "1.0.1",
                base + zipName, bogusSha, zipSize, "arm64-v8a", null);
        System.out.println("CHECK_RESULT T6 " + result.summary());
        check("T6 sha 不符 ⇒ ok=false", !result.ok, "ok=true");
        check("T6 sha 不符 ⇒ DOWNLOAD_SHA_MISMATCH",
                ComponentDownloader.CODE_SHA_MISMATCH.equals(result.error), "error=" + result.error);
        check("T6 sha 不符 ⇒ 不装（无 dir）", result.dir == null, "dir 非 null");
        check("T6 sha 不符 ⇒ 临时文件已删除",
                !ComponentDownloader.partialFile(root, "ocr", "1.0.1").exists(), "part 还在");
        check("T6 sha 不符 ⇒ 没有留下可复用包",
                !ComponentDownloader.verifiedZipFile(root, "ocr", "1.0.1").exists(), "zip 还在");
        check("T6 sha 不符 ⇒ 版本目录不存在",
                !new File(new File(root, "ocr"), "1.0.1").exists(), "版本目录被创建了");
    }

    private static void sizeMismatchCleansUp(File workDir, String base, String zipSha, long zipSize,
                                             String zipName) {
        File root = new File(workDir, "components-t7");
        ComponentDownloader.Result result = ComponentDownloader.download(root, "ocr", "1.0.1",
                base + zipName, zipSha, zipSize - 1000L, "arm64-v8a", null);
        System.out.println("CHECK_RESULT T7 " + result.summary());
        check("T7 大小不符（实际更大）⇒ ok=false", !result.ok, "ok=true");
        check("T7 大小不符 ⇒ DOWNLOAD_SIZE_MISMATCH",
                ComponentDownloader.CODE_SIZE_MISMATCH.equals(result.error), "error=" + result.error);
        check("T7 大小不符 ⇒ 临时文件已删除",
                !ComponentDownloader.partialFile(root, "ocr", "1.0.1").exists(), "part 还在");
        check("T7 大小不符 ⇒ 没装", result.dir == null, "dir 非 null");
    }

    private static void httpNotFound(File workDir, String base) {
        File root = new File(workDir, "components-t8");
        ComponentDownloader.Result result = ComponentDownloader.download(root, "ocr", "1.0.1",
                base + "missing.zip", repeat('a', 64), 123, "arm64-v8a", null);
        System.out.println("CHECK_RESULT T8 " + result.summary());
        check("T8 HTTP 404 ⇒ ok=false", !result.ok, "ok=true");
        check("T8 HTTP 404 ⇒ DOWNLOAD_HTTP_REJECTED（终态）",
                ComponentDownloader.CODE_HTTP_REJECTED.equals(result.error), "error=" + result.error);
        check("T8 HTTP 404 ⇒ message 里有点名 HTTP 404",
                result.message.contains("404"), "message=" + result.message);
    }

    private static void resumeAfterTruncation(File workDir, String base, String zipSha, long zipSize,
                                              String zipName) {
        File root = new File(workDir, "components-t9");
        sRangeSeen.set(false);
        sRangeStart.set(-1);
        sTruncateAfter.set(TRUNCATE_AFTER_BYTES);
        ComponentDownloader.Request request = ComponentDownloader.Request
                .of("ocr", "1.0.1", base + zipName, zipSha, zipSize)
                .deviceAbi("arm64-v8a")
                .maxAttempts(3);
        ComponentDownloader.Result result = ComponentDownloader.download(root, request, null);
        System.out.println("CHECK_RESULT T9 " + result.summary());
        check("T9 服务端断流后自动续传 ⇒ ok", result.ok, "error=" + result.error + " message="
                + result.message + " warnings=" + result.warnings);
        check("T9 服务端真的收到了 Range 请求", sRangeSeen.get(), "没收到 Range");
        check("T9 Range 起点 == 服务端已发出的字节数", sRangeStart.get() == TRUNCATE_AFTER_BYTES,
                "rangeStart=" + sRangeStart.get() + " 期望=" + TRUNCATE_AFTER_BYTES);
        boolean retried = false;
        for (String warning : result.warnings) {
            retried |= warning.contains("重试");
        }
        check("T9 warnings 如实记录了一次重试", retried, "warnings=" + result.warnings);
        if (result.dir != null) {
            String active = ComponentStore.activeVersionOrNull(root, "ocr");
            check("T9 续传装好后 active == 1.0.1", "1.0.1".equals(active), "active=" + active);
        }
        if (result.ok) {
            // 续传拼出来的包必须与源字节一致（sha 已经验过，这里再独立核一次大小）
            check("T9 续传结果字节数 == 包大小", result.bytes == zipSize, "bytes=" + result.bytes);
        }
    }

    private static void discardPartial(File workDir) throws Exception {
        File root = new File(workDir, "components-t10");
        if (!root.mkdirs() && !root.isDirectory()) {
            check("T10 建目录", false, root.getAbsolutePath());
            return;
        }
        File part = ComponentDownloader.partialFile(root, "ocr", "9.9.9");
        FileOutputStream output = new FileOutputStream(part);
        output.write(new byte[]{1, 2, 3});
        output.close();
        File zip = ComponentDownloader.verifiedZipFile(root, "ocr", "9.9.9");
        FileOutputStream output2 = new FileOutputStream(zip);
        output2.write(new byte[]{4, 5, 6});
        output2.close();
        boolean deleted = ComponentDownloader.discardPartial(root, "ocr", "9.9.9");
        check("T10 discardPartial 返回 true", deleted, "false");
        check("T10 discardPartial 删掉 .part", !part.exists(), "part 还在");
        check("T10 discardPartial 删掉 .zip", !zip.exists(), "zip 还在");
        check("T10 discardPartial 对不存在的东西返回 false",
                !ComponentDownloader.discardPartial(root, "ocr", "9.9.9"), "true");
        check("T10 不安全 id 的 partialFile 返回 null",
                ComponentDownloader.partialFile(root, "../etc", "1.0") == null, "非 null");
    }

    /** T12：用**真发布出去的** components.json（--catalog 传进来）验证 Java 客户端能解析它。 */
    private static void realCatalog(File file, String zipSha, long zipSize, String zipName) {
        System.out.println("CHECK_CATALOG file=" + file.getAbsolutePath());
        ComponentDownloader.Catalog catalog = ComponentDownloader.Catalog.read(file);
        check("T12 真清单可解析且非空", catalog.size() >= 1, "size=" + catalog.size());
        ComponentDownloader.Catalog.Entry entry = catalog.entryOrNull("ocr", "arm64-v8a");
        check("T12 真清单里有 ocr(arm64-v8a)", entry != null, "entryOrNull 返回 null");
        if (entry == null) {
            return;
        }
        check("T12 真清单 ocr.version == 1.0.1", "1.0.1".equals(entry.version), "version=" + entry.version);
        check("T12 真清单 ocr.versionCode == 2", entry.versionCode == 2, "versionCode=" + entry.versionCode);
        check("T12 真清单 ocr.minAppVersion == 465", entry.minAppVersion == 465,
                "minAppVersion=" + entry.minAppVersion);
        check("T12 真清单 ocr.sha256 == 盘上包实测", zipSha.equals(entry.sha256),
                "manifest=" + entry.sha256 + " disk=" + zipSha);
        check("T12 真清单 ocr.sizeBytes == 盘上包实测", zipSize == entry.sizeBytes,
                "manifest=" + entry.sizeBytes + " disk=" + zipSize);
        check("T12 真清单 ocr.url 是绝对 http(s) 且以包名结尾",
                entry.url.startsWith("http://") || entry.url.startsWith("https://"),
                "url=" + entry.url);
        check("T12 真清单 ocr.url 指向 " + zipName, entry.url.endsWith(zipName), "url=" + entry.url);
        check("T12 真清单 ocr.abi 与 arm64-v8a 兼容", entry.abiCompatible("arm64-v8a"), "abi=" + entry.abi);
        check("T12 真清单 ocr.notes 非空", !entry.notes.isEmpty(), "notes 为空");
    }

    private static void transientMapping() {
        check("isTransient(DOWNLOAD_NETWORK_FAILED)", ComponentDownloader.isTransient(
                ComponentDownloader.CODE_NETWORK_FAILED), "false");
        check("isTransient(DOWNLOAD_HTTP_FAILED)", ComponentDownloader.isTransient(
                ComponentDownloader.CODE_HTTP_FAILED), "false");
        check("isTransient(CATALOG_FETCH_FAILED)", ComponentDownloader.isTransient(
                ComponentDownloader.CODE_CATALOG_FETCH_FAILED), "false");
        check("isTransient(DOWNLOAD_LOCK_BUSY)", ComponentDownloader.isTransient(
                ComponentDownloader.CODE_LOCK_BUSY), "false");
        check("!isTransient(DOWNLOAD_SHA_MISMATCH)", !ComponentDownloader.isTransient(
                ComponentDownloader.CODE_SHA_MISMATCH), "true");
        check("!isTransient(DOWNLOAD_HTTP_REJECTED)", !ComponentDownloader.isTransient(
                ComponentDownloader.CODE_HTTP_REJECTED), "true");
        check("!isTransient(CATALOG_MISSING_COMPONENT)", !ComponentDownloader.isTransient(
                ComponentDownloader.CODE_CATALOG_MISSING_COMPONENT), "true");
        check("!isTransient(COMPONENT_MIN_APP_VERSION)", !ComponentDownloader.isTransient(
                ComponentDownloader.CODE_MIN_APP_VERSION), "true");
        check("DEFAULT_CATALOG_URL 指向 8080 的 components.json",
                ComponentDownloader.DEFAULT_CATALOG_URL.contains(":8080/components/components.json"),
                ComponentDownloader.DEFAULT_CATALOG_URL);
    }

    // ---------------------------------------------------------------- 本机 HTTP 服务

    private static final List<String> warnings = new ArrayList<String>();

    private static HttpServer startServer(final byte[] zipBytes, final String zipSha, final long zipSize,
                                          final String zipName) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newFixedThreadPool(4));
        server.createContext("/components/", new com.sun.net.httpserver.HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) {
                try {
                    String path = exchange.getRequestURI().getPath();
                    if (path.endsWith("/components.json")) {
                        sendJson(exchange, catalogJson(zipSha, zipSize, zipName));
                        return;
                    }
                    if (path.endsWith("/bad.json")) {
                        sendJson(exchange, "{ this is not json ");
                        return;
                    }
                    if (path.endsWith("/" + zipName)) {
                        sendZip(exchange, zipBytes);
                        return;
                    }
                    if (path.endsWith("/missing.zip")) {
                        exchange.sendResponseHeaders(404, -1);
                        exchange.close();
                        return;
                    }
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                } catch (Throwable error) {
                    System.out.println("CHECK_WARN 服务端异常：" + error);
                    try {
                        exchange.sendResponseHeaders(500, -1);
                    } catch (Throwable ignored) {
                    }
                    exchange.close();
                }
            }
        });
        server.start();
        return server;
    }

    /** 清单里故意用**相对 url**：同时验证「相对解析」这条真机上也可能踩的路径。 */
    private static String catalogJson(String zipSha, long zipSize, String zipName) {
        return "{\n"
                + "  \"schema\": 1,\n"
                + "  \"generatedAt\": \"2026-11-16T23:59:00+08:00\",\n"
                + "  \"components\": [{\n"
                + "    \"id\": \"ocr\",\n"
                + "    \"name\": \"OCR 组件\",\n"
                + "    \"version\": \"1.0.1\",\n"
                + "    \"versionCode\": 2,\n"
                + "    \"minAppVersion\": 465,\n"
                + "    \"abi\": \"arm64-v8a\",\n"
                + "    \"url\": \"" + zipName + "\",\n"
                + "    \"sha256\": \"" + zipSha + "\",\n"
                + "    \"sizeBytes\": " + zipSize + ",\n"
                + "    \"notes\": \"check harness\"\n"
                + "  }]\n"
                + "}";
    }

    private static void sendJson(HttpExchange exchange, String json) throws Exception {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        OutputStream out = exchange.getResponseBody();
        out.write(body);
        out.close();
        exchange.close();
    }

    /** 支持 Range（续传测试要它）；{@code sTruncateAfter>0} 时故意只发那么多就断开。 */
    private static void sendZip(HttpExchange exchange, byte[] zipBytes) throws Exception {
        String range = exchange.getRequestHeaders().getFirst("Range");
        long start = 0;
        long end = zipBytes.length - 1L;
        int code = 200;
        if (range != null && range.startsWith("bytes=")) {
            int dash = range.indexOf('-');
            if (dash > "bytes=".length()) {
                start = Long.parseLong(range.substring("bytes=".length(), dash).trim());
                if (range.length() > dash + 1) {
                    end = Math.min(end, Long.parseLong(range.substring(dash + 1).trim()));
                }
                code = 206;
                sRangeSeen.set(true);
                if (start == TRUNCATE_AFTER_BYTES) sRangeStart.set(start);
            }
        }
        long remainingAll = end - start + 1;
        exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
        if (code == 206) {
            exchange.getResponseHeaders().set("Content-Range",
                    "bytes " + start + "-" + end + "/" + zipBytes.length);
        }
        exchange.sendResponseHeaders(code, remainingAll);
        OutputStream out = exchange.getResponseBody();
        long limit = start == 0 ? sTruncateAfter.getAndSet(0) : 0;
        long remaining = limit > 0 ? Math.min(remainingAll, limit) : remainingAll;
        int offset = (int) start;
        int chunk = 64 * 1024;
        while (remaining > 0) {
            int write = (int) Math.min(chunk, remaining);
            out.write(zipBytes, offset, write);
            offset += write;
            remaining -= write;
        }
        if (limit > 0) {
            // 故意不写满 Content-Length 就断开：模拟弱网/服务端中断
            out.flush();
            exchange.close();
            return;
        }
        out.close();
        exchange.close();
    }

    /** 本地递归删除（ComponentArchive.deleteRecursively 是包内可见，校验器在默认包里用不到）。 */
    private static boolean deleteTree(File file) {
        if (file == null || !file.exists()) {
            return true;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        return file.delete() || !file.exists();
    }

    // ---------------------------------------------------------------- 断言工具

    private static void expectCatalogError(String label, String url, String expectedCode) {
        try {
            ComponentDownloader.Catalog.fetch(url, 5000, 10000);
            check(label, false, "没抛异常");
        } catch (ComponentException error) {
            check(label, expectedCode.equals(error.code), "code=" + error.code + " message=" + error.getMessage());
        }
    }

    /** 只用来验 resolvedUrl 的「绝对 url 原样返回」分支（拿一个现成 Entry 改 url 不现实，走解析）。 */
    private static ComponentDownloader.Catalog.Entry newEntry(String absoluteUrl) {
        String json = "{\"schema\":1,\"components\":[{\"id\":\"x\",\"version\":\"1.0\","
                + "\"url\":\"" + absoluteUrl + "\",\"sha256\":\"" + repeat('b', 64) + "\","
                + "\"sizeBytes\":1}]}";
        ComponentDownloader.Catalog catalog = ComponentDownloader.Catalog.parse(json);
        return catalog.entryOrNull("x");
    }

    private static String repeat(char value, int count) {
        StringBuilder text = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            text.append(value);
        }
        return text.toString();
    }

    private static void check(String label, boolean condition, String detail) {
        checks++;
        if (condition) {
            System.out.println("PASS " + label);
            return;
        }
        failures++;
        failed.add(label);
        System.out.println("FAIL " + label + (detail == null || detail.isEmpty() ? "" : " | " + detail));
    }
}
