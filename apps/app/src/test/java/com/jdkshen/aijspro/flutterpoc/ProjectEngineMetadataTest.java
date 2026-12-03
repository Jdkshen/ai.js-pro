package com.jdkshen.aijspro.flutterpoc;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProjectEngineMetadataTest {
    @Test public void explicitEngineHasTheSamePrecedenceAsPackagedExecution() throws Exception {
        assertEquals("quickjs", PocPackaging.projectEngine(new JSONObject("{\"engine\":\"quickjs\",\"type\":\"normal\"}")));
        assertEquals("rhino", PocPackaging.projectEngine(new JSONObject("{\"engine\":\"rhino\",\"type\":\"node\"}")));
    }
    @Test public void legacyProjectsKeepTypeBasedDefaults() throws Exception {
        assertEquals("node", PocPackaging.projectEngine(new JSONObject("{\"type\":\"node\"}")));
        assertEquals("rhino", PocPackaging.projectEngine(new JSONObject("{}")));
    }
}
