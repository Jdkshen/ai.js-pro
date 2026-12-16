package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class StudioPatternsTest {
    private static JSONObject obj(Object... kv) throws Exception {
        JSONObject out = new JSONObject();
        for (int i = 0; i < kv.length; i += 2) out.put((String) kv[i], kv[i + 1]);
        return out;
    }

    private static JSONObject doc(JSONObject item) throws Exception {
        return obj("version",2,"pages",new JSONArray().put(obj("id","home","name","列表",
                "width",360,"height",590,"background","#FFFFFF","children",new JSONArray().put(item))));
    }

    private static JSONObject label(String key, String text) throws Exception {
        return obj("id",key,"type","text","x",4,"y",8,"width",170,"height",52,"text",text);
    }

    private static JSONObject sample() throws Exception {
        JSONObject button = label("go","打开").put("type","button").put("x",180).put("width",100)
                .put("action",obj("type","setText","target","label","value","播放 {{title}}"));
        JSONObject tile = obj("type","card","width",310,"height",72,
                "children",new JSONArray().put(button).put(label("label","{{index}} {{title}} · {{album}}")));
        JSONArray rows = new JSONArray().put(obj("title","海")).put(obj("title","林"));
        JSONObject item = obj("id","item","symbol","tile","x",8,"y",10,"width",300,
                "props",obj("album","声景"),"repeat",obj("count",2,"data",rows,"gap",6));
        return doc(item).put("symbols",obj("tile",tile));
    }

    private static JSONObject entry(JSONObject doc) throws Exception {
        return doc.getJSONArray("pages").getJSONObject(0).getJSONArray("children").getJSONObject(0);
    }

    private static void rejected(JSONObject d, String field) {
        StudioV2.ValidationException e = assertThrows(StudioV2.ValidationException.class,
                () -> StudioPatterns.expand(d));
        assertTrue(e.getMessage(),e.errors().optJSONObject(0).optString("path").contains(field));
    }

    @Test public void normalDocumentsAreNotCopiedAndPatternOwnersReferenceTheRawPlacement() throws Exception {
        JSONObject plain = doc(label("plain","{{literal}}"));
        assertFalse(StudioPatterns.uses(plain));
        assertSame(plain,StudioPatterns.expand(plain));
        JSONObject source = sample();
        String original = source.toString();
        Map<String,String> owners = new HashMap<>();
        JSONObject expanded = StudioPatterns.expand(source,owners);
        StudioV2Validator.validate(expanded);
        assertFalse(StudioPatterns.uses(expanded));
        assertEquals(6,owners.size());
        assertEquals("item",owners.get("item_0_label"));
        assertEquals("item",owners.get("item_1"));
        assertEquals(88,StudioV2.find(expanded,"item_1").getInt("y"));
        assertEquals(300,StudioV2.find(expanded,"item_0").getInt("width"));
        assertEquals("1 林 · 声景",StudioV2.find(expanded,"item_1_label").getString("text"));
        JSONObject event = StudioV2.find(expanded,"item_1_go").getJSONObject("action");
        assertEquals("item_1_label",event.getString("target"));
        assertEquals("播放 林",event.getString("value"));
        event.put("value","改");
        assertEquals(original,source.toString());
    }

    @Test public void nestedSymbolsScopeForwardActionsButLeaveExternalIdsAlone() throws Exception {
        JSONObject d = sample();
        JSONObject widget = label("t","{{title}}").put("action",obj("type","setText","target","status","value","{{album}}"));
        d.getJSONObject("symbols").put("badge",widget);
        d.getJSONObject("symbols").getJSONObject("tile").getJSONArray("children").put(obj("symbol","badge","id","tip"));
        d.getJSONArray("pages").getJSONObject(0).getJSONArray("children").put(label("status","等待"));
        Map<String,String> owners = new HashMap<>();
        JSONObject flat = StudioPatterns.expand(d,owners);
        StudioV2Validator.validate(flat);
        assertEquals("item",owners.get("item_0_tip"));
        assertFalse(owners.containsKey("status"));
        JSONObject tip = StudioV2.find(flat,"item_0_tip");
        assertEquals("海",tip.getString("text"));
        assertEquals("status",tip.getJSONObject("action").getString("target"));
        assertEquals("声景",tip.getJSONObject("action").getString("value"));
    }

    @Test public void stringsAreLiteralEvenWithDollarQuotesBackslashesAndTokens() throws Exception {
        String input = "a$1\\b</input>\"{{index}}";
        JSONObject n = label("q","{{index}}").put("type","input").put("value","{{item}}")
                .put("repeat",obj("data",new JSONArray().put(input).put("二"),"direction","row","gap",4));
        JSONObject flat = StudioPatterns.expand(doc(n));
        StudioV2Validator.validate(flat);
        assertEquals(input,StudioV2.find(flat,"q_0").getString("value"));
        assertEquals("0",StudioV2.find(flat,"q_0").getString("text"));
        assertEquals(178,StudioV2.find(flat,"q_1").getInt("x"));
        assertEquals(8,StudioV2.find(flat,"q_1").getInt("y"));
    }

    @Test public void countOnlyFlowUsesParentSpacingAndDoesNotRewriteTheSource() throws Exception {
        JSONObject d = doc(label("r","#{{index}}").put("repeat",obj("count",3,"gap",4)));
        JSONObject page = d.getJSONArray("pages").getJSONObject(0).put("layout","column");
        JSONObject flat = StudioPatterns.expand(d);
        assertEquals(4,flat.getJSONArray("pages").getJSONObject(0).getInt("gap"));
        assertFalse(page.has("gap"));
        assertEquals("#2",StudioV2.find(flat,"r_2").getString("text"));
        page.put("gap",6);
        rejected(d,"repeat.gap");
    }

    @Test public void unknownRecursiveAndUnplacedDefinitionsCannotEvadeValidation() throws Exception {
        JSONObject d = sample();
        entry(d).put("symbol","unknown");
        rejected(d,"symbol");
        d = sample();
        JSONObject unused = obj("type","group","width",300,"height",60,"children",
                new JSONArray().put(obj("symbol","loop","id","go")));
        d.getJSONObject("symbols").put("loop",unused);
        rejected(d,"symbols.loop");
        unused.put("children",new JSONArray()).put("script","eval");
        rejected(d,"script");
        unused.remove("script");
        unused.put("action",obj("type","eval"));
        rejected(d,"action");
        unused.remove("action");
        unused.put("backgroundImage","https://invalid.example/image.png");
        rejected(d,"backgroundImage");
        unused.remove("backgroundImage");
        unused.getJSONArray("children").put(label("row","标题").put("repeat",obj("script","run")));
        rejected(d,"repeat.script");
    }

    @Test public void rejectsInvalidRowsAndDuplicateIdsBeforePublishingThePartialMap() throws Exception {
        JSONObject d = sample();
        entry(d).getJSONObject("repeat").put("count",3);
        rejected(d,"repeat.data");
        d = sample();
        entry(d).getJSONObject("repeat").getJSONArray("data").put(1,obj("wrong",5));
        rejected(d,"action.value");
        d = sample();
        d.getJSONArray("pages").getJSONObject(0).getJSONArray("children").put(label("item_0_label","冲突"));
        Map<String,String> owners = new HashMap<>();
        JSONObject bad = d;
        assertThrows(StudioV2.ValidationException.class,() -> StudioPatterns.expand(bad,owners));
        assertTrue(owners.isEmpty());
        JSONObject duplicate = sample();
        duplicate.getJSONArray("pages").getJSONObject(0).getJSONArray("children").put(label("item","重名"));
        rejected(duplicate,".id");
        rejected(doc(label("r","").put("repeat",obj("count",129))),"repeat.count");
        rejected(doc(label("r","").put("repeat",obj("count",0))),"repeat.count");
    }

    @Test public void limitsTheExpandedTreeAndPreservesTheNormalValidationBoundary() throws Exception {
        JSONObject d = sample();
        JSONObject template = entry(d);
        template.put("props",obj("title","A","album","B")).put("repeat",obj("count",60));
        d.getJSONArray("pages").getJSONObject(0).put("layout","column");
        rejected(d,"children");
        JSONObject oversized = doc(label("r",new String(new char[512]).replace('\0','字')).put("repeat",obj("count",100)));
        oversized.getJSONArray("pages").getJSONObject(0).put("layout","column");
        rejected(oversized,"children");
        JSONObject unsupported = label("r","").put("bad","unknown").put("repeat",obj("count",2));
        JSONObject expanded = StudioPatterns.expand(doc(unsupported));
        assertThrows(StudioV2.ValidationException.class,() -> StudioV2Validator.validate(expanded));
    }

    @Test public void compactEditAndPreviewDoNotEchoPasswordDataOrInstanceBindings() throws Exception {
        JSONObject instance = obj("id","pin","symbol","secret","props",obj("data","pinBefore"));
        JSONObject password = obj("type","input","password",true,"value","{{data}}","width",160,"height",48);
        JSONObject source = doc(instance).put("symbols",obj("secret",password));
        String secret = "privateTestPin";
        JSONObject preview = StudioBridge.call(null,obj("action","preview","document",source));
        assertFalse(preview.toString().contains("pinBefore"));
        assertTrue(preview.getJSONArray("preview").getJSONObject(0).getString("value").contains("•"));
        for (JSONObject props : new JSONObject[]{obj("value",secret), obj("props",obj("data",secret)),
                obj("repeat",obj("data",new JSONArray().put(obj("data",secret))))}) {
            JSONObject result = StudioBridge.call(null,obj("action","edit","document",source,
                    "operation",obj("op","update","id","pin","props",props),"includeDocument",false));
            assertFalse(result.has("document"));
            assertFalse(result.toString().contains(secret));
        }
    }

    @Test public void setSymbolAcceptsAnAnonymousDefinitionAndKeepsTheSourceReusable() throws Exception {
        JSONObject source = doc(label("title","首页"));
        JSONObject reply = StudioBridge.call(null,obj("action","edit","document",source,
                "operation",obj("op","setSymbol","id","titleBar","node",
                        obj("type","text","width",200,"height",48,"text","{{title}}"))));
        assertEquals("titleBar",reply.getJSONObject("changes").getString("id"));
        assertTrue(reply.getJSONObject("document").getJSONObject("symbols").has("titleBar"));
        assertFalse(source.has("symbols"));
    }
}
