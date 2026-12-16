package com.jdkshen.aijspro.ui.editor;

import com.stardust.autojs.core.ui.inflater.util.StudioImageSpec;

import org.json.JSONObject;
import org.json.JSONTokener;
import org.junit.Test;

import static org.junit.Assert.*;

public class StudioBackgroundTest {
    @Test public void inlineAndExplicitImageAreNormalizedOnlyOnResolvedCopy() throws Exception {
        JSONObject doc=StudioV2.sample(), page=StudioV2.find(doc,"page1"), card=StudioV2.find(doc,"hero");
        page.put("background","image:ic_launcher").put("backgroundScale","contain");
        card.put("backgroundImage","./covers/海边 01.png").put("backgroundScale","stretch");
        String before=doc.toString();
        JSONObject resolved=StudioLayout.resolve(doc,320);
        assertEquals("ic_launcher",StudioV2.find(resolved,"page1").getString("backgroundImage"));
        assertEquals("#FFFFFF",StudioV2.find(resolved,"page1").getString("background"));
        for (boolean node : new boolean[]{true,false}) {
            String standalone=StudioV2Exporter.panelSource(doc,node);
            String prefix="\npanel.xml = ";
            String xml=(String)new JSONTokener(standalone.substring(standalone.indexOf(prefix)+prefix.length())).nextValue();
            JSONObject payload=StudioV2Exporter.componentPayload(doc,node,"page1",280,true);
            for (String source:new String[]{xml,payload.getString("xml")}) {
                assertTrue(source.contains("studio-image:contain:"));
                assertTrue(source.contains("studio-image:stretch:"));
                assertTrue(source.contains("cardCornerRadius=\"22dp\""));
                assertTrue(source.contains("id=\"studio_hero\""));
                assertFalse(source.contains("海边"));
            }
        }
        assertEquals(before,doc.toString());
    }

    @Test public void imageOverGradientKeepsThemedBaseAndNeverInjectsXml() throws Exception {
        JSONObject doc=StudioV2.sample().put("theme",new JSONObject().put("accent","#113355"));
        JSONObject page=StudioV2.find(doc,"page1");
        page.put("background","linear-gradient(90deg,$accent,#040506)");
        page.put("backgroundImage","/sdcard/\" {{4+1}} & <view>.jpg");
        JSONObject payload=StudioV2Exporter.componentPayload(doc,true,"page1",0);
        assertFalse(payload.getString("xml").contains("{{"));
        assertFalse(payload.getString("xml").contains("sdcard"));
        assertTrue(payload.getString("xml").contains("studio-image:cover:"));
        assertTrue(payload.getJSONArray("colors").getJSONObject(0).toString().contains("$accent"));
        page.remove("background");
        StudioV2.validate(doc);
        assertEquals("#FFFFFF",StudioV2.find(StudioLayout.resolve(doc,0),"page1").getString("background"));
    }

    @Test public void pathsAndModesAreStrictAndErrorsIdentifyTheKey() throws Exception {
        for (String value:new String[]{"https://host/photo.png","content://provider/foo","//host/a.png",
                "../fake.png","./tmp/../a.png","/sdcard/noext","\\root\\a.png","", "a\nb.jpg"}) {
            JSONObject doc=StudioV2.sample();
            StudioV2.find(doc,"hero").put("backgroundImage",value);
            StudioV2.ValidationException err=assertThrows(StudioV2.ValidationException.class,()->StudioV2.validate(doc));
            assertTrue(err.errors().getJSONObject(0).getString("path").endsWith(".backgroundImage"));
        }
        JSONObject doc=StudioV2.sample();
        JSONObject page=StudioV2.find(doc,"page1");
        page.put("backgroundScale","cover");
        assertThrows(StudioV2.ValidationException.class,()->StudioV2.validate(doc));
        page.put("background","image:ic_launcher").put("backgroundScale","auto");
        assertThrows(StudioV2.ValidationException.class,()->StudioV2.validate(doc));
        page.put("backgroundScale","cover").put("backgroundImage","ic_launcher");
        assertThrows(StudioV2.ValidationException.class,()->StudioV2.validate(doc));
        assertTrue(StudioImageSpec.valid("art/photo.webp"));
        assertTrue(StudioImageSpec.valid("/sdcard/本地封面.jpg"));
    }

    @Test public void editsClearRatherThanStringifyImageFields() throws Exception {
        JSONObject doc=StudioV2.sample();
        JSONObject hero=StudioV2.find(doc,"hero");
        hero.put("backgroundImage","ic_launcher").put("backgroundScale","cover");
        JSONObject props=new JSONObject().put("backgroundImage",JSONObject.NULL).put("backgroundScale",JSONObject.NULL);
        JSONObject edited=StudioV2.edit(doc,new JSONObject().put("id","hero").put("op","update").put("props",props));
        assertFalse(StudioV2.find(edited,"hero").has("backgroundImage"));
        assertTrue(hero.has("backgroundImage"));
    }
}
