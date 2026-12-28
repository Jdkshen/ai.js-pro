package org.autojs.source.engine.android;

import com.stardust.autojs.execution.ScriptUiDisplay;

import org.json.JSONObject;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.*;

/** Exercise the Node UI routing contract without submitting windows to Android. */
public class Node24VirtualUiTest {
    private static ScriptUiDisplay display(int id) {
        return new ScriptUiDisplay(id, UUID.randomUUID().toString());
    }

    @Test public void dialogFollowsCurrentJobAcrossRendererIpc() throws Exception {
        for (String windowType : new String[]{"activity", "overlay"}) {
            JSONObject request = new JSONObject().put("op", "dialog").put("windowType", windowType)
                    .put("dialogType", "select").put("owner", "node-owner");
            ScriptUiDisplay.write(request, display(22));
            ScriptUiDisplay target = display(31);
            Node24HostBridge.bindUiDisplay(request, target);
            JSONObject ipc = new JSONObject(request.toString());
            assertEquals(31, ScriptUiDisplay.read(ipc).getId());
            assertEquals("node-owner", ipc.getString("owner"));
            assertEquals(windowType, ipc.getString("windowType"));
            assertEquals("select", ipc.getString("dialogType"));
            Node24HostBridge.bindUiDisplay(ipc, null);
            assertNull(ScriptUiDisplay.read(ipc));
        }
    }

    @Test public void virtualActivityKeepsNativeDestinationOnly() throws Exception {
        JSONObject request = new JSONObject().put("op", "show").put("realJava", true);
        Node24HostBridge.bindUiDisplay(request, display(20));
        assertEquals(20, ScriptUiDisplay.read(request).getId());
        request.remove("realJava");
        try {
            Node24HostBridge.bindUiDisplay(request, display(21));
            fail("legacy UI would fall through to the default display");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("ui.Activity"));
        }
        Node24HostBridge.bindUiDisplay(request, null);
        assertNull(ScriptUiDisplay.read(request));
    }

    @Test public void virtualOverlayFailuresNeverFallThroughToTheDefaultDisplay() throws Exception {
        JSONObject request = new JSONObject().put("op", "floatingWindow").put("owner", "node-owner");
        ScriptUiDisplay target = display(8);
        JSONObject failed = Node24LocalOverlay.handle(null, "", request, target);
        assertFalse(failed.getBoolean("ok"));
        assertTrue(failed.getString("error").contains("未操作主屏"));
        for (String action : new String[]{"info", "show", "hide", "close", "pollEvents", "viewCommand"}) {
            request.put("action", action).put("overlayId", "stale-window");
            assertFalse(Node24LocalOverlay.handle(null, "", request, target).getBoolean("ok"));
            assertNull(Node24LocalOverlay.handle(null, "", request, null));
        }
        assertTrue(Node24LocalOverlay.handle(null, "", request.put("action", "closeAll"), target)
                .getBoolean("ok"));
    }
}
