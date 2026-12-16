package com.jdkshen.aijspro.ui.editor;

import com.stardust.autojs.core.ui.inflater.util.LinearGradientSpec;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;
import org.junit.Test;

import static org.junit.Assert.*;

public class StudioGradientTest {
    private static final String CSS = "linear-gradient(180deg,#7C5CFF,#22D3A6)";

    @Test public void reportPageAndRoundedCardExportThroughDrawableNotColorTint() throws Exception {
        JSONObject doc = StudioV2.sample();
        StudioV2.find(doc, "page1").put("background", CSS);
        StudioV2.find(doc, "hero").put("background", CSS);
        StudioV2.find(doc, "run").put("background", "linear-gradient(90deg,#EEEEEE,#FFFFFF)");
        for (boolean node : new boolean[]{false, true}) {
            String script = StudioV2Exporter.panelSource(doc, node);
            String prefix = "\npanel.xml = ";
            String xml = (String) new JSONTokener(script.substring(script.indexOf(prefix) + prefix.length())).nextValue();
            assertTrue(xml.contains("id=\"studio_page1\" bg=\"" + CSS + "\""));
            assertTrue(xml.contains("bg=\"" + CSS + "\" id=\"studio_hero\""));
            assertTrue(xml.contains("cardBackgroundColor=\"#00000000\" cardCornerRadius=\"22dp\""));
            assertFalse(xml.contains("cardBackgroundColor=\"linear-gradient"));
            assertFalse(xml.contains("backgroundTint=\"linear-gradient"));
            assertTrue(xml.contains("id=\"studio_run\""));
            assertEquals("#192333", StudioExporter.buttonForeground("linear-gradient(90deg,#EEEEEE,#FFFFFF)"));
        }
        JSONObject preview = StudioLayout.resolve(doc, 280);
        assertEquals(CSS, StudioV2.find(preview, "page1").getString("background"));
        assertEquals(18, StudioV2.find(preview, "hero").getInt("radius"));
    }

    @Test public void componentKeepsTokensAndInputsEvenWhenColorsMatch() throws Exception {
        JSONObject doc = StudioV2.sample().put("theme", new JSONObject().put("start","#FFFFFF").put("end","#FFFFFF"));
        JSONObject original = StudioV2.find(doc, "page1");
        original.remove("background");
        original.put("gradient", new JSONObject().put("angle", 45)
                .put("colors", new JSONArray().put("$start").put("$end")));
        StudioV2.find(doc, "hero").put("gradient", "linear-gradient($start, #010203)");
        String before = doc.toString();
        JSONObject resolved = StudioLayout.resolve(doc, 0);
        assertEquals("linear-gradient(45deg,#FFFFFF,#FFFFFF)", StudioV2.find(resolved, "page1").getString("background"));
        assertEquals("linear-gradient(180deg,#FFFFFF,#010203)", StudioV2.find(resolved, "hero").getString("background"));
        for (boolean node : new boolean[]{false, true}) {
            JSONObject payload = StudioV2Exporter.componentPayload(doc, node, "page1", 280);
            JSONObject first = payload.getJSONArray("colors").getJSONObject(0);
            assertEquals(45, first.getInt("angle"));
            assertEquals("$start", first.getJSONArray("stops").getJSONObject(0).getString("key"));
            assertEquals("$end", first.getJSONArray("stops").getJSONObject(1).getString("key"));
            assertFalse(payload.getString("xml").contains("$start"));
        }
        assertEquals(before, doc.toString());
        JSONObject next = StudioV2.edit(doc, new JSONObject().put("op", "setTheme")
                .put("props", new JSONObject().put("end", "#223344")));
        assertEquals("linear-gradient(45deg,#FFFFFF,#223344)",
                StudioV2.find(StudioLayout.resolve(next, 0), "page1").getString("background"));
    }

    @Test public void rejectInvalidStopsAndXmlInjectionBeforeExport() throws Exception {
        for (String value : new String[] {
                "linear-gradient(180deg,#123456)", "linear-gradient(NaNdeg,#AAAAAA,#BBBBBB)",
                "linear-gradient(90deg,#FFFFFF,#FFFFFF\" onClick=\"unsafe)",
                "linear-gradient(90deg,#000000,$missing)", "linear-gradient(#111111,#222222,)",
                "linear-gradient(#111111,#222222,#333333,#444444,#555555,#666666,#777777,#888888,#999999)"
        }) {
            JSONObject doc = StudioV2.sample();
            StudioV2.find(doc, "hero").put("background", value);
            StudioV2.ValidationException ex = assertThrows(StudioV2.ValidationException.class,
                    () -> StudioV2Exporter.componentPayload(doc, false, "page1", 0));
            assertEquals("pages[0].children[0].background", ex.errors().getJSONObject(0).getString("path"));
        }
        JSONObject doc = StudioV2.sample();
        StudioV2.find(doc, "hero").put("background", CSS).put("gradient", CSS);
        assertThrows(StudioV2.ValidationException.class, () -> StudioV2.validate(doc));
    }

    @Test public void cssDirectionsMatchAndroidPixelsAcrossAspectRatios() {
        assertArrayEquals(new float[]{100, 0, 100, 80}, LinearGradientSpec.parse(CSS).endpoints(200, 80), .001f);
        LinearGradientSpec right = LinearGradientSpec.parse("linear-gradient(90deg,#000000,#FFFFFF)");
        assertArrayEquals(new float[]{0, 35, 140, 35}, right.endpoints(140, 70), .001f);
        LinearGradientSpec diagonal = LinearGradientSpec.parse("linear-gradient(135deg,#000000,#FFFFFF)");
        assertArrayEquals(new float[]{30, -30, 170, 110}, diagonal.endpoints(200, 80), .001f);
    }
}
