package com.jdkshen.aijspro.network;

import com.jdkshen.aijspro.network.entity.VersionInfo;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;

import io.reactivex.Observable;
import io.reactivex.schedulers.Schedulers;

/** Concurrent, bounded update checks. One broken source cannot suppress another source. */
final class VersionSourceChecks {
    static final long TIMEOUT_MS = 3500;

    private VersionSourceChecks() { }

    @SafeVarargs
    static Observable<VersionInfo> combine(long timeoutMs, String[] labels,
            Observable<VersionInfo>... sources) {
        List<Observable<Outcome>> checks = new ArrayList<>();
        for (int i = 0; i < sources.length; i++) {
            final String label = labels[i];
            checks.add(sources[i].subscribeOn(Schedulers.io())
                    .timeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .map(info -> new Outcome(label, info, null))
                    .onErrorReturn(error -> new Outcome(label, null, error)));
        }
        return Observable.zip(checks, values -> select(values));
    }

    private static VersionInfo select(Object[] values) throws IOException {
        Outcome best = null;
        List<String> warnings = new ArrayList<>();
        List<String> checked = new ArrayList<>();
        IOException failure = new IOException("所有更新源均不可用");
        for (Object item : values) {
            Outcome outcome = (Outcome) item;
            checked.add(outcome.source);
            if (outcome.info == null) {
                warnings.add(outcome.source + "：" + String.valueOf(outcome.error));
                if (outcome.error != null) failure.addSuppressed(outcome.error);
            } else if (best == null || outcome.info.versionCode > best.info.versionCode) {
                best = outcome;
            }
            if (outcome.info != null && outcome.info.sourceWarnings != null) {
                warnings.addAll(outcome.info.sourceWarnings);
            }
        }
        if (best == null) throw failure;
        VersionInfo result = copy(best.info);
        result.updateSource = best.info.updateSource == null ? best.source : best.info.updateSource;
        result.updateSources = checked;
        result.sourceWarnings = warnings;
        LinkedHashSet<String> candidates = new LinkedHashSet<>(result.downloadCandidates());
        for (Object item : values) {
            Outcome outcome = (Outcome) item;
            if (outcome.info != null && sameArtifact(result, outcome.info)) {
                if (result.downloadSize <= 0 && outcome.info.downloadSize > 0) {
                    result.downloadSize = outcome.info.downloadSize;
                }
                candidates.addAll(outcome.info.downloadCandidates());
            }
        }
        candidates.remove(result.downloadUrl);
        result.fallbackDownloadUrls = new ArrayList<>(candidates);
        return result;
    }

    private static boolean sameArtifact(VersionInfo first, VersionInfo second) {
        String digest = normalizeDigest(first.downloadDigest);
        return first.versionCode == second.versionCode && !digest.isEmpty()
                && digest.equals(normalizeDigest(second.downloadDigest));
    }

    static String normalizeDigest(String value) {
        if (value == null) return "";
        return value.trim().toLowerCase(java.util.Locale.ROOT).replaceFirst("^sha256:", "").trim();
    }

    private static VersionInfo copy(VersionInfo source) {
        VersionInfo result = new VersionInfo();
        result.versionCode = source.versionCode;
        result.versionName = source.versionName;
        result.releaseNotes = source.releaseNotes;
        result.deprecated = source.deprecated;
        result.downloadUrl = source.downloadUrl;
        result.downloadDigest = source.downloadDigest;
        result.downloadSize = source.downloadSize;
        result.downloads = source.downloads == null ? new ArrayList<>() : new ArrayList<>(source.downloads);
        result.oldVersions = source.oldVersions == null ? new ArrayList<>() : new ArrayList<>(source.oldVersions);
        result.fallbackDownloadUrls = source.fallbackDownloadUrls == null
                ? new ArrayList<>() : new ArrayList<>(source.fallbackDownloadUrls);
        return result;
    }

    private static final class Outcome {
        final String source;
        final VersionInfo info;
        final Throwable error;
        Outcome(String source, VersionInfo info, Throwable error) {
            this.source = source; this.info = info; this.error = error;
        }
    }
}
