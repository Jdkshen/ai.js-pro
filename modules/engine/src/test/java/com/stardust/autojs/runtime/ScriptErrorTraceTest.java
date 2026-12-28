package com.stardust.autojs.runtime;

import com.stardust.autojs.runtime.exception.ScriptException;
import org.junit.Test;
import org.mozilla.javascript.EvaluatorException;

import static org.junit.Assert.*;

public class ScriptErrorTraceTest {
    @Test public void engineMessageAndStackOnlyAppearOnceAndCausesAreKept() {
        String message = "Error: probe\n    at main.js:27";
        ScriptException error = new ScriptException(message, new IllegalStateException("inner"));
        String trace = ScriptRuntime.getStackTrace(error, false);
        assertTrue(trace.contains(message));
        assertEquals(trace.indexOf(message), trace.lastIndexOf(message));
        assertTrue(trace.contains("Caused by: java.lang.IllegalStateException: inner"));
    }

    @Test public void rhinoSyntaxErrorIncludesItsLocationOnce() {
        EvaluatorException error = new EvaluatorException("missing )", "probe.js", 12);
        String trace = ScriptRuntime.getStackTrace(error, false);
        assertTrue(trace.contains("probe.js#12"));
        assertTrue(trace.contains("missing )"));
        assertEquals(trace.indexOf("missing )"), trace.lastIndexOf("missing )"));
    }
}
