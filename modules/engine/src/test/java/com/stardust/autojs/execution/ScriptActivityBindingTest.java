package com.stardust.autojs.execution;

import android.app.Activity;

import com.stardust.autojs.engine.JavaScriptEngine;
import com.stardust.autojs.engine.QuickJsJavaScriptEngine;
import com.stardust.autojs.script.JavaScriptSource;

import org.junit.Test;

import static org.junit.Assert.*;

public class ScriptActivityBindingTest {
    @Test public void onlyRunningEnginesWithNoTerminalResultCanReceiveQueuedInput() {
        QuickJsJavaScriptEngine engine = new QuickJsJavaScriptEngine();
        assertFalse(ScriptActivityBinding.canDispatch(null, false));
        assertFalse(ScriptActivityBinding.canDispatch(engine, false));
        engine.executionLifecycle().running();
        assertTrue(ScriptActivityBinding.canDispatch(engine, false));
        assertFalse(ScriptActivityBinding.canDispatch(engine, true));
        engine.executionLifecycle().requestStop();
        assertFalse(ScriptActivityBinding.canDispatch(engine, false));
        engine.executionLifecycle().cancelling();
        assertFalse(ScriptActivityBinding.canDispatch(engine, false));
        engine.executionLifecycle().releasingResources();
        assertFalse(ScriptActivityBinding.canDispatch(engine, false));
        engine.executionLifecycle().released();
        assertFalse(ScriptActivityBinding.canDispatch(engine, false));
    }

    @Test public void quickJsNeverWritesNativeGlobalsAndDropsBridgeAfterDestroy() {
        StringBuilder calls = new StringBuilder();
        QuickJsJavaScriptEngine engine = new QuickJsJavaScriptEngine() {
            @Override public void put(String key, Object value) { fail("cross-thread global write"); }
            @Override public void setHostActivity(Activity host) { calls.append("bridge "); }
            @Override public void destroy() { calls.append("destroy "); }
        };
        ScriptActivityBinding.attach(engine, null);
        engine.setTag("activity", "prior");
        ScriptActivityBinding.release(engine);
        assertNull(engine.getTag("activity"));
        assertEquals("bridge destroy bridge ", calls.toString());
    }

    @Test public void failingGlobalCleanupCannotPreventDestroyOrTagRelease() {
        StringBuilder calls = new StringBuilder();
        JavaScriptEngine engine = new JavaScriptEngine() {
            @Override public void put(String key, Object value) { throw new IllegalStateException("closing"); }
            @Override public void destroy() { calls.append("destroy"); }
            @Override protected Object doExecution(JavaScriptSource script) { return null; }
            @Override public void init() {}
            @Override public void forceStop() {}
        };
        engine.setTag("activity", "prior");
        try {
            ScriptActivityBinding.release(engine);
            fail("detachment error must reach the caller's logging boundary");
        } catch (IllegalStateException expected) {
            assertEquals("closing", expected.getMessage());
        }
        assertNull(engine.getTag("activity"));
        assertEquals("destroy", calls.toString());
    }
}
