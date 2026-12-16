package com.stardust.autojs.execution;

import com.stardust.autojs.runtime.exception.ScriptInterruptedException;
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
