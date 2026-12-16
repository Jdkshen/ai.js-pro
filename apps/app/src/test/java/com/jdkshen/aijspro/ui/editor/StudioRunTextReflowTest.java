package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;
import static org.junit.Assert.*;

/** The 运行 page must re-measure autoHeight text exactly like the offscreen steps path. */
public class StudioRunTextReflowTest {
    private static final String SHORT = "短标题";
    private static final String LONG;
    static {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 27; i++) text.append("长文字排版重测示例");
        LONG = text.toString();
    }

    private static JSONObject draft() {
        return obj("version", 2, "pages", new JSONArray().put(
                obj("id", "mine", "name", "阅读", "width", 300, "height", 300, "background", "#FFFFFF",
                        "layout", "column", "padding", 12, "gap", 8, "scroll", true,
                        "children", new JSONArray()
                                .put(obj("id", "title", "type", "text", "x", 0, "y", 0, "width", 144,
                                        "height", 24, "size", 15, "autoHeight", true, "text", SHORT))
                                .put(obj("id", "more", "type", "button", "x", 0, "y", 0, "width", 144,
                                        "height", 48, "text", "展开", "action", obj("type", "setText",
                                                "target", "title", "value", LONG)))
                                .put(obj("id", "after", "type", "button", "x", 0, "y", 0, "width", 144,
                                        "height", 48, "text", "下方"))
                                .put(obj("id", "alerts", "type", "switch", "x", 0, "y", 0, "width", 144,
                                        "height", 48, "text", "提醒", "checked", true))
                                .put(obj("id", "name", "type", "input", "x", 0, "y", 0, "width", 144,
                                        "height", 48, "text", "名称", "value", "保留")))));
    }

    @Test public void setTextReflowsAutoHeightLikeOffscreenSteps() throws Exception {
        JSONObject doc = draft();
        String original = doc.toString();
        StudioDesign base = StudioDesign.preview(StudioLayout.resolve(doc, 0));
        int beforeH = base.find("title").h();
        int beforeTop = base.find("after").top;

        // Same path as StudioDevicePreview.click: perform the declared setText, then textChanged.
        StudioPreviewData preview = StudioPreviewData.forRender(doc,
                obj("steps", new JSONArray().put(obj("op", "click", "id", "more"))));
        preview.walk(step -> {
            JSONObject action = step.target.node.optJSONObject("action");
            assertNotNull(action);
            assertEquals("setText", action.getString("type"));
            assertTrue(preview.textChanged(action.getString("target"), action.getString("value")));
            return true;
        });
        int stepTop = preview.design.find("after").top;
        assertEquals(567, preview.design.find("title").h());
        assertTrue(stepTop > beforeTop);

        // StudioWorkspace 运行页 state is the same detached draft + measured design.
        StudioWorkspace.RunText run = new StudioWorkspace.RunText(doc);
        assertEquals(beforeH, run.design.find("title").h());
        assertEquals(beforeTop, run.design.find("after").top);
        assertTrue(run.text("title", LONG));
        assertEquals(567, run.design.find("title").h());
        assertTrue(run.design.find("after").top > beforeTop);
        assertEquals(stepTop, run.design.find("after").top);
        assertEquals(preview.design.find("after").top, run.design.find("after").top);
        assertEquals(preview.design.find("alerts").top, run.design.find("alerts").top);
        assertEquals(preview.design.find("name").top, run.design.find("name").top);

        // Re-sending the value is not a reflow; switching back restores the original geometry.
        assertFalse(run.text("title", LONG));
        assertTrue(run.text("title", SHORT));
        assertEquals(beforeH, run.design.find("title").h());
        assertEquals(beforeTop, run.design.find("after").top);

        // Detached measurement keeps unrelated native state values from the draft.
        assertTrue(run.design.find("alerts").node.getBoolean("checked"));
        assertEquals("保留", run.design.find("name").node.getString("value"));
        assertEquals(original, doc.toString());
    }

    @Test public void nonAutoHeightTextChangesDoNotMoveSiblings() throws Exception {
        JSONObject doc = draft();
        StudioDesign base = StudioDesign.preview(StudioLayout.resolve(doc, 0));
        int beforeTop = base.find("after").top;
        StudioWorkspace.RunText run = new StudioWorkspace.RunText(doc);
        assertFalse(run.text("after", "换文案"));
        assertEquals(beforeTop, run.design.find("after").top);
        assertEquals("换文案", run.design.find("after").node.getString("text"));
        assertTrue(run.text("title", LONG));
        // The earlier non-autoHeight text persists through the later re-resolve.
        assertEquals("换文案", run.design.find("after").node.getString("text"));
        assertSame(run.design.find("mine"), run.design.find("after").page);
    }

    @Test public void runTextUsesExpandedDraftForRepeatLists() throws Exception {
        JSONObject doc = obj("version", 2, "pages", new JSONArray().put(
                obj("id", "home", "name", "列表", "width", 340, "height", 500, "background", "#FFFFFF",
                        "layout", "column", "padding", 12, "gap", 8, "scroll", true,
                        "children", new JSONArray().put(obj("id", "row", "type", "text", "x", 0, "y", 0,
                                "width", 300, "height", 40, "autoHeight", true, "text", "{{item}}",
                                "repeat", obj("data", new JSONArray().put("一行").put("二行")))))));
        StudioWorkspace.RunText run = new StudioWorkspace.RunText(doc);
        assertNotNull(run.design.find("row_0"));
        assertNotNull(run.design.find("row_1"));
        int before = run.design.find("row_1").top;
        assertTrue(run.text("row_0", "很长很长很长很长很长很长很长很长很长很长很长很长很长很长"));
        assertTrue(run.design.find("row_1").top > before);
        assertTrue(run.design.find("row_0").h() > 23);
    }
}