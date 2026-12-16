package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.Assert.*;

public class StudioComponentTest {
    private static String runtime() throws Exception {
        Path file = Paths.get("src/main/assets/editor/studio/component.js");
        if (!Files.isRegularFile(file)) file = Paths.get("apps/app").resolve(file);
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    private static String xml(String source) throws Exception {
        String start = "\npanel.xml = ";
        return (String) new JSONTokener(source.substring(source.indexOf(start) + start.length())).nextValue();
    }

    @Test public void selectedPageOnlyAndNoActivityOrDemoAction() throws Exception {
        JSONObject doc = StudioV2.sample();
        String code = "ui.layout(<text/>); {{v}} </script>\u2028";
        StudioV2.find(doc, "status").put("text", code);
        String before = doc.toString();
        for (String engine : new String[]{"rhino", "quickjs", "node"}) {
            String source = StudioComponent.source(doc, engine, "page1", 360, runtime());
            assertFalse(source.contains("ui.layout(<"));
            assertFalse(source.contains("\u2028"));
            assertFalse(source.contains("关闭脚本"));
            assertFalse(source.contains("模拟完成"));
            assertFalse(source.contains("page2"));
            assertFalse(source.contains("setContentView"));
            assertFalse(source.contains("setMainActivity"));
            assertFalse(source.contains("ui.finish("));
            assertFalse("Rhino 的内部重载首参不是 Activity", source.contains(".__inflate__("));
            assertTrue(source.contains("toolkit.inflate(xml, parent, false)"));
            assertTrue("QuickJS 组件挂载、更新和释放必须在主线程", source.contains("toolkit.run(function"));
            assertTrue(source.contains("module.exports"));
            JSONObject data = (JSONObject) new JSONTokener(source.substring(
                    source.indexOf("var studioPage = ") + "var studioPage = ".length())).nextValue();
            assertEquals(engine, data.getString("engine"));
            assertEquals(360, data.getInt("width"));
            assertEquals("page1", data.getString("pageId"));
            String xml = data.getString("xml");
            assertEquals("node".equals(engine), xml.contains("MaterialButton"));
            assertFalse(xml.contains("{{v}}"));
            assertTrue(xml.contains("studio_status"));
            JSONArray items = data.getJSONArray("items");
            assertTrue(items.toString().contains("hero"));
            assertEquals(code, items.getJSONObject(3).getString("text"));
        }
        assertEquals(before, doc.toString());
    }

    @Test public void rejectsUnknownPageAndNeverEmitsUnvalidatedXml() {
        JSONObject doc = StudioV2.sample();
        assertThrows(IllegalArgumentException.class, () -> StudioComponent.source(doc,"rhino","run",0,""));
        assertThrows(IllegalArgumentException.class, () -> StudioComponent.source(doc,"other","page1",0,""));
        assertThrows(IllegalArgumentException.class, () -> StudioComponent.source(doc,"node",null,0,""));
        assertThrows(IllegalArgumentException.class, () -> {
            StudioV2.find(doc, "hero").put("background", "#123456\" onClick=\"unsafe");
            StudioComponent.source(doc,"rhino","page1",0,"");
        });
    }

    @Test public void adaptiveThemePasswordAndScrollSurviveExport() throws Exception {
        JSONObject doc = StudioV2.sample().put("theme", new JSONObject().put("brand", "#F3F4FA"));
        StudioV2.find(doc, "taskName").put("password", true);
        StudioV2.find(doc, "back").put("background","$brand");
        StudioV2.find(doc, "page2").put("scroll",true).put("height",300).put("layout","column")
                .put("padding",8).put("gap",4);
        StudioV2.find(doc, "hero").put("layout","row").put("gap",6).put("scroll",true);
        StudioV2.find(doc, "title").put("weight",1);
        StudioV2.find(doc, "badge").put("weight",1);
        StudioV2.find(doc, "status").put("weight",1);
        String xml = xml(StudioV2Exporter.panelSource(doc, false));
        assertTrue(xml.contains("inputType=\"textPassword\""));
        assertTrue(xml.contains("<horizontal "));
        assertTrue(xml.contains("<vertical "));
        assertTrue(xml.contains("layout_weight=\"1\""));
        assertTrue(xml.contains("marginLeft=\"6\""));
        assertTrue(xml.contains("marginTop=\"4\""));
        assertTrue(xml.contains("cardBackgroundColor=\"#F3F4FA\""));
        JSONObject payload = StudioV2Exporter.componentPayload(doc, false, "page2", 360);
        assertTrue(payload.getJSONArray("colors").toString().contains("$brand"));
        assertTrue(payload.getString("xml").contains("inputType=\"textPassword\""));
        assertFalse(payload.getString("xml").contains("studio_hero"));
    }

    @Test public void customButtonInksAllowOverridesAndOldReference() throws Exception {
        for (String type : new String[]{"button","fab","materialButton"}) {
            JSONObject doc = StudioV2.sample();
            JSONObject item = StudioV2.find(doc, "run").put("type",type).put("background","#FFFDE0");
            for (boolean material : new boolean[]{true, false}) {
                String xml = xml(StudioV2Exporter.panelSource(doc, material));
                String old = xml(StudioV2Exporter.panelSource(doc, material, true));
                assertTrue(ink(xml, "run").contains("textColor=\"#192333\""));
                assertTrue(ink(old, "run").contains("textColor=\"#FFFFFF\""));
            }
            item.put("color","#AA00DD");
            assertTrue(ink(xml(StudioV2Exporter.panelSource(doc, false)), "run").contains("textColor=\"#AA00DD\""));
        }
        JSONObject v1 = StudioDocument.sample();
        JSONObject button = v1.getJSONObject("root").getJSONArray("children").getJSONObject(1);
        button.put("background","#FFFFFF");
        assertTrue(ink(xml(StudioExporter.panelSource(v1)), "simulate").contains("textColor=\"#192333\""));
        assertEquals("#FFFFFF", StudioV2.find(StudioV2.upgrade(v1),"simulate").getString("background"));
        button.put("background","#0C0F1F");
        assertTrue(ink(xml(StudioExporter.panelSource(v1)), "simulate").contains("textColor=\"#FFFFFF\""));
        button.put("background","#000000\" onClick=\"unsafe");
        assertThrows(IllegalArgumentException.class, () -> StudioExporter.panelSource(v1));
    }

    private static String ink(String xml, String id) {
        int index = xml.indexOf("id=\"studio_" + id + "\"");
        return xml.substring(index, xml.indexOf('>',index));
    }
}
