package com.jdkshen.aijspro.ui.editor;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;

import static org.junit.Assert.*;

public class StudioProjectTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private File write(String name, String text) throws Exception {
        File f = temp.newFile(name);
        Files.write(f.toPath(),text.getBytes(StandardCharsets.UTF_8));
        return f.getCanonicalFile();
    }

    private String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    @Test public void projectPreviewKeepsModuleSeparateFromImageAndDoesNotRunTheEntry() throws Exception {
        File main = write("main.node.js","require('./panel'); throw new Error('must not run');");
        String script = "ui.layout(<vertical><text id='title' text='Title'/><button id='save' text='Save'/></vertical>)";
        File panel = write("panel.js",script);
        JSONObject args = new JSONObject().put("action","project_preview").put("widthDp",320);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> StudioProject.call(temp.getRoot(),main,args))
                .getMessage().contains("Android"));
        JSONObject result = StudioProject.call(temp.getRoot(),main,args.put("output","table").put("limit",1));
        assertFalse(result.getBoolean("executed"));
        assertFalse(result.getBoolean("written"));
        assertFalse(result.has("path"));
        assertEquals("main.node.js",result.getString("entry"));
        assertEquals("panel.js",result.getString("modulePath"));
        assertEquals(NativeLayoutFiles.sha(script),result.getString("sha256"));
        assertEquals(320,result.getInt("widthDp"));
        assertEquals(1,result.getInt("nextOffset"));
        assertEquals("title",result.getJSONArray("preview").getJSONObject(0).getString("id"));
        JSONObject next = StudioProject.call(temp.getRoot(),main,args.put("offset",1)
                .put("pageId",result.getString("pageId")));
        assertEquals("save",next.getJSONArray("preview").getJSONObject(0).getString("id"));
        assertEquals(script,read(panel));
    }

    @Test public void directPreviewUsesV2ImportAndRejectsAmbiguousLayouts() throws Exception {
        String script = "ui.layout(<vertical><text id='title' text='Title'/></vertical>);";
        JSONObject args = new JSONObject().put("action","project_preview").put("source",script).put("output","table");
        JSONObject result = StudioProject.call(temp.getRoot(),null,args);
        assertEquals(2,result.getInt("version"));
        assertFalse(result.has("modulePath"));
        assertEquals("title",result.getJSONArray("preview").getJSONObject(0).getString("id"));
        args.put("source",script+"\n"+script);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> StudioProject.call(temp.getRoot(),null,args))
                .getMessage().contains("layoutId"));
        File file = write("views.qjs",script+"\n"+script);
        args.remove("source");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> StudioProject.call(temp.getRoot(),file,args))
                .getMessage().contains("layoutId"));
        String second = StudioProject.call(temp.getRoot(),file,new JSONObject().put("action","project_scan"))
                .getJSONArray("layouts").getJSONObject(1).getString("layoutId");
        assertEquals(2,StudioProject.call(temp.getRoot(),file,args.put("layoutId",second)).getInt("line"));
    }

    @Test public void applyAndRollbackOnlyAffectTheSelectedInlineLayoutAndPreserveCallbacks() throws Exception {
        File root = temp.getRoot(), home = temp.newFolder("private");
        String mainSource = "require('./panel');";
        File main = write("main.js",mainSource);
        String first = "ui.inflate(<vertical><text id='title' text='One'/></vertical>);";
        String source = first+"\n"+first+"\nui.title.on('click', onTitle);";
        File module = write("panel.js",source);
        String id = StudioProject.call(root,main,new JSONObject().put("action","project_scan"))
                .getJSONArray("layouts").getJSONObject(1).getString("layoutId");
        JSONObject args = new JSONObject().put("action","project_import").put("layoutId",id);
        JSONObject imported = StudioProject.call(root,main,args);
        String expected = imported.getString("sha256");
        assertEquals(NativeLayoutFiles.sha(source),expected);
        JSONObject edited = imported.getJSONObject("document");
        args.put("action","project_apply").put("expectedSha256",expected).put("document",edited);
        assertFalse(StudioProject.call(root,main,args,null,home).getBoolean("written"));
        StudioV2.find(edited,"title").put("text","Two");
        String fresh = first+"\n"+first.replace("One","Two")+"\nui.title.on('click', onTitle);";
        JSONObject copy = StudioProject.call(root,main,args.put("action","project_rewrite"));
        assertEquals(expected,copy.getString("sha256"));
        assertEquals(fresh,copy.getString("code"));
        assertEquals(source,read(module));
        args.put("action","project_apply").put("expectedSha256",NativeLayoutFiles.sha(mainSource));
        assertThrows(IllegalArgumentException.class, () -> StudioProject.call(root,main,args,null,home));
        assertEquals(source,read(module));
        args.put("expectedSha256",expected);
        JSONObject saved = StudioProject.call(root,main,args,null,home);
        assertTrue(saved.getBoolean("written"));
        assertEquals("panel.js",saved.getString("path"));
        assertEquals(NativeLayoutFiles.sha(fresh),saved.getString("sha256"));
        assertEquals(fresh,read(module));
        assertEquals(mainSource,read(main));
        assertThrows(IllegalArgumentException.class, () -> StudioProject.call(root,main,args,null,home));

        // Undo must work without a discoverable project entry, but never with a stale file revision.
        Files.delete(main.toPath());
        JSONObject undo = new JSONObject().put("action","project_rollback").put("expectedSha256",expected);
        assertThrows(IllegalArgumentException.class, () -> StudioProject.call(root,module,undo,null,home));
        assertEquals(fresh,read(module));
        JSONObject restored = StudioProject.call(root,module,undo.put("expectedSha256",saved.getString("sha256")),null,home);
        assertTrue(restored.getBoolean("rolledBack"));
        assertEquals(expected,restored.getString("sha256"));
        assertEquals(source,read(module));
        assertThrows(IllegalArgumentException.class, () -> StudioProject.call(root,module,undo.put("expectedSha256",expected),null,home));
    }

    @Test public void applyRejectsPartialEditsAndRollbackRejectsNonScriptsAndEscapes() throws Exception {
        File root = temp.newFolder("scripts").getCanonicalFile(), home = temp.newFolder("history");
        String source = "ui.layout(<vertical><text id='title' text='One'/></vertical>);";
        File file = new File(root,"main.js");
        Files.write(file.toPath(),source.getBytes(StandardCharsets.UTF_8));
        JSONObject op = new JSONObject().put("action","project_apply").put("expectedSha256",NativeLayoutFiles.sha(source));
        assertThrows(IllegalArgumentException.class, () -> StudioProject.call(root,file,op,null,home));
        StudioProject.Match layout = StudioProject.discover(file,null,root,Collections.emptyMap()).layouts.get(0);
        JSONObject edited = layout.document(2);
        StudioV2.find(edited,"title").put("text","Two").put("radius",17);
        op.put("layoutId",layout.id).put("document",edited.toString());
        assertThrows(IllegalArgumentException.class, () -> StudioProject.call(root,file,op,null,home));
        assertEquals(source,read(file));
        File outside = write("outside.js",source);
        File config = new File(root,"project.json");
        Files.write(config.toPath(),source.getBytes(StandardCharsets.UTF_8));
        JSONObject undo = new JSONObject().put("action","project_rollback").put("expectedSha256",NativeLayoutFiles.sha(source));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> StudioProject.call(root,outside,undo,null,home))
                .getMessage().contains("超出"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> StudioProject.call(root,config,undo,null,home))
                .getMessage().contains("脚本"));
    }

    @Test public void editorUsesDirtyModuleAndScopesDuplicateIdsToOneLiteral() throws Exception {
        File main=write("main.qjs","import './screens.js';");
        File module=write("screens.js","// saved");
        String layout="ui.inflate(<vertical><text id=\"title\" text=\"标题\"/></vertical>);";
        String source=layout+"\n"+layout+"\nrunBusiness();";
        StudioProject result=StudioProject.discover(main,null,temp.getRoot(),Collections.singletonMap(module,source));
        assertEquals(2,result.layouts.size());
        StudioProject.Match second=result.layouts.get(1);
        assertEquals("quickjs",second.engine);
        assertNotEquals(result.layouts.get(0).id,second.id);
        assertEquals(2,second.line);
        JSONObject edited=new JSONObject(second.document(2).toString().replace("标题","新标题"));
        assertEquals(layout+"\n"+layout.replace("标题","新标题")+"\nrunBusiness();",second.legacy.rewrite(edited));
        assertTrue(new String(Files.readAllBytes(module.toPath()),StandardCharsets.UTF_8).equals("// saved"));
    }

    @Test public void moduleScanCanPageAndRejectStaleSelections() throws Exception {
        File main=write("main.node.js","require('./a');require('./b');");
        String source="ui.layout(<vertical><text id=\"t\" text=\"相同内容\"/></vertical>)";
        write("a.js",source);
        File other=write("b.js",source);
        JSONObject args=new JSONObject().put("action","project_scan").put("limit",1);
        JSONObject scan=StudioProject.call(temp.getRoot(),main,args);
        assertEquals(2,scan.getInt("total"));
        assertEquals(1,scan.getInt("nextOffset"));
        JSONObject page=StudioProject.call(temp.getRoot(),main,args.put("offset",1));
        JSONObject item=page.getJSONArray("layouts").getJSONObject(0);
        assertTrue(page.isNull("nextOffset"));
        assertEquals("b.js",item.getString("path"));
        assertNotEquals(scan.getJSONArray("layouts").getJSONObject(0).getString("layoutId"),item.getString("layoutId"));
        JSONObject request=new JSONObject().put("action","project_import").put("layoutId",item.getString("layoutId"));
        assertEquals("node",StudioProject.call(temp.getRoot(),main,request).getString("engine"));
        Files.write(other.toPath(),(source+";").getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class,()->StudioProject.call(temp.getRoot(),main,request));
    }

    @Test public void importedIconTintAndMeasuredRowDoNotChangeTheOriginalLayout() throws Exception {
        String xml="floaty.window(<vertical><horizontal gravity='center_vertical'><text id='title' text='A'/>"
                +"<img id='icon' w='40' h='48' tint='#FFFFFF' src='@drawable/ic_clear_black_48dp'/></horizontal></vertical>)";
        StudioLegacy item=StudioLegacy.parse(xml);
        JSONObject doc=item.canvas(item.document());
        assertEquals("#FFFFFF",StudioV2.find(doc,"icon").getString("color"));
        assertEquals(12,StudioV2.find(doc,"title").getInt("y"));
        assertEquals(xml,item.rewrite(doc));
        StudioV2.find(doc,"icon").put("color","#AABBCC");
        assertEquals(xml.replace("#FFFFFF","#AABBCC"),item.rewrite(doc));
    }

    @Test public void changePreviewIsBoundedAndPreservesSurroundingContext() {
        assertTrue(StudioProject.changes("x\na=x","x\na=y").contains("第 2 行"));
        assertTrue(StudioProject.changes("","x").contains("+ x"));
        assertTrue(StudioProject.changes("x","").contains("− x"));
        assertTrue(StudioProject.changes("a",new String(new char[16384])).length()<1024);
    }
}
