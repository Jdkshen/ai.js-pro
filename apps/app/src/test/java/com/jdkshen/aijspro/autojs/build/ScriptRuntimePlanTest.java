package com.jdkshen.aijspro.autojs.build;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.*;

public class ScriptRuntimePlanTest {
    private final JSONObject app = new JSONObject();
    private final JSONObject graph = new JSONObject();

    @org.junit.Before public void completeByDefault() throws Exception {
        graph.put("complete", true);
    }

    private ScriptRuntimePlan plan(String engine) throws Exception {
        return ScriptRuntimePlan.resolve(app, engine, graph, Collections.emptySet());
    }

    @Test public void simpleScriptOmitsNativeBridges() throws Exception {
        ScriptRuntimePlan plan = plan("rhino");
        assertFalse(plan.node || plan.vision || plan.ocr || plan.conservative);
        assertFalse(plan.report().getBoolean("quickJsBridge"));
        assertTrue(plan("nodejs").node);
        assertFalse(plan("nodejs").vision);
    }

    @Test public void childEngineRequirementsApplyToWholeApk() throws Exception {
        graph.put("usesNode", true).put("usesQuickJs", true);
        ScriptRuntimePlan plan = plan("rhino");
        assertTrue(plan.node && plan.quickJs && plan.vision);
        assertFalse(plan.ocr);
    }

    @Test public void quickJsNativeLinkRequiresOpenCv() throws Exception {
        assertTrue(plan("quickjs").vision);
        assertFalse(plan("quickjs").cascades);
        app.put("optimization", new JSONObject().put("removeOpenCv", true));
        try {
            plan("quickjs");
            fail();
        } catch (java.io.IOException conflict) {
            assertTrue(conflict.getMessage().contains("QuickJS"));
        }
    }

    @Test public void imagesAndOcrPreserveTheirLibraries() throws Exception {
        graph.put("usesImages", true);
        assertTrue(plan("rhino").vision);
        assertTrue(plan("rhino").cascades);
        assertFalse(plan("rhino").ocr);
        graph.remove("usesImages");
        ScriptRuntimePlan ocr = ScriptRuntimePlan.resolve(app, "rhino", graph, Collections.singleton("ocr"));
        assertTrue(ocr.vision && ocr.ocr);
    }

    @Test public void incompleteScanOrExternalPluginKeepsLibraries() throws Exception {
        graph.put("complete", false);
        ScriptRuntimePlan result = plan("rhino");
        assertTrue(result.conservative && result.node && result.vision && result.ocr);
        graph.put("complete", true).put("externalPlugins", new org.json.JSONArray().put("third.party"));
        assertTrue(plan("rhino").conservative);
        assertTrue(plan("rhino").cascades);
    }

    @Test public void manualFullAndExplicitDisableAreRespected() throws Exception {
        app.put("features", new JSONObject().put("runtimeModules", "full"));
        assertTrue(plan("rhino").node);
        app.getJSONObject("features").put("nodejs", "disabled");
        assertFalse(plan("rhino").node);
        graph.put("usesNode", true);
        try {
            plan("rhino");
            fail();
        } catch (java.io.IOException conflict) {
            assertTrue(conflict.getMessage().contains("Node.js"));
        }
    }
}
