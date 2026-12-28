package com.stardust.autojs.components;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.concurrent.CancellationException;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 组件「首次使用时联网下载」：{@code url → 临时文件（可续传）→ sha256 + 大小校验 → ComponentInstaller.install}。
 *
 * <p><b>为什么需要它</b>：B 方案把 OCR（14.75 MB 组件包）从主程序里摘掉，用户第一次 {@code $ocr} 时才下载；
 * 下载期间/失败时脚本侧<b>回落现有 APK 插件路径</b>（那条链路一个字都没改，见 {@link ComponentOcrBridge}）。
 * 所以本类守三条硬约束：
 * <ol>
 *   <li><b>永不抛</b>：Context 为 null、断网、清单坏、安装失败……全部收敛成 {@link Result#ok}{@code =false} +
 *       {@link Result#error}（纯 code）+ {@link Result#hint}（可抄的修法）。调用方（provisioner / UI）据此决定
 *       「瞬态 ⇒ 稍后重试」还是「终态 ⇒ 回落 APK 插件路径」；</li>
 *   <li><b>绝不静默</b>：每个失败都进 logcat（{@code C-COMP} 前缀，和 UI 详情同源）；「这次没校验什么 / 复用了什么」
 *       写进 {@link Result#warnings}（沿用 {@link ComponentInstaller.Result#warnings} 的口径）；</li>
 *   <li><b>不重造轮子</b>：HTTP→临时文件→校验照 {@code Node24RuntimeDownloader.java:53-127}；
 *       原子改名 / 跨进程 FileLock / 并发串行化照 {@code Node24RuntimeFileCache.java:27-44}；
 *       解压/逐文件 sha/READY/切 active 全部交给 {@link ComponentInstaller}（真机已验证的那套）。
 *       本类只负责「把正确的字节放到磁盘上，然后交给安装器」。</li>
 * </ol>
 *
 * <p><b>磁盘布局</b>：
 * <pre>
 * &lt;filesDir&gt;/components/
 *   .download.lock                     下载锁（FileLock 载体；与安装锁 .install.lock 分开，避免自锁）
 *   .download-&lt;id&gt;-&lt;version&gt;.part      下载中的临时文件（可续传：被打断后下次发 Range 接着下）
 *   .download-&lt;id&gt;-&lt;version&gt;.part.identity  绑定同一文件的 SHA-256 和长度
 *   .download-&lt;id&gt;-&lt;version&gt;.part.ranges/   已下载、尚未并入连续前缀的分段
 *   .download-&lt;id&gt;-&lt;version&gt;.zip       已下完且校验通过的包（安装失败时保留 ⇒ 重试不再花流量）
 *   &lt;id&gt;/&lt;version&gt;/…                  安装器最终落地的位置（ComponentInstaller/ComponentStore 的老布局）
 * </pre>
 * {@link ComponentStore#scan} 和 {@link ComponentGc} 跳过点开头的缓存路径。
 *
 * <p><b>锁的层次</b>（与安装器同思路，两级都要）：静态对象 = 同进程串行（FileLock 是「每 JVM」语义，同 JVM
 * 重叠会抛 {@link OverlappingFileLockException}）+ {@link FileLock} = 跨进程（宿主主进程 / {@code :script} /
 * {@code :node24*}）。持下载锁期间调 {@link ComponentInstaller#install} 会再拿安装锁 ⇒ 锁序恒为
 * 「下载锁 → 安装锁」；安装器/GC 从不反向拿下载锁，因此不会死锁。
 *
 * <p>大文件由 {@link SegmentedTransfer} 并行下载，最终仍由本类验完整包的大小和 SHA-256。
 * 已签名依赖组在整组激活后才释放校验通过的 ZIP，重试仍校验每个附件。
 */
public final class ComponentDownloader {

    public static final String TAG = "ComponentDownloader";

    /** 下载锁文件名（放在组件根目录；与 {@link ComponentStore#LOCK_FILE} 分开，避免安装期间自锁）。 */
    public static final String LOCK_FILE = ".download.lock";
    /** 下载临时文件前缀（{@code .} 开头 + 文件而非目录 ⇒ 扫描/GC 都看不见）。 */
    public static final String PART_PREFIX = ".download-";
    public static final String PART_SUFFIX = ".part";
    /** 已下完且校验通过的包的后缀（安装失败时保留，重试不再走网络）。 */
    public static final String VERIFIED_ZIP_SUFFIX = ".zip";
    /** READY 标记里的来源（{@link ComponentInstaller.InstallRequest#source}）。 */
    public static final String SOURCE_DOWNLOAD = "download";

    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 15000;
    public static final int DEFAULT_READ_TIMEOUT_MS = 60000;
    /** 网络层（IO/5xx/408/429/416）的最大尝试次数；sha/大小不符不重试。 */
    public static final int DEFAULT_MAX_ATTEMPTS = 2;
    /** 进度回调节流：每 256 KB 或百分比跨 5% 才回一次（不刷爆 UI）。 */
    public static final long PROGRESS_STEP_BYTES = 256L * 1024L;
    /** 下载前可用空间预检的固定余量（解压/临时文件）：至少需要 2×sizeBytes + 此值。 */
    public static final long DISK_SPACE_HEADROOM_BYTES = 64L * 1024L * 1024L;

    /** Default public component release. A configured catalog is additional and never disables it. */
    public static final String DEFAULT_CATALOG_URL = "https://raw.githubusercontent.com/Jdkshen/ai.js-pro/component-release/components.json";
    private static volatile String defaultCatalogOverrideForTests;

    static void setDefaultCatalogUrlForTests(String url) { defaultCatalogOverrideForTests=url; }
    static String defaultCatalogUrl() {
        return defaultCatalogOverrideForTests==null?DEFAULT_CATALOG_URL:defaultCatalogOverrideForTests;
    }
    public static List<String> catalogUrls(String configured) {
        return ComponentCatalogSources.urls(normalizedConfiguredSource(configured),defaultCatalogUrl());
    }
    private static String normalizedConfiguredSource(String configured) {
        return configured==null||DEFAULT_CATALOG_URL.equals(configured.trim())?defaultCatalogUrl():configured;
    }
    static String catalogRequestUrl(String logicalUrl,long now) {
        if(!DEFAULT_CATALOG_URL.equals(logicalUrl)) return logicalUrl;
        // The official Contents API serves raw file bytes while preserving the logical raw
        // catalog identity. Some mobile networks reset raw.githubusercontent.com connections.
        return "https://api.github.com/repos/Jdkshen/ai.js-pro/contents/components.json?ref=component-release"
                +"&_aijs_components="+now;
    }
    static String catalogAcceptHeader(String logicalUrl) {
        return DEFAULT_CATALOG_URL.equals(logicalUrl)?"application/vnd.github.raw+json":"application/json";
    }

    // ------------------------------------------------------------------ 失败码（Result.error 的取值）

    public static final String CODE_BAD_REQUEST = "DOWNLOAD_BAD_REQUEST";
    public static final String CODE_BAD_SHA = "DOWNLOAD_BAD_SHA";
    public static final String CODE_LOCK_FAILED = "DOWNLOAD_LOCK_FAILED";
    public static final String CODE_LOCK_BUSY = "DOWNLOAD_LOCK_BUSY";
    public static final String CODE_BUSY = "DOWNLOAD_BUSY";
    /** 瞬态：5xx / 408 / 429 / 416（服务器侧的临时问题）。 */
    public static final String CODE_HTTP_FAILED = "DOWNLOAD_HTTP_FAILED";
    /** 终态：4xx（404/403/410…）—— 源上就没有这个文件，重试无意义。 */
    public static final String CODE_HTTP_REJECTED = "DOWNLOAD_HTTP_REJECTED";
    public static final String CODE_NETWORK_FAILED = "DOWNLOAD_NETWORK_FAILED";
    public static final String CODE_SIZE_MISMATCH = "DOWNLOAD_SIZE_MISMATCH";
    public static final String CODE_SHA_MISMATCH = "DOWNLOAD_SHA_MISMATCH";
    public static final String CODE_DISK_FAILED = "DOWNLOAD_DISK_FAILED";
    /** 瞬态：下载前可用空间预检不足（清理存储后可重试；不删旧 active/旧版本）。 */
    public static final String CODE_DISK_FULL = "DOWNLOAD_DISK_FULL";
    public static final String CODE_INSTALL_FAILED = "DOWNLOAD_INSTALL_FAILED";
    /** 终态：本类内部不该发生的异常（有 bug），已记 logcat。 */
    public static final String CODE_INTERNAL = "DOWNLOAD_INTERNAL_ERROR";
    public static final String CODE_CATALOG_FETCH_FAILED = "CATALOG_FETCH_FAILED";
    public static final String CODE_CATALOG_INVALID = "CATALOG_INVALID";
    public static final String CODE_CATALOG_MISSING_COMPONENT = "CATALOG_MISSING_COMPONENT";
    public static final String CODE_CATALOG_ABI_UNAVAILABLE = "CATALOG_ABI_UNAVAILABLE";
    public static final String CODE_MIN_APP_VERSION = "COMPONENT_MIN_APP_VERSION";

    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");
    private static final String USER_AGENT = "AI.js Pro ComponentDownloader";
    /** 清单体积上限（几 KB 的东西；超了就是坏了，不静默截断）。 */
    private static final int MAX_CATALOG_BYTES = 1024 * 1024;

    /** 同进程串行化（{@link FileLock} 只解决跨进程）。 */
    private static final ReentrantLock IN_PROCESS_LOCK = new ReentrantLock();

    /** Reject a local active download before opening/closing its POSIX lock inode again. */
    public static ComponentInstaller.RemovalLock acquireRemovalLock(File root) {
        return ComponentInstaller.tryRemovalLock(root, LOCK_FILE, IN_PROCESS_LOCK);
    }

    private ComponentDownloader() { }

    // ------------------------------------------------------------------ 回调 / 请求 / 结果

    /** 下载进度（{@code totalBytes <= 0} = 未知）。在下载线程上同步回调，实现别做重活。 */
    public interface ProgressListener {
        void onProgress(long bytesRead, long totalBytes);
    }

    /** 下载请求（链式 setter，避免一个 10 参构造；与 {@link ComponentInstaller.InstallRequest} 同风格）。 */
    public static final class Request {
        public String id;
        public String version;
        /** Null means the catalog/caller did not declare a versionCode (legacy compatibility). */
        public Integer versionCode;
        /** Host versionCode, not the catalogue entry's versionCode or minAppVersion. */
        public int appVersionCode;
        public String url;
        /** 小写十六进制 SHA-256（必填：没指纹就不下载，见 {@link #CODE_BAD_SHA}）。 */
        public String sha256;
        /** 期望字节数；{@code <=0} = 不校验大小（会写进 warnings，不静默）。 */
        public long sizeBytes;
        /** 设备首选 ABI；null/空 = 不校验（离线用例/发布侧预检用）。 */
        public String deviceAbi;
        public int connectTimeoutMs = DEFAULT_CONNECT_TIMEOUT_MS;
        public int readTimeoutMs = DEFAULT_READ_TIMEOUT_MS;
        public int maxAttempts = DEFAULT_MAX_ATTEMPTS;
        /** 是否续传（{@code .part} 已存在时发 Range）；默认 true。 */
        public boolean resume = true;
        private boolean hasMirror;

        Request route(boolean hasMirror) {
            this.hasMirror = hasMirror;
            return connectTimeoutMs(ComponentTransfer.CONNECT_MS)
                    .readTimeoutMs(hasMirror ? ComponentTransfer.READ_MS : 15000).maxAttempts(1);
        }
        /** 同版本目录已存在时是否覆盖安装（默认 false：.so 不可卸载，覆盖请 bump version）。 */
        public boolean allowReplace;

        public static Request of(String id, String version, String url, String sha256, long sizeBytes) {
            Request request = new Request();
            request.id = id;
            request.version = version;
            request.url = url;
            request.sha256 = sha256;
            request.sizeBytes = sizeBytes;
            return request;
        }

        public Request deviceAbi(String value) {
            this.deviceAbi = value;
            return this;
        }

        public Request versionCode(int value) { versionCode=value; return this; }
        public Request appVersionCode(int value) { appVersionCode=value; return this; }

        public Request connectTimeoutMs(int value) {
            this.connectTimeoutMs = value <= 0 ? DEFAULT_CONNECT_TIMEOUT_MS : value;
            return this;
        }

        public Request readTimeoutMs(int value) {
            this.readTimeoutMs = value <= 0 ? DEFAULT_READ_TIMEOUT_MS : value;
            return this;
        }

        public Request maxAttempts(int value) {
            this.maxAttempts = value <= 0 ? DEFAULT_MAX_ATTEMPTS : value;
            return this;
        }

        public Request resume(boolean value) {
            this.resume = value;
            return this;
        }

        public Request allowReplace(boolean value) {
            this.allowReplace = value;
            return this;
        }
    }

    /**
     * 一次下载 + 安装的全部事实（日志 / UI / 用例同源）。
     *
     * <p>语义边界（别用错判据）：
     * <ul>
     *   <li>{@code ok=true && fromCache=true} ⇒ 本机<b>已有</b>该版本目录，本次没联网（{@code shaVerified=false}）；</li>
     *   <li>{@code ok=true && shaVerified=true} ⇒ 本次<b>真下载</b>（或复用了上次已校验的包）并过了 sha256；</li>
     *   <li>{@code ok=false} ⇒ 只看 {@code error}/{@code message}/{@code hint}，{@code dir} 为 null。</li>
     * </ul>
     */
    public static final class Result {
        public final boolean ok;
        public final String id;
        public final String version;
        /** Actual installed/retained release code; zero on failure or legacy metadata. */
        public final int versionCode;
        /** 已安装的版本目录 {@code <root>/<id>/<version>/}；失败为 null。 */
        public final File dir;
        /** 本次实际下载字节数（缓存命中 / 复用已下载包为 0）。 */
        public final long bytes;
        /** 本次的包过了 sha256（缓存命中为 false）。 */
        public final boolean shaVerified;
        /** 本机已有同版本，本次没联网。 */
        public final boolean fromCache;
        /** 失败 code（纯 code，无中文；成功为 ""）。 */
        public final String error;
        /** 人类可读中文详情（含 code 前缀与绝对路径）；成功为 ""。 */
        public final String message;
        /** 可抄的修法；无则 ""。 */
        public final String hint;
        public final long elapsedMs;
        /** 如实记录「这次没校验什么 / 复用了什么 / 谁被打断」，非空要显示或进日志。 */
        public final List<String> warnings;
        /** Catalog used for this actual release; empty if only a newer local release was retained. */
        public final String selectedSource;

        private Result(boolean ok, String id, String version, int versionCode, File dir, long bytes, boolean shaVerified,
                       boolean fromCache, String error, String message, String hint, long elapsedMs,
                       List<String> warnings) {
            this(ok,id,version,versionCode,dir,bytes,shaVerified,fromCache,error,message,hint,elapsedMs,warnings,"");
        }

        private Result(boolean ok,String id,String version,int versionCode,File dir,long bytes,boolean shaVerified,
                       boolean fromCache,String error,String message,String hint,long elapsedMs,List<String> warnings,String selectedSource) {
            this.ok = ok;
            this.id = id;
            this.version = version;
            this.versionCode = versionCode;
            this.dir = dir;
            this.bytes = bytes;
            this.shaVerified = shaVerified;
            this.fromCache = fromCache;
            this.error = error == null ? "" : error;
            this.message = message == null ? "" : message;
            this.hint = hint == null ? "" : hint;
            this.elapsedMs = elapsedMs;
            this.selectedSource=selectedSource==null?"":selectedSource;
            this.warnings = Collections.unmodifiableList(warnings == null
                    ? new ArrayList<String>() : new ArrayList<String>(warnings));
        }

        Result atSource(String source,List<String> diagnostics) {
            List<String> combined=new ArrayList<>(diagnostics);combined.addAll(warnings);
            return new Result(ok,id,version,versionCode,dir,bytes,shaVerified,fromCache,error,message,hint,elapsedMs,combined,source);
        }

        static Result ok(String id, String version, File dir, long bytes, boolean shaVerified,
                         boolean fromCache, long started, List<String> warnings) {
            return ok(id,version,dir,bytes,shaVerified,fromCache,started,warnings,0);
        }

        static Result ok(String id, String version, File dir, long bytes, boolean shaVerified,
                         boolean fromCache, long started, List<String> warnings, int versionCode) {
            return new Result(true, id, version, versionCode, dir, bytes, shaVerified, fromCache, "", "", "",
                    elapsedMs(started), warnings);
        }

        static Result fail(String id, String version, String code, String message, String hint,
                           long started, List<String> warnings) {
            return new Result(false, id, version, 0, null, 0, false, false, code, message, hint,
                    elapsedMs(started), warnings);
        }

        static Result failWith(String id, String version, String code, String message, String hint,
                               long bytes, boolean shaVerified, long started, List<String> warnings) {
            return new Result(false, id, version, 0, null, bytes, shaVerified, false, code, message, hint,
                    elapsedMs(started), warnings);
        }

        /** {@link #error} 的别名（调用方统一用 {@code result.code()} 也行）。 */
        public String code() {
            return error;
        }

        public String summary() {
            return "ok=" + ok + " id=" + id + " version=" + version + " versionCode=" + versionCode
                    + " bytes=" + bytes + " shaVerified=" + shaVerified + " fromCache=" + fromCache
                    + " error=" + (error.isEmpty() ? "<none>" : error) + " elapsedMs=" + elapsedMs
                    + " warnings=" + warnings.size()
                    + " dir=" + (dir == null ? "<none>" : dir.getAbsolutePath());
        }

        public String toJson() {
            try {
                JSONObject json = new JSONObject();
                json.put("ok", ok);
                json.put("id", id == null ? JSONObject.NULL : id);
                json.put("version", version == null ? JSONObject.NULL : version);
                json.put("versionCode", versionCode);
                json.put("selectedSource",selectedSource);
                json.put("dir", dir == null ? JSONObject.NULL : dir.getAbsolutePath());
                json.put("bytes", bytes);
                json.put("shaVerified", shaVerified);
                json.put("fromCache", fromCache);
                json.put("error", error);
                json.put("message", message);
                json.put("hint", hint);
                json.put("elapsedMs", elapsedMs);
                JSONArray jsonWarnings = new JSONArray();
                for (String warning : warnings) {
                    jsonWarnings.put(warning);
                }
                json.put("warnings", jsonWarnings);
                return json.toString();
            } catch (JSONException error) {
                return "{\"ok\":false,\"error\":\"" + CODE_INTERNAL
                        + "\",\"message\":\"Result.toJson 失败\"}";
            }
        }
    }

    // ------------------------------------------------------------------ 公开入口（全部阻塞、全部永不抛）

    /**
     * 下载并安装一个组件（<b>主入口</b>；组件根与 ABI 由 {@code Context} 推出）。
     *
     * <p>阻塞调用线程（14.7 MB 包在真机上估计几秒~十几秒）⇒ 调用方必须放后台线程。失败不抛，看 {@link Result#error}。
     */
    public static Result download(Context host, String id, String version, String url, String sha256,
                                  long sizeBytes, ProgressListener listener) {
        return download(host, Request.of(id, version, url, sha256, sizeBytes), listener);
    }

    /** 同上，但用链式 {@link Request}（可改超时/续传/覆盖策略）。 */
    public static Result download(Context host, Request request, ProgressListener listener) {
        long started = System.currentTimeMillis();
        List<String> warnings = new ArrayList<String>();
        if (host == null) {
            return Result.fail(requestId(request), requestVersion(request), CODE_BAD_REQUEST,
                    "[DOWNLOAD_BAD_REQUEST] Context 为 null，无法定位 <filesDir>/components",
                    "调用方传入 Activity/Application 的 Context（本类只在调用期间用它的 filesDir）",
                    started, warnings);
        }
        try {
            ComponentRegistry.installAndroidSink();
            File root = ComponentRegistry.root(host);
            if (request != null) request.appVersionCode = ComponentRegistry.hostAppVersionCode(host);
            if (request != null && trimToEmpty(request.deviceAbi).isEmpty()) {
                String abi = safeDeviceAbi(warnings);
                if (!trimToEmpty(abi).isEmpty()) {
                    request.deviceAbi = abi;
                }
            }
            return downloadCore(root, root, request, listener, warnings, started);
        } catch (RuntimeException unexpected) {
            if (unexpected instanceof ComponentException) {
                ComponentException error = (ComponentException) unexpected;
                return Result.fail(requestId(request), requestVersion(request), error.code,
                        error.getMessage(), hintForInstall(error.code), started, warnings);
            }
            ComponentLog.e(TAG, "download 意外失败：" + unexpected, unexpected);
            return Result.fail(requestId(request), requestVersion(request), CODE_INTERNAL,
                    "[DOWNLOAD_INTERNAL_ERROR] 下载入口意外失败：" + unexpected,
                    "这是本类的 bug（不该发生），已记 logcat " + TAG + "；本版应回落 APK 插件路径",
                    started, warnings);
        }
    }

    /**
     * 纯 Java 入口（<b>无 android 依赖</b>，离线用例/发布侧预检都能跑）：
     * {@code componentsRoot = <filesDir>/components}。
     *
     * @param deviceAbi 设备首选 ABI；null/空 = 不校验 ABI
     */
    public static Result download(File componentsRoot, String id, String version, String url, String sha256,
                                  long sizeBytes, String deviceAbi, ProgressListener listener) {
        Request request = Request.of(id, version, url, sha256, sizeBytes);
        request.deviceAbi = deviceAbi;
        return download(componentsRoot, request, listener);
    }

    public static Result download(File componentsRoot, Request request, ProgressListener listener) {
        return downloadInto(componentsRoot, componentsRoot, request, listener);
    }

    // Signed transactions install into a disposable staging root. Keep only checked download
    // state outside that stage, under the exact same cache lock as ordinary component updates.
    static Result downloadInto(File componentsRoot, File cacheRoot, Request request, ProgressListener listener) {
        long started = System.currentTimeMillis();
        List<String> warnings = new ArrayList<String>();
        try {
            return downloadCore(componentsRoot, cacheRoot, request, listener, warnings, started);
        } catch (RuntimeException error) {
            String code = error instanceof ComponentException ? ((ComponentException) error).code : CODE_INTERNAL;
            return Result.fail(requestId(request), requestVersion(request), code,
                    String.valueOf(error), hintForInstall(code), started, warnings);
        }
    }

    /**
     * 一站式：拉组件清单 → 选条目（ABI + minAppVersion 判定）→ 下载 → 安装。
     *
     * <p>清单拉不到 ⇒ 立刻 {@code ok=false + CATALOG_FETCH_FAILED}（<b>不下载、不阻塞</b>）；调用方据此
     * 不启动后台任务、直接走 APK 插件回落 —— 这正是 B 方案要的降级路径。
     *
     * @param catalogUrl     组件清单地址（null/空 ⇒ {@link #DEFAULT_CATALOG_URL}）
     * @param appVersionCode 宿主 versionCode（{@code <=0} = 不判 minAppVersion）
     */
    public static Result downloadFromCatalog(Context host, String catalogUrl, String id, int appVersionCode,
                                             ProgressListener listener) {
        return downloadFromCatalog(host, catalogUrl, id, appVersionCode, listener, false);
    }

    public static Result downloadFromCatalog(Context host, String catalogUrl, String id, int appVersionCode,
                                             ProgressListener listener, boolean repair) {
        long started=System.currentTimeMillis();
        List<String> warnings=new ArrayList<>();
        if(host==null) return Result.fail(id,null,CODE_BAD_REQUEST,"Context 为 null","传入有效 Context",started,warnings);
        try {
            ComponentRegistry.installAndroidSink();
            if (OnDemandAssets.supported(id)) return OnDemandAssets.download(host, catalogUrl, id, listener, repair);
            Result result=downloadFromCatalog(ComponentRegistry.root(host),catalogUrl,id,safeDeviceAbi(warnings),
                    appVersionCode,listener,repair);
            return result.atSource(result.selectedSource,warnings);
        } catch(RuntimeException failure) {
            String code=failure instanceof ComponentException?((ComponentException)failure).code:CODE_INTERNAL;
            return Result.fail(id,null,code,String.valueOf(failure),hintFor(code),started,warnings);
        }
    }

    /** Pure-Java entry for the same production two-source selection and download path. */
    public static Result downloadFromCatalog(File root,String configured,String id,String deviceAbi,int appVersion,
                                             ProgressListener listener,boolean repair) {
        return downloadFromCatalog(root,configured,id,deviceAbi,appVersion,listener,repair,ComponentRelease.Trust.HOST);
    }

    static Result downloadFromCatalog(File root,String configured,String id,String deviceAbi,int appVersion,
                                      ProgressListener listener,boolean repair,ComponentRelease.Trust trust) {
        long started=System.currentTimeMillis();
        List<String> warnings=new ArrayList<>();
        try {
            ComponentCancellation.check();
            id = trimToEmpty(id);
            boolean required = ComponentTransaction.snapshot(root).requiresSignature(id, trust);
            ComponentCatalogSources.Search search=ComponentCatalogSources.query(normalizedConfiguredSource(configured),defaultCatalogUrl(),
                    id,deviceAbi,appVersion,Catalog::fetch,ComponentCatalogSources.QUERY_BUDGET_MS,
                    required || trust.authorized(id));
            warnings.addAll(search.warnings);
            if(search.candidates.isEmpty()) {
                String message;
                if(CODE_CATALOG_FETCH_FAILED.equals(search.error)) {
                    message="未能读取全部组件目录，暂时无法确认下载源是否提供 "+id+"。";
                } else if(CODE_CATALOG_MISSING_COMPONENT.equals(search.error)) {
                    message="已检查所有下载源，均未找到组件 "+id+"。";
                } else {
                    message="组件目录中没有兼容的 "+id+" 版本。";
                }
                return Result.fail(id,null,search.error,message,hintFor(search.error),started,warnings);
            }
            Result last=null;
            int attemptIndex=0;
            for(ComponentCatalogSources.Candidate candidate:search.candidates) {
                ComponentCancellation.check();
                Catalog.Entry entry=candidate.entry;
                if (entry.release != null || required) {
                    // A signature or dependency failure must never fall back to an unsigned attachment.
                    return ComponentTransaction.download(root, candidate, deviceAbi, appVersion, listener,
                            trust).atSource(candidate.catalogUrl, warnings);
                }
                int mirrorIndex=0;
                List<String> attachments=candidate.attachmentUrls();
                for(String attachment:attachments) {
                    Request request=Request.of(entry.id,entry.version,attachment,entry.sha256,entry.sizeBytes)
                            .appVersionCode(appVersion)
                            .deviceAbi(deviceAbi).allowReplace(repair).route(mirrorIndex+1<attachments.size());
                    if(entry.versionCodeDeclared) request.versionCode(entry.versionCode);
                    warnings.add("组件目录候选："+candidate.kind+" "+candidate.catalogUrl+" → "+entry.version+" / "+request.url);
                    last=download(root,request,listener);
                    if(last.ok) {
                        if(mirrorIndex>0) warnings.add("主附件不可用，已使用同一官方目录SHA/size约束的附件镜像："+attachment);
                        if(attemptIndex>0) warnings.add("较新或优先附件不可用，已回退实际可用组件："+last.version+"（versionCode="+last.versionCode+"）");
                        boolean selected=entry.version.equals(last.version)&&(!entry.versionCodeDeclared||entry.versionCode==last.versionCode);
                        if(!selected) warnings.add("本次保留本地较新组件，未把远端目录误报为原安装来源");
                        return last.atSource(selected?candidate.catalogUrl:"",warnings);
                    }
                    if (!canSwitchRoute(last.error) && !CODE_MIN_APP_VERSION.equals(last.error))
                        return last.atSource(candidate.catalogUrl, warnings);
                    warnings.add("组件附件源失败："+candidate.catalogUrl+" / "+entry.version+"："+last.error+" "+last.message);
                    attemptIndex++;
                    // Mirrors are pinned to identical bytes. Try another compatible release instead.
                    if (CODE_MIN_APP_VERSION.equals(last.error)) break;
                    mirrorIndex++;
                }
            }
            return last==null?Result.fail(id,null,CODE_CATALOG_FETCH_FAILED,"没有下载候选",hintFor(CODE_CATALOG_FETCH_FAILED),started,warnings)
                    :last.atSource(search.candidates.get(search.candidates.size()-1).catalogUrl,warnings);
        } catch(RuntimeException failure) {
            String code=failure instanceof ComponentException?((ComponentException)failure).code:CODE_INTERNAL;
            return Result.fail(id,null,code,String.valueOf(failure),hintFor(code),started,warnings);
        }
    }

    /**
     * 该失败码是否<b>瞬态</b>（调用方：瞬态 ⇒ 记 idle 走退避重试；终态 ⇒ 记 failed 并回落 APK 插件路径）。
     */
    public static boolean isTransient(String code) {
        return CODE_CATALOG_FETCH_FAILED.equals(code)
                || CODE_NETWORK_FAILED.equals(code)
                || CODE_HTTP_FAILED.equals(code)
                || CODE_LOCK_BUSY.equals(code)
                || CODE_BUSY.equals(code)
                || CODE_LOCK_FAILED.equals(code)
                || CODE_DISK_FULL.equals(code);
    }

    // A route can supply different bytes, but cannot fix the install lock, a signature or local storage.
    static boolean canSwitchRoute(String code) {
        return CODE_NETWORK_FAILED.equals(code) || CODE_HTTP_FAILED.equals(code)
                || CODE_HTTP_REJECTED.equals(code) || CODE_SIZE_MISMATCH.equals(code)
                || CODE_SHA_MISMATCH.equals(code);
    }

    // ------------------------------------------------------------------ 清理

    /** 临时文件路径（{@code <root>/.download-<id>-<version>.part}；id/version 不安全时返回 null）。 */
    public static File partialFile(File componentsRoot, String id, String version) {
        if (componentsRoot == null || !ComponentMetadata.isSafeName(trimToEmpty(id))
                || !ComponentMetadata.isSafeName(trimToEmpty(version))) {
            return null;
        }
        return new File(componentsRoot, PART_PREFIX + id.trim() + "-" + version.trim() + PART_SUFFIX);
    }

    /** 已校验通过的包路径（{@code <root>/.download-<id>-<version>.zip}）。 */
    public static File verifiedZipFile(File componentsRoot, String id, String version) {
        if (componentsRoot == null || !ComponentMetadata.isSafeName(trimToEmpty(id))
                || !ComponentMetadata.isSafeName(trimToEmpty(version))) {
            return null;
        }
        return new File(componentsRoot, PART_PREFIX + id.trim() + "-" + version.trim() + VERIFIED_ZIP_SUFFIX);
    }

    public static File lockFile(File componentsRoot) {
        return componentsRoot == null ? null : new File(componentsRoot, LOCK_FILE);
    }

    /**
     * 丢弃某个 id@version 的下载残留（含旁路分段）。正在下载时拒绝清理。
     *
     * <p>装好的组件目录<b>不</b>在这里删（那是 {@link ComponentRegistry#deactivate} + 启动期 GC 的事）。
     *
     * @return 是否真的删掉了东西
     */
    public static boolean discardPartial(File componentsRoot, String id, String version) {
        File part = partialFile(componentsRoot, id, version);
        if (part == null || !componentsRoot.isDirectory()) return false;
        try (ComponentInstaller.RemovalLock lease = acquireRemovalLock(componentsRoot)) {
            if (lease == null) return false;
            File zip = verifiedZipFile(componentsRoot, id, version);
            File identity = new File(part.getPath() + ".identity");
            checkCacheFile(part);
            checkCacheFile(zip);
            checkCacheFile(identity);
            boolean deleted = Files.exists(new File(part.getPath() + ".ranges").toPath(), LinkOption.NOFOLLOW_LINKS);
            SegmentedTransfer.clear(part);
            deleted |= Files.deleteIfExists(part.toPath());
            deleted |= Files.deleteIfExists(zip.toPath());
            deleted |= Files.deleteIfExists(identity.toPath());
            return deleted;
        } catch (IOException | RuntimeException error) {
            ComponentLog.w(TAG, "丢弃下载残留失败（id=" + id + " version=" + version + "）：" + error);
            return false;
        }
    }

    public static boolean discardPartial(Context host, String id, String version) {
        if (host == null) {
            return false;
        }
        try {
            ComponentRegistry.installAndroidSink();
            return discardPartial(ComponentRegistry.root(host), id, version);
        } catch (RuntimeException error) {
            ComponentLog.w(TAG, "丢弃下载残留失败（id=" + id + " version=" + version + "）：" + error);
            return false;
        }
    }

    // ------------------------------------------------------------------ 核心流程

    private static Result downloadCore(File componentsRoot, File cacheRoot, Request request, ProgressListener listener,
                                       List<String> warnings, long started) {
        String id = requestId(request);
        String version = requestVersion(request);
        if (componentsRoot == null) {
            return Result.fail(id, version, CODE_BAD_REQUEST,
                    "[DOWNLOAD_BAD_REQUEST] 组件根目录为 null（期望 <filesDir>/components）",
                    "调用方用 ComponentRegistry.root(context) 取根目录", started, warnings);
        }
        if (request == null) {
            return Result.fail(null, null, CODE_BAD_REQUEST, "[DOWNLOAD_BAD_REQUEST] 下载请求为 null",
                    "构造 Request.of(id, version, url, sha256, sizeBytes)", started, warnings);
        }
        // 1) 指纹先判：没有可核对的 sha256 就一个字节都不下（防装到被替换的包）
        String sha256 = ComponentMetadata.normalizeSha(trimToEmpty(request.sha256));
        if (sha256.isEmpty()) {
            return Result.fail(id, version, CODE_BAD_SHA,
                    "[DOWNLOAD_BAD_SHA] 没有 sha256 ⇒ 拒绝下载未校验的组件包",
                    "清单里的 sha256 必须实测（tools/components/build-components-manifest.mjs 会算）；"
                            + "没有指纹的包一律不下载、不安装", started, warnings);
        }
        if (!SHA256_HEX.matcher(sha256).matches()) {
            return Result.fail(id, version, CODE_BAD_SHA,
                    "[DOWNLOAD_BAD_SHA] sha256 不是 64 位十六进制（实际=" + sha256 + "）",
                    "核对清单 components[].sha256（生成器算的是小写 hex）", started, warnings);
        }
        request.sha256 = sha256;
        // 2) 其余参数
        String invalid = validate(request, id, version);
        if (invalid != null) {
            return Result.fail(id, version, CODE_BAD_REQUEST, "[DOWNLOAD_BAD_REQUEST] " + invalid,
                    "id/version 只允许 [A-Za-z0-9._-] 且不含 ..；url 必须是 http(s)://", started, warnings);
        }
        if (request.sizeBytes <= 0) {
            warnings.add("清单/调用方没给 sizeBytes ⇒ 本次只校验 sha256，不校验字节数");
        }
        if (!componentsRoot.isDirectory() && !componentsRoot.mkdirs()) {
            return Result.fail(id, version, CODE_DISK_FAILED,
                    "[DOWNLOAD_DISK_FAILED] 创建组件根目录失败：" + componentsRoot.getAbsolutePath(),
                    "检查私有目录权限/剩余空间（组件包约 15 MB）", started, warnings);
        }

        // 3) 缓存命中（先于加锁判一次：命中率最高的路径不排队）
        Result cached = cacheHitOrNull(componentsRoot, request, id, version, started, warnings);
        if (cached != null) {
            return cached;
        }

        // 3.5) 可用空间预检（缓存命中之后才判：缓存/已装旧版不该被空间不足拦住）。
        //      至少 2×sizeBytes + 64 MiB（下载临时包 + 解压落盘余量）；失败不动旧版本/旧 active。
        Result spaceShortage = checkDownloadSpace(cacheRoot, request, id, version, started, warnings);
        if (spaceShortage != null) {
            return spaceShortage;
        }

        // 4) 下载锁内：「复核缓存 → 下载 → 校验 → 安装」
        try {
            if (IN_PROCESS_LOCK.isHeldByCurrentThread()) {
                return Result.fail(id, version, CODE_LOCK_BUSY,
                        "同线程下载锁重入，未重复打开锁文件", "稍后重试", started, warnings);
            }
            IN_PROCESS_LOCK.lock();
            try {
                File lockFile = lockFile(cacheRoot);
                RandomAccessFile handle = null;
                FileLock lock = null;
                long lockStarted = System.currentTimeMillis();
                try {
                    handle = new RandomAccessFile(lockFile, "rw");
                    try {
                        lock = handle.getChannel().lock();
                    } catch (OverlappingFileLockException busy) {
                        return Result.fail(id, version, CODE_LOCK_BUSY,
                                "[DOWNLOAD_LOCK_BUSY] 下载锁被同一进程内的其它线程持有（不该发生：静态锁已串行化）："
                                        + lockFile.getAbsolutePath(),
                                "瞬态失败：稍后重试（同进程内正常情况会排队而不是失败）", started, warnings);
                    }
                    long waited = System.currentTimeMillis() - lockStarted;
                    if (waited > 20) {
                        ComponentLog.i(TAG, "waited for download lock " + waited + "ms（"
                                + lockFile.getAbsolutePath() + "）");
                    }
                    // 另一个进程可能刚好装完了 ⇒ 拿到锁后必须复核一次
                    Result lateCache = cacheHitOrNull(componentsRoot, request, id, version, started, warnings);
                    if (lateCache != null) {
                        return lateCache;
                    }
                    return downloadLocked(componentsRoot, cacheRoot, request, id, version, listener, warnings, started);
                } catch (IOException error) {
                    ComponentCancellation.check();
                    ComponentLog.w(TAG, "拿下载锁失败：" + lockFile, error);
                    return Result.fail(id, version, CODE_LOCK_FAILED,
                            "[DOWNLOAD_LOCK_FAILED] 拿下载锁失败：" + lockFile.getAbsolutePath() + " : " + error,
                            "检查 components 目录是否可写；可重试", started, warnings);
                } finally {
                    release(lock);
                    closeQuietly(handle);
                }
            } finally { IN_PROCESS_LOCK.unlock(); }
        } catch (Failure failure) {
            ComponentLog.w(TAG, "下载失败 id=" + id + " version=" + version + " code=" + failure.code
                    + "：" + failure.getMessage());
            for (String warning : warnings) {
                ComponentLog.w(TAG, "download warning: " + warning);
            }
            return Result.failWith(id, version, failure.code, failure.getMessage(), failure.hint,
                    failure.bytes, failure.shaVerified, started, warnings);
        } catch (RuntimeException unexpected) {
            ComponentLog.e(TAG, "下载流程意外失败 id=" + id + " version=" + version, unexpected);
            String code = unexpected instanceof ComponentException ? ((ComponentException) unexpected).code : CODE_INTERNAL;
            return Result.fail(id, version, code,
                    "[DOWNLOAD_INTERNAL_ERROR] 下载流程意外失败：" + unexpected,
                    "这是本类的 bug（不该发生），已记 logcat " + TAG + "；本版应回落 APK 插件路径",
                    started, warnings);
        }
    }

    /** 在下载锁内执行：下载（或复用已校验包）→ 校验 → 安装。失败统一走 {@link Failure}。 */
    private static Result downloadLocked(File root, File cacheRoot, Request request, String id, String version,
                                         ProgressListener listener, List<String> warnings, long started) {
        File part = partialFile(cacheRoot, id, version);
        File zip = verifiedZipFile(cacheRoot, id, version);
        checkCacheFile(part);
        checkCacheFile(zip);
        File marker = new File(part.getPath() + ".identity");
        checkCacheFile(marker);
        Prepared prepared = obtainVerifiedZip(request, zip, part, id, version, listener, warnings);
        long downloadedBytes = prepared.downloadedBytes;
        try {
            ComponentInstaller.Result installed;
            try {
                installed = ComponentInstaller.install(new ComponentInstaller.InstallRequest(root, prepared.zip)
                        .expectedId(id)
                        .expectedVersion(version)
                        .expectedVersionCode(request.versionCode)
                        .appVersionCode(request.appVersionCode)
                        .preserveNewer(true)
                        .deviceAbi(request.deviceAbi)
                        .replaceExisting(request.allowReplace)
                        .archiveSha256(request.sha256)
                        .source(SOURCE_DOWNLOAD));
            } catch (ComponentException error) {
                ComponentLog.w(TAG, "安装失败 id=" + id + " version=" + version + " code=" + error.code
                        + "：" + error.getMessage());
                throw new Failure(error.code, error.getMessage(), hintForInstall(error.code),
                        downloadedBytes, true, error, false);
            } catch (RuntimeException error) {
                ComponentLog.w(TAG, "安装意外失败 id=" + id + " version=" + version, error);
                throw new Failure(CODE_INSTALL_FAILED,
                        "[DOWNLOAD_INSTALL_FAILED] 安装组件包意外失败：" + error
                                + "（包=" + prepared.zip.getAbsolutePath() + "）",
                        "包已保留在 " + prepared.zip.getAbsolutePath() + "，重试不会再下载；"
                                + "若反复失败请带 logcat（grep 'C-COMP " + TAG + "'）反馈",
                        downloadedBytes, true, error, false);
            }
            // A signed group can still fail on a later dependency. Release those ZIPs at commit.
            if (root.equals(cacheRoot) && !prepared.zip.delete()) {
                warnings.add("装好了但删不掉下载包（下次会被复用或被 discardPartial 清理）："
                        + prepared.zip.getAbsolutePath());
            }
            if (installed.replaced) {
                warnings.add("替换安装（allowReplace=true）：本进程内新旧两份 .so 可能并存，重启 App 后以新版本为准");
            }
            for (String warning : installed.warnings) {
                warnings.add(warning);
            }
            String actualVersion = installed.descriptor.version();
            int actualCode = installed.descriptor.metadata().versionCode();
            boolean keptNewer = !actualVersion.equals(version)
                    || (request.versionCode != null && request.versionCode.intValue() != actualCode);
            String active = ComponentStore.activeVersionOrNull(root, id);
            if (active != null && !active.equals(actualVersion)) {
                warnings.add("本次实际版本 " + actualVersion + "，但 active 指向 " + active + "（另一进程并发切换？）");
                ComponentLog.w(TAG, "active=" + active + " ≠ 本次实际 version=" + actualVersion);
            }
            ComponentLog.i(TAG, "downloaded id=" + id + " version=" + version + " bytes=" + downloadedBytes
                    + " sha256=" + shortHex(request.sha256) + " elapsedMs=" + elapsedMs(started)
                    + " -> " + installed.summary());
            return Result.ok(id, actualVersion, installed.descriptor.versionDir(), downloadedBytes, !keptNewer,
                    keptNewer && downloadedBytes == 0, started, warnings, actualCode);
        } finally {
            // 失败时 .zip 保留（重试不再下载）；成功时上面已删。.part 也顺手清（同版本不会再有半成品）
            if (part.isFile()) {
                deleteQuietly(part, warnings);
            }
            try {
                SegmentedTransfer.clear(part);
                Files.deleteIfExists(marker.toPath());
            } catch (IOException cleanup) {
                warnings.add("未能清理组件下载断点：" + cleanup.getMessage());
            }
        }
    }

    private static void checkCacheFile(File file) {
        if (Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw new Failure(CODE_DISK_FAILED, "组件下载缓存不是普通文件：" + file,
                    "请检查应用私有缓存", 0, false, null, false);
        }
    }

    static void releaseCommittedZips(File root, List<Catalog.Entry> entries, List<String> warnings) {
        try (ComponentInstaller.RemovalLock lock = acquireRemovalLock(root)) {
            if (lock == null) {
                warnings.add("下载器正在使用缓存，已保留激活组的 ZIP");
                return;
            }
            for (Catalog.Entry entry : entries) {
                if (Thread.currentThread().isInterrupted()) return;
                File zip = verifiedZipFile(root, entry.id, entry.version);
                if (zip != null && Files.isRegularFile(zip.toPath(), LinkOption.NOFOLLOW_LINKS)
                        && zip.length() == entry.sizeBytes && entry.sha256.equals(sha256OrNull(zip, warnings))) {
                    Files.deleteIfExists(zip.toPath());
                }
            }
        } catch (IOException | RuntimeException failure) {
            // Never turn a completed group commit into a reported activation failure.
            warnings.add("已激活，清理下载缓存未完成：" + failure);
        }
    }

    // ------------------------------------------------------------------ 空间预检

    /**
     * 下载前可用空间预检（缓存命中之后、拿下载锁/真正下载之前调用）。
     *
     * <p>至少需要 {@code 2×sizeBytes + 64 MiB}：下载中的临时包和解压后的组件文件会同时占盘。
     * 不足时返回可重试的 {@link #CODE_DISK_FULL}，此时还没有改动任何旧版本/旧 active。
     * {@code sizeBytes<=0}（清单未声明）或读不到可用空间时跳过，不改变旧行为。
     */
    private static Result checkDownloadSpace(File root, Request request, String id, String version,
                                             long started, List<String> warnings) {
        if (request.sizeBytes <= 0) {
            return null;
        }
        long usable;
        try {
            usable = root.getUsableSpace();
        } catch (RuntimeException error) {
            warnings.add("读取组件根目录可用空间失败（跳过下载前空间预检）：" + error);
            return null;
        }
        if (usable < 0) {
            warnings.add("组件根目录可用空间为负（跳过下载前空间预检）：" + usable);
            return null;
        }
        if (hasEnoughDownloadSpace(usable, request.sizeBytes)) {
            return null;
        }
        long required = requiredDownloadSpace(request.sizeBytes);
        return Result.fail(id, version, CODE_DISK_FULL,
                "[DOWNLOAD_DISK_FULL] 剩余空间不足：下载并解压 " + id + "@" + version + " 至少需要 "
                        + mib(required) + "（2×" + mib(request.sizeBytes) + " + 64 MiB 余量），当前可用 "
                        + mib(usable) + "（组件根 " + root.getAbsolutePath() + "）",
                "清理设备存储后重试（至少留 " + mib(required) + " 可用空间）；已安装的旧版本与用户数据不会被删除",
                started, warnings);
    }

    /** 下载前空间预检阈值：{@code 2×sizeBytes + 64 MiB}（饱和加法，避免超大 sizeBytes 溢出）。 */
    static long requiredDownloadSpace(long sizeBytes) {
        if (sizeBytes <= 0) {
            return 0L;
        }
        if (sizeBytes > (Long.MAX_VALUE - DISK_SPACE_HEADROOM_BYTES) / 2L) {
            return Long.MAX_VALUE;
        }
        return sizeBytes * 2L + DISK_SPACE_HEADROOM_BYTES;
    }

    /** 纯函数：sizeBytes 未声明或可用空间未知（<0）时放行；否则要求可用空间 ≥ 阈值。 */
    static boolean hasEnoughDownloadSpace(long usableBytes, long sizeBytes) {
        if (sizeBytes <= 0 || usableBytes < 0) {
            return true;
        }
        return usableBytes >= requiredDownloadSpace(sizeBytes);
    }

    private static String mib(long bytes) {
        return String.format(Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024.0));
    }

    /** 「已准备好、可直接交给安装器」的包（{@code .part → .zip} 改名失败时仍用 {@code .part}）。 */
    private static final class Prepared {
        final File zip;
        final long downloadedBytes;

        Prepared(File zip, long downloadedBytes) {
            this.zip = zip;
            this.downloadedBytes = downloadedBytes;
        }
    }

    /**
     * 保证返回一个<b>已按清单校验过</b>的完整包，并给出本次实际下载字节数。
     *
     * <p>三级复用（都不重复花流量）：① 上次已校验的 {@code .zip}；② {@code .part} 已下满且 sha 对
     * （上次在安装前中断）；③ {@code .part} 部分下载 ⇒ HTTP Range 续传。
     */
    private static Prepared obtainVerifiedZip(Request request, File zip, File part, String id, String version,
                                              ProgressListener listener, List<String> warnings) {
        // ① 已校验通过的包：重新核一次（磁盘可能被改/被其它进程截断）
        if (zip.isFile()) {
            boolean sizeOk = request.sizeBytes <= 0 || zip.length() == request.sizeBytes;
            String actual = sizeOk ? sha256OrNull(zip, warnings) : null;
            if (sizeOk && request.sha256.equals(actual)) {
                warnings.add("复用上次已下载且校验通过的包（本次未联网）：" + zip.getAbsolutePath()
                        + " bytes=" + zip.length());
                ComponentLog.i(TAG, "reuse verified zip " + zip.getAbsolutePath() + " bytes=" + zip.length());
                return new Prepared(zip, 0);
            }
            ComponentLog.w(TAG, "已下载的包与本次清单不一致（sizeOk=" + sizeOk + " sha=" + shortHex(actual)
                    + "），删除重下：" + zip.getAbsolutePath());
            warnings.add("上次下载的包与本次清单不一致（sha256/size 变了），已删除重下");
            deleteQuietly(zip, warnings);
        }

        bindPartialIdentity(request,part,warnings);

        long existing = part.isFile() ? part.length() : 0;
        if (existing > 0 && !request.resume) {
            warnings.add("调用方关闭了续传（resume=false）：丢弃 " + existing + " B 临时内容重下");
            deleteQuietly(part, warnings);
            existing = 0;
        }
        if (existing > 0 && request.sizeBytes > 0 && existing > request.sizeBytes) {
            warnings.add("临时文件比清单大小还大（" + existing + " > " + request.sizeBytes + "），已删除重下");
            deleteQuietly(part, warnings);
            existing = 0;
        }
        if (existing > 0 && request.sizeBytes > 0 && existing == request.sizeBytes) {
            // ② 上次下满但没走到安装（进程被杀）：先验 sha，过了直接装，不过则重下
            String actual = sha256OrNull(part, warnings);
            if (request.sha256.equals(actual)) {
                warnings.add("临时文件已下满且 sha256 通过（上次在安装前中断），直接安装："
                        + existing + " B（未联网）");
                if (ComponentInstaller.move(part, zip)) {
                    return new Prepared(zip, 0);
                }
                warnings.add("临时文件改名失败（改为直接从临时文件安装）：" + part.getAbsolutePath());
                return new Prepared(part, 0);
            }
            warnings.add("临时文件已下满但 sha256 不符，已删除重下");
            deleteQuietly(part, warnings);
            existing = 0;
        }

        // ③ 真正下载（existing>0 时发 Range 续传）；传输提前结束会在里面自动续传
        long downloaded = downloadUntilComplete(request, part, listener, warnings);
        long length = part.isFile() ? part.length() : 0;
        String actual = sha256OrNull(part, warnings);
        if (!request.sha256.equals(actual)) {
            deleteQuietly(part, warnings);
            throw new Failure(CODE_SHA_MISMATCH,
                    "[DOWNLOAD_SHA_MISMATCH] 组件包 SHA-256 不符：期望 " + shortHex(request.sha256)
                            + " 实际 " + shortHex(actual) + "（下载字节数=" + length + "）",
                    "清单 sha256 与源上的文件对不上（源被替换 / 清单过期 / 中间劫持页）⇒ 已删除临时文件、"
                            + "不会安装未校验的包；核对 components.json 后重试",
                    downloaded, false, null, false);
        }
        // 收口成 .zip（同目录改名；失败就用 .part 继续装 —— 不静默，写 warning）
        if (!ComponentInstaller.move(part, zip)) {
            warnings.add("校验通过的包改名失败（改为直接从临时文件安装）：" + part.getAbsolutePath());
            return new Prepared(part, downloaded);
        }
        return new Prepared(zip, downloaded);
    }

    /** Resume can cross mirrors only when their declared content digest and size match. */
    private static void bindPartialIdentity(Request request,File part,List<String> warnings) {
        File marker=new File(part.getPath()+".identity");
        String expected=request.sha256+"|"+request.sizeBytes;
        String previous="";
        try { if(marker.isFile()) previous=ComponentArchive.readText(marker).trim(); }
        catch(IOException unreadable) { warnings.add("断点身份不可读，将重新校验："+unreadable); }
        if (!request.resume || !expected.equals(previous)) clearRanges(part);
        if(part.isFile()&&part.length()>0&&!expected.equals(previous)) {
            boolean complete=request.sizeBytes>0&&part.length()==request.sizeBytes
                    &&request.sha256.equals(sha256OrNull(part,warnings));
            if(!complete) {
                warnings.add("断点内容身份与当前源SHA/size不一致，已丢弃旧断点，禁止拼接不同组件包");
                deleteQuietly(part,warnings);
                if(part.exists()) throw new Failure(CODE_DISK_FAILED,"无法丢弃不同来源的旧断点："+part,
                        "清理组件下载缓存后重试",0,false,null,false);
            }
        }
        ComponentAtomicFiles.writeText(marker,expected);
    }

    private static void clearRanges(File part) {
        try {
            SegmentedTransfer.clear(part);
        } catch (IOException failure) {
            throw new Failure(CODE_DISK_FAILED, "清理分段缓存失败：" + failure,
                    "请检查应用私有缓存", 0, false, failure, false);
        }
    }

    // ------------------------------------------------------------------ HTTP

    /**
     * 把 {@code request.url} 下到 {@code part}，直到「字节数够 + 传输没被打断」，返回本次写入字节总数。
     *
     * <p>两次重试都在这里：① 网络层失败（{@link Failure#retryable}）/5xx/408/429/416；
     * ② <b>传输提前结束</b>（服务端断流/弱网：{@code part} 比清单短）—— 第 ②种正是断点续传要解决的，
     * 所以重试时 {@link #httpToFile} 会按 {@code part} 现有长度发 {@code Range}，只补剩下的字节。
     * 每次尝试都在 logcat 留一行（{@code attempt=N/M resumeFrom=…}），warnings 里也如实记一次。
     *
     * <p><b>不</b>重试：sha 不符 / 实际字节数比清单还大 / 4xx（重试也一样，且会掩盖真实问题）。
     */
    private static long downloadUntilComplete(Request request, File part, ProgressListener listener,
                                              List<String> warnings) {
        int attempts = Math.max(1, request.maxAttempts);
        Failure last = null;
        long totalWritten = 0;
        boolean segmented = SegmentedTransfer.eligible(request.sizeBytes, request.sha256);
        // At each retry the worker sees a larger cache. Count the original checkpoint once,
        // even if the first attempt wrote bytes and then failed before returning.
        long[] retained = {-1};
        for (int attempt = 1; attempt <= attempts; attempt++) {
            ComponentCancellation.check();
            try {
                long before = part.isFile() ? part.length() : 0;
                ComponentLog.i(TAG, "download attempt=" + attempt + "/" + attempts + " id=" + request.id
                        + " version=" + request.version + " resumeFrom=" + before + " url=" + request.url);
                if (segmented) {
                    long written = segmentedToFile(request, part, (done, total) -> {
                        if (retained[0] < 0) retained[0] = done;
                        if (listener != null) listener.onProgress(done, total);
                    }, warnings);
                    totalWritten = retained[0] < 0 ? written : Math.max(written, request.sizeBytes - retained[0]);
                } else {
                    totalWritten += httpToFile(request, part, listener, warnings);
                }
                ComponentCancellation.check();
                long length = part.isFile() ? part.length() : 0;
                if (request.sizeBytes > 0 && length > request.sizeBytes) {
                    deleteQuietly(part, warnings);
                    throw new Failure(CODE_SIZE_MISMATCH,
                            "[DOWNLOAD_SIZE_MISMATCH] 下载得到 " + length + " B 比清单 " + request.sizeBytes
                                    + " B 还大（源/清单不一致），已删除临时文件",
                            "核对 components.json 的 sizeBytes 与源上的文件；可重试（会从头下）",
                            totalWritten, false, null, false);
                }
                if (request.sizeBytes > 0 && length < request.sizeBytes) {
                    throw new Failure(CODE_SIZE_MISMATCH,
                            "[DOWNLOAD_SIZE_MISMATCH] 传输提前结束：拿到 " + length + " B < 清单 "
                                    + request.sizeBytes + " B",
                            "可重试：已保留 " + length + " B 在 " + part.getAbsolutePath()
                                    + "，重试会自动断点续传（HTTP Range）",
                            totalWritten, false, null, true);
                }
                if (attempt > 1) {
                    warnings.add("第 " + (attempt - 1) + " 次传输未完成，第 " + attempt + " 次续传成功（本次共 "
                            + totalWritten + " B）");
                }
                return totalWritten;
            } catch (Failure failure) {
                last = failure;
                if (!failure.retryable || attempt >= attempts) {
                    throw failure;
                }
                ComponentLog.w(TAG, "download attempt=" + attempt + " 失败（将重试）：" + failure.getMessage());
                warnings.add("第 " + attempt + " 次下载失败（重试中）：" + failure.code + " "
                        + failure.getMessage());
            }
        }
        throw last == null
                ? new Failure(CODE_NETWORK_FAILED,
                        "[DOWNLOAD_NETWORK_FAILED] 下载失败（没有产生具体异常，属内部异常）",
                        "重试；仍失败请带 logcat（grep 'C-COMP " + TAG + "'）反馈", 0, false, null, true)
                : last;
    }

    private static long segmentedToFile(Request request, File part, ProgressListener listener,
                                        List<String> warnings) {
        ProgressReporter reporter = new ProgressReporter(listener, warnings);
        try {
            return SegmentedTransfer.download(part, request.url, request.sizeBytes, request.sha256,
                    request.connectTimeoutMs, request.readTimeoutMs, request.hasMirror, reporter::report);
        } catch (CancellationException cancelled) {
            throw new Failure("COMPONENT_CANCELLED", "已停止组件下载，断点已保留",
                    "重新下载可继续传输", 0, false, cancelled, false);
        } catch (SegmentedTransfer.HttpFailure error) {
            ComponentCancellation.check();
            int code = error.code;
            boolean retryable = code >= 500 || code == 408 || code == 429 || code == 416;
            throw new Failure(retryable ? CODE_HTTP_FAILED : CODE_HTTP_REJECTED,
                    "组件下载 HTTP " + code, "检查下载源后重试", 0, false, error, retryable);
        } catch (SegmentedTransfer.SizeFailure error) {
            ComponentCancellation.check();
            clearRanges(part);
            deleteQuietly(part, warnings);
            throw new Failure(CODE_SIZE_MISMATCH, "组件包大小不符：" + error,
                    "核对目录中的文件大小后重试", 0, false, error, false);
        } catch (IOException error) {
            ComponentCancellation.check();
            throw new Failure(CODE_NETWORK_FAILED, "分段下载中断：" + error,
                    "检查网络或下载源，重试时继续已完成的分段", 0, false, error, true);
        }
    }

    private static long httpToFile(Request request, File part, ProgressListener listener,
                                   List<String> warnings) {
        long startOffset = part.isFile() ? part.length() : 0;
        HttpURLConnection connection = null;
        InputStream input = null;
        FileOutputStream output = null;
        long wroteThisAttempt = 0;
        try {
            URL url = new URL(request.url);
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(request.connectTimeoutMs);
            connection.setReadTimeout(request.readTimeoutMs);
            connection.setInstanceFollowRedirects(true);
            connection.setUseCaches(false);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            // 只要原始字节：压缩会破坏 Range/大小/最终 sha（HTTP 层解压后字节数与清单不一致）
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (startOffset > 0) {
                connection.setRequestProperty("Range", "bytes=" + startOffset + "-");
            }
            int code = connection.getResponseCode();
            if (code == HttpURLConnection.HTTP_OK) {
                if (startOffset > 0) {
                    warnings.add("服务器忽略 Range（HTTP 200）⇒ 从头重下（丢弃 " + startOffset + " B 临时内容）");
                    startOffset = 0;
                }
            } else if (code == 206) {
                String contentRange = connection.getHeaderField("Content-Range");
                long serverStart = parseContentRangeStart(contentRange);
                if (serverStart != startOffset) {
                    deleteQuietly(part, warnings);
                    throw new Failure(CODE_HTTP_FAILED,
                            "[DOWNLOAD_HTTP_FAILED] 服务器续传起点 " + serverStart + " ≠ 本机已有 "
                                    + startOffset + "（Content-Range=" + contentRange + "）",
                            "已丢弃临时文件，重试会从头下载", 0, false, null, true);
                }
                if (startOffset == 0) {
                    warnings.add("服务器返回 206（本机没发 Range）：按完整包处理，最终仍以 sha256 为准");
                }
            } else if (code == 416) {
                deleteQuietly(part, warnings);
                throw new Failure(CODE_HTTP_FAILED,
                        "[DOWNLOAD_HTTP_FAILED] HTTP 416（请求的续传区间无效：服务器上的文件可能已变）",
                        "已丢弃临时文件，重试会从头下载", 0, false, null, true);
            } else if (code >= 500 || code == 408 || code == 429) {
                throw new Failure(CODE_HTTP_FAILED,
                        "[DOWNLOAD_HTTP_FAILED] HTTP " + code + "（服务器临时不可用，更新源 " + request.url + "）",
                        "瞬态失败：稍后重试（已保留临时文件可续传）", 0, false, null, true);
            } else {
                throw new Failure(CODE_HTTP_REJECTED,
                        "[DOWNLOAD_HTTP_REJECTED] HTTP " + code + "（更新源 " + request.url + "）",
                        code == 404
                                ? "更新源上没有这个文件（404）：核对 components.json 的 url 与实际放置的包名；"
                                        + "本版应回落 APK 插件路径"
                                : "4xx 属终态失败：检查地址/权限；别自动重试（会一直失败）",
                        0, false, null, false);
            }
            long total = expectedTotalBytes(request, connection, startOffset);
            ProgressReporter reporter = new ProgressReporter(listener, warnings);
            input = connection.getInputStream();
            output = new FileOutputStream(part, startOffset > 0);
            byte[] buffer = new byte[64 * 1024];
            ComponentTransfer speed = request.hasMirror ? new ComponentTransfer() : null;
            long written = startOffset;
            long sinceCallback = 0;
            int lastPercent = -1;
            int read;
            while ((read = input.read(buffer)) != -1) {
                ComponentCancellation.check();
                output.write(buffer, 0, read);
                written += read;
                wroteThisAttempt += read;
                if (speed != null) speed.progress(read, total - written);
                sinceCallback += read;
                int percent = total > 0 ? (int) (written * 100L / total) : -1;
                boolean percentStep = percent >= 0 && percent / 5 != lastPercent / 5;
                if (sinceCallback >= PROGRESS_STEP_BYTES || percentStep) {
                    sinceCallback = 0;
                    lastPercent = percent;
                    reporter.report(written, total);
                }
            }
            output.getFD().sync();
            reporter.report(written, total);
            return wroteThisAttempt;
        } catch (IOException error) {
            ComponentCancellation.check();
            long kept = part.isFile() ? part.length() : 0;
            throw new Failure(CODE_NETWORK_FAILED,
                    "[DOWNLOAD_NETWORK_FAILED] 下载失败：" + error + "（更新源 " + request.url + "）",
                    kept > 0
                            ? "检查网络/更新源可达性；已保留 " + kept + " B，重试会断点续传"
                            : "检查网络/更新源可达性（" + request.url + "）后重试",
                    wroteThisAttempt, false, error, true);
        } finally {
            closeQuietly(input);
            closeQuietly(output);
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static long expectedTotalBytes(Request request, HttpURLConnection connection, long startOffset) {
        if (request.sizeBytes > 0) {
            return request.sizeBytes;
        }
        long contentLength = connection.getContentLengthLong();
        if (contentLength > 0) {
            return startOffset + contentLength;
        }
        return -1;
    }

    /** 解析 {@code Content-Range: bytes 100-999/1000} 的起点；解析不出返回 -1（不猜）。 */
    static long parseContentRangeStart(String header) {
        if (header == null) {
            return -1;
        }
        String text = header.trim().toLowerCase(Locale.ROOT);
        if (!text.startsWith("bytes")) {
            return -1;
        }
        int dash = text.indexOf('-');
        if (dash < 0) {
            return -1;
        }
        String start = text.substring("bytes".length(), dash).replace(" ", "").replace("=", "");
        try {
            return Long.parseLong(start);
        } catch (NumberFormatException error) {
            return -1;
        }
    }

    /** 进度回调的保险丝：监听器（UI）抛异常不能影响下载，只记一次 warning。 */
    private static final class ProgressReporter {
        private final ProgressListener listener;
        private final List<String> warnings;
        private boolean broke;

        ProgressReporter(ProgressListener listener, List<String> warnings) {
            this.listener = listener;
            this.warnings = warnings;
        }

        void report(long bytesRead, long totalBytes) {
            if (listener == null || broke) {
                return;
            }
            try {
                listener.onProgress(bytesRead, totalBytes);
            } catch (Throwable error) {
                broke = true;
                warnings.add("进度监听器抛异常（已忽略，后续不再回调）：" + error);
                ComponentLog.w(TAG, "progress listener threw（已忽略）：" + error);
            }
        }
    }

    // ------------------------------------------------------------------ 缓存命中

    private static Result cacheHitOrNull(final File root, final Request request, final String id,
                                         final String version, final long started, final List<String> warnings) {
        return ComponentInstaller.withInstallLock(root, new ComponentInstaller.LockedAction<Result>() {
            @Override public Result run() {
                ComponentCancellation.check();
                ComponentTransaction.requireLegacy(root, id);
                ComponentInstaller.recoverActiveLocked(root, id);
                ComponentDescriptor current = ComponentInstaller.verifiedNewerActive(
                        root,id,version,request.versionCode == null ? 0 : request.versionCode);
                if (current != null) {
                    ComponentInstaller.checkAppVersion(current.metadata(), request.appVersionCode, current.versionDir());
                    warnings.add("清单版本 " + version + " 低于已安装 " + current.version()
                            + "（versionCode=" + current.metadata().versionCode() + "），保留当前组件，未下载或降级");
                    return Result.ok(id, current.version(), current.versionDir(), 0, false, true,
                            started, warnings, current.metadata().versionCode());
                }
                File versionDir = ComponentStore.versionDir(root, id, version);
                if (!versionDir.exists() || request.allowReplace) return null;
                ComponentDescriptor descriptor;
                try {
                    descriptor = ComponentDescriptor.read(versionDir);
                    if (request.versionCode != null && descriptor.metadata().versionCode() != request.versionCode.intValue()) {
                        throw new IOException("Cached versionCode differs from the catalog");
                    }
                    ComponentIntegrity.verify(versionDir);
                    String recorded = ComponentArchive.readText(
                            new File(versionDir, ComponentInstaller.ARCHIVE_SHA_MARKER)).trim();
                    if (!request.sha256.equals(recorded)) {
                        throw new IOException("Cached archive digest differs from the catalog");
                    }
                    String abi = trimToEmpty(descriptor.manifest().nativeAbi);
                    if (!abi.isEmpty() && !trimToEmpty(request.deviceAbi).isEmpty()
                            && !abi.equals(request.deviceAbi)) {
                        throw new IOException("Cached ABI differs from this device");
                    }
                } catch (Exception invalid) {
                    if (invalid instanceof ComponentException
                            && "COMPONENT_CANCELLED".equals(((ComponentException) invalid).code)) throw (ComponentException) invalid;
                    // A READY marker is a commit record, not an integrity check. Repair under the
                    // installation lock after obtaining a newly verified archive.
                    request.allowReplace = true;
                    warnings.add("缓存完整性校验失败，将重新安装 " + id + "@" + version + "：" + invalid);
                    return null;
                }
                // An incompatible cached release is not corrupt. Do not redownload or activate it.
                ComponentInstaller.checkAppVersion(descriptor.metadata(), request.appVersionCode, versionDir);
                ComponentCancellation.check();
                ComponentInstaller.switchActive(root, id, version, warnings);
                ComponentDescriptor active = ComponentStore.requireActive(root, id);
                if (!version.equals(active.version())) {
                    throw new ComponentException("INSTALL_VERIFY_FAILED", "Cache activation read-back failed");
                }
                ComponentLog.i(TAG, "cache verified and active id=" + id + " version=" + version);
                return Result.ok(id, version, versionDir, 0, false, true, started, warnings, active.metadata().versionCode());
            }
        });
    }

    // ------------------------------------------------------------------ 小工具

    private static String readText(File file) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        java.io.FileInputStream in = new java.io.FileInputStream(file);
        try {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
        } finally {
            try { in.close(); } catch (Throwable ignored) { }
        }
        return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void writeText(File file, String content) throws java.io.IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        java.io.FileOutputStream out = new java.io.FileOutputStream(file);
        try {
            out.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.getFD().sync();
        } finally {
            try { out.close(); } catch (Throwable ignored) { }
        }
    }

    // ------------------------------------------------------------------ 校验 / 其他小工具

    /** 参数校验（sha256 已在调用方先判）；返回 null = 通过。 */
    private static String validate(Request request, String id, String version) {
        if (id == null || id.isEmpty()) {
            return "id 为空";
        }
        if (!ComponentMetadata.isSafeName(id)) {
            return "id 不安全（只允许 [A-Za-z0-9._-] 且不含 ..）：" + id;
        }
        if (version == null || version.isEmpty()) {
            return "version 为空";
        }
        if (!ComponentMetadata.isSafeName(version)) {
            return "version 不安全（只允许 [A-Za-z0-9._-] 且不含 ..）：" + version;
        }
        String url = trimToEmpty(request.url);
        if (url.isEmpty()) {
            return "url 为空";
        }
        String lower = url.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return "url 只支持 http(s)://（实际=" + url + "）";
        }
        return null;
    }

    /** 失败码 → 可抄的修法（UI 直接展示 {@link Result#hint}）。 */
    static String hintFor(String code) {
        if (CODE_CATALOG_FETCH_FAILED.equals(code)) {
            return "请检查网络和下载源地址后重试。使用局域网下载源时，请确认服务器的 IP 地址和端口是否有变化。";
        }
        if (CODE_CATALOG_INVALID.equals(code)) {
            return "components.json 坏了：重新生成（node tools/components/build-components-manifest.mjs）；"
                    + "本版应回落 APK 插件路径";
        }
        if (CODE_CATALOG_MISSING_COMPONENT.equals(code)) {
            return "请更新下载源，或从 ZIP 文件安装此组件。";
        }
        if (CODE_CATALOG_ABI_UNAVAILABLE.equals(code)) {
            return "清单只有别的 ABI：换对应 ABI 的组件包（不会静默降级）";
        }
        if (CODE_MIN_APP_VERSION.equals(code)) {
            return "请先升级 AI.js Pro，或选择支持当前宿主版本的组件包";
        }
        if (CODE_DISK_FULL.equals(code)) {
            return "清理设备存储后重试；已安装的旧版本与用户数据不会被删除";
        }
        return "稍后重试；仍失败请带 logcat（grep 'C-COMP " + TAG + "'）反馈";
    }

    /** 安装失败码 → 修法（安装器/清单的 code 原样透传，不吞不改写）。 */
    static String hintForInstall(String code) {
        if (CODE_MIN_APP_VERSION.equals(code)) return hintFor(code);
        if (code == null) {
            return hintFor(CODE_INSTALL_FAILED);
        }
        if ("NATIVE_ABI_MISMATCH".equals(code)) {
            return "清单里的包 ABI 与本机不符：换 ABI 对应的组件包（不会静默降级）";
        }
        if ("COMPONENT_VERSION_EXISTS".equals(code)) {
            return "同版本目录已存在（已加载的 .so 不能卸载）：升级请 bump 组件 version；确要覆盖用 allowReplace=true";
        }
        if ("DEX_MISSING".equals(code) || "NATIVE_LIBS_MISSING".equals(code)) {
            return "组件包不完整（清单声明的 dex/so 不在包里）：换个包或重新打包";
        }
        if ("INSTALL_HASH_MISMATCH".equals(code) || "INSTALL_MISSING_FILE".equals(code)) {
            return "包的逐文件 sha256 与清单不符/文件缺失：包被改动或清单过期，重新打包发布";
        }
        if (code.startsWith("INSTALL_")) {
            return "安装失败：检查剩余空间与 components 目录权限；包已保留，重试不再下载";
        }
        return "核对组件包与其 component.json 后重试；包已保留，重试不再下载";
    }

    private static String sha256OrNull(File file, List<String> warnings) {
        try {
            return ComponentInstaller.sha256(file);
        } catch (RuntimeException error) {
            // Pausing during final verification must not be mistaken for corrupt bytes.
            ComponentCancellation.check();
            warnings.add("算文件 SHA-256 失败（" + file.getAbsolutePath() + "）：" + error);
            return null;
        }
    }

    private static void deleteQuietly(File file, List<String> warnings) {
        if (file == null || !file.exists()) {
            return;
        }
        if (!ComponentArchive.deleteRecursively(file)) {
            warnings.add("删不掉临时文件（GC 不会管它，请手动清理）：" + file.getAbsolutePath());
        }
    }

    private static void release(FileLock lock) {
        if (lock == null) {
            return;
        }
        try {
            lock.release();
        } catch (IOException ignored) {
        }
    }

    private static void closeQuietly(Closeable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (IOException ignored) {
        }
    }

    private static String safeDeviceAbi(List<String> warnings) {
        try {
            return ComponentRegistry.deviceAbi();
        } catch (Throwable error) {
            warnings.add("探测本机首选 ABI 失败（本次不校验 ABI）：" + error);
            ComponentLog.w(TAG, "deviceAbi 探测失败：" + error);
            return null;
        }
    }

    private static String requestId(Request request) {
        return request == null ? null : trimToEmpty(request.id);
    }

    private static String requestVersion(Request request) {
        return request == null ? null : trimToEmpty(request.version);
    }

    private static long elapsedMs(long started) {
        return Math.max(0, System.currentTimeMillis() - started);
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private static String shortHex(String hex) {
        if (hex == null || hex.isEmpty()) {
            return "<none>";
        }
        return hex.length() <= 16 ? hex : hex.substring(0, 16) + "…";
    }

    /** {@code http://h:8080/components/components.json → http://h:8080/components/}（解析不出时返回原串）。 */
    static String baseUrlOf(String catalogUrl) {
        String url = trimToEmpty(catalogUrl);
        int slash = url.lastIndexOf('/');
        if (slash < 0 || slash <= "https://".length()) {
            return url;
        }
        return url.substring(0, slash + 1);
    }

    // ------------------------------------------------------------------ 内部失败（只在类内流转，边界处收敛成 Result）

    static final class Failure extends RuntimeException {
        final String code;
        final String hint;
        final long bytes;
        final boolean shaVerified;
        /** 是否值得在本次调用内立即重试（网络层/服务器临时问题）。 */
        final boolean retryable;

        Failure(String code, String message, String hint, long bytes, boolean shaVerified,
                Throwable cause, boolean retryable) {
            super(message, cause);
            this.code = code == null || code.isEmpty() ? CODE_INTERNAL : code;
            this.hint = hint == null ? "" : hint;
            this.bytes = bytes;
            this.shaVerified = shaVerified;
            this.retryable = retryable;
        }
    }

    // ------------------------------------------------------------------ 组件清单（components.json）

    /**
     * 组件清单 {@code components.json} 的解析/拉取（<b>与插件清单 {@code plugins.json} 是两套东西</b>）。
     *
     * <p>格式（{@code tools/components/build-components-manifest.mjs} 生成；sha256/大小都是实测值，不手写）：
     * <pre>
     * {"schema":1,"generatedAt":"2026-11-16T23:40:00+08:00",
     *  "components":[{"id":"ocr","name":"OCR 组件","version":"1.0.1","versionCode":2,
     *                 "minAppVersion":465,"abi":"arm64-v8a",
     *                 "url":"http://…/components/ocr-component-1.0.1.zip",
     *                 "sha256":"014f…3bdb","sizeBytes":14753207,"notes":"…"}]}
     * </pre>
     *
     * <p>解析/拉取失败抛 {@link ComponentException}（code = {@code CATALOG_*}），由
     * {@link #downloadFromCatalog} 收敛成 {@link Result}；直接调 {@code fetch}/{@code parse} 的调用方自行 catch。
     */
    public static final class Catalog {

        public static final int SCHEMA = 1;

        public final int schema;
        public final String generatedAt;
        public final List<Entry> components;

        private Catalog(int schema, String generatedAt, List<Entry> components) {
            this.schema = schema;
            this.generatedAt = generatedAt;
            this.components = Collections.unmodifiableList(components);
        }

        /** 清单里的一条组件。 */
        public static final class Entry {
            public final String id;
            public final String name;
            public final String version;
            public final int versionCode;
            public final boolean versionCodeDeclared;
            public final int minAppVersion;
            /** native ABI（{@code arm64-v8a} 等）；空 = 与 ABI 无关。 */
            public final String abi;
            public final String url;
            public final String sha256;
            public final long sizeBytes;
            public final String notes;
            /** At most two alternate attachment URLs, bound to this entry's exact SHA/size. */
            public final List<String> mirrors;
            final ComponentRelease release;

            Entry(String id, String name, String version, int versionCode, int minAppVersion, String abi,
                  String url, String sha256, long sizeBytes, String notes) {
                this(id,name,version,versionCode,minAppVersion,abi,url,sha256,sizeBytes,notes,true);
            }

            Entry(String id, String name, String version, int versionCode, int minAppVersion, String abi,
                  String url, String sha256, long sizeBytes, String notes, boolean versionCodeDeclared) {
                this(id,name,version,versionCode,minAppVersion,abi,url,sha256,sizeBytes,notes,versionCodeDeclared,Collections.emptyList());
            }

            Entry(String id,String name,String version,int versionCode,int minAppVersion,String abi,String url,
                  String sha256,long sizeBytes,String notes,boolean versionCodeDeclared,List<String> mirrors) {
                this(id,name,version,versionCode,minAppVersion,abi,url,sha256,sizeBytes,notes,versionCodeDeclared,mirrors,null);
            }

            private Entry(String id,String name,String version,int versionCode,int minAppVersion,String abi,String url,
                  String sha256,long sizeBytes,String notes,boolean versionCodeDeclared,List<String> mirrors,ComponentRelease release) {
                this.release = release;
                this.id = id;
                this.name = name;
                this.version = version;
                this.versionCode = versionCode;
                this.versionCodeDeclared = versionCodeDeclared;
                this.minAppVersion = minAppVersion;
                this.abi = abi;
                this.url = url;
                this.sha256 = sha256;
                this.sizeBytes = sizeBytes;
                this.notes = notes;
                this.mirrors=Collections.unmodifiableList(new ArrayList<>(mirrors));
            }

            /** 相对 url 按清单所在目录解析（清单里已经是绝对 URL 时原样返回）。 */
            public String resolvedUrl(String manifestBaseUrl) {
                return resolveAttachmentUrl(url,manifestBaseUrl);
            }

            public List<String> resolvedDownloadUrls(String manifestBaseUrl) {
                LinkedHashSet<String> urls=new LinkedHashSet<>();
                urls.add(resolvedUrl(manifestBaseUrl));
                for(String mirror:mirrors) urls.add(resolveAttachmentUrl(mirror,manifestBaseUrl));
                return new ArrayList<>(urls);
            }

            private static String resolveAttachmentUrl(String url,String manifestBaseUrl) {
                if (url == null) {
                    return "";
                }
                String lower = url.toLowerCase(Locale.ROOT);
                if (lower.startsWith("http://") || lower.startsWith("https://")) {
                    return url;
                }
                String base = trimToEmpty(manifestBaseUrl);
                String relative = url.startsWith("./") ? url.substring(2) : url;
                while (relative.startsWith("/")) {
                    relative = relative.substring(1);
                }
                if (base.isEmpty()) {
                    return relative;
                }
                if (relative.isEmpty()) {
                    return base;
                }
                return base.endsWith("/") ? base + relative : base + "/" + relative;
            }

            /** 与设备 ABI 是否兼容（条目 abi 为空 = 任意；大小写不敏感）。 */
            public boolean abiCompatible(String deviceAbi) {
                if (abi == null || abi.trim().isEmpty()) {
                    return true;
                }
                if (deviceAbi == null || deviceAbi.trim().isEmpty()) {
                    return true;
                }
                return abi.trim().equalsIgnoreCase(deviceAbi.trim());
            }

            public String summary() {
                return id + "@" + version + " versionCode=" + versionCode + " minAppVersion=" + minAppVersion
                        + " abi=" + (abi == null || abi.isEmpty() ? "<any>" : abi)
                        + " size=" + sizeBytes + " sha256=" + shortHex(sha256) + " url=" + url;
            }
        }

        /** 解析清单文本（schema 只认 1；必填字段缺失/类型不对点名失败，坏条目跳过并记 warn）。 */
        public static Catalog parse(String jsonText) {
            if (jsonText == null || jsonText.trim().isEmpty()) {
                throw new ComponentException(CODE_CATALOG_INVALID,
                        "[CATALOG_INVALID] 组件清单是空文本");
            }
            JSONObject root;
            try {
                root = new JSONObject(jsonText.replace("\uFEFF", ""));
            } catch (JSONException error) {
                throw new ComponentException(CODE_CATALOG_INVALID,
                        "[CATALOG_INVALID] 组件清单不是合法 JSON：" + error.getMessage(), error);
            }
            int schema = root.optInt("schema", -1);
            if (schema != SCHEMA) {
                throw new ComponentException(CODE_CATALOG_INVALID,
                        "[CATALOG_INVALID] 组件清单 schema=" + schema + " 不受支持（本类只认 " + SCHEMA + "）");
            }
            JSONArray array = root.optJSONArray("components");
            if (array == null) {
                throw new ComponentException(CODE_CATALOG_INVALID,
                        "[CATALOG_INVALID] 组件清单缺少 components 数组");
            }
            List<Entry> entries = new ArrayList<Entry>();
            List<String> problems = new ArrayList<String>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) {
                    problems.add("components[" + i + "] 不是对象");
                    continue;
                }
                String id = trimToEmpty(item.optString("id", ""));
                String version = trimToEmpty(item.optString("version", ""));
                String url = trimToEmpty(item.optString("url", ""));
                String sha256 = ComponentMetadata.normalizeSha(trimToEmpty(item.optString("sha256", "")));
                long sizeBytes = item.optLong("sizeBytes", 0L);
                if (id.isEmpty() || !ComponentMetadata.isSafeName(id)) {
                    problems.add("components[" + i + "].id 缺失/不安全：" + item.optString("id", ""));
                    continue;
                }
                if (version.isEmpty() || !ComponentMetadata.isSafeName(version)) {
                    problems.add("components[" + i + "](" + id + ").version 缺失/不安全：" + version);
                    continue;
                }
                if (url.isEmpty()) {
                    problems.add("components[" + i + "](" + id + ").url 为空");
                    continue;
                }
                if (!ComponentMetadata.isSha256Hex(sha256)) {
                    problems.add("components[" + i + "](" + id + ").sha256 不是 64 位 hex：" + sha256);
                    continue;
                }
                if (sizeBytes <= 0) {
                    problems.add("components[" + i + "](" + id + ").sizeBytes 缺失/非正数（只能校验 sha256）");
                }
                ComponentRelease release = ComponentRelease.declared(item) ? new ComponentRelease(item) : null;
                entries.add(new Entry(id, item.optString("name", id), version,
                        item.optInt("versionCode", 0), item.optInt("minAppVersion", 0),
                        trimToEmpty(item.optString("abi", "")), url, sha256, sizeBytes,
                        item.optString("notes", ""), item.has("versionCode"),readMirrors(item.optJSONArray("mirrors"),url),release));
            }
            if (entries.isEmpty()) {
                throw new ComponentException(CODE_CATALOG_INVALID,
                        "[CATALOG_INVALID] 组件清单里没有可用条目（problems=" + problems + "）");
            }
            if (!problems.isEmpty()) {
                // 有坏条目但仍有能用的条目：如实记日志，照常返回（不静默吞掉）
                ComponentLog.w(TAG, "组件清单有 " + problems.size() + " 条坏条目（已跳过）：" + problems);
            }
            return new Catalog(schema, optString(root, "generatedAt"), entries);
        }

        /** 读本地清单文件（发布侧预检/离线用例用）。 */
        public static Catalog read(File file) {
            if (file == null || !file.isFile()) {
                throw new ComponentException(CODE_CATALOG_INVALID,
                        "[CATALOG_INVALID] 组件清单文件不存在："
                                + (file == null ? "null" : file.getAbsolutePath()));
            }
            try {
                byte[] bytes = ComponentArchive.readFile(file, MAX_CATALOG_BYTES);
                return parse(new String(bytes, "UTF-8"));
            } catch (IOException error) {
                throw new ComponentException(CODE_CATALOG_INVALID,
                        "[CATALOG_INVALID] 读组件清单失败：" + file.getAbsolutePath() + " : " + error, error);
            }
        }

        /** HTTP(S) 拉清单（几 KB；<b>不做</b> ETag 条件请求 —— 低频操作，不值得多一套状态）。 */
        public static Catalog fetch(String url, int connectTimeoutMs, int readTimeoutMs) {
            String target = trimToEmpty(url);
            if (!DEFAULT_CATALOG_URL.equals(target)) {
                return fetchEndpoint(target, "application/json", connectTimeoutMs, readTimeoutMs);
            }
            try {
                return fetchEndpoint(catalogRequestUrl(target,System.currentTimeMillis()), catalogAcceptHeader(target),
                        Math.min(1800,connectTimeoutMs),Math.min(2200,readTimeoutMs));
            } catch (ComponentException first) {
                ComponentCancellation.check();
                if (!CODE_CATALOG_FETCH_FAILED.equals(first.code)) throw first;
                ComponentLog.w(TAG, "GitHub API 不可用，改读官方 raw 组件目录");
                return fetchEndpoint(target, "application/json", connectTimeoutMs, readTimeoutMs);
            }
        }

        private static Catalog fetchEndpoint(String target, String accept, int connectTimeoutMs, int readTimeoutMs) {
            String lower = target.toLowerCase(Locale.ROOT);
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                throw new ComponentException(CODE_CATALOG_FETCH_FAILED,
                        "[CATALOG_FETCH_FAILED] 组件清单地址必须是 http(s)://（实际=" + target + "）");
            }
            HttpURLConnection connection = null;
            InputStream input = null;
            try {
                ComponentCancellation.check();
                connection = (HttpURLConnection) new URL(target).openConnection();
                connection.setConnectTimeout(connectTimeoutMs <= 0 ? DEFAULT_CONNECT_TIMEOUT_MS : connectTimeoutMs);
                connection.setReadTimeout(readTimeoutMs <= 0 ? DEFAULT_READ_TIMEOUT_MS : readTimeoutMs);
                connection.setInstanceFollowRedirects(true);
                connection.setUseCaches(false);
                connection.setRequestProperty("User-Agent", USER_AGENT);
                connection.setRequestProperty("Accept", accept);
                connection.setRequestProperty("Cache-Control","no-cache");
                connection.setRequestProperty("Pragma","no-cache");
                int code = connection.getResponseCode();
                if (code != HttpURLConnection.HTTP_OK) {
                    throw new ComponentException(CODE_CATALOG_FETCH_FAILED,
                            "[CATALOG_FETCH_FAILED] 拉组件清单失败：HTTP " + code + "（" + target + "）");
                }
                input = connection.getInputStream();
                byte[] buffer = new byte[16 * 1024];
                ByteArrayOutputStream out = new ByteArrayOutputStream(8 * 1024);
                int read;
                while ((read = input.read(buffer)) != -1) {
                    ComponentCancellation.check();
                    out.write(buffer, 0, read);
                    if (out.size() > MAX_CATALOG_BYTES) {
                        throw new ComponentException(CODE_CATALOG_INVALID,
                                "[CATALOG_INVALID] 组件清单超过 " + MAX_CATALOG_BYTES + " B（" + target + "）");
                    }
                }
                return parse(new String(out.toByteArray(), "UTF-8"));
            } catch (ComponentException error) {
                throw error;
            } catch (IOException error) {
                throw new ComponentException(CODE_CATALOG_FETCH_FAILED,
                        "[CATALOG_FETCH_FAILED] 拉组件清单失败（" + target + "）：" + error, error);
            } finally {
                closeQuietly(input);
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }

        /** 按 id 取条目；同 id 多版本时取 versionCode 最大（同 versionCode 再按语义化版本比）。 */
        public Entry entryOrNull(String id) {
            String wanted = trimToEmpty(id);
            Entry best = null;
            for (Entry entry : components) {
                if (entry.id.equals(wanted)) {
                    best = newer(best, entry);
                }
            }
            return best;
        }

        /** 按 id + 设备 ABI 取条目（{@code deviceAbi} 为空 = 不筛 ABI）。 */
        public Entry entryOrNull(String id, String deviceAbi) {
            String wanted = trimToEmpty(id);
            Entry best = null;
            for (Entry entry : components) {
                if (entry.id.equals(wanted) && entry.abiCompatible(deviceAbi)) {
                    best = newer(best, entry);
                }
            }
            return best;
        }

        public int size() {
            return components.size();
        }

        private static Entry newer(Entry best, Entry candidate) {
            if (best == null) {
                return candidate;
            }
            if (candidate.versionCode > best.versionCode) {
                return candidate;
            }
            if (candidate.versionCode == best.versionCode
                    && ComponentStore.compareVersions(candidate.version, best.version) > 0) {
                return candidate;
            }
            return best;
        }

        private static String optString(JSONObject root, String name) {
            if (root == null || !root.has(name) || root.isNull(name)) {
                return "";
            }
            return root.optString(name, "");
        }

        private static List<String> readMirrors(JSONArray array,String primary) {
            LinkedHashSet<String> urls=new LinkedHashSet<>();
            if(array!=null) for(int index=0;index<array.length()&&urls.size()<2;index++) {
                Object raw=array.opt(index);
                if(!(raw instanceof String)) continue;
                String url=((String)raw).trim();
                if(!url.isEmpty()&&!url.equals(primary)) urls.add(url);
            }
            return new ArrayList<>(urls);
        }
    }
}
