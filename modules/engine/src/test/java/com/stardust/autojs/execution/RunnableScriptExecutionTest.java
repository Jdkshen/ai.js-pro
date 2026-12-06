package com.stardust.autojs.execution;

import com.stardust.autojs.engine.ScriptEngine;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

public class RunnableScriptExecutionTest {

    @Test
    public void completionRunsAfterTheExecutionReturns() throws Exception {
        List<String> order = new ArrayList<>();
        RunnableScriptExecution execution = new RunnableScriptExecution(null, null) {
            @Override
            public Object execute() {
                whenRunFinished(() -> order.add("complete"));
                order.add("execute");
                return null;
            }
        };

        runWorker(execution);
        execution.whenRunFinished(() -> order.add("late observer"));
        assertEquals(Arrays.asList("execute", "complete", "late observer"), order);
    }

    @Test
    public void completionRunsAfterStartupFailureIsReported() throws Exception {
        List<String> order = new ArrayList<>();
        RunnableScriptExecution execution = new RunnableScriptExecution(null, null) {
            @Override
            public Object execute() {
                throw new IllegalStateException("startup failed");
            }

            @Override
            protected void onException(ScriptEngine engine, Throwable error) {
                order.add(error.getMessage());
                whenRunFinished(() -> order.add("complete"));
                order.add("exception reported");
            }
        };

        runWorker(execution);
        assertEquals(Arrays.asList("startup failed", "exception reported", "complete"), order);
    }

    private static void runWorker(RunnableScriptExecution execution) throws InterruptedException {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(execution);
        worker.setUncaughtExceptionHandler((thread, error) -> failure.set(error));
        worker.start();
        worker.join(5000);
        assertFalse("Execution did not finish", worker.isAlive());
        assertNull(failure.get());
    }
}
