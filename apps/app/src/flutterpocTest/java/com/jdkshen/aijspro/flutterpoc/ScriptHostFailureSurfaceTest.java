package com.jdkshen.aijspro.flutterpoc;

import android.os.Bundle;
import android.util.Log;
import com.jdkshen.aijspro.flutterpoc.scriptproc.HostConsoleSink;
import com.jdkshen.aijspro.flutterpoc.scriptproc.ScriptFailureLog;
import com.jdkshen.aijspro.flutterpoc.scriptproc.PocScriptHost;
import com.stardust.autojs.script.JavaScriptSource;
import org.json.JSONArray;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * P0-01-G2: a :script task that fails before its STARTED receipt (unknown engine,
 * staging failure, etc.) used to only reach logcat. It must be surfaced in the main
 * process. Errors after STARTED are already toasted by the engine side and must not be
 * reported twice; unknown tokens and stopping tasks stay quiet.
 */
public class ScriptHostFailureSurfaceTest {
    private static final String HOST = "com.jdkshen.aijspro.flutterpoc.scriptproc.PocScriptHost";
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Before public void resetTasks() throws Exception { tasks().clear(); }
    @After public void clearTasks() throws Exception { tasks().clear(); }

    @Test public void unknownEngineBeforeStartedProducesVisibleError() throws Exception {
        putTask("1", "starting");
        assertTrue("pre-STARTED ERROR must be surfaced to the user",
                callOnError("1", "Unsupported JavaScript engine: v8"));
        assertNull("a failed startup task must leave the running list", tasks().get("1"));
        assertEquals(0, runningTasks().length());
    }

    @Test public void startedRuntimeErrorIsNotReportedTwice() throws Exception {
        putTask("2", "starting");
        callOnStarted("2", "probe", JavaScriptSource.ENGINE_QUICKJS);
        assertTrue("STARTED must mark the task as started", started("2"));
        assertFalse("runtime ERROR after STARTED is already toasted by the engine",
                callOnError("2", "boom"));
        assertNull(tasks().get("2"));
    }

    @Test public void stoppingOrUnknownTokenErrorsStayQuiet() throws Exception {
        assertFalse("unknown token must stay ignored",
                callOnError("never-seen", "Unsupported JavaScript engine: v8"));
        putTask("3", "stopping");
        assertFalse("user-initiated stop is not an error", callOnError("3", "脚本已停止"));
        putTask("4", "stopping");
        assertFalse("a stopping task must not report a startup failure",
                callOnError("4", "Unsupported JavaScript engine: v8"));
        assertEquals(0, runningTasks().length());
        assertFalse("missing token must not toast", callOnError(null, "boom"));
    }

    @Test public void startupFailureClassificationHelper() throws Exception {
        assertTrue(helper(true, false, false));
        assertFalse(helper(true, true, false));
        assertFalse(helper(false, false, false));
        assertFalse(helper(true, false, true));
    }

    private static void console(String token, String line, String[] texts, int[] levels) throws Exception {
        Method method = Class.forName(HOST).getDeclaredMethod("onConsole", String.class, String.class,
                int.class, String[].class, int[].class, long[].class);
        method.setAccessible(true);
        method.invoke(null, token, line, Log.ERROR, texts, levels, null);
    }

    private static long errors(String token, String needle) {
        return HostConsoleSink.snapshot(20, "script:" + token).stream()
                .filter(row -> row.level == Log.ERROR && row.line.contains(needle)).count();
    }

    @Test public void allEnginesShowBothStartupAndRuntimeFailures() throws Exception {
        for (String engine : new String[] { JavaScriptSource.ENGINE_RHINO, JavaScriptSource.ENGINE_QUICKJS,
                JavaScriptSource.ENGINE_NODE24 }) {
            String key = "startup-" + engine;
            putTask(key, "starting");
            assertTrue(callOnError(key, "preflight " + engine));
            assertEquals(1, errors(key, "preflight " + engine));
            assertEquals(1, errors(key, "启动失败"));
            callOnError(key, "preflight " + engine);
            assertEquals(1, errors(key, "preflight " + engine));

            key = "runtime-" + engine;
            putTask(key, "starting");
            callOnStarted(key, "probe", engine);
            assertFalse(callOnError(key, "thrown " + engine + "\n    at probe.js:31"));
            assertEquals(1, errors(key, "thrown " + engine));
            assertEquals(1, errors(key, "运行失败"));
            assertEquals(1, errors(key, "probe.js:31"));
        }
    }

    @Test public void dedupeOnlyTheCorrespondingTerminalErrorAcrossBothWireFormats() throws Exception {
        putTask("batch", "starting");
        callOnStarted("batch", "probe", JavaScriptSource.ENGINE_QUICKJS);
        console("batch", "ignored", new String[]{"info", "TypeError: expected\n    at file.js:7"},
                new int[]{Log.INFO, Log.ERROR});
        callOnError("batch", "TypeError: expected");
        assertEquals(1, errors("batch", "TypeError: expected"));
        assertEquals(0, errors("batch", "运行失败"));

        putTask("old", "starting");
        console("old", "legacy failure", null, null);
        callOnError("old", "legacy failure");
        assertEquals(1, errors("old", "legacy failure"));

        putTask("separate", "starting");
        console("separate", "first error", null, null);
        callOnError("separate", "different error");
        assertEquals(1, errors("separate", "first error"));
        assertEquals(1, errors("separate", "different error"));
    }

    @Test public void stopOrStaleReceiptsNeverAddErrors() throws Exception {
        putTask("stop", "stopping");
        callOnError("stop", "ignored stop");
        callOnError("unknown", "ignored old error");
        putTask("interrupted", "starting");
        callOnError("interrupted", "脚本已停止");
        assertEquals(0, errors("stop", ""));
        assertEquals(0, errors("unknown", ""));
        assertEquals(0, errors("interrupted", ""));
    }

    @Test public void missingFileAppearsEvenBeforeATaskExists() {
        long since = HostConsoleSink.version();
        String path = new java.io.File(temp.getRoot(), "no-such-script.js").getPath();
        java.io.IOException failure = new java.io.IOException("脚本文件不存在");
        try {
            ScriptFailureLog.submit(path, () -> { throw failure; });
            fail("expected a missing script");
        } catch (java.io.IOException expected) {
            assertSame(failure, expected);
            assertTrue(HostConsoleSink.snapshotSince(since, 20, null).stream().anyMatch(row ->
                    row.level == Log.ERROR && row.line.contains("脚本文件不存在") && row.name.equals("no-such-script.js")));
        }
    }

    private static boolean helper(boolean tracked, boolean started, boolean stopping) throws Exception {
        Method method = Class.forName(HOST).getDeclaredMethod(
                "shouldSurfaceStartupError", boolean.class, boolean.class, boolean.class);
        method.setAccessible(true);
        return Boolean.TRUE.equals(method.invoke(null, tracked, started, stopping));
    }

    private static boolean callOnError(String token, String message) throws Exception {
        Method method = Class.forName(HOST).getDeclaredMethod(
                "onError", String.class, String.class, Bundle.class);
        method.setAccessible(true);
        return Boolean.TRUE.equals(method.invoke(null, token, message, null));
    }

    private static void callOnStarted(String token, String name, String engine) throws Exception {
        Method method = Class.forName(HOST).getDeclaredMethod(
                "onStarted", String.class, String.class, String.class, Bundle.class);
        method.setAccessible(true);
        method.invoke(null, token, name, engine, null);
    }

    private static boolean started(String token) throws Exception {
        Object task = tasks().get(token);
        assertNotNull(task);
        Field field = task.getClass().getDeclaredField("started");
        field.setAccessible(true);
        return field.getBoolean(task);
    }

    private static void putTask(String token, String state) throws Exception {
        Class<?> taskClass = Class.forName(HOST + "$Task");
        Constructor<?> constructor = taskClass.getDeclaredConstructor(
                String.class, String.class, String.class, String.class);
        constructor.setAccessible(true);
        Object task = constructor.newInstance(token, "probe", "/tmp/" + token + ".js", "/tmp");
        Field stateField = taskClass.getDeclaredField("state");
        stateField.setAccessible(true);
        stateField.set(task, state);
        tasks().put(token, task);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> tasks() throws Exception {
        Field field = Class.forName(HOST).getDeclaredField("TASKS");
        field.setAccessible(true);
        return (Map<String, Object>) field.get(null);
    }

    private static JSONArray runningTasks() throws Exception {
        Method method = Class.forName(HOST).getDeclaredMethod("runningTasks");
        method.setAccessible(true);
        return (JSONArray) method.invoke(null);
    }
}