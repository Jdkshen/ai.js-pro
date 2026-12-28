package com.stardust.autojs.core.accessibility;

import android.content.Context;
import com.stardust.autojs.core.activity.ActivityInfoProvider;
import com.stardust.autojs.runtime.accessibility.AccessibilityConfig;
import com.stardust.autojs.runtime.api.remote.RemoteUiSelector;
import com.stardust.autojs.runtime.exception.ScriptException;
import com.stardust.autojs.runtime.exception.ScriptInterruptedException;
import com.stardust.view.accessibility.AccessibilityNotificationObserver;
import com.stardust.view.accessibility.AccessibilityService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class ScriptAccessibilityDemandTest {
    private final AccessibilityRequest.Session session = new AccessibilityRequest.Session();
    private final AccessibilityBridge bridge = new AccessibilityBridge(null, new AccessibilityConfig(), null) {
        @Override public AccessibilityService getService() { return null; }
        @Override public ActivityInfoProvider getInfoProvider() { return null; }
        @Override public AccessibilityNotificationObserver getNotificationObserver() { return null; }
        @Override public void ensureServiceEnabled() { requestAccessibilityIfNeeded(); }
        @Override public void waitForServiceEnabled() { requestAccessibilityIfNeeded(); }
    };
    private boolean main, connected;
    private String source, requested;

    @Before public void install() {
        bridge.bindAccessibilityRequest(session, () -> source);
        AccessibilityRequest.install(new AccessibilityRequest.Host() {
            @Override public boolean ready(Context context) { return connected; }
            @Override public boolean onMainThread() { return main; }
            @Override public void request(Context context, String label, long deadline, AccessibilityRequest.Session caller) {
                assertSame(session, caller);
                assertTrue(deadline > 0 && deadline <= 60000);
                assertNull(requested);
                requested = label;
                connected = true;
            }
        });
    }

    @After public void uninstall() { AccessibilityRequest.install(null); }

    @Test public void serviceStatusDoesNotAskAndQueryUsesCurrentSourceName() {
        assertNull(bridge.getService());
        assertNull(requested);
        source = "对比界面.js";
        assertNull(bridge.getRootInCurrentWindow());
        assertEquals(source, requested);
        bridge.waitForServiceEnabled();
        bridge.windowRoots();
    }

    @Test public void connectedAndUnboundRuntimesDoNotRequest() {
        connected = true;
        assertTrue(bridge.requestAccessibilityIfNeeded());
        connected = false;
        AccessibilityRequest.install(null);
        assertFalse(bridge.requestAccessibilityIfNeeded());
        assertNull(requested);
    }

    @Test public void displayScriptCannotRequestOnMainDisplay() {
        bridge.setScriptDisplayId(23);
        assertTrue(bridge.windowRoots().isEmpty());
        try { bridge.ensureServiceEnabled(); fail(); }
        catch (ScriptException expected) { assertTrue(expected.getMessage().contains("虚拟屏")); }
        assertNull(requested);
    }

    @Test public void mainThreadAndCancelledScriptsNeverPrompt() {
        main = true;
        try { bridge.waitForServiceEnabled(); fail(); }
        catch (ScriptException expected) { assertTrue(expected.getMessage().contains("界面线程")); }
        main = false;
        session.cancel();
        try { bridge.ensureServiceEnabled(); fail(); }
        catch (ScriptInterruptedException expected) { assertNull(requested); }
    }

    @Test public void remoteFiltersAreLazyAndRejectedPagesCanBeRetried() {
        AtomicInteger count = new AtomicInteger();
        RemoteUiSelector selector = new RemoteUiSelector(0, () -> {
            count.incrementAndGet();
            throw new ScriptException("拒绝");
        }).text("测试");
        RemoteUiSelector.Query query = selector.query(20);
        assertEquals(0, count.get());
        Runnable[] reads = {query::next, query::next, selector::find, selector::windowRoots};
        for (Runnable read : reads) {
            try { read.run(); fail(); }
            catch (ScriptException expected) { assertEquals("拒绝", expected.getMessage()); }
        }
        assertEquals(4, count.get());
    }
}
