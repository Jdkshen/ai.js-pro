package com.jdkshen.aijspro.network;

import java.io.IOException;
import java.net.URI;
import java.util.concurrent.CancellationException;
import java.util.LinkedHashSet;
import java.util.ArrayList;
import java.util.List;

import io.reactivex.Observable;
import io.reactivex.functions.Function;

/** Build bounded, deduplicated mirror lists for public APKs and custom sources. */
public final class GitHubUpdateProxy {
    public static final String PREFIX = "https://gh-proxy.com/";
    public static final String UPDATE_SOURCE = PREFIX
            + "https://github.com/Jdkshen/ai.js-pro/releases/latest/download/update-gh-proxy.json";

    static final String DIRECT_MANIFEST =
            "https://github.com/Jdkshen/ai.js-pro/releases/latest/download/update.json";
    private static final String OFFICIAL = "https://github.com/Jdkshen/ai.js-pro/releases/download/";

    private GitHubUpdateProxy() {
    }

    static boolean isDefaultProxySource(String url) {
        if (url == null) return false;
        int fragmentAt = url.indexOf('#');
        String resource = fragmentAt < 0 ? url : url.substring(0, fragmentAt);
        return resource.equals(UPDATE_SOURCE) || resource.startsWith(UPDATE_SOURCE + "?");
    }

    static String manifestRequestUrl(String url, long now) {
        if (url == null) return null;
        int fragmentAt = url.indexOf('#');
        String resource = fragmentAt < 0 ? url : url.substring(0, fragmentAt);
        String fragment = fragmentAt < 0 ? "" : url.substring(fragmentAt);
        if (isDefaultProxySource(resource) || DIRECT_MANIFEST.equals(resource)) {
            return resource + (resource.contains("?") ? "&" : "?")
                    + "_aijs_update=" + now + fragment;
        }
        return url;
    }

    public static String directDownloadUrl(String url) {
        if (url == null || !url.startsWith(PREFIX)) return null;
        String direct = url.substring(PREFIX.length());
        try {
            URI uri = URI.create(direct);
            if ("https".equals(uri.getScheme()) && "github.com".equals(uri.getHost())
                    && uri.getUserInfo() == null && uri.getPort() == -1
                    && uri.getPath().contains("/releases/download/")) {
                return direct;
            }
        } catch (IllegalArgumentException ignored) {
        }
        return null;
    }

    public static <T> Observable<T> downloadWithFallback(String url,
            Function<String, Observable<T>> downloader) {
        return Observable.defer(() -> downloader.apply(url)).onErrorResumeNext(error -> {
            String direct = directDownloadUrl(url);
            boolean networkFailure = error instanceof IOException
                    || error instanceof retrofit2.HttpException
                    || error instanceof com.jakewharton.retrofit2.adapter.rxjava2.HttpException;
            if (direct == null || !networkFailure || error instanceof CancellationException) {
                return Observable.error(error);
            }
            return Observable.defer(() -> downloader.apply(direct));
        });
    }

    /** Alternate sources were already bound to the same artifact SHA during the check. */
    public static <T> Observable<T> downloadFromSources(Iterable<String> urls,
            Function<String, Observable<T>> downloader) {
        return downloadNext(routes(urls), 0, downloader, null);
    }

    public static List<String> routes(Iterable<String> urls) {
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String url : urls) {
            if (url == null || url.trim().isEmpty()) continue;
            unique.add(url);
            String direct = directDownloadUrl(url);
            if (direct != null) unique.add(direct);
            // Never forward custom hosts, private query strings or credentials to the proxy.
            if (url.startsWith(OFFICIAL) && url.substring(OFFICIAL.length())
                    .matches("[A-Za-z0-9_-][A-Za-z0-9_.+-]*/[A-Za-z0-9_.+-]+[.]apk")) {
                unique.add(PREFIX + url);
            }
        }
        return new ArrayList<>(unique);
    }

    private static <T> Observable<T> downloadNext(List<String> urls, int index,
            Function<String, Observable<T>> downloader, Throwable previous) {
        if (index >= urls.size()) return Observable.error(previous == null
                ? new IOException("没有可用的更新下载地址") : previous);
        return Observable.defer(() -> downloader.apply(urls.get(index)))
                .onErrorResumeNext(error -> {
                    boolean network = error instanceof IOException || error instanceof retrofit2.HttpException
                            || error instanceof com.jakewharton.retrofit2.adapter.rxjava2.HttpException;
                    if (!network || error instanceof CancellationException) return Observable.error(error);
                    return downloadNext(urls, index + 1, downloader, error);
                });
    }
}
