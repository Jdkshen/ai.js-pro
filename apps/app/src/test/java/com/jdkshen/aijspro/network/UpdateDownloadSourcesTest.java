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
}
