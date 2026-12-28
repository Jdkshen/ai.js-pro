package com.stardust.autojs.components;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 文件形态组件的<b>自动下载调度器</b>（task-156，B 方案：App 默认不带 OCR 组件包，首次 {@code $ocr} 时联网拉）。
 *
 * <p>本类只管「何时下、下到哪一步、失败了怎么办」这三件事，<b>不自己下载、不自己解压、不自己安装</b>：
 * <ul>
 *   <li>下载 / 校验 / 解压 / 安装 → {@link ComponentDownloader}（task-155，唯一实现）；
 *       本类只调它的 {@code downloadFromCatalog(Context, catalogUrl, id, appVersionCode, ProgressListener)}
 *       并消费它返回的 {@code Result}（阻塞、永不抛，见那边的类注释）。</li>
 *   <li>可用性以磁盘 active 为准。按宿主锁定的资源还须匹配 {@link OnDemandAssets} 的版本和文件。</li>
 *   <li>{@code $ocr} 的回落 → {@link ComponentOcrBridge}（本次下载中/失败仍返回 null ⇒ JS 走原 APK 插件路径，
 *       那条路径一行未改，见 {@code assets/modules/__ocr__.js:108-113}）。</li>
 * </ul>
 *
 * <p><b>状态机</b>（对外只暴露这五个，字段见 {@link Status}）：
 * <pre>
 *   idle ──ensureAsync──▶ downloading ──字节收满──▶ installing ──active 校验通过──▶ ready
 *     ▲                          │                        │
 *     │                          └── 瞬态失败（网络/清单拉不到/另一进程在下）──┐
 *     └──────────────── 退避窗口过后再 ensureAsync ────────────────────────┤
 *                                                                          ▼
 *   failed ◀── 终态失败（sha 不符 / 清单里没这个组件 / ABI 不符 / 安装校验失败）
 * </pre>
 *
 * <p><b>为什么瞬态失败归 idle 而不是 failed</b>（w18 task-155 定的口径，照抄不另立）：
 * {@code CATALOG_FETCH_FAILED} / {@code DOWNLOAD_NETWORK_FAILED} / {@code DOWNLOAD_HTTP_FAILED}（非 404）/
 * {@code DOWNLOAD_BUSY} / {@code DOWNLOAD_LOCK_BUSY} / {@code DOWNLOAD_LOCK_FAILED} / {@code DOWNLOAD_DISK_FAILED}
 * 都是「这一次不行、下一次可能行」；把它们标成 failed 会让组件页在断网时一片红，
 * 而用户真正需要知道的是「还没装、会自动再试」。终态失败才是「重试也没用，得改清单/换包/升级宿主」。
 * 两种都<b>照样</b>把 {@link Status#code}/{@link Status#error} 摆在 UI 上（不静默），区别只在红/灰与要不要给重试按钮。
 *
 * <p><b>四条硬不变量</b>（改代码前先读；每条都对应一次真机/仓库既有教训）：
 * <ol>
 *   <li><b>绝不抛</b>：{@link #ensureAsync} / {@link #status} 的返回值就是全部结果，异常一律吞进状态。
 *       理由：触发点在 {@code $ocr} 主路径上（{@link ComponentOcrBridge}），那里抛一个异常就会把
 *       「本次回落 APK 插件」这条兜底也一起打断 —— 用户看到的是「OCR 直接不可用」，而不是「这次不行、下次生效」。
 *       与 {@link ComponentOcrBridge#createOcrSessionOrNull} 的「永不抛」同一约定。</li>
 *   <li><b>不阻塞调用方</b>：{@link #ensureAsync} 只做「状态判定 + 起一条 daemon 线程」就返回，
 *       下载在后台（{@link ComponentDownloader} 是阻塞的，14.7 MB 包在 K40 上几秒到十几秒）。
 *       触发点既在脚本线程上也可能在 UI 桥线程上，都绝不允许等下载。</li>
 *   <li><b>同一 id 只跑一个任务</b>：内存里同 id 的 {@code downloading/installing} 期间重复触发直接忽略；
 *       跨进程由每个 id 的 {@code .auto.lock} 寿命锁协调，下载器另有全局文件传输锁。</li>
 *   <li><b>失败可重试 + 退避</b>：失败后 {@link #BACKOFF_MS} 指定的窗口内忽略新触发（避免「每调一次 {@code $ocr}
 *       就重下一次 14 MB」），窗口过后由「下一次 {@code $ocr}」或「组件页重试按钮」驱动下一次尝试。
 *       <b>刻意不做常驻定时重试</b>：本仓库没有可靠的后台定时器（进程随时可能被杀），
 *       定时器只会制造「看起来在重试、其实进程早死了」的假象，还耗电。</li>
 * </ol>
 *
 * <p>进度及失败原子写入私有目录的 {@code .auto-status.json}，供主进程观察脚本进程的下载。
 * {@code downloading/installing} 还必须有存活的 {@code .auto.lock}；进程退出后降为可重试 idle。
 * 「装好了没」仍只认 active + READY；停用后旧的 ready 快照不能覆盖磁盘事实。
 *
 * <p><b>与 APK 插件路径的关系（照实写）</b>：本类<b>不</b>接管、不替换、不修改今天的 APK 插件路径。
 * 无论本类处于哪个状态，{@code $ocr} 的判定顺序仍是「文件形态已装 ⇒ 用组件；否则 ⇒ 原插件路径」。
 * 因此「下载中/下载失败」时用户看到的行为与「从未下载过」完全一致（只会多一行 logcat 与页面上的状态）。
 *
 * <p>纯逻辑部分（{@link #backoffMs} / {@link #percentOf} / 状态机）与 Android 依赖已经分开：
 * {@link #setAttemptOverride} 让 JVM 用例能注入假执行者把状态机整条走通，不需要网络
 * （用例见 {@code output/task-156-provisioner-20261116/ProvisionerHarness.java}）。
 */
public final class ComponentAutoProvisioner {

    public static final String TAG = "ComponentAutoProvisioner";

    // ------------------------------------------------------------------ 状态（对外枚举）

    /**
     * 未装且没有任务在跑。
     *
     * <p>{@link Status#code} 为空 = 从未尝试过；非空 = 上一次因<b>瞬态</b>原因没成（断网/清单拉不到/另一进程在下），
     * 退避窗口过后会自动再试。
     */
    public static final String STATE_IDLE = "idle";
    /** 已受理并正在跑后台任务（含「先拉清单」这一小段，见 {@link Status#stage}）。 */
    public static final String STATE_DOWNLOADING = "downloading";
    /**
     * 字节已收满，下载器正在「校验 sha256 → 解压 → 逐文件校验 → 提交版本目录 → 切 active」。
     *
     * <p>这是<b>近似状态</b>：{@link ComponentDownloader} 的进度回调只覆盖下载段，
     * 下载与安装之间没有分界事件 ⇒ 本类用「bytesRead ≥ totalBytes（且 totalBytes > 0）」推断。
     * 装好之后一定被「active 校验通过 ⇒ {@link #STATE_READY}」覆盖，所以它只会短暂出现。
     */
    public static final String STATE_INSTALLING = "installing";
    /** 组件已 active 可用（本进程下次 {@code $ocr} 就用组件）。 */
    public static final String STATE_READY = "ready";
    /** 这一次尝试失败且<b>重试也没用</b>（见 {@link #isTransient}）；{@link Status#code} 点名原因。 */
    public static final String STATE_FAILED = "failed";

    /** {@link Status#stage}：正在拉组件清单（还没开始收字节，totalBytes 未知）。 */
    public static final String STAGE_CATALOG = "catalog";
    /** {@link Status#stage}：正在下载 zip。 */
    public static final String STAGE_DOWNLOAD = "download";
    /** {@link Status#stage}：校验/解压/安装（近似，见 {@link #STATE_INSTALLING}）。 */
    public static final String STAGE_INSTALL = "install";

    // ------------------------------------------------------------------ 触发来源（日志、Status 与显式更新判定）

    /** {@code $ocr} 首次使用（{@link ComponentOcrBridge#isInstalled} 未装 / {@code createOcrSessionOrNull} 失败）。 */
    public static final String TRIGGER_OCR_FIRST_USE = "ocr-first-use";
    /** 组件页「下载 / 重试 / 检查更新」按钮；即使已有 active 也重新检查清单。 */
    public static final String TRIGGER_UI_RETRY = "ui-retry";
    /** 其它调用方（脚本 / 诊断 / 将来的「立即下载」）。 */
    public static final String TRIGGER_MANUAL = "manual";

    // ------------------------------------------------------------------ 策略常量

    /**
     * 组件清单（{@code components.json}）默认地址（task-155 发布侧同址）。
     *
     * <p>与仓库既有做法同源：{@code Node24RuntimeDownloader.java:29} 的更新源就是
     * {@code http://192.168.10.7:8080/...}（LAN 静态服务；{@code tools/serve-updates.ps1} 默认
     * {@code -Port 8080 -Dir .artifacts/updates}）⇒ 组件资源落在该服务目录的子目录 {@code components/} 下。
     * 注意 {@code tools/publish.ps1:39} 里的 {@code 192.168.10.5} 是旧值（w18 核过本机网卡只有 192.168.10.7）。
     *
     * <p>运行期可覆盖（{@link #setCatalogUrl}）：换网络、各自的 LAN 机器、JVM 用例都要能改；
     * 但<b>不做成用户可见设置项</b>（避免「设置错了 ⇒ 自动下载永远失败」这种自造故障）。
     *
     * <p><b>字面量只有一份</b>：本常量直接引用 {@link ComponentDownloader#DEFAULT_CATALOG_URL}
     * （task-155 的下载器类里那份）—— 两处各存一个字面量迟早会漂移，而「清单地址不一致」这种故障
     * 在真机上表现为「永远下载失败」，很难查。
     */
    public static final String DEFAULT_CATALOG_URL = ComponentDownloader.DEFAULT_CATALOG_URL;

    /**
     * 失败后的退避窗口（毫秒）：第 1 次失败等 2s、第 2 次 5s、第 3 次 15s、第 4 次 60s、之后封顶 300s。
     *
     * <p>为什么是这张表：刚断网时用户往往紧接着重试（2s 足够快）；连着失败说明不是瞬时抖动
     * （60s/300s 避免「每按一次 {@code $ocr} 就重下一遍 14.7 MB」）。
     * 与 {@code flutter-ui/lib/components_logic.dart} 的 {@code provisionBackoffMs} 是同一张表
     * （宿主没给 {@code retryInMs} 时 UI 用镜像值兜底）；改这里要同步那边。
     */
    public static final long[] BACKOFF_MS = {2_000L, 5_000L, 15_000L, 60_000L, 300_000L};

    /**
     * 本类<b>自己产生</b>的瞬态 code（下载器不可能给出的那几个）。
     *
     * <p>为什么单列：失败码的「瞬态还是终态」口径**唯一来源是 {@link ComponentDownloader#isTransient}**
     * （w18 按每条失败的真实语义逐条�定：4xx/校验不符/安装族 = 终态，网络族/锁族/清单拉取 = 瞬态）。
     * 本类不复制第二张表，只补自己产生的 code（下载器不知道它们）。
     */
    private static final Set<String> OWN_TRANSIENT_CODES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "COMPONENT_AUTO_UNEXPECTED", "COMPONENT_AUTO_START_FAILED", "COMPONENT_AUTO_INTERRUPTED")));

    /**
     * 本类自己产生的<b>终态</b> code：下了也装不上/装上了但不可用，重试只会白费流量与时间。
     */
    private static final Set<String> OWN_PERMANENT_CODES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "COMPONENT_NOT_ACTIVE_AFTER_INSTALL")));

    // ------------------------------------------------------------------ 可注入的执行者（唯一测试缝）

    /**
     * 一次尝试的执行者（默认实现 = 调 {@link ComponentDownloader#downloadFromCatalog}）。
     *
     * <p>为什么留这个缝：本类的价值全在<b>状态机</b>（单飞 / 退避 / 失败分类 / ready 判定），
     * 而真下载要网络与 14.7 MB 包。JVM 上用一个假 {@link Attempt} 就能把状态机全部走一遍，
     * 不需要把下载器再抽象一遍（也绝不复制它的实现）。
     */
    public interface Attempt {
        Outcome run(Context host, String id, String catalogUrl, int appVersionCode,
                    ComponentDownloader.ProgressListener listener);
    }

    /** Local configuration only: implementations must not fetch a catalog or initialize networking. */
    public interface CatalogUrlResolver { String resolve(Context host); }

    /** 一次尝试的结果（{@link ComponentDownloader.Result} 的窄化映射；只有本类需要的那几个字段）。 */
    public static final class Outcome {
        public final boolean ok;
        /** 失败 code（纯 code、无括号，例如 {@code DOWNLOAD_SHA_MISMATCH}）；成功为 {@code ""}。 */
        public final String code;
        /** 人类可读中文（含 code 前缀与绝对路径），直接进 logcat / UI 详情。 */
        public final String message;
        /** 可抄的修法，无则 {@code ""}。 */
        public final String hint;
        /** 清单选中的版本（失败时也可能有：下载器已从清单里挑出了要下的版本）。 */
        public final String version;
        public final File dir;
        public final long bytes;
        public final boolean shaVerified;
        public final boolean fromCache;
        public final List<String> warnings;
        public final String selectedSource;

        private Outcome(boolean ok, String code, String message, String hint, String version, File dir,
                        long bytes, boolean shaVerified, boolean fromCache, List<String> warnings) {
            this(ok,code,message,hint,version,dir,bytes,shaVerified,fromCache,warnings,"");
        }

        private Outcome(boolean ok,String code,String message,String hint,String version,File dir,
                        long bytes,boolean shaVerified,boolean fromCache,List<String> warnings,String selectedSource) {
            this.ok = ok;
            this.code = code == null ? "" : code;
            this.message = message == null ? "" : message;
            this.hint = hint == null ? "" : hint;
            this.version = version == null ? "" : version;
            this.dir = dir;
            this.bytes = bytes;
            this.shaVerified = shaVerified;
            this.fromCache = fromCache;
            this.selectedSource=selectedSource==null?"":selectedSource;
            this.warnings = warnings == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(warnings));
        }

        public static Outcome success(String version, File dir, long bytes, boolean shaVerified,
                                      boolean fromCache, List<String> warnings) {
            return new Outcome(true, "", "", "", version, dir, bytes, shaVerified, fromCache, warnings);
        }

        public static Outcome failure(String code, String message, String hint) {
            return failure(code, message, hint, "");
        }

        public static Outcome failure(String code, String message, String hint, String version) {
            return new Outcome(false, code, message, hint, version, null, 0L, false, false, null);
        }

        static Outcome of(ComponentDownloader.Result result) {
            if (result == null) {
                return failure("COMPONENT_AUTO_UNEXPECTED",
                        "下载器返回 null（没有结果对象）", "把这一行连同 logcat 的 C-COMP 行贴给开发者");
            }
            if (result.ok) {
                return new Outcome(true,"","","",result.version,result.dir,result.bytes,result.shaVerified,
                        result.fromCache,result.warnings,result.selectedSource);
            }
            String code = result.error == null || result.error.trim().isEmpty()
                    ? "COMPONENT_AUTO_UNEXPECTED" : result.error.trim();
            return new Outcome(false,code,result.message,result.hint,result.version,null,result.bytes,result.shaVerified,
                    false,result.warnings,result.selectedSource);
        }
    }

    // ------------------------------------------------------------------ 状态快照（对外）

    /** 一个组件的自动下载状态快照（{@link #status} 的返回值；构建后只读）。 */
    public static final class Status {
        public String id = "";
        /** {@link #STATE_IDLE} / {@link #STATE_DOWNLOADING} / {@link #STATE_INSTALLING} / {@link #STATE_READY} / {@link #STATE_FAILED}。 */
        public String state = STATE_IDLE;
        /** {@link #STAGE_CATALOG} / {@link #STAGE_DOWNLOAD} / {@link #STAGE_INSTALL} / {@code ""}。 */
        public String stage = "";
        /** 磁盘上 active 的版本（未装为 {@code ""}）。 */
        public String version = "";
        /** 已装版本目录绝对路径（未装为 {@code ""}）。 */
        public String dir = "";
        /** 当前宿主有可用的 active 版本，包含按需资源的版本锁检查。 */
        public boolean installed = false;
        public long progressBytes = 0L;
        /** 期望总字节；{@code <= 0} = 未知（UI 用不确定进度条）。 */
        public long totalBytes = 0L;
        /** 0..100；{@code totalBytes <= 0} 时为 -1（**不要显示成 0%**）。 */
        public int percent = -1;
        /** 本次下载实际收的字节（下载器给的；缓存命中为 0）。 */
        public long bytes = 0L;
        /** 本次下载的 zip 是否过了整包 sha256（缓存命中为 false —— 不能拿它当「可用」判据）。 */
        public boolean shaVerified = false;
        /** 本机已有同版本、没联网（下载器给的）。 */
        public boolean fromCache = false;
        /** 最近一次失败的 code（纯 code，UI 显示成 {@code [CODE]}）；没失败过为 {@code ""}。 */
        public String code = "";
        /** 最近一次失败的原因（人类可读，含路径）；没失败过为 {@code ""}。 */
        public String error = "";
        /** 可抄的修法，无则 {@code ""}。 */
        public String hint = "";
        /** 重试是否有意义（瞬态失败 = true；终态失败 = false）。 */
        public boolean retriable = true;
        /** 连续失败次数（成功/复位后归零）。 */
        public int failures = 0;
        /** 本次/最近一次触发的来源（{@link #TRIGGER_OCR_FIRST_USE} 等）。 */
        public String trigger = "";
        /** 距下次允许重试的毫秒数；0 = 现在就可以（**由宿主算好，UI 不用对表**）。 */
        public long retryInMs = 0L;
        /** 下次允许重试的绝对时间（毫秒戳）；0 = 无。 */
        public long nextRetryAt = 0L;
        /** 状态最后变化时间（毫秒戳）；0 = 从未触发。 */
        public long updatedAt = 0L;
        /** 下载器给的临时文件路径（有才给；只是诊断信息，本类不自己拼路径）。 */
        public String partial = "";
        /** 下载器给的非致命提示（例如「清单没声明逐文件 SHA-256」）。 */
        public List<String> warnings = Collections.emptyList();
        /** 拉清单用的地址（诊断用：同一行日志里有它就不会误判「网络没问题」）。 */
        public String catalogUrl = "";
        public List<String> catalogUrls=Collections.emptyList();
        public String selectedSource="";
        public long ownerPid = 0L;

        public boolean isBusy() {
            return STATE_DOWNLOADING.equals(state) || STATE_INSTALLING.equals(state);
        }

        public JSONObject toJson() {
            JSONObject json = new JSONObject();
            try {
                json.put("id", id);
                json.put("state", state);
                json.put("stage", stage);
                json.put("version", version);
                json.put("dir", dir);
                json.put("installed", installed);
                json.put("progressBytes", progressBytes);
                json.put("totalBytes", totalBytes);
                json.put("percent", percent);
                json.put("bytes", bytes);
                json.put("shaVerified", shaVerified);
                json.put("fromCache", fromCache);
                json.put("code", code);
                json.put("error", error);
                json.put("hint", hint);
                json.put("retriable", retriable);
                json.put("failures", failures);
                json.put("trigger", trigger);
                json.put("retryInMs", retryInMs);
                json.put("nextRetryAt", nextRetryAt);
                json.put("updatedAt", updatedAt);
                json.put("partial", partial);
                json.put("warnings", new JSONArray(warnings));
                json.put("catalogUrl", catalogUrl);
                json.put("catalogUrls",new JSONArray(catalogUrls));
                json.put("selectedSource",selectedSource);
                json.put("ownerPid", ownerPid);
            } catch (JSONException error) {
                // org.json 的 put(String, Object) 只在 key 为 null 时抛；这里 key 全是字面量 ⇒ 实际不可达。
                // 仍不抛（本类约定）：退化成最小 JSON。
                return minimalJson();
            }
            return json;
        }

        private JSONObject minimalJson() {
            JSONObject json = new JSONObject();
            try {
                json.put("id", id);
                json.put("state", state);
                json.put("error", "status.toJson failed");
            } catch (JSONException ignored) {
                // 同上：字面量 key，不可达
            }
            return json;
        }

        /** 一行日志（logcat 可 grep）。 */
        public String summary() {
            StringBuilder text = new StringBuilder(96);
            text.append("id=").append(id).append(" state=").append(state);
            if (!stage.isEmpty()) {
                text.append(" stage=").append(stage);
            }
            if (installed) {
                text.append(" installed=").append(version);
            }
            if (progressBytes > 0L || totalBytes > 0L) {
                text.append(" progress=").append(progressBytes).append('/').append(totalBytes);
                if (percent >= 0) {
                    text.append('(').append(percent).append("%)");
                }
            }
            if (!code.isEmpty()) {
                text.append(" code=").append(code);
            }
            if (retryInMs > 0L) {
                text.append(" retryInMs=").append(retryInMs);
            }
            return text.toString();
        }
    }

    // ------------------------------------------------------------------ 内部状态

    /** 内存里「这一次尝试」的状态（不进 Status；Status 是它的只读快照 + 读盘真相）。 */
    private static final class Session {
        final String id;
        String state = STATE_IDLE;
        String stage = "";
        long progressBytes = 0L;
        long totalBytes = 0L;
        String code = "";
        String error = "";
        String hint = "";
        int failures = 0;
        String trigger = "";
        long updatedAt = 0L;
        long nextRetryAt = 0L;
        String version = "";
        String dir = "";
        long bytes = 0L;
        boolean shaVerified = false;
        boolean fromCache = false;
        String partial = "";
        List<String> warnings = Collections.emptyList();
        File root;
        ComponentProvisionState.Lease lease;
        long lastPersistAt;
        long ownerPid;
        String catalogUrl = "";
        String selectedSource="";
        String previousCatalogUrl = "";
        boolean repair;

        Session(String id) {
            this.id = id;
        }
    }

    private static final Map<String, Session> SESSIONS = new ConcurrentHashMap<String, Session>();

    private static volatile String sCatalogUrl = DEFAULT_CATALOG_URL;
    private static volatile String sManualCatalogUrl = DEFAULT_CATALOG_URL;
    private static volatile CatalogUrlResolver sCatalogUrlResolver;
    private static volatile String sResolverWarning="";
    private static volatile Attempt sAttemptOverride;
    /** 最近一次用过的组件根目录（只为问下载器「临时文件在哪」，不持有 Context）。 */
    private static volatile File sLastRoot;

    private ComponentAutoProvisioner() { }

    // ------------------------------------------------------------------ 对外入口

    /**
     * 请求「确保组件装好」——<b>立刻返回</b>，下载在后台 daemon 线程里做，<b>永不抛</b>。
     *
     * <p>调用点（task-156 只在 {@code $ocr} 路径上接，见 {@link ComponentOcrBridge}）：
     * 组件未装时调一次，异步下载不阻塞调用方；调用方可提示能力缺失或稍后重试。
     *
     * <p>什么时候「什么都不做」（都会留一行 logcat，不静默）：
     * <ul>
     *   <li>组件已经 active 可用 ⇒ 状态置 {@link #STATE_READY}（读盘真相），不起线程；
     *       用户显式 {@link #TRIGGER_UI_RETRY} 或完整性修复除外；</li>
     *   <li>同 id 已有任务在跑（{@code downloading}/{@code installing}）⇒ 忽略第二次触发；</li>
     *   <li>上一次失败还在 {@link #BACKOFF_MS} 窗口内 ⇒ 忽略（{@link Status#retryInMs} 告诉 UI 还要等多久）。</li>
     * </ul>
     *
     * @param host    任意 Context（本类只用 {@code getApplicationContext()} 与 {@code filesDir}）
     * @param id      组件 id（{@code ocr} / {@code apkbuilder} …）
     * @param trigger 触发来源；{@link #TRIGGER_UI_RETRY} 允许已安装组件重新检查清单，其余普通使用保留快路
     */
    public static void ensureAsync(Context host, String id, String trigger) {
        ensureAsync(host, id, trigger, false);
    }

    /** A load failure may need integrity repair even while a syntactically valid active marker exists. */
    public static void ensureRepairAsync(Context host, String id, String trigger) {
        ensureAsync(host, id, trigger, true);
    }

    private static void ensureAsync(Context host, String id, String trigger, boolean repair) {
        ComponentProvisionState.Lease lease = null;
        try {
            String key = id == null ? "" : id.trim();
            if (host == null || key.isEmpty()) {
                ComponentLog.w(TAG, "ensureAsync 参数不全（host=" + (host == null ? "null" : "ok")
                        + " id=" + key + "）⇒ 不做任何事");
                return;
            }
            if (!ComponentMetadata.isSafeName(key)) {
                ComponentLog.w(TAG, "ensureAsync 拒绝不安全的组件 id（只允许 [A-Za-z0-9._-]、不许含 ..）：" + key);
                return;
            }
            String resolvedCatalog=resolveCatalogUrl(host);
            Context app = applicationOf(host);
            File root = ComponentRegistry.root(app);
            String source = trigger == null || trigger.trim().isEmpty() ? TRIGGER_MANUAL : trigger.trim();
            Session session = sessionOf(key);
            long now = System.currentTimeMillis();
            lease = ComponentProvisionState.tryAcquire(root, key);
            if (lease == null) return;
            synchronized (session) {
                restore(session, ComponentProvisionState.read(root, key));
                session.root = root;
                session.lease = lease;
                session.ownerPid = currentPid();
                session.catalogUrl = resolvedCatalog;
                ComponentDescriptor active = activeOrNull(app, key);
                if (active == null && STATE_READY.equals(session.state)) {
                    // A previous host's template must not lend its SHA/source to the next download.
                    session.version = session.dir = session.selectedSource = "";
                    session.bytes = session.nextRetryAt = 0L;
                    session.shaVerified = session.fromCache = false;
                }
                boolean checkForUpdate = TRIGGER_UI_RETRY.equals(source);
                if (active != null && !repair && !checkForUpdate) {
                    if (session.code.isEmpty()) {
                        markReady(session, active, session.bytes, session.shaVerified, session.fromCache, now);
                    } else {
                        // Ordinary use confirms the old version is usable, not that its last update succeeded.
                        session.state = STATE_READY;
                        session.stage = "";
                        session.version = active.version();
                        session.dir = active.versionDir().getAbsolutePath();
                    }
                    persist(session, true);
                    ComponentLog.i(TAG, "ensureAsync 跳过：组件已可用 " + active.summary()
                            + "（触发=" + source + "）");
                    return;
                }
                boolean explicit = TRIGGER_UI_RETRY.equals(source) || TRIGGER_MANUAL.equals(source);
                boolean sourceChanged = !session.previousCatalogUrl.isEmpty()
                        && !resolvedCatalog.equals(session.previousCatalogUrl);
                if (STATE_FAILED.equals(session.state) && !explicit && !sourceChanged) {
                    return;
                }
                if (session.nextRetryAt > now && !explicit && !sourceChanged) {
                    ComponentLog.i(TAG, "ensureAsync 跳过：退避中，还需 " + (session.nextRetryAt - now)
                            + "ms 才允许重试（code=" + session.code + " id=" + key + "）");
                    return;
                }
                session.state = STATE_DOWNLOADING;
                session.stage = STAGE_CATALOG;
                session.progressBytes = 0L;
                session.totalBytes = 0L;
                session.code = "";
                session.error = "";
                session.hint = "";
                session.trigger = source;
                session.updatedAt = now;
                session.nextRetryAt = 0L;
                session.warnings = Collections.emptyList();
                session.partial = "";
                session.repair = repair;
                persist(session, true);
            }
            rememberRoot(app);
            startWorker(app, key, session);
            lease = null; // Worker owns it until the final snapshot has been committed.
        } catch (Throwable error) {
            // 调度失败不抛出、不阻塞；调用方可提示当前能力缺失或稍后重试。
            ComponentLog.w(TAG, "ensureAsync 失败（已记录，不中断调用方）：" + error, error);
        } finally {
            if (lease != null) lease.close();
        }
    }

    /** 一个组件的当前状态（<b>只读、绝不抛</b>；「装好了没」永远以磁盘为准）。 */
    public static Status status(Context host, String id) {
        String resolvedCatalog=resolveCatalogUrl(host);
        String key = id == null ? "" : id.trim();
        Status status = new Status();
        status.id = key;
        status.catalogUrl = resolvedCatalog;
        status.catalogUrls=ComponentDownloader.catalogUrls(resolvedCatalog);
        if (!ComponentMetadata.isSafeName(key)) {
            appendResolverWarning(status);
            return status;
        }
        try {
            File root = host == null ? sLastRoot : ComponentRegistry.root(host);
            JSONObject saved = ComponentProvisionState.read(root, key);
            if (saved != null) status = statusFromJson(saved, key);
            ComponentDescriptor active = host == null ? null : activeOrNull(host, key);
            boolean live = ComponentProvisionState.isBusy(root, key);
            if (status.isBusy() && !live) {
                status.state = STATE_IDLE;
                status.stage = "";
                status.code = "COMPONENT_AUTO_INTERRUPTED";
                status.error = "下载进程已结束，下次使用时重试";
                status.nextRetryAt = 0L;
                status.ownerPid = 0L;
            }
            if (active != null) {
                status.installed = true;
                status.version = active.version();
                status.dir = active.versionDir().getAbsolutePath();
                if (!status.isBusy()) {
                    status.state = STATE_READY;
                    status.stage = "";
                    status.percent = 100;
                    // ready/installed describe the usable active version. An update failure remains
                    // visible until a real successful attempt clears it; reading status never does.
                }
            } else {
                status.installed = false;
                if (STATE_READY.equals(status.state)) {
                    // A different process may have deactivated it; an old success is never truth.
                    status = new Status();
                    status.id = key;
                }
            }
            status.retryInMs = Math.max(0L, status.nextRetryAt - System.currentTimeMillis());
            status.retriable = !STATE_FAILED.equals(status.state) && isTransient(status.code);
            status.catalogUrl = resolvedCatalog;
            status.catalogUrls=ComponentDownloader.catalogUrls(resolvedCatalog);
        } catch (Throwable error) {
            status.code = "COMPONENT_AUTO_UNEXPECTED";
            status.error = String.valueOf(error);
        }
        appendResolverWarning(status);
        return status;
    }

    /** Stable discovery for UI processes, including components first used in a script process. */
    public static List<String> knownIds(Context host) {
        Set<String> ids = new LinkedHashSet<String>();
        ids.add("ocr");
        ids.add("apkbuilder");
        ids.add("apk-template");
        ids.add("yolo-sample");
        ids.add("xiangqi");
        ids.add("ffmpeg");
        ids.add("privilege-adb");
        ids.addAll(SESSIONS.keySet());
        try {
            File root = host == null ? sLastRoot : ComponentRegistry.root(host);
            File[] dirs = root == null ? null : root.listFiles();
            if (dirs != null) for (File dir : dirs) {
                if (dir.isDirectory() && !dir.getName().startsWith(".")
                        && ComponentMetadata.isSafeName(dir.getName())) ids.add(dir.getName());
            }
        } catch (Throwable ignored) { }
        List<String> result = new ArrayList<String>();
        // Old snapshots may already contain an internal directory discovered by an earlier scan.
        for (String id : ids) if (!id.startsWith(".")) result.add(id);
        Collections.sort(result);
        return result;
    }

    /** 诊断 JSON（logcat / UI / 文档同源）：{@code {catalogUrl, items:[Status…]}}（只含本进程触发过的 id）。 */
    public static String describeJson(Context host) {
        JSONObject root = new JSONObject();
        try {
            root.put("catalogUrl", sCatalogUrl);
            JSONArray items = new JSONArray();
            List<String> ids = new ArrayList<String>(SESSIONS.keySet());
            Collections.sort(ids);
            for (String id : ids) {
                items.put(status(host, id).toJson());
            }
            root.put("items", items);
            return root.toString();
        } catch (JSONException error) {
            return "{\"error\":\"describeJson failed\",\"catalogUrl\":\"" + sCatalogUrl + "\"}";
        }
    }

    /** 当前清单地址（并发安全读）。 */
    public static String catalogUrl() {
        return sCatalogUrl;
    }
    public static String catalogUrl(Context host) { return resolveCatalogUrl(host); }

    /** Both enabled sources; this configuration read never fetches a catalog. */
    public static List<String> catalogUrls() { return ComponentDownloader.catalogUrls(sCatalogUrl); }
    public static List<String> getCatalogUrls() { return catalogUrls(); }
    public static List<String> getCatalogUrls(Context host) { return ComponentDownloader.catalogUrls(resolveCatalogUrl(host)); }

    /** Register once per process; each ensure/status obtains a fresh, purely local settings value. */
    public static void setCatalogUrlResolver(CatalogUrlResolver resolver) {
        sCatalogUrlResolver=resolver;
        sResolverWarning="";
        if(resolver==null) sCatalogUrl=sManualCatalogUrl;
    }

    private static String resolveCatalogUrl(Context host) {
        CatalogUrlResolver resolver=sCatalogUrlResolver;
        if(resolver==null) return sCatalogUrl;
        try {
            String value=resolver.resolve(host);
            String selected=value==null||value.trim().isEmpty()?DEFAULT_CATALOG_URL:value.trim();
            sCatalogUrl=selected;sResolverWarning="";
            return selected;
        } catch(Exception failure) {
            String warning="读取自定义组件更新源失败，保留手动配置与默认公网源："+failure;
            if(!warning.equals(sResolverWarning)) ComponentLog.w(TAG,warning,failure);
            sResolverWarning=warning;sCatalogUrl=sManualCatalogUrl;
            return sManualCatalogUrl;
        }
    }

    private static void appendResolverWarning(Status status) {
        String warning=sResolverWarning;
        if(warning.isEmpty()||status.warnings.contains(warning)) return;
        List<String> warnings=new ArrayList<>(status.warnings);warnings.add(warning);status.warnings=warnings;
    }

    /** 设置附加自定义目录；默认公网目录始终保留。null/空串恢复仅默认目录。 */
    public static void setCatalogUrl(String url) {
        sManualCatalogUrl = url == null || url.trim().isEmpty() ? DEFAULT_CATALOG_URL : url.trim();
        sCatalogUrl=sManualCatalogUrl;
        ComponentLog.i(TAG, "catalogUrl 已设为 " + sCatalogUrl);
    }

    /**
     * 注入一次尝试的执行者（<b>只给 JVM 用例/诊断用</b>；传 null 恢复默认 = 真下载器）。
     *
     * <p>生产路径**永远不要**调它：默认实现就是唯一实现（{@link ComponentDownloader}）。
     */
    public static void setAttemptOverride(Attempt attempt) {
        sAttemptOverride = attempt;
        ComponentLog.i(TAG, attempt == null ? "attempt 恢复默认（真下载器）" : "attempt 已注入（用例/诊断）");
    }

    /** 清空内存状态（诊断/用例用；不动磁盘上的组件）。 */
    public static void reset() {
        SESSIONS.clear();
        ComponentLog.i(TAG, "内存状态已清空（磁盘组件不受影响）");
    }

    /** 第 {@code failures} 次连续失败后的退避毫秒数（{@code failures >= 1}；纯函数，两侧镜像同一张表）。 */
    public static long backoffMs(int failures) {
        if (failures < 1) {
            return 0L;
        }
        int index = Math.min(failures, BACKOFF_MS.length) - 1;
        return BACKOFF_MS[index];
    }

    /** 百分比（{@code total <= 0} ⇒ -1，**不显示成 0%**；夹在 0..100）。 */
    public static int percentOf(long progress, long total) {
        if (total <= 0L) {
            return -1;
        }
        long value = progress * 100L / total;
        if (value < 0L) {
            return 0;
        }
        if (value > 100L) {
            return 100;
        }
        return (int) value;
    }

    /**
     * 这个 code 是不是「下一次可能行」（瞬态 ⇒ {@link #STATE_IDLE} + 退避 + 允许重试）。
     *
     * <p><b>口径唯一来源是 {@link ComponentDownloader#isTransient}</b>（下载器按每条失败的真实语义逐条定义：
     * 网络族/锁族/清单拉取 = 瞬态；4xx（含 404，code 是 {@code DOWNLOAD_HTTP_REJECTED}）/
     * 大小或 sha 不符 / 安装族 = 终态）。本类只额外判自己产生的两个 code（见
     * {@link #OWN_TRANSIENT_CODES} / {@link #OWN_PERMANENT_CODES}），**不复制第二张表**（复制就会漂移：
     * 下载器改了分类而这里没改，UI 会把「可重试」画成红字终态，或反过来让用户对着不可恢复的错误连点）。
     *
     * <p>空 code（正常不该出现）按瞬态处理：多给一次重试的成本只是几 MB 流量。
     */
    public static boolean isTransient(String code) {
        String effective = code == null ? "" : code.trim();
        if (effective.isEmpty()) {
            return true;
        }
        if (OWN_TRANSIENT_CODES.contains(effective)) {
            return true;
        }
        if (OWN_PERMANENT_CODES.contains(effective)) {
            return false;
        }
        return ComponentDownloader.isTransient(effective);
    }

    // ------------------------------------------------------------------ 后台任务

    private static void startWorker(final Context app, final String id, final Session session) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                runAttempt(app, id, session);
            }
        }, "component-provision-" + id);
        thread.setDaemon(true);
        try {
            thread.start();
        } catch (Throwable error) {
            markFailure(session, "COMPONENT_AUTO_START_FAILED",
                    "后台下载线程启动失败（" + error + "）：本次不下载，下次 $ocr 会重试", "");
            releaseLease(session);
        }
    }

    private static void runAttempt(Context host, String id, Session session) {
        long started = System.currentTimeMillis();
        String catalog = session.catalogUrl;
        ComponentLog.i(TAG, "开始自动下载 id=" + id + " trigger=" + session.trigger + " catalog=" + catalog);
        try {
            ComponentDownloader.ProgressListener listener = new ComponentDownloader.ProgressListener() {
                @Override
                public void onProgress(long bytesRead, long totalBytes) {
                    // 注意：这里必须写类名限定 —— 匿名类里裸写 onProgress(a,b) 会解析成接口方法自身
                    // （继承来的 onProgress(long,long)），不是外面的静态帮手方法（javac 会直接报错）。
                    ComponentAutoProvisioner.updateProgress(session, bytesRead, totalBytes);
                }
            };
            Attempt attempt = sAttemptOverride;
            Outcome outcome;
            if (attempt != null) {
                outcome = attempt.run(host, id, catalog, appVersionCode(host), listener);
            } else {
                outcome = Outcome.of(ComponentDownloader.downloadFromCatalog(host, catalog, id,
                        appVersionCode(host), listener, session.repair));
            }
            if (outcome == null) {
                outcome = Outcome.failure("COMPONENT_AUTO_UNEXPECTED",
                        "尝试执行者返回 null（没有结果对象）", "把这一行连同 logcat 的 C-COMP 行贴给开发者");
            }
            synchronized (session) {
                session.bytes = outcome.bytes;
                session.shaVerified = outcome.shaVerified;
                session.fromCache = outcome.fromCache;
                session.warnings = outcome.warnings;
                if(!outcome.selectedSource.isEmpty()||!outcome.version.equals(session.version)) {
                    session.selectedSource=outcome.selectedSource;
                }
                if (!outcome.version.isEmpty()) {
                    session.version = outcome.version;
                }
                if (outcome.ok) {
                    session.stage = STAGE_INSTALL;
                    session.state = STATE_INSTALLING;
                    session.updatedAt = System.currentTimeMillis();
                    persist(session, true);
                }
            }
            if (!outcome.ok) {
                markFailure(session, outcome.code, outcome.message, outcome.hint);
                return;
            }
            // 「装好了没」只认磁盘真相：下载器说成功不等于组件真的可用（包缺 dex/库、active 没切过去都会到这里）。
            ComponentDescriptor descriptor = activeOrNull(host, id);
            if (descriptor == null || (!outcome.version.isEmpty() && !outcome.version.equals(descriptor.version()))) {
                markFailure(session, "COMPONENT_NOT_ACTIVE_AFTER_INSTALL",
                        "下载器返回成功，但目标组件版本没有出现在 active（" + id + "，目标=" + outcome.version
                                + "，实际=" + (descriptor == null ? "未安装" : descriptor.version())
                                + "）；调用方可使用仍可用的旧版本或稍后重试",
                        "到组件页看该组件的 lastError；必要时删掉残缺目录后重试");
                return;
            }
            long elapsed = System.currentTimeMillis() - started;
            synchronized (session) {
                markReady(session, descriptor, outcome.bytes, outcome.shaVerified, outcome.fromCache,
                        System.currentTimeMillis());
            }
            ComponentLog.i(TAG, "自动下载完成 id=" + id + " version=" + descriptor.version()
                    + " dir=" + descriptor.versionDir().getAbsolutePath()
                    + " bytes=" + outcome.bytes + " shaVerified=" + outcome.shaVerified
                    + " fromCache=" + outcome.fromCache + " elapsedMs=" + elapsed
                    + " warnings=" + outcome.warnings.size());
            for (String warning : outcome.warnings) {
                ComponentLog.w(TAG, "自动下载 warning: " + warning);
            }
        } catch (Throwable error) {
            // 这一层兜底针对「注入的执行者/下载器违反永不抛约定」：本类自己也必须永不抛。
            markFailure(session, "COMPONENT_AUTO_UNEXPECTED",
                    "自动下载过程中出现未预期异常（" + error + "）：本次失败，可查看详情后重试",
                    "把这一行连同 logcat 的 C-COMP 行贴给开发者");
        } finally {
            releaseLease(session);
        }
    }

    /** 下载进度（下载线程同步回调；只改状态、不刷日志）。 */
    private static void updateProgress(Session session, long bytesRead, long totalBytes) {
        if (session == null) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (session) {
            if (totalBytes > 0L) {
                session.totalBytes = totalBytes;
            }
            if (bytesRead > session.progressBytes) {
                session.progressBytes = bytesRead;
            }
            if (session.totalBytes > 0L && session.progressBytes >= session.totalBytes) {
                // 字节收满 ⇒ 下载器已经在「校验 sha256 → 解压 → 安装」；见 STATE_INSTALLING 的「近似」说明。
                session.stage = STAGE_INSTALL;
                session.state = STATE_INSTALLING;
            } else if (STAGE_CATALOG.equals(session.stage)) {
                session.stage = STAGE_DOWNLOAD;
            }
            session.updatedAt = now;
            persist(session, false);
        }
    }

    // ------------------------------------------------------------------ 状态迁移（都在 session 锁内调）

    private static void markReady(Session session, ComponentDescriptor descriptor, long bytes,
                                  boolean shaVerified, boolean fromCache, long now) {
        session.state = STATE_READY;
        session.stage = "";
        session.version = descriptor.version();
        session.dir = descriptor.versionDir().getAbsolutePath();
        session.bytes = bytes;
        session.shaVerified = shaVerified;
        session.fromCache = fromCache;
        session.code = "";
        session.error = "";
        session.hint = "";
        session.failures = 0;
        session.nextRetryAt = 0L;
        session.updatedAt = now;
        session.progressBytes = 0L;
        session.totalBytes = 0L;
        session.partial = "";
        persist(session, true);
    }

    /** 失败迁移：瞬态 ⇒ {@link #STATE_IDLE}（退避后可重试），终态 ⇒ {@link #STATE_FAILED}。 */
    private static void markFailure(Session session, String code, String message, String hint) {
        long now = System.currentTimeMillis();
        String effective = code == null || code.trim().isEmpty() ? "COMPONENT_AUTO_UNEXPECTED" : code.trim();
        String detail = message == null ? "" : message;
        boolean transientFailure = isTransient(effective);
        long backoff;
        int failures;
        synchronized (session) {
            session.state = transientFailure ? STATE_IDLE : STATE_FAILED;
            session.stage = "";
            session.code = effective;
            session.error = detail;
            session.hint = hint == null ? "" : hint;
            session.failures = session.failures + 1;
            failures = session.failures;
            backoff = backoffMs(failures);
            session.nextRetryAt = transientFailure && backoff > 0L ? now + backoff : 0L;
            session.updatedAt = now;
            session.partial = partialPathOf(session.id, session.version);
            persist(session, true);
        }
        ComponentLog.w(TAG, "自动下载失败 id=" + session.id + " code=" + effective
                + " 类别=" + (transientFailure ? "瞬态(可重试)" : "终态(重试无意义)")
                + " 退避=" + backoff + "ms"
                + (detail.isEmpty() ? "（下载器没给原因）" : "：" + detail));
    }

    // ------------------------------------------------------------------ 小工具

    private static Status statusFromJson(JSONObject json, String id) {
        Status status = new Status();
        status.id = id;
        status.state = json.optString("state", STATE_IDLE);
        status.stage = json.optString("stage", "");
        status.version = json.optString("version", "");
        status.dir = json.optString("dir", "");
        status.progressBytes = json.optLong("progressBytes", 0L);
        status.totalBytes = json.optLong("totalBytes", 0L);
        status.percent = percentOf(status.progressBytes, status.totalBytes);
        status.bytes = json.optLong("bytes", 0L);
        status.shaVerified = json.optBoolean("shaVerified", false);
        status.fromCache = json.optBoolean("fromCache", false);
        status.code = json.optString("code", "");
        status.error = json.optString("error", "");
        status.hint = json.optString("hint", "");
        status.failures = json.optInt("failures", 0);
        status.trigger = json.optString("trigger", "");
        status.updatedAt = json.optLong("updatedAt", 0L);
        status.nextRetryAt = json.optLong("nextRetryAt", 0L);
        status.partial = json.optString("partial", "");
        status.catalogUrl = json.optString("catalogUrl", "");
        status.catalogUrls=ComponentDownloader.catalogUrls(status.catalogUrl);
        status.selectedSource=json.optString("selectedSource","");
        status.ownerPid = json.optLong("ownerPid", 0L);
        JSONArray warnings = json.optJSONArray("warnings");
        List<String> texts = new ArrayList<String>();
        if (warnings != null) for (int i = 0; i < warnings.length(); i++) texts.add(warnings.optString(i));
        status.warnings = Collections.unmodifiableList(texts);
        return status;
    }

    private static void restore(Session session, JSONObject saved) {
        if (saved == null) return;
        Status status = statusFromJson(saved, session.id);
        session.state = status.isBusy() ? STATE_IDLE : status.state;
        session.stage = "";
        session.version = status.version;
        session.dir = status.dir;
        session.code = status.code;
        session.error = status.error;
        session.hint = status.hint;
        session.failures = status.failures;
        session.trigger = status.trigger;
        session.updatedAt = status.updatedAt;
        session.nextRetryAt = status.nextRetryAt;
        session.previousCatalogUrl = status.catalogUrl;
        session.selectedSource=status.selectedSource;
        session.bytes = status.bytes;
        session.shaVerified = status.shaVerified;
        session.fromCache = status.fromCache;
        session.warnings = status.warnings;
    }

    private static void persist(Session session, boolean force) {
        synchronized (session) {
            long now = System.currentTimeMillis();
            if (session.lease == null || !session.lease.isValid()) return;
            if (!force && now - session.lastPersistAt < 500L) return;
            Status status = new Status();
            status.id = session.id;
            status.state = session.state;
            status.stage = session.stage;
            status.version = session.version;
            status.dir = session.dir;
            status.progressBytes = session.progressBytes;
            status.totalBytes = session.totalBytes;
            status.bytes = session.bytes;
            status.shaVerified = session.shaVerified;
            status.fromCache = session.fromCache;
            status.code = session.code;
            status.error = session.error;
            status.hint = session.hint;
            status.failures = session.failures;
            status.trigger = session.trigger;
            status.updatedAt = session.updatedAt;
            status.nextRetryAt = session.nextRetryAt;
            status.partial = session.partial;
            status.warnings = session.warnings;
            status.catalogUrl = session.catalogUrl;
            status.catalogUrls=ComponentDownloader.catalogUrls(session.catalogUrl);
            status.selectedSource=session.selectedSource;
            status.ownerPid = session.ownerPid;
            try {
                ComponentProvisionState.write(session.root, session.id, status.toJson(), session.lease);
                session.lastPersistAt = now;
            } catch (RuntimeException error) {
                ComponentLog.w(TAG, "持久化自动下载状态失败：" + error);
            }
        }
    }

    private static void releaseLease(Session session) {
        synchronized (session) {
            if (session.lease != null) session.lease.close();
            session.lease = null;
        }
    }

    /** Called after removing active. Other processes also normalize a stale ready snapshot to idle. */
    public static void onDeactivated(Context host, String id) {
        SESSIONS.remove(id);
        File root = ComponentRegistry.root(host);
        ComponentProvisionState.Lease lease = ComponentProvisionState.tryAcquire(root, id);
        if (lease == null) return;
        try {
            Status idle = new Status();
            idle.id = id;
            idle.updatedAt = System.currentTimeMillis();
            ComponentProvisionState.write(root, id, idle.toJson(), lease);
        } finally {
            lease.close();
        }
    }

    private static long currentPid() {
        try { return android.os.Process.myPid(); }
        catch (Throwable ignored) { return 0L; }
    }

    private static Context applicationOf(Context host) {
        Context app = host.getApplicationContext();
        return app == null ? host : app;
    }

    private static Session sessionOf(String id) {
        Session session = SESSIONS.get(id);
        if (session != null) {
            return session;
        }
        Session created = new Session(id);
        Session existing = SESSIONS.putIfAbsent(id, created);
        return existing == null ? created : existing;
    }

    /** 「装好了没」的唯一入口（读盘；任何异常都当没装，绝不抛）。 */
    private static ComponentDescriptor activeOrNull(Context host, String id) {
        try {
            ComponentDescriptor active = ComponentRegistry.activeOrNull(host, id);
            if (active == null || !OnDemandAssets.supported(id)) return active;
            return matchingResource(active, OnDemandAssets.pin(host, id));
        } catch (Throwable error) {
            ComponentLog.w(TAG, "读 active 失败（当作未安装，绝不抛）id=" + id + "：" + error, error);
            return null;
        }
    }

    // Same descriptor for the pre-download fast path, status and post-install check.
    // Discovery must not hash a multi-MiB resource or initiate a download.
    static ComponentDescriptor matchingResource(ComponentDescriptor active, JSONObject pin) throws java.io.IOException {
        return OnDemandAssets.resolve(active, pin, false) == null ? null : active;
    }

    /** 宿主 versionCode（{@code <= 0} = 不判 minAppVersion，由下载器解释）。 */
    private static int appVersionCode(Context host) {
        return ComponentRegistry.hostAppVersionCode(host);
    }

    private static void rememberRoot(Context host) {
        try {
            sLastRoot = ComponentRegistry.root(host);
        } catch (Throwable ignored) {
            sLastRoot = null;
        }
    }

    /** 临时文件路径（**不自己拼**：问下载器的唯一路径口径；版本未知就给不出 ⇒ 空串）。 */
    private static String partialPathOf(String id, String version) {
        File root = sLastRoot;
        if (root == null) {
            return "";
        }
        String useVersion = version == null ? "" : version.trim();
        if (useVersion.isEmpty()) {
            try {
                useVersion = ComponentStore.activeVersionOrNull(root, id);
            } catch (Throwable ignored) {
                useVersion = null;
            }
            useVersion = useVersion == null ? "" : useVersion.trim();
        }
        if (useVersion.isEmpty()) {
            // 下载器按 id+version 命名临时文件；连版本都不知道时只能不给（UI 照样有 code/error 可看）
            return "";
        }
        try {
            File partial = ComponentDownloader.partialFile(root, id, useVersion);
            return partial == null ? "" : partial.getAbsolutePath();
        } catch (Throwable error) {
            return "";
        }
    }
}
