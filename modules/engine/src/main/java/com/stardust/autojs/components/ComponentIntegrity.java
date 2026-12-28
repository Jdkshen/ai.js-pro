package com.stardust.autojs.components;

import org.json.JSONObject;
import java.io.File;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Install receipt covers the manifest and every payload file, including legacy packages without files[]. */
final class ComponentIntegrity {
    private static final String RECEIPT = ".installed-files.json";
    private ComponentIntegrity() { }

    /** Compare two independently verified inventories without depending on JSON key ordering. */
    static boolean sameInventory(File left, File right) {
        try {
            JSONObject a = new JSONObject(new String(ComponentArchive.readFile(new File(left, RECEIPT), 4194304), "UTF-8"));
            JSONObject b = new JSONObject(new String(ComponentArchive.readFile(new File(right, RECEIPT), 4194304), "UTF-8"));
            if (a.length() != b.length()) return false;
            Iterator<String> names = a.keys();
            while (names.hasNext()) {
                String name = names.next();
                if (!a.getString(name).equals(b.getString(name))) return false;
            }
            return true;
        } catch (Exception invalid) {
            throw new ComponentException("COMPONENT_GROUP_INTEGRITY", "组件安装凭据无法读取", invalid);
        }
    }

    static void capture(File directory, Map<String, String> alreadyVerified) {
        Map<String, String> files = new LinkedHashMap<String, String>();
        collect(directory, directory, files, alreadyVerified);
        ComponentArchive.writeText(new File(directory, RECEIPT), new JSONObject(files).toString());
    }

    static void verify(File directory) throws Exception {
        JSONObject json = new JSONObject(new String(ComponentArchive.readFile(new File(directory, RECEIPT),
                4 * 1024 * 1024), "UTF-8"));
        Map<String, String> expected = new LinkedHashMap<String, String>();
        Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            String path = keys.next();
            String sha = json.getString(path);
            if (!ComponentMetadata.isSafeRelativePath(path) || !ComponentMetadata.isSha256Hex(sha)) {
                throw new IllegalStateException("Invalid installed file receipt");
            }
            expected.put(path, sha);
        }
        Map<String, String> actual = new LinkedHashMap<String, String>();
        collect(directory, directory, actual, expected);
        if (!actual.keySet().equals(expected.keySet())) throw new IllegalStateException("Installed file inventory changed");
        ComponentInstaller.verifyHashes(directory, expected);
    }

    private static void collect(File base, File current, Map<String, String> result, Map<String, String> known) {
        ComponentCancellation.check();
        if (current.isDirectory()) {
            File[] children = current.listFiles();
            if (children == null) throw new IllegalStateException("Cannot list " + current);
            for (File child : children) collect(base, child, result, known);
            return;
        }
        String relative = current.getAbsolutePath().substring(base.getAbsolutePath().length() + 1).replace('\\', '/');
        if (RECEIPT.equals(relative) || ComponentInstaller.ARCHIVE_SHA_MARKER.equals(relative)
                || ComponentStore.READY_MARKER.equals(relative)) return;
        String sha = known == null ? null : known.get(relative);
        result.put(relative, sha == null ? ComponentInstaller.sha256(current) : sha);
    }
}
