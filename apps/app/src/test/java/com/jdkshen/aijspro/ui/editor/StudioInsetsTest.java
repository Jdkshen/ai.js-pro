package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;
import static com.jdkshen.aijspro.ui.editor.StudioV2.find;
import static org.junit.Assert.*;

public class StudioInsetsTest {
    private static JSONObject draft() {
        JSONObject title = obj("id", "title", "type", "text", "x", 0, "y", 0, "width", 280,
                "height", 24, "size", 16, "text", "第一行\n第二行\n第三行", "fillWidth", true,
                "padding", 2, "paddingTop", 3, "paddingBottom", 5, "autoHeight", true, "maxLines", 2);
        JSONObject next = obj("id", "next", "type", "text", "x", 0, "y", 0, "width", 100,
                "height", 24, "text", "末项");
        JSONObject box = obj("id", "panel", "type", "card", "x", 8, "y", 12, "width", 280,
                "height", 120, "layout", "column", "padding", 8, "paddingLeft", 16, "paddingBottom", 4,
                "autoHeight", true, "gap", 5, "children", new JSONArray().put(title).put(next));
        JSONObject page = obj("id", "home", "name", "主页", "width", 340, "height", 480, "background", "#FFFFFF",
                "paddingLeft", 10, "paddingTop", 20, "paddingRight", 30, "paddingBottom", 40,
                "children", new JSONArray().put(box));
        return obj("version", 2, "pages", new JSONArray().put(page));
    }

    @Test public void previewBoardAndFitUseSameContentBounds() throws Exception {
        JSONObject doc = draft();
        StudioDesign design = new StudioDesign(doc);
        assertEquals(34, design.find("title").left);
        assertEquals(40, design.find("title").top);
        assertEquals(256, design.find("title").w());
        assertEquals(54, design.find("title").h());
        assertEquals(95, design.find("panel").h());
        assertEquals(99, design.find("next").top);
        JSONObject preview = StudioBridge.call(null, obj("action", "preview", "document", doc));
        JSONObject title = preview.getJSONArray("preview").getJSONObject(1);
        assertEquals(34, title.getInt("absoluteX"));
        assertEquals(40, title.getInt("absoluteY"));
        assertEquals(2, title.getInt("maxLines"));
        assertEquals("end", title.getString("ellipsize"));
        assertTrue(preview.getBoolean("layoutOk"));
        JSONObject narrow = StudioLayout.resolve(doc, 280);
        assertEquals(200, find(narrow, "title").getInt("width")); // 280 * (240 / 300) - 24
        assertEquals(0, StudioLayout.warnings(narrow).length());
        find(doc, "panel").put("y", 326);
        JSONObject warning = StudioLayout.warnings(StudioLayout.resolve(doc, 0)).getJSONObject(0);
        assertEquals(421, warning.getInt("bottom"));
        assertEquals(420, warning.getInt("availableHeight"));
    }

    @Test public void emitFourSidesWithoutConflictingShorthandAndUseContentWidthForHost() throws Exception {
        JSONObject doc = draft();
        for (boolean node : new boolean[]{false,true}) {
            JSONObject component = StudioV2Exporter.componentPayload(doc, node, "home", 280);
            String xml = component.getString("xml");
            assertTrue(xml.contains("paddingLeft=\"16\" paddingTop=\"8\" paddingRight=\"8\" paddingBottom=\"4\""));
            assertTrue(xml.contains("paddingLeft=\"2\" paddingTop=\"3\" paddingRight=\"2\" paddingBottom=\"5\""));
            assertFalse(xml.contains(" padding=\""));
            assertTrue(xml.contains("maxLines=\"2\" ellipsize=\"end\""));
            assertTrue(xml.contains("maxLines=\"1\" ellipsize=\"end\""));
            assertEquals(300, component.getJSONArray("items").getJSONObject(0).getJSONObject("fit").getInt("base"));
            String standalone = StudioV2Exporter.panelSource(doc, node, false);
            assertTrue(standalone.contains("maxLines=\\\"2\\\" ellipsize=\\\"end\\\""));
        }
    }

    @Test public void lineCapUsesTextContentBoxAndCanBeCleared() throws Exception {
        JSONObject doc = draft();
        find(doc, "title").put("autoHeight", false).put("height", 46).put("ellipsize", "none");
        JSONObject changed = StudioV2Exporter.componentPayload(doc, false, "home", 320);
        String xml = changed.getString("xml");
        String title = xml.substring(xml.indexOf("id=\"studio_title\""));
        title = title.substring(0, title.indexOf("/>"));
        assertTrue(title.contains("maxLines=\"1\""));
        assertFalse(title.contains("ellipsize"));
        JSONObject edited = StudioV2.edit(doc, obj("op", "update", "id", "title", "props",
                obj("maxLines", JSONObject.NULL, "autoHeight", true, "paddingTop", JSONObject.NULL)));
        assertEquals(76, find(StudioLayout.resolve(edited, 0), "title").getInt("height"));
        assertEquals(3, find(doc, "title").getInt("paddingTop"));
    }

    @Test public void invalidSidesAndPoliciesReportIndependentPaths() throws Exception {
        JSONObject doc = draft();
        find(doc, "home").put("paddingRight", -1);
        find(doc, "panel").put("paddingLeft", 98).put("maxLines", 2);
        find(doc, "title").put("maxLines", 0).put("ellipsize", "marquee");
        JSONArray errors = assertThrows(StudioV2.ValidationException.class, () -> StudioV2.validate(doc)).errors();
        assertEquals(5, errors.length());
        assertTrue(errors.toString().contains("pages[0].children[0].children[0].ellipsize"));
        assertTrue(errors.toString().contains("pages[0].paddingRight"));
    }

    @Test public void legacyRewriteRejectsNewAttributesAsOneBatch() throws Exception {
        String source = "\"ui\";ui.layout(<frame><text id=\"title\" text=\"旧文字\"/></frame>);";
        JSONObject doc = StudioBridge.call(null, obj("action", "import_script", "source", source, "version", 2))
                .getJSONObject("document");
        find(doc, "title").put("maxLines", 2).put("text", "新文字").put("paddingLeft", 12);
        String message = assertThrows(IllegalArgumentException.class, () -> StudioBridge.call(null,
                obj("action", "rewrite_script", "source", source, "document", doc))).getMessage();
        assertTrue(message.contains("title.maxLines"));
        assertTrue(message.contains("title.paddingLeft"));
    }
}
