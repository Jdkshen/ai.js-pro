package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;

import static com.jdkshen.aijspro.ui.editor.StudioV2.*;
import static org.junit.Assert.*;

public class StudioV2Test {
    private final JSONObject design = sample();

    private static JSONObject object(Object... pairs) throws Exception {
        JSONObject o = new JSONObject();
        for (int i = 0; i < pairs.length; i += 2) o.put((String) pairs[i], pairs[i + 1]);
        return o;
    }

    private static JSONObject node(String id, String type) throws Exception {
        return object("type", type, "id", id, "width", 100, "height", 40, "x", 10, "y", 12);
    }

    private static JSONObject update(String id, String key, Object value) throws Exception {
        return object("op", "update", "id", id, "props", object(key, value));
    }

    private static JSONObject move(String id, String parent, int index) throws Exception {
        return object("op", "move", "id", id, "parent", parent, "index", index);
    }

    private static void reject(JSONObject doc, JSONObject operation) {
        String before = doc.toString();
        assertThrows(IllegalArgumentException.class, () -> edit(doc, operation));
        assertEquals(before, doc.toString());
    }

    @Test public void dispatchesStrictlyAndDoesNotRelaxVersionOne() throws Exception {
        String json = design.toString(2);
        JSONObject restored = StudioDocument.parseAny(json);
        assertEquals(2, restored.getJSONArray("pages").length());
        assertEquals("status", find(restored, "run").getJSONObject("action").getString("target"));
        assertEquals("page2", find(restored, "settings").getJSONObject("action").getString("target"));
        assertTrue(find(restored, "alerts").getBoolean("checked"));
        assertNull(find(restored, "unknown"));
        String old = StudioDocument.sample().toString();
        assertEquals(1, StudioDocument.parseAny(old).getInt("version"));
        assertThrows(IllegalArgumentException.class, () -> parse(old));
        assertThrows(IllegalArgumentException.class, () -> StudioDocument.parse(json));
        assertThrows(IllegalArgumentException.class, () -> parse(json.replaceFirst("\\{", "{\"version\":2,")));
        assertThrows(IllegalArgumentException.class, () -> parse(json.replace("true", "TRUE")));
        assertThrows(IllegalArgumentException.class, () -> parse(json + "tail"));
        assertThrows(IllegalArgumentException.class, () -> parse(json.replace("等待检测", "\\uD800")));
        char[] spaces = new char[MAX_BYTES];
        Arrays.fill(spaces, ' ');
        assertThrows(IllegalArgumentException.class, () -> parse(json + new String(spaces)));
        assertThrows(IllegalArgumentException.class, () ->
                StudioDocument.parseAny(old + new String(spaces, 0, StudioDocument.MAX_BYTES)));
    }

    @Test public void upgradeKeepsIdsStylesAndActionsWithoutSharingReferences() throws Exception {
        JSONObject old = StudioDocument.sample();
        JSONObject root = old.getJSONObject("root").put("background", "#121314").put("padding", 42);
        root.getJSONArray("children").getJSONObject(0).put("id", "page1").put("size", 32).put("color", "#FFFFFF");
        old.getJSONArray("actions").getJSONObject(0).put("target", "page1");
        String before = old.toString();
        JSONObject upgraded = upgrade(old);
        assertEquals(before, old.toString());
        JSONObject page = upgraded.getJSONArray("pages").getJSONObject(0);
        assertNotEquals("page1", page.getString("id"));
        assertEquals("#121314", page.getString("background"));
        JSONObject text = find(upgraded, "page1");
        assertEquals(42, text.getInt("x"));
        assertEquals(32, text.getInt("size"));
        assertEquals("#FFFFFF", text.getString("color"));
        assertEquals("page1", find(upgraded, "simulate").getJSONObject("action").getString("target"));
        assertEquals("close", find(upgraded, "close").getJSONObject("action").getString("type"));
        text.put("text", "新内容");
        assertEquals(before, old.toString());
    }

    @Test public void addUpdateMoveDeleteAndReorderUseFinalIndex() throws Exception {
        String before = design.toString();
        JSONObject newNode = node("newItem", "text").put("text", "输入");
        JSONObject a = edit(design, object("op", "add", "parent", "hero", "node", newNode));
        newNode.put("text", "late edit");
        assertEquals("输入", find(a, "newItem").getString("text"));
        JSONObject b = edit(a, update("newItem", "color", "#098DEF"));
        JSONObject c = edit(b, move("newItem", "page1", 0));
        assertEquals("newItem", find(c, "page1").getJSONArray("children").getJSONObject(0).getString("id"));
        assertEquals(10, find(c, "newItem").getInt("x"));
        assertEquals(12, find(c, "newItem").getInt("y"));
        JSONObject d = edit(c, move("newItem", "page1", 3));
        assertEquals("newItem", find(d, "page1").getJSONArray("children").getJSONObject(3).getString("id"));
        JSONObject e = edit(d, object("op", "delete", "id", "newItem"));
        assertNull(find(e, "newItem"));
        assertNotNull(find(a, "newItem"));
        assertEquals(before, design.toString());
    }

    @Test public void duplicatesRemapInternalBindingsAndKeepExternalTargets() throws Exception {
        JSONObject copy = edit(design, object("op", "duplicate", "id", "page1"));
        assertEquals("page1_copy", copy.getJSONArray("pages").getJSONObject(2).getString("id"));
        assertEquals("status_copy", find(copy, "run_copy").getJSONObject("action").getString("target"));
        assertEquals("page2", find(copy, "settings_copy").getJSONObject("action").getString("target"));
        JSONObject again = edit(copy, object("op", "duplicate", "id", "page1"));
        assertNotNull(find(again, "title_copy2"));
        JSONObject onlyButton = edit(again, object("op", "duplicate", "id", "run"));
        assertEquals("status", find(onlyButton, "run_copy3").getJSONObject("action").getString("target"));
    }

    @Test public void editsThatBreakOwnershipLinksOrPageOrderAreAtomic() throws Exception {
        reject(design, move("hero", "hero", 0));
        reject(design, move("hero", "status", 0));
        reject(design, move("page2", "page1", 0));
        reject(design, move("hero", "page2", 0));
        reject(design, move("run", "page2", 0));
        reject(design, move("title", "page1", 100));
        reject(design, move("title", "page1", -1));
        reject(design, object("op", "delete", "id", "status"));
        reject(design, object("op", "delete", "id", "page1"));
        reject(design, update("status", "id", "new"));
        reject(design, update("hero", "children", new JSONArray()));
        reject(design, update("hero", "type", "group"));
        reject(design, object("op", "add", "parent", "page1", "node", node("page1", "text")));
        JSONObject unbound = edit(design, update("run", "action", JSONObject.NULL));
        assertFalse(find(unbound, "run").has("action"));
        assertNull(find(edit(unbound, object("op", "delete", "id", "status")), "status"));
    }

    @Test public void lockProtectsWholeSubtreeUntilExplicitUnlock() throws Exception {
        JSONObject locked = edit(design, update("hero", "locked", true));
        reject(locked, update("hero", "x", 0));
        reject(locked, update("title", "text", "变更"));
        reject(locked, object("op", "delete", "id", "hero"));
        reject(locked, move("title", "page1", 0));
        reject(locked, move("run", "hero", 0));
        reject(locked, object("op", "add", "parent", "hero", "node", node("other", "fab")));
        reject(locked, object("op", "update", "id", "hero", "props", object("locked", false, "x", 20)));
        JSONObject unlocked = edit(locked, update("hero", "locked", false));
        assertEquals(20, find(edit(unlocked, update("hero", "x", 20)), "hero").getInt("x"));
        JSONObject childLocked = edit(design, update("title", "locked", true));
        reject(childLocked, object("op", "delete", "id", "hero"));
    }

    @Test public void allControlsAreAllowedButScriptAndRemoteImageAreNot() throws Exception {
        JSONArray items = find(design, "page2").getJSONArray("children");
        items.put(node("logo", "image").put("text", "ic_launcher"));
        items.put(node("box", "group").put("children", new JSONArray().put(node("plus", "fab").put("text", "+"))));
        validate(parse(design.toString()));
        reject(design, update("logo", "text", "https://invalid/image.png"));
        reject(design, update("logo", "text", "file:///unsafe"));
        reject(design, update("logo", "text", "/sdcard/../bad"));
        reject(design, update("logo", "action", object("type", "exec")));
        reject(design, update("plus", "action", object("type", "eval")));
        reject(design, update("plus", "action", object("type", "close", "script", "exit()")));
        reject(design, update("plus", "action", object("type", "setText", "target", "status", "value", "x")));
        reject(design, update("plus", "action", object("type", "page", "target", "plus")));
        reject(design, update("threshold", "value", 101));
        reject(design, update("hero", "checked", 1));
        reject(design, update("status", "size", 10.5));
        reject(design, update("status", "align", "left"));
        reject(design, update("status", "hidden", "true"));
        reject(design, update("status", "color", "#1234"));
        reject(design, update("status", "x", -1));
        reject(design, update("page1", "width", 239));
        reject(design, update("page1", "height", 2401));
        reject(design, update("page1", "background", "#000"));
    }

    @Test public void boundsForDepthCountAndPages() throws Exception {
        JSONObject page = find(design, "page1");
        JSONObject doc = object("version", 2, "pages", new JSONArray().put(page));
        JSONArray list = new JSONArray();
        page.put("children", list);
        reject(doc, object("op", "delete", "id", "page1"));
        for (int i = 0; i < 6; i++) {
            JSONArray next = new JSONArray();
            list.put(node("group" + i, "group").put("children", next));
            list = next;
        }
        validate(parse(doc.toString()));
        list.put(node("toodeep", "button"));
        assertThrows(IllegalArgumentException.class, () -> validate(doc));
        list = new JSONArray();
        page.put("children", list);
        for (int i = 0; i < MAX_NODES; i++) list.put(node("item" + i, "text"));
        validate(doc);
        reject(doc, object("op", "duplicate", "id", "item0"));
        page.put("children", new JSONArray());
        JSONObject pages = doc;
        for (int i = 2; i <= MAX_PAGES; i++)
            pages = edit(pages, object("op", "addPage", "page", object("id", "page" + i, "name", "新页面",
                    "width", 340, "height", 560, "background", "#FFFFFF", "children", new JSONArray())));
        reject(pages, object("op", "duplicate", "id", "page1"));
    }
}
