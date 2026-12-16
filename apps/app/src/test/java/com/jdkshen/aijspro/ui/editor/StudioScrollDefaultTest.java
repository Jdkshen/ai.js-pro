package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;
import org.junit.Test;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;
import static org.junit.Assert.*;

/** A missing v2 page scroll flag means no vertical scroll, matching layout, preview, diagnostics and export. */
public class StudioScrollDefaultTest {
    private static String xml(String script) throws Exception {
        String prefix = "\npanel.xml = ";
        return (String) new JSONTokener(script.substring(script.indexOf(prefix) + prefix.length())).nextValue();
    }

    private static JSONObject inspect(String action, JSONObject doc, int width) {
        return StudioBridge.call(null, obj("action", action, "document", doc, "pageId", "mine", "widthDp", width));
    }

    private static JSONObject issue(JSONArray warnings, String id, String code) throws Exception {
        for (int i = 0; i < warnings.length(); i++) {
            JSONObject w = warnings.getJSONObject(i);
            if (id.equals(w.optString("id")) && code.equals(w.optString("code"))) return w;
        }
        return null;
    }

    @Test public void omittedScrollOverflowAgreesBetweenDiagnosticsAndExports() throws Exception {
        JSONObject doc = obj("version", 2, "pages", new JSONArray().put(
                obj("id", "mine", "name", "我的", "width", 340, "height", 300, "background", "#FFFFFF",
                        "layout", "column", "children", new JSONArray()
                                .put(obj("id", "a", "type", "text", "x", 0, "y", 0, "width", 328,
                                        "height", 200, "text", "第一段"))
                                .put(obj("id", "b", "type", "text", "x", 0, "y", 200, "width", 328,
                                        "height", 200, "text", "第二段")))));
        String source = doc.toString();
        JSONObject resolved = StudioLayout.resolve(doc, 0);
        JSONObject page = StudioV2.find(resolved, "mine");
        assertFalse(page.has("contentHeight"));
        assertEquals(300, page.getInt("height"));
        assertEquals(200, StudioV2.find(resolved, "b").getInt("y"));
        JSONArray all = StudioLayout.warnings(resolved);
        assertNotNull(issue(all, "b", "OUT_OF_BOUNDS"));
        assertEquals(all.toString(), inspect("validate", doc, 340).getJSONArray("warnings").toString());
        assertEquals(all.toString(), inspect("preview", doc, 340).getJSONArray("warnings").toString());

        JSONObject payload = StudioV2Exporter.componentPayload(doc, false, "mine", 340);
        String component = payload.getString("xml");
        assertTrue(component.startsWith("<frame w=\"*\" h=\"*\" id=\"studio_mine\""));
        assertFalse(component.contains("<scroll"));
        assertTrue(component.contains("<vertical w=\"*\" h=\"300\">"));
        assertEquals(340, payload.getInt("width"));
        assertEquals("width", payload.getString("fitMode"));

        String panel = xml(StudioV2Exporter.panelSource(doc, false));
        assertFalse(panel.contains("<scroll"));
        assertTrue(panel.contains("<frame w=\"*\" h=\"*\" id=\"studio_mine\""));
        assertTrue(panel.contains("<vertical w=\"*\" h=\"300\">"));
        assertEquals(source, doc.toString());

        // An explicit scroll still produces the scrolling container and no overflow warning.
        StudioV2.find(doc, "mine").put("scroll", true);
        JSONObject scrolling = StudioLayout.resolve(doc, 0);
        assertEquals(400, StudioV2.find(scrolling, "mine").getInt("contentHeight"));
        assertEquals(0, StudioLayout.warnings(scrolling).length());
        assertTrue(StudioV2Exporter.componentPayload(doc, false, "mine", 340).getString("xml")
                .startsWith("<scroll"));
        assertTrue(StudioV2Exporter.panelSource(doc, false).contains("<scroll"));
    }

    @Test public void omittedScrollAutoHeightAgreesBetweenDiagnosticsAndExports() throws Exception {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 40; i++) text.append("很长的标题文字");
        JSONObject heading = obj("id", "heading", "type", "text", "x", 0, "y", 0, "width", 324,
                "height", 24, "size", 18, "autoHeight", true, "text", text.toString());
        JSONObject detail = obj("id", "detail", "type", "text", "x", 0, "y", 32, "width", 324,
                "height", 32, "text", "点开文章阅读全文");
        JSONObject doc = obj("version", 2, "pages", new JSONArray().put(
                obj("id", "mine", "name", "阅读", "width", 360, "height", 320, "layout", "column",
                        "gap", 8, "background", "#FFFFFF", "padding", 12, "paddingLeft", 20,
                        "paddingRight", 16, "children", new JSONArray().put(heading).put(detail))));
        JSONObject resolved = StudioLayout.resolve(doc, 0);
        JSONObject page = StudioV2.find(resolved, "mine");
        assertFalse(page.has("contentHeight"));
        assertEquals(320, page.getInt("height"));
        assertEquals(416, StudioV2.find(resolved, "heading").getInt("height"));
        assertEquals(424, StudioV2.find(resolved, "detail").getInt("y"));
        JSONArray all = StudioLayout.warnings(resolved);
        assertEquals(2, all.length());
        assertNotNull(issue(all, "heading", "OUT_OF_BOUNDS"));
        assertNotNull(issue(all, "detail", "OUT_OF_BOUNDS"));
        assertEquals(all.toString(), inspect("validate", doc, 360).getJSONArray("warnings").toString());
        assertEquals(all.toString(), inspect("preview", doc, 360).getJSONArray("warnings").toString());

        JSONObject payload = StudioV2Exporter.componentPayload(doc, false, "mine", 360);
        String component = payload.getString("xml");
        assertFalse(component.contains("<scroll"));
        assertEquals("width", payload.getString("fitMode"));
        assertTrue(component.contains("<text w=\"324\" h=\"auto\" id=\"studio_heading\""));
        assertTrue(component.contains("<vertical w=\"*\" h=\"320\""));
        String panel = xml(StudioV2Exporter.panelSource(doc, false));
        assertFalse(panel.contains("<scroll"));
        assertTrue(panel.contains("id=\"studio_heading\""));
        assertTrue(panel.contains("<vertical w=\"*\" h=\"320\""));
    }
}
