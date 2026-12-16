package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;
import static org.junit.Assert.*;

public class StudioExportDiagnosticsTest {
    private static JSONObject button(String id, int x, int width, int height) {
        return obj("type", "button", "id", id, "x", x, "y", 24, "width", width,
                "height", height, "text", "打开");
    }

    private static JSONObject page(String id, JSONArray children) {
        return obj("id", id, "name", id, "width", 340, "height", 560, "background", "#FFFFFF",
                "children", children);
    }

    private static JSONObject draft(JSONObject... pages) {
        JSONArray array = new JSONArray();
        for (JSONObject page : pages) array.put(page);
        return obj("version", 2, "pages", array);
    }

    private static JSONObject inspect(String action, JSONObject doc, int width) {
        return StudioBridge.call(null, obj("action", action, "document", doc, "pageId", "mine", "widthDp", width));
    }

    @Test public void firstChunkMatchesValidateAndPreviewAndAllChunksReassemble() throws Exception {
        JSONObject doc = draft(page("mine", new JSONArray().put(button("a", 196, 112, 50))
                .put(button("b", 260, 152, 38))));
        JSONObject checked = inspect("validate", doc, 340);
        assertTrue(checked.getBoolean("valid"));
        assertFalse(checked.getBoolean("layoutOk"));
        JSONArray issues = checked.getJSONArray("warnings");
        assertEquals(3, issues.length());
        assertEquals(issues.toString(), inspect("preview", doc, 340).getJSONArray("warnings").toString());
        String code = "a🌊b文本";
        StringBuilder joined = new StringBuilder();
        int offset = 0;
        while (true) {
            JSONObject part = StudioBridge.componentSlice(code, "rhino", offset, 1, doc, "mine", 0);
            assertEquals("mine", part.getString("pageId"));
            assertEquals("page", part.getString("layoutScope"));
            assertEquals(340, part.getInt("widthDp"));
            assertEquals("scale", part.getString("widthMode"));
            assertFalse(part.getBoolean("layoutOk"));
            assertFalse(part.getBoolean("written"));
            assertEquals("component", part.getString("mode"));
            if (offset == 0) {
                assertEquals(issues.toString(), part.getJSONArray("warnings").toString());
            } else {
                assertFalse(part.has("warnings"));
                assertEquals(0, part.getInt("warningsOffset"));
            }
            assertEquals(joined.length(), part.getInt("offset"));
            joined.append(part.getString("code"));
            if (part.isNull("nextOffset")) break;
            int next = part.getInt("nextOffset");
            assertTrue(next > offset);
            assertEquals(joined.length(), next);
            offset = next;
        }
        assertEquals(code, joined.toString());
    }

    @Test public void selectedPageIsIndependentOfOtherPagesAndWarningLimit() throws Exception {
        JSONArray noisy = new JSONArray();
        for (int i = 0; i < 14; i++) noisy.put(button("item" + i, 0, 90, 48));
        JSONObject doc = draft(page("other", noisy), page("mine", new JSONArray()
                .put(button("ok", 0, 90, 48))
                .put(button("allowed", 0, 90, 48).put("allowOverlap", true))
                .put(button("hidden", 320, 90, 48).put("hidden", true))));
        JSONObject all = StudioBridge.call(null, obj("action", "validate", "document", doc));
        assertEquals("document", all.getString("layoutScope"));
        assertTrue(all.getJSONArray("warnings").getJSONObject(63).getBoolean("truncated"));
        assertTrue(inspect("preview", doc, 340).getBoolean("layoutOk"));
        assertTrue(inspect("validate", doc, 340).getBoolean("layoutOk"));
        JSONObject part = StudioBridge.componentSlice("test", "quickjs", 0, 8, doc, "mine", 0);
        assertTrue(part.getBoolean("layoutOk"));
        assertEquals(0, part.getJSONArray("warnings").length());
        StudioV2.find(doc, "hidden").put("hidden", false);
        JSONArray issues = inspect("validate", doc, 340).getJSONArray("warnings");
        assertEquals(1, issues.length());
        assertEquals("hidden", issues.getJSONObject(0).getString("id"));
        assertThrows(IllegalArgumentException.class, () -> StudioBridge.call(null,
                obj("action", "validate", "document", doc, "pageId", "ok")));
    }

    @Test public void flowDiagnosticsUseSelectedWidthWithoutMutatingDesign() throws Exception {
        JSONObject doc = draft(page("mine", new JSONArray().put(button("action", 0, 300, 48)))
                .put("layout", "column"));
        String before = doc.toString();
        assertTrue(inspect("validate", doc, 340).getBoolean("layoutOk"));
        JSONObject part = StudioBridge.componentSlice("test", "node", 0, 8, doc, "mine", 280);
        assertEquals("reflow", part.getString("widthMode"));
        assertEquals(280, part.getInt("widthDp"));
        assertFalse(part.getBoolean("layoutOk"));
        String issues = part.getJSONArray("warnings").toString();
        assertEquals(issues, inspect("validate", doc, 280).getJSONArray("warnings").toString());
        assertEquals(issues, inspect("preview", doc, 280).getJSONArray("warnings").toString());
        assertEquals(before, doc.toString());
    }

    @Test public void explicitWidthFitModeIsReflowEvenForAbsoluteLayout() throws Exception {
        JSONObject doc = draft(page("mine", new JSONArray().put(button("a", 0, 300, 48))));
        StudioV2.find(doc, "mine").put("fitMode", "width");
        for (JSONObject result : new JSONObject[]{
                inspect("validate", doc, 280), inspect("preview", doc, 280),
                StudioBridge.componentSlice("test", "node", 0, 8, doc, "mine", 280)}) {
            assertEquals("width", result.getString("fitMode"));
            assertEquals("reflow", result.getString("widthMode"));
        }
        StudioV2.find(doc, "mine").put("fitMode", "proportional");
        JSONObject scale = inspect("preview", doc, 280);
        assertEquals("proportional", scale.getString("fitMode"));
        assertEquals("scale", scale.getString("widthMode"));
    }
}
