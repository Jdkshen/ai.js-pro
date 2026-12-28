package com.jdkshen.aijspro.flutterpoc.nativeproc;

import android.util.Log;

import com.jdkshen.aijspro.flutterpoc.scriptproc.HostConsoleSink;
import com.stardust.autojs.engine.ScriptEngine;
import com.stardust.autojs.execution.RunnableScriptExecution;

import org.junit.After;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.*;

public class NativeFailureLogTest {
    private final String token = UUID.randomUUID().toString();

    @After public void cleanUp() throws Exception {
        tasks().keySet().removeIf(key -> key.startsWith(token));
    }

    @Test public void startupErrorBeforeConsoleAttachmentIsVisibleOnce() throws Exception {
        register(token, "starting");
        PocNativeRunner.onError(token, "项目暂存失败");
        PocNativeRunner.onError(token, "项目暂存失败");
        assertFalse(tasks().containsKey(token));
        List<HostConsoleSink.Entry> lines = lines(token);
        assertEquals(1, lines.size());
        assertEquals(Log.ERROR, lines.get(0).level);
        assertEquals("native-main", lines.get(0).name);
        assertTrue(lines.get(0).line.contains("脚本启动失败"));
        assertTrue(lines.get(0).line.contains("项目暂存失败"));
    }

    @Test public void consoleBatchAndSameTerminalErrorKeepOneTrace() throws Exception {
        register(token, "running");
        console(token, "batch", new String[]{"boot", "Cannot find module foo\n    at main.js:3"},
                new int[]{Log.INFO, Log.ERROR});
        PocNativeRunner.onError(token, "Cannot find module foo");
        List<HostConsoleSink.Entry> lines = lines(token);
        assertEquals(3, lines.size());
        assertEquals(Log.INFO, lines.get(0).level);
        assertEquals("Cannot find module foo", lines.get(1).line);
        assertTrue(lines.get(2).line.contains("main.js:3"));
    }

    @Test public void legacyBatchDoesNotHideAnotherFailure() throws Exception {
        register(token, "running");
        console(token, "earlier error", null, null);
        PocNativeRunner.onError(token, "SyntaxError");
        List<HostConsoleSink.Entry> lines = lines(token);
        assertEquals(2, lines.size());
        assertTrue(lines.get(1).line.contains("脚本运行失败"));
        assertTrue(lines.get(1).line.contains("SyntaxError"));
    }

    @Test public void stopAndOrphanedReceiptsDoNotProduceErrors() throws Exception {
        PocNativeRunner.onError(token, "unknown");
        register(token, "stopping");
        PocNativeRunner.onError(token, "shutdown");
        register(token, "running");
        PocNativeRunner.onError(token, "脚本已停止");
        assertTrue(lines(token).isEmpty());
    }

    @Test public void asynchronousDisconnectOmitsSynchronousCallerAndStoppedTask() throws Exception {
        List<Object> lost = Arrays.asList(register(token, "starting"),
                register(token + "-queued", "starting"), register(token + "-live", "running"),
                register(token + "-stop", "stopping"));
        Method report = PocNativeRunner.class.getDeclaredMethod("reportLostRuns",
                List.class, String.class, String.class);
        report.setAccessible(true);
        report.invoke(null, lost, token, "隔离脚本进程连接超时");
        assertTrue(lines(token).isEmpty());
        assertTrue(lines(token + "-stop").isEmpty());
        assertTrue(lines(token + "-queued").get(0).line.contains("启动失败"));
        assertTrue(lines(token + "-live").get(0).line.contains("运行失败"));
    }

    @Test public void terminalReceiptWaitsForGlobalListenerAndRunCleanup() throws Exception {
        List<String> order = new ArrayList<>();
        RunnableScriptExecution execution = new RunnableScriptExecution(null, null) {
            @Override public Object execute() {
                throw new IllegalStateException("startup failed");
            }
            @Override protected void onException(ScriptEngine engine, Throwable error) {
                NativeScriptService.afterExecution(this, null, () -> order.add("flush and finish"));
                order.add("global error");
            }
        };
        Thread worker = new Thread(execution);
        worker.start();
        worker.join(5000);
        assertFalse(worker.isAlive());
        assertEquals(Arrays.asList("global error", "flush and finish"), order);
    }

    private static List<HostConsoleSink.Entry> lines(String id) {
        return HostConsoleSink.snapshot(20, PocNativeRunner.TOKEN_PREFIX + id);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> tasks() throws Exception {
        Field field = PocNativeRunner.class.getDeclaredField("TASKS");
        field.setAccessible(true);
        return (Map<String, Object>) field.get(null);
    }

    private static Object register(String id, String state) throws Exception {
        Class<?> type = Class.forName(PocNativeRunner.class.getName() + "$Task");
        Constructor<?> constructor = type.getDeclaredConstructor(String.class, String.class, String.class);
        constructor.setAccessible(true);
        Object task = constructor.newInstance(id, "native-main", "/main.js");
        Field field = type.getDeclaredField("state");
        field.setAccessible(true);
        field.set(task, state);
        tasks().put(id, task);
        return task;
    }

    private static void console(String id, String line, String[] texts, int[] levels) throws Exception {
        Method method = PocNativeRunner.class.getDeclaredMethod("onConsole", String.class, String.class,
                int.class, String[].class, int[].class, long[].class);
        method.setAccessible(true);
        method.invoke(null, id, line, Log.ERROR, texts, levels, null);
    }
}
