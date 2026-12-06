package com.jdkshen.aijspro.ui.explorer;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MarkdownPreviewRendererTest {
    @Test
    public void rendersMarkdownDocument() {
        String html = MarkdownPreviewRenderer.render("# Guide\n\n正文 **重点**\n\n"
                + "- 一个条目\n\n| 项目 | 结果 |\n| --- | --- |\n| 支持 | 通过 |\n\n"
                + "```js\nconsole.log(1 < 2);\n```\n\n[目录](#guide)").body;

        assertTrue(html.contains("<h1 id=\"guide\">Guide</h1>"));
        assertTrue(html.contains("正文 <strong>重点</strong>"));
        assertTrue(html.contains("<li>一个条目</li>"));
        assertTrue(html.contains("<th>项目</th>"));
        assertTrue(html.contains("<td>通过</td>"));
        assertTrue(html.contains("<pre><code class=\"language-js\">console.log(1 &lt; 2);"));
        assertTrue(html.contains("href=\"#guide\""));
    }

    @Test
    public void escapesUserHtmlAndDropsEmbeddedOrUnsafeUrls() {
        String html = MarkdownPreviewRenderer.render("<script>alert(1)</script>\n\n"
                + "[浏览](https://example.invalid) [本地](file:///data/test) [命令](javascript:alert%281%29)\n\n"
                + "![图片](https://example.invalid/banner.png)").body;

        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"));
        assertTrue(html.contains("href=\"https://example.invalid\""));
        assertTrue(html.contains("alt=\"图片\""));
        assertFalse(html.contains("href=\"file:"));
        assertFalse(html.contains("href=\"javascript:"));
        assertFalse(html.contains("src="));
    }

    @Test
    public void capturesRenderedAnchorsForNestedAndDuplicateHeadings() {
        MarkdownPreviewRenderer.RenderedDocument document = MarkdownPreviewRenderer.render(
                "# 中文标题\n\n## **格式** `code` [链接](https://example.invalid)\n\n"
                + "### Intro\n\n### Intro\n\n### Intro-1\n\n```md\n# 代码里的标题\n```\n\n"
                + "多行\n标题\n---\n");

        assertEquals(6, document.headings.size());
        assertEquals("中文标题", document.headings.get(0).title);
        assertEquals(2, document.headings.get(1).level);
        assertEquals("格式 code 链接", document.headings.get(1).title);
        assertEquals(3, document.headings.get(2).level);
        assertEquals("intro", document.headings.get(2).id);
        assertEquals("intro-1", document.headings.get(3).id);
        assertEquals("多行 标题", document.headings.get(5).title);

        Set<String> anchors = new HashSet<>();
        for (MarkdownPreviewRenderer.Heading heading : document.headings) {
            assertFalse(heading.id.isEmpty());
            assertTrue("Duplicate id " + heading.id, anchors.add(heading.id));
            assertTrue(document.body.contains("<h" + heading.level + " id=\"" + heading.id + "\">"));
        }
        assertTrue(MarkdownPreviewRenderer.render("正文").headings.isEmpty());
    }
}
