package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;
import static org.junit.Assert.*;

public class StudioLiveGeometryTest {
    private static JSONObject text(String id) {
        return obj("id",id,"type","text","text",id,"width",60,"height",36,"x",10,"y",12);
    }

    private static StudioDesign sample(String layout) {
        JSONObject group=obj("id","group","type","group","x",24,"y",28,"width",240,"height",180,
                "padding",8,"layout",layout,"gap",8,
                "children",new JSONArray().put(text("a")).put(text("b")).put(text("c")));
        JSONObject card=obj("id","card","type","card","x",18,"y",30,"width",300,"height",270,
                "padding",10,"children",new JSONArray().put(group));
        JSONObject page=obj("id","page1","name","主页面","width",360,"height",640,
                "background","#F6F7F8","children",new JSONArray().put(card));
        return new StudioDesign(obj("version",2,"pages",new JSONArray().put(page)));
    }

    private static StudioLive.Geometry link(StudioDesign model,boolean groupEditable) {
        JSONArray matches=new JSONArray();
        // Different order and non-consecutive indices: changes must follow IDs, not row numbers.
        matches.put(obj("index",31,"id","c","editable",true));
        matches.put(obj("index",8,"id","a","editable",true));
        matches.put(obj("index",54,"id","card","editable",true));
        matches.put(obj("index",20,"id","group","editable",groupEditable));
        matches.put(obj("index",9,"id","b","editable",true));
        return new StudioLive.Geometry(model,obj("pageId","page1","matches",matches));
    }

    private static void delta(JSONArray changes,int index,int dx,int dy,int dw,int dh) throws Exception {
        int hits=0;
        for (int i=0;i<changes.length();i++) {
            JSONObject value=changes.getJSONObject(i);
            if (value.getInt("index")!=index) continue;
            hits++;
            assertEquals("dx",dx,value.getInt("dx"));
            assertEquals("dy",dy,value.getInt("dy"));
            assertEquals("dw",dw,value.getInt("dw"));
            assertEquals("dh",dh,value.getInt("dh"));
        }
        assertEquals("one delta for index "+index,1,hits);
    }

    @Test public void dragAndResizeAreAbsoluteAndCancellingRestoresOriginal() throws Exception {
        StudioDesign model=sample("absolute");
        StudioLive.Geometry geometry=link(model,true);
        StudioDesign.Drag drag=model.new Drag(model.find("a"),false);
        drag.preview(12,15,0);
        delta(geometry.changes(model,drag),8,12,15,0,0);
        drag.preview(41,18,0);
        delta(geometry.changes(model,drag),8,41,18,0,0);
        delta(geometry.changes(model,drag),8,41,18,0,0);
        delta(geometry.changes(model,null),8,0,0,0,0);
        assertFalse(model.canUndo());
        StudioDesign.Drag resize=model.new Drag(model.find("a"),true);
        resize.preview(-9,17,0);
        delta(geometry.changes(model,resize),8,0,0,-9,17);
        model.update(resize.item,resize.props());
        delta(geometry.changes(model,null),8,0,0,-9,17);
        model.undo();
        delta(geometry.changes(model,null),8,0,0,0,0);
        model.redo();
        delta(geometry.changes(model,null),8,0,0,-9,17);
    }

    @Test public void linkedChildMovesRelativeToNearestEditableAncestorOnly() throws Exception {
        for(boolean linked:new boolean[]{true,false}) {
            StudioDesign model=sample("absolute");
            StudioLive.Geometry geometry=link(model,linked);
            StudioDesign.Drag drag=model.new Drag(model.find("card"),false);
            drag.preview(15,30,0);
            JSONArray first=geometry.changes(model,drag);
            assertEquals(linked?5:4,first.length());
            delta(first,54,15,30,0,0);
            delta(first,8,0,0,0,0);
            model.update(drag.item,drag.props());
            StudioDesign.Drag group=model.new Drag(model.find("group"),false);
            group.preview(6,-5,0);
            JSONArray second=geometry.changes(model,group);
            if (linked) delta(second,20,6,-5,0,0);
            delta(second,54,15,30,0,0);
            delta(second,8,linked?0:6,linked?0:-5,0,0);
            model.update(group.item,group.props());
            StudioDesign.Drag label=model.new Drag(model.find("a"),false);
            label.preview(8,1,0);
            delta(geometry.changes(model,label),8,linked?8:14,linked?1:-4,0,0);
            model.update(label.item,label.props());
            delta(geometry.changes(model,null),8,linked?8:14,linked?1:-4,0,0);
            model.undo();
            model.undo();
            model.undo();
            delta(geometry.changes(model,null),8,0,0,0,0);
            delta(geometry.changes(model,null),54,0,0,0,0);
        }
    }

    @Test public void flowSiblingShiftIsReversibleAndFollowsIndexAfterCommit() throws Exception {
        for(String layout:new String[]{"row","column"}) {
            boolean row=layout.equals("row");
            StudioDesign model=sample(layout);
            StudioLive.Geometry geometry=link(model,true);
            StudioDesign.Drag drag=model.new Drag(model.find("a"),false);
            int dx=row?68:0,dy=row?0:44;
            drag.preview(dx,dy,0);
            assertEquals(1,drag.target);
            JSONArray preview=geometry.changes(model,drag);
            delta(preview,8,dx,dy,0,0);
            delta(preview,9,-dx,-dy,0,0);
            delta(preview,31,0,0,0,0);
            delta(geometry.changes(model,null),9,0,0,0,0);
            model.move(drag.item,drag.item.parent,drag.target);
            delta(geometry.changes(model,null),8,dx,dy,0,0);
            delta(geometry.changes(model,null),9,-dx,-dy,0,0);
            model.undo();
            delta(geometry.changes(model,null),8,0,0,0,0);
            delta(geometry.changes(model,null),9,0,0,0,0);
        }
    }

    @Test public void missingAndReparentedTargetsRejectWholeBatch() throws Exception {
        StudioDesign model=sample("absolute");
        StudioLive.Geometry geometry=link(model,true);
        model.delete(model.find("b"));
        IllegalStateException missing=assertThrows(IllegalStateException.class,()->geometry.changes(model,null));
        assertTrue(missing.getMessage().contains("删除"));
        model.undo();
        delta(geometry.changes(model,null),9,0,0,0,0);
        model.move(model.find("b"),model.find("card"),1);
        IllegalStateException moved=assertThrows(IllegalStateException.class,()->geometry.changes(model,null));
        assertTrue(moved.getMessage().contains("层级"));
        model.undo();
        delta(geometry.changes(model,null),9,0,0,0,0);
    }
}
