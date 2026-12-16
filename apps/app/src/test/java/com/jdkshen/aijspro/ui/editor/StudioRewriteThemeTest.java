package com.jdkshen.aijspro.ui.editor;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class StudioRewriteThemeTest {
    private static final String XML="<frame id=\"root\" w=\"340\" h=\"360\">"
            +"<text id=\"label\" text=\"原文字\" w=\"180\" h=\"40\"/>"
            +"<button id=\"run\" text=\"执行\" w=\"160\" h=\"48\" layout_marginTop=\"84\"/></frame>";
    private static final String CALLBACK="\nui.run.on(\"click\",function(){toast(\"业务保持\");});";
    private static final String RHINO="\"ui\";\nui.layout("+XML+");"+CALLBACK;

    private static JSONObject read(String source) throws Exception {
        return StudioBridge.call(null,new JSONObject().put("action","import_script")
                .put("source",source).put("version",2)).getJSONObject("document");
    }

    private static JSONObject rewrite(String source,JSONObject doc) throws Exception {
        return StudioBridge.call(null,new JSONObject().put("action","rewrite_script")
                .put("source",source).put("document",doc));
    }

    private static JSONObject page(JSONObject doc) throws Exception {
        return doc.getJSONArray("pages").getJSONObject(0);
    }

    @Test public void allThreeEnginesResolveVariablesLikeDirectColors() throws Exception {
        for (String source:new String[]{RHINO,
                "\"ui quickjs\";\nui.layout('"+XML+"');"+CALLBACK,
                "\"ui nodejs\";\nclass Screen {get layoutXml(){return '"+XML+"';}}"+CALLBACK}) {
            JSONObject doc=read(source);
            doc.put("theme",new JSONObject().put("brand","#3578F6").put("surface","#FAF8F2"));
            page(doc).put("background","$surface");
            StudioV2.find(doc,"label").put("color","$brand");
            StudioV2.find(doc,"run").put("background","$brand");
            JSONObject result=rewrite(source,doc);
            String code=result.getString("code");
            assertTrue(code.contains("textColor=\"#3578F6\""));
            assertTrue(code.contains("bg=\"#FAF8F2\""));
            assertTrue(code.contains("bg=\"#3578F6\""));
            assertFalse(code.contains("$brand"));
            assertTrue(code.endsWith(CALLBACK));
            assertTrue(result.getBoolean("preserved"));
            assertFalse(result.getBoolean("written"));
            assertTrue(result.getJSONArray("appliedFields").toString().contains("label.color"));
            assertEquals(0,result.getJSONArray("unsupportedFields").length());
            assertEquals(code,StudioLegacy.parse(source).rewrite(doc));
            assertEquals("$brand",StudioV2.find(doc,"label").getString("color"));
            doc.remove("theme");
            assertThrows(StudioV2.ValidationException.class,()->rewrite(source,doc));
            page(doc).put("background","#FAF8F2");
            StudioV2.find(doc,"label").put("color","#3578F6");
            StudioV2.find(doc,"run").put("background","#3578F6");
            assertEquals(code,rewrite(source,doc).getString("code"));
        }
    }

    @Test public void nestedAndInsertedViewsResolveColorsWithoutRebuildingBusinessCode() throws Exception {
        String nested=RHINO.replace("<text ","<horizontal><text ").replace("<button ","</horizontal><button ");
        JSONObject doc=read(nested);
        doc.put("theme",new JSONObject().put("brand","#3578F6"));
        StudioV2.find(doc,"label").put("color","$brand");
        String copy=rewrite(nested,doc).getString("code");
        assertTrue(copy.contains("textColor=\"#3578F6\""));
        assertEquals(nested,copy.replace(" textColor=\"#3578F6\"",""));
        JSONObject flat=read(RHINO);
        flat.put("theme",doc.getJSONObject("theme"));
        page(flat).getJSONArray("children").put(new JSONObject().put("id","extra").put("type","text")
                .put("x",20).put("y",180).put("width",120).put("height",48).put("text","新增").put("color","$brand"));
        String code=rewrite(RHINO,flat).getString("code");
        assertTrue(code.contains("textColor=\"#3578F6\""));
        assertTrue(code.endsWith(CALLBACK));
    }

    @Test public void unsupportedLayoutChangesFailTogetherEvenWithSupportedEdits() throws Exception {
        JSONObject doc=read(RHINO);
        JSONObject p=page(doc).put("layout","column").put("gap",14);
        String message=assertThrows(IllegalArgumentException.class,()->rewrite(RHINO,doc)).getMessage();
        assertTrue(message.contains(p.getString("id")+".layout"));
        assertTrue(message.contains(p.getString("id")+".gap"));
        p.remove("layout");
        p.remove("gap");
        StudioV2.find(doc,"label").put("autoHeight",true);
        assertTrue(assertThrows(IllegalArgumentException.class,()->rewrite(RHINO,doc))
                .getMessage().contains("label.autoHeight"));
        StudioV2.find(doc,"label").put("text","不能部分回写").put("fillWidth",true);
        String mixed=assertThrows(IllegalArgumentException.class,()->rewrite(RHINO,doc)).getMessage();
        assertTrue(mixed.contains("label.autoHeight"));
        assertTrue(mixed.contains("label.fillWidth"));
    }

    @Test public void noOpDesignHintsAndSupportedEditsStayDistinct() throws Exception {
        JSONObject doc=read(RHINO);
        assertEquals(RHINO,rewrite(RHINO,doc).getString("code"));
        StudioV2.find(doc,"label").put("allowOverlap",true).put("locked",true);
        JSONObject onlyDesign=rewrite(RHINO,doc);
        assertEquals(RHINO,onlyDesign.getString("code"));
        assertEquals(0,onlyDesign.getJSONArray("appliedFields").length());
        assertTrue(onlyDesign.getJSONArray("designOnlyFields").toString().contains("label.allowOverlap"));
        StudioV2.find(doc,"label").put("text","改文字");
        assertEquals(RHINO.replace("原文字","改文字"),rewrite(RHINO,doc).getString("code"));
        StudioV2.find(doc,"run").put("y",112);
        String copy=rewrite(RHINO,doc).getString("code");
        assertTrue(copy.contains("layout_marginTop=\"112\""));
        assertTrue(copy.endsWith(CALLBACK));
        StudioV2.find(doc,"run").put("action",new JSONObject().put("type","close"));
        JSONObject withAction=rewrite(RHINO,doc);
        assertEquals(copy,withAction.getString("code"));
        assertTrue(withAction.getJSONArray("designOnlyFields").toString().contains("run.action"));
        assertTrue(withAction.getJSONObject("skippedReasons").getString("run.action").contains("监听器"));
    }

    @Test public void unsupportedRadiusAndMockActionsAreReportedWithoutDroppingOtherChanges() throws Exception {
        for (String source:new String[]{RHINO,
                "\"ui quickjs\";\nui.layout('"+XML+"');"+CALLBACK,
                "\"ui nodejs\";\nclass Screen {get layoutXml(){return '"+XML+"';}}"+CALLBACK}) {
            JSONObject doc=read(source);
            JSONObject button=StudioV2.find(doc,"run");
            button.put("radius",14).put("size",18).put("background","#3958AF");
            button.getJSONObject("action").put("value","设计预览");
            StudioV2.find(doc,"label").put("text","新文字");
            String original=doc.toString();
            JSONObject report=rewrite(source,doc);
            assertEquals(original,doc.toString());
            assertEquals("run.radius",report.getJSONArray("unsupportedFields").getString(0));
            assertEquals("run.action",report.getJSONArray("designOnlyFields").getString(0));
            assertTrue(report.getJSONObject("skippedReasons").getString("run.radius").contains("cardCornerRadius"));
            assertFalse(report.getJSONArray("appliedFields").toString().contains("run.radius"));
            String copy=report.getString("code");
            assertTrue(copy.contains("text=\"新文字\""));
            assertTrue(copy.contains("textSize=\"18sp\""));
            assertTrue(copy.contains("bg=\"#3958AF\""));
            assertFalse(copy.contains("设计预览"));
            assertFalse(copy.contains("<card"));
            assertTrue(copy.endsWith(CALLBACK));
            assertFalse(report.getBoolean("written"));
            assertTrue(report.getBoolean("preserved"));
            // The non-reporting local save must never silently discard edits.
            assertThrows(IllegalArgumentException.class,()->StudioLegacy.parse(source).rewrite(doc));
        }
    }

    @Test public void roundTripNativeRadiusWhileKeepingNestedActionsDesignOnly() throws Exception {
        String xml="<vertical><card id=\"box\" cardCornerRadius=\"6dp\"><vertical id=\"wrap\">"
                +"<img id=\"icon\" radius=\"2dp\"/>"
                +"<com.google.android.material.button.MaterialButton id=\"run\" text=\"执行\" cornerRadius=\"8dp\"/>"
                +"</vertical></card></vertical>";
        String source=RHINO.replace(XML,xml);
        JSONObject doc=read(source);
        String[] ids={"box","icon","run"};
        int[] initial={6,2,8};
        for (int i=0;i<ids.length;i++) {
            JSONObject n=StudioV2.find(doc,ids[i]);
            assertEquals(initial[i],n.getInt("radius"));
            n.put("radius",14+i).put("action",new JSONObject().put("type","close"));
        }
        JSONObject report=rewrite(source,doc);
        assertEquals(0,report.getJSONArray("unsupportedFields").length());
        assertEquals(3,report.getJSONArray("designOnlyFields").length());
        String code=report.getString("code");
        assertEquals(source.replace("6dp","14dp").replace("2dp","15dp").replace("8dp","16dp"),code);
        JSONObject again=read(code);
        for (int i=0;i<ids.length;i++) assertEquals(14+i,StudioV2.find(again,ids[i]).getInt("radius"));
        assertEquals(code,rewrite(code,again).getString("code"));
    }

    @Test public void protectedRadiusStaysIntactAndOnlyStaticFieldsChange() throws Exception {
        for (String value:new String[]{"{{round}}","@dimen/rounded","50%","32px"}) {
            String source=RHINO.replace("<text ","<card id=\"box\" cardCornerRadius=\""+value+"\"><text ")
                    .replace("<button ","</card><button ");
            JSONObject doc=read(source);
            StudioV2.find(doc,"box").put("radius",20);
            StudioV2.find(doc,"label").put("text","保留原绑定");
            JSONObject report=rewrite(source,doc);
            assertEquals("box.radius",report.getJSONArray("unsupportedFields").getString(0));
            assertEquals(source.replace("原文字","保留原绑定"),report.getString("code"));
        }
    }

    @Test public void gradientsNeverLeakIntoLegacyXml() throws Exception {
        String source=RHINO.replace("<frame ","<frame bg=\"#123456\" ");
        JSONObject doc=read(source);
        page(doc).put("background","linear-gradient(180deg,#7C5CFF,#22D3A6)");
        StudioV2.find(doc,"run").put("gradient",new JSONObject().put("angle",180)
                .put("colors",new org.json.JSONArray().put("#7C5CFF").put("#22D3A6")));
        StudioV2.find(doc,"label").put("text","安全修改");
        JSONObject report=rewrite(source,doc);
        assertEquals(2,report.getJSONArray("unsupportedFields").length());
        assertEquals(source.replace("原文字","安全修改"),report.getString("code"));
    }
}
