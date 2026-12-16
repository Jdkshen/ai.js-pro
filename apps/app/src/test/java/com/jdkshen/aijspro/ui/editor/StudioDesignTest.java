package com.jdkshen.aijspro.ui.editor;

import org.json.JSONObject;
import org.junit.Test;
import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;
import static org.junit.Assert.*;

public class StudioDesignTest {
    @Test public void cameraCanCenterEitherPageAndPanPastMidpoint() {
        assertEquals(30f,StudioDesign.offset(30,340,620,16,true),.1f);
        assertEquals(-310f,StudioDesign.offset(-310,340,620,16,true),.1f);
        assertEquals(-10f,StudioDesign.offset(-10,340,620,16,false),.1f);
        assertEquals(-296f,StudioDesign.offset(-900,340,620,16,false),.1f);
    }
    @Test public void everyPaletteButtonAddsAValidNode() {
        StudioDesign d=new StudioDesign(StudioV2.sample());
        d.addPage();
        String id=d.selected.id;
        for(String type: StudioDesign.TYPES) {
            d.add(type,d.find(id));
            assertEquals(type,d.selected.type);
            assertTrue(d.selected.w()>=8 && d.selected.h()>=8);
            assertSame(d.selected.page,d.find(id));
        }
        assertEquals(13,d.find(id).children().length());
        StudioV2.validate(d.doc);
    }

    @Test public void dragAndSnapAreRelativeToTheContainer() {
        StudioDesign d=new StudioDesign(StudioV2.sample());
        StudioDesign.Layer l=d.find("status");
        assertEquals(34,l.left);
        assertEquals(114,l.top);
        StudioDesign.Snap s=d.snap(l,true,3,120,5);
        assertEquals(0,s.result);
        assertEquals(0,s.guide);
        assertEquals(76,d.snap(l,true,75,120,5).result);
        // The right edge at 138 is inside tolerance of the padded parent's center at 136.
        assertEquals(136,d.snap(l,true,18,120,5).guide);
        assertEquals(-1,d.snap(l,true,32,120,5).guide);
        d.update(l,obj("x",s.result,"y",79));
        assertEquals(113,d.selected.top);
        d.undo();
        assertEquals(114,d.find("status").top);
        d.redo();
        assertEquals(113,d.find("status").top);
    }

    @Test public void reorderAndLockProtectDescendantsAndHistory() {
        StudioDesign d=new StudioDesign(StudioV2.sample());
        d.move(d.find("status"),d.find("hero"),0);
        assertEquals("status",d.find("hero").children().optJSONObject(0).optString("id"));
        d.update(d.find("hero"),obj("locked",true));
        assertTrue(d.find("status").locked);
        try { d.delete(d.find("status")); fail(); } catch(IllegalArgumentException expected) { }
        d.undo();
        assertFalse(d.find("status").locked);
        d.update(d.find("hero"),obj("hidden",true));
        assertTrue(d.find("status").hidden);
        assertFalse(d.canRedo());
    }

    @Test public void duplicateDeleteAndCrossParentDropAreAtomic() {
        StudioDesign d=new StudioDesign(StudioV2.sample());
        d.duplicate(d.find("hero"));
        String id=d.selected.id;
        assertFalse(id.equals("hero"));
        d.move(d.find("note"),d.find(id),0);
        assertEquals(id,d.find("note").parent.id);
        d.undo();
        assertEquals("page1",d.find("note").parent.id);
        d.delete(d.find(id));
        assertNull(d.find(id));
        d.undo();
        assertNotNull(d.find(id));
        String original=d.doc.toString();
        try { d.move(d.find("status"),d.find("page2"),0); fail(); } catch (IllegalArgumentException expected) { }
        assertEquals(original,d.doc.toString());
    }

    @Test public void legacyWritesPreserveTheOriginalListenerOrRefuse() throws Exception {
        String raw="\"ui\";\nui.layout(<vertical><text id=\"title\" text=\"Title\"/><button id=\"btn\" text=\"Test\"/></vertical>);\n"
                +"ui.btn.on('click', function() { toast('unchanged'); });";
        StudioLegacy old=StudioLegacy.parse(raw);
        JSONObject flow=old.document();
        StudioDesign d=new StudioDesign(StudioV2.upgrade(flow));
        d.update(d.find("title"),obj("text","修改后","size",31));
        String copy=old.rewrite(d.doc);
        assertTrue(copy.contains("修改后"));
        assertTrue(copy.endsWith(raw.substring(raw.indexOf("ui.btn"))));
        assertEquals("Title",old.document().getJSONObject("root").getJSONArray("children").getJSONObject(0).getString("text"));
        d.update(d.find("title"),obj("x",23));
        String moved=old.rewrite(d.doc);
        assertTrue(moved.contains("marginLeft=\"23\""));
        assertTrue(moved.endsWith(raw.substring(raw.indexOf("ui.btn"))));
        d.update(d.find("btn"),obj("action",obj("type","close")));
        try { old.rewrite(d.doc); fail(); } catch (IllegalArgumentException expected) { }
    }

    @Test public void importThemeDoesNotChangePositionsOrActions() throws Exception {
        JSONObject original=StudioV2.sample();
        byte[] input="---\ncolors:\n  primary: '#2a42cf'\n  surface: '#F8F3FF'\n---".getBytes("UTF-8");
        JSONObject after=StudioStitch.read(new java.io.ByteArrayInputStream(input),original).get(0).document;
        assertEquals("#F8F3FF",StudioV2.find(after,"page2").getString("background"));
        assertEquals(StudioV2.find(original,"run").getInt("x"),StudioV2.find(after,"run").getInt("x"));
        assertEquals("status",StudioV2.find(after,"run").getJSONObject("action").getString("target"));
        JSONObject mcp=StudioBridge.call(null,obj("action","import_stitch","document",original,
                "source",new String(input,"UTF-8"))).getJSONObject("document");
        assertEquals("#F8F3FF",StudioV2.find(mcp,"page2").getString("background"));
        assertEquals(2,mcp.getJSONArray("pages").length());
        assertNotEquals(after.toString(),original.toString());
    }
}
