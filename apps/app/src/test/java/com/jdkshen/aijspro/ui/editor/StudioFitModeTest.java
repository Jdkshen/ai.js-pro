package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;
import static com.jdkshen.aijspro.ui.editor.StudioV2.*;
import static org.junit.Assert.*;

public class StudioFitModeTest {
    private JSONObject draft() {
        JSONObject title = obj("id","label","type","text","x",0,"y",0,"width",230,"height",36,
                "size",16,"text","我的");
        JSONObject card = obj("id","hero","type","card","x",30,"y",18,"width",300,"height",80,
                "radius",18,"paddingX",9,"paddingY",6,"children",new JSONArray().put(title));
        JSONObject page = obj("id","home","name","主页","width",360,"height",480,
                "background","#FFFFFF","children",new JSONArray().put(card));
        return obj("version",2,"pages",new JSONArray().put(page));
    }

    @Test public void fixedPageScalesBothAxesAndStyleWithoutDrift() throws Exception {
        JSONObject d = draft();
        String before = d.toString();
        for (int w : new int[]{280,800,360}) {
            JSONObject page = StudioLayout.resolve(d,w);
            JSONObject card = find(page,"hero");
            double ratio = w / 360.0;
            assertEquals(Math.round(330*ratio)-Math.round(30*ratio),card.getInt("width"));
            assertEquals(Math.round(98*ratio)-Math.round(18*ratio),card.getInt("height"));
            assertEquals(Math.round(18*ratio),card.getInt("radius"));
            assertEquals(Math.round(9*ratio),new StudioLayout.Insets(card).right);
            assertEquals(16*ratio,find(page,"label").getDouble("size"),0.001);
            assertEquals(Math.round(480*ratio),find(page,"home").getInt("height"));
        }
        assertEquals(before,d.toString());
        assertEquals("proportional",StudioV2Exporter.componentPayload(d,false,"home",280).getString("fitMode"));
    }

    @Test public void explicitModeOverridesAutoInBothDirections() throws Exception {
        JSONObject d=draft();
        find(d,"home").put("fitMode","width");
        assertEquals(80,find(StudioLayout.resolve(d,800),"hero").getInt("height"));
        find(d,"home").put("fitMode","auto");
        find(d,"label").put("autoHeight",true);
        assertEquals("width",StudioLayout.fitMode(find(d,"home")));
        find(d,"home").put("layout","column").put("fitMode","proportional");
        assertEquals(160,find(StudioLayout.resolve(d,720),"hero").getInt("height"));
        find(d,"home").put("fitMode","nope");
        assertThrows(IllegalArgumentException.class,()->validate(d));
    }

    @Test public void axisInsetsAndOverridesAreResolvedInOrder() throws Exception {
        JSONObject d=draft();
        JSONObject n=find(d,"hero").put("inset",5).put("padding",7).put("paddingRight",0);
        n.remove("paddingY");
        StudioLayout.Insets pad=new StudioLayout.Insets(n);
        assertEquals(9,pad.left);
        assertEquals(0,pad.right);
        assertEquals(7,pad.top);
        n.remove("padding");
        assertEquals(5,new StudioLayout.Insets(n).bottom);
        n.put("paddingX",-1);
        assertThrows(IllegalArgumentException.class,()->validate(d));
    }

    @Test public void partialDataOptInDoesNotChangeTheOriginalDraft() throws Exception {
        JSONObject d=draft();
        JSONArray list=find(d,"home").getJSONArray("children");
        list.put(obj("id","sw","type","switch","x",0,"y",140,"width",80,"height",56));
        list.put(obj("id","sld","type","slider","x",0,"y",200,"width",180,"height",56,"value",25));
        JSONObject args=obj("data",obj("sld",35.5,"sw",true));
        assertThrows(IllegalArgumentException.class,()->new StudioPreviewData(d,args));
        StudioPreviewData result=new StudioPreviewData(d,args.put("dataMode","partial"));
        assertTrue(result.dataErrors.has("sld"));
        assertTrue(result.design.find("sw").node.getBoolean("checked"));
        assertEquals(25,result.design.find("sld").node.getInt("value"));
        assertFalse(find(d,"sw").has("checked"));
    }

    @Test public void pageEditsMustNeverDeleteAControlByMistake() throws Exception {
        JSONObject d=draft();
        JSONObject other=obj("id","second","name","下一页","width",360,"height",480,
                "background","#FFFFFF","children",new JSONArray());
        d.getJSONArray("pages").put(other);
        JSONObject moved=edit(d,obj("op","movePage","id","second","index",0));
        assertEquals("second",moved.getJSONArray("pages").getJSONObject(0).getString("id"));
        JSONObject one=edit(moved,obj("op","deletePage","id","second"));
        assertEquals(1,one.getJSONArray("pages").length());
        assertThrows(IllegalArgumentException.class,()->edit(d,obj("op","deletePage","id","hero")));
        assertThrows(IllegalArgumentException.class,()->edit(one,obj("op","deletePage","id","home")));
    }
}
