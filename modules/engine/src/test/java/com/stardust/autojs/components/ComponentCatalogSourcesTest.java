package com.stardust.autojs.components;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

public class ComponentCatalogSourcesTest {
    private static JSONObject entry(String version,int code,int min,String abi,String sha) throws Exception {
        return new JSONObject().put("id","ocr").put("version",version).put("versionCode",code)
                .put("minAppVersion",min).put("abi",abi).put("url","ocr.zip").put("sha256",sha).put("sizeBytes",100);
    }
    private static String sha(char value) { return String.join("",Collections.nCopies(64,String.valueOf(value))); }
    private static ComponentDownloader.Catalog catalog(JSONObject... entries) throws Exception {
        JSONArray items=new JSONArray();for(JSONObject entry:entries) items.put(entry);
        return ComponentDownloader.Catalog.parse(new JSONObject().put("schema",1).put("components",items).toString());
    }

    @Test public void customAndDefaultRemainEnabledAndIdenticalSourcesAreDeduplicated() {
        assertEquals(Arrays.asList("http://custom/components.json","https://default/components.json"),
                ComponentCatalogSources.urls(" http://custom/components.json ","https://default/components.json"));
        assertEquals(Collections.singletonList("https://default/components.json"),
                ComponentCatalogSources.urls("https://default/components.json","https://default/components.json"));
    }

    @Test public void bothCatalogsStartConcurrentlyAndHighestCompatibleReleaseWins() throws Exception {
        CountDownLatch started=new CountDownLatch(2);
        ComponentDownloader.Catalog custom=catalog(entry("1.0.9",10,9999,"arm64-v8a",sha('a')),
                entry("1.0.8",9,1,"armeabi-v7a",sha('b')),entry("1.0.7",8,1,"arm64-v8a",sha('c')));
        ComponentDownloader.Catalog ordinary=catalog(entry("1.0.6",7,1,"arm64-v8a",sha('d')));
        ComponentCatalogSources.Search result=ComponentCatalogSources.query("http://custom/catalog.json","http://default/catalog.json",
                "ocr","arm64-v8a",1620,(url,connect,read) -> {
                    started.countDown();
                    try { if(!started.await(1,TimeUnit.SECONDS)) throw new IllegalStateException("catalogs were serialized"); }
                    catch(InterruptedException stop) { throw new RuntimeException(stop); }
                    return url.contains("custom")?custom:ordinary;
                });
        assertEquals(2,result.candidates.size());assertEquals("1.0.7",result.candidates.get(0).entry.version);
        assertEquals("custom",result.candidates.get(0).kind);
    }

    @Test public void slowCustomCannotBlockTheUsableDefaultBeyondTheSharedBudget() throws Exception {
        ComponentDownloader.Catalog ordinary=catalog(entry("1.0.7",8,1,"arm64-v8a",sha('a')));
        long start=System.nanoTime();
        ComponentCatalogSources.Search result=ComponentCatalogSources.query("http://slow/catalog.json","http://default/catalog.json",
                "ocr","arm64-v8a",1620,(url,connect,read) -> {
                    if(url.contains("slow")) try { Thread.sleep(5000); } catch(InterruptedException expected) { throw new RuntimeException(expected); }
                    return ordinary;
                },100);
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)<1000);
        assertEquals(1,result.candidates.size());assertEquals("default",result.candidates.get(0).kind);
        assertTrue(result.warnings.toString().contains("超时"));
    }

    @Test public void aTimedOutCatalogCannotProveTheComponentIsMissing() throws Exception {
        ComponentDownloader.Catalog ordinary=catalog(entry("1.0.7",8,1,"arm64-v8a",sha('a')));
        CountDownLatch blocked=new CountDownLatch(1);
        ComponentCatalogSources.Search result=ComponentCatalogSources.query("http://slow/catalog.json","http://default/catalog.json",
                "androidvm","arm64-v8a",1777,(url,connect,read) -> {
                    if(url.contains("slow")) try { blocked.await(); } catch(InterruptedException expected) { throw new RuntimeException(expected); }
                    return ordinary;
                },200);
        assertEquals(ComponentDownloader.CODE_CATALOG_FETCH_FAILED,result.error);
        assertTrue(ComponentDownloader.isTransient(result.error));
        assertEquals(1,result.warnings.size());
        assertTrue(result.warnings.get(0).contains("超时"));
    }

    @Test public void completedCatalogsDistinguishMissingIdFromIncompatibleReleases() throws Exception {
        ComponentDownloader.Catalog catalog=catalog(entry("1.0.7",8,1700,"arm64-v8a",sha('a')));
        ComponentCatalogSources.Fetcher fetcher=(url,connect,read) -> catalog;
        String custom="http://custom/catalog.json",ordinary="http://default/catalog.json";
        ComponentCatalogSources.Search missing=ComponentCatalogSources.query(custom,ordinary,"androidvm","arm64-v8a",1777,fetcher);
        assertEquals(ComponentDownloader.CODE_CATALOG_MISSING_COMPONENT,missing.error);
        assertFalse(ComponentDownloader.isTransient(missing.error));
        assertEquals(missing.error,ComponentCatalogSources.query(ordinary,ordinary,"androidvm","arm64-v8a",1777,fetcher).error);
        assertEquals(ComponentDownloader.CODE_CATALOG_ABI_UNAVAILABLE,
                ComponentCatalogSources.query(custom,ordinary,"ocr","x86",1777,fetcher).error);
        assertEquals(ComponentDownloader.CODE_MIN_APP_VERSION,
                ComponentCatalogSources.query(custom,ordinary,"ocr","arm64-v8a",1620,fetcher).error);
    }

    @Test public void sourceSpecificRelativeUrlsAndDigestsNeverGetCombined() throws Exception {
        ComponentDownloader.Catalog custom=catalog(entry("1.0.7",8,1,"arm64-v8a",sha('a')));
        ComponentDownloader.Catalog ordinary=catalog(entry("1.0.7",8,1,"arm64-v8a",sha('b')));
        ComponentCatalogSources.Search result=ComponentCatalogSources.query("http://custom/private/catalog.json","http://default/public/catalog.json",
                "ocr","arm64-v8a",1620,(url,connect,read) -> url.contains("custom")?custom:ordinary);
        assertEquals("http://custom/private/ocr.zip",result.candidates.get(0).attachmentUrl());
        assertEquals(sha('a'),result.candidates.get(0).entry.sha256);
        assertEquals("http://default/public/ocr.zip",result.candidates.get(1).attachmentUrl());
        assertEquals(sha('b'),result.candidates.get(1).entry.sha256);
    }

    @Test public void interruptedLookupIsCancelledRatherThanAFalseCatalogFailure() throws Exception {
        CountDownLatch entered=new CountDownLatch(1);AtomicReference<String> error=new AtomicReference<>();
        Thread caller=new Thread(() -> {
            try { ComponentCatalogSources.query("http://custom/catalog.json","http://default/catalog.json","ocr","arm64-v8a",1620,
                    (url,connect,read) -> { entered.countDown();try {Thread.sleep(5000);}catch(InterruptedException expected){throw new RuntimeException(expected);}return null; }); }
            catch(ComponentException expected) { error.set(expected.code); }
        });
        caller.start();assertTrue(entered.await(1,TimeUnit.SECONDS));caller.interrupt();caller.join(1000);
        assertFalse(caller.isAlive());assertEquals("COMPONENT_CANCELLED",error.get());
    }

    @Test public void mirrorsAreOptionalBoundedAndCannotProvideAnotherDigest() throws Exception {
        JSONObject old=entry("1.0.7",8,1,"arm64-v8a",sha('a'));
        assertTrue(catalog(old).entryOrNull("ocr").mirrors.isEmpty());
        old.put("mirrors",new JSONArray().put("ocr.zip").put(new JSONObject().put("url","untrusted.zip").put("sha256",sha('b')))
                .put("mirror-a.zip").put("mirror-b.zip").put("mirror-c.zip"));
        ComponentDownloader.Catalog.Entry result=catalog(old).entryOrNull("ocr");
        assertEquals(Arrays.asList("mirror-a.zip","mirror-b.zip"),result.mirrors);
        assertEquals(Arrays.asList("https://official/ocr.zip","https://official/mirror-a.zip","https://official/mirror-b.zip"),
                result.resolvedDownloadUrls("https://official/"));
        assertEquals(sha('a'),result.sha256);
    }

    @Test public void mutableOfficialRawGetsRequestOnlyCacheBusting() {
        String logical=ComponentDownloader.DEFAULT_CATALOG_URL;
        assertEquals("https://api.github.com/repos/Jdkshen/ai.js-pro/contents/components.json?ref=component-release&_aijs_components=123",
                ComponentDownloader.catalogRequestUrl(logical,123));
        assertEquals("https://raw.githubusercontent.com/Jdkshen/ai.js-pro/component-release/components.json",logical);
        assertEquals(logical+"?existing=1#fragment",
                ComponentDownloader.catalogRequestUrl(logical+"?existing=1#fragment",123));
        assertEquals("http://127.0.0.1/components.json",ComponentDownloader.catalogRequestUrl("http://127.0.0.1/components.json",123));
    }

    @Test public void onlyTheExactDefaultCatalogUsesTheOfficialRawContentsMediaType() {
        assertEquals("application/vnd.github.raw+json",ComponentDownloader.catalogAcceptHeader(ComponentDownloader.DEFAULT_CATALOG_URL));
        for(String custom:new String[]{"http://127.0.0.1/components.json",
                "https://raw.githubusercontent.com/other/project/main/components.json",ComponentDownloader.DEFAULT_CATALOG_URL+"?custom=1"}) {
            assertEquals(custom,ComponentDownloader.catalogRequestUrl(custom,123));
            assertEquals("application/json",ComponentDownloader.catalogAcceptHeader(custom));
        }
    }
}
