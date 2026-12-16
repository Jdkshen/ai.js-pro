package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;
import static org.junit.Assert.*;

public class StudioPatternWorkflowTest {
    @Test public void sharedSampleSupportsLinkedEditsOnBothPagesAndUndo() throws Exception {
        JSONObject d=StudioBridge.call(null,obj("version",2,"example","patterns")).getJSONObject("sample");
        JSONObject valid=StudioBridge.call(null,obj("action","validate","document",d));
        assertTrue(valid.toString(),valid.getBoolean("valid"));
        assertTrue(valid.toString(),valid.getBoolean("layoutOk"));
        StudioDesign design=new StudioDesign(d);
        assertEquals("mix",design.sourceId(design.find("mix_1_name")));
        assertEquals("mix_1",design.instance(design.find("mix_1_name")).id);
        assertEquals("专注",design.find("mix_1_name").node.getString("text"));
        JSONObject symbol=new JSONObject(d.getJSONObject("symbols").getJSONObject("playlist").toString());
        symbol.getJSONArray("children").getJSONObject(0).put("size",19);
        design.perform(obj("op","setSymbol","id","playlist","node",symbol),"mix_1");
        for(String key:new String[]{"mix_0_name","mix_1_name","mix_2_name","picked_name"})
            assertEquals(19,design.find(key).node.getInt("size"));
        design.undo();
        assertEquals(17,design.find("picked_name").node.getInt("size"));
        design.redo();
        assertEquals(19,design.find("mix_2_name").node.getInt("size"));
        design.perform(obj("op","detach","id","mix"),"mix_1");
        assertFalse(design.linked(design.selected));
        assertEquals("已选择 · 专注",design.selected.node.getJSONObject("action").getString("value"));
        assertTrue(design.linked(design.find("picked_name")));
        assertThrows(IllegalArgumentException.class,()->design.perform(obj("op","deleteSymbol","id","playlist"),"home"));
        design.perform(obj("op","detach","id","picked"),"picked");
        design.perform(obj("op","deleteSymbol","id","playlist"),"home");
        assertFalse(design.doc.has("symbols"));
    }

    @Test public void templateIdsAreLocalAndDetachPreservesFlowSpacing() throws Exception {
        JSONObject doc=StudioPatternSample.create();
        JSONObject card=obj("id","row","type","card","x",0,"y",0,"width",280,"height",54,"repeat",obj("count",2,"gap",12),
                "children",new JSONArray().put(obj("id","summary","type","text","text","行","x",0,"y",0,"width",160,"height",40)));
        JSONArray items=StudioV2.find(doc,"home").getJSONArray("children");
        items.put(0,obj("id","flow","type","group","layout","column","x",0,"y",0,"width",300,"height",140,
                "children",new JSONArray().put(card)));
        items.put(1,obj("type","text","id","summary","x",0,"y",170,"width",200,"height",48,"text","外部"));
        JSONObject next=StudioV2.edit(doc,obj("op","update","id","summary","props",obj("text","全局")));
        assertEquals("全局",StudioV2.find(next,"summary").getString("text"));
        JSONObject detached=StudioV2.edit(next,obj("op","detach","id","row"));
        assertEquals("行",StudioV2.find(detached,"row_0_summary").getString("text"));
        assertEquals(12,StudioV2.find(detached,"flow").getInt("gap"));
    }

    @Test public void makeSymbolAndModifyListWithoutChangingOriginal() throws Exception {
        JSONObject doc=StudioPatternSample.create();
        StudioDesign design=new StudioDesign(doc);
        design.perform(obj("op","makeSymbol","id","shuffle","symbol","preference"),"shuffle");
        assertTrue(design.linked(design.selected));
        assertEquals("switch",design.selected.node.getString("type"));
        JSONObject props=obj("repeat",obj("data",new JSONArray().put(obj("title","仅一行","note","收藏"))));
        design.perform(obj("op","update","id","mix","props",props),"mix");
        assertEquals("mix_0",design.selected.id);
        assertNull(design.find("mix_1"));
        assertEquals("仅一行",design.find("mix_0_name").node.getString("text"));
        assertEquals(3,StudioV2.find(doc,"mix").getJSONObject("repeat").getJSONArray("data").length());
        assertFalse(doc.getJSONObject("symbols").has("preference"));
    }
}
