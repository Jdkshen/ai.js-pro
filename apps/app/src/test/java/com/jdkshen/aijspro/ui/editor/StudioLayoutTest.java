package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static com.jdkshen.aijspro.ui.editor.StudioLayout.resolve;
import static com.jdkshen.aijspro.ui.editor.StudioLayout.warnings;
import static com.jdkshen.aijspro.ui.editor.StudioV2.*;
import static org.junit.Assert.*;

public class StudioLayoutTest {
    private static JSONObject obj(Object... pairs) throws Exception {
        JSONObject o = new JSONObject();
        for (int i = 0; i < pairs.length; i += 2) o.put((String) pairs[i], pairs[i + 1]);
        return o;
    }

    private static JSONObject node(String id, String type, int x, int y, int width, int height) throws Exception {
        return obj("id", id, "type", type, "x", x, "y", y, "width", width, "height", height);
    }

    private static JSONObject draft(JSONObject... children) throws Exception {
        JSONArray nodes = new JSONArray();
        for (JSONObject child : children) nodes.put(child);
        JSONObject page = obj("id", "mine", "name", "我的", "width", 340, "height", 560,
                "background", "#FFFFFF", "children", nodes);
        return obj("version", 2, "pages", new JSONArray().put(page));
    }

    private static JSONObject item(JSONArray list, String code) throws Exception {
        for (int i = 0; i < list.length(); i++) {
            JSONObject value = list.getJSONObject(i);
            if (code.equals(value.optString("code"))) return value;
        }
        return null;
    }

    @Test public void overflowAt412AndIntentionalOverlaysReportDistinctControlIds() throws Exception {
        JSONObject doc = draft(node("a", "button", 196, 24, 112, 50),
                node("b", "materialButton", 260, 24, 152, 38));
        JSONArray issues = warnings(resolve(doc, 0));
        assertEquals(3, issues.length());
        JSONObject overflow = item(issues, "OUT_OF_BOUNDS");
        assertEquals("mine", overflow.getString("pageId"));
        assertEquals("b", overflow.getString("id"));
        assertEquals(412, overflow.getInt("right"));
        assertEquals(340, overflow.getInt("availableWidth"));
        assertEquals("b", item(issues, "SMALL_TOUCH_TARGET").getString("id"));
        assertEquals("a", item(issues, "OVERLAP").getString("otherId"));
        find(doc, "a").put("allowOverlap", true);
        assertEquals(2, warnings(resolve(doc, 0)).length());
        find(doc, "b").put("hidden", true);
        assertEquals(0, warnings(resolve(doc, 0)).length());
    }

    @Test public void rowsSplitRemainderAndNestedColumnTracksContentNoDraftChanges() throws Exception {
        JSONObject row = node("actions", "group", 20, 30, 10, 100).put("layout", "row")
                .put("fillWidth", true).put("autoHeight", true).put("gap", 9).put("padding", 4)
                .put("children", new JSONArray()
                        .put(node("history", "button", 35, 40, 80, 48).put("weight", 1))
                        .put(node("disabled", "button", 0, 10, 80, 130).put("hidden", true))
                        .put(node("favorite", "button", 0, 0, 90, 50).put("weight", 1)));
        JSONObject doc = draft(row, node("label", "text", 44, 90, 80, 300)
                .put("autoHeight", true).put("text", "媒体库\n听歌历史"));
        find(doc, "mine").put("layout", "column").put("gap", 6).put("padding", 12).put("autoHeight", true);
        String before = doc.toString();
        JSONObject page = resolve(doc, 380);
        assertEquals(356, find(page, "actions").getInt("width"));
        assertEquals(58, find(page, "actions").getInt("height"));
        assertEquals(169, find(page, "history").getInt("width"));
        assertEquals(170, find(page, "favorite").getInt("width"));
        assertEquals(178, find(page, "favorite").getInt("x"));
        assertEquals(64, find(page, "label").getInt("y"));
        assertEquals(46, find(page, "label").getInt("height"));
        assertEquals(134, find(page, "mine").getInt("height"));
        assertEquals(0, warnings(page).length());
        assertEquals(before, doc.toString());
    }

    @Test public void verticalScrollDoesNotMaskHorizontalOverflowAndWeightsRespectPadding() throws Exception {
        JSONObject doc = draft(node("top", "button", 0, 0, 48, 100).put("weight", 1),
                node("bottom", "button", 0, 0, 48, 50).put("weight", 2));
        JSONObject p = find(doc, "mine").put("layout", "column").put("gap", 10).put("padding", 20);
        JSONObject layout = resolve(doc, 0);
        assertEquals(170, find(layout, "top").getInt("height"));
        assertEquals(340, find(layout, "bottom").getInt("height"));
        assertEquals(180, find(layout, "bottom").getInt("y"));
        find(doc, "top").remove("weight");
        find(doc, "bottom").remove("weight");
        find(doc, "bottom").put("height", 520).put("width", 300);
        assertNotNull(item(warnings(resolve(doc, 0)), "OUT_OF_BOUNDS"));
        p.put("scroll", true).put("autoHeight", true);
        layout = resolve(doc, 0);
        assertEquals(560, find(layout, "mine").getInt("height"));
        assertEquals(670, find(layout, "mine").getInt("contentHeight"));
        assertEquals(0, warnings(layout).length());
        find(doc, "bottom").put("width", 301);
        assertNotNull(item(warnings(resolve(doc, 0)), "OUT_OF_BOUNDS"));
    }

    @Test public void containerPaddingAffectsBoundsAndOverlapAcrossLevels() throws Exception {
        JSONObject child = node("nested", "button", 10, 10, 90, 50);
        JSONObject doc = draft(node("box", "card", 20, 20, 110, 100).put("padding", 10)
                        .put("children", new JSONArray().put(child)), node("outside", "button", 129, 20, 80, 50));
        JSONArray list = warnings(resolve(doc, 0));
        assertEquals("box", item(list, "OUT_OF_BOUNDS").getString("parentId"));
        assertEquals("nested", item(list, "OVERLAP").getString("otherId"));
        child.put("width", 80);
        assertEquals(0, warnings(resolve(doc, 0)).length());
        find(doc, "box").put("hidden", true);
        assertEquals(0, warnings(resolve(doc, 0)).length());
    }

    @Test public void scrolledOffscreenRowsDoNotCollideWithFixedFooter() throws Exception {
        JSONArray rows = new JSONArray().put(node("row1", "button", 0, 0, 180, 72))
                .put(node("row2", "button", 0, 80, 180, 72));
        JSONObject scroller = node("items", "group", 0, 0, 180, 80).put("scroll", true).put("children", rows);
        JSONObject doc = draft(scroller, node("fixed", "button", 0, 80, 180, 72));
        assertEquals(0, warnings(resolve(doc, 0)).length());
        rows.put(node("row3", "button", 0, 100, 180, 72));
        JSONObject collision = item(warnings(resolve(doc, 0)), "OVERLAP");
        assertEquals("row3", collision.getString("id"));
        assertEquals("row2", collision.getString("otherId"));
    }

    @Test public void themeUpdateRoundTripsAndInvalidReferencesAreRejected() throws Exception {
        JSONObject doc = draft(node("title", "text", 0, 0, 140, 60).put("color", "$ink"));
        doc.put("theme", obj("ink", "#705BEA", "surface", "#121212"));
        find(doc, "mine").put("background", "$surface");
        JSONObject next = edit(doc, obj("op", "setTheme", "props", obj("ink", "#94BDAB")));
        JSONObject resolved = resolve(parse(next.toString()), 0);
        assertEquals("#94BDAB", find(resolved, "title").getString("color"));
        assertEquals("$ink", find(next, "title").getString("color"));
        assertEquals("#121212", find(resolved, "mine").getString("background"));
        assertEquals("#705BEA", doc.getJSONObject("theme").getString("ink"));
        assertThrows(IllegalArgumentException.class, () ->
                edit(doc, obj("op", "setTheme", "props", obj("ink", JSONObject.NULL))));
        doc.getJSONObject("theme").put("bad", "$ink");
        assertThrows(IllegalArgumentException.class, () -> validate(doc));
    }

    @Test public void validationKeepsIndependentPathsAndRejectsInapplicableFlags() throws Exception {
        JSONObject bad = node("broken", "button", -1, -3, 110, 40).put("action", obj("type", "page", "target", "missing"))
                .put("password", true);
        JSONObject doc = draft(bad, node("field", "input", 0, 10, 60, 48).put("password", true));
        ValidationException failure = assertThrows(ValidationException.class, () -> parse(doc.toString()));
        JSONArray errors = failure.errors();
        assertEquals(4, errors.length());
        assertEquals("pages[0].children[0].x", errors.getJSONObject(0).getString("path"));
        assertEquals("pages[0].children[0].action.target", errors.getJSONObject(3).getString("path"));
        assertEquals("broken", errors.getJSONObject(3).getString("id"));
        bad.remove("password");
        bad.remove("action");
        bad.put("x", 0).put("y", 0);
        assertTrue(find(parse(doc.toString()), "field").getBoolean("password"));
        bad.put("scroll", true);
        assertThrows(ValidationException.class, () -> validate(doc));
        bad.remove("scroll");
        bad.put("weight", 1);
        assertThrows(ValidationException.class, () -> validate(doc));
        find(doc, "mine").put("layout", "column").put("autoHeight", true);
        assertThrows(ValidationException.class, () -> validate(doc));
    }

    @Test public void duplicateFindsFreeSpaceAndStaysInsideParentEvenNearEdge() throws Exception {
        JSONObject doc = draft(node("st", "button", 16, 60, 120, 50));
        JSONObject copy = edit(doc, obj("op", "duplicate", "id", "st"));
        JSONObject st = find(copy, "st_copy");
        assertTrue(st.getInt("x") != 16 || st.getInt("y") != 60);
        assertEquals(0, warnings(resolve(copy, 0)).length());
        assertNull(find(doc, "st_copy"));
        JSONObject crowded = draft(node("st", "button", 8, 10, 332, 550));
        JSONObject duplicate = find(edit(crowded, obj("op", "duplicate", "id", "st")), "st_copy");
        assertEquals(0, duplicate.getInt("x"));
        assertEquals(0, duplicate.getInt("y"));
    }
}
