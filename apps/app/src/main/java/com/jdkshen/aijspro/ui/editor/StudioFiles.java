package com.jdkshen.aijspro.ui.editor;

import android.util.Base64;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Explicit source metadata and write-once exports. Static layouts are handled by StudioLegacy. */
final class StudioFiles {
    static final String MARKER = "// @aijs-studio-v1 ";
    static final String MARKER_V2 = "// @aijs-studio-v2 ";

    private StudioFiles() {}

    static String sourceData(String fileName, String source) {
        if (fileName.toLowerCase(Locale.ROOT).endsWith(".ui.json"))
            return source.startsWith("\uFEFF") ? source.substring(1) : source;
        int start = source.indexOf('\n') + 1;
        if (start <= 0 || start > 256) return null;
        boolean advanced = source.startsWith(MARKER_V2, start);
        if (!advanced && !source.startsWith(MARKER, start)) return null;
        start += advanced ? MARKER_V2.length() : MARKER.length();
        int end = source.indexOf('\n', start);
        if (end < 0) end = source.length();
        int limit = advanced ? StudioV2.MAX_BYTES : StudioDocument.MAX_BYTES;
        if (end - start > 4 * ((limit + 2) / 3) + 1)
            throw new IllegalArgumentException("脚本内的工作室源稿过大");
        try {
            byte[] bytes = Base64.decode(source.substring(start, end).trim(), Base64.NO_WRAP);
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException | IllegalArgumentException e) {
            throw new IllegalArgumentException("脚本中的工作室源稿编码无效", e);
        }
    }

    // Bind recovery to the source revision so an externally edited design is never shadowed.
    static String key(File file, String sourceData) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(file.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
            if (sourceData != null) {
                digest.update((byte) 0);
                digest.update(sourceData.getBytes(StandardCharsets.UTF_8));
            }
            return Base64.encodeToString(digest.digest(), Base64.NO_WRAP | Base64.URL_SAFE);
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    static String format(JSONObject doc) {
        try {
            String pretty = doc.toString(2);
            int limit = doc.optInt("version") == 2 ? StudioV2.MAX_BYTES : StudioDocument.MAX_BYTES;
            return pretty.getBytes(StandardCharsets.UTF_8).length <= limit
                    ? pretty : doc.toString();
        } catch (org.json.JSONException e) {
            throw new IllegalArgumentException("源稿格式错误", e);
        }
    }

    static File writeNew(File directory, String stem, String engine, String source) throws IOException {
        String suffix;
        switch (engine) {
            case "node": case "quickjs": case "rhino": suffix = "." + engine + ".js"; break;
            case "json": suffix = ".ui.json"; break;
            case "original": suffix = ".js"; break;
            case "mjs": case "cjs": case "qjs": suffix = "." + engine; break;
            default: throw new IOException("不支持的导出格式");
        }
        String name = stem.trim();
        if (name.isEmpty() || name.startsWith(".") || name.endsWith(".")
                || name.matches("(?s).*[\\\\/:*?\"<>|\\p{Cntrl}].*")
                || (name + suffix).getBytes(StandardCharsets.UTF_8).length > 240)
            throw new IOException("请输入有效的文件名，不要包含路径");
        File parent = directory.getCanonicalFile();
        if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory())
            throw new IOException("无法创建目录，请更换保存位置");
        File file = new File(parent, name + suffix);
        if (!file.createNewFile()) throw new IOException("同名文件已存在，请换一个名称");
        boolean complete = false;
        try {
            try (FileOutputStream output = new FileOutputStream(file)) {
                output.write(source.getBytes(StandardCharsets.UTF_8));
                output.getFD().sync();
            }
            complete = true;
            return file;
        } finally {
            if (!complete) file.delete();
        }
    }
}
