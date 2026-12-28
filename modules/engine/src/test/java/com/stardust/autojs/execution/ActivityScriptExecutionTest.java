package com.stardust.autojs.execution;

import com.stardust.autojs.runtime.exception.ScriptInterruptedException;
import com.stardust.autojs.engine.ScriptEngine;
import com.stardust.autojs.script.ScriptSource;
import org.junit.Test;
import static org.junit.Assert.*;

public class ActivityScriptExecutionTest {
    private int callbacks;
    private Object result;
    private Throwable error;
    private final ScriptExecutionListener listener = new ScriptExecutionListener() {
        public void onStart(ScriptExecution execution) {}
        public void onSuccess(ScriptExecution execution, Object value) {
            callbacks++;
            result = value;
        }
        public void onException(ScriptExecution execution, Throwable failure) {
            callbacks++;
            error = failure;
        }
    };

    private ScriptExecuteActivity.ActivityScriptExecution job() {
        return new ScriptExecuteActivity.ActivityScriptExecution(null,
                new ScriptExecutionTask(null, listener, null), null);
    }

    private ScriptExecuteActivity.ActivityScriptExecution stoppingJob() throws Exception {
        ScriptExecuteActivity.ActivityScriptExecution job = job();
        ScriptEngine.AbstractScriptEngine<ScriptSource> engine =
                new ScriptEngine.AbstractScriptEngine<ScriptSource>() {
                    public void put(String name, Object value) {}
                    public Object execute(ScriptSource source) { return null; }
                    public void init() {}
                    public void forceStop() { executionLifecycle().requestStop(); }
                };
        java.lang.reflect.Field f = job.getClass().getDeclaredField("mScriptEngine");
        f.setAccessible(true);
        f.set(job, engine);
        engine.forceStop();
        return job;
    }

    @Test public void synchronousFinishAfterExitReportsInterruptionOnce() throws Exception {
        ScriptExecuteActivity.ActivityScriptExecution job = stoppingJob();
        job.reportResult("timer id", null);
        job.reportDestroyed();
        assertTrue(error instanceof ScriptInterruptedException);
        assertSame(error, job.runLogFailure(null));
        assertNull(result);
        assertEquals(1, callbacks);
    }

    @Test public void callbackFailureTakesPriorityOverStopRequest() throws Exception {
        Throwable failure = new IllegalStateException("callback");
        stoppingJob().reportResult(null, failure);
        assertSame(failure, error);
    }

    @Test public void destroyedWithoutFinishReportsInterruptionOnce() {
        ScriptExecuteActivity.ActivityScriptExecution job = job();
        job.reportDestroyed();
        job.reportDestroyed();
        job.reportResult("late", null);
        assertEquals(1, callbacks);
        assertTrue(error instanceof ScriptInterruptedException);
        assertNull(result);
    }

    @Test public void cancellationWithoutActivityDoesNotNeedAnEngine() {
        ScriptExecuteActivity.ActivityScriptExecution job = job();
        job.stopBeforeAttach();
        job.stopBeforeAttach();
        job.reportDestroyed();
        assertEquals(1, callbacks);
        assertTrue(error instanceof ScriptInterruptedException);
    }

    @Test public void completedWindowRetainsItsSuccessDuringDestruction() {
        ScriptExecuteActivity.ActivityScriptExecution job = job();
        job.reportResult("ready", null);
        job.stopBeforeAttach();
        job.reportDestroyed();
        assertEquals(1, callbacks);
        assertEquals("ready", result);
        assertNull(error);
        assertNull(job.runLogFailure(null));
    }

    @Test public void uiInflationFailureReachesLogEvenWithoutEngineUncaughtException() {
        ScriptExecuteActivity.ActivityScriptExecution job = job();
        Throwable inflation = new IllegalArgumentException("inflate", new ClassNotFoundException("badTag"));
        job.reportResult(null, inflation);
        job.reportDestroyed();
        assertSame(inflation, job.runLogFailure(null));
        assertSame(inflation, job.runLogFailure(new ScriptInterruptedException()));
        assertEquals(1, callbacks);
    }

    @Test public void syntheticDestroyDoesNotMaskEngineFailureInLog() {
        ScriptExecuteActivity.ActivityScriptExecution job = job();
        job.reportDestroyed();
        Throwable uncaught = new IllegalStateException("engine failure");
        assertSame(uncaught, job.runLogFailure(uncaught));
    }

    @Test public void lateCloseDoesNotOverwriteOriginalException() {
        ScriptExecuteActivity.ActivityScriptExecution job = job();
        Throwable failure = new IllegalArgumentException("test");
        job.reportResult(null, failure);
        job.reportResult(null, null);
        job.reportDestroyed();
        assertSame(failure, error);
        assertEquals(1, callbacks);
    }
}
