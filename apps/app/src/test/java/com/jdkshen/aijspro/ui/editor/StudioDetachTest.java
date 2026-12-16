package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;
import static com.jdkshen.aijspro.ui.editor.StudioV2.find;
import static org.junit.Assert.*;

public class StudioDetachTest {
    private static JSONObject draft(boolean symbol) throws Exception {
        JSONObject label = obj("type","text","id","label","x",0,"y",0,"width",308,"height",30,
                "text","{{item}}","size",18,"autoHeight",true,"fillWidth",true);
        JSONObject template = obj("type","group","layout","column","width",328,"height",128,
                "paddingX",8,"paddingY",6,"autoHeight",true,"background","$ink",
                "action",obj("type","setText","target","label","value","已点"),
                "children",new JSONArray().put(label));
        JSONObject placement = symbol ? obj("symbol","template") : template;
        JSONArray data = new JSONArray().put("色彩与排版设计示例的展示".repeat(8)).put("第二行").put("第三行");
        placement.put("id","entry").put("x",16).put("y",54).put("repeat",obj("gap",7,"data",data));
        JSONObject page = obj("id","home","name","示例","width",360,"height",630,"background","#FFFFFF",
                "layout","absolute","fitMode","width","children",new JSONArray().put(placement));
        JSONObject doc = obj("version",2,"theme",obj("ink","#127873"),"pages",new JSONArray().put(page));
        if (symbol) doc.put("symbols",obj("template",template));
        return doc;
    }

    @Test public void narrowRowsReflowAfterRoundTripAndIndependentEdits() throws Exception {
        for (boolean symbol : new boolean[]{true,false}) {
            JSONObject doc = draft(symbol);
            JSONObject result = StudioV2.edit(doc,obj("op","detach","id","entry"));
            JSONObject copy = new JSONObject(result.toString());
            assertEquals("column",find(copy,"entry").getString("layout"));
            assertEquals(7,find(copy,"entry").getInt("gap"));
            assertEquals("$ink",find(copy,"entry_1").getString("background"));
            assertEquals("entry_1_label",find(copy,"entry_1").getJSONObject("action").getString("target"));
            assertTrue(find(doc,"entry").has("repeat"));
            for (int w : new int[]{360,280,320,240}) {
                JSONObject original = StudioLayout.resolve(doc,w);
                JSONObject detached = StudioLayout.resolve(copy,w);
                JSONObject group = find(detached,"entry");
                // Both short rows have a click action and are only 38dp high.
                // Keep the real touch warnings and reject any new overlap.
                JSONArray warnings = StudioLayout.warnings(detached);
                assertEquals(2,warnings.length());
                for (int j=0;j<warnings.length();j++)
                    assertEquals("SMALL_TOUCH_TARGET",warnings.getJSONObject(j).getString("code"));
                for (int i=0;i<3;i++) {
                    JSONObject a = find(original,"entry_"+i), b = find(detached,"entry_"+i);
                    assertEquals(a.getInt("x"),group.getInt("x")+b.getInt("x"));
                    assertEquals(a.getInt("y"),group.getInt("y")+b.getInt("y"));
                    assertEquals(a.getInt("width"),b.getInt("width"));
                    assertEquals(a.getInt("height"),b.getInt("height"));
                    if (w==280 && i==1) assertEquals(281,a.getInt("y"));
                }
            }
            JSONObject shortRow = StudioV2.edit(copy,obj("op","update","id","entry_0_label","props",obj("text","短")));
            assertEquals(45,find(StudioLayout.resolve(shortRow,280),"entry_1").getInt("y"));
            for (boolean material : new boolean[]{true,false}) {
                String xml = StudioV2Exporter.componentPayload(result,material,"home",280).getString("xml");
                assertTrue(xml,xml.contains("<vertical") && xml.contains("marginTop=\"7\""));
                assertNotEquals(StudioV2Exporter.priorColumnPanel(result,material),
                        StudioV2Exporter.panelSource(result,material));
            }
        }
    }

    @Test public void nestedListKeepsItsIdsWhenPrefixIsTaken() throws Exception {
        JSONObject doc = draft(false);
        JSONArray page = find(doc,"home").getJSONArray("children");
        JSONObject inner = page.getJSONObject(0);
        doc.put("symbols",obj("outer",obj("type","group","width",360,"height",600,
                "children",new JSONArray().put(inner))));
        page.put(0,obj("id","block","symbol","outer","x",0,"y",0));
        page.put(obj("id","block_entry","type","text","width",100,"height",30,"x",0,"y",601,"text","其他"));
        JSONObject result = StudioV2.edit(doc,obj("op","detach","id","block"));
        assertEquals("其他",find(result,"block_entry").getString("text"));
        assertEquals("column",find(result,"block_entry_stack1").getString("layout"));
        assertEquals("block_entry_0_label",find(result,"block_entry_0").getJSONObject("action").getString("target"));
        assertEquals(227,find(StudioLayout.resolve(result,280),"block_entry_1").getInt("y"));
    }

    @Test public void fixedModeIsExplicitAndCapacityFailuresDoNotFlatten() throws Exception {
        JSONObject doc = draft(false);
        assertThrows(IllegalArgumentException.class,()->StudioV2.edit(doc,obj("op","detach","id","entry","fixed","yes")));
        JSONObject fixed = StudioV2.edit(doc,obj("op","detach","id","entry","fixed",true));
        assertEquals(229,find(fixed,"entry_1").getInt("y"));
        assertNull(find(fixed,"entry"));
        find(doc,"entry").put("autoHeight",false);
        JSONObject flat = StudioV2.edit(doc,obj("op","detach","id","entry"));
        assertEquals(189,find(flat,"entry_1").getInt("y"));
        JSONObject full = draft(false);
        find(full,"home").getJSONArray("children").put(0,obj("id","many","type","text","text","A",
                "width",120,"height",12,"x",0,"y",0,"autoHeight",true,"repeat",obj("count",128)));
        StudioV2.validate(full);
        assertThrows(IllegalArgumentException.class,()->StudioV2.edit(full,obj("op","detach","id","many")));
        assertTrue(find(full,"many").has("repeat"));
    }
}
