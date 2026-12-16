package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;
import static com.jdkshen.aijspro.ui.editor.StudioV2.find;
import static org.junit.Assert.*;

public class StudioRepeatHeightTest {
    private static JSONObject draft(boolean auto, int gap) {
        JSONObject child = obj("id", "title", "type", "text", "x", 0, "y", 0,
                "width", 72, "height", 24, "text", "{{index}}");
        JSONObject row = obj("id", "tile", "type", "group", "x", 16, "y", 216, "width", 320,
                "height", 200, "autoHeight", auto, "repeat", obj("count", 3, "gap", gap),
                "children", new JSONArray().put(child));
        return obj("version", 2, "pages", new JSONArray().put(obj("id", "home", "name", "列表",
                "width", 360, "height", 480, "layout", "absolute", "background", "#FFFFFF",
                "children", new JSONArray().put(row))));
    }

    private static void tops(JSONObject result, int... values) throws Exception {
        for (int i = 0; i < values.length; i++)
            assertEquals("tile_" + i, values[i], find(result, "tile_" + i).getInt("y"));
    }

    @Test public void measuredRowsUseOneAnchorAndDoNotMoveAnIndependentSibling() throws Exception {
        JSONObject doc = draft(true, 4);
        find(doc, "home").getJSONArray("children").put(obj("id", "note_3", "type", "text",
                "x", 16, "y", 340, "width", 100, "height", 24, "text", "备注"));
        for (String mode : new String[]{"auto", "width", "proportional"}) {
            find(doc, "home").put("fitMode", mode);
            String original = doc.toString();
            JSONObject page = StudioLayout.resolve(doc, 360);
            tops(page, 216, 244, 272);
            assertEquals(340, find(page, "note_3").getInt("y"));
            assertEquals(0, StudioLayout.warnings(page).length());
            JSONObject table = StudioBridge.call(null, obj("action", "preview", "document", doc));
            assertTrue(table.toString(), table.getBoolean("layoutOk"));
            assertEquals(244, table.getJSONArray("preview").getJSONObject(2).getInt("y"));
            JSONObject narrow = StudioLayout.resolve(doc, 280);
            if ("proportional".equals(mode)) tops(narrow, 168, 190, 212);
            else tops(narrow, 216, 244, 272);
            assertEquals(original, doc.toString());
        }
    }

    @Test public void proportionalChildrenShareTheAbsoluteEdgesOfEachMeasuredRow() throws Exception {
        JSONObject doc = draft(true, 4);
        find(doc, "home").put("fitMode", "proportional");
        JSONObject scaled = StudioLayout.resolve(doc, 280);
        tops(scaled, 168, 190, 212);
        for (int i = 0; i < 3; i++) {
            String id = "tile_" + i;
            assertEquals(find(scaled, id).getInt("height"), find(scaled, id + "_title").getInt("height"));
        }
        assertEquals(0, StudioLayout.warnings(scaled).length());
        find(doc, "tile").put("paddingTop", 3).put("paddingBottom", 5);
        assertEquals(0, StudioLayout.warnings(StudioLayout.resolve(doc, 280)).length());
    }

    @Test public void trueFixedOverflowIsReportedOnceIncludingOneDp() throws Exception {
        JSONObject doc = draft(false, 0);
        JSONObject page = StudioLayout.resolve(doc, 360);
        tops(page, 216, 416, 616);
        JSONArray warnings = StudioLayout.warnings(page);
        assertEquals(1, warnings.length());
        JSONObject w = warnings.getJSONObject(0);
        assertEquals("OUT_OF_BOUNDS", w.getString("code"));
        assertEquals("home", w.getString("parentId"));
        assertEquals("tile_1", w.getString("id"));
        assertEquals("tile_2", w.getString("lastId"));
        assertEquals(200, w.getInt("fixedRowHeight"));
        assertEquals(336, w.getInt("overflowBottom"));
        find(doc, "home").put("height", 815);
        JSONObject valid = StudioBridge.call(null, obj("action", "validate", "document", doc, "pageId", "home"));
        assertFalse(valid.getBoolean("layoutOk"));
        assertEquals(1, valid.getJSONArray("warnings").getJSONObject(0).getInt("overflowBottom"));
        find(doc, "tile").put("height", 24).getJSONObject("repeat").put("gap", 4);
        tops(StudioLayout.resolve(doc, 0), 216, 244, 272);
    }

    @Test public void symbolMeasuresAtCurrentWidthAndPreviewDataReflowsAfterExpansion() throws Exception {
        JSONObject doc = draft(true, 4);
        JSONObject template = find(doc, "tile");
        template.remove("repeat");
        template.remove("id");
        template.put("paddingLeft", 12).put("paddingRight", 12).put("paddingTop", 3).put("paddingBottom", 5);
        template.getJSONArray("children").getJSONObject(0).put("fillWidth", true).put("autoHeight", true)
                .put("text", "{{item}}").put("size", 16);
        String longText = "一二三四五六七八九十一二三四五六";
        JSONArray data = new JSONArray().put("短").put(longText).put("末");
        doc.put("symbols", obj("entry", template));
        find(doc, "home").getJSONArray("children").put(0, obj("id", "tile", "symbol", "entry",
                "x", 16, "y", 216, "repeat", obj("gap", 4, "data", data)));
        JSONObject wide = StudioLayout.resolve(doc, 360);
        tops(wide, 216, 251, 286);
        JSONObject narrow = StudioLayout.resolve(doc, 280);
        tops(narrow, 216, 251, 309);
        assertEquals(54, find(narrow, "tile_1").getInt("height"));
        JSONObject expanded = StudioPatterns.expand(doc);
        StudioPreviewData preview = new StudioPreviewData(expanded,
                obj("widthDp", 280, "data", obj("tile_0_title", longText)));
        tops(preview.design.doc, 216, 274, 332);
        assertEquals("短", find(expanded, "tile_0_title").getString("text"));
        assertEquals(0, StudioLayout.warnings(preview.design.doc).length());
    }

    @Test public void placeholderDoesNotLimitCountAndColumnsAndRowsKeepTheirAxes() throws Exception {
        JSONObject doc = draft(true, 4);
        JSONObject tile = find(doc, "tile").put("height", 2400);
        tops(StudioLayout.resolve(doc, 0), 216, 244, 272);
        find(doc, "home").put("layout", "column");
        tops(StudioLayout.resolve(doc, 0), 0, 28, 56);
        find(doc, "home").put("layout", "absolute");
        tile.put("width", 88).getJSONObject("repeat").put("direction", "row");
        JSONObject horizontal = StudioLayout.resolve(doc, 0);
        tops(horizontal, 216, 216, 216);
        assertEquals(108, find(horizontal, "tile_1").getInt("x"));
        assertEquals(200, find(horizontal, "tile_2").getInt("x"));
    }

    @Test public void exportedStackCanRemeasureWithoutReplacingAnyControl() throws Exception {
        JSONObject doc = draft(true, 4);
        for (boolean nativeMaterial : new boolean[]{true, false}) {
            JSONObject component = StudioV2Exporter.componentPayload(doc, nativeMaterial, "home", 280);
            String xml = component.getString("xml");
            assertTrue(xml, xml.contains("<vertical w=\"*\" h=\"auto\" marginTop=\"216\">"));
            assertTrue(xml, xml.contains("h=\"auto\" marginLeft=\"~x16~\" marginTop=\"4\" id=\"studio_tile_1\""));
            assertEquals(6, component.getJSONArray("items").length());
            assertEquals(16, component.getJSONArray("items").getJSONObject(2).getJSONObject("fit").getInt("x"));
            assertTrue(StudioV2Exporter.panelSource(doc, nativeMaterial).contains("studio_tile_2_title"));
        }
        String fixed = StudioV2Exporter.componentPayload(draft(false, 4), false, "home", 360).getString("xml");
        assertFalse(fixed, fixed.contains("<vertical"));
        assertTrue(fixed, fixed.contains("marginTop=\"420\""));
    }

    @Test public void editingAndDetachingALaterRowUseItsMeasuredTop() throws Exception {
        JSONObject doc = draft(true, 4);
        StudioDesign design = new StudioDesign(doc);
        design.update(design.find("tile_1"), obj("y", 254));
        assertEquals(226, find(design.doc, "tile").getInt("y"));
        JSONObject detached = StudioV2.edit(design.doc, obj("op", "detach", "id", "tile"));
        StudioDesign layers = new StudioDesign(detached);
        assertEquals(226, layers.find("tile_0").top);
        assertEquals(254, layers.find("tile_1").top);
        assertEquals(282, layers.find("tile_2").top);
        assertFalse(layers.linked(layers.find("tile_1")));
        assertTrue(design.hasAutoStack("tile"));
        assertFalse(layers.hasAutoStack("tile"));
        tops(StudioV2.edit(design.doc, obj("op", "detach", "id", "tile", "fixed", true)), 226, 254, 282);
        assertEquals(216, find(doc, "tile").getInt("y"));
    }
}
