package com.jdkshen.aijspro.network;

import org.junit.Test;
import io.reactivex.Observable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import static org.junit.Assert.*;

public class UpdateDownloadSourcesTest {
    @Test public void unreachableCustomApkCanFallBackToTheSamePublicArtifact() {
        List<String> attempts = new ArrayList<>();
        GitHubUpdateProxy.downloadFromSources(Arrays.asList("http://lan/app.apk", "https://public/app.apk"), url -> {
            attempts.add(url);
            return url.startsWith("http://lan/") ? Observable.error(new IOException("404")) : Observable.just("APK");
        }).test().assertValue("APK").assertComplete();
        assertEquals(2, attempts.size());
    }

    @Test public void cancellationNeverStartsAnAlternateDownload() {
        List<String> attempts = new ArrayList<>();
        GitHubUpdateProxy.downloadFromSources(Arrays.asList("http://lan/app.apk", "https://public/app.apk"), url -> {
            attempts.add(url); return Observable.error(new CancellationException("cancelled"));
        }).test().assertError(CancellationException.class);
        assertEquals(1, attempts.size());
    }

    @Test public void repeatedUrlsAreNotDownloadedTwice() {
        List<String> attempts = new ArrayList<>();
        GitHubUpdateProxy.downloadFromSources(Arrays.asList("http://lan/app.apk", "http://lan/app.apk"), url -> {
            attempts.add(url); return Observable.error(new IOException("offline"));
        }).test().assertError(IOException.class);
        assertEquals(1, attempts.size());
    }
    @Test public void directFirstAddsOnlyThePublicDownloadProxy() {
        String url = "https://github.com/Jdkshen/ai.js-pro/releases/download/dev-1874/app.apk";
        String secretQuery = url + "?token=local";
        String privateRepo = url.replace("ai.js-pro", "private");
        List<String> attempts = new ArrayList<>();
        GitHubUpdateProxy.downloadFromSources(Arrays.asList(url, GitHubUpdateProxy.PREFIX + url), route -> {
            attempts.add(route);
            return route.equals(url) ? Observable.error(new java.net.SocketTimeoutException())
                    : Observable.just("ok");
        }).test().assertResult("ok");
        assertEquals(Arrays.asList(url, GitHubUpdateProxy.PREFIX + url), attempts);
        assertEquals(Arrays.asList(secretQuery, privateRepo),
                GitHubUpdateProxy.routes(Arrays.asList(secretQuery, privateRepo)));
    }

    @Test public void onlySameDigestAssetsCanBeUsedForFailover() throws Exception {
        String hash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String json = "{'versionCode':1874,'assets':["
                + "{'name':'app.apk','url':'slow.apk','sha256':'sha256:" + hash + "'},"
                + "{'name':'app.apk','url':'another.apk','sha256':'" + hash + "'},"
                + "{'name':'app.apk','url':'different.apk','sha256':'bad'},"
                + "{'name':'app.apk','url':'missing.apk'}]}";
        assertEquals(Arrays.asList("http://lan/slow.apk", "http://lan/another.apk"),
                VersionService.fromManifest(json, "http://lan/update.json", true, new String[]{"arm64-v8a"})
                        .downloadCandidates());
    }

    @Test public void validationFailureInsideAttemptSwitchesToVerifiedMirror() {
        List<String> attempts = new ArrayList<>();
        GitHubUpdateProxy.downloadFromSources(Arrays.asList("bad", "good"), url -> {
            attempts.add(url);
            return Observable.just(url).map(value -> {
                if ("bad".equals(value)) throw new IOException("bad SHA-256");
                return value;
            });
        }).test().assertResult("good");
        assertEquals(Arrays.asList("bad", "good"), attempts);
    }
}
