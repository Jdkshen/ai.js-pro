package com.jdkshen.aijspro.ui.editor;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class StudioBridgeTest {
    @Test public void v2PreviewCountsAllPagesButPaginatesOneWithoutLosingParents() throws Exception {
        JSONObject schema = StudioBridge.call(null, new JSONObject().put("version",2));
        assertEquals(2,schema.getInt("version"));
        assertTrue(schema.getString("editRules").contains("addPage"));
        JSONObject doc = schema.getJSONObject("sample");
        JSONObject args = new JSONObject().put("action","preview").put("document",doc).put("limit",2);
        JSONObject first = StudioBridge.call(null,args);
        assertEquals(2,first.getInt("pages"));
        assertEquals(2,first.getJSONArray("pageIds").length());
        assertEquals(2,first.getInt("nextOffset"));
        assertFalse(first.has("document"));
        assertTrue(first.getInt("controls") > first.getInt("total"));
        String id = first.getJSONArray("preview").getJSONObject(0).getString("id");
        assertEquals(id,first.getJSONArray("preview").getJSONObject(1).getString("parent"));
        int read = first.getJSONArray("preview").length();
        JSONObject slice = first;
        while (!slice.isNull("nextOffset")) {
            assertEquals(read,slice.getInt("nextOffset"));
            slice = StudioBridge.call(null,args.put("offset",read));
            assertTrue(slice.getJSONArray("preview").length() > 0);
            read += slice.getJSONArray("preview").length();
        }
        assertEquals(first.getInt("total"),read);
        String otherId = first.getJSONArray("pageIds").getString(1);
        JSONObject other = StudioBridge.call(null,args.put("pageId",otherId).put("offset",0));
        assertEquals(otherId,other.getString("pageId"));
        assertEquals(first.getInt("controls"),read+other.getInt("total"));
        JSONObject page = StudioBridge.call(null,args.put("limit",32));
        assertTrue(page.getJSONArray("preview").toString().contains("\"checked\":true"));
        assertTrue(page.getJSONArray("preview").toString().contains("\"value\":65"));
        assertThrows(IllegalArgumentException.class, () -> StudioBridge.call(null,args.put("offset",999)));
        assertThrows(IllegalArgumentException.class, () -> StudioBridge.call(null,args.put("offset",0).put("pageId","missing")));
        assertThrows(IllegalArgumentException.class, () -> StudioBridge.call(null,args.put("document",StudioDocument.sample())));
    }

    @Test public void upgradeThenEditAndReimportDoNotChangeOriginal() throws Exception {
        JSONObject v1 = StudioDocument.sample();
        JSONObject up = new JSONObject().put("action","upgrade").put("document",v1);
        JSONObject upgraded = StudioBridge.call(null,up);
        assertEquals(2,upgraded.getInt("version"));
        assertEquals(3,upgraded.getInt("controls"));
        assertEquals(2,upgraded.getInt("buttons"));
        assertFalse(StudioBridge.call(null,up.put("includeDocument",false)).has("document"));
        JSONObject v2 = upgraded.getJSONObject("document");
        JSONObject operation = new JSONObject().put("op","update").put("id","status")
                .put("props",new JSONObject().put("text","新标题"));
        JSONObject request = new JSONObject().put("action","edit").put("document",v2.toString()).put("operation",operation);
        JSONObject result = StudioBridge.call(null,request);
        assertEquals("新标题",StudioV2.find(result.getJSONObject("document"),"status").getString("text"));
        assertEquals("等待检测",StudioV2.find(v2,"status").getString("text"));
        assertFalse(StudioBridge.call(null,request.put("includeDocument",false)).has("document"));
        JSONObject imported = StudioBridge.call(null,new JSONObject().put("action","import_script")
                .put("source","\uFEFF " + result.getJSONObject("document")));
        assertEquals(2,imported.getInt("version"));
        assertEquals("新标题",StudioV2.find(imported.getJSONObject("document"),"status").getString("text"));
        assertThrows(IllegalArgumentException.class, () -> StudioBridge.call(null,request.put("document",v1)));
        assertThrows(IllegalArgumentException.class, () -> StudioBridge.call(null,up.put("document",v2)));
        assertThrows(IllegalArgumentException.class, () -> StudioBridge.call(null,request.put("document",v2).put("operation",new JSONObject().put("op","run"))));
    }

    @Test public void upgradeAcceptsOuterVersionOnlyAsFallbackAndExplainsTheRequiredShape() throws Exception {
        JSONObject v1 = StudioDocument.sample();
        v1.remove("version");
        JSONObject request = new JSONObject().put("action","upgrade").put("document",v1);
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> StudioBridge.call(null, request)).getMessage().contains("version=1"));
        JSONObject up = StudioBridge.call(null,request.put("version",1));
        assertEquals(2,up.getInt("version"));
        assertFalse(v1.has("version"));
        assertEquals(3,StudioBridge.call(null,request.put("document",v1.toString())).getInt("controls"));
        for (String wrong : new String[]{"{\"pages\":[]}","{}","{\"root\":true,\"actions\":[]}"}) {
            request.put("document",wrong);
            String message = assertThrows(IllegalArgumentException.class,
                    () -> StudioBridge.call(null,request)).getMessage();
            assertTrue(message, message.contains("root") && message.contains("actions"));
        }
        for (String bad : new String[]{"{\"root\":{},\"root\":{},\"actions\":[]}",
                v1.put("version","1").toString(),v1.put("version",2).toString()}) {
            request.put("document",bad);
            assertThrows(IllegalArgumentException.class, () -> StudioBridge.call(null,request));
        }
    }

    @Test public void oldImagePreviewUsesAnUpgradedCopyBeforeRendering() throws Exception {
        JSONObject input = StudioDocument.sample();
        String before = input.toString();
        JSONObject args = new JSONObject().put("action","preview").put("document",input)
                .put("output","image").put("widthDp",280).put("clickId","simulate");
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> StudioBridge.call(null,args)).getMessage().contains("Android"));
        assertEquals(before,input.toString());
        assertEquals(1,StudioBridge.call(null,new JSONObject().put("action","preview")
                .put("document",input)).getInt("version"));
    }

    @Test public void schemaWorksWithObjectOrSerializedDocument() throws Exception {
        JSONObject schema = StudioBridge.call(null,new JSONObject());
        JSONObject doc = schema.getJSONObject("sample");
        doc.getJSONObject("root").put("background","#101B2c");
        JSONObject args = new JSONObject().put("action","preview").put("document",doc);
        JSONObject preview = StudioBridge.call(null,args);
        assertEquals(3,preview.getJSONArray("preview").length());
        assertEquals("#101B2c",preview.getString("background"));
        assertEquals("status",preview.getJSONArray("preview").getJSONObject(1).getString("target"));
        assertEquals(2,StudioBridge.call(null,args.put("action","validate").put("document",doc.toString())).getInt("buttons"));
    }

    @Test public void rejectsMalformedThemesAndDuplicateLabels() throws Exception {
        for (String color : new String[]{"red","#abc","<script>","#008899ff"}) {
            JSONObject doc = StudioDocument.sample();
            doc.getJSONObject("root").put("background",color);
            try { StudioDocument.validate(doc); fail(color); }
            catch (IllegalArgumentException e) { assertTrue(e.getMessage().contains("background")); }
        }
        JSONObject args = new JSONObject().put("action","validate").put("document","{\"version\":1,\"version\":1}");
        try { StudioBridge.call(null,args); fail(); } catch (IllegalArgumentException expected) { }
    }

    @Test public void sliceKeepsSupplementaryCharactersAndMovesForward() throws Exception {
        String code = "中🌌文🌟";
        for (int limit = 1; limit < 8; limit++) {
            StringBuilder result = new StringBuilder();
            int offset = 0;
            while (true) {
                JSONObject page = StudioBridge.slice(code,"node",offset,limit);
                String chunk = page.getString("code");
                assertFalse(chunk.isEmpty());
                assertFalse(Character.isHighSurrogate(chunk.charAt(chunk.length()-1)));
                result.append(chunk);
                if (page.isNull("nextOffset")) break;
                assertTrue(page.getInt("nextOffset")>offset);
                offset = page.getInt("nextOffset");
            }
            assertEquals(code,result.toString());
        }
        for (int offset : new int[]{-1,2,Integer.MAX_VALUE}) {
            try { StudioBridge.slice(code,"quickjs",offset,5); fail(); }
            catch (IllegalArgumentException expected) { }
        }
    }

    @Test public void offlineImportsAreEditableAndDoNotRunScript() throws Exception {
        JSONObject args = new JSONObject().put("action","import_script")
                .put("source","\"ui\";\nui.layout(<vertical><text text=\"静态文案\"/></vertical>);\nthrow 'never';");
        JSONObject result = StudioBridge.call(null,args);
        assertEquals("静态文案",StudioSession.children(result.getJSONObject("document")).getJSONObject(0).getString("text"));
        args.put("action","import_stitch").put("source","<main><h1>记事本</h1><button>新增</button><script>throw 'never'</script></main>");
        result = StudioBridge.call(null,args);
        assertFalse(result.getJSONObject("document").toString().contains("never"));
        assertTrue(result.getInt("buttons")>0);
        assertFalse(StudioBridge.call(null,args.put("includeDocument",false)).has("document"));
    }

    @Test public void exportPreservesColorWithContrastingDefaultText() throws Exception {
        JSONObject doc = StudioDocument.sample();
        doc.getJSONObject("root").put("background","#0D1127");
        String src = StudioExporter.panelSource(doc);
        assertTrue(src.contains("#F7FAFF"));
        assertTrue(src.contains("background"));
        assertTrue(src.contains("bg=\\\"#0D1127\\\""));
        assertEquals("#192333",StudioExporter.foreground("#ffffff"));
        assertFalse(StudioExporter.panelSource(StudioDocument.sample()).contains("background"));
    }
}
