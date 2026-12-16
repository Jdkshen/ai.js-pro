package com.jdkshen.aijspro.ui.editor;

import com.google.gson.JsonParser;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.Locale;

import static org.junit.Assert.*;

public class StudioExporterTest {
    private static String xml(String program) throws JSONException {
        String prefix = "\npanel.xml = ";
        return (String) new JSONTokener(program.substring(program.indexOf(prefix) + prefix.length())).nextValue();
    }

    private static JSONObject data(String program) throws JSONException {
        return (JSONObject) new JSONTokener(program.substring("var panel = ".length())).nextValue();
    }

    @Test public void labelsAreLiteralEvenWhenTheyLookLikeCodeOrResources() throws Exception {
        JSONObject doc = StudioDocument.sample();
        JSONObject first = doc.getJSONObject("root").getJSONArray("children").getJSONObject(0);
        first.put("text", "@string/app_name").put("color", "#48A6ff").put("size", 20);
        String tricky = "ui.layout(<text/>); {{x}} \" \n '\\ ${hello} \u2028\u2029";
        doc.getJSONArray("actions").getJSONObject(0).put("value", tricky);
        String result = StudioExporter.panelSource(doc);
        assertFalse(result.contains("ui.layout(<"));
        assertFalse(result.contains("\u2028"));
        assertFalse(result.contains("\u2029"));
        assertFalse(xml(result).contains("@string/"));
        assertTrue(xml(result).contains("textSize=\"20sp\""));
        assertTrue(xml(result).contains("<button textAllCaps=\"false\""));
        assertTrue(xml(result).contains("textColor=\"#48A6ff\""));
        assertEquals("@string/app_name", data(result).getJSONArray("items").getJSONObject(0).getString("text"));
        assertEquals(tricky, data(result).getJSONArray("actions").getJSONObject(0).getString("value"));
    }

    @Test public void maxSizeStaysScrollableAndIdsAreSafeForTheBindingProxy() throws Exception {
        JSONObject doc = StudioDocument.sample();
        JSONArray children = doc.getJSONObject("root").getJSONArray("children");
        children.getJSONObject(0).put("id", "then");
        doc.getJSONArray("actions").getJSONObject(0).put("target", "then");
        while (children.length() < StudioDocument.MAX_CHILDREN) {
            children.put(new JSONObject().put("type","text").put("id", "t" + children.length()).put("text","行"));
        }
        String source = StudioExporter.panelSource(doc);
        assertTrue(xml(source).startsWith("<scroll w=\"*\" h=\"*\">"));
        assertTrue(xml(source).endsWith("</vertical></scroll>"));
        // Only the w/h aliases expand '*' in Rhino's XML converter.
        assertFalse(xml(source).contains("width=\"*\""));
        assertTrue(xml(source).contains("id=\"studio_then\""));
        assertEquals("studio_then", data(source).getJSONArray("actions").getJSONObject(0).getString("target"));
        assertEquals("then", children.getJSONObject(0).getString("id"));
        assertEquals(StudioDocument.MAX_CHILDREN, data(source).getJSONArray("items").length());
    }

    @Test public void rejectsUntrustedXmlAttributes() throws Exception {
        JSONObject doc = StudioDocument.sample();
        doc.getJSONObject("root").getJSONArray("children").getJSONObject(1)
                .put("color", "#123456\" onClick=\"bad");
        assertThrows(IllegalArgumentException.class, () -> StudioExporter.panelSource(doc));
    }

    @Test public void bundledSamplesReopenAndRunTheCurrentTemplate() throws Exception {
        Path assets = Paths.get("src/main/assets");
        if (!Files.isDirectory(assets)) assets = Paths.get("apps/app").resolve(assets);
        for (String engine : new String[]{"Rhino", "QuickJS", "Node"}) {
            boolean node = engine.equals("Node");
            Path sample = assets.resolve("sample/" + engine + " 引擎/三引擎统一示例/界面工作室-" + engine + ".js");
            String script = read(sample);
            String[] lines = script.split("\n", 4);
            assertEquals("\"ui " + (node ? "nodejs" : engine.toLowerCase(Locale.ROOT)) + "\";", lines[0]);
            assertTrue(lines[1].startsWith(StudioFiles.MARKER));
            byte[] bytes = Base64.getDecoder().decode(lines[1].substring(StudioFiles.MARKER.length()));
            JSONObject doc = StudioDocument.parse(new String(bytes, StandardCharsets.UTF_8));
            assertSameJson(StudioDocument.sample(), doc);
            String expected = StudioExporter.panelSource(doc);
            String program = lines[3];
            assertSameJson(data(expected), data(program));
            assertEquals(xml(expected), xml(program));
            assertTrue(program.endsWith(read(assets.resolve(node ? "editor/studio/node.js" : "editor/studio/classic.js"))));
        }
    }

    private static void assertSameJson(JSONObject expected, JSONObject actual) {
        JsonParser parser = new JsonParser();
        assertEquals(parser.parse(expected.toString()), parser.parse(actual.toString()));
    }

    private static String read(Path path) throws Exception {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
