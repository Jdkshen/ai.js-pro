package com.jdkshen.aijspro.ui.editor;

import org.json.JSONObject;
import org.json.JSONArray;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;

import static org.junit.Assert.*;

public class StudioGeneratedCopyTest {
    private static final String[] ENGINES = {"Rhino", "QuickJS", "Node"};

    private static String shipped(String engine, int version) throws Exception {
        Path assets = Paths.get("src/main/assets");
        if (!Files.isDirectory(assets)) assets = Paths.get("apps/app").resolve(assets);
        String file = "界面工作室" + (version == 2 ? "2" : "") + "-" + engine + ".js";
        return new String(Files.readAllBytes(assets.resolve(
                "sample/" + engine + " 引擎/三引擎统一示例/" + file)), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    // Use the actual panel serializers, with a JVM substitute for AssetManager and android.util.Base64.
    private static String generated(String engine, JSONObject doc) throws Exception {
        int version = doc.getInt("version");
        String example = shipped(engine, version);
        String[] lines = example.split("\n", 4);
        String marker = version == 2 ? StudioFiles.MARKER_V2 : StudioFiles.MARKER;
        String payload = version == 2 ? StudioV2Exporter.panelSource(doc, engine.equals("Node"))
                : StudioExporter.panelSource(doc);
        return lines[0] + "\n" + marker + Base64.getEncoder().encodeToString(
                doc.toString().getBytes(StandardCharsets.UTF_8)) + "\n" + lines[2] + "\n" + payload
                + example.substring(example.indexOf('\n', example.indexOf("\npanel.xml = ") + 1));
    }

    @Test public void intactPre1760RepeatCanUpgradeWithoutTrustingEditedCoordinates() throws Exception {
        JSONObject before = new JSONObject("{\"version\":2,\"pages\":[{\"id\":\"home\",\"name\":\"列表\","
                + "\"width\":360,\"height\":480,\"background\":\"#FFFFFF\",\"children\":["
                + "{\"id\":\"title\",\"type\":\"text\",\"text\":\"行 {{index}}\",\"x\":16,\"y\":216,"
                + "\"width\":280,\"height\":200,\"autoHeight\":true,\"repeat\":{\"count\":3,\"gap\":4}}]}]}");
        JSONObject flat = new JSONObject(before.toString());
        JSONArray rows = StudioV2.find(flat, "home").getJSONArray("children");
        JSONObject base = rows.getJSONObject(0);
        base.remove("repeat");
        for (int i = 0; i < 3; i++)
            rows.put(i, new JSONObject(base.toString()).put("id", "title_" + i)
                    .put("text", "行 " + i).put("y", 216 + i * 204));
        JSONObject edited = new JSONObject(before.toString());
        StudioV2.find(edited, "title").put("x", 20);
        for (String engine : ENGINES) {
            boolean nativeMaterial = engine.equals("Node");
            String current = generated(engine, before);
            String old = current.replace(StudioV2Exporter.panelSource(before, nativeMaterial),
                    StudioV2Exporter.panelSource(flat, nativeMaterial));
            assertNotEquals(current, old);
            assertTrue(old.contains("420") && old.contains("624"));
            String extra = "\nregisterBusinessCallbacks();\n";
            String key = nativeMaterial ? "node" : engine.equals("Rhino") ? "rhino" : "quickjs";
            String reference = StudioGeneratedCopy.priorRepeatReference(old + extra, before, key, current);
            assertEquals(old, reference);
            String next = generated(engine, edited);
            assertEquals(next + extra, StudioGeneratedCopy.merge(old + extra, before, edited, reference, next));
            assertNull(StudioGeneratedCopy.priorRepeatReference(old.replace("420", "421"), before, key, current));
            assertNull(StudioGeneratedCopy.priorRepeatReference(old.replace("行 1", "行 X"), before, key, current));
        }
    }

    @Test public void recognizesBothVersionsAndAllEnginesAcrossPlatforms() throws Exception {
        for (String engine : ENGINES) for (int version = 1; version <= 2; version++) {
            JSONObject doc = version == 1 ? StudioDocument.sample() : StudioV2.sample();
            String actual = "\uFEFF" + shipped(engine, version).replace("\n", "\r\n");
            String expected = generated(engine, doc);
            assertTrue(StudioGeneratedCopy.pristine(actual, expected));
            assertFalse(StudioGeneratedCopy.pristine(actual + "\r\nrefresh();", expected));
        }
    }

    @Test public void onlyAnIntactPre1752BinderCanBeUpgradedForInitialValues() throws Exception {
        for (String engine : ENGINES) {
            JSONObject before = StudioV2.sample(), edited = StudioV2.sample();
            StudioV2.find(edited, "taskName").put("value", "草稿");
            String current = generated(engine, before), next = generated(engine, edited);
            String preScroll = current.replace("function click() {\n            if (action.type",
                            "listen(view, function () {\n            if (action.type")
                    .replace("        }\n        listen(view, click);\n        if (item.tapId) listen(find(\"studio_\" + item.tapId), click);",
                            "        });");
            assertNotEquals(current, preScroll);
            assertTrue(StudioGeneratedCopy.pristine(preScroll, current));
            String old = preScroll.replace("            if (typeof item.value === \"string\") view.setText(item.value);\n", "")
                    .replace("if (src) try {", "if (!src) return;\n            try {")
                    .replace("} else if (/^(text|button|materialButton|fab|switch|checkbox)$/.test(item.type)) view.setText(item.text);",
                            "} else view.setText(item.text);")
                    .replace("if (!action || item.hidden) return;", "if (!action) return;")
                    .replace("\n", "\r\n");
            assertTrue(StudioGeneratedCopy.pristine(old, current));
            String extra = "\r\ntrackEvent('open');\r\n";
            assertEquals(next.replace("\n", "\r\n") + extra, StudioGeneratedCopy.merge(
                    old + extra, before, edited, current, next));
            String modified = old.replace("view.setHint(item.text);", "view.setHint(customHint());");
            assertThrows(IllegalArgumentException.class, () ->
                    StudioGeneratedCopy.merge(modified, before, edited, current, next));
            JSONObject restyled = new JSONObject(edited.toString());
            StudioV2.find(restyled, "taskName").put("color", "#010203");
            String restyledCode = generated(engine, restyled);
            String custom = next.replace("view.setHint(item.text);", "view.setHint(customHint());");
            assertEquals(restyledCode.replace("view.setHint(item.text);", "view.setHint(customHint());"),
                    StudioGeneratedCopy.merge(custom, edited, restyled, next, restyledCode));
        }
    }

    @Test public void preservesChangedHandlerAndAppendedBusinessByteForByte() throws Exception {
        for (String engine : ENGINES) {
            JSONObject before = StudioV2.sample(), edited = StudioV2.sample();
            StudioV2.find(edited, "run").put("x", 21).put("width", 300);
            StudioV2.find(edited, "title").put("text", "变量 var panel = {}; \"; panel.xml = 🧪");
            String original = generated(engine, before), next = generated(engine, edited);
            String eol = "\r\n";
            String modified = shipped(engine, 2).replace("function show(id) {", "function show(id) { audit(id);")
                    .replace("\n", eol) + "\r\nfunction audit(id) { save(id); }\r\n// 结尾";
            assertFalse(StudioGeneratedCopy.pristine(modified, original));
            String result = StudioGeneratedCopy.merge(modified, before, edited, original, next);
            assertEquals(next.replace("\n", eol).replace("function show(id) {", "function show(id) { audit(id);")
                    + "\r\nfunction audit(id) { save(id); }\r\n// 结尾", result);
            assertEquals(modified, StudioGeneratedCopy.merge(result, edited, before, next, shipped(engine, 2)));
        }
    }

    @Test public void preservesV1BusinessEvenWhenTextContainsJavascriptPunctuation() throws Exception {
        JSONObject before = StudioDocument.sample(), edited = StudioDocument.sample();
        edited.getJSONObject("root").getJSONArray("children").getJSONObject(0)
                .put("text", "a;\";\\; panel.xml = 嗨");
        for (String engine : ENGINES) {
            String original = generated(engine, before), next = generated(engine, edited);
            String extension = "\nfunction save() { return panel.items.length; }";
            assertEquals(next + extension, StudioGeneratedCopy.merge(
                    original + extension, before, edited, original, next));
            assertEquals(original + extension, StudioGeneratedCopy.merge(
                    next + extension, edited, before, next, original));
        }
    }

    @Test public void refusesEditsToDataOrXmlAndRejectsInjectedExpressions() throws Exception {
        JSONObject doc = StudioDocument.sample();
        String original = generated("Rhino", doc);
        for (String invalid : new String[]{
                original.replace("等待检测", "写入业务值"),
                original.replace("studio_status\\\"", "changed\\\""),
                original.replace("var panel = {", "var panel = {\"items\": [],"),
                original.replace("var panel = {", "var panel = {/*手写*/"),
                original.replace("panel.xml = ", "refresh();\npanel.xml = "),
                original.replace("panel.xml = ", "panel.xml = getLayout() || "),
                original.replace("var panel = ", "var panel = decorate("),
                original.replace("ui rhino", "ui quickjs"),
                original.replace(StudioFiles.MARKER, StudioFiles.MARKER_V2)
        }) {
            assertNotEquals(original, invalid);
            assertThrows(IllegalArgumentException.class,
                    () -> StudioGeneratedCopy.merge(invalid, doc, doc, original, original));
        }
    }

    @Test public void upgradesOnlyUnchangedV1RendererWithIndependentExtensions() throws Exception {
        JSONObject doc = StudioDocument.sample(), edited = StudioV2.upgrade(doc);
        StudioV2.find(edited, "status").put("y", 25);
        for (String engine : ENGINES) {
            String old = generated(engine, doc), next = generated(engine, edited);
            String suffix = "\nfunction earn() { return balance += 1; }\nearn();";
            assertEquals(next + suffix, StudioGeneratedCopy.merge(old + suffix, doc, edited, old, next));
            for (String script : new String[]{old + "\ncount(panel.items);",
                    old + "\nconst cls = StudioPanel;", old.replace("panel.actions", "businessActions")}) {
                assertNotEquals(old, script);
                assertThrows(IllegalArgumentException.class,
                        () -> StudioGeneratedCopy.merge(script, doc, edited, old, next));
            }
            assertThrows(IllegalArgumentException.class,
                    () -> StudioGeneratedCopy.merge(next, edited, doc, next, old));
        }
    }

    @Test public void blocksBrokenBindingsForCustomScriptsOnly() throws Exception {
        JSONObject original = StudioV2.sample(), edited = StudioV2.sample();
        StudioV2.find(edited, "title").put("id", "other");
        String old = generated("Node", original), next = generated("Node", edited);
        assertEquals(next, StudioGeneratedCopy.merge(old, original, edited, old, next));
        assertThrows(IllegalArgumentException.class, () -> StudioGeneratedCopy.merge(
                old + "\nsave('studio_title');", original, edited, old, next));
    }
}
