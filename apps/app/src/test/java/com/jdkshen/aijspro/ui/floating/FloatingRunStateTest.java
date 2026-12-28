package com.jdkshen.aijspro.ui.floating;

import org.junit.Test;
import static org.junit.Assert.*;

public class FloatingRunStateTest {
    @Test public void aHostedRequestDoesNotPretendToStartARegularTaskOrLockFailedLaunches() {
        FloatingRunState state = new FloatingRunState();
        assertTrue(state.beginHosted(0));
        assertFalse(state.stopAction());
        assertFalse(state.beginHosted(499));
        assertFalse(state.beginStart(499));
        state.update(false, 500);
        assertTrue(state.beginStart(500));
        assertFalse(state.beginHosted(1600)); // Ordinary launch has not returned.
    }

    @Test public void hostedLaunchDoesNotLoseOtherRunningTasksOrBypassAStop() {
        FloatingRunState state = new FloatingRunState();
        state.update(true, 0);
        assertTrue(state.beginHosted(0));
        assertTrue(state.stopAction());
        assertFalse(state.beginStop(499));
        assertTrue(state.beginStop(500));
        assertFalse(state.beginHosted(1001));
        state.update(false, 1002);
        assertTrue(state.beginHosted(1002));
        state.update(true, 1250);
        assertTrue(state.stopAction());
        state.update(false, 1300);
        assertFalse(state.stopAction());
    }

    @Test public void startIsSingleFlightUntilConfirmedAndThenBecomesStop() {
        FloatingRunState state = new FloatingRunState();
        assertTrue(state.beginStart(0));
        assertTrue(state.stopAction());
        assertFalse(state.beginStart(1));
        state.update(true, 100);
        assertFalse(state.beginStop(499));
        assertTrue(state.beginStop(500));
        assertFalse(state.beginStop(501));
    }

    @Test public void naturalCompletionAndOtherProcessTasksUseTheSameSnapshotTruth() {
        FloatingRunState state = new FloatingRunState();
        state.update(true, 0); // A Node/:script task started outside this menu.
        assertTrue(state.stopAction());
        state.update(false, 1);
        assertFalse(state.stopAction());
        assertTrue(state.enabled(1));
    }

    @Test public void failedAndCompletedLaunchReturnsRestoreTheLaunchAction() {
        FloatingRunState state = new FloatingRunState();
        assertTrue(state.beginStart(0));
        state.startFailed();
        assertFalse(state.stopAction());
        assertFalse(state.beginStart(100));
        assertTrue(state.beginStart(500));
        state.update(false, 1_000_000L);
        assertTrue(state.stopAction());
        assertFalse(state.beginStart(1_000_000L));
        state.launchReturned(false);
        assertFalse(state.stopAction());
        assertTrue(state.enabled(1_000_000L));
    }

    @Test public void redPendingLaunchCanBeCancelledAfterDebounce() {
        FloatingRunState state = new FloatingRunState();
        assertTrue(state.beginStart(0));
        state.update(false, 499);
        assertFalse(state.beginStop(499));
        assertTrue(state.beginStop(500));
        assertFalse(state.beginStop(501));
        state.update(false, 510);
        assertFalse(state.stopAction());
    }

    @Test public void registeredColdStartAndPermissionWaitNeverTimeOutToAnotherLaunch() {
        FloatingRunState state = new FloatingRunState();
        assertTrue(state.beginStart(0));
        state.launchReturned(true); // Queued token exists before remote engine/auth is ready.
        state.update(true, 600_000L);
        assertTrue(state.stopAction());
        assertFalse(state.beginStart(600_000L));
        assertTrue(state.beginStop(600_000L));
    }

    @Test public void stopWaitsForRealCompletionAndAllowsRetryIfTasksRemain() {
        FloatingRunState state = new FloatingRunState();
        state.update(true, 0);
        assertTrue(state.beginStop(0));
        state.update(true, 1000);
        assertFalse(state.enabled(1000));
        state.update(true, 2000);
        assertTrue(state.stopAction());
        assertTrue(state.enabled(2000));
        assertTrue(state.beginStop(2000));
        state.update(false, 2010);
        assertFalse(state.stopAction());
        assertFalse(state.beginStart(2499));
        assertTrue(state.beginStart(2500));
    }

    @Test public void refreshRespectsDebounceEvenWhenAnUnrelatedTickRunsEarly() {
        FloatingRunState state = new FloatingRunState();
        assertTrue(state.beginStart(600));
        state.launchReturned(true);
        assertEquals(500L, state.nextRefreshDelay(600));
        state.update(true, 1000);
        assertEquals(100L, state.nextRefreshDelay(1000));
        assertTrue(state.enabled(1100));
        assertEquals(1000L, state.nextRefreshDelay(1100));
        assertTrue(state.beginStop(1100));
        assertEquals(500L, state.nextRefreshDelay(1100));
        state.update(true, 1600);
        assertEquals(1000L, state.nextRefreshDelay(1600));
        state.update(true, 2600);
        assertEquals(500L, state.nextRefreshDelay(2600));
        state.update(true, 3100);
        assertTrue(state.enabled(3100));
    }
}
