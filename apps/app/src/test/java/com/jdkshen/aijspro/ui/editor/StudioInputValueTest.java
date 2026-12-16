package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class StudioInputValueTest {
    private static JSONObject request() throws Exception {
        return new JSONObject().put("pageId", "page2");
    }

    @Test public void hintAndValueAreSeparateAndTheFixtureCanClearTheDefault() throws Exception {
        JSONObject doc = StudioV2.sample();
        JSONObject input = StudioV2.find(doc, "taskName").put("value", "初值 & \"<>");
        StudioV2.validate(doc);
        String hint = input.getString("text"), initial = input.getString("value");
        assertEquals(initial, new StudioPreviewData(doc, request()).inputs.get("taskName"));
        for (String value : new String[]{"", "新值"}) {
            JSONObject data = new JSONObject().put("taskName", value);
            StudioPreviewData preview = new StudioPreviewData(doc, request().put("data", data));
            assertEquals(value, preview.inputs.get("taskName"));
            assertEquals(hint, preview.design.find("taskName").node.getString("text"));
            assertEquals(initial, input.getString("value"));
        }
        for (boolean material : new boolean[]{true, false}) {
            JSONObject page = StudioV2Exporter.componentPayload(doc, material, "page2", 0);
            JSONArray items = page.getJSONArray("items");
            JSONObject item = null;
            for (int i = 0; i < items.length(); i++)
                if ("taskName".equals(items.getJSONObject(i).getString("id"))) item = items.getJSONObject(i);
            assertNotNull(item);
            assertEquals(hint, item.getString("text"));
            assertEquals(initial, item.getString("value"));
            assertFalse(page.getString("xml").contains("初值"));
            assertTrue(StudioV2Exporter.panelSource(doc, material).contains("初值"));
        }
        input.put("value", "");
        StudioV2.validate(doc);
        assertEquals("", new StudioPreviewData(doc, request()).inputs.get("taskName"));
    }

    @Test public void passwordIsMaskedByCodePointWithoutMutatingTheDesign() throws Exception {
        JSONObject doc = StudioV2.sample();
        JSONObject input = StudioV2.find(doc, "taskName").put("password", true).put("value", "a😀");
        assertEquals("••", new StudioPreviewData(doc, request()).inputs.get("taskName"));
        assertEquals("a😀", input.getString("value"));
    }

    @Test public void aBadValueHasExactlyOneTypedError() throws Exception {
        for (Object[] pair : new Object[][]{{"taskName", 5}, {"taskName", JSONObject.NULL},
                {"meter", "5"}, {"threshold", 35.5}, {"title", "bad"}}) {
            JSONObject doc = StudioV2.sample();
            StudioV2.find(doc, (String) pair[0]).put("value", pair[1]);
            StudioV2.ValidationException failure = assertThrows(StudioV2.ValidationException.class,
                    () -> StudioV2.validate(doc));
            assertEquals(failure.getMessage(), 1, failure.errors().length());
            assertTrue(failure.errors().getJSONObject(0).getString("path").endsWith(".value"));
        }
    }

    private static JSONObject importDoc(String source) throws Exception {
        return StudioBridge.call(null, new JSONObject().put("action", "import_script")
                .put("source", source).put("version", 2)).getJSONObject("document");
    }

    @Test public void legacyHintAndStaticTextRoundTripAndBoundDataIsNeverOverwritten() throws Exception {
        String source = "\"ui rhino\";\nui.layout(<vertical><input id=\"name\" text=\"old\" hint=\"提示\"/>"
                + "<button id=\"ok\" text=\"确认\"/></vertical>);\nui.ok.on('click', save);";
        JSONObject doc = importDoc(source), input = StudioV2.find(doc, "name");
        assertEquals("提示", input.getString("text"));
        assertEquals("old", input.getString("value"));
        input.put("text", "新提示").put("value", "A&B");
        String changed = StudioLegacy.parse(source).rewrite(doc);
        assertTrue(changed.endsWith("ui.ok.on('click', save);"));
        JSONObject result = StudioV2.find(importDoc(changed), "name");
        assertEquals("新提示", result.getString("text"));
        assertEquals("A&B", result.getString("value"));
        String dynamic = source.replace("old", "{{person.name}}");
        JSONObject bound = importDoc(dynamic);
        StudioV2.find(bound, "name").put("value", "bad");
        assertThrows(IllegalArgumentException.class, () -> StudioLegacy.parse(dynamic).rewrite(bound));
    }
}
