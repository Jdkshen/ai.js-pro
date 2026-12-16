package com.jdkshen.aijspro.ui.editor;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class StudioLegacyPositionTest {
    private static JSONObject canvas(String source) {
        StudioLegacy legacy=StudioLegacy.parse(source);
        assertNotNull(legacy);
        return legacy.canvas(legacy.document());
    }

    private static void assertPosition(JSONObject doc,String id,int x,int y) throws Exception {
        JSONObject node=StudioV2.find(doc,id);
        assertNotNull(id,node);
        assertEquals(id+".x",x,node.getInt("x"));
        assertEquals(id+".y",y,node.getInt("y"));
    }

    @Test public void weightedFloatyTitleMovesInPlaceAndDoesNotMoveIcons() throws Exception {
        String source="exports.show=()=>{const win=$floaty.rawWindow(<horizontal><card visibility='gone'>"
                +"<vertical><horizontal h='{{header()}}px' gravity='right|center_vertical'>"
                +"<text id='title' layout_gravity='left|center_vertical' marginLeft='5' layout_weight='1' text='标题'/>"
                +"<img id='icon' w='48' h='48' src='@drawable/ic_close'/></horizontal></vertical>"
                +"</card></horizontal>); win.icon.on('click',onClose);return win;}";
        JSONObject doc=canvas(source);
        int icon=StudioV2.find(doc,"icon").getInt("x");
        assertPosition(doc,"title",5,12);
        StudioV2.find(doc,"title").put("x",21).put("y",20);
        String changed=StudioLegacy.parse(source).rewrite(doc);
        assertTrue(changed.contains("layout_weight='1'"));
        assertTrue(changed.contains("h='{{header()}}px'"));
        assertTrue(changed.contains("visibility='gone'"));
        assertTrue(changed.endsWith("win.icon.on('click',onClose);return win;}"));
        assertFalse(changed.contains("translation"));
        JSONObject again=canvas(changed);
        assertPosition(again,"title",21,20);
        assertPosition(again,"icon",icon,0);
        assertEquals(changed,StudioLegacy.parse(changed).rewrite(again));
    }

    @Test public void nestedFrameTrailingGravityUsesRightAndBottom() throws Exception {
        String src="ui.layout(<vertical><frame w='320' h='200'><text id='msg' w='80' h='24' text='提示' "
                +"layout_gravity='right|bottom' margin='-5dp 7dp 10dp 12dp'/></frame></vertical>);";
        JSONObject doc=canvas(src);
        assertPosition(doc,"msg",230,164);
        StudioV2.find(doc,"msg").put("x",212).put("y",160);
        String changed=StudioLegacy.parse(src).rewrite(doc);
        assertEquals(src.replace("10dp 12dp","28dp 16dp"),changed);
        assertPosition(canvas(changed),"msg",212,160);
    }

    @Test public void flowDoesNotDoubleApplyAnEarlierSiblingMove() throws Exception {
        for(String axis:new String[]{"x","y"}) {
            String name=axis.equals("x")?"horizontal":"vertical";
            String src="ui.layout(<"+name+"><text id='a' w='30' h='24' text='A'/>"
                    +"<text id='b' w='30' h='24' text='B'/><text id='c' w='30' h='24' text='C'/></"+name+">);";
            JSONObject doc=canvas(src);
            JSONObject a=StudioV2.find(doc,"a"),b=StudioV2.find(doc,"b");
            int c=StudioV2.find(doc,"c").getInt(axis);
            a.put(axis,a.getInt(axis)+10);
            b.put(axis,b.getInt(axis)+18);
            String changed=StudioLegacy.parse(src).rewrite(doc);
            assertFalse(changed.contains("translation"));
            assertFalse(changed.contains("<frame"));
            JSONObject again=canvas(changed);
            assertEquals(a.getInt(axis),StudioV2.find(again,"a").getInt(axis));
            assertEquals(b.getInt(axis),StudioV2.find(again,"b").getInt(axis));
            assertEquals(c+18,StudioV2.find(again,"c").getInt(axis));
        }
    }

    @Test public void floatingStyleAndPositionCanChangeTogetherAcrossEngines() throws Exception {
        String xml="<frame w=\"320\" h=\"560\"><text id=\"label\" text=\"Before\" margin=\"10 20\"/></frame>";
        for (String src:new String[]{"\"ui rhino\";ui.layout("+xml+");",
                "\"ui quickjs\";ui.layout('"+xml+"');",
                "\"ui nodejs\";class Screen {get layoutXml(){return \u0060"+xml+"\u0060;}}"}) {
            JSONObject doc=canvas(src);
            StudioV2.find(doc,"label").put("x",31).put("y",36).put("text","After");
            String changed=StudioLegacy.parse(src).rewrite(doc);
            assertEquals(src.replace("Before","After").replace("10 20","31 36 10 20"),changed);
            assertPosition(canvas(changed),"label",31,36);
        }
    }

    @Test public void ambiguousAndDynamicAttributesCannotBeOverwritten() throws Exception {
        for (String attr:new String[]{"marginLeft='{{value}}'","margin='@dimen/spacing'",
                "margin='3' marginLeft='4'","translationX='5'","marginStart='4'",
                "marginLeft='4px'","layout_gravity='{{alignment}}'"}) {
            String src="ui.layout(<horizontal><text id='notice' text='提示' "+attr+"/></horizontal>);";
            JSONObject doc=canvas(src);
            StudioV2.find(doc,"notice").put("x",31);
            StudioLegacy old=StudioLegacy.parse(src);
            IllegalArgumentException error=assertThrows(IllegalArgumentException.class,()->old.rewrite(doc));
            assertTrue(error.getMessage(),error.getMessage().contains("notice"));
            assertEquals(src,old.rewrite(canvas(src)));
        }
    }
}
