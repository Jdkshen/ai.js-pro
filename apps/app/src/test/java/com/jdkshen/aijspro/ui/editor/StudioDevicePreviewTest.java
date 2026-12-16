package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.UUID;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;
import static org.junit.Assert.*;

public class StudioDevicePreviewTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private JSONObject draft() {
        return obj("version",2, "theme",obj("ice","#D3EFF5"), "pages",new JSONArray().put(
                obj("id","mine", "name","我的", "width",340, "height",480, "background","#FFFFFF",
                        "layout","column", "padding",12, "gap",8, "scroll",true,
                        "children",new JSONArray()
                                .put(obj("id","count", "type","text", "x",9, "y",11, "width",80, "height",40,
                                        "text","0", "autoHeight",true, "fillWidth",true))
                                .put(obj("id","black", "type","switch", "x",0, "y",0, "width",240,
                                        "height",48, "checked",false))
                                .put(obj("id","history", "type","button", "x",0, "y",0, "width",240,
                                        "height",48, "text","听歌历史", "background","$ice"))
                                .put(obj("id","pic", "type","image", "x",0, "y",0, "width",240,
                                        "height",96, "text","/sdcard/private.jpg"))
                                .put(obj("id","secret", "type","input", "x",0, "y",0, "width",240,
                                        "height",48, "password",true)))));
    }

    @Test public void mockValuesAreLocalAndLayoutUsesActualWidth() throws Exception {
        JSONObject document = draft();
        String source = document.toString();
        StudioPreviewData preview = new StudioPreviewData(document, obj("pageId","mine","widthDp",360,
                "clickId","history", "data",obj("count",138, "black",true, "secret","pass")));
        assertEquals(source, document.toString());
        assertEquals("history", preview.click.id);
        assertFalse(preview.click.node.has("action"));
        assertEquals(336, preview.design.find("count").w());
        assertEquals("138", preview.design.find("count").node.getString("text"));
        assertTrue(preview.design.find("black").node.getBoolean("checked"));
        assertEquals("#D3EFF5", preview.click.node.getString("background"));
        assertEquals("#192333",StudioExporter.buttonForeground("#D3EFF5"));
        assertEquals("",preview.design.find("pic").node.getString("text"));
        assertEquals("••••",preview.inputs.get("secret"));
        assertEquals(0,StudioLayout.warnings(preview.design.doc).length());
        StudioPreviewData narrow = new StudioPreviewData(document,obj("widthDp",240));
        JSONObject warning = StudioLayout.warnings(narrow.design.doc).getJSONObject(0);
        assertEquals("black",warning.getString("id"));
        assertEquals(216,warning.getInt("availableWidth"));
    }

    @Test public void mockTextReflowsBeforeMeasuringAndNeverPersists() throws Exception {
        JSONObject doc = draft();
        StudioPreviewData first = new StudioPreviewData(doc,obj());
        StudioPreviewData second = new StudioPreviewData(doc,obj("data",obj("count","a\nb\nc\nd")));
        assertNull(second.click);
        assertTrue(second.design.find("black").top > first.design.find("black").top);
        assertEquals("0", StudioV2.find(doc,"count").getString("text"));
    }

    @Test public void setTextRemeasuresBeforeNextStepInBothDirections() throws Exception {
        JSONObject doc = draft();
        JSONObject page = StudioV2.find(doc, "mine");
        page.put("width",300).put("height",280).put("gap",6);
        page.getJSONArray("children").remove(4);
        page.getJSONArray("children").remove(3);
        StudioV2.find(doc,"count").put("fillWidth",false).put("width",144).put("size",15);
        StringBuilder longText = new StringBuilder();
        for (int i=0; i<27; i++) longText.append("长文字排版重测示例");
        JSONArray sequence = new JSONArray().put(obj("op","click","id","history"))
                .put(obj("op","click","id","black"));
        StudioV2.find(doc,"history").put("action",obj("type","setText","target","count",
                "value",longText.toString()));
        String original = doc.toString();
        StudioPreviewData p = StudioPreviewData.forRender(doc, obj("steps",sequence));
        p.walk(step -> {
            assertSame(p.design.selected, step.target.page);
            if ("history".equals(step.target.id)) {
                assertTrue(p.textChanged("count", longText.toString()));
                assertFalse(p.textChanged("count", longText.toString()));
            } else {
                assertEquals(567, p.design.find("count").h());
                assertEquals(639, p.design.find("history").top);
                assertTrue(step.target.top > p.design.selected.h());
            }
            return true;
        });
        assertTrue(p.textChanged("count", "0"));
        assertEquals(93, p.design.find("history").top);
        assertEquals(280, p.design.selected.node.getInt("contentHeight"));
        assertEquals(original, doc.toString());
    }

    @Test public void textReflowRetainsFixturesAndNeverScalesTwice() throws Exception {
        JSONObject doc = draft();
        StudioV2.find(doc,"mine").put("fitMode","proportional");
        JSONObject options = obj("widthDp",280, "clickId","history",
                "data",obj("black",true,"secret","pass"));
        StudioPreviewData p = StudioPreviewData.forRender(doc, options);
        for (String value : new String[]{"a\nb\nc\nd", "1", "a\nb\nc\nd"}) {
            assertTrue(p.textChanged("count",value));
            JSONObject control = new JSONObject(doc.toString());
            StudioV2.find(control,"count").put("text",value);
            StudioPreviewData preset = StudioPreviewData.forRender(control, options);
            for (StudioDesign.Layer expected : preset.design.layers) {
                StudioDesign.Layer actual = p.design.find(expected.id);
                assertArrayEquals(new int[]{expected.left,expected.top,expected.w(),expected.h()},
                        new int[]{actual.left,actual.top,actual.w(),actual.h()});
            }
            assertEquals("",p.design.find("pic").node.getString("text"));
            assertEquals("••••",p.design.find("secret").node.getString("value"));
            assertTrue(p.design.find("black").node.getBoolean("checked"));
        }
    }

    @Test public void editorRendersResolvedBoundsButKeepsSourceAndUndo() throws Exception {
        StudioDesign design = new StudioDesign(draft());
        assertEquals(316,design.find("count").w());
        assertEquals(12,design.find("count").left);
        design.update(design.find("history"),obj("text","播放历史"));
        assertEquals("$ice",design.selected.node.getString("background"));
        assertEquals("#D3EFF5",design.selected.resolved.getString("background"));
        assertEquals(80,design.find("count").node.getInt("width"));
        assertEquals(9,design.find("count").node.getInt("x"));
        assertFalse(design.pages.get(0).node.has("contentHeight"));
        assertTrue(design.pages.get(0).resolved.has("contentHeight"));
        design.undo();
        assertEquals("听歌历史",design.find("history").node.getString("text"));
        StudioV2.validate(design.doc);
    }

    @Test public void rejectBadMockTypesHiddenAndWrongPageTargets() throws Exception {
        JSONObject d = StudioV2.sample();
        StudioPreviewData selected = new StudioPreviewData(d,obj("pageId","page2","clickId","alerts"));
        assertSame(selected.design.selected,selected.click.page);
        assertEquals("page2",selected.design.selected.id);
        for (JSONObject args : new JSONObject[]{
                obj("data",obj("missing","x")), obj("data",obj("alerts","true")),
                obj("data",obj("meter",101)), obj("data",obj("meter",1.25)),
                obj("data",obj("title",obj("code","not executable"))),
                obj("pageId","run"), obj("clickId","alerts"), obj("clickId","meter")}) {
            assertThrows(IllegalArgumentException.class, () -> new StudioPreviewData(d, args));
        }
        StudioV2.find(d,"hero").put("hidden",true);
        assertThrows(IllegalArgumentException.class, () -> new StudioPreviewData(d,obj("clickId","title")));
        assertThrows(IllegalArgumentException.class, () -> new StudioPreviewData(draft(),
                obj("data",obj("pic","https://example.invalid/a.jpg"))));
    }

    @Test public void multiStepWalksDeclaredPagesAndStopsAtCloseBeforeRendering() throws Exception {
        JSONObject document = StudioV2.sample();
        String before = document.toString();
        JSONArray path = new JSONArray()
                .put(obj("op","click", "id","run"))
                .put(obj("op","click", "id","settings"))
                .put(obj("op","input", "id","taskName", "value","检查"))
                .put(obj("op","slide", "id","threshold", "value",73))
                .put(obj("op","check", "id","alerts", "value",false))
                .put(obj("op","click", "id","back"))
                .put(obj("op","click", "id","settings"))
                .put(obj("op","click", "id","alerts"))
                .put(obj("op","click", "id","closeSettings"))
                .put(obj("op","click", "id","notReached"));
        StudioPreviewData plan = new StudioPreviewData(document, obj("steps", path));
        assertEquals(9, plan.steps.size());
        assertEquals(1, plan.skippedSteps);
        assertNull(plan.click);
        assertEquals("page1", plan.design.selected.id);
        assertEquals("page2", plan.steps.get(2).target.page.id);
        assertEquals("检查", plan.steps.get(2).value);
        assertEquals(73, plan.steps.get(3).value);
        assertEquals(false, plan.steps.get(4).value);
        assertSame(plan.steps.get(4).target, plan.steps.get(7).target);
        assertEquals(before, document.toString());
    }

    @Test public void stepPlanNeverStoresCleartextPasswordsAndUsesExistingHitTesting() throws Exception {
        JSONObject d = draft();
        StudioV2.find(d, "secret").put("value", "preserved");
        JSONArray steps = new JSONArray().put(obj("op","input", "id","secret", "value","a😀b"));
        StudioPreviewData plan = new StudioPreviewData(d, obj("steps",steps));
        assertEquals("•••", plan.steps.get(0).value);
        assertFalse(plan.design.doc.toString().contains("preserved"));
        assertEquals("preserved", StudioV2.find(d,"secret").getString("value"));

        JSONObject demo = StudioV2.sample();
        StudioV2.find(demo,"hero").put("action",obj("type","page","target","page2"));
        StudioPreviewData click = new StudioPreviewData(demo,obj("steps",new JSONArray()
                .put(obj("op","click","id","title"))
                .put(obj("op","check","id","keep","value",true))));
        assertEquals("title", click.steps.get(0).requestedId);
        assertEquals("hero", click.steps.get(0).target.id);
        assertEquals("keep", click.steps.get(1).target.id);
    }

    @Test public void rejectWrongStepTypePageVisibilityAndIdentityAtTheExactIndex() throws Exception {
        JSONObject demo = StudioV2.sample();
        StudioV2.find(demo,"alerts").put("hidden",true);
        for (Object step : new Object[]{
                "click", obj("id","back"), obj("op","eval","id","back"),
                obj("op","click","id","back","value",42), obj("op","click","id","unknown"),
                obj("op","click","id","alerts"), obj("op","click","id","page2"),
                obj("op","click","id","run"), obj("op","slide","id","threshold","value",12.5),
                obj("op","slide","id","threshold","value",-1), obj("op","slide","id","threshold","value",101),
                obj("op","slide","id","back","value",12), obj("op","input","id","taskName","value",12),
                obj("op","input","id","taskName","value",new String(new char[513]).replace((char)0,'x')),
                obj("op","input","id","taskName","value","x","script","never"),
                obj("op","check","id","keep","value","true"), obj("op","check","id","threshold","value",false)}) {
            JSONObject args = obj("steps",new JSONArray().put(obj("op","click","id","settings")).put(step));
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> new StudioPreviewData(demo,args));
            assertTrue(error.getMessage(), error.getMessage().startsWith("steps[1]"));
        }
        StudioV2.find(demo,"hero").put("hidden",true);
        IllegalArgumentException hidden = assertThrows(IllegalArgumentException.class,
                () -> new StudioPreviewData(demo,obj("steps",new JSONArray().put(obj("op","click","id","run")))));
        assertTrue(hidden.getMessage().contains("steps[0]") && hidden.getMessage().contains("隐藏"));
    }

    @Test public void stepsAreBoundedAndMutuallyExclusiveWithClickId() throws Exception {
        JSONArray steps = new JSONArray();
        JSONObject args = obj("steps",steps);
        assertThrows(IllegalArgumentException.class, () -> new StudioPreviewData(draft(),args));
        for (int i=0;i<32;i++) steps.put(obj("op","click","id","black"));
        assertEquals(32, new StudioPreviewData(draft(),args).steps.size());
        assertThrows(IllegalArgumentException.class, () ->
                new StudioPreviewData(draft(), obj("steps",steps,"clickId","black")));
        steps.put(obj("op","click","id","black"));
        assertThrows(IllegalArgumentException.class, () -> new StudioPreviewData(draft(),args));
    }

    @Test public void neverDownsampleLargeImages() {
        StudioDevicePreview.checkSize(1080,2400,256L << 20);
        assertThrows(IllegalArgumentException.class, () ->
                StudioDevicePreview.checkSize(4096,8192,512L << 20));
        assertThrows(IllegalArgumentException.class, () ->
                StudioDevicePreview.checkSize(3000,3000,64L << 20));
    }

    @Test public void reapOnlyPrivatePreviewNames() throws Exception {
        File dir = temporary.newFolder();
        File unrelated = new File(dir,"project.png"), expired = new File(dir,UUID.randomUUID()+".part");
        assertTrue(unrelated.createNewFile());
        assertTrue(expired.createNewFile());
        long now = System.currentTimeMillis();
        assertTrue(expired.setLastModified(now - 3600_000L));
        for (int i=0; i<16; i++) assertTrue(new File(dir,UUID.randomUUID()+".png").createNewFile());
        StudioDevicePreview.cleanup(dir,now);
        assertTrue(unrelated.exists());
        assertFalse(expired.exists());
        assertEquals(12, dir.listFiles().length);
    }
}
