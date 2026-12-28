package com.stardust.autojs.components;

import android.content.Context;
import android.os.Looper;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small, build-pinned resource descriptors. Payloads use the existing component store/locks. */
public final class OnDemandAssets {
    private OnDemandAssets() {}

    static boolean supported(String id) {
        return "apk-template".equals(id) || "yolo-sample".equals(id);
    }

    static JSONObject pin(Context context, String id) throws IOException {
        if (!supported(id)) throw new IOException("未知资源组件 " + id);
        try (InputStream stream = context.getAssets().open("on-demand/" + id + ".json")) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] block = new byte[2048];
            for (int n; (n = stream.read(block)) != -1; ) {
                if (bytes.size() + n > 16384) throw new IOException("资源组件索引过大");
                bytes.write(block, 0, n);
            }
            JSONObject spec = new JSONObject(bytes.toString("UTF-8"));
            if (!id.equals(spec.getString("id")) || !ComponentMetadata.isSafeRelativePath(spec.getString("resource"))
                    || !ComponentMetadata.isSha256Hex(spec.getString("resourceSha256"))) {
                throw new IOException("资源组件索引无效 " + id);
            }
            return spec;
        } catch (JSONException bad) {
            throw new IOException("资源组件索引无效 " + id, bad);
        }
    }

    /** A cheap local check for UI and status queries. No network and no large file reads. */
    public static File available(Context host, String id) {
        try {
            return resolve(ComponentRegistry.activeOrNull(host, id), pin(host, id), false);
        } catch (IOException | RuntimeException unavailable) {
            return null;
        }
    }

    static File resolve(ComponentDescriptor active, JSONObject spec, boolean verify) throws IOException {
        if (active == null || !active.id().equals(spec.optString("id"))
                || !active.version().equals(spec.optString("version"))
                || active.metadata().versionCode() != spec.optInt("versionCode")) return null;
        return resolvePayload(active, spec, verify);
    }

    // Only the ONNX bytes are consumed. Reuse an older data-only install after a
    // packaging-only bump without changing the active version or its update status.
    // Templates, new installs, and the cheap UI check still require the exact pin.
    static File resolveForUse(ComponentDescriptor active, JSONObject spec) throws IOException {
        if (active != null && "yolo-sample".equals(active.id()) && active.id().equals(spec.optString("id"))
                && active.metadata().versionCode() < spec.optInt("versionCode")
                && !active.version().equals(spec.optString("version"))
                && "models/yolo26_160.onnx".equals(spec.optString("resource"))) {
            return resolvePayload(active, spec, true);
        }
        return resolve(active, spec, true);
    }

    private static File resolvePayload(ComponentDescriptor active, JSONObject spec, boolean verify) throws IOException {
        String path = spec.optString("resource");
        String digest = spec.optString("resourceSha256");
        if (!path.equals(active.manifest().resource) || !digest.equals(active.metadata().files().get(path))) return null;
        File file = new File(active.versionDir(), path);
        if (!file.isFile() || file.length() != spec.optLong("resourceBytes")
                || !file.getCanonicalPath().startsWith(active.versionDir().getCanonicalPath() + File.separator)) return null;
        if (verify && !digest.equals(ComponentInstaller.sha256(file))) return null;
        return file;
    }

    /** Called only by the packaging/model worker, never by discovery or app startup. */
    public static File require(Context host, String id) throws IOException {
        if (Looper.myLooper() != null && Looper.myLooper() == Looper.getMainLooper()) {
            throw new IOException("请在工作线程加载组件 " + id + "，也可在组件页预先下载");
        }
        JSONObject spec = pin(host, id);
        ComponentDescriptor active = ComponentRegistry.activeOrNull(host, id);
        File local = resolveForUse(active, spec);
        if (local != null) return local;
        boolean repair = active != null && active.version().equals(spec.optString("version"));
        ComponentDownloader.Result result = download(host, ComponentAutoProvisioner.catalogUrl(host), id, null, repair);
        if (!result.ok) throw new IOException(spec.optString("name") + " 下载失败 " + result.error
                + "，请检查网络或在组件页重试。 " + result.message);
        File file = resolve(ComponentRegistry.activeOrNull(host, id), spec, true);
        if (file == null) throw new IOException(spec.optString("name") + " 版本或文件校验失败，请在组件页检查版本");
        return file;
    }

    // A standalone project's versionCode is the author's version, unrelated to the
    // engine. Only the exact data-only model pinned in the template is covered.
    static int pinnedRuntimeVersion(String id, boolean standalone, int hostVersion, int pinMinimum) {
        return standalone && "yolo-sample".equals(id) && pinMinimum > 0 ? pinMinimum : hostVersion;
    }

    /** Prefer a configured mirror only for the exact same bytes. GitHub stays available even
     * when the public catalog is rate-limited or a future host has published a different template. */
    static ComponentDownloader.Result download(Context host, String configured, String id,
                                               ComponentDownloader.ProgressListener progress, boolean repair) {
        long start = System.currentTimeMillis();
        List<String> notes = new ArrayList<>();
        try {
            JSONObject spec = pin(host, id);
            String version = spec.getString("version");
            String sha = spec.getString("sha256");
            long size = spec.getLong("sizeBytes");
            int code = spec.getInt("versionCode");
            int runtimeVersion = pinnedRuntimeVersion(id,
                    com.stardust.autojs.core.pref.ScriptSettings.getPackagedHost() != null,
                    ComponentRegistry.hostAppVersionCode(host), spec.getInt("minAppVersion"));
            Map<String, String> sources = new LinkedHashMap<>();
            String official = ComponentDownloader.DEFAULT_CATALOG_URL;
            if (configured != null && !configured.trim().isEmpty() && !official.equals(configured.trim())) {
                ComponentCatalogSources.Search search = ComponentCatalogSources.query(configured, null, id,
                        ComponentRegistry.deviceAbi(), runtimeVersion, ComponentDownloader.Catalog::fetch);
                notes.addAll(search.warnings);
                for (ComponentCatalogSources.Candidate candidate : search.candidates) {
                    ComponentDownloader.Catalog.Entry entry = candidate.entry;
                    if (version.equals(entry.version) && code == entry.versionCode && size == entry.sizeBytes
                            && sha.equals(entry.sha256)) {
                        for (String url : candidate.attachmentUrls()) sources.put(url, candidate.catalogUrl);
                    }
                }
            }
            sources.putIfAbsent(spec.getString("url"), official);
            for (int i = 0; i < spec.getJSONArray("mirrors").length(); i++) {
                sources.putIfAbsent(spec.getJSONArray("mirrors").getString(i), official);
            }
            ComponentDownloader.Result last = null;
            int remaining = sources.size();
            for (Map.Entry<String, String> source : sources.entrySet()) {
                ComponentCancellation.check();
                ComponentDownloader.Request request = ComponentDownloader.Request.of(id, version, source.getKey(), sha, size)
                        .versionCode(code).allowReplace(repair).route(--remaining > 0);
                last = ComponentDownloader.download(ComponentRegistry.root(host),
                        request.deviceAbi(ComponentRegistry.deviceAbi()).appVersionCode(runtimeVersion), progress);
                if (last.ok || !ComponentDownloader.canSwitchRoute(last.error)) {
                    return last.atSource(last.fromCache ? "" : source.getValue(), notes);
                }
                notes.add("资源下载失败 " + last.error);
            }
            return last.atSource("", notes);
        } catch (JSONException | IOException bad) {
            return ComponentDownloader.Result.fail(id, null, ComponentDownloader.CODE_CATALOG_INVALID, bad.toString(),
                    "请更新宿主的资源组件索引", start, notes);
        }
    }
}
