package com.stardust.autojs.components;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Portable, authenticated component release. Attachment URLs never select a trust root. */
final class ComponentRelease {
    static final int MAX_GROUP = 32;

    /** Compiled into the host and standalone runtime. A catalog cannot enrol or reactivate keys. */
    static final class Trust {
        private final Map<String, PublicKey> keys = new HashMap<>();
        private final Map<String, Set<String>> keyScopes = new HashMap<>();
        private final Set<String> revokedKeys = new HashSet<>();
        private final Set<String> revokedArchives = new HashSet<>();
        private final Map<String, String> owners = new HashMap<>();
        private final Set<String> enforced = new HashSet<>();

        // No production signing key has been supplied. Legacy catalogs remain hash checked.
        static final Trust HOST = new Trust();

        Trust authorize(String owner, String keyId, String x509Hex, String... ids) {
            String key = name(owner) + "/" + name(keyId);
            try {
                PublicKey pub = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(hex(x509Hex)));
                if (((RSAPublicKey)pub).getModulus().bitLength() < 2048 || keys.containsKey(key)) {
                    throw new IllegalArgumentException("invalid or duplicate component key");
                }
                Set<String> scope = new HashSet<>();
                for (String id : ids) {
                    if (owners.containsKey(name(id)) && !owner.equals(owners.get(id))) {
                        throw new IllegalArgumentException("duplicate component owner " + id);
                    }
                    scope.add(id);
                }
                keys.put(key, pub);
                keyScopes.put(key, scope);
                for (String id : scope) owners.put(id, owner);
                return this;
            } catch (Exception e) {
                throw new IllegalArgumentException("Invalid built-in component key " + key, e);
            }
        }

        Trust revokeKey(String owner, String keyId) {
            revokedKeys.add(owner + "/" + keyId);
            return this;
        }

        Trust revokeArchive(String sha256) {
            revokedArchives.add(ComponentMetadata.normalizeSha(sha256));
            return this;
        }

        /** Key rollout alone must not strand offline installations or a still-unsigned catalog. */
        boolean authorized(String id) { return owners.containsKey(id); }

        Trust enforce(String... ids) {
            for (String id : ids) {
                if (!authorized(id)) throw new IllegalArgumentException("No trusted publisher for " + id);
            }
            Collections.addAll(enforced, ids);
            return this;
        }

        boolean required(String id) { return enforced.contains(id); }

        void verify(ComponentRelease release) {
            String key = release.publisher + "/" + release.keyId;
            if (revokedKeys.contains(key) || revokedArchives.contains(release.sha256)) {
                throw error("REVOKED", release.id + " 发布者密钥或版本已撤销");
            }
            PublicKey pub = keys.get(key);
            if (pub == null || !keyScopes.get(key).contains(release.id)) {
                throw error("UNTRUSTED", release.id + " 未授权的发布者或密钥 " + key);
            }
            try {
                Signature verifier = Signature.getInstance("SHA256withRSA");
                verifier.initVerify(pub);
                verifier.update(release.canonical());
                if (verifier.verify(hex(release.signature))) return;
            } catch (Exception invalid) {
                throw new ComponentException("COMPONENT_SIGNATURE_INVALID", release.id + " 签名无效", invalid);
            }
            throw error("SIGNATURE_INVALID", release.id + " 签名不匹配");
        }
    }

    static final class Range {
        final int min, max;
        Range(int min, int max) {
            this.min = min;
            this.max = max;
            if (min > max) throw error("DEPENDENCY_CONFLICT", "依赖版本范围无效");
        }
        boolean includes(int code) { return code >= min && code <= max; }
    }

    final String id, version, publisher, keyId, signature, abi, sha256;
    final int versionCode, minAppVersion, dataSchema;
    final long sizeBytes;
    final Map<String, Range> dependencies;
    final String record;

    static ComponentException error(String reason, String message) {
        return new ComponentException("COMPONENT_" + reason, message);
    }

    static boolean declared(JSONObject row) {
        return row.has("publisher") || row.has("keyId") || row.has("signature")
                || row.has("dependencies") || row.has("dataSchema");
    }

    ComponentRelease(JSONObject row) {
        id = name(string(row, "id"));
        version = name(string(row, "version"));
        publisher = name(string(row, "publisher"));
        keyId = name(string(row, "keyId"));
        signature = string(row, "signature");
        versionCode = number(row, "versionCode", 1);
        minAppVersion = number(row, "minAppVersion", 0);
        dataSchema = number(row, "dataSchema", 1);
        abi = string(row, "abi");
        if (!abi.isEmpty()) name(abi);
        sha256 = string(row, "sha256");
        sizeBytes = number(row, "sizeBytes", 1);
        if (!sha256.matches("[0-9a-f]{64}") || signature.length() > 2048) {
            throw error("SIGNATURE_INVALID", id + " 签名或摘要格式无效");
        }
        JSONArray deps = row.optJSONArray("dependencies");
        if (deps == null || deps.length() > MAX_GROUP) throw error("DEPENDENCY_INVALID", id);
        Map<String, Range> ranges = new TreeMap<>();
        for (int i = 0; i < deps.length(); ++i) {
            JSONObject d = deps.optJSONObject(i);
            if (d == null) throw error("DEPENDENCY_INVALID", id);
            String key = name(string(d, "id"));
            if (ranges.put(key, new Range(number(d, "minCode", 1), number(d, "maxCode", 1))) != null) {
                throw error("DEPENDENCY_CONFLICT", id + " 重复依赖 " + key);
            }
        }
        dependencies = Collections.unmodifiableMap(ranges);
        // Do not persist URLs (possibly containing private tokens), notes, or unknown catalog fields.
        Map<String, Object> keep = new LinkedHashMap<>();
        for (String k : new String[]{"id", "version", "publisher", "keyId", "signature", "versionCode",
                "minAppVersion", "dataSchema", "abi", "sha256", "sizeBytes", "dependencies"}) {
            keep.put(k, row.opt(k));
        }
        record = new JSONObject(keep).toString();
    }

    /** Domain separated, all variable fields restricted to unambiguous ASCII. LF including final LF. */
    byte[] canonical() {
        StringBuilder b = new StringBuilder("AIJS-COMPONENT-RSA-SHA256-V1\n");
        for (Object v : new Object[]{publisher, keyId, id, version, versionCode, abi, minAppVersion,
                dataSchema, sizeBytes, sha256}) b.append(v).append('\n');
        for (Map.Entry<String, Range> dep : dependencies.entrySet()) {
            Range r = dep.getValue();
            b.append(dep.getKey()).append(':').append(r.min).append(':').append(r.max).append('\n');
        }
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    void compatible(String deviceAbi, int hostCode) {
        if (hostCode <= 0 || hostCode < minAppVersion) throw error("HOST_INCOMPATIBLE", id);
        if (!abi.isEmpty() && !abi.equals(deviceAbi)) throw error("ABI_INCOMPATIBLE", id);
        if (OnDemandAssets.supported(id)) throw error("PIN_REQUIRED", id + " 必须按内置资源锁安装");
    }

    private static String string(JSONObject obj, String key) {
        Object v = obj.opt(key);
        if (!(v instanceof String)) throw error("RELEASE_INVALID", key);
        return (String)v;
    }

    private static int number(JSONObject obj, String key, int min) {
        Object v = obj.opt(key);
        if (!(v instanceof Integer || v instanceof Long) || ((Number)v).longValue() < min
                || ((Number)v).longValue() > Integer.MAX_VALUE) throw error("RELEASE_INVALID", key);
        return ((Number)v).intValue();
    }

    private static String name(String v) {
        if (!ComponentMetadata.isSafeName(v) || v.startsWith(".") || v.length() > 128 || "active".equals(v)) {
            throw error("RELEASE_INVALID", "组件标识或版本无效");
        }
        return v;
    }

    private static byte[] hex(String s) {
        if (s == null || s.isEmpty() || s.length() % 2 != 0 || !s.matches("[0-9a-fA-F]+")) {
            throw error("SIGNATURE_INVALID", "需要十六进制");
        }
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; ++i) b[i] = (byte)Integer.parseInt(s.substring(2*i, 2*i+2), 16);
        return b;
    }

    /** Resolve one unambiguous version per ID from this exact catalog. Do not mix in other mirrors' manifests. */
    static List<ComponentDownloader.Catalog.Entry> plan(ComponentCatalogSources.Candidate candidate, Trust trust,
                                                        String abi, int hostCode) {
        Map<String, ComponentDownloader.Catalog.Entry> selected = new LinkedHashMap<>();
        visit(candidate.entry, candidate.catalog.components, trust, abi, hostCode, selected, new HashSet<>());
        return new ArrayList<>(selected.values());
    }

    private static void visit(ComponentDownloader.Catalog.Entry item, List<ComponentDownloader.Catalog.Entry> all,
                              Trust trust, String abi, int hostCode,
                              Map<String, ComponentDownloader.Catalog.Entry> selected, Set<String> visiting) {
        if (!visiting.add(item.id)) throw error("DEPENDENCY_CYCLE", item.id);
        if (visiting.size() + selected.size() > MAX_GROUP) throw error("DEPENDENCY_LIMIT", item.id);
        ComponentRelease release = item.release;
        if (release == null) throw error("SIGNATURE_REQUIRED", item.id);
        trust.verify(release);
        release.compatible(abi, hostCode);
        for (Map.Entry<String, Range> dep : release.dependencies.entrySet()) {
            String id = dep.getKey();
            Range range = dep.getValue();
            ComponentDownloader.Catalog.Entry prior = selected.get(id);
            if (prior != null) {
                if (!range.includes(prior.versionCode)) throw error("DEPENDENCY_CONFLICT", id);
                continue;
            }
            ComponentDownloader.Catalog.Entry best = null;
            for (ComponentDownloader.Catalog.Entry row : all) {
                if (!id.equals(row.id) || !range.includes(row.versionCode) || row.minAppVersion > hostCode
                        || !row.abiCompatible(abi) || row.release == null) continue;
                if (best != null && best.versionCode == row.versionCode && !row.sha256.equals(best.sha256)) {
                    throw error("DEPENDENCY_CONFLICT", id + " 同一版本对应不同包");
                }
                if (best == null || ComponentCatalogSources.compare(row, best) > 0) best = row;
            }
            if (best == null) throw error("DEPENDENCY_MISSING", item.id + " 缺少 " + id);
            visit(best, all, trust, abi, hostCode, selected, visiting);
        }
        visiting.remove(item.id);
        selected.put(item.id, item);
    }
}
