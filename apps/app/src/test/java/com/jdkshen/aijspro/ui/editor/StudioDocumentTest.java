package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.*;

public class StudioDocumentTest {
    private interface Change {
        void apply(JSONObject obj) throws JSONException;
    }

    private static JSONObject child(JSONObject document, int index) throws JSONException {
        return document.getJSONObject("root").getJSONArray("children").getJSONObject(index);
    }

    private static JSONObject action(JSONObject document, int index) throws JSONException {
        return document.getJSONArray("actions").getJSONObject(index);
    }

    private static void badJson(String json, String hint) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> StudioDocument.parse(json));
        assertTrue(e.getMessage(), e.getMessage().contains(hint));
    }

    private static void reject(String field, Change change) throws JSONException {
        JSONObject model = StudioDocument.sample();
        change.apply(model);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> StudioDocument.validate(model));
        assertTrue(e.getMessage(), e.getMessage().contains(field));
        badJson(model.toString(), field);
    }

    private static String repeat(char c, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, c);
        return new String(chars);
    }

    @Test public void upgradeReportsIndependentNestedErrorsAndAnExecutableMinimalDraft() throws Exception {
        JSONObject doc = StudioDocument.sample();
        doc.getJSONObject("root").put("h", 300).put("height", 300).put("padding", "12");
        child(doc, 0).put("size", 9).put("badField", true);
        child(doc, 1).remove("text");
        action(doc, 0).put("event", "tap").put("target", "missing");
        String message = assertThrows(IllegalArgumentException.class,
                () -> StudioDocument.parseForUpgrade(doc.toString(), null)).getMessage();
        for (String part : new String[]{"root.h ·", "root.height ·", "root.padding", "root.children[0].size",
                "root.children[0].badField", "root.children[1].text", "actions[0].event", "actions[0].target",
                "vertical", "0..48", "background", "最小示例"})
            assertTrue(message, message.contains(part));
        JSONObject minimal = StudioDocument.parseForUpgrade(message.substring(message.indexOf('{')), null);
        assertEquals(1, minimal.getInt("version"));
        assertEquals(1, minimal.getJSONObject("root").getJSONArray("children").length());
        assertFalse(assertThrows(IllegalArgumentException.class,
                () -> StudioDocument.parse(doc.toString())).getMessage().contains("最小示例"));
    }

    @Test public void upgradeRejectsMalformedObjectsWithoutCastsOrPartialCoercion() throws Exception {
        JSONObject doc = StudioDocument.sample();
        doc.remove("version");
        assertEquals(1, StudioDocument.parseForUpgrade(doc.toString(), 1).getInt("version"));
        child(doc, 0).put("type", 4).put("id", false);
        // JSON null fails in the strict reader, before schema validation can aggregate errors.
        doc.getJSONObject("root").getJSONArray("children").put(1, 42);
        action(doc, 0).put("source", 27);
        doc.getJSONArray("actions").put(1, true);
        String message = assertThrows(IllegalArgumentException.class,
                () -> StudioDocument.parseForUpgrade(doc.toString(), 1)).getMessage();
        for (String path : new String[]{"root.children[0].type", "root.children[0].id",
                "root.children[1]", "actions[0].source", "actions[1]"})
            assertTrue(message, message.contains(path));
    }

    @Test public void sampleRoundTripsAndInstancesAreIndependent() throws Exception {
        JSONObject sample = StudioDocument.sample();
        JSONObject clone = StudioDocument.parse(sample.toString(2));
        assertEquals(1, clone.getInt("version"));
        assertEquals(16, clone.getJSONObject("root").getInt("padding"));
        assertEquals("等待检测", child(clone, 0).getString("text"));
        assertEquals("模拟检测", child(clone, 1).getString("text"));
        assertEquals("关闭", child(clone, 2).getString("text"));
        assertEquals("模拟完成，发现 2 个目标", action(clone, 0).getString("value"));
        assertEquals(child(clone, 0).getString("id"), action(clone, 0).getString("target"));
        assertEquals("close", action(clone, 1).getString("type"));
        child(sample, 0).put("text", "新值");
        assertEquals("等待检测", child(StudioDocument.sample(), 0).getString("text"));
    }

    @Test public void strictSyntaxAndDuplicatesBeforeObjectConversion() {
        String valid = StudioDocument.sample().toString();
        badJson(valid.replace("\"version\":", "\"version\":2,\"\\u0076ersion\":"), "重复字段");
        badJson(valid.replace("\"id\":\"status\"", "\"id\":\"status\",\"id\":\"status\""), "重复字段");
        badJson(valid.replace("\"version\"", "version"), "JSON");
        badJson(valid.replace("\"version\"", "'version'"), "JSON");
        badJson(valid + "{}", "JSON");
        badJson(valid + "// ok", "JSON");
        badJson(valid.replace("等待检测", "a\nb"), "控制字符");
        badJson(valid.replace("等待检测", "\\'"), "转义");
        badJson(valid.replace("等待检测", "\\u00ZZ"), "JSON");
        badJson(repeat('[', 9) + repeat(']', 9), "嵌套");
        badJson("", "JSON");
        badJson("[]", "对象");
        badJson("null", "$");
    }

    @Test public void sizeLimitIsUtf8BytesNotCharacterCount() throws Exception {
        String valid = StudioDocument.sample().toString();
        int budget = StudioDocument.MAX_BYTES - valid.getBytes(StandardCharsets.UTF_8).length;
        StudioDocument.parse(valid + repeat(' ', budget));
        badJson(valid + repeat(' ', budget + 1), "32 KiB");
        JSONObject document = StudioDocument.sample();
        JSONArray items = new JSONArray();
        for (int i = 0; i < 24; ++i) {
            items.put(new JSONObject().put("type", "text").put("id", "t" + i).put("text", repeat('测', 512)));
        }
        document.getJSONObject("root").put("children", items);
        document.put("actions", new JSONArray());
        assertTrue(document.toString().length() < StudioDocument.MAX_BYTES);
        badJson(document.toString(), "32 KiB");
        assertThrows(IllegalArgumentException.class, () -> StudioDocument.validate(document));
    }

    @Test public void layoutRequiresExactTypesAndBounds() throws Exception {
        reject("version", m -> m.put("version", 2));
        reject("version", m -> m.put("version", "1"));
        reject("version", m -> m.put("version", true));
        reject("root.type", m -> m.getJSONObject("root").put("type", "webview"));
        reject("root.padding", m -> m.getJSONObject("root").put("padding", -1));
        reject("root.padding", m -> m.getJSONObject("root").put("padding", 49));
        reject("root.padding", m -> m.getJSONObject("root").put("padding", 1.5));
        reject("root.padding", m -> m.getJSONObject("root").put("padding", "24"));
        reject("root.children", m -> m.getJSONObject("root").put("children", new JSONArray()));
        reject("root.children", m -> {
            JSONArray items = m.getJSONObject("root").getJSONArray("children");
            while (items.length() < 25) items.put(child(m, 0));
        });
        reject("$.extra", m -> m.put("extra", 1));
        reject("children[1].onClick", m -> child(m, 1).put("onClick", "run()"));
        reject("children[1].type", m -> child(m, 1).put("type", "webview"));
        reject("children[1].text", m -> child(m, 1).remove("text"));
    }

    @Test public void idsAndLabelsAreCheckedWithoutCoercion() throws Exception {
        reject("children[1].id", m -> child(m, 1).put("id", "status"));
        reject("children[1].id", m -> child(m, 1).put("id", "b\" x=\"1"));
        reject("children[1].id", m -> child(m, 1).put("id", "1abc"));
        reject("children[1].id", m -> child(m, 1).put("id", repeat('a', 33)));
        reject("children[1].text", m -> child(m, 1).put("text", " \t \u3000\ufeff"));
        reject("children[0].text", m -> child(m, 0).put("text", 7));
        reject("children[0].text", m -> child(m, 0).put("text", repeat('a', 513)));
        reject("children[0].text", m -> child(m, 0).put("text", "a\u0000b"));
        String json = StudioDocument.sample().toString();
        badJson(json.replace("等待检测", "\\ud800"), "Unicode");
        badJson(json.replace("等待检测", "\\udfff"), "Unicode");
        String special = "@string/test {{test}} 🔵 \" ) ;\n /\\ <button/> \u2028";
        JSONObject draft = StudioDocument.sample();
        child(draft, 1).put("text", special);
        child(draft, 0).put("text", repeat('中', 512));
        assertEquals(special, child(StudioDocument.parse(draft.toString()), 1).getString("text"));
    }

    @Test public void optionalStyleFieldsAreConstrainedAndPreserved() throws Exception {
        JSONObject draft = StudioDocument.sample();
        child(draft, 0).put("color", "#12abcd").put("size", 12);
        child(draft, 2).put("color", "#ABCDEF").put("size", 32);
        JSONObject clone = StudioDocument.parse(draft.toString());
        assertEquals("#12abcd", child(clone, 0).getString("color"));
        assertEquals(32, child(clone, 2).getInt("size"));
        assertFalse(child(clone, 1).has("size"));
        assertFalse(child(clone, 1).has("color"));
        for (Object size : new Object[]{11, 33, 13.5, "14", true, JSONObject.NULL}) {
            reject("children[0].size", m -> child(m, 0).put("size", size));
        }
        for (Object color : new Object[]{"#123", "#11223344", "#G34567", "ABCDEF", 1, JSONObject.NULL}) {
            reject("children[1].color", m -> child(m, 1).put("color", color));
        }
    }

    @Test public void actionsCanOnlyBindOnceAndToTheCorrectKinds() throws Exception {
        reject("actions[0].target", m -> action(m, 0).put("target", "missing"));
        reject("actions[0].target", m -> action(m, 0).put("target", "simulate"));
        reject("actions[0].source", m -> action(m, 0).put("source", "status"));
        reject("actions[0].event", m -> action(m, 0).put("event", "longClick"));
        reject("actions[1].type", m -> action(m, 1).put("type", "exec"));
        reject("actions[1].target", m -> action(m, 1).put("target", "status"));
        reject("actions[0].value", m -> action(m, 0).put("value", 1));
        reject("actions[2].source", m -> m.getJSONArray("actions").put(action(m, 0)));
        reject("actions", m -> m.getJSONArray("actions").remove(1));
        reject("actions", m -> m.remove("actions"));
    }
}
