package com.stardust.autojs.components;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * T08 R2：{@link ComponentDownloader} 下载前可用空间预检的离线 JVM 用例（不联网外部、不需要设备）。
 *
 * <p>覆盖：
 * <ul>
 *   <li>阈值纯函数：2×sizeBytes + 64 MiB；sizeBytes<=0 / 可用空间未知时放行；饱和加法不溢出；</li>
 *   <li>低空间：用覆盖 getUsableSpace() 的 File 注入 1 KB，download 在联网前返回
 *       DOWNLOAD_DISK_FULL（ok=false、hint 可执行、isTransient=true），
 *       旧 active（1.0.5）仍 requireActive 成功、目录逐文件哈希不变、无 .part/.zip/新版本目录；</li>
 *   <li>边界：usable == 阈值 放行（本机 HTTP 升级 1.0.5 → 1.0.6 成功）；usable == 阈值-1 拒绝且 0 次 HTTP 请求；</li>
 *   <li>getUsableSpace() 抛异常：不拦截（沿用旧行为），warnings 如实记录「跳过预检」。</li>
 * </ul>
 *
 * <p>运行（JDK 17；classpath 用已有 build 产物 + org.json 实现 + android.jar，产物只写 %TEMP%）：
 * 见 output/dp-fixes/T08.md。
 */
public final class ComponentDownloaderDiskSpaceTest {

    private static int checks = 0;
    private static final List<String> failures = new ArrayList<String>();
    private static final long MiB = 1024L * 1024L;

    private static void check(String name, boolean ok) { check(name, ok, ""); }

    private static void check(String name, boolean ok, String detail) {
        checks++;
        if (ok) {
            System.out.println("PASS " + name);
        } else {
            failures.add(name + (detail == null || detail.isEmpty() ? "" : "：" + detail));
            System.out.println("FAIL " + name + (detail == null || detail.isEmpty() ? "" : "：" + detail));
        }
    }

    public static void main(String[] args) {
        File work = null;
        try {
            work = Files.createTempDirectory("t08-disk-space-").toFile();
            thresholdHelpers();
            lowSpaceKeepsOldActive(new File(work, "low-space"));
            boundaryAtRequiredProceeds(new File(work, "boundary"));
            unknownUsableSpaceSkipsPrecheck(new File(work, "unknown"));
        } catch (Throwable error) {
            failures.add("CRASH " + error);
            error.printStackTrace(System.out);
        } finally {
            if (work != null) deleteTree(work);
        }
        System.out.println("SUMMARY checks=" + checks + " failures=" + failures.size()
                + (failures.isEmpty() ? "" : " failed=" + failures));
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // ------------------------------------------------------------------ 1) 阈值纯函数

    private static void thresholdHelpers() {
        long size = 1024L;
        long required = 2L * size + 64L * MiB;
        check("阈值 = 2×sizeBytes + 64 MiB",
                ComponentDownloader.requiredDownloadSpace(size) == required,
                "actual=" + ComponentDownloader.requiredDownloadSpace(size));
        check("sizeBytes<=0 ⇒ 阈值 0（无从估算，跳过）",
                ComponentDownloader.requiredDownloadSpace(0L) == 0L
                        && ComponentDownloader.requiredDownloadSpace(-1L) == 0L);
        check("超大 sizeBytes 饱和为 Long.MAX_VALUE，不溢出",
                ComponentDownloader.requiredDownloadSpace(Long.MAX_VALUE) == Long.MAX_VALUE
                        && ComponentDownloader.requiredDownloadSpace(Long.MAX_VALUE / 2L) == Long.MAX_VALUE);
        check("hasEnough：usable == 阈值 ⇒ true",
                ComponentDownloader.hasEnoughDownloadSpace(required, size));
        check("hasEnough：usable == 阈值-1 ⇒ false",
                !ComponentDownloader.hasEnoughDownloadSpace(required - 1L, size));
        check("hasEnough：sizeBytes<=0 ⇒ 放行",
                ComponentDownloader.hasEnoughDownloadSpace(0L, 0L));
        check("hasEnough：usable<0（取不到）⇒ 放行，不误拦",
                ComponentDownloader.hasEnoughDownloadSpace(-1L, size));
        check("hasEnough：usable=0 且 sizeBytes>0 ⇒ false",
                !ComponentDownloader.hasEnoughDownloadSpace(0L, size));
    }

    // ------------------------------------------------------------------ 2) 低空间：可重试错误 + 旧 active 不动

    private static void lowSpaceKeepsOldActive(File work) throws Exception {
        File root = new File(work, "components");
        File oldZip = archive(work, "1.0.5", 6, "old");
        ComponentInstaller.install(new ComponentInstaller.InstallRequest(root, oldZip)
                .expectedId("ocr").expectedVersion("1.0.5").expectedVersionCode(6).preserveNewer(true));
        check("前置：旧 active = 1.0.5",
                "1.0.5".equals(ComponentStore.requireActive(root, "ocr").version()));
        String before = tree(new File(root, "ocr"));

        File low = new File(root.getPath()) {
            @Override public long getUsableSpace() { return 1024L; }
        };
        final AtomicInteger progress = new AtomicInteger();
        long size = 10L * MiB;
        ComponentDownloader.Result result = ComponentDownloader.download(low,
                ComponentDownloader.Request.of("ocr", "1.0.6",
                                "http://127.0.0.1:1/must-not-download.zip", repeat('b', 64), size)
                        .deviceAbi("arm64-v8a").connectTimeoutMs(500).readTimeoutMs(500).maxAttempts(1),
                new ComponentDownloader.ProgressListener() {
                    @Override public void onProgress(long bytesRead, long totalBytes) { progress.incrementAndGet(); }
                });

        check("低空间 ⇒ ok=false、error=DOWNLOAD_DISK_FULL", !result.ok
                        && ComponentDownloader.CODE_DISK_FULL.equals(result.error)
                        && ComponentDownloader.CODE_DISK_FULL.equals(result.code()),
                result.summary());
        check("低空间 ⇒ message 点名 [DOWNLOAD_DISK_FULL] 与「剩余空间不足」",
                result.message.contains("[DOWNLOAD_DISK_FULL]") && result.message.contains("剩余空间不足")
                        && result.message.contains("MiB"),
                result.message);
        check("低空间 ⇒ hint 提示清理存储后重试且说明旧版本未删",
                result.hint.contains("清理设备存储") && result.hint.contains("旧版本"),
                result.hint);
        check("低空间 ⇒ 未开始下载：dir=null、bytes=0、无进度回调",
                result.dir == null && result.bytes == 0L && !result.shaVerified && progress.get() == 0,
                "dir=" + result.dir + " bytes=" + result.bytes + " progress=" + progress.get());
        check("低空间 ⇒ 可重试：Downloader/AutoProvisioner isTransient=true",
                ComponentDownloader.isTransient(ComponentDownloader.CODE_DISK_FULL)
                        && ComponentAutoProvisioner.isTransient(ComponentDownloader.CODE_DISK_FULL));
        check("低空间 ⇒ hintFor(DOWNLOAD_DISK_FULL) 也可用",
                ComponentDownloader.hintFor(ComponentDownloader.CODE_DISK_FULL).contains("清理"));

        check("低空间后旧 active 仍为 1.0.5 且 requireActive 通过",
                "1.0.5".equals(ComponentStore.requireActive(root, "ocr").version()));
        try {
            ComponentIntegrity.verify(ComponentStore.requireActive(root, "ocr").versionDir());
            check("低空间后旧版本 ComponentIntegrity.verify 通过", true, "");
        } catch (Exception broken) {
            check("低空间后旧版本 ComponentIntegrity.verify 通过", false, String.valueOf(broken));
        }
        check("低空间后旧版本目录逐文件哈希完全未变", before.equals(tree(new File(root, "ocr"))));
        check("低空间后没有 1.0.6 目录、没有 .part/.zip 下载残留",
                !new File(root, "ocr/1.0.6").exists()
                        && !ComponentDownloader.partialFile(root, "ocr", "1.0.6").exists()
                        && !ComponentDownloader.verifiedZipFile(root, "ocr", "1.0.6").exists());
    }

    // ------------------------------------------------------------------ 3) 边界：阈值-1 拒绝 / 阈值放行

    private static void boundaryAtRequiredProceeds(File work) throws Exception {
        File root = new File(work, "components");
        File oldZip = archive(work, "1.0.5", 6, "old");
        ComponentInstaller.install(new ComponentInstaller.InstallRequest(root, oldZip)
                .expectedId("ocr").expectedVersion("1.0.5").expectedVersionCode(6).preserveNewer(true));

        File newZip = archive(work, "1.0.6", 7, "new");
        final byte[] body = Files.readAllBytes(newZip.toPath());
        final String sha = hex(MessageDigest.getInstance("SHA-256").digest(body));
        final AtomicInteger hits = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ocr-1.0.6.zip", new HttpHandler() {
            @Override public void handle(HttpExchange exchange) throws IOException {
                hits.incrementAndGet();
                exchange.sendResponseHeaders(200, body.length);
                OutputStream out = exchange.getResponseBody();
                try { out.write(body); } finally { out.close(); exchange.close(); }
            }
        });
        server.start();
        try {
            final long required = ComponentDownloader.requiredDownloadSpace(body.length);
            final String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/ocr-1.0.6.zip";

            File oneShort = new File(root.getPath()) {
                @Override public long getUsableSpace() { return required - 1L; }
            };
            ComponentDownloader.Result denied = ComponentDownloader.download(oneShort,
                    ComponentDownloader.Request.of("ocr", "1.0.6", url, sha, body.length)
                            .deviceAbi("arm64-v8a").maxAttempts(1), null);
            check("边界 usable == 阈值-1 ⇒ DOWNLOAD_DISK_FULL，且 0 次 HTTP 请求、active 仍 1.0.5",
                    ComponentDownloader.CODE_DISK_FULL.equals(denied.error) && hits.get() == 0
                            && "1.0.5".equals(ComponentStore.requireActive(root, "ocr").version()),
                    denied.summary() + " hits=" + hits.get());

            File exactly = new File(root.getPath()) {
                @Override public long getUsableSpace() { return required; }
            };
            ComponentDownloader.Result allowed = ComponentDownloader.download(exactly,
                    ComponentDownloader.Request.of("ocr", "1.0.6", url, sha, body.length)
                            .deviceAbi("arm64-v8a").maxAttempts(1), null);
            check("边界 usable == 阈值 ⇒ 放行并成功升级到 1.0.6（1 次 HTTP）",
                    allowed.ok && "1.0.6".equals(allowed.version) && hits.get() == 1,
                    allowed.summary() + " hits=" + hits.get() + " message=" + allowed.message);
            check("边界放行后 active=1.0.6",
                    "1.0.6".equals(ComponentStore.requireActive(root, "ocr").version()));
        } finally {
            server.stop(0);
        }
    }

    // ------------------------------------------------------------------ 4) 读不到可用空间：不误拦

    private static void unknownUsableSpaceSkipsPrecheck(File work) throws Exception {
        File root = new File(work, "components");
        File oldZip = archive(work, "1.0.5", 6, "old");
        ComponentInstaller.install(new ComponentInstaller.InstallRequest(root, oldZip)
                .expectedId("ocr").expectedVersion("1.0.5").expectedVersionCode(6).preserveNewer(true));
        File throwing = new File(root.getPath()) {
            @Override public long getUsableSpace() { throw new SecurityException("fixture: usable space unavailable"); }
        };
        ComponentDownloader.Result result = ComponentDownloader.download(throwing,
                ComponentDownloader.Request.of("ocr", "1.0.6", "http://127.0.0.1:1/unreachable.zip",
                                repeat('c', 64), 1024L)
                        .deviceAbi("arm64-v8a").connectTimeoutMs(300).readTimeoutMs(300).maxAttempts(1), null);
        check("getUsableSpace 抛异常 ⇒ 不返回 DOWNLOAD_DISK_FULL（沿用旧流程）",
                !ComponentDownloader.CODE_DISK_FULL.equals(result.error), result.summary());
        boolean warned = false;
        for (String warning : result.warnings) {
            if (warning.contains("跳过下载前空间预检")) warned = true;
        }
        check("getUsableSpace 抛异常 ⇒ warnings 如实记录「跳过下载前空间预检」", warned,
                result.warnings.toString());
    }

    // ------------------------------------------------------------------ fixture / 小工具

    /** 最小可安装组件包（仿 ComponentDownloadVersionSafetyTest）：component.json + dex + 一个资产。 */
    private static File archive(File work, String version, int code, String content) throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<String, byte[]>();
        files.put("dex/classes.dex", ("dex\n035\0" + content).getBytes(StandardCharsets.UTF_8));
        files.put("assets/scripts/index.js", ("module.exports='" + content + "';").getBytes(StandardCharsets.UTF_8));
        JSONObject hashes = new JSONObject();
        for (Map.Entry<String, byte[]> file : files.entrySet()) {
            hashes.put(file.getKey(), hex(MessageDigest.getInstance("SHA-256").digest(file.getValue())));
        }
        JSONObject manifest = new JSONObject().put("schema", 1).put("id", "ocr").put("version", version)
                .put("versionCode", code)
                .put("entry", new JSONObject().put("dex", "dex/classes.dex")
                        .put("class", "fixture.Registry").put("method", "loadDefault"))
                .put("native", new JSONObject().put("load", "none").put("libraries", new JSONArray()))
                .put("files", hashes);
        files.put("component.json", manifest.toString().getBytes(StandardCharsets.UTF_8));
        File dir = new File(work, "zips");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("mkdirs failed: " + dir);
        File archive = new File(dir, "ocr-" + version + ".zip");
        ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(archive));
        try {
            for (Map.Entry<String, byte[]> file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue());
                zip.closeEntry();
            }
        } finally {
            zip.close();
        }
        return archive;
    }

    private static String repeat(char ch, int count) {
        StringBuilder out = new StringBuilder(count);
        for (int i = 0; i < count; i++) out.append(ch);
        return out.toString();
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(String.format("%02x", b & 255));
        return out.toString();
    }

    private static String sha256(File file) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file.toPath())));
    }

    /** 目录内容快照（相对路径 + 大小 + sha256），用于证明失败预检没有动旧版本任何字节。 */
    private static String tree(File directory) throws Exception {
        StringBuilder out = new StringBuilder();
        walk(directory, "", out);
        return out.toString();
    }

    private static void walk(File file, String relative, StringBuilder out) throws Exception {
        if (file.isDirectory()) {
            out.append(relative).append("|dir\n");
            File[] children = file.listFiles();
            if (children == null) return;
            Arrays.sort(children, new Comparator<File>() {
                @Override public int compare(File a, File b) { return a.getName().compareTo(b.getName()); }
            });
            for (File child : children) {
                walk(child, relative + "/" + child.getName(), out);
            }
        } else {
            out.append(relative).append('|').append(file.length()).append('|').append(sha256(file)).append('\n');
        }
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        file.delete();
    }
}
