package com.stardust.autojs.runtime.api;

import com.stardust.autojs.execution.ScriptUiDisplay;
import com.stardust.autojs.script.CompiledJavaScriptSource;
import com.stardust.autojs.script.JavaScriptSource;
import com.stardust.autojs.script.QuickJsBytecodeSource;
import com.stardust.autojs.script.StringScriptSource;
import java.io.File;
import java.util.UUID;
import org.junit.Test;

import static org.junit.Assert.*;

public class LocalFloatingControllerTest {
    @Test public void bytecodeOverridesLauncherAndSuffix() {
        File target = new File("entry.node.js");
        JavaScriptSource q = new QuickJsBytecodeSource("main", new byte[0]);
        LocalFloatingController.selectEngine(q, target, null, "rhino");
        assertEquals(JavaScriptSource.ENGINE_QUICKJS, q.getEngineName());
        JavaScriptSource r = new CompiledJavaScriptSource("main", "Entry", new byte[0]);
        LocalFloatingController.selectEngine(r, target, null, "quickjs");
        assertEquals(JavaScriptSource.ENGINE_RHINO, r.getEngineName());
    }

    @Test public void directivesOverrideSuffixAndPlainScriptInheritsParent() {
        JavaScriptSource explicit = new StringScriptSource("\"quickjs\";\n1");
        LocalFloatingController.selectEngine(explicit, new File("start.node.js"), null, "rhino");
        assertEquals(JavaScriptSource.ENGINE_QUICKJS, explicit.getEngineName());
        JavaScriptSource suffix = new StringScriptSource("1");
        LocalFloatingController.selectEngine(suffix, new File("worker.NODE.JS"), null, "rhino");
        assertEquals(JavaScriptSource.ENGINE_NODE24, suffix.getEngineName());
        JavaScriptSource plain = new StringScriptSource("1");
        LocalFloatingController.selectEngine(plain, new File("worker.js"), null, "quickjs");
        assertEquals(JavaScriptSource.ENGINE_QUICKJS, plain.getEngineName());
    }

    private static void assertRejected(Runnable command) {
        try {
            command.run();
            fail("Expected display ownership check to reject the call");
        } catch (IllegalStateException expected) {
            // JUnit 4.12 has no assertThrows.
        }
    }

    private static ScriptUiDisplay screen(int id) {
        return new ScriptUiDisplay(id, UUID.randomUUID().toString());
    }

    @Test public void standaloneUsesApplicationWindow() {
        assertNull(LocalFloatingController.ownerDisplay(null, null, null));
    }

    @Test public void runtimeOrNodeOwnerKeepsOwnDisplayAndAttachId() {
        ScriptUiDisplay owner = screen(30);
        assertSame(owner, LocalFloatingController.ownerDisplay(owner, null, null));
        assertSame(owner, LocalFloatingController.ownerDisplay(owner, owner, owner.forChild()));
        assertSame(owner, LocalFloatingController.ownerDisplay(null, owner, owner.forChild()));
    }

    @Test public void unownedDisplayCannotFallbackToMain() {
        assertRejected(() -> LocalFloatingController.ownerDisplay(null, null, screen(30)));
    }

    @Test public void mismatchedScreenOrAuthorizationIsRejected() {
        ScriptUiDisplay owner = screen(30);
        ScriptUiDisplay wrongScreen = ScriptUiDisplay.forDisplay(31, owner.getAuthRunId());
        assertRejected(() -> LocalFloatingController.ownerDisplay(owner, owner, wrongScreen));
        assertRejected(() -> LocalFloatingController.ownerDisplay(owner, owner, screen(30)));
        assertRejected(() -> LocalFloatingController.ownerDisplay(owner, screen(30), null));
    }
}
