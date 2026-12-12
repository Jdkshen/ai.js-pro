package com.jdkshen.aijspro.mcp;

import com.stardust.autojs.runtime.tool.ToolchainStore;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

/** Real HTTP + real verified/atomic store. No compiler or native payload is executed. */
public class ToolkitComponentSourcesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private ServerSocket server;
    private ExecutorService handlers;
    private Thread accepting;
    private final java.util.Set<Socket> connections=ConcurrentHashMap.newKeySet();
    private String base;
    private final Map<String,byte[]> routes = new ConcurrentHashMap<>();
    private final Map<String,AtomicInteger> calls = new ConcurrentHashMap<>();
    private final Map<String,Runnable> beforeReply = new ConcurrentHashMap<>();
    private final Map<String,Integer> responseCodes = new ConcurrentHashMap<>();
    @Before public void start() throws Exception {
        server=new ServerSocket(0,32,InetAddress.getByName("127.0.0.1"));
        handlers=Executors.newFixedThreadPool(8,r->{Thread t=new Thread(r,"toolkit-source-fixture-response");t.setDaemon(true);return t;});
        accepting=new Thread(()->{
            while(!server.isClosed())try {
                Socket socket=server.accept();connections.add(socket);
                handlers.execute(()->respond(socket));
            }catch(IOException ignored){return;}
        },"toolkit-source-fixture-accept");
        accepting.setDaemon(true);accepting.start();base="http://127.0.0.1:"+server.getLocalPort();
    }
    private void respond(Socket socket) {
        try(Socket close=socket) {
            socket.setSoTimeout(3000);
            java.io.BufferedReader input=new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(),StandardCharsets.ISO_8859_1));
            String request=input.readLine();if(request==null)return;
            String header;do{header=input.readLine();}while(header!=null&&!header.isEmpty());
            String[] fields=request.split(" ");if(fields.length<2)return;
            String path=fields[1].split("\\?",2)[0];calls.computeIfAbsent(path,k->new AtomicInteger()).incrementAndGet();
            Runnable action=beforeReply.get(path);if(action!=null)action.run();
            byte[] value=routes.get(path);int status=responseCodes.getOrDefault(path,value==null?404:200);
            if(value==null)value="not found".getBytes(StandardCharsets.UTF_8);
            java.io.OutputStream output=socket.getOutputStream();
            output.write(("HTTP/1.1 "+status+(status==200?" OK":" Not Found")+"\r\nContent-Length: "+value.length+"\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            output.write(value);output.flush();
        }catch(IOException ignored){/* Cancelled clients close their connection before the delayed reply. */}
        finally{connections.remove(socket);}
    }
    @After public void stop() throws Exception {
        server.close();for(Socket socket:connections)try{socket.close();}catch(IOException ignored){}
        handlers.shutdownNow();accepting.join(500);handlers.awaitTermination(500,TimeUnit.MILLISECONDS);
    }
    private ToolkitComponentSources sources() throws Exception {
        return new ToolkitComponentSources(new File(temp.getRoot(),"cache"),base+"/custom/update.json",base+"/github/",base+"/cpp/");
    }
    private ToolchainStore store() {return new ToolchainStore(new File(temp.getRoot(),"store"),"jadx");}
    private static byte[] zip(String text) throws Exception {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(ZipOutputStream z=new ZipOutputStream(out)){z.putNextEntry(new ZipEntry("jadx.dex.jar"));z.write(text.getBytes(StandardCharsets.UTF_8));z.closeEntry();}
        return out.toByteArray();
    }
    private static String sha(byte[] bytes) throws Exception {
        StringBuilder out=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes))out.append(String.format("%02x",b&255));return out.toString();
    }
    private JSONObject manifest(String version,byte[] zip) throws Exception {
        long unpacked=0;
        try(java.util.zip.ZipInputStream input=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zip))) {
            while(input.getNextEntry()!=null) { byte[] buffer=new byte[1024];int n;while((n=input.read(buffer))!=-1)unpacked+=n; }
        }
        return new JSONObject().put("schemaVersion",1).put("id","jadx").put("version",version)
                .put("abi","arm64-v8a").put("minSdk",26).put("url","payload.zip")
                .put("sha256",sha(zip)).put("size",zip.length).put("unpackedSize",unpacked)
                .put("executables",new JSONArray().put("jadx.dex.jar")).put("source","https://upstream.example/jadx").put("license","Apache-2.0");
    }
    private JSONObject publish(String directory,String version,String text) throws Exception {
        byte[] zip=zip(text);JSONObject manifest=manifest(version,zip);
        routes.put(directory+"/jadx-arm64-v1.json",manifest.toString().getBytes(StandardCharsets.UTF_8));
        routes.put(directory+"/payload.zip",zip);return manifest;
    }
    private int count(String path){AtomicInteger n=calls.get(path);return n==null?0:n.get();}
    private static void failure(Throwing action,String expected) throws Exception {
        try{action.run();fail("expected: "+expected);}catch(Exception e){assertTrue(e.toString(),e.toString().contains(expected));}
    }
    private interface Throwing {void run() throws Exception;}

    @Test public void customAndDefaultSourcesRemainConfiguredTogether() throws Exception {
        JSONArray all=sources().sources("jadx");assertEquals(2,all.length());
        assertEquals(base+"/custom/components/jadx-arm64-v1.json",all.getJSONObject(0).getString("url"));
        assertEquals(base+"/github/jadx-arm64-v1.json",all.getJSONObject(1).getString("url"));
        assertEquals(base+"/custom/toolchains/cpp-arm64-v1.json",sources().sources("cpp").getJSONObject(0).getString("url"));
        assertEquals(base+"/cpp/cpp-arm64-v1.json",sources().defaultManifest("cpp"));
    }
    @Test public void shippedDefaultsArePublicAndDoNotEnableRootServer() throws Exception {
        ToolkitComponentSources source=new ToolkitComponentSources(new File(temp.getRoot(),"default"),"");
        assertFalse(ToolkitComponentSources.ENTRIES.containsKey("frida-server"));
        assertEquals("https://raw.githubusercontent.com/Jdkshen/ai.js-pro/component-release/frida-arm64-v1.json",source.defaultManifest("frida"));
        assertEquals("https://raw.githubusercontent.com/Jdkshen/ai.js-pro/component-release/cpp-arm64-v1.json",source.defaultManifest("cpp"));
        for (String id : new String[]{"android-jdk", "android-sdk", "android-gradle"}) {
            assertEquals(ToolkitComponentSources.GITHUB + id + "-arm64-v1.json", source.defaultManifest(id));
        }
    }
    @Test public void statusNeverContactsTheNetwork() throws Exception {
        JSONObject status=sources().status("jadx",store().status());
        assertTrue(status.isNull("availableVersion"));assertEquals(0,calls.size());
    }
    @Test public void sourcesAreQueriedConcurrently() throws Exception {
        publish("/custom/components","v1","custom");publish("/github","v1","public");
        CountDownLatch latch=new CountDownLatch(2);
        Runnable rendezvous=()->{latch.countDown();try{if(!latch.await(2,TimeUnit.SECONDS))throw new AssertionError("not parallel");}catch(InterruptedException e){Thread.currentThread().interrupt();}};
        beforeReply.put("/custom/components/jadx-arm64-v1.json",rendezvous);
        beforeReply.put("/github/jadx-arm64-v1.json",rendezvous);
        JSONObject result=sources().refresh("jadx","arm64-v8a",36);
        assertEquals(2,result.getJSONArray("candidates").length());assertEquals(0,latch.getCount());
    }
    private void publishAllWithDelay(long delay,CountDownLatch started,AtomicInteger active,AtomicInteger maximum) throws Exception {
        for(String id:ToolkitComponentSources.ENTRIES.keySet()) {
            JSONObject value=manifest("v1",zip(id)).put("id",id);
            String custom="/custom/"+(id.equals("cpp")?"toolchains/":"components/")+id+"-arm64-v1.json";
            String github=(id.equals("cpp")?"/cpp/":"/github/")+id+"-arm64-v1.json";
            for(String path:new String[]{custom,github}) {
                routes.put(path,value.toString().getBytes(StandardCharsets.UTF_8));
                beforeReply.put(path,()->{
                    started.countDown();int n=active.incrementAndGet();maximum.accumulateAndGet(n,Math::max);
                    try {Thread.sleep(delay);}catch(InterruptedException e){Thread.currentThread().interrupt();}
                    finally{active.decrementAndGet();}
                });
            }
        }
    }
    private static long batchThreads(){return Thread.getAllStackTraces().keySet().stream().filter(t->t.isAlive()&&t.getName().equals("toolkit-component-check")).count();}
    @Test public void fullCatalogUsesBoundedParallelComponentChecks() throws Exception {
        AtomicInteger active=new AtomicInteger(),maximum=new AtomicInteger();
        publishAllWithDelay(350,new CountDownLatch(1),active,maximum);
        long begin=System.nanoTime();
        JSONArray rows=sources().refreshBatch(ToolkitComponentSources.ENTRIES.keySet(),"arm64-v8a",36);
        long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-begin);
        int ids = ToolkitComponentSources.ENTRIES.size();
        assertEquals(ids,rows.length());
        for(int i=0;i<rows.length();i++)assertEquals(rows.getJSONObject(i).getString("id"),2,rows.getJSONObject(i).getJSONArray("candidates").length());
        assertTrue("parallel HTTP overlap="+maximum.get(),maximum.get()>=3);
        assertTrue("HTTP requests exceed fixed pool: "+maximum.get(),maximum.get()<=6);
        assertTrue("batch should finish well before serial queries; actual="+elapsed,elapsed<ids*350L-700);
        System.out.println("batch-check: ids="+ids+" delayPerSourceMs=350 elapsedMs="+elapsed+" maxConcurrentHttp="+maximum.get());
        assertEquals(0,batchThreads());
    }
    @Test public void batchDeadlineBoundsTheWholeCatalogAndRecordsEveryUnfinishedId() throws Exception {
        publishAllWithDelay(1200,new CountDownLatch(1),new AtomicInteger(),new AtomicInteger());
        long begin=System.nanoTime();
        JSONArray rows=sources().refreshBatch(ToolkitComponentSources.ENTRIES.keySet(),"arm64-v8a",36,150);
        long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-begin);
        int ids = ToolkitComponentSources.ENTRIES.size();
        assertTrue("one deadline for the whole catalog: "+elapsed,elapsed<1100);
        System.out.println("batch-deadline: ids="+ids+" sourceDelayMs=1200 deadlineMs=150 elapsedMs="+elapsed);
        assertEquals(ids,rows.length());
        for(int i=0;i<rows.length();i++) {
            JSONObject report=rows.getJSONObject(i);assertTrue(report.getBoolean("incomplete"));
            assertEquals(report.getString("id"),report.getJSONArray("errors").getJSONObject(0).getString("id"));
            assertEquals(0,report.getJSONArray("candidates").length());
        }
        assertEquals(0,batchThreads());
        Thread.sleep(1300); // a cancelled HTTP response must not write a late success cache
        assertTrue(sources().status("jadx",store().status()).isNull("availableVersion"));
        assertTrue(sources().status("jadx",store().status()).getJSONArray("sourceErrors").length()>0);
    }
    @Test public void cancellingBatchStopsQueuedChecksAndShutsDownItsWorkers() throws Exception {
        CountDownLatch started=new CountDownLatch(1);
        publishAllWithDelay(1000,started,new AtomicInteger(),new AtomicInteger());
        java.util.concurrent.atomic.AtomicReference<Throwable> failure=new java.util.concurrent.atomic.AtomicReference<>();
        Thread caller=new Thread(()->{try{sources().refreshBatch(ToolkitComponentSources.ENTRIES.keySet(),"arm64-v8a",36);}catch(Throwable error){failure.set(error);}});
        caller.start();assertTrue(started.await(2,TimeUnit.SECONDS));caller.interrupt();caller.join(1200);
        assertFalse(caller.isAlive());assertTrue(String.valueOf(failure.get()),failure.get() instanceof java.io.InterruptedIOException);
        assertEquals(0,batchThreads());
        Thread.sleep(100);int sent=calls.values().stream().mapToInt(AtomicInteger::get).sum();
        Thread.sleep(100);assertEquals(sent,calls.values().stream().mapToInt(AtomicInteger::get).sum());
        assertTrue("queued remaining IDs were not queried",sent<2*ToolkitComponentSources.ENTRIES.size());
    }
    @Test public void failedCustomManifestDoesNotHideThePublicSource() throws Exception {
        publish("/github","v1","public");
        JSONObject check=sources().refresh("jadx","arm64-v8a",36);
        assertEquals(1,check.getJSONArray("candidates").length());assertEquals(1,check.getJSONArray("errors").length());
        assertFalse(store().status().getBoolean("installed")); // checking does not install
        assertEquals("v1",sources().status("jadx",store().status()).getString("availableVersion"));
    }
    @Test public void damagedCustomArchiveFallsBackUsingThePublicDigest() throws Exception {
        JSONObject first=publish("/custom/components","v2","custom bytes");
        JSONObject good=publish("/github","v2","public bytes");
        // Ensure deterministic candidate order while keeping both manifests healthy.
        beforeReply.put("/github/jadx-arm64-v1.json",()->{try{Thread.sleep(60);}catch(InterruptedException e){Thread.currentThread().interrupt();}});
        routes.put("/custom/components/payload.zip",new byte[]{1,2,3});
        JSONObject installed=sources().install("jadx",null,store(),"arm64-v8a",36,null);
        assertEquals(good.getString("sha256"),installed.getString("sha256"));
        assertNotEquals(first.getString("sha256"),installed.getString("sha256"));
        assertEquals("github",installed.getJSONObject("downloadSource").getString("id"));
        assertEquals(1,installed.getJSONArray("sourceFailures").length());
    }
    @Test public void badPrimaryArchiveUsesAMirrorWithTheOriginalSnapshotDigest() throws Exception {
        JSONObject original=publish("/github","v1","official bytes");byte[] good=routes.get("/github/payload.zip");
        byte[] bad=good.clone();bad[bad.length/2]^=1;
        routes.put("/github/payload.zip",bad);routes.put("/github/mirror.zip",good);
        original.put("mirrors",new JSONArray().put("mirror.zip"));
        routes.put("/github/jadx-arm64-v1.json",original.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject installed=sources().install("jadx",null,store(),"arm64-v8a",36,null);
        assertEquals(original.getString("sha256"),installed.getString("sha256"));
        assertEquals(base+"/github/mirror.zip",installed.getString("attachmentUrl"));
        assertEquals(base+"/github/jadx-arm64-v1.json",installed.getString("manifestUrl"));
        assertEquals(1,installed.getJSONArray("sourceFailures").length());
        assertTrue(installed.getJSONArray("sourceFailures").toString().contains("SHA-256"));
        assertEquals(1,count("/github/jadx-arm64-v1.json")); // mirrors do not refetch or replace metadata
    }
    @Test public void missingPrimaryUsesTheFirstValidMirrorWithoutContactingAnExtraMirror() throws Exception {
        JSONObject original=publish("/github","v1","mirror bytes");byte[] good=routes.remove("/github/payload.zip");
        routes.put("/github/mirror.zip",good);
        original.put("mirrors",new JSONArray().put("mirror.zip").put("unused.zip"));
        routes.put("/github/jadx-arm64-v1.json",original.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject installed=sources().install("jadx",null,store(),"arm64-v8a",36,null);
        assertEquals(base+"/github/mirror.zip",installed.getString("attachmentUrl"));
        assertEquals(0,count("/github/unused.zip"));assertEquals(1,count("/github/mirror.zip"));
    }
    @Test public void mirrorCannotReplaceTheDigestEvenWhenItsByteCountMatches() throws Exception {
        JSONObject original=publish("/github","v1","good bytes");byte[] bad=routes.remove("/github/payload.zip").clone();bad[bad.length/2]^=1;
        routes.put("/github/mirror.zip",bad);original.put("mirrors",new JSONArray().put("mirror.zip"));
        routes.put("/github/jadx-arm64-v1.json",original.toString().getBytes(StandardCharsets.UTF_8));
        failure(()->sources().install("jadx",null,store(),"arm64-v8a",36,null),"SHA-256");
        assertEquals(1,count("/github/mirror.zip"));assertFalse(store().status().getBoolean("installed"));
    }
    @Test public void mirrorsAreLimitedAndCannotSupplySeparateChecksumObjects() throws Exception {
        JSONObject original=publish("/github","v1","good bytes");
        for(JSONArray invalid:new JSONArray[]{new JSONArray().put("a.zip").put("b.zip").put("c.zip"),
                new JSONArray().put(new JSONObject().put("url","mirror.zip").put("sha256","0".repeat(64)))}) {
            original.put("mirrors",invalid);routes.put("/github/jadx-arm64-v1.json",original.toString().getBytes(StandardCharsets.UTF_8));
            JSONObject result=sources().refresh("jadx","arm64-v8a",36);
            assertEquals(0,result.getJSONArray("candidates").length());assertTrue(result.getJSONArray("errors").toString().contains("mirrors"));
        }
        assertEquals(0,count("/github/mirror.zip"));assertEquals(0,count("/github/payload.zip"));
    }
    @Test public void onlyOfficialRawMetadataRequestsReceiveCacheBusting() throws Exception {
        URL raw=new URL(ToolkitComponentSources.GITHUB+"jadx-arm64-v1.json");
        URL request=ToolkitComponentSources.requestUrl(raw,12345);
        assertEquals("https://api.github.com/repos/Jdkshen/ai.js-pro/contents/jadx-arm64-v1.json?ref=component-release&aijs_ts=12345",request.toString());assertNull(raw.getQuery());
        URL custom=new URL(base+"/custom/components/jadx-arm64-v1.json?token=fixture");
        assertEquals(custom,ToolkitComponentSources.requestUrl(custom,12345));
        URL otherRepo=new URL("https://raw.githubusercontent.com/other/repo/component-release/jadx.json");
        assertEquals(otherRepo,ToolkitComponentSources.requestUrl(otherRepo,12345));
    }
    @Test public void officialApiTransportRequestsRawJsonAndNeverRewritesCustomSources() throws Exception {
        URL logical=new URL(ToolkitComponentSources.GITHUB+"cpp-arm64-v1.json");
        assertEquals("application/vnd.github.raw+json",ToolkitComponentSources.requestAccept(logical,true));
        assertEquals("application/json",ToolkitComponentSources.requestAccept(logical,false));
        assertEquals(logical,ToolkitComponentSources.requestUrl(logical,12345,false));
        URL custom=new URL(base+"/custom/components/cpp-arm64-v1.json?private=fixture");
        assertEquals(custom,ToolkitComponentSources.requestUrl(custom,12345,false));
        assertEquals("application/json",ToolkitComponentSources.requestAccept(custom,false));
        assertEquals("https://api.github.com/repos/Jdkshen/ai.js-pro/contents/cpp-arm64-v1.json?ref=component-release&aijs_ts=12345",
                ToolkitComponentSources.requestUrl(logical,12345,true).toString());
    }
    @Test public void forbiddenOrRateLimitedMetadataCannotBecomeASuccessfulCandidate() throws Exception {
        publish("/github","v1","valid JSON still must not bypass HTTP status");
        for(int code:new int[]{403,429}) {
            responseCodes.put("/github/jadx-arm64-v1.json",code);
            JSONObject check=sources().refresh("jadx","arm64-v8a",36);
            assertEquals(0,check.getJSONArray("candidates").length());
            assertTrue(check.getJSONArray("errors").toString().contains("HTTP "+code));
        }
        assertFalse(store().status().getBoolean("installed"));assertEquals(0,count("/github/payload.zip"));
    }
    @Test public void higherReleaseWinsOverAnOlderCustomManifest() throws Exception {
        publish("/custom/components","v1","old");publish("/github","v2-token","new");
        JSONObject installed=sources().install("jadx",null,store(),"arm64-v8a",36,null);
        assertEquals("v2-token",installed.getString("version"));assertEquals(0,count("/custom/components/payload.zip"));
    }
    @Test public void unavailableNewReleaseDoesNotSilentlyInstallAnOlderFallback() throws Exception {
        publish("/custom/components","v1","old");publish("/github","v2","new");routes.remove("/github/payload.zip");
        failure(()->sources().install("jadx",null,store(),"arm64-v8a",36,null),"拒绝降级");
        assertFalse(store().status().getBoolean("installed"));assertEquals(0,count("/custom/components/payload.zip"));
    }
    @Test public void oldCatalogCannotDowngradeAnActiveVersion() throws Exception {
        JSONObject old=publish("/github","v3","active");
        sources().install("jadx",base+"/github/jadx-arm64-v1.json",store(),"arm64-v8a",36,null);
        publish("/github","v1","stale");publish("/custom/components","v2","stale too");
        failure(()->sources().install("jadx",null,store(),"arm64-v8a",36,null),"拒绝降级");
        assertEquals(old.getString("sha256"),store().status().getString("sha256"));assertEquals("v3",store().status().getString("version"));
        assertFalse(sources().status("jadx",store().status()).getBoolean("updateAvailable"));
    }
    @Test public void failedUpgradeKeepsThePreviousActiveComponent() throws Exception {
        publish("/github","v1","active");sources().install("jadx",base+"/github/jadx-arm64-v1.json",store(),"arm64-v8a",36,null);
        publish("/github","v2","broken");routes.remove("/github/payload.zip");
        failure(()->sources().install("jadx",null,store(),"arm64-v8a",36,null),"原组件保持可用");
        assertEquals("v1",store().status().getString("version"));assertTrue(new File(store().activeDirectory(),"jadx.dex.jar").isFile());
    }
    @Test public void selectedManifestIsNotFetchedAgainDuringInstall() throws Exception {
        publish("/github","v1","snapshot");
        sources().install("jadx",base+"/github/jadx-arm64-v1.json",store(),"arm64-v8a",36,null);
        assertEquals(1,count("/github/jadx-arm64-v1.json"));assertEquals(1,count("/github/payload.zip"));
    }
    @Test public void explicitManifestDoesNotEnableUnrequestedFallback() throws Exception {
        publish("/github","v1","public");
        failure(()->sources().install("jadx",base+"/missing.json",store(),"arm64-v8a",36,null),"404");
        assertEquals(0,count("/github/jadx-arm64-v1.json"));
    }
    @Test public void incompatibleAbiAndSdkAreNotAdvertisedAsCandidates() throws Exception {
        publish("/github","v1","public");
        assertEquals(0,sources().refresh("jadx","x86_64",36).getJSONArray("candidates").length());
        assertEquals(0,sources().refresh("jadx","arm64-v8a",25).getJSONArray("candidates").length());
    }
    @Test public void changingTheCustomSettingInvalidatesCachedCandidates() throws Exception {
        publish("/github","v1","public");sources().refresh("jadx","arm64-v8a",36);
        ToolkitComponentSources changed=new ToolkitComponentSources(new File(temp.getRoot(),"cache"),base+"/other/update.json",base+"/github/",base+"/cpp/");
        assertTrue(changed.status("jadx",store().status()).isNull("availableVersion"));
    }
    @Test public void updateFlagRequiresANewerVersionAndAnInstalledComponent() throws Exception {
        publish("/github","v1","old"); sources().install("jadx",base+"/github/jadx-arm64-v1.json",store(),"arm64-v8a",36,null);
        publish("/github","v2","new");sources().refresh("jadx","arm64-v8a",36);
        assertTrue(sources().status("jadx",store().status()).getBoolean("updateAvailable"));
        assertFalse(sources().status("jadx",new JSONObject().put("installed",false)).getBoolean("updateAvailable"));
    }
    @Test public void receiptShowsActualDownloadSourceWithoutChangingUpstreamAttribution() throws Exception {
        publish("/github","v1","public");sources().install("jadx",base+"/github/jadx-arm64-v1.json",store(),"arm64-v8a",36,null);
        JSONObject actual=store().status();assertEquals("https://upstream.example/jadx",actual.getString("source"));
        JSONObject status=sources().status("jadx",actual);assertEquals("指定清单",status.getString("sourceLabel"));
        actual.put("sha256","0".repeat(64));assertTrue(sources().status("jadx",actual).isNull("downloadSource"));
    }
    @Test public void oversizedManifestIsBoundedWithoutBreakingTheHealthySource() throws Exception {
        routes.put("/custom/components/jadx-arm64-v1.json",new byte[65537]);publish("/github","v1","public");
        JSONObject result=sources().refresh("jadx","arm64-v8a",36);
        assertEquals(1,result.getJSONArray("candidates").length());assertTrue(result.getJSONArray("errors").toString().contains("64KiB"));
    }
    @Test public void invalidCustomUrlKeepsTheDefaultAndRejectsCredentials() throws Exception {
        ToolkitComponentSources invalid=new ToolkitComponentSources(new File(temp.getRoot(),"invalid"),"file:///tmp/update.json",base+"/github/",base+"/cpp/");
        assertEquals(2,invalid.sources("jadx").length());assertFalse(invalid.sources("jadx").getJSONObject(0).getBoolean("available"));
        failure(()->sources().install("jadx","http://user:secret@localhost/a",store(),"arm64-v8a",36,null),"不带凭据");
    }
    @Test public void snapshotApiRetainsIdDigestAndArchiveValidation() throws Exception {
        byte[] archive=zip("hello");JSONObject value=manifest("v1",archive);routes.put("/github/payload.zip",archive);
        value.put("id","unicorn");failure(()->store().install(new URL(base+"/github/manifest.json"),value,"arm64-v8a",36,null),"manifest.id");
        value.put("id","jadx").put("sha256","0".repeat(64));failure(()->store().install(new URL(base+"/github/manifest.json"),value,"arm64-v8a",36,null),"SHA-256");
        assertFalse(store().status().getBoolean("installed"));
    }
    @Test public void snapshotCannotChangeTheSelectedRelativeArchiveLocation() throws Exception {
        byte[] archive=zip("chosen");JSONObject value=manifest("v1",archive);routes.put("/custom/components/payload.zip",archive);
        JSONObject installed=store().install(new URL(base+"/custom/components/manifest.json"),value,"arm64-v8a",36,null);
        assertTrue(installed.getBoolean("installed"));assertEquals(1,count("/custom/components/payload.zip"));assertEquals(0,count("/github/payload.zip"));
    }
    private void raceGuard(JSONObject expected, JSONObject next, JSONObject concurrent) throws Exception {
        ToolchainStore shared=store();
        java.lang.reflect.Field field=ToolchainStore.class.getDeclaredField("monitor");field.setAccessible(true);
        Object monitor=field.get(shared);
        java.util.concurrent.atomic.AtomicReference<Throwable> failure=new java.util.concurrent.atomic.AtomicReference<>();
        CountDownLatch started=new CountDownLatch(1);
        Thread worker=new Thread(()->{started.countDown();try {
            shared.install(new URL(base+"/github/manifest.json"),next,"arm64-v8a",36,null,expected);
        }catch(Throwable error){failure.set(error);}});
        synchronized(monitor) {
            worker.start();assertTrue(started.await(1,TimeUnit.SECONDS));
            // The competing legacy/terminal install commits while our snapshot caller
            // is queued at the production JVM monitor, before its file lock.
            shared.install(new URL(base+"/github/manifest.json"),concurrent,"arm64-v8a",36,null);
        }
        worker.join(2000);assertFalse(worker.isAlive());
        assertTrue(String.valueOf(failure.get()),failure.get() instanceof ToolchainStore.ActiveVersionChangedException);
        assertEquals(concurrent.getString("version"),shared.status().getString("version"));
    }
    @Test public void activeGuardRejectsAConcurrentUpgradeUnderTheInstallLock() throws Exception {
        byte[] payload=zip("same bytes");routes.put("/github/payload.zip",payload);
        JSONObject v1=manifest("v1",payload),v2=manifest("v2",payload),v3=manifest("v3",payload);
        store().install(new URL(base+"/github/manifest.json"),v1,"arm64-v8a",36,null);
        // Equal ZIP digest, different version: comparing SHA alone would be insufficient.
        raceGuard(store().status(),v2,v3);
    }
    @Test public void activeGuardExpressesExpectedUninstalledDuringAnInitialInstallRace() throws Exception {
        byte[] payload=zip("initial");routes.put("/github/payload.zip",payload);
        raceGuard(new JSONObject().put("installed",false),manifest("v1",payload),manifest("v3",payload));
    }
    @Test public void oldUrlApiRetainsExplicitVersionActivationSemantics() throws Exception {
        publish("/github","v3","new");store().install(new URL(base+"/github/jadx-arm64-v1.json"),"arm64-v8a",36,null);
        publish("/github","v1","old");store().install(new URL(base+"/github/jadx-arm64-v1.json"),"arm64-v8a",36,null);
        assertEquals("v1",store().status().getString("version"));
    }
    @Test public void numericVersionsProtectV2TokenAndMultiDigitReleases() {
        assertTrue(ToolkitComponentSources.compareVersions("v2-token","v1")>0);
        assertTrue(ToolkitComponentSources.compareVersions("v10","v2-token")>0);
        assertTrue(ToolkitComponentSources.compareVersions("1.10.0","1.2.0")>0);
        assertEquals(0,ToolkitComponentSources.compareVersions("unknown","v1"));
    }
}
