package com.jdkshen.aijspro.ui.editor;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public final class EditorDisplayLaunchTest {
    private static final String PATH = "/samples/Node 引擎/原生 UI/入口.js";

    private static class Controller implements EditorDisplayLaunch.Control {
        final List<String> calls = new ArrayList<>();
        int id = 42;
        boolean authorized = true, preview, change, failPreview;
        String status = "ATTACHED";

        @Override public JSONObject call(JSONObject args) {
            try {
                return respond(args);
            } catch (org.json.JSONException failure) {
                throw new AssertionError(failure);
            }
        }

        private JSONObject respond(JSONObject args) throws org.json.JSONException {
            String op = args.getString("op");
            calls.add(op);
            if ("start".equals(op)) id = 51;
            if ("script".equals(op)) {
                assertTrue(id > 0);
                assertEquals(id, args.getInt("displayId"));
                assertEquals(PATH, args.getString("path"));
                if (change) id++;
            }
            if ("preview".equals(op)) {
                assertEquals(id, args.getInt("displayId"));
                preview = args.getBoolean("on");
                if (failPreview) return new JSONObject().put("ok", false).put("error", "需要悬浮窗权限");
            }
            return new JSONObject().put("ok", true).put("shizukuRunning", true)
                    .put("shizukuAuthorized", authorized).put("active", id != -1)
                    .put("displayId", id).put("previewActive", preview).put("status", status);
        }
    }

    @Test public void idleInternalStatusCanStartButCannotConfirmAnInactiveBackend() throws Exception {
        Controller controller = new Controller();
        controller.id = -1;
        controller.authorized = false;
        EditorDisplayLaunch.run(PATH, args -> {
            JSONObject reply = controller.call(args);
            try {
                return reply.put("backend", "internal-adb").put("backendOnDemand", true)
                        .put("backendRunning", controller.id > 0).put("backendAuthorized", controller.id > 0);
            } catch (org.json.JSONException failure) { throw new AssertionError(failure); }
        });
        assertEquals(Arrays.asList("status", "start", "script", "preview"), controller.calls);
        controller.id = -1;
        controller.calls.clear();
        assertThrows(IllegalStateException.class, () -> EditorDisplayLaunch.run(PATH, args -> {
            try {
                return controller.call(args).put("backend", "internal-adb").put("backendOnDemand", true)
                        .put("backendRunning", false).put("backendAuthorized", false);
            } catch (org.json.JSONException failure) { throw new AssertionError(failure); }
        }));
        assertEquals(Arrays.asList("status", "start"), controller.calls);
    }

    @Test public void targetFollowsStartRunAndPreview() throws Exception {
        Controller controller = new Controller();
        controller.id = -1;
        EditorDisplayLaunch.run(PATH, 3, args -> {
            assertEquals(3, args.optInt("slot"));
            return controller.call(args);
        });
        assertEquals(Arrays.asList("status", "start", "script", "preview"), controller.calls);
        assertThrows(IllegalArgumentException.class, () -> EditorDisplayLaunch.run(PATH, 4, controller));
    }

    @Test public void createsOnlyMissingDisplayThenShowsAttachedScript() throws Exception {
        Controller controller = new Controller();
        controller.id = -1;
        assertTrue(EditorDisplayLaunch.run(PATH, controller).contains("已在虚拟屏运行"));
        assertEquals(Arrays.asList("status", "start", "script", "preview"), controller.calls);
    }

    @Test public void activeWindowAndBackgroundScriptsDoNotOpenPreview() throws Exception {
        for (String status : Arrays.asList("ATTACHED", "STARTED", "COMPLETED")) {
            Controller controller = new Controller();
            controller.preview = "ATTACHED".equals(status);
            controller.status = status;
            EditorDisplayLaunch.run(PATH, controller);
            assertEquals(Arrays.asList("status", "script"), controller.calls);
        }
    }

    @Test public void permissionFailureAndPrimaryDisplayIdCannotSubmitScript() {
        for (boolean granted : new boolean[]{true, false}) {
            Controller controller = new Controller();
            controller.authorized = granted;
            controller.id = granted ? 0 : -1;
            assertThrows(IllegalStateException.class, () -> EditorDisplayLaunch.run(PATH, controller));
            assertEquals(Arrays.asList("status"), controller.calls);
        }
    }

    @Test public void changedTargetOrUnconfirmedExecutionNeverRetriesScript() {
        for (boolean replaced : new boolean[]{true, false}) {
            Controller controller = new Controller();
            controller.change = replaced;
            controller.status = replaced ? "ATTACHED" : "PENDING";
            assertThrows(IllegalStateException.class, () -> EditorDisplayLaunch.run(PATH, controller));
            assertEquals(Arrays.asList("status", "script"), controller.calls);
        }
    }

    @Test public void distinguishesPreviewFailureFromLaunchFailure() throws Exception {
        Controller controller = new Controller();
        controller.failPreview = true;
        String reply = EditorDisplayLaunch.run(PATH, controller);
        assertTrue(reply.contains("脚本已启动"));
        assertTrue(reply.contains("需要悬浮窗权限"));
        assertEquals(Arrays.asList("status", "script", "preview"), controller.calls);
    }
}
