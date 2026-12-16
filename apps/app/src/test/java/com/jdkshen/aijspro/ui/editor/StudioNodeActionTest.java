package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;
import org.junit.Test;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;
import static com.jdkshen.aijspro.ui.editor.StudioV2.find;
import static org.junit.Assert.*;

public class StudioNodeActionTest {
    private static JSONObject nested() throws Exception {
        JSONObject doc = StudioV2.sample();
        JSONObject hero = find(doc, "hero");
        JSONObject group = obj("id", "content", "type", "group", "x", 0, "y", 0, "width", 270, "height", 122,
                "children", hero.getJSONArray("children"), "action", obj("type", "close"));
        hero.put("children", new JSONArray().put(group)).put("action", obj("type", "page", "target", "page2"));
        find(doc, "title").put("action", obj("type", "setText", "target", "status", "value", "测试点击"));
        return doc;
    }

    private static JSONObject item(JSONObject payload, String id) throws Exception {
        JSONArray items = payload.getJSONArray("items");
        for (int i = 0; i < items.length(); i++) {
            JSONObject row = items.getJSONObject(i);
            if (id.equals(row.getString("id"))) return row;
        }
        throw new AssertionError("Missing binding " + id);
    }

    private static JSONObject panel(String code) throws Exception {
        return (JSONObject) new JSONTokener(code.substring("var panel = ".length())).nextValue();
    }

    @Test public void everyWidgetCanDeclareAnActionAndProduceAPreviewClick() throws Exception {
        JSONObject doc = nested();
        find(doc,"page1").getJSONArray("children")
                .put(obj("id","art","type","image","x",12,"y",400,"width",80,"height",80,"text",""))
                .put(obj("id","add","type","fab","x",120,"y",400,"width",52,"height",52,"text","+"));
        for (String id : new String[]{"taskName","alerts","keep","threshold","line","meter","art","add"})
            find(doc,id).put("action",obj("type","close"));
        StudioV2.validate(doc);
        for (boolean material : new boolean[]{false, true}) {
            JSONObject payload = panel(StudioV2Exporter.panelSource(doc,material));
            for (String id : new String[]{"hero","content","title","settings","run","art","add","meter",
                    "taskName","alerts","keep","threshold","line"}) {
                JSONObject row = item(payload,id);
                assertTrue(id,row.has("action"));
                assertFalse(id,row.optBoolean("hidden"));
                String page = java.util.Arrays.asList("taskName","alerts","keep","threshold","line").contains(id)
                        ? "page2" : "page1";
                StudioPreviewData data = new StudioPreviewData(doc,obj("pageId",page,"clickId",id));
                assertEquals(id,data.click.id);
            }
        }
    }

    @Test public void innermostListenerWinsAndHiddenSubtreesRejectClicks() throws Exception {
        JSONObject doc = nested();
        assertEquals("title",new StudioPreviewData(doc,obj("clickId","title")).click.id);
        StudioPreviewData passive = new StudioPreviewData(doc,obj("clickId","badge"));
        assertEquals("content",passive.click.id);
        assertEquals("badge",passive.requestedClickId);
        find(doc,"content").remove("action");
        assertEquals("hero",new StudioPreviewData(doc,obj("clickId","badge")).click.id);
        find(doc,"hero").put("hidden",true);
        for (String[] problem : new String[][]{{"title","已隐藏"},{"hero","已隐藏"},{"absent","找不到控件"},
                {"page1","不能是页面"},{"alerts","pageId=page2"}}) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () ->
                    new StudioPreviewData(doc,obj("clickId",problem[0])));
            assertTrue(error.getMessage(),error.getMessage().contains(problem[1]));
        }
        assertTrue(item(panel(StudioV2Exporter.panelSource(doc,false)), "title").getBoolean("hidden"));
        assertFalse(item(panel(StudioV2Exporter.panelSource(doc,false,false,true)), "title").has("hidden"));
        assertTrue(item(StudioV2Exporter.componentPayload(doc,false,"page1",0), "badge").getBoolean("hidden"));
    }

    @Test public void componentActionsAreOptInAcrossEnginesAndNeverEmbedOtherPages() throws Exception {
        JSONObject doc = nested();
        for (String engine : new String[]{"rhino","quickjs","node"}) {
            for (boolean actions : new boolean[]{false,true}) {
                String code = StudioComponent.source(doc,engine,"page1",0,"",actions);
                JSONObject payload = (JSONObject)new JSONTokener(code.substring(
                        code.indexOf("var studioPage = ") + "var studioPage = ".length())).nextValue();
                for (String id : new String[]{"hero","content","title","settings","run"})
                    assertEquals(id,actions,item(payload,id).has("action"));
                assertEquals(actions,code.contains("测试点击"));
                assertFalse(code.contains("studio_optionsTitle"));
            }
        }
    }

    @Test public void scrollBindsItsContentWithoutChangingThePublicViewOrWrappingChildren() throws Exception {
        JSONObject doc = nested();
        find(doc,"hero").put("scroll",true).put("height",86);
        find(doc,"content").remove("action");
        for (boolean material : new boolean[]{false,true}) {
            String script = StudioV2Exporter.panelSource(doc,material);
            assertEquals("_tap_hero",item(panel(script),"hero").getString("tapId"));
            assertFalse(item(panel(script),"title").has("tapId"));
            String legacy = StudioV2Exporter.panelSource(doc,material,false,false,true);
            assertFalse(legacy.contains("_tap_hero"));
            for (boolean include : new boolean[]{false,true}) {
                JSONObject component = StudioV2Exporter.componentPayload(doc,material,"page1",0,include);
                String xml = component.getString("xml");
                assertTrue(xml.contains("id=\"studio_hero\""));
                assertTrue(xml.contains("id=\"studio__tap_hero\""));
                assertEquals(xml.indexOf("studio__tap_hero"),xml.lastIndexOf("studio__tap_hero"));
                assertEquals("_tap_hero",item(component,"hero").getString("tapId"));
                assertEquals(include,item(component,"hero").has("action"));
                assertFalse(item(component,"title").has("tapId"));
            }
        }
        find(doc,"hero").remove("action");
        assertFalse(StudioV2Exporter.panelSource(doc,false).contains("_tap_hero"));
        // The component can still receive options.on.hero at mount time.
        assertEquals("_tap_hero",item(StudioV2Exporter.componentPayload(doc,false,"page1",0),"hero").getString("tapId"));
    }

    @Test public void allActionsKeepTheOriginalReferenceAndFieldChecks() throws Exception {
        for (JSONObject action : new JSONObject[]{obj("type","page","target","absent"),
                obj("type","close","code","ignored"),obj("type","setText","target","optionsTitle","value","x"),
                obj("type","setText","target","content","value","x")}) {
            JSONObject doc = nested();
            find(doc,"hero").put("action",action);
            assertThrows(IllegalArgumentException.class,() -> StudioV2.validate(doc));
            assertThrows(IllegalArgumentException.class,() ->
                    StudioV2Exporter.componentPayload(doc,false,"page1",320,false));
        }
    }
}
