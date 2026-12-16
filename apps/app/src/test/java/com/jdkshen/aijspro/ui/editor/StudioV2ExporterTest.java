package com.jdkshen.aijspro.ui.editor;

import com.google.gson.JsonParser;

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

public class StudioV2ExporterTest {
    private static String xml(String script) throws JSONException {
        String prefix = "\npanel.xml = ";
        return (String) new JSONTokener(script.substring(script.indexOf(prefix) + prefix.length())).nextValue();
    }

    @Test public void preservesFramesAndUsesHostCompatibleButtons() throws Exception {
        JSONObject sample = StudioV2.sample();
        String node = xml(StudioV2Exporter.panelSource(sample, true));
        String classic = xml(StudioV2Exporter.panelSource(sample, false));
        assertTrue(node.contains("com.google.android.material.button.MaterialButton"));
        assertFalse(classic.contains("com.google.android.material.button.MaterialButton"));
        for (String layout : new String[]{classic, node}) {
            assertTrue(layout.contains("cardCornerRadius=\"22dp\""));
            assertTrue(layout.contains("marginLeft=\"16\" marginTop=\"16\""));
            assertTrue(layout.contains("id=\"studio_status\""));
            assertTrue(layout.contains("id=\"studio_page2\""));
            assertTrue(layout.contains("visibility=\"gone\""));
            assertTrue(layout.contains("progress=\"65\""));
        }
    }

    @Test public void controlsAndActionsAreDataNotExecutableXml() throws Exception {
        JSONObject sample = StudioV2.sample();
        String literal = "ui.layout(<text/>); {{hello}} \"\n @string/name \u2028\u2029";
        StudioV2.find(sample, "status").put("text", literal);
        StudioV2.find(sample, "taskName").put("text", literal);
        StudioV2.find(sample, "run").getJSONObject("action").put("value", literal);
        String data = StudioV2Exporter.panelSource(sample, false);
        assertFalse(data.contains("ui.layout(<"));
        assertFalse(data.contains("\u2028"));
        assertFalse(xml(data).contains("{{hello}}"));
        assertFalse(xml(data).contains("@string/"));
        assertTrue(data.contains("{{hello}}"));
        StudioV2.find(sample, "run").put("background", "#000000\" onClick=\"unsafe");
        assertThrows(IllegalArgumentException.class, () -> StudioV2Exporter.panelSource(sample, true));
    }

    @Test public void nestedFabAndImagesHaveSafeNativeAndCompatibleForms() throws Exception {
        JSONObject doc = StudioV2.sample();
        JSONObject emit = StudioV2.find(doc,"run").put("type","fab");
        StudioV2.find(doc,"hero").put("type","group");
        JSONObject image = StudioV2.find(doc,"note").put("type","image").put("text","ic_launcher");
        emit.put("hidden", true).put("alpha", 60);
        String nativeLayout = xml(StudioV2Exporter.panelSource(doc, true));
        assertTrue(nativeLayout.contains("com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton"));
        assertTrue(nativeLayout.contains("alpha=\"0.6\""));
        assertTrue(nativeLayout.contains("<img "));
        assertFalse(nativeLayout.contains("ic_launcher"));
        assertFalse(xml(StudioV2Exporter.panelSource(doc, false)).contains("ExtendedFloatingActionButton"));
        image.put("text", "https://invalid.example");
        assertThrows(IllegalArgumentException.class, () -> StudioV2Exporter.panelSource(doc, true));
    }

    @Test public void shippedSamplesAreTheCurrentTwoPageTemplate() throws Exception {
        Path assets = Paths.get("src/main/assets");
        if (!Files.isDirectory(assets)) assets = Paths.get("apps/app").resolve(assets);
        JsonParser parser = new JsonParser();
        for (String engine : new String[]{"Rhino", "QuickJS", "Node"}) {
            boolean node = engine.equals("Node");
            String script = read(assets.resolve("sample/" + engine + " 引擎/三引擎统一示例/界面工作室2-" + engine + ".js"));
            String[] lines = script.split("\n", 4);
            assertEquals("\"ui " + (node ? "nodejs" : engine.toLowerCase(Locale.ROOT)) + "\";", lines[0]);
            assertTrue(lines[1].startsWith(StudioFiles.MARKER_V2));
            byte[] data = Base64.getDecoder().decode(lines[1].substring(StudioFiles.MARKER_V2.length()));
            JSONObject doc = StudioV2.parse(new String(data, StandardCharsets.UTF_8));
            assertEquals(parser.parse(StudioV2.sample().toString()), parser.parse(doc.toString()));
            String expected = StudioV2Exporter.panelSource(doc, node);
            assertEquals(xml(expected), xml(script));
            assertTrue(script.endsWith(read(assets.resolve("editor/studio/v2-actions.js")) + "\n"
                    + read(assets.resolve(node ? "editor/studio/v2-node.js" : "editor/studio/v2-classic.js"))));
        }
    }

    private static String read(Path path) throws Exception {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
