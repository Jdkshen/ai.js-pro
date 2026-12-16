package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;
import static org.junit.Assert.*;

public class StudioCanvasDragTest {
    private static JSONObject text(String id) {
        return obj("id",id,"type","text","text",id,"x",20,"y",12,"width",60,"height",36);
    }

    private static StudioDesign design(String layout, JSONObject... controls) {
        JSONArray children=new JSONArray();
        for (JSONObject c : controls) children.put(c);
        JSONObject card=obj("id","card1","type","card","x",32,"y",44,"width",270,"height",210,
                "layout",layout,"gap",8,"paddingLeft",13,"paddingTop",11,"children",children);
        JSONObject page=obj("id","page1","name","主页面","width",340,"height",560,"background","#F3F5FA",
                "children",new JSONArray().put(card));
        return new StudioDesign(obj("version",2,"pages",new JSONArray().put(page)));
    }

    @Test public void previewUsesTheFingerDeltaRatherThanAccumulatingOrCommittingIntermediateMoves() {
        StudioDesign model=design("absolute",text("title"));
        StudioDesign.Layer title=model.find("title");
        StudioDesign.Drag drag=model.new Drag(title,false);
        drag.preview(45,0,0);
        drag.preview(58,29,0);
        assertEquals(78,drag.x);
        assertEquals(41,drag.y);
        assertEquals(65,title.left);
        assertEquals(67,title.top);
        assertFalse(model.canUndo());
        model.update(title,drag.props());
        assertEquals(123,model.selected.left);
        assertEquals(96,model.selected.top);
        model.undo();
        assertFalse(model.canUndo());
        assertEquals(65,model.find("title").left);
        model.redo();
        assertEquals(123,model.find("title").left);
    }

    @Test public void cancelledOrStationaryDragDoesNotModifySourceOrUndo() {
        StudioDesign model=design("absolute",text("title"));
        String old=model.doc.toString();
        StudioDesign.Drag drag=model.new Drag(model.find("title"),false);
        drag.preview(-99,-999,5);
        assertEquals(0,drag.x);
        assertEquals(0,drag.y);
        drag.preview(0,0,7);
        assertFalse(drag.changed());
        assertEquals(old,model.doc.toString());
        assertFalse(model.canUndo());
    }

    @Test public void resizingChangesOnlyTheRequestedAxisAndItsSizingRule() throws Exception {
        StudioDesign model=design("absolute",text("label").put("fillWidth",true).put("autoHeight",true));
        StudioDesign.Layer label=model.find("label");
        StudioDesign.Drag resize=model.new Drag(label,true);
        resize.preview(-24,0,0);
        assertTrue(resize.changed());
        assertFalse(resize.props().has("height"));
        assertFalse(resize.props().has("autoHeight"));
        model.update(label,resize.props());
        assertEquals(label.w()-24,model.selected.w());
        assertTrue(model.selected.node.optBoolean("autoHeight"));
        assertFalse(model.selected.node.optBoolean("fillWidth"));
    }

    @Test public void flowReordersSiblingsAndPreservesGapPaddingAndRawCoordinates() {
        for (String layout:new String[]{"row","column"}) {
            boolean row=layout.equals("row");
            StudioDesign model=design(layout,text("a"),text("b"),text("c"));
            StudioDesign.Drag drag=model.new Drag(model.find("a"),false);
            drag.preview(row?68:0,row?0:44,5);
            assertEquals(1,drag.target);
            assertEquals(row?-68:-44,drag.siblingShift(1));
            assertEquals(0,drag.siblingShift(2));
            model.move(drag.item,drag.item.parent,drag.target);
            assertEquals("b",model.find("card1").children().optJSONObject(0).optString("id"));
            assertEquals(20,model.find("a").node.optInt("x"));
            assertEquals(12,model.find("a").node.optInt("y"));
            assertEquals(45+(row?68:0),model.find("a").left);
            assertEquals(55+(row?0:44),model.find("a").top);
            model.undo();
            assertEquals(0,model.find("a").index);
        }
    }

    @Test public void flowCannotCrossALockedSibling() throws Exception {
        StudioDesign model=design("row",text("a"),text("b").put("locked",true),text("c"));
        StudioDesign.Drag drag=model.new Drag(model.find("c"),false);
        drag.preview(-200,0,5);
        assertEquals(2,drag.target);
        assertFalse(drag.changed());
    }
}
