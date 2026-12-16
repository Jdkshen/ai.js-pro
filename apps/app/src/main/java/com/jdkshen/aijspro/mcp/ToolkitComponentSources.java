package com.jdkshen.aijspro.mcp;

import com.stardust.autojs.runtime.tool.ToolchainStore;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.PrintStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionService;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutionException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** MCP tool repositories. This format and store are separate from script file components. */
public final class ToolkitComponentSources {
    public static final String GITHUB = "https://raw.githubusercontent.com/Jdkshen/ai.js-pro/component-release/";
    public static final String CPP_GITHUB = GITHUB;
    private static final int MAX_MANIFEST = 65536;
    private static final int QUERY_TIMEOUT_MS = 4500;
    private static final int BATCH_TIMEOUT_MS = 9000;
    private static final Pattern VERSION = Pattern.compile("^([^0-9]*)([0-9]+)(.*)$");
    private static final ExecutorService QUERIES = Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "toolkit-source-query"); t.setDaemon(true); return t;
    });
    public static final Map<String, String> ENTRIES;
    public static final Map<String, String> NAMES;
    public static final Map<String, String> DESCRIPTIONS;
    static {
        LinkedHashMap<String,String> entries = new LinkedHashMap<>();
        entries.put("jadx", "jadx.dex.jar"); entries.put("apk-resources", "bin/aapt2");
        entries.put("apktool", "apktool.dex.jar"); entries.put("radare2", "bin/radare2");
        entries.put("r2ghidra", "lib/core_ghidra.so"); entries.put("yara", "bin/aijs-yara");
        entries.put("unicorn", "bin/aijs-unicorn"); entries.put("frida", "bin/aijs-frida");
        entries.put("frida-gadget", "gadget/arm64-v8a/libfrida-gadget.so"); entries.put("cpp", "bin/clang");
        entries.put("android-jdk", "bin/java");
        entries.put("android-sdk", "platforms/android-35/android.jar");
        entries.put("android-gradle", "bin/gradle");
        ENTRIES = Collections.unmodifiableMap(entries);
        LinkedHashMap<String,String> names = new LinkedHashMap<>(), descriptions = new LinkedHashMap<>();
        names.put("jadx", "JADX"); descriptions.put("jadx", "DEX / Java 反编译，独立子进程运行");
        names.put("apk-resources", "Android 资源与 Java 编译"); descriptions.put("apk-resources", "aapt2、android.jar 与 Java 编译依赖，按需安装");
        names.put("apktool", "Apktool"); descriptions.put("apktool", "APK 资源解码与回编");
        names.put("radare2", "Radare2"); descriptions.put("radare2", "原生程序分析、反汇编与常驻分析会话");
        names.put("r2ghidra", "Ghidra 反编译扩展"); descriptions.put("r2ghidra", "Radare2 的原生代码反编译插件，需要匹配的 Radare2");
        names.put("yara", "YARA"); descriptions.put("yara", "二进制规则匹配");
        names.put("unicorn", "Unicorn"); descriptions.put("unicorn", "有界指令模拟");
        names.put("frida", "Frida Gadget 客户端"); descriptions.put("frida", "连接已运行的 Gadget 应用，支持令牌认证；无需 Root 或 Server");
        names.put("frida-gadget", "Frida Gadget"); descriptions.put("frida-gadget", "免 Root 应用插桩载荷，需集成到目标 APK");
        names.put("cpp", "C / C++ 工具链"); descriptions.put("cpp", "Clang、LLD 与 ARM64 Android 编译环境，使用终端原有仓库");
        names.put("android-jdk", "Android JDK 17"); descriptions.put("android-jdk", "在 ARM64 Android 上运行的 Java、javac 和 jlink");
        names.put("android-sdk", "Android SDK 35"); descriptions.put("android-sdk", "Android 35 平台与 Android ARM64 Build Tools 34.0.4");
        names.put("android-gradle", "Gradle 8.9"); descriptions.put("android-gradle", "官方 Gradle 8.9 发行版，供匹配的项目 Wrapper 使用");
        NAMES = Collections.unmodifiableMap(names); DESCRIPTIONS = Collections.unmodifiableMap(descriptions);
    }

    private final File cache;
    private final String customUpdateUrl;
    private final String githubBase;
    private final String cppGithubBase;
    private final String androidToolchainFeed;
    public ToolkitComponentSources(File cache, String customUpdateUrl) {
        this(cache, customUpdateUrl, GITHUB, CPP_GITHUB, "");
    }
    public ToolkitComponentSources(File cache, String customUpdateUrl, String androidToolchainFeed) {
        this(cache, customUpdateUrl, GITHUB, CPP_GITHUB, androidToolchainFeed);
    }
    /** Explicit endpoints permit deterministic local HTTP integration tests. */
    ToolkitComponentSources(File cache, String customUpdateUrl, String githubBase, String cppGithubBase) {
        this(cache, customUpdateUrl, githubBase, cppGithubBase, "");
    }
    private ToolkitComponentSources(File cache, String customUpdateUrl, String githubBase, String cppGithubBase,
                                    String androidToolchainFeed) {
        this.cache = cache; this.customUpdateUrl = customUpdateUrl == null ? "" : customUpdateUrl.trim();
        this.githubBase = githubBase; this.cppGithubBase = cppGithubBase;
        this.androidToolchainFeed = androidToolchainFeed == null ? "" : androidToolchainFeed.trim();
    }

    public JSONArray sources(String id) throws Exception {
        requireId(id);
        JSONArray result = new JSONArray();
        String file = id + "-arm64-v1.json";
        String defaultUrl = new URL(new URL(id.equals("cpp") ? cppGithubBase : githubBase), file).toString();
        String selectedCustom = "";
        if (!customUpdateUrl.isEmpty()) {
            try {
                URL base = requireHttp(new URL(customUpdateUrl));
                String custom = new URL(base, (id.equals("cpp") ? "toolchains/" : "components/") + file).toString();
                selectedCustom = custom;
                if (!custom.equals(defaultUrl)) result.put(source("custom", "自定义源", custom));
            } catch (Exception error) {
                result.put(new JSONObject().put("id", "custom").put("label", "自定义源")
                        .put("available", false).put("error", "更新源网址无效：" + error.getMessage()));
            }
        }
        if (id.startsWith("android-") && !androidToolchainFeed.isEmpty()) {
            URL feed = requireHttp(new URL(androidToolchainFeed));
            String url = new URL(feed, "components/" + file).toString();
            if (!url.equals(selectedCustom) && !url.equals(defaultUrl)) result.put(source("lan-toolchain", "局域网工具链", url));
        }
        result.put(source("github", "GitHub 公网", defaultUrl));
        return result;
    }

    /** A plain status never opens a network connection. */
    public JSONObject status(String id, JSONObject installed) throws Exception {
        JSONArray configured = sources(id);
        JSONObject cached = read(cacheFile(id));
        if (cached != null && !configured.toString().equals(cached.optString("configuration"))) cached = null;
        JSONObject result = new JSONObject().put("name", NAMES.get(id)).put("description", DESCRIPTIONS.get(id))
                .put("componentKind", "mcp-tool").put("builtin", false)
                .put("sources", configured).put("manifestUrl", defaultManifest(id))
                .put("availableVersion", JSONObject.NULL).put("downloadBytes", JSONObject.NULL)
                .put("updateAvailable", false)
                .put("checkedAt", cached == null ? JSONObject.NULL : cached.opt("checkedAt"))
                .put("sourceErrors", cached == null ? new JSONArray() : cached.optJSONArray("errors"));
        JSONArray candidates = cached == null ? new JSONArray() : cached.optJSONArray("candidates");
        if (candidates == null) candidates = new JSONArray();
        result.put("candidates", candidates);
        if (candidates.length() > 0) {
            JSONObject chosen = candidates.getJSONObject(0), manifest = chosen.getJSONObject("manifest");
            result.put("availableVersion", manifest.getString("version")).put("downloadBytes", manifest.getLong("size"))
                    .put("manifestUrl", chosen.getString("manifestUrl"));
            boolean update = installed.optBoolean("installed") &&
                    compareVersions(manifest.getString("version"), installed.optString("version")) > 0;
            result.put("needsUpdate", update).put("updateAvailable", update);
        }
        JSONObject receipt = read(new File(cache, id + ".receipt.json"));
        if (receipt != null && receipt.optString("sha256").equals(installed.optString("sha256"))
                && receipt.optString("version").equals(installed.optString("version"))) {
            result.put("downloadSource", receipt.getJSONObject("downloadSource"))
                    .put("sourceLabel", receipt.getJSONObject("downloadSource").optString("label"))
                    .put("installedManifestUrl", receipt.optString("manifestUrl"));
        } else result.put("downloadSource", JSONObject.NULL).put("sourceLabel", "");
        return result;
    }

    public String defaultManifest(String id) throws Exception {
        JSONArray all = sources(id);
        return all.getJSONObject(all.length()-1).getString("url");
    }

    /** Both configured repositories are queried concurrently, with bounded response sizes and time. */
    public JSONObject refresh(String id, String abi, int sdk) throws Exception {
        JSONArray configured = sources(id);
        List<Future<JSONObject>> futures = new ArrayList<>();
        CompletionService<JSONObject> completed = new ExecutorCompletionService<>(QUERIES);
        JSONArray errors = new JSONArray();
        QueryScope scope = new QueryScope();
        for (int i = 0; i < configured.length(); i++) {
            JSONObject origin = configured.getJSONObject(i);
            if (!origin.has("url")) { errors.put(origin); continue; }
            futures.add(completed.submit(() -> fetchCandidate(id, origin, abi, sdk, scope)));
        }
        List<JSONObject> candidates = new ArrayList<>();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(QUERY_TIMEOUT_MS);
        try {
            for (int i = 0; i < futures.size(); i++) {
                active();
                Future<JSONObject> done = completed.poll(Math.max(1, deadline-System.nanoTime()), TimeUnit.NANOSECONDS);
                if (done == null) { errors.put(new JSONObject().put("error", "部分源查询超时，其他源仍可使用")); break; }
                JSONObject value = done.get();
                if (value.has("manifest")) candidates.add(value); else errors.put(value);
            }
        } finally {
            for (Future<?> future : futures) if (!future.isDone()) future.cancel(true);
            scope.cancel();
        }
        candidates.sort((a,b) -> {
            int version = compareVersions(b.optJSONObject("manifest").optString("version"), a.optJSONObject("manifest").optString("version"));
            if (version != 0) return version;
            return Long.compare(a.optLong("queryMillis"), b.optLong("queryMillis"));
        });
        JSONObject report = new JSONObject().put("configuration", configured.toString()).put("checkedAt", System.currentTimeMillis())
                .put("candidates", new JSONArray(candidates)).put("errors", errors);
        active(); write(cacheFile(id), report);
        return report;
    }

    /** At most four component checks and six HTTP requests; one deadline covers the entire batch. */
    public JSONArray refreshBatch(Collection<String> ids, String abi, int sdk) throws Exception {
        return refreshBatch(ids, abi, sdk, BATCH_TIMEOUT_MS);
    }

    JSONArray refreshBatch(Collection<String> ids, String abi, int sdk, long timeoutMillis) throws Exception {
        List<String> ordered = new ArrayList<>(new LinkedHashSet<>(ids));
        for (String id : ordered) requireId(id);
        if (timeoutMillis < 1 || timeoutMillis > BATCH_TIMEOUT_MS) throw new IllegalArgumentException("批次超时无效");
        if (ordered.isEmpty()) return new JSONArray();
        List<Thread> batchThreads = new CopyOnWriteArrayList<>();
        ExecutorService workers = Executors.newFixedThreadPool(Math.min(4, ordered.size()), r -> {
            Thread thread = new Thread(r, "toolkit-component-check");
            thread.setDaemon(true);
            batchThreads.add(thread);
            return thread;
        });
        CompletionService<JSONObject> completed = new ExecutorCompletionService<>(workers);
        Map<String,Future<JSONObject>> pending = new LinkedHashMap<>();
        Map<String,JSONObject> results = new LinkedHashMap<>();
        boolean interrupted = false;
        long deadline = System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        try {
            for (String id : ordered) pending.put(id, completed.submit(() -> {
                try { return refresh(id,abi,sdk).put("id",id); }
                catch (InterruptedException error) { Thread.currentThread().interrupt(); throw error; }
                catch (Exception error) { return failedCheck(id,error.getClass().getSimpleName()+": "+error.getMessage()); }
            }));
            for (int i=0;i<ordered.size();i++) {
                active(); long remaining=deadline-System.nanoTime();
                if(remaining<=0)break;
                Future<JSONObject> done=completed.poll(remaining,TimeUnit.NANOSECONDS);
                if(done==null)break;
                JSONObject report=done.get(); results.put(report.getString("id"),report);
            }
            for(Map.Entry<String,Future<JSONObject>> entry:pending.entrySet()) {
                if(results.containsKey(entry.getKey()))continue;
                Future<JSONObject> future=entry.getValue();
                if(future.isDone()&&!future.isCancelled()) {
                    try { results.put(entry.getKey(),future.get()); }
                    catch(ExecutionException error) { results.put(entry.getKey(),failedCheck(entry.getKey(),String.valueOf(error.getCause()))); }
                } else results.put(entry.getKey(),failedCheck(entry.getKey(),"本轮全量检查达到9秒总时限，此组件未完成；可单独检查重试"));
            }
        } catch(InterruptedException error) {
            interrupted=true; throw new InterruptedIOException("组件批量检查已取消");
        } finally {
            // Drain the queue first. Cancelling running futures first can free
            // a worker to start another network check during cancellation.
            workers.shutdownNow();
            for (Future<?> future : pending.values()) {
                if (!future.isDone()) future.cancel(true);
            }
            // active() can throw with the interrupt flag still set. Join the
            // actual threads under one deadline, preserving any cancellation.
            if (Thread.interrupted()) interrupted = true;
            long cleanupDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
            for (Thread thread : batchThreads) {
                while (thread.isAlive()) {
                    long remaining = cleanupDeadline - System.nanoTime();
                    if (remaining <= 0) break;
                    try {
                        TimeUnit.NANOSECONDS.timedJoin(thread, remaining);
                    } catch (InterruptedException error) {
                        interrupted = true;
                    }
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
        JSONArray output=new JSONArray();
        for(String id:ordered) {
            JSONObject report=results.get(id);
            // Show failures in ordinary status after the asynchronous job completes.
            if(report.optBoolean("incomplete"))write(cacheFile(id),report);
            output.put(report);
        }
        return output;
    }

    private JSONObject failedCheck(String id,String message) throws Exception {
        return new JSONObject().put("id",id).put("configuration",sources(id).toString())
                .put("checkedAt",System.currentTimeMillis()).put("candidates",new JSONArray())
                .put("incomplete",true).put("errors",new JSONArray().put(new JSONObject().put("id",id).put("error",message)));
    }

    /** A fallback receives its own complete manifest, never another source's digest or URL. */
    public JSONObject install(String id, String explicitManifest, ToolchainStore store, String abi, int sdk,
                              PrintStream progress) throws Exception {
        requireId(id); active();
        List<JSONObject> candidates = new ArrayList<>();
        JSONObject report;
        if (explicitManifest != null && !explicitManifest.trim().isEmpty()) {
            JSONObject candidate = fetchCandidate(id, source("explicit", "指定清单", explicitManifest.trim()), abi, sdk);
            if (!candidate.has("manifest")) throw new IOException(candidate.optString("error"));
            candidates.add(candidate); report = new JSONObject().put("errors", new JSONArray());
        } else {
            report = refresh(id, abi, sdk);
            JSONArray all = report.getJSONArray("candidates");
            for (int i=0;i<all.length();i++) candidates.add(all.getJSONObject(i));
        }
        if (candidates.isEmpty()) throw new IOException("所有组件源均不可用：" + report.optJSONArray("errors"));
        JSONObject installed = store.status();
        String floor = installed.optBoolean("installed") ? installed.optString("version") : candidates.get(0).getJSONObject("manifest").getString("version");
        JSONArray failures = new JSONArray();
        Exception last = null;
        for (JSONObject candidate : candidates) {
            active();
            JSONObject manifest = candidate.getJSONObject("manifest");
            if (compareVersions(manifest.getString("version"), floor) < 0) {
                failures.put(new JSONObject().put("manifestUrl", candidate.getString("manifestUrl")).put("error", "拒绝降级到旧源版本 " + manifest.getString("version")));
                continue;
            }
            URL logicalManifest = new URL(candidate.getString("manifestUrl"));
            for (String attachment : attachmentUrls(logicalManifest, manifest)) {
              active();
              try {
                if (progress != null) progress.println("[toolkit] " + candidate.getJSONObject("downloadSource").getString("label") + " " + candidate.getString("manifestUrl") + " → " + attachment);
                // Mirrors choose a transport only. Every identity/verification field
                // and the optimistic active-version guard stay exactly the same.
                JSONObject pinned = new JSONObject(manifest.toString()).put("url", attachment);
                JSONObject result = store.install(logicalManifest, pinned, abi, sdk, progress, installed);
                JSONObject receipt = new JSONObject().put("version", result.getString("version")).put("sha256", result.getString("sha256"))
                        .put("downloadSource", candidate.getJSONObject("downloadSource")).put("manifestUrl", candidate.getString("manifestUrl"))
                        .put("attachmentUrl",attachment);
                // Installation is already committed. A receipt failure must not masquerade as a failed install.
                try { write(new File(cache, id + ".receipt.json"), receipt); }
                catch (IOException error) { result.put("sourceReceiptWarning", error.getMessage()); }
                return result.put("downloadSource", candidate.getJSONObject("downloadSource"))
                        .put("sourceLabel", candidate.getJSONObject("downloadSource").getString("label"))
                        .put("manifestUrl", candidate.getString("manifestUrl")).put("attachmentUrl",attachment).put("sourceFailures", failures);
              } catch (Exception error) {
                active(); last = error;
                if (error instanceof ToolchainStore.ActiveVersionChangedException) throw error;
                failures.put(new JSONObject().put("manifestUrl", candidate.getString("manifestUrl")).put("attachmentUrl",attachment).put("error", String.valueOf(error.getMessage())));
                if (progress != null) progress.println("[toolkit] 此附件失败，保留原组件并尝试清单内镜像或其他源：" + error.getMessage());
              }
            }
        }
        throw new IOException("组件安装未完成，原组件保持可用：" + failures, last);
    }

    private JSONObject fetchCandidate(String id, JSONObject origin, String abi, int sdk) throws Exception {
        return fetchCandidate(id,origin,abi,sdk,null);
    }
    private JSONObject fetchCandidate(String id, JSONObject origin, String abi, int sdk, QueryScope scope) throws Exception {
        long start = System.nanoTime();
        JSONObject result = new JSONObject().put("downloadSource", origin).put("manifestUrl", origin.optString("url"));
        try {
            URL url = requireHttp(new URL(origin.getString("url")));
            boolean officialDefault = "github".equals(origin.optString("id"));
            URL transport = requestUrl(url,System.currentTimeMillis(),officialDefault);
            result.put("metadataRequestUrl",transport.toString());
            JSONObject manifest = new JSONObject(new String(fetch(transport,scope,requestAccept(url,officialDefault)), StandardCharsets.UTF_8).replaceFirst("^\\uFEFF", ""));
            if (manifest.getInt("schemaVersion") != 1 || !id.equals(manifest.getString("id"))) throw new IOException("清单类型或组件ID不匹配");
            if (!abi.equals(manifest.getString("abi"))) throw new IOException("设备ABI与清单不匹配");
            if (sdk < manifest.getInt("minSdk")) throw new IOException("系统版本低于组件要求");
            if (!manifest.getString("version").matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) throw new IOException("版本格式无效");
            if (!manifest.getString("sha256").matches("[0-9a-f]{64}")) throw new IOException("清单SHA-256无效");
            if (manifest.getLong("size") < 1 || manifest.getLong("size") > 512L*1024*1024) throw new IOException("组件大小超限");
            requireHttp(new URL(url, manifest.getString("url")));
            attachmentUrls(url,manifest); // reject unbounded/invalid mirrors before advertising a candidate
            result.put("manifest", manifest).put("queryMillis", TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start));
        } catch (Exception error) { result.put("error", error.getClass().getSimpleName() + ": " + error.getMessage()); }
        return result;
    }

    private static byte[] fetch(URL initial,QueryScope scope,String accept) throws Exception {
        URL url = initial;
        for (int redirect=0;redirect<=5;redirect++) {
            active(); HttpURLConnection connection = (HttpURLConnection) requireHttp(url).openConnection();
            connection.setConnectTimeout(2500); connection.setReadTimeout(3500);
            connection.setInstanceFollowRedirects(false); connection.setUseCaches(false);
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("Accept",accept);
            if(scope!=null)scope.register(connection);
            try {
                int code = connection.getResponseCode();
                if (code>=300 && code<=399) {
                    String location = connection.getHeaderField("Location");
                    if (location==null || redirect==5) throw new IOException("清单重定向无效或过多");
                    URL next = requireHttp(new URL(url, location));
                    if ("https".equalsIgnoreCase(url.getProtocol()) && !"https".equalsIgnoreCase(next.getProtocol())) throw new IOException("拒绝HTTPS降级");
                    url=next; continue;
                }
                if (code!=200) throw new IOException("HTTP " + code);
                if (connection.getContentLengthLong()>MAX_MANIFEST) throw new IOException("清单超过64KiB");
                try (InputStream input=connection.getInputStream(); ByteArrayOutputStream output=new ByteArrayOutputStream()) {
                    byte[] bytes=new byte[4096]; int read;
                    while ((read=input.read(bytes))!=-1) { active(); if(output.size()+read>MAX_MANIFEST) throw new IOException("清单超过64KiB"); output.write(bytes,0,read); }
                    return output.toByteArray();
                }
            } finally { if(scope!=null)scope.remove(connection); connection.disconnect(); }
        }
        throw new IOException("清单重定向过多");
    }
    static URL requestUrl(URL logical,long nonce) throws Exception {
        return requestUrl(logical,nonce,true);
    }
    static URL requestUrl(URL logical,long nonce,boolean officialDefault) throws Exception {
        if(officialDefault && officialRaw(logical)) {
            String filename=logical.getPath().substring("/Jdkshen/ai.js-pro/component-release/".length());
            return new URL("https://api.github.com/repos/Jdkshen/ai.js-pro/contents/"+filename+"?ref=component-release&aijs_ts="+nonce);
        }
        return logical;
    }
    static String requestAccept(URL logical,boolean officialDefault) {
        return officialDefault && officialRaw(logical)?"application/vnd.github.raw+json":"application/json";
    }
    private static boolean officialRaw(URL url) {
        return "https".equalsIgnoreCase(url.getProtocol()) && "raw.githubusercontent.com".equalsIgnoreCase(url.getHost())
                && url.getPath().startsWith("/Jdkshen/ai.js-pro/component-release/");
    }
    private static List<String> attachmentUrls(URL logical,JSONObject manifest) throws Exception {
        LinkedHashSet<String> urls=new LinkedHashSet<>();
        urls.add(requireHttp(new URL(logical,manifest.getString("url"))).toString());
        Object raw=manifest.opt("mirrors");
        if(raw!=null && raw!=JSONObject.NULL) {
            if(!(raw instanceof JSONArray) || ((JSONArray)raw).length()>2)throw new IOException("manifest.mirrors 必须为最多2个网址的数组");
            JSONArray mirrors=(JSONArray)raw;
            for(int i=0;i<mirrors.length();i++) {
                Object value=mirrors.get(i);
                if(!(value instanceof String) || ((String)value).trim().isEmpty())throw new IOException("manifest.mirrors 仅允许网址字符串，不接受独立校验值");
                urls.add(requireHttp(new URL(logical,((String)value).trim())).toString());
            }
        }
        return new ArrayList<>(urls);
    }
    /** Cancellation disconnects blocking HTTP reads rather than waiting for socket timeouts. */
    private static final class QueryScope {
        private final List<HttpURLConnection> connections=new ArrayList<>();
        private boolean cancelled;
        synchronized void register(HttpURLConnection connection) throws InterruptedIOException {
            if(cancelled){connection.disconnect();throw new InterruptedIOException("组件源查询已取消");}
            connections.add(connection);
        }
        synchronized void remove(HttpURLConnection connection){connections.remove(connection);}
        void cancel() {
            List<HttpURLConnection> close;
            synchronized(this){cancelled=true;close=new ArrayList<>(connections);connections.clear();}
            for(HttpURLConnection connection:close)connection.disconnect();
        }
    }
    private static JSONObject source(String id,String label,String url) throws Exception {
        return new JSONObject().put("id",id).put("label",label).put("url",requireHttp(new URL(url)).toString());
    }
    private static URL requireHttp(URL url) throws IOException {
        if (!(url.getProtocol().equalsIgnoreCase("http") || url.getProtocol().equalsIgnoreCase("https"))
                || url.getHost().isEmpty() || url.getUserInfo()!=null || url.toString().length()>8192 || url.getRef()!=null)
            throw new IOException("仅允许不带凭据的HTTP(S)清单网址");
        return url;
    }
    static int compareVersions(String a,String b) {
        if (a.equals(b)) return 0;
        Matcher left=VERSION.matcher(a), right=VERSION.matcher(b);
        if (!left.matches() || !right.matches() || !left.group(1).equals(right.group(1))) return 0;
        String x=left.group(2).replaceFirst("^0+(?!$)",""), y=right.group(2).replaceFirst("^0+(?!$)","");
        int result=Integer.compare(x.length(),y.length());
        if(result==0) result=x.compareTo(y);
        if(result!=0)return result;
        // Same release family: compare remaining numeric groups (v1.10 > v1.2).
        Matcher nx=Pattern.compile("[0-9]+").matcher(left.group(3)), ny=Pattern.compile("[0-9]+").matcher(right.group(3));
        while(nx.find() && ny.find()) {
            String xx=nx.group().replaceFirst("^0+(?!$)",""), yy=ny.group().replaceFirst("^0+(?!$)","");
            int c=Integer.compare(xx.length(),yy.length()); if(c==0)c=xx.compareTo(yy); if(c!=0)return c;
        }
        return 0;
    }
    private static void active() throws InterruptedIOException { if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("组件操作已取消"); }
    private static void requireId(String id) { if(!ENTRIES.containsKey(id))throw new IllegalArgumentException("未知MCP组件："+id); }
    private File cacheFile(String id) { return new File(cache,id+".sources.json"); }
    private static JSONObject read(File file) {
        try { if(!file.isFile() || file.length()>512*1024)return null;return new JSONObject(new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8)); }
        catch(Exception ignored){return null;}
    }
    private static void write(File file,JSONObject value) throws IOException {
        Files.createDirectories(file.getParentFile().toPath());
        File temp=File.createTempFile(".source-", ".json", file.getParentFile());
        try { Files.write(temp.toPath(),value.toString().getBytes(StandardCharsets.UTF_8)); Files.move(temp.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING); }
        finally { Files.deleteIfExists(temp.toPath()); }
    }
}
