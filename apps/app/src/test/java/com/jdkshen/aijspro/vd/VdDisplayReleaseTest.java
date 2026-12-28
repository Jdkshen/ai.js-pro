package com.jdkshen.aijspro.vd;

import android.content.ContextWrapper;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

/** Run the real slot transitions without creating a display or launching a Shell process. */
public class VdDisplayReleaseTest {
    private final VdVirtualDisplayService root = new VdVirtualDisplayService(null, new Bundle());
    private final VdSize original = VdSize.resolve(720, 1280, 320, -1, -1, -1);
    private final VdSize resized = VdSize.resolve(1080, 2400, 480, -1, -1, -1);

    private class Display extends VdVirtualDisplayService.DisplayLease {
        final int id;
        boolean fail, remain;
        int calls;

        Display(int id) { this(id, 0); }

        Display(int id, int request) {
            root.super(request);
            this.id = id;
        }

        @Override int id() { return id; }
        @Override boolean valid() { return remain; }
        @Override float refreshRate() { return 29.97f; }
        @Override void release() {
            calls++;
            if (fail) throw new IllegalStateException("release rejected");
        }
    }

    private JSONObject status() throws Exception {
        return new JSONObject(root.status());
    }

    @Test public void gameProfileSurvivesReuseAndClearsWithItsOwnLease() throws Exception {
        Display current = new Display(42, 30);
        assertNull(root.replaceDisplayLocked(current, original));
        assertEquals("OK 42", root.startSized(0, 0, 0, false));
        assertEquals("ERR VD_INVALID_REFRESH_RATE", root.startWithRefreshRate(0, 0, 0, 120));
        assertEquals(30, status().getInt("requestedRefreshRate"));
        assertEquals(30, status().getInt("previewTargetFps"));
        assertEquals(29.97, status().getDouble("refreshRate"), 0.001);
        assertEquals(0, current.calls);
        assertEquals("OK", root.stopOnDisplay(42));
        assertEquals(0, status().getInt("requestedRefreshRate"));
        assertEquals(0, status().getInt("previewTargetFps"));
        assertEquals(-1, status().getInt("refreshRate"));
    }

    @Test public void releaseFailureKeepsTheSlotAddressableForRetry() throws Exception {
        Display active = new Display(20);
        assertNull(root.replaceDisplayLocked(active, original));
        active.fail = true;
        assertTrue(root.stopOnDisplay(20).startsWith("ERR VD_DISPLAY_RELEASE_FAILED displayId=20"));
        assertEquals(20, status().getInt("displayId"));
        assertTrue(status().getBoolean("ok"));
        assertTrue(status().has("servicePid"));
        active.fail = false;
        assertEquals("OK", root.stopOnDisplay(20));
        assertEquals(-1, status().getInt("displayId"));
        assertEquals(2, active.calls);
    }

    @Test public void failedResizeDiscardsOnlyTheStagedDisplay() throws Exception {
        Display active = new Display(27);
        Display staged = new Display(28);
        assertNull(root.replaceDisplayLocked(active, original));
        active.fail = true;
        assertTrue(root.replaceDisplayLocked(staged, resized).startsWith("ERR VD_DISPLAY_RELEASE_FAILED"));
        assertEquals(1, staged.calls);
        staged.onStopped();
        assertEquals(720, status().getInt("width"));
        assertEquals(27, status().getInt("displayId"));
        assertEquals("OK 27", root.start());
    }

    @Test public void rollbackFailureIsTrackedUntilBothReleasesSucceed() throws Exception {
        Display active = new Display(27);
        Display staged = new Display(28);
        assertNull(root.replaceDisplayLocked(active, original));
        active.fail = staged.fail = true;
        assertTrue(root.replaceDisplayLocked(staged, resized).contains("rollback=ERR"));
        assertEquals(28, status().getInt("pendingReleaseId"));
        assertEquals(27, status().getInt("displayId"));
        active.fail = staged.fail = false;
        assertEquals("OK", root.stopOnDisplay(27));
        assertEquals(2, active.calls);
        assertEquals(2, staged.calls);
        assertFalse(status().has("pendingReleaseId"));
    }

    @Test public void slotAndDisplayIdReuseDoNotMakeOldCallbacksCurrent() throws Exception {
        Display first = new Display(35);
        Display next = new Display(35);
        assertNull(root.replaceDisplayLocked(first, original));
        assertNull(root.replaceDisplayLocked(next, resized));
        first.onStopped();
        assertEquals("ERR VD_DISPLAY_CHANGED", root.stopHttp(null, first));
        assertEquals(1080, status().getInt("width"));
        assertEquals(35, status().getInt("displayId"));
        next.onStopped();
        assertFalse(status().getBoolean("ok"));
        assertEquals(-1, status().getInt("width"));
        assertEquals("OK", root.stop());
        assertEquals(0, next.calls);
    }

    @Test public void httpRequiresBothSuccessfulReleaseAndDisplayRemoval() {
        Display active = new Display(39);
        assertNull(root.replaceDisplayLocked(active, original));
        active.fail = true;
        assertTrue(root.stopHttp(null, active).startsWith("ERR VD_DISPLAY_RELEASE_FAILED"));
        active.fail = false;
        active.remain = true;
        assertTrue(root.stopHttp(null, active).startsWith("ERR VD_DISPLAY_RELEASE_UNCONFIRMED"));
        Display fresh = new Display(40);
        assertNull(root.replaceDisplayLocked(fresh, resized));
        assertEquals("OK", root.stopHttp(null, fresh));
    }

    private static class Owner extends Binder {
        boolean alive = true;
        IBinder.DeathRecipient death;
        @Override public boolean isBinderAlive() { return alive; }
        @Override public void linkToDeath(DeathRecipient recipient, int flags) {
            assertNull(death);
            death = recipient;
        }
        @Override public boolean unlinkToDeath(DeathRecipient recipient, int flags) {
            assertSame(death, recipient);
            death = null;
            return true;
        }
    }

    @Test public void onlyCurrentRootOwnerCanTriggerDedicatedServiceShutdown() {
        // Mockable android.jar returns uid 0. Intercept the final shutdown so
        // this unit test never exercises the dedicated process's System.exit.
        int[] exits = {0};
        VdVirtualDisplayService external = new VdVirtualDisplayService(new ContextWrapper(null), new Bundle()) {
            @Override public synchronized void destroy() { exits[0]++; }
        };
        Owner first = new Owner();
        Owner next = new Owner();
        assertFalse(root.attachHost(first));
        assertFalse(((VdVirtualDisplayService) external.screen(2)).attachHost(first));
        assertTrue(external.attachHost(first));
        assertTrue(external.attachHost(first));
        assertFalse(external.attachHost(next));
        IBinder.DeathRecipient stale = first.death;
        first.alive = false;
        assertTrue(external.attachHost(next));
        assertNull(first.death);
        stale.binderDied();
        assertEquals(0, exits[0]);
        next.death.binderDied();
        assertEquals(1, exits[0]);
    }
}
