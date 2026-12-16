package com.jdkshen.aijspro.ui.editor;

import com.jdkshen.aijspro.ui.editor.StudioDevicePreview.VisibleRect;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;
import static com.jdkshen.aijspro.ui.editor.StudioDevicePreview.clickEvent;
import static org.junit.Assert.*;

public class StudioPreviewViewportTest {
    private static VisibleRect button(int y, int scrollY) {
        VisibleRect box = new VisibleRect(120, 48);
        box.offset(10, y - scrollY);
        return box.clip(0, 0, 360, 460) ? box : null;
    }

    @Test public void fullyVisibleAndPartiallyVisibleButtonsAllowOnlySimulatedClicks() throws Exception {
        for (int y : new int[]{0, 412, 459, -47}) {
            VisibleRect box = button(y, 0);
            JSONObject event = clickEvent("button", "setText", box, box);
            assertTrue(event.getBoolean("visibleInViewport"));
            assertFalse(event.getBoolean("hitTestVerified"));
            assertEquals("performClick", event.getString("mode"));
            assertFalse(event.has("reason"));
        }
    }

    @Test public void outsideOrJustTouchingViewportDoesNotCountAsVisible() throws Exception {
        for (int y : new int[]{-48, 460, 480}) {
            VisibleRect box = button(y, 0);
            JSONObject event = clickEvent("button", "setText", box, box);
            assertFalse(event.getBoolean("visibleInViewport"));
            assertFalse(event.getBoolean("performed"));
            assertFalse(event.getBoolean("hitTestVerified"));
            assertEquals("OUTSIDE_VIEWPORT", event.getString("reason"));
            assertFalse(event.has("value"));
            assertFalse(event.has("target"));
        }
        assertNull(button(480, 20));
        assertNotNull(button(480, 21));
    }

    @Test public void passiveChildNeedsPixelsInsideAllClipsAndItsReceiver() throws Exception {
        VisibleRect card = new VisibleRect(120, 80);
        card.offset(10, 30);
        VisibleRect label = new VisibleRect(120, 20);
        label.offset(10, 110);
        assertFalse(clickEvent("card", "page", label, card).getBoolean("visibleInViewport"));
        label.offset(0, -1);
        assertTrue(clickEvent("card", "page", label, card).getBoolean("visibleInViewport"));
        // Ancestor with 4 px bottom padding. Its clip excludes the sole remaining pixel.
        assertFalse(label.clip(10, 30, 130, 110 - 4));
        assertFalse(clickEvent("card", "page", label, card).getBoolean("visibleInViewport"));
        assertFalse(clickEvent("card", "page", null, card).getBoolean("performed"));
        assertFalse(clickEvent("card", "page", card, null).getBoolean("performed"));
    }

    private static JSONObject click(String id) {
        return obj("op", "click", "id", id);
    }

    @Test public void ignoredNavigationAndCloseDoNotDiscardFollowingSteps() throws Exception {
        JSONObject doc = StudioV2.sample();
        String original = doc.toString();
        JSONArray sequence = new JSONArray().put(click("settings")).put(click("close"))
                .put(click("run")).put(click("settings")).put(click("alerts"))
                .put(click("closeSettings")).put(click("unreachable"));
        StudioPreviewData plan = StudioPreviewData.forRender(doc, obj("steps", sequence));
        plan.walk(step -> plan.steps.size() > 2);
        assertEquals(6, plan.steps.size());
        assertEquals("page1", plan.steps.get(2).target.page.id);
        assertEquals("page2", plan.steps.get(4).target.page.id);
        assertEquals(1, plan.skippedSteps);
        assertEquals(original, doc.toString());
    }

    @Test public void skippedPageSwitchReportsWrongPageAtTheFollowingIndex() throws Exception {
        StudioPreviewData plan = StudioPreviewData.forRender(StudioV2.sample(), obj("steps",
                new JSONArray().put(click("settings")).put(click("alerts"))));
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> plan.walk(step -> false));
        assertTrue(error.getMessage().contains("steps[1]"));
        assertTrue(error.getMessage().contains("page1"));
    }

    @Test public void missingOrHiddenTargetsRemainErrorsForBothEntryPoints() throws Exception {
        JSONObject doc = StudioV2.sample();
        StudioV2.find(doc, "hero").put("hidden", true);
        for (String id : new String[]{"title", "absent"}) {
            String expected = id.equals("title") ? "隐藏" : "找不到控件";
            IllegalArgumentException one = assertThrows(IllegalArgumentException.class,
                    () -> StudioPreviewData.forRender(doc, obj("clickId", id)));
            assertTrue(one.getMessage().contains(expected));
            StudioPreviewData plan = StudioPreviewData.forRender(doc, obj("steps", new JSONArray().put(click(id))));
            IllegalArgumentException many = assertThrows(IllegalArgumentException.class,
                    () -> plan.walk(step -> true));
            assertTrue(many.getMessage().contains("steps[0]"));
            assertTrue(many.getMessage().contains(expected));
        }
    }
}
