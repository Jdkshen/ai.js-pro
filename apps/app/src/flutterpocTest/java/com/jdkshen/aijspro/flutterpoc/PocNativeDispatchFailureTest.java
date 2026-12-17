package com.jdkshen.aijspro.flutterpoc;

import android.content.Context;
import android.os.Message;
import org.json.JSONArray;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * P0-01-G6: a :native bind/dispatch failure must not hand back a successful token.
 *
 * <p>JUnit can only cover the no-Context branch (the Android unit-test stubs cannot bind a
 * service or obtain a Message). The bindService=false branch and the T04 attempt/idle
 * regressions are covered by the offline fake-runtime harness under
 * build/stageb-routing-harness/ (fake android.os.* classes).
 */
public class PocNativeDispatchFailureTest {
    private static final String NATIVE = "com.jdkshen.aijspro.flutterpoc.nativeproc.PocNativeRunner";
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Before public void resetState() throws Exception { reset(); }
    @After public void clearState() throws Exception { reset(); }

    @Test public void ensureConnectedReportsFalseWithoutContext() throws Exception {
        Method method = Class.forName(NATIVE).getDeclaredMethod("ensureConnected");
        method.setAccessible(true);
        assertEquals("missing appContext must report connect failure",
                Boolean.FALSE, method.invoke(null));
    }

    @Test public void dispatchReportsFalseWithoutContext() throws Exception {
        Method method = Class.forName(NATIVE).getDeclaredMethod("dispatch", Message.class);
        method.setAccessible(true);
        assertEquals("dispatch must report the synchronous failure",
                Boolean.FALSE, method.invoke(null, (Object) null));
        pending().clear();
    }

    @Test public void runWithoutContextThrowsAndLeavesNoToken() throws Exception {
        File script = temp.newFile("main.js");
        Method method = Class.forName(NATIVE).getDeclaredMethod("run",
                Context.class, File.class, File.class);
        method.setAccessible(true);
        try {
            method.invoke(null, null, script, temp.getRoot());
            fail("run must not return a successful token when the native host cannot be bound");
        } catch (InvocationTargetException expected) {
            assertTrue("must fail with IOException", expected.getCause() instanceof IOException);
            assertTrue(expected.getCause().getMessage().contains("隔离脚本进程不可用"));
        }
        assertTrue(tasks().isEmpty());
        assertEquals(0, runningTasks().length());
        assertTrue(pending().isEmpty());
    }

    @Test public void nullScriptStillReturnsNull() throws Exception {
        Method method = Class.forName(NATIVE).getDeclaredMethod("run",
                Context.class, File.class, File.class);
        method.setAccessible(true);
        assertNull(method.invoke(null, null, null, null));
    }

    private static void reset() throws Exception {
        tasks().clear();
        pending().clear();
        set("service", null);
        set("remoteBinder", null);
        set("connection", null);
        set("appContext", null);
        set("bound", false);
        set("binding", false);
        set("connectAttempt", 0);
        set("nextToken", 0);
        set("consecutiveDeaths", 0);
    }

    private static void set(String name, Object value) throws Exception {
        Field field = Class.forName(NATIVE).getDeclaredField(name);
        field.setAccessible(true);
        field.set(null, value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> tasks() throws Exception {
        Field field = Class.forName(NATIVE).getDeclaredField("TASKS");
        field.setAccessible(true);
        return (Map<String, Object>) field.get(null);
    }

    @SuppressWarnings("unchecked")
    private static List<Message> pending() throws Exception {
        Field field = Class.forName(NATIVE).getDeclaredField("PENDING");
        field.setAccessible(true);
        return (List<Message>) field.get(null);
    }

    private static JSONArray runningTasks() throws Exception {
        Method method = Class.forName(NATIVE).getDeclaredMethod("runningTasks");
        method.setAccessible(true);
        return (JSONArray) method.invoke(null);
    }
}