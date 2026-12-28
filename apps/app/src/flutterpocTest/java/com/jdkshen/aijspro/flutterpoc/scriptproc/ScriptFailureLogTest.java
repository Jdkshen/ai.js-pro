package com.jdkshen.aijspro.flutterpoc.scriptproc;

import android.os.Bundle;
import android.util.Log;

import com.stardust.autojs.execution.ExecutionConfig;
import com.stardust.autojs.script.StringScriptSource;

import org.junit.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

import static org.junit.Assert.*;

public class ScriptFailureLogTest {
    @Test public void includesStackOrCompactReceiptButNeverBothCopies() {
        ScriptFailureLog log = new ScriptFailureLog();
        String stack = "java.lang.IllegalArgumentException: missing module\n    at app.js:42";
        String result = log.missing("entry", false, false, "missing module",
                "java.lang.IllegalArgumentException", stack);
        assertTrue(result.contains("启动失败"));
        assertTrue(result.contains(stack));
        assertEquals(result.indexOf("missing module"), result.lastIndexOf("missing module"));
        assertTrue(log.missing("entry", true, false, "compact", null, null).contains("compact"));
        assertTrue(log.missing("entry", true, false, null, "ErrorType", null).contains("ErrorType"));
        assertTrue(log.missing("entry", true, false, null, null, null).contains("未知错误"));
    }

    @Test public void aDifferentErrorOrLevelMustNotHideTheFailure() {
        ScriptFailureLog log = new ScriptFailureLog();
        log.observe(Log.INFO, "boom");
        log.observe(Log.ERROR, "boom twice");
        assertNotNull(log.missing("x", true, false, "boom", null));
        log.observe(Log.ERROR, "boom\n    at foo.js:2");
        log.observe(Log.ERROR, "cleanup failed");
        assertNull(log.missing("x", true, false, "boom", null));
        assertNotNull(new ScriptFailureLog().missing("x", true, false, "boom", null));
    }

    @Test public void aTruncatedBatchOnlyNeedsTheMissingTailOfTheStack() {
        String summary = "entry failure";
        String trace = "java.lang.Error: " + summary + "\n" +
                new String(new char[8500]).replace('\0', 'x') + "\n    at main.js:99";
        ConsoleBatch.Batch batch = new ConsoleBatch().append(Log.ERROR, trace);
        ScriptFailureLog log = new ScriptFailureLog();
        log.observe(Log.ERROR, batch.segmentTexts[0]);
        String tail = log.missing("probe", true, false, summary, "java.lang.Error", trace);
        assertTrue(tail.contains("main.js:99"));
        assertFalse(tail.contains(summary));
        assertTrue(tail.length() < 1000);
    }

    @Test public void distinctErrorsWithTheSameLongPrefixAreNotMerged() {
        String prefix = new String(new char[1300]).replace('\0', 'x');
        ScriptFailureLog log = new ScriptFailureLog();
        log.observe(Log.ERROR, prefix + "file1");
        assertNotNull(log.missing("probe", true, false, prefix + "file2", null));
        log.observe(Log.ERROR, "java.lang.Error: boom\n\tat file.js:1");
        assertNull(log.missing("probe", true, false, "boom", "java.lang.Error", null));
    }

    @Test public void remoteFailureWithoutAListenerReachesBothLogs() throws Exception {
        String token = "actor-null-listener";
        RemoteScriptExecution actor = new RemoteScriptExecution(token, null,
                new StringScriptSource("probe", ""), ExecutionConfig.getDefault(), null);
        Class<?> task = Class.forName(PocScriptHost.class.getName() + "$Task");
        Constructor<?> ctor = task.getDeclaredConstructor(
                String.class, String.class, String.class, String.class);
        ctor.setAccessible(true);
        Map<String, Object> tasks = registry("TASKS"), actors = registry("ACTORS");
        tasks.put(token, ctor.newInstance(token, "probe", "/tmp/probe.js", "/tmp"));
        actors.put(token, actor);
        try {
            Method error = PocScriptHost.class.getDeclaredMethod(
                    "onError", String.class, String.class, Bundle.class);
            error.setAccessible(true);
            assertFalse((Boolean) error.invoke(null, token, "module missing", null));
            assertFalse(tasks.containsKey(token));
            assertFalse(actors.containsKey(token));
            assertEquals(1, actor.logs().size());
            Map<String, Object> row = actor.logs().get(0);
            assertEquals(Log.ERROR, row.get("level"));
            assertTrue(row.get("content").toString().contains("module missing"));
            assertEquals(row.get("content"), HostConsoleSink.snapshot(20, "script:" + token).get(0).line);
        } finally {
            tasks.remove(token);
            actors.remove(token);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> registry(String name) throws Exception {
        Field field = PocScriptHost.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<String, Object>) field.get(null);
    }

    @Test public void ignoreIntentionalStopsAndInterruptedReceipts() {
        ScriptFailureLog log = new ScriptFailureLog();
        assertNull(log.missing("x", false, true, "binder closed", null));
        assertNull(log.missing("x", true, false, "脚本已停止", null));
        assertNull(log.missing("x", true, false, "stop",
                "com.stardust.autojs.runtime.exception.ScriptInterruptedException", null));
        assertNotNull(log.missing("x", true, false, "interrupted invalid input", null));
    }
}
