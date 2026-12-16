package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;
import static org.junit.Assert.*;

public class StudioRuntimeMatchTest {
    private static final String SESSION = "qa-042";
    private static final String TARGET = "node:4:" + SESSION;

    private static JSONArray list(JSONObject... nodes) {
        JSONArray result = new JSONArray();
        for (JSONObject node : nodes) result.put(node);
        return result;
    }

    private static JSONObject query(JSONObject... nodes) {
        return obj("sessionId",SESSION, "targetId",TARGET, "active",true, "applying",false,
                "coordinateSpace","natural_view_pixels", "nodes",list(nodes));
    }

    private static JSONObject view(String cls, String id, String text) {
        return obj("cls",cls, "id",id, "text",text, "x",41, "y",64, "w",200, "h",80, "vis",true);
    }

    private static JSONObject doc(JSONObject... nodes) {
        JSONObject page = obj("id","p", "name","Home", "width",340, "height",530, "padding",4,
                "background","#FFFFFF", "children",list(nodes));
        return obj("version",2, "pages",list(page));
    }

    private static JSONObject control(String type, String id, String label) {
        return obj("type",type, "id",id, "text",label, "x",6, "y",8, "width",110, "height",30);
    }

    private static JSONObject compare(JSONObject document, JSONObject data) {
        return StudioRuntimeMatch.compare(document,"p",data,2f,SESSION,TARGET);
    }

    @Test public void generatedScriptIdsAreNotConfusedWithLiteralIds() throws Exception {
        JSONObject live=query(view("JsTextView","studio_label","动态状态"));
        assertEquals(1,compare(doc(control("text","label","设计态")),live).getInt("matchedCount"));
        JSONObject exact=compare(doc(control("text","label","设计态"),control("text","studio_label","标题")),live);
        assertEquals(1,exact.getInt("matchedCount"));
        assertEquals("studio_label",exact.getJSONArray("matches").getJSONObject(0).getString("id"));
    }

    private static JSONObject draft(JSONObject data) {
        return StudioRuntimeMatch.draft(data,2f,SESSION,TARGET);
    }

    @Test public void matchesByStableIdBeforeCaptionAndReportsAbsoluteDpWithoutMutatingInputs() throws Exception {
        JSONObject box = obj("type","group", "id","box", "x",12, "y",14, "width",250, "height",180,
                "padding",7, "children",list(control("button","save","Save"), control("text","tag","Status")));
        JSONObject document = doc(box);
        JSONObject data = query(view("JsFrameLayout","box",null), view("TextView",null,"Status"),
                view("android.widget.Button",null,"Save"), view("MaterialButton","com.test:id/save","Changed"),
                view("TextView","extra","private-irrelevant"));
        String before = document.toString(), snapshot = data.toString();
        JSONObject result = compare(document,data);
        assertEquals(before,document.toString());
        assertEquals(snapshot,data.toString());
        assertFalse(result.toString().contains("private-irrelevant"));
        assertFalse(result.toString().contains("Changed"));
        assertEquals(3,result.getInt("matchedCount"));
        assertEquals(0,result.getInt("unmatchedCount"));
        JSONObject button = result.getJSONArray("matches").getJSONObject(1);
        assertEquals("id",button.getString("by"));
        assertEquals(3,button.getInt("index"));
        assertEquals(21,button.getInt("x"));
        assertEquals(32,button.getInt("y"));
        assertEquals(100,button.getInt("width"));
        assertEquals(40,button.getInt("height"));
        assertEquals(41,button.getJSONObject("px").getInt("x"));
        assertEquals(4 + 12 + 7 + 6,button.getJSONObject("design").getInt("x"));
        assertEquals(4 + 14 + 7 + 8,button.getJSONObject("design").getInt("y"));
        assertEquals("text+type",result.getJSONArray("matches").getJSONObject(2).getString("by"));
    }

    @Test public void supportsLegacyDocumentsAndOnlyRequestedPage() throws Exception {
        JSONObject legacy = StudioDocument.sample();
        JSONObject result = StudioRuntimeMatch.compare(legacy,null,
                query(view("JsTextView","status","new status")),3f,SESSION,TARGET);
        assertEquals(1,result.getInt("matchedCount"));
        assertEquals(2,result.getInt("unmatchedCount"));
        assertEquals(1,legacy.getInt("version"));
        JSONObject document = doc(control("text","first","Title"));
        document.getJSONArray("pages").put(obj("id","other", "name","Other", "width",360, "height",640,
                "background","#FFFFFF", "children",list(control("text","second","Title"))));
        JSONObject q = query(view("AppCompatTextView",null,"Title"));
        JSONObject second = StudioRuntimeMatch.compare(document,"other",q,2f,SESSION,TARGET);
        assertEquals("second",second.getJSONArray("matches").getJSONObject(0).getString("id"));
        assertThrows(IllegalArgumentException.class, () ->
                StudioRuntimeMatch.compare(document,"first",q,2f,SESSION,TARGET));
    }

    @Test public void ambiguousHiddenAndConflictingNodesNeverMatchByPosition() throws Exception {
        JSONObject document = doc(control("button","duplicate","Duplicate"),
                control("text","first","Same"), control("text","second","Same"),
                control("text","wrongKind","Different"), control("button","noUnique","Repeat"),
                control("button","mismatch","Other"), control("text","invisible","Hidden"),
                control("text","off","Not here").put("hidden",true));
        JSONObject q = query(view("Button","duplicate","Duplicate"),
                view("Button","duplicate",null).put("vis",false),
                view("TextView",null,"Same"), view("Button","wrongKind","Different"),
                view("AppCompatButton",null,"Repeat"),view("Button",null,"Repeat"),
                view("Button","unrelated","Other"), view("TextView","invisible","Hidden").put("vis",false),
                view("TextView","off","Not here"));
        JSONObject result = compare(document,q);
        assertEquals(0,result.getInt("matchedCount"));
        assertEquals(7,result.getInt("unmatchedCount"));
        assertEquals(1,result.getInt("hiddenCount"));
    }

    @Test public void rejectsUnverifiedTargetsAndInvalidCoordinates() throws Exception {
        JSONObject data = query(view("TextView","hello","Hello"));
        assertThrows(IllegalArgumentException.class, () -> StudioRuntimeMatch.draft(data,2f,"other",TARGET));
        assertThrows(IllegalArgumentException.class, () -> StudioRuntimeMatch.draft(data,2f,SESSION,"other"));
        assertThrows(IllegalArgumentException.class, () -> StudioRuntimeMatch.draft(data,Float.NaN,SESSION,TARGET));
        assertThrows(IllegalArgumentException.class, () -> StudioRuntimeMatch.draft(data,0f,SESSION,TARGET));
        assertThrows(IllegalArgumentException.class, () -> draft(query(view("Button","b","Go").put("x",3.25))));
        assertThrows(IllegalArgumentException.class, () -> draft(query(view("TextView","t",null).put("w",-1))));
        assertThrows(IllegalArgumentException.class, () -> draft(query(view("JsFrameLayout","root",null))));
        for (String flag : new String[]{"stale","unknownOutcome","applying"})
            assertThrows(IllegalArgumentException.class, () -> draft(query().put(flag,true)));
        assertThrows(IllegalArgumentException.class, () -> draft(query().put("active",false)));
        assertThrows(IllegalArgumentException.class, () -> draft(data.put("coordinateSpace","screen")));
    }

    @Test public void draftIsEditablePreviewableUnlinkedAndContainsNoInputValues() throws Exception {
        JSONObject data = query(view("JsFrameLayout","root",null), view("JsEditText","user","private-input"),
                view("TextInputEditText","password","private-password"), view("TextView","label","private-sensitive")
                        .put("sensitive",true),view("TextView","hidden","private-hidden").put("vis",false),
                view("ImageView","logo","private-path"), view("Button","action","Run"),
                view("CustomCanvas","custom","private-custom"));
        String before = data.toString();
        JSONObject result = draft(data);
        assertEquals(before,data.toString());
        assertFalse(result.toString().contains("private-"));
        assertFalse(result.getBoolean("sourceLinked"));
        assertFalse(result.getBoolean("written"));
        assertEquals(5,result.getInt("nodeCount"));
        assertEquals(3,result.getInt("skippedCount"));
        assertTrue(result.getJSONArray("warnings").length()>0);
        JSONObject document = result.getJSONObject("document");
        StudioV2.validate(document);
        assertEquals(2,document.getInt("version"));
        assertFalse(StudioV2.find(document,"user").has("value"));
        assertFalse(StudioV2.find(document,"user").has("text"));
        assertFalse(StudioV2.find(document,"action").has("action"));
        JSONObject edited = StudioV2.edit(document,obj("op","update","id","action","props",obj("text","Save")));
        assertEquals("Save",StudioV2.find(edited,"action").getString("text"));
        JSONObject preview = StudioBridge.call(null,obj("action","preview","document",edited));
        assertEquals(5,preview.getJSONArray("preview").length());
        JSONObject report = compare(doc(control("input","user",null)),data);
        assertEquals(1,report.getInt("matchedCount"));
        assertFalse(report.toString().contains("private-"));
    }

    @Test public void importedInputsKeepHintsAndMaskingButNeverLiveValues() throws Exception {
        String hint = "请输入密码 🔒";
        JSONObject data = query(view("JsEditText","pin","private-password")
                        .put("hint",hint).put("password",true).put("value","private-initial")
                        .put("contentDescription","private-description"),
                view("TextInputEditText","user","private-username").put("hint","账号").put("y",160),
                view("CustomPin","custom","private-custom").put("isInput",true)
                        .put("isPassword",true).put("y",260));
        JSONObject result = draft(data);
        assertFalse(result.toString().contains("private-"));
        JSONObject doc = result.getJSONObject("document");
        JSONObject pin = StudioV2.find(doc,"pin"), user = StudioV2.find(doc,"user");
        assertEquals(hint,pin.getString("text"));
        assertTrue(pin.getBoolean("password"));
        assertFalse(pin.has("value"));
        assertEquals("账号",user.getString("text"));
        assertFalse(user.has("password"));
        assertFalse(user.has("value"));
        assertTrue(StudioV2.find(doc,"custom").getBoolean("password"));
        assertFalse(StudioV2.find(doc,"custom").has("text"));
        StudioPreviewData preview = new StudioPreviewData(doc,obj("data",obj("pin","a😀","user","name")));
        assertEquals("••",preview.inputs.get("pin"));
        assertEquals("name",preview.inputs.get("user"));
        // Rhino and QuickJS share the classic exporter. Node uses the material variant.
        for (boolean material : new boolean[]{false,true}) {
            JSONObject payload = StudioV2Exporter.componentPayload(doc,material,result.getString("pageId"),0);
            assertTrue(payload.getString("xml").contains("inputType=\"textPassword\""));
            assertTrue(payload.getJSONArray("items").toString().contains(hint));
            assertFalse(payload.toString().contains("private-"));
            String panel = StudioV2Exporter.panelSource(doc,material);
            assertTrue(panel.contains("textPassword"));
            assertTrue(panel.contains(hint));
            assertFalse(panel.contains("private-"));
        }
    }

    @Test public void invalidHintNeverFallsBackToTextOrDescription() throws Exception {
        JSONObject data = query(view("EditText","pin","private-password").put("password",true)
                .put("hint","bad\u0000hint").put("contentDescription","private-description"));
        JSONObject pin = StudioV2.find(draft(data).getJSONObject("document"),"pin");
        assertTrue(pin.getBoolean("password"));
        assertFalse(pin.has("text"));
        assertFalse(pin.has("value"));
    }

    @Test public void collisionsClippingAndLargeScreensStillProduceAValidBoundedPage() throws Exception {
        JSONObject data = query(view("TextView","dup","one").put("x",-4), view("TextView","dup","two"),
                view("TextView","live1","three"), view("TextView","runtime","four"),
                view("ImageView",null,null).put("w",4096).put("h",8192));
        JSONObject out = draft(data);
        JSONObject document = out.getJSONObject("document");
        StudioV2.validate(document);
        assertTrue(out.getDouble("scale")<1);
        JSONObject page = document.getJSONArray("pages").getJSONObject(0);
        assertEquals(800,page.getInt("width"));
        assertNotEquals("runtime",page.getString("id"));
        assertNotEquals("dup",page.getJSONArray("children").getJSONObject(0).getString("id"));
        assertEquals("live1",page.getJSONArray("children").getJSONObject(2).getString("id"));
        assertEquals(0,page.getJSONArray("children").getJSONObject(0).getInt("x"));
    }

    @Test public void truncationSuppressesCaptionOnlyMatchesAndBoundsDraftSize() throws Exception {
        JSONObject q = query(view("Button",null,"Go")).put("truncated",true);
        JSONObject result = compare(doc(control("button","go","Go")),q);
        assertTrue(result.getBoolean("truncated"));
        assertEquals(0,result.getInt("matchedCount"));
        for (int i=0; i<150; i++) q.getJSONArray("nodes").put(view("TextView","row"+i,"Row"));
        JSONObject out = draft(q);
        assertEquals(StudioV2.MAX_NODES,out.getInt("nodeCount"));
        assertTrue(out.getBoolean("truncated"));
        StudioV2.validate(out.getJSONObject("document"));
    }
}
