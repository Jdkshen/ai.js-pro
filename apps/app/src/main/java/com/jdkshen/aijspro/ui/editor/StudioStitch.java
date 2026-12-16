package com.jdkshen.aijspro.ui.editor;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

/** Offline import of Stitch HTML, DESIGN.md and screen archives. Call on a worker thread. */
public final class StudioStitch {
    private static final int MIB = 1024 * 1024;
    private static final int FILE_BYTES = MIB / 2;
    private static final int MAX_DOCUMENTS = 32;
    private StudioStitch() {}

    public static final class Page {
        public final String name, summary;
        public final JSONObject document;

        Page(String name, String summary, JSONObject document) {
            if (document.optInt("version")==2) StudioV2.validate(document);
            else StudioDocument.validate(document);
            this.name = name;
            this.summary = summary;
            this.document = document;
        }
    }

    /** The caller owns stream. The current revision is never mutated. */
    public static List<Page> read(InputStream stream, JSONObject current) throws Exception {
        if (stream == null) throw new IOException("无法打开导入文件");
        BufferedInputStream input = new BufferedInputStream(stream);
        input.mark(2);
        boolean zip = input.read() == 'P' && input.read() == 'K';
        input.reset();
        if (zip) {
            try {
                return pages(unpack(input), current);
            } catch (ZipException e) {
                throw new IOException("无法读取 Stitch ZIP，请检查压缩包是否完整、未加密", e);
            }
        }
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        readEntry(input, new byte[8192], FILE_BYTES, raw);
        String text = decode(raw.toByteArray(), "导入文件");
        String name = text.trim().startsWith("<") ? "code.html" : "DESIGN.md";
        return pages(Collections.singletonMap(name, text), current);
    }

    private static List<Page> pages(Map<String, String> sources, JSONObject current) throws JSONException {
        Map<String, List<StudioStitchTheme>> themes = new LinkedHashMap<>();
        List<Page> pages = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        for (Map.Entry<String, String> file : sources.entrySet()) {
            String name = file.getKey();
            if (!isDesign(name)) continue;
            try {
                List<StudioStitchTheme> styles = StudioStitchTheme.parse(file.getValue());
                themes.put(directory(name), styles);
            } catch (IllegalArgumentException e) {
                failures.add(name + " · " + e.getMessage());
            }
        }
        for (Map.Entry<String, String> file : sources.entrySet()) {
            String name = file.getKey();
            if (isDesign(name)) continue;
            String dir = directory(name);
            while (!dir.isEmpty() && !themes.containsKey(dir)) dir = directory(dir.substring(0, dir.length() - 1));
            List<StudioStitchTheme> styles = themes.get(dir);
            try {
                pages.add(StudioStitchHtml.page(name, file.getValue(),
                        styles == null ? Collections.emptyList() : styles));
            } catch (IllegalArgumentException e) {
                failures.add(name + " · " + e.getMessage());
            }
        }
        for (Map.Entry<String, List<StudioStitchTheme>> entry : themes.entrySet()) {
            String name = entry.getKey() + "DESIGN.md";
            for (StudioStitchTheme theme : entry.getValue()) {
                JSONObject doc = current == null ? StudioDocument.sample() : new JSONObject(current.toString());
                theme.apply(doc, true);
                String label = name + (theme.mode.isEmpty() ? "" : " · " + theme.mode);
                pages.add(new Page(label, "仅套用样式，保留当前控件和动作。 " + theme.description(doc.optInt("version") == 2), doc));
            }
        }
        if (pages.isEmpty()) throw new IllegalArgumentException(failures.isEmpty()
                ? "请使用含 code.html 或 DESIGN.md 的 Stitch ZIP" : failures.get(0));
        if (!failures.isEmpty()) {
            for (int i = 0; i < pages.size(); i++) {
                Page p = pages.get(i);
                pages.set(i, new Page(p.name, p.summary + " 已跳过 " + failures.size() + " 份无效内容。", p.document));
            }
        }
        return pages;
    }

    private static String directory(String name) {
        return name.substring(0, name.lastIndexOf('/') + 1);
    }

    private static boolean isDesign(String name) {
        return name.substring(name.lastIndexOf('/') + 1).equalsIgnoreCase("design.md");
    }

    private static String decode(byte[] bytes, String name) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            return text.startsWith("\uFEFF") ? text.substring(1) : text;
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException(name + " · 需要 UTF-8 文本", e);
        }
    }

    private static Map<String, String> unpack(InputStream stream) throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        byte[] buffer = new byte[8192];
        int count = 0, textBudget = 4 * MIB;
        // Bound compressed input too. Do not let closeEntry() inflate a skipped asset unchecked.
        try (ZipInputStream zip = new ZipInputStream(new LimitedStream(stream))) {
            int remaining = 32 * MIB;
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++count > 160) throw new IOException("ZIP 最多允许 160 个条目");
                String name = entry.getName().replace('\\', '/');
                if (name.length() > 240 || name.startsWith("/") || name.contains(":")
                        || ("/" + name + "/").contains("/../") || name.matches("(?s).*\\p{Cntrl}.*"))
                    throw new IOException("ZIP 内文件名无效");
                String key = name.toLowerCase(Locale.ROOT);
                boolean keep = !entry.isDirectory() && !key.startsWith("__macosx/")
                        && (isDesign(key) || key.endsWith(".html") || key.endsWith(".htm"));
                if (keep && files.size() >= MAX_DOCUMENTS) throw new IOException("ZIP 最多导入 32 份页面或样式");
                if (keep && files.containsKey(name)) throw new IOException("ZIP 中页面重名 · " + name);
                ByteArrayOutputStream data = keep ? new ByteArrayOutputStream() : null;
                int size = readEntry(zip, buffer, keep ? Math.min(remaining, textBudget) : remaining, data);
                remaining -= size;
                if (keep) {
                    textBudget -= size;
                    files.put(name, decode(data.toByteArray(), name));
                }
            }
        }
        return files;
    }

    private static int readEntry(InputStream input, byte[] buffer, int budget,
            ByteArrayOutputStream out) throws IOException {
        int n, total = 0;
        while ((n = input.read(buffer)) != -1) {
            total += n;
            if (out != null && total > FILE_BYTES) throw new IOException("单份 HTML 或 DESIGN.md 不能超过 512 KiB");
            if (total > budget) throw new IOException("导入过大，文本合计最多 4 MiB，解压合计最多 32 MiB");
            if (out != null) out.write(buffer, 0, n);
        }
        return total;
    }

    private static final class LimitedStream extends FilterInputStream {
        private int remaining = 24 * MIB;
        LimitedStream(InputStream input) { super(input); }
        private int count(int n) throws IOException {
            if (n > 0 && (remaining -= n) < 0) throw new IOException("ZIP 输入超过 24 MiB");
            return n;
        }
        @Override public int read() throws IOException {
            int value = in.read();
            if (value >= 0) count(1);
            return value;
        }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            return count(in.read(b, off, len));
        }
        @Override public void close() { /* caller owns the stream */ }
    }
}
