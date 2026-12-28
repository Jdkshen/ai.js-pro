package com.stardust.autojs.components;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.zip.*;
import static org.junit.Assert.*;

/** Loopback only: real HTTP, partial files, hashes and installer, without Android or public network. */
public class ComponentMultiSourceDownloadTest {
    @Rule public TemporaryFolder temporary=new TemporaryFolder();
    static final class Request { String path,range; }
    static final class Reply {
        int status=200;byte[] body;int declared;String contentRange;
        Reply(byte[] body) {this.body=body;declared=body.length;}
    }
    static final class Server implements AutoCloseable {
        final ServerSocket socket=new ServerSocket(0,20,InetAddress.getByName("127.0.0.1"));
        final ExecutorService workers=Executors.newCachedThreadPool(r -> {Thread t=new Thread(r);t.setDaemon(true);return t;});
        final AtomicReference<Function<Request,Reply>> handler=new AtomicReference<>();
        Server() throws Exception {workers.execute(() -> {while(!socket.isClosed())try {Socket client=socket.accept();workers.execute(() -> serve(client));}catch(IOException ignored){break;}});}
        String url(String path) {return "http://127.0.0.1:"+socket.getLocalPort()+path;}
        void serve(Socket client) {
            try(Socket connection=client) {
                BufferedReader input=new BufferedReader(new InputStreamReader(connection.getInputStream(),StandardCharsets.US_ASCII));
                Request request=new Request();String first=input.readLine();if(first==null)return;
                request.path=first.split(" ")[1];String line;
                while((line=input.readLine())!=null&&!line.isEmpty()) if(line.toLowerCase(Locale.ROOT).startsWith("range:"))request.range=line.substring(6).trim();
                Reply reply=handler.get().apply(request);OutputStream output=connection.getOutputStream();
                output.write(("HTTP/1.1 "+reply.status+" Result\r\nContent-Length: "+reply.declared+"\r\n"
                        +(reply.contentRange==null?"":"Content-Range: "+reply.contentRange+"\r\n")+"Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                output.write(reply.body);output.flush();
            }catch(Exception ignored){ }
        }
        @Override public void close() throws Exception {socket.close();workers.shutdownNow();}
    }
    private static String sha(byte[] bytes) throws Exception {
        StringBuilder result=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes))result.append(String.format("%02x",b&255));return result.toString();
    }
    private static byte[] component(String version,int code,int seed) throws Exception {
        return component(version,code,seed,0);
    }
    private static byte[] component(String version,int code,int seed,int minimum) throws Exception {
        return component(version, code, seed, minimum, 16384);
    }
    private static byte[] component(String version,int code,int seed,int minimum,int size) throws Exception {
        byte[] dex=new byte[size];new Random(seed).nextBytes(dex);
        JSONObject manifest=new JSONObject().put("schema",1).put("id","ocr").put("version",version).put("versionCode",code)
                .put("minAppVersion",minimum)
                .put("entry",new JSONObject().put("dex","dex/classes.dex").put("class","fixture.Registry").put("method","loadDefault"))
                .put("native",new JSONObject().put("load","none"))
                .put("files",new JSONObject().put("dex/classes.dex",sha(dex)));
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(ZipOutputStream zip=new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("component.json"));zip.write(manifest.toString().getBytes(StandardCharsets.UTF_8));zip.closeEntry();
            zip.putNextEntry(new ZipEntry("dex/classes.dex"));zip.write(dex);zip.closeEntry();
        }
        return bytes.toByteArray();
    }
    private static byte[] catalog(String version,int code,byte[] zip,String path) throws Exception {
        JSONObject entry=new JSONObject().put("id","ocr").put("version",version).put("versionCode",code).put("minAppVersion",1)
                .put("url",path).put("sha256",sha(zip)).put("sizeBytes",zip.length);
        return new JSONObject().put("schema",1).put("components",new JSONArray().put(entry)).toString().getBytes(StandardCharsets.UTF_8);
    }
    private static byte[] withMirror(byte[] catalog,String mirror) throws Exception {
        JSONObject json=new JSONObject(new String(catalog,StandardCharsets.UTF_8));
        json.getJSONArray("components").getJSONObject(0).put("mirrors",new JSONArray().put(mirror));
        return json.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static Reply rangeReply(Request request, byte[] archive) {
        if (request.range == null) return new Reply(archive);
        String[] range = request.range.substring("bytes=".length()).split("-");
        int start = Integer.parseInt(range[0]);
        int end = range.length == 1 ? archive.length - 1 : Integer.parseInt(range[1]);
        Reply part = new Reply(Arrays.copyOfRange(archive, start, end + 1));
        part.status = 206;
        part.contentRange = "bytes " + start + "-" + end + "/" + archive.length;
        return part;
    }

    @Test public void retryCountsTheFirstFailedAttemptButExcludesOldDiskCheckpoints() throws Exception {
        byte[] archive = component("7.3", 8, 4, 1, 3 * 1024 * 1024);
        String checksum = sha(archive);
        File root = temporary.newFolder("component-accounting");
        File partial = ComponentDownloader.partialFile(root, "ocr", "7.3");
        int initial = 131072;
        Files.write(partial.toPath(), Arrays.copyOf(archive, initial));
        Files.write(new File(partial.getPath() + ".identity").toPath(),
                (checksum + "|" + archive.length).getBytes(StandardCharsets.US_ASCII));
        try (Server server = new Server()) {
            Set<String> ranges = ConcurrentHashMap.newKeySet();
            server.handler.set(request -> {
                Reply part = rangeReply(request, archive);
                if (request.range != null && ranges.add(request.range)
                        && request.range.startsWith("bytes=" + initial + "-")) {
                    part.body = Arrays.copyOf(part.body, 65536);
                }
                return part;
            });
            ComponentDownloader.Request request = ComponentDownloader.Request.of(
                    "ocr", "7.3", server.url("/component.zip"), checksum, archive.length)
                    .appVersionCode(1876).maxAttempts(2);
            ComponentDownloader.Result result = ComponentDownloader.download(root, request, null);
            assertTrue(result.summary() + result.message, result.ok && result.shaVerified);
            assertTrue(result.warnings.toString(), result.warnings.toString().contains("重试"));
            assertEquals(archive.length - initial, result.bytes);
            assertTrue(ranges.toString(), ranges.stream().anyMatch(r -> r.startsWith("bytes=196608-")));
        }
    }

    @Test public void largeFileResumesAfterUserCancellationWithoutPublishingPartialBytes() throws Exception {
        byte[] archive = component("7.3", 8, 4, 1, 5 * 1024 * 1024);
        File root = temporary.newFolder("component-resume");
        try (Server server = new Server()) {
            Set<String> requests = ConcurrentHashMap.newKeySet();
            server.handler.set(request -> {
                if (request.range != null) requests.add(request.range);
                return rangeReply(request, archive);
            });
            ComponentDownloader.Request request = ComponentDownloader.Request.of(
                    "ocr", "7.3", server.url("/component.zip"), sha(archive), archive.length)
                    .appVersionCode(1876).maxAttempts(1);
            FutureTask<ComponentDownloader.Result> first = new FutureTask<>(() ->
                    ComponentDownloader.download(root, request, (n, total) -> {
                        if (n >= 1024 * 1024) Thread.currentThread().interrupt();
                    }));
            Thread worker = new Thread(first);
            worker.start();
            try {
                ComponentDownloader.Result stopped = first.get(30, TimeUnit.SECONDS);
                assertEquals(stopped.message, "COMPONENT_CANCELLED", stopped.error);
            } finally {
                worker.interrupt();
                worker.join();
            }
            assertNull(ComponentStore.activeVersionOrNull(root, "ocr"));
            long[] retained = {-1};
            ComponentDownloader.Result result = ComponentDownloader.download(root, request, (n, total) -> {
                if (retained[0] < 0) retained[0] = n;
            });
            assertTrue(result.summary() + result.message, result.ok && result.shaVerified);
            assertTrue(requests.toString(), requests.size() >= 2);
            assertTrue(retained[0] > 0);
            assertEquals(archive.length - retained[0], result.bytes);
            assertEquals("7.3", ComponentStore.activeVersionOrNull(root, "ocr"));
            ComponentIntegrity.verify(result.dir);
            assertFalse(ComponentDownloader.discardPartial(root, "ocr", "7.3"));
        }
    }

    @Test public void declaredCompatibleCatalogCannotInstallOrReactivateIncompatibleArchive() throws Exception {
        byte[] zip=component("2.0",20,8,1807);
        byte[] catalog=catalog("2.0",20,zip,"component.zip"); // claims minAppVersion=1
        File root=temporary.newFolder("minimum");
        File old=temporary.newFile("old.zip");
        Files.write(old.toPath(),component("1.0",10,4));
        ComponentInstaller.install(root,old,"ocr",false,"arm64-v8a");
        try(Server server=new Server()) {
            server.handler.set(request -> new Reply(request.path.equals("/components.json")?catalog:zip));
            String url=server.url("/components.json");
            ComponentDownloader.setDefaultCatalogUrlForTests(url);
            try {
                ComponentDownloader.Result rejected=ComponentDownloader.downloadFromCatalog(
                        root,url,"ocr","arm64-v8a",1806,null,false);
                assertFalse(rejected.summary(),rejected.ok);
                assertEquals("COMPONENT_MIN_APP_VERSION",rejected.error);
                assertTrue(rejected.hint.contains("升级"));
                assertEquals("1.0",ComponentStore.requireActive(root,"ocr").version());
                assertFalse(new File(root,"ocr/2.0").exists());
                ComponentDownloader.Result allowed=ComponentDownloader.downloadFromCatalog(
                        root,url,"ocr","arm64-v8a",1807,null,false);
                assertTrue(allowed.summary(),allowed.ok);
                ComponentInstaller.switchActive(root,"ocr","1.0",new ArrayList<>());
                ComponentDownloader.Result cached=ComponentDownloader.download(root,
                        ComponentDownloader.Request.of("ocr","2.0",server.url("/component.zip"),sha(zip),zip.length)
                                .versionCode(20).appVersionCode(1806),null);
                assertEquals("COMPONENT_MIN_APP_VERSION",cached.error);
                assertEquals("1.0",ComponentStore.requireActive(root,"ocr").version());
            } finally { ComponentDownloader.setDefaultCatalogUrlForTests(null); }
        }
    }

    @Test public void failedCustomPartialCannotPolluteDefaultWithDifferentDigest() throws Exception {
        byte[] custom=component("1.0.7",8,1),ordinary=component("1.0.7",8,2);
        byte[] customCatalog=catalog("1.0.7",8,custom,"component.zip"),defaultCatalog=catalog("1.0.7",8,ordinary,"component.zip");
        AtomicReference<String> defaultRange=new AtomicReference<>("not-requested");
        try(Server preferred=new Server();Server fallback=new Server()) {
            preferred.handler.set(request -> {
                if(request.path.equals("/components.json"))return new Reply(customCatalog);
                Reply reply=new Reply(Arrays.copyOf(custom,custom.length/2));reply.declared=custom.length;return reply;
            });
            fallback.handler.set(request -> {
                if(request.path.equals("/components.json"))return new Reply(defaultCatalog);
                defaultRange.set(request.range);return new Reply(ordinary);
            });
            ComponentDownloader.setDefaultCatalogUrlForTests(fallback.url("/components.json"));
            try {
                File root=temporary.newFolder("partial-components");
                ComponentDownloader.Result result=ComponentDownloader.downloadFromCatalog(root,preferred.url("/components.json"),"ocr","arm64-v8a",1620,null,false);
                assertTrue(result.summary()+result.warnings,result.ok);assertNull("different digest must start clean",defaultRange.get());
                assertEquals(fallback.url("/components.json"),result.selectedSource);assertEquals("1.0.7",result.version);assertEquals(8,result.versionCode);
                assertTrue(result.warnings.toString().contains("禁止拼接"));assertTrue(result.warnings.toString().contains("回退"));
                assertEquals(sha(ordinary),ComponentArchive.readText(new File(result.dir,ComponentInstaller.ARCHIVE_SHA_MARKER)).trim());
                ComponentIntegrity.verify(result.dir);
            }finally{ComponentDownloader.setDefaultCatalogUrlForTests(null);}
        }
    }

    @Test public void anUnavailableNewerAttachmentFallsBackWithTheActualCompatibleVersion() throws Exception {
        byte[] newer=component("1.0.9",10,3),ordinary=component("1.0.7",8,4);
        byte[] customCatalog=catalog("1.0.9",10,newer,"missing.zip"),defaultCatalog=catalog("1.0.7",8,ordinary,"component.zip");
        try(Server preferred=new Server();Server fallback=new Server()) {
            preferred.handler.set(request -> {if(request.path.equals("/components.json"))return new Reply(customCatalog);Reply reply=new Reply(new byte[0]);reply.status=404;return reply;});
            fallback.handler.set(request -> new Reply(request.path.equals("/components.json")?defaultCatalog:ordinary));
            ComponentDownloader.setDefaultCatalogUrlForTests(fallback.url("/components.json"));
            try {
                ComponentDownloader.Result result=ComponentDownloader.downloadFromCatalog(temporary.newFolder("older-fallback"),preferred.url("/components.json"),"ocr","arm64-v8a",1620,null,false);
                assertTrue(result.summary(),result.ok);assertEquals("1.0.7",result.version);assertEquals(8,result.versionCode);
                assertTrue(result.warnings.toString().contains("回退实际可用组件：1.0.7"));
                assertEquals(fallback.url("/components.json"),result.selectedSource);
            }finally{ComponentDownloader.setDefaultCatalogUrlForTests(null);}
        }
    }

    @Test public void mirrorsWithTheSameDigestReuseTheVerifiedPartialIdentity() throws Exception {
        byte[] zip=component("1.0.7",8,5),catalog=catalog("1.0.7",8,zip,"component.zip");
        AtomicReference<String> range=new AtomicReference<>();
        try(Server preferred=new Server();Server fallback=new Server()) {
            preferred.handler.set(request -> {if(request.path.equals("/components.json"))return new Reply(catalog);
                Reply reply=new Reply(Arrays.copyOf(zip,zip.length/2));reply.declared=zip.length;return reply;});
            fallback.handler.set(request -> {if(request.path.equals("/components.json"))return new Reply(catalog);
                range.set(request.range);int offset=Integer.parseInt(request.range.substring(6,request.range.length()-1));
                Reply reply=new Reply(Arrays.copyOfRange(zip,offset,zip.length));reply.status=206;
                reply.contentRange="bytes "+offset+"-"+(zip.length-1)+"/"+zip.length;return reply;});
            ComponentDownloader.setDefaultCatalogUrlForTests(fallback.url("/components.json"));
            try {
                ComponentDownloader.Result result=ComponentDownloader.downloadFromCatalog(temporary.newFolder("shared-partial"),preferred.url("/components.json"),"ocr","arm64-v8a",1620,null,false);
                assertTrue(result.summary()+result.warnings,result.ok);assertEquals("bytes="+(zip.length/2)+"-",range.get());
                assertEquals(zip.length-zip.length/2,result.bytes);assertEquals(fallback.url("/components.json"),result.selectedSource);
            }finally{ComponentDownloader.setDefaultCatalogUrlForTests(null);}
        }
    }

    @Test public void invalidPrimaryBytesAreDiscardedBeforeTryingSameDigestMirror() throws Exception {
        byte[] zip=component("1.0.7",8,6), metadata=withMirror(catalog("1.0.7",8,zip,"proxy.zip"),"mirror.zip");
        AtomicReference<String> range=new AtomicReference<>("not called");
        try(Server official=new Server()) {
            official.handler.set(request -> {
                if(request.path.equals("/components.json"))return new Reply(metadata);
                if(request.path.equals("/mirror.zip")){range.set(request.range);return new Reply(zip);}
                return new Reply(new byte[zip.length]);
            });
            ComponentDownloader.setDefaultCatalogUrlForTests(official.url("/components.json"));
            try {
                ComponentDownloader.Result result=ComponentDownloader.downloadFromCatalog(temporary.newFolder("bad-primary"),null,"ocr","arm64-v8a",1620,null,false);
                assertTrue(result.summary()+result.warnings,result.ok);
                assertNull(range.get());
                assertTrue(result.warnings.toString().contains(ComponentDownloader.CODE_SHA_MISMATCH));
                ComponentIntegrity.verify(result.dir);
            }finally{ComponentDownloader.setDefaultCatalogUrlForTests(null);}
        }
    }

    @Test public void switchOnlyOnTransportOrUnverifiedBytes() {
        for (String code : Arrays.asList(ComponentDownloader.CODE_SIZE_MISMATCH, ComponentDownloader.CODE_SHA_MISMATCH,
                ComponentDownloader.CODE_HTTP_REJECTED,ComponentDownloader.CODE_HTTP_FAILED,ComponentDownloader.CODE_NETWORK_FAILED))
            assertTrue(code,ComponentDownloader.canSwitchRoute(code));
        for (String code : Arrays.asList("COMPONENT_CANCELLED","SIGNATURE_INVALID",ComponentDownloader.CODE_BUSY,
                ComponentDownloader.CODE_DISK_FULL,ComponentDownloader.CODE_LOCK_BUSY,ComponentDownloader.CODE_INSTALL_FAILED))
            assertFalse(code,ComponentDownloader.canSwitchRoute(code));
    }

    @Test public void sustainedSlowMirrorYieldsButHealthyOrNearlyCompleteTransferStays() throws Exception {
        ComponentTransfer stream=new ComponentTransfer(0);
        long window=TimeUnit.SECONDS.toNanos(12);
        stream.progress(128*12*1024,1024*1024,window);
        stream.progress(1024,1024*1024,window+1);
        try {stream.progress(40*12*1024,1024*1024,window*2);fail("sustained low speed");}
        catch(SocketTimeoutException expected){assertTrue(expected.getMessage().contains("低速"));}
        new ComponentTransfer(0).progress(1024,2048,window);
    }

    @Test public void badPrimaryUsesItsDeclaredMirrorWithTheOriginalOfficialDigest() throws Exception {
        byte[] zip=component("1.0.7",8,6),metadata=withMirror(catalog("1.0.7",8,zip,"proxy.zip"),"mirror.zip");
        AtomicReference<String> downloaded=new AtomicReference<>();
        try(Server official=new Server()) {
            official.handler.set(request -> {
                if(request.path.equals("/components.json"))return new Reply(metadata);
                if(request.path.equals("/mirror.zip")){downloaded.set(request.path);return new Reply(zip);}
                Reply bad=new Reply(new byte[0]);bad.status=502;return bad;
            });
            ComponentDownloader.setDefaultCatalogUrlForTests(official.url("/components.json"));
            try {
                ComponentDownloader.Result result=ComponentDownloader.downloadFromCatalog(temporary.newFolder("declared-mirror"),null,"ocr","arm64-v8a",1620,null,false);
                assertTrue(result.summary()+result.warnings,result.ok);assertEquals("/mirror.zip",downloaded.get());
                assertEquals(official.url("/components.json"),result.selectedSource);assertTrue(result.warnings.toString().contains("附件镜像"));
                assertEquals(sha(zip),ComponentArchive.readText(new File(result.dir,ComponentInstaller.ARCHIVE_SHA_MARKER)).trim());
                ComponentIntegrity.verify(result.dir);
            }finally{ComponentDownloader.setDefaultCatalogUrlForTests(null);}
        }
    }

    @Test public void aMirrorWithAnotherDigestIsRejectedAndKeepsThePreviousActiveRelease() throws Exception {
        byte[] old=component("1.0.6",7,7),wanted=component("1.0.7",8,8),wrong=wanted.clone();wrong[wrong.length/2]^=1;
        byte[] metadata=withMirror(catalog("1.0.7",8,wanted,"proxy.zip"),"mirror.zip");
        File root=temporary.newFolder("reject-mirror"),archive=temporary.newFile("previous.zip");Files.write(archive.toPath(),old);
        ComponentInstaller.install(root,archive,"ocr",false,"arm64-v8a");
        try(Server official=new Server()) {
            official.handler.set(request -> new Reply(request.path.equals("/components.json")?metadata:wrong));
            ComponentDownloader.setDefaultCatalogUrlForTests(official.url("/components.json"));
            try {
                ComponentDownloader.Result result=ComponentDownloader.downloadFromCatalog(root,null,"ocr","arm64-v8a",1620,null,false);
                assertFalse(result.ok);assertEquals(ComponentDownloader.CODE_SHA_MISMATCH,result.error);
                assertEquals("1.0.6",ComponentStore.requireActive(root,"ocr").version());
                assertFalse(new File(root,"ocr/1.0.7").exists());
            }finally{ComponentDownloader.setDefaultCatalogUrlForTests(null);}
        }
    }

    @Test public void oneUnavailableCatalogAndOneMissingIdCanBeRetriedInEitherOrder() throws Exception {
        byte[] other=catalog("1.0.7",8,component("1.0.7",8,10),"ocr.zip");
        try(Server server=new Server()) {
            server.handler.set(request -> {
                if(!request.path.equals("/unavailable.json"))return new Reply(other);
                Reply unavailable=new Reply(new byte[0]);unavailable.status=503;return unavailable;
            });
            String unavailable=server.url("/unavailable.json"),available=server.url("/other.json");
            try {
                for(boolean customFailed:new boolean[]{true,false}) {
                    ComponentDownloader.setDefaultCatalogUrlForTests(customFailed?available:unavailable);
                    ComponentDownloader.Result result=ComponentDownloader.downloadFromCatalog(temporary.newFolder(),
                            customFailed?unavailable:available,"androidvm","arm64-v8a",1777,null,false);
                    assertFalse(result.ok);
                    assertEquals(ComponentDownloader.CODE_CATALOG_FETCH_FAILED,result.error);
                    assertTrue(ComponentAutoProvisioner.isTransient(result.error));
                    assertTrue(result.message.contains("androidvm"));
                    assertTrue(result.message.contains("未能读取"));
                    assertTrue(result.hint.contains("下载源地址"));
                    assertTrue(result.hint.contains("重试"));
                    assertTrue(result.warnings.toString().contains(unavailable));
                }
                server.handler.set(request -> new Reply(other));
                ComponentDownloader.setDefaultCatalogUrlForTests(available);
                ComponentDownloader.Result recovered=ComponentDownloader.downloadFromCatalog(temporary.newFolder(),
                        unavailable,"androidvm","arm64-v8a",1777,null,false);
                assertEquals(ComponentDownloader.CODE_CATALOG_MISSING_COMPONENT,recovered.error);
                assertFalse(ComponentAutoProvisioner.isTransient(recovered.error));
                assertTrue(recovered.message.contains("未找到组件 androidvm"));
                assertTrue(recovered.warnings.isEmpty());
            }finally{ComponentDownloader.setDefaultCatalogUrlForTests(null);}
        }
    }

    @Test public void aRateLimitedCatalogIsAFailureAndCannotReplaceAnInstalledComponent() throws Exception {
        byte[] previous=component("1.0.6",7,9);
        File root=temporary.newFolder("catalog-rate-limited"),archive=temporary.newFile("installed-before-limit.zip");
        Files.write(archive.toPath(),previous);ComponentInstaller.install(root,archive,"ocr",false,"arm64-v8a");
        try(Server official=new Server()) {
            official.handler.set(request -> {Reply reply=new Reply("{\"message\":\"API rate limit exceeded\"}".getBytes(StandardCharsets.UTF_8));reply.status=403;return reply;});
            ComponentDownloader.setDefaultCatalogUrlForTests(official.url("/components.json"));
            try {
                ComponentDownloader.Result result=ComponentDownloader.downloadFromCatalog(root,null,"ocr","arm64-v8a",1620,null,false);
                assertFalse(result.ok);assertEquals(ComponentDownloader.CODE_CATALOG_FETCH_FAILED,result.error);
                assertTrue(result.warnings.toString().contains("HTTP 403"));
                assertEquals("1.0.6",ComponentStore.requireActive(root,"ocr").version());
            }finally{ComponentDownloader.setDefaultCatalogUrlForTests(null);}
        }
    }
}
