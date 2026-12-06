package com.jdkshen.aijspro.ui.explorer;

import com.jdkshen.aijspro.theme.AppThemePalette;

import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.heading.anchor.HeadingAnchorExtension;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.Code;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class MarkdownPreviewRenderer {
    private static final List<Extension> EXTENSIONS = Arrays.asList(
            TablesExtension.create(), HeadingAnchorExtension.builder().build());
    private static final Parser PARSER = Parser.builder().extensions(EXTENSIONS).build();

    private MarkdownPreviewRenderer() {
    }

    static RenderedDocument render(String markdown) {
        List<Heading> headings = new ArrayList<>();
        Set<String> headingIds = new HashSet<>();
        HtmlRenderer html = HtmlRenderer.builder()
                .extensions(EXTENSIONS)
                .escapeHtml(true)
                .attributeProviderFactory(context -> (node, tag, attributes) -> {
                    if (node instanceof org.commonmark.node.Heading) {
                        org.commonmark.node.Heading heading = (org.commonmark.node.Heading) node;
                        // The heading extension already set this id on the rendered element.
                        String base = attributes.get("id");
                        String id = base;
                        // A numbered duplicate can collide with a literal title such as "Intro-1".
                        for (int suffix = 1; !headingIds.add(id); suffix++) {
                            id = base + "-" + suffix;
                        }
                        attributes.put("id", id);
                        headings.add(new Heading(heading.getLevel(), headingTitle(heading), id));
                    } else if ("img".equals(tag)) {
                        attributes.remove("src");
                    } else if ("a".equals(tag) && !isUsableLink(attributes.get("href"))) {
                        attributes.remove("href");
                    }
                })
                .build();
        String body = html.render(PARSER.parse(markdown));
        return new RenderedDocument(body, Collections.unmodifiableList(headings));
    }

    private static String headingTitle(org.commonmark.node.Heading heading) {
        StringBuilder title = new StringBuilder();
        heading.accept(new AbstractVisitor() {
            @Override
            public void visit(Text text) {
                title.append(text.getLiteral());
            }

            @Override
            public void visit(Code code) {
                title.append(code.getLiteral());
            }

            @Override
            public void visit(HtmlInline inline) {
                title.append(inline.getLiteral());
            }

            @Override
            public void visit(SoftLineBreak lineBreak) {
                title.append(' ');
            }

            @Override
            public void visit(HardLineBreak lineBreak) {
                title.append(' ');
            }
        });
        return title.toString().trim();
    }

    static final class RenderedDocument {
        final String body;
        final List<Heading> headings;

        RenderedDocument(String body, List<Heading> headings) {
            this.body = body;
            this.headings = headings;
        }
    }

    static final class Heading {
        final int level;
        final String title;
        final String id;

        Heading(int level, String title, String id) {
            this.level = level;
            this.title = title;
            this.id = id;
        }
    }

    static boolean isWebLink(String destination) {
        if (destination == null) return false;
        try {
            URI url = URI.create(destination);
            return url.getHost() != null && ("http".equalsIgnoreCase(url.getScheme())
                    || "https".equalsIgnoreCase(url.getScheme()));
        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    private static boolean isUsableLink(String destination) {
        return destination != null && (destination.startsWith("#") || isWebLink(destination));
    }

    static String page(String body, AppThemePalette palette) {
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'\">"
                + "<style>:root{color-scheme:" + (palette.isDark ? "dark" : "light")
                + ";--surface:" + color(palette.surfacePrimary)
                + ";--panel:" + color(palette.surfaceSecondary)
                + ";--ink:" + color(palette.textPrimary)
                + ";--muted:" + color(palette.textSecondary)
                + ";--edge:" + color(palette.rowPressed)
                + ";--link:" + color(palette.accent) + "}"
                + "*{box-sizing:border-box}body{margin:0;background:var(--surface);color:var(--ink);"
                + "font:16px/1.65 system-ui,sans-serif;overflow-wrap:anywhere}"
                + "main{max-width:760px;margin:auto;padding:20px clamp(16px,5vw,32px) 40px}"
                + "h1,h2,h3,h4,h5,h6{line-height:1.35;margin:1.35em 0 .5em;font-weight:650;scroll-margin-top:12px}"
                + "main>:first-child{margin-top:0}h1{font-size:1.75em}h2{font-size:1.4em}h3{font-size:1.18em}"
                + "p,ul,ol,pre,blockquote,table{margin:0 0 1em}ul,ol{padding-left:1.5em}"
                + "a[href]{color:var(--link);text-decoration-thickness:1px;text-underline-offset:3px}"
                + "pre,code{font-family:monospace;font-size:.9em;background:var(--panel);border-radius:6px}"
                + "code{padding:.14em .3em}pre{padding:12px 14px;overflow:auto;overflow-wrap:normal}"
                + "pre code{padding:0;font-size:inherit;background:transparent}"
                + "blockquote{padding:4px 0 4px 14px;border-left:3px solid var(--edge);color:var(--muted)}"
                + "blockquote>:last-child{margin-bottom:0}hr{border:0;border-top:1px solid var(--edge);margin:1.4em 0}"
                + "table{display:block;max-width:100%;overflow:auto;border-collapse:collapse}"
                + "th,td{padding:7px 11px;border:1px solid var(--edge);min-width:3em}th{background:var(--panel)}"
                + "</style></head><body><main>" + body + "</main></body></html>";
    }

    private static String color(int color) {
        return String.format(Locale.ROOT, "#%06x", color & 0xFFFFFF);
    }
}
