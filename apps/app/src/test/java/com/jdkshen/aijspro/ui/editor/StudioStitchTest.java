package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class StudioStitchTest {
    private static final String DESIGN = "---\nname: Test\ncolors:\n  primary: '#1357AB'\n"
            + "  neutral: \"#F0F1F2\"\n  on-surface: '{colors.primary}'\n"
            + "typography:\n  body-md:\n    fontSize: 1.125rem\n  label-caps:\n    fontSize: .75rem\n"
            + "spacing:\n  md: 20px\n---\n# More\n- **Primary (#FFFFFF)** Ignored";
    private static final String HTML = "<!doctype html><html><body><h1>页面</h1>"
            + "<button>检测</button><button>关闭</button></body></html>";

    private final JSONObject source = StudioDocument.sample();
    private List<StudioStitch.Page> read(String text) throws Exception {
        return read(text.getBytes(StandardCharsets.UTF_8));
    }
    private List<StudioStitch.Page> read(byte[] bytes) throws Exception {
        return StudioStitch.read(new ByteArrayInputStream(bytes), source);
    }
    private static byte[] zip(String... pairs) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (int i = 0; i < pairs.length; i += 2) {
                zip.putNextEntry(new ZipEntry(pairs[i]));
                zip.write(pairs[i + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
    private static JSONObject root(StudioStitch.Page page) throws Exception {
        return page.document.getJSONObject("root");
    }
    private static JSONObject item(StudioStitch.Page page, int index) throws Exception {
        return root(page).getJSONArray("children").getJSONObject(index);
    }

    @Test public void headerAndReferencesApplyToCopyWithoutChangingBindings() throws Exception {
        String before = source.toString();
        StudioStitch.Page page = read("\uFEFF" + DESIGN.replace("\n", "\r\n")).get(0);
        assertEquals("#F0F1F2", root(page).getString("background"));
        assertEquals(20, root(page).getInt("padding"));
        assertEquals(18, item(page, 0).getInt("size"));
        assertEquals(12, item(page, 1).getInt("size"));
        assertEquals("#1357AB", item(page, 0).getString("color"));
        assertEquals("#1357AB", item(page, 2).getString("color"));
        assertEquals("模拟检测", item(page, 1).getString("text"));
        assertEquals("status", page.document.getJSONArray("actions").getJSONObject(0).getString("target"));
        assertEquals(before, source.toString());
    }

    @Test public void mixedFencesAndNestedPalettesOfferIndependentLightAndDarkDrafts() throws Exception {
        String mixed = "---\nname: Ocean\n---\n## Color\n```yaml\ncolors:\n  primary: '#09F'\n"
                + "  light:\n    surface: '#FFF'\n    on-surface: black\n"
                + "  dark:\n    surface: '#111'\n    on-surface: 'rgb(255, 204, 17)'\n```\n"
                + "## Spacing\n```yaml\nspacing:\n  sm:\n    gutter: 1.5em\n```\n"
                + "```js\ncolors:\n  primary: '#F00'\n```\n";
        List<StudioStitch.Page> pages = read(mixed);
        assertEquals(2, pages.size());
        assertTrue(pages.get(0).name.contains("浅色"));
        assertTrue(pages.get(1).name.contains("深色"));
        assertEquals("#FFFFFF", root(pages.get(0)).getString("background"));
        assertEquals("#111111", root(pages.get(1)).getString("background"));
        assertEquals("#FFCC11", item(pages.get(1), 0).getString("color"));
        assertEquals("#0099FF", item(pages.get(0), 1).getString("color"));
        assertEquals(24, root(pages.get(1)).getInt("padding"));
        item(pages.get(0), 1).put("text", "改");
        assertEquals("模拟检测", item(pages.get(1), 1).getString("text"));
    }

    @Test public void unsupportedAndCyclicDesignTokensRejectClearly() throws Exception {
        for (String data : new String[]{
                "plain text", "---\nname: bare\n---", "---\ncolors:\n  primary: red\n",
                "---\ncolors:\n  primary: '{colors.b}'\n  b: '{colors.primary}'\n---",
                "---\ncolors:\n  primary: '{colors.unknown}'\n---",
                "---\ncolors:\n  primary: '#111111'\n  primary: '#333333'\n---"}) {
            assertThrows(IllegalArgumentException.class, () -> read(data));
        }
        assertEquals("#123456", item(read("# Colors\n- **Primary (#123456):** Accent").get(0), 1).getString("color"));
        assertEquals("#102030", item(read("- Primary #102030").get(0), 1).getString("color"));
        StudioStitch.Page skipped = read("colors: {primary: not-a-color, background: #abc}").get(0);
        assertEquals("#AABBCC", root(skipped).getString("background"));
        assertTrue(skipped.summary.contains("colors.primary"));
    }

    @Test public void bareYamlAndInlineTokensAcceptShortRolesWithoutLosingReferences() throws Exception {
        String yaml = "colors:\n  brand:\n    $value: '#1ad'\n  text: '{colors.brand}'\n"
                + "typography:\n  body: 17sp\n  button: {fontSize: 14px}\nspacing: {base: 22dp}";
        StudioStitch.Page page = read(yaml).get(0);
        assertEquals("#11AADD", item(page, 0).getString("color"));
        assertEquals("#11AADD", item(page, 1).getString("color"));
        assertEquals(17, item(page, 0).getInt("size"));
        assertEquals(14, item(page, 1).getInt("size"));
        assertEquals(22, root(page).getInt("padding"));
        assertFalse(page.summary.contains("未应用"));
    }

    @Test public void markdownHeadingsTablesAndBulletListsIgnoreCodeAndUnknownSections() throws Exception {
        String md = "# My app\n## 1. Colors\n| Role | Value |\n|---|---|\n"
                + "| Primary | `#0088CC` |\n- **On Surface**: `#222`\n"
                + "## Typography\n- **Body:** 1.25rem (regular)\n| Button | 13sp |\n"
                + "## Spacing\n- md: 20dp\n## Notes\nmd: 34dp\n```js\ncolors:\n  primary: '#f11'\n```";
        StudioStitch.Page page = read(md).get(0);
        assertEquals("#222222", item(page, 0).getString("color"));
        assertEquals("#0088CC", item(page, 1).getString("color"));
        assertEquals(20, item(page, 0).getInt("size"));
        assertEquals(13, item(page, 1).getInt("size"));
        assertEquals(20, root(page).getInt("padding"));
    }

    @Test public void rejectedAndSkippedStylesNameKeysWithoutEchoingPayloads() throws Exception {
        String input = "colors:\n  custom: 'secret text'\ntypography:\n  title:\n    fontSize: 24px\nspacing:\n  tiny: 3dp";
        String message = assertThrows(IllegalArgumentException.class, () -> read(input)).getMessage();
        for (String key : new String[]{"colors.custom", "typography.title.fontsize", "spacing.tiny",
                "colors.primary", "typography.body.fontSize", "spacing.md"}) assertTrue(message, message.contains(key));
        assertFalse(message.contains("secret text"));
        StudioStitch.Page page = read(input + "\n  md: 21dp").get(0);
        assertEquals(21, root(page).getInt("padding"));
        assertTrue(page.summary, page.summary.contains("colors.custom"));
        assertFalse(page.summary.contains("secret text"));
        assertFalse(page.summary.contains("spacing.md"));
    }

    @Test public void v2KeepsPageGeometryAndReportsUnusedSpacing() throws Exception {
        JSONObject original = StudioV2.sample();
        String md = "colors.primary: '#0088CC'\nspacing.md: 40dp";
        StudioStitch.Page page = StudioStitch.read(new ByteArrayInputStream(md.getBytes(StandardCharsets.UTF_8)), original).get(0);
        assertEquals("#0088CC", StudioV2.find(page.document, "run").getString("background"));
        assertEquals(StudioV2.find(original, "run").getInt("x"), StudioV2.find(page.document, "run").getInt("x"));
        assertTrue(page.summary.contains("未应用 spacing"));
    }

    @Test public void htmlIsStaticAndOnlyGeneratesLocalDemoActions() throws Exception {
        String html = "<html><head><script>bad()</script></head><body class='p-4 bg-[#F0F0F0]'>"
                + "<script>doNotRun()</script><style>p {}</style><iframe src='https://invalid'></iframe>"
                + "<p hidden>secret</p><div style='display: none'>secret</div><span class='sr-only'>secret</span>"
                + "<input type=password value=secret><textarea>secret</textarea>"
                + "<h1 class='text-xl'>Hello &amp; Android</h1><p style='font-size:18px;color:#1A2B3C'>你好</p>"
                + "<button onclick='bad()'><span class='material-symbols-outlined'>alarm</span>提交</button>"
                + "<button>关闭</button></body></html>";
        StudioStitch.Page page = read(html).get(0);
        assertEquals("code.html", page.name);
        assertEquals("#F0F0F0", root(page).getString("background"));
        assertEquals("Hello & Android", item(page, 0).getString("text"));
        assertEquals(20, item(page, 0).getInt("size"));
        assertEquals(18, item(page, 1).getInt("size"));
        assertEquals("#1A2B3C", item(page, 1).getString("color"));
        assertEquals("提交", item(page, 2).getString("text"));
        JSONArray actions = page.document.getJSONArray("actions");
        assertEquals("setText", actions.getJSONObject(0).getString("type"));
        assertEquals("close", actions.getJSONObject(1).getString("type"));
        assertEquals("result", item(page, 4).getString("id"));
        for (String excluded : new String[]{"bad()", "doNotRun", "https:", "secret", "alarm"})
            assertFalse(page.document.toString(), page.document.toString().contains(excluded));
    }

    @Test public void zipFindsNearestStyleEvenWhenStyleComesAfterHtml() throws Exception {
        List<StudioStitch.Page> pages = read(zip("项目/首页/code.html", HTML, "项目/首页/screen.png", "image",
                "项目/设置/CODE.HTML", HTML, "项目/设置/DESIGN.md", DESIGN.replace("1357AB", "204010"),
                "项目/DESIGN.md", DESIGN));
        assertEquals(4, pages.size());
        assertEquals("项目/首页/code.html", pages.get(0).name);
        assertEquals("项目/设置/CODE.HTML", pages.get(1).name);
        assertEquals("#1357AB", item(pages.get(0), 1).getString("color"));
        assertEquals("#204010", item(pages.get(1), 1).getString("color"));
        assertEquals(20, root(pages.get(1)).getInt("padding"));
        assertEquals(28, item(pages.get(1), 0).getInt("size"));
        for (StudioStitch.Page p : pages) StudioDocument.validate(p.document);
    }

    @Test public void malformedZipOversizeAndMissingTextReject() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> read(zip("screen.png", "image")));
        assertThrows(IllegalArgumentException.class, () -> read("<script>alert()</script>"));
        assertThrows(IllegalArgumentException.class, () -> read(new byte[]{-1, -2}));
        assertThrows(IOException.class, () -> read(zip("../code.html", HTML)));
        assertThrows(IOException.class, () -> read(new byte[512 * 1024 + 1]));
        char[] big = new char[512 * 1024 + 1];
        Arrays.fill(big, 'x');
        assertThrows(IOException.class, () -> read(zip("code.html", new String(big))));
        String[] entries = new String[66];
        for (int i = 0; i < entries.length; i += 2) {
            entries[i] = i + "/code.html";
            entries[i + 1] = HTML;
        }
        assertThrows(IOException.class, () -> read(zip(entries)));
    }

    @Test public void longAndNumerousElementsAreBoundedAndAnnounced() throws Exception {
        char[] longLabel = new char[520];
        Arrays.fill(longLabel, '字');
        StringBuilder html = new StringBuilder("<button>").append(longLabel).append("</button>");
        for (int i = 0; i < 30; i++) html.append("<div>item</div>");
        StudioStitch.Page page = read(html.toString()).get(0);
        assertEquals(24, root(page).getJSONArray("children").length());
        assertTrue(page.summary.contains("省略"));
        assertTrue(page.summary.contains("截短"));
        StudioDocument.validate(page.document);
    }
}
