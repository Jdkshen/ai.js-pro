package com.stardust.autojs.components;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Restores declared file components from this APK's assets into this application's private root. */
public final class ComponentBundledInstaller {
    public static final String MANIFEST_ASSET = "aijs-components/manifest.json";
    public static final long MAX_ARCHIVE_BYTES = 256L * 1024 * 1024;
    private static final int MAX_MANIFEST_BYTES = 64 * 1024;
    private static final int MAX_COMPONENTS = 64;
    private static final Map<String, Core> CORES = new LinkedHashMap<String, Core>();

    private ComponentBundledInstaller() { }

    /** No manifest or no declaration for id is a normal no-op; no network or package lookup occurs. */
    public static void ensureDeclared(Context host, String id) {
        if (host == null) throw new ComponentException("BUNDLED_BAD_CONTEXT", "组件恢复缺少宿主 Context");
        final Context app = host.getApplicationContext() == null ? host : host.getApplicationContext();
        File root = ComponentRegistry.root(host);
        File cache = new File(host.getCacheDir(), "bundled-components");
        String apk = app.getApplicationInfo().sourceDir;
        String key = canonical(root) + "\n" + app.getPackageName() + "\n" + apk;
        Core core;
        synchronized (CORES) {
            core = CORES.get(key);
            if (core == null) {
                core = new Core(root, cache, new Source() {
                    @Override public InputStream open(String asset) throws IOException {
                        return app.getAssets().open(asset);
                    }
                }, ComponentRegistry.deviceAbi());
                CORES.put(key, core);
            }
        }
        core.ensureDeclared(id);
    }

    /** A local asset source; injected into the pure core for isolated JVM verification. */
    public interface Source {
        InputStream open(String asset) throws IOException;
    }

    /** Uses only supplied assets, root and cache; never falls back to another UID or a remote catalogue. */
    public static final class Core {
        private final File root, cache;
        private final Source source;
        private final String deviceAbi;
        private Map<String, Entry> entries;
        private final Map<String, String> verifiedActive = new LinkedHashMap<String, String>();

        public Core(File root, File cache, Source source, String deviceAbi) {
            if (root == null || cache == null || source == null) {
                throw new IllegalArgumentException("组件恢复需要 root、cache 与本地资产 Source");
            }
            this.root = root;
            this.cache = cache;
            this.source = source;
            this.deviceAbi = deviceAbi;
        }

        /** Serializes first use within one process; ComponentInstaller owns the cross-process lock. */
        public synchronized ComponentDescriptor ensureDeclared(String id) {
            ComponentCancellation.check();
            Map<String, Entry> manifest = manifest();
            Entry entry = manifest.get(id);
            if (entry == null) return null;
            ComponentDescriptor current = ComponentInstaller.activeForRestore(root, id);
            if (ComponentInstaller.sameOrNewer(current, entry.version, entry.versionCode)) {
                verifyActiveOnce(current);
                return current;
            }

            if (!cache.isDirectory() && !cache.mkdirs() && !cache.isDirectory()) {
                throw error("BUNDLED_CACHE_FAILED", entry, "无法创建组件恢复缓存目录", null);
            }
            File temporary = null;
            try {
                temporary = File.createTempFile("bundled-" + id + "-", ".zip", cache);
                copyAndVerify(entry, temporary);
                verifyInnerDeclaration(entry, temporary);
                ComponentInstaller.InstallRequest request = new ComponentInstaller.InstallRequest(root, temporary)
                        .expectedId(id).deviceAbi(deviceAbi).replaceExisting(false)
                        .preserveSameOrNewer(true).source("bundled-apk").archiveSha256(entry.sha256);
                // Deliberately no catalogue minAppVersion check: standalone app version 1 is not
                // the SDK's source App version and must still restore its own packaged dependency.
                ComponentDescriptor installed = ComponentInstaller.install(request).descriptor;
                verifyActiveOnce(installed);
                return installed;
            } catch (IOException failure) {
                throw error("BUNDLED_ASSET_READ_FAILED", entry, "读取随包组件失败：" + failure.getMessage(), failure);
            } finally {
                if (temporary != null && temporary.exists() && !temporary.delete()) {
                    ComponentLog.w("ComponentBundledInstaller", "无法清理自有恢复缓存 " + temporary);
                }
            }
        }

        private Map<String, Entry> manifest() {
            if (entries != null) return entries;
            byte[] bytes;
            InputStream opened;
            try {
                opened = source.open(MANIFEST_ASSET);
            } catch (FileNotFoundException absent) {
                entries = Collections.emptyMap();
                return entries;
            } catch (IOException failure) {
                throw new ComponentException("BUNDLED_MANIFEST_READ_FAILED", null, MANIFEST_ASSET,
                        "无法读取随包组件清单：" + failure.getMessage(), failure);
            }
            try (InputStream input = opened) {
                if (input == null) throw new IOException("资产 Source 返回 null");
                bytes = readBounded(input, MAX_MANIFEST_BYTES);
            } catch (IOException failure) {
                throw new ComponentException("BUNDLED_MANIFEST_READ_FAILED", null, MANIFEST_ASSET,
                        "无法读取随包组件清单：" + failure.getMessage(), failure);
            }
            try {
                String text = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes)).toString();
                JSONObject json = new JSONObject(text);
                if (number(json, "schema", 1, 1) != 1) throw new IllegalArgumentException("schema 必须是 1");
                JSONArray components = json.getJSONArray("components");
                if (components.length() > MAX_COMPONENTS) throw new IllegalArgumentException("随包组件数量超过限制");
                Map<String, Entry> parsed = new LinkedHashMap<String, Entry>();
                for (int i = 0; i < components.length(); i++) {
                    JSONObject item = components.getJSONObject(i);
                    String id = string(item, "id"), version = string(item, "version");
                    if (!safeName(id) || !safeName(version)) throw new IllegalArgumentException("组件 id/version 不安全");
                    String asset = string(item, "asset");
                    if (!("aijs-components/" + id + ".zip").equals(asset)) {
                        throw new IllegalArgumentException("组件 asset 必须是 aijs-components/<id>.zip");
                    }
                    String sha = string(item, "sha256");
                    if (!ComponentMetadata.isSha256Hex(sha)) throw new IllegalArgumentException("组件 SHA-256 不合法");
                    Entry entry = new Entry(id, version, (int) number(item, "versionCode", 0, Integer.MAX_VALUE),
                            asset, ComponentMetadata.normalizeSha(sha), number(item, "sizeBytes", 1, MAX_ARCHIVE_BYTES));
                    if (parsed.put(id, entry) != null) throw new IllegalArgumentException("随包组件 id 重复：" + id);
                }
                entries = Collections.unmodifiableMap(parsed);
                return entries;
            } catch (Exception invalid) {
                throw new ComponentException("BUNDLED_MANIFEST_INVALID", null, MANIFEST_ASSET,
                        "随包组件清单不合法：" + invalid.getMessage(), invalid);
            }
        }

        private void copyAndVerify(Entry entry, File target) {
            MessageDigest digest;
            try { digest = MessageDigest.getInstance("SHA-256"); }
            catch (Exception unavailable) { throw error("BUNDLED_SHA_UNAVAILABLE", entry, "SHA-256 不可用", unavailable); }
            long copied = 0;
            InputStream opened;
            try { opened = source.open(entry.asset); }
            catch (FileNotFoundException missing) {
                throw error("BUNDLED_ASSET_MISSING", entry, "清单声明的组件 ZIP 不存在", missing);
            } catch (IOException failure) {
                throw error("BUNDLED_ASSET_READ_FAILED", entry, "随包 ZIP 无法打开", failure);
            }
            try (InputStream input = opened; FileOutputStream output = new FileOutputStream(target)) {
                if (input == null) throw new IOException("资产 Source 返回 null");
                byte[] buffer = new byte[65536];
                while (true) {
                    ComponentCancellation.check();
                    int count = input.read(buffer);
                    if (count < 0) break;
                    if (count == 0) continue;
                    copied += count;
                    if (copied > entry.sizeBytes) throw error("BUNDLED_SIZE_MISMATCH", entry, "随包 ZIP 大于清单声明", null);
                    output.write(buffer, 0, count);
                    digest.update(buffer, 0, count);
                }
                output.getFD().sync();
            } catch (IOException failure) {
                throw error("BUNDLED_ASSET_READ_FAILED", entry, "随包 ZIP 读取失败：" + failure.getMessage(), failure);
            }
            if (copied != entry.sizeBytes) throw error("BUNDLED_SIZE_MISMATCH", entry, "随包 ZIP 字节数与清单不一致", null);
            if (!entry.sha256.equals(hex(digest.digest()))) {
                throw error("BUNDLED_SHA_MISMATCH", entry, "随包 ZIP 的 SHA-256 与清单不一致", null);
            }
        }

        private void verifyInnerDeclaration(Entry entry, File archive) {
            try {
                byte[] bytes = ComponentArchive.readZipEntry(archive, ComponentManifest.FILE_NAME, MAX_MANIFEST_BYTES);
                ComponentMetadata metadata = ComponentMetadata.parse(new String(bytes, StandardCharsets.UTF_8));
                if (!entry.id.equals(metadata.id()) || !entry.version.equals(metadata.version())
                        || entry.versionCode != metadata.versionCode()) {
                    throw new IllegalArgumentException("ZIP 内组件 id/version/versionCode 与随包清单不一致");
                }
            } catch (RuntimeException invalid) {
                throw error("BUNDLED_METADATA_MISMATCH", entry, "随包 ZIP 声明无效：" + invalid.getMessage(), invalid);
            }
        }

        private void verifyActiveOnce(ComponentDescriptor descriptor) {
            File directory = descriptor.versionDir();
            File ready = new File(directory, ComponentStore.READY_MARKER);
            File manifest = new File(directory, ComponentManifest.FILE_NAME);
            File receipt = new File(directory, ".installed-files.json");
            String stamp = canonical(directory) + ":" + ready.lastModified() + ":" + manifest.lastModified()
                    + ":" + manifest.length() + ":" + receipt.lastModified() + ":" + receipt.length();
            if (stamp.equals(verifiedActive.get(descriptor.id()))) return;
            try {
                ComponentIntegrity.verify(directory);
                verifiedActive.put(descriptor.id(), stamp);
            } catch (Exception invalid) {
                throw new ComponentException("BUNDLED_EXISTING_INVALID", descriptor.id(), directory.getAbsolutePath(),
                        "已有组件完整性验证失败，不能当作随包组件已就绪：" + invalid.getMessage(), invalid);
            }
        }
    }

    private static final class Entry {
        final String id, version, asset, sha256;
        final int versionCode;
        final long sizeBytes;
        Entry(String id, String version, int versionCode, String asset, String sha256, long sizeBytes) {
            this.id = id; this.version = version; this.versionCode = versionCode;
            this.asset = asset; this.sha256 = sha256; this.sizeBytes = sizeBytes;
        }
    }

    private static byte[] readBounded(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        while (true) {
            int count = input.read(buffer);
            if (count < 0) return output.toByteArray();
            if (count == 0) continue;
            if (output.size() + count > limit) throw new IOException("随包组件清单超过 64KiB");
            output.write(buffer, 0, count);
        }
    }

    private static String string(JSONObject object, String name) throws Exception {
        Object value = object.get(name);
        if (!(value instanceof String) || ((String) value).isEmpty()) throw new IllegalArgumentException(name + " 必须是非空字符串");
        return (String) value;
    }

    private static long number(JSONObject object, String name, long minimum, long maximum) throws Exception {
        Object value = object.get(name);
        if (!(value instanceof Number)) throw new IllegalArgumentException(name + " 必须是整数");
        double raw = ((Number) value).doubleValue();
        long parsed = ((Number) value).longValue();
        if (Double.isNaN(raw) || Double.isInfinite(raw) || raw != (double) parsed || parsed < minimum || parsed > maximum) {
            throw new IllegalArgumentException(name + " 超出范围或不是整数");
        }
        return parsed;
    }

    private static boolean safeName(String value) {
        return ComponentMetadata.isSafeName(value) && !value.startsWith(".");
    }

    private static String canonical(File file) {
        try { return file.getCanonicalPath(); }
        catch (IOException error) { throw new ComponentException("BUNDLED_BAD_ROOT", "无法解析组件根目录", error); }
    }

    private static String hex(byte[] bytes) {
        char[] symbols = "0123456789abcdef".toCharArray();
        char[] result = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            result[i * 2] = symbols[(bytes[i] & 255) >>> 4];
            result[i * 2 + 1] = symbols[bytes[i] & 15];
        }
        return new String(result);
    }

    private static ComponentException error(String code, Entry entry, String message, Throwable cause) {
        return new ComponentException(code, entry.id, entry.asset, message, cause);
    }
}
