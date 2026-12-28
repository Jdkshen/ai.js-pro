package com.jdkshen.aijspro.flutterpoc;

import android.os.Bundle;
import com.jdkshen.aijspro.flutterpoc.nativeproc.PocNativeRunner;
import com.jdkshen.aijspro.flutterpoc.scriptproc.PocScriptHost;
import com.stardust.autojs.script.JavaScriptSource;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * FW-02: both host clients must take the engine label from the STARTED receipt. Unknown or
 * late receipts must not invent a ghost task or move a stopping task back to running.
 */
public class TaskEngineReceiptTest {
    private static final String HOST = "com.jdkshen.aijspro.flutterpoc.scriptproc.PocScriptHost";
    private static final String NATIVE = "com.jdkshen.aijspro.flutterpoc.nativeproc.PocNativeRunner";

    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Before public void resetTasks() throws Exception {
        tasks(HOST).clear();
        tasks(NATIVE).clear();
    }

    @After public void clearTasksAfterTest() throws Exception {
        tasks(HOST).clear();
        tasks(NATIVE).clear();
    }

    @Test public void scriptHostStartedReceiptReplacesPredictedEngine() throws Exception {
        putHostTask("1", "Rhino");
        callHostStarted("1", "probe", JavaScriptSource.ENGINE_QUICKJS);
        JSONObject row = rowFor(runningTasks(HOST), "script:1");
        assertEquals("QuickJS", row.getString("engine"));
        assertEquals("running", row.getString("state"));
    }

    @Test public void scriptHostLateStartedDoesNotResurrectEndedOrUnknownToken() throws Exception {
        putHostTask("1", "Rhino");
        tasks(HOST).remove("1");
        callHostStarted("1", "late", JavaScriptSource.ENGINE_NODE24);
        callHostStarted("never-seen", "late", JavaScriptSource.ENGINE_NODE24);
        assertEquals(0, runningTasks(HOST).length());
    }

    @Test public void scriptHostLateStartedCannotTurnStoppingBackToRunning() throws Exception {
        putHostTask("2", "Rhino");
        Object task = tasks(HOST).get("2");
        setField(task, "state", "stopping");
        callHostStarted("2", "probe", JavaScriptSource.ENGINE_NODE24);
        JSONObject row = rowFor(runningTasks(HOST), "script:2");
        assertEquals("stopping", row.getString("state"));
        assertEquals("正在停止", row.getString("detail"));
        assertEquals("Node", row.getString("engine"));
    }

    @Test public void scriptHostReceiptWithoutUsableEngineKeepsPrediction() throws Exception {
        putHostTask("3", "Rhino");
        callHostStarted("3", "probe", null);
        assertEquals("Rhino", rowFor(runningTasks(HOST), "script:3").getString("engine"));
        callHostStarted("3", "probe", "mystery-engine");
        assertEquals("Rhino", rowFor(runningTasks(HOST), "script:3").getString("engine"));
    }

    @Test public void nativeHostStartedReceiptReplacesFixedRhino() throws Exception {
        putNativeTask("1", "Rhino");
        callNativeStarted("1", "probe", JavaScriptSource.ENGINE_NODE24);
        JSONObject row = rowFor(runningTasks(NATIVE), "native:1");
        assertEquals("Node", row.getString("engine"));
        assertEquals("running", row.getString("state"));
    }

    @Test public void nativeStopRetainsTaskUntilFinishedDespiteLateStarted() throws Exception {
        putNativeTask("2", "Rhino");
        setField(tasks(NATIVE).get("2"), "state", "stopping");
        callNativeStarted("2", "late", JavaScriptSource.ENGINE_QUICKJS);
        JSONObject row = rowFor(runningTasks(NATIVE), "native:2");
        assertEquals("QuickJS", row.getString("engine"));
        assertEquals("stopping", row.getString("state"));
        assertEquals("正在停止", row.getString("detail"));

        Method finished = Class.forName(NATIVE).getDeclaredMethod("onFinished", String.class);
        finished.setAccessible(true);
        finished.invoke(null, "2");
        assertEquals(0, runningTasks(NATIVE).length());
    }

    @Test public void nativeStopAllWithoutConnectionCannotHideSubmittedTask() throws Exception {
        putNativeTask("3", "Rhino");
        callNativeStarted("3", "probe", JavaScriptSource.ENGINE_RHINO);
        assertFalse(PocNativeRunner.requestStopAll());
        assertEquals("running", rowFor(runningTasks(NATIVE), "native:3").getString("state"));
    }

    @Test public void nativeHostLateStartedDoesNotResurrectOrOverwrite() throws Exception {
        putNativeTask("1", "Rhino");
        tasks(NATIVE).remove("1");
        callNativeStarted("1", "late", JavaScriptSource.ENGINE_QUICKJS);
        callNativeStarted("never-seen", "late", JavaScriptSource.ENGINE_QUICKJS);
        assertEquals(0, runningTasks(NATIVE).length());

        putNativeTask("2", "Rhino");
        callNativeStarted("2", "probe", "mystery-engine");
        assertEquals("Rhino", rowFor(runningTasks(NATIVE), "native:2").getString("engine"));
        callNativeStarted("2", "probe", null);
        assertEquals("Rhino", rowFor(runningTasks(NATIVE), "native:2").getString("engine"));
    }

    @Test public void runtimeEngineNamesMapToTheExistingTaskPageLabels() {
        assertEquals("Node", PocScriptHost.engineLabel(JavaScriptSource.ENGINE_NODE24));
        assertEquals("QuickJS", PocScriptHost.engineLabel(JavaScriptSource.ENGINE_QUICKJS));
        assertEquals("Rhino", PocScriptHost.engineLabel(JavaScriptSource.ENGINE_RHINO));
        assertEquals("Node", PocScriptHost.engineLabel("Node24"));
        assertEquals("Node", PocScriptHost.engineLabel("nodejs"));
        assertEquals("QuickJS", PocScriptHost.engineLabel("quickjs"));
        assertEquals("Rhino", PocScriptHost.engineLabel("rhino"));
        assertEquals("Node", PocScriptHost.engineLabel("com.stardust.autojs.script.JavaScriptSource.Node24"));
        assertEquals("", PocScriptHost.engineLabel((String) null));
        assertEquals("", PocScriptHost.engineLabel(""));
        assertEquals("", PocScriptHost.engineLabel("mystery-engine"));
        // Strict labels: lookalikes must not be guessed into an engine badge.
        assertEquals("", PocScriptHost.engineLabel("vendor.node.engine"));
        assertEquals("", PocScriptHost.engineLabel("quickjs-notes"));
        assertEquals("", PocScriptHost.engineLabel("com.stardust.autojs.script.AutoFileSource.Engine"));
    }

    @Test public void previewUsesDirectiveAndSuffixInsteadOfHeadKeywords() throws Exception {
        File demo = temp.newFile("demo.node.js");
        File directive = temp.newFile("directive.js");
        File notes = temp.newFile("notes.js");
        File main = temp.newFile("main.js");
        write(demo, "1+1");
        write(directive, "\"node\";\n1+1");
        write(notes, "// quickjs notes\n1+1");
        write(main, "1+1");
        assertEquals("Node", PocScriptHost.previewEngineLabel(demo, null));
        assertEquals("Node", PocScriptHost.previewEngineLabel(directive, null));
        assertEquals("Rhino", PocScriptHost.previewEngineLabel(notes, null));
        assertEquals("Rhino", PocScriptHost.previewEngineLabel(main, null));
        assertEquals("QuickJS", PocScriptHost.previewEngineLabel(main, "quickjs"));
        assertEquals("", PocScriptHost.previewEngineLabel(main, "v8"));
    }

    private static void write(File file, String text) throws Exception {
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> tasks(String className) throws Exception {
        Field field = Class.forName(className).getDeclaredField("TASKS");
        field.setAccessible(true);
        return (Map<String, Object>) field.get(null);
    }

    private static Object newTask(String className, String token) throws Exception {
        Class<?> taskClass = Class.forName(className + "$Task");
        Constructor<?> constructor;
        if (HOST.equals(className)) {
            constructor = taskClass.getDeclaredConstructor(
                    String.class, String.class, String.class, String.class);
            constructor.setAccessible(true);
            return constructor.newInstance(token, "probe", "/tmp/" + token + ".js", "/tmp");
        }
        constructor = taskClass.getDeclaredConstructor(String.class, String.class, String.class);
        constructor.setAccessible(true);
        return constructor.newInstance(token, "probe", "/tmp/" + token + ".js");
    }

    private static void putHostTask(String token, String engine) throws Exception {
        Object task = newTask(HOST, token);
        setField(task, "engine", engine);
        tasks(HOST).put(token, task);
    }

    private static void putNativeTask(String token, String engine) throws Exception {
        Object task = newTask(NATIVE, token);
        setField(task, "engine", engine);
        tasks(NATIVE).put(token, task);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static void callHostStarted(String token, String name, String engine) throws Exception {
        // Bundle is final and a JVM stub here; the engine arrives as its own argument.
        Method method = Class.forName(HOST).getDeclaredMethod(
                "onStarted", String.class, String.class, String.class, Bundle.class);
        method.setAccessible(true);
        method.invoke(null, token, name, engine, null);
    }

    private static void callNativeStarted(String token, String name, String engine) throws Exception {
        Method method = Class.forName(NATIVE).getDeclaredMethod(
                "onStarted", String.class, String.class, String.class);
        method.setAccessible(true);
        method.invoke(null, token, name, engine);
    }

    private static JSONArray runningTasks(String className) throws Exception {
        Method method = Class.forName(className).getDeclaredMethod("runningTasks");
        method.setAccessible(true);
        return (JSONArray) method.invoke(null);
    }

    private static JSONObject rowFor(JSONArray rows, String token) throws Exception {
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            if (token.equals(row.optString("token"))) return row;
        }
        fail("missing task row: " + token);
        return null;
    }
}
