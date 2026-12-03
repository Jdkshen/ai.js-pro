package com.stardust.autojs.core.image.capture;

import android.app.Activity;
import android.content.Intent;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** The consent task is disposable; the caller's UI task and callback attempts are independent. */
public class ScreenCaptureRequestPolicyTest {
    @Test public void temporaryTaskNeverReusesExistingTaskOrAppearsInRecents() {
        int flags = ScreenCaptureIntents.requestActivityFlags();
        assertTrue((flags & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
        assertTrue((flags & Intent.FLAG_ACTIVITY_MULTIPLE_TASK) != 0);
        assertTrue((flags & Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS) != 0);
        assertEquals(0, flags & (Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_TASK_ON_HOME | Intent.FLAG_ACTIVITY_NO_HISTORY));
    }

    @Test public void finishingCannotRemoveAnExistingApplicationTask() {
        int flags = ScreenCaptureIntents.requestActivityFlags();
        assertTrue(ScreenCaptureIntents.shouldRemoveRequestTask(true, flags));
        assertFalse(ScreenCaptureIntents.shouldRemoveRequestTask(false, flags));
        assertFalse(ScreenCaptureIntents.shouldRemoveRequestTask(true, Intent.FLAG_ACTIVITY_NEW_TASK));
        assertFalse(ScreenCaptureIntents.shouldRemoveRequestTask(true, Intent.FLAG_ACTIVITY_MULTIPLE_TASK));
        assertFalse(ScreenCaptureIntents.shouldRemoveRequestTask(true, 0));
    }

    @Test public void approvedResultIsNotOverwrittenByActivityDestructionCancellation() {
        Requester requester = new Requester();
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger result = new AtomicInteger();
        requester.setOnActivityResultCallback((code, data) -> { calls.incrementAndGet(); result.set(code); });
        ScreenCaptureRequester.Callback pending = requester.pending();
        pending.onRequestResult(Activity.RESULT_OK, null);
        requester.cancel();
        assertEquals(1, calls.get());
        assertEquals(Activity.RESULT_OK, result.get());
    }

    @Test public void cancelledAttemptCannotCompleteTheNextRequest() {
        Requester requester = new Requester();
        AtomicInteger first = new AtomicInteger();
        AtomicReference<Integer> second = new AtomicReference<>();
        requester.setOnActivityResultCallback((code, data) -> first.incrementAndGet());
        ScreenCaptureRequester.Callback stale = requester.pending();
        requester.cancel();
        requester.setOnActivityResultCallback((code, data) -> second.set(code));
        stale.onRequestResult(Activity.RESULT_OK, null);
        assertNull(second.get());
        requester.cancel();
        assertEquals(1, first.get());
        assertEquals(Integer.valueOf(Activity.RESULT_CANCELED), second.get());
    }

    private static final class Requester extends ScreenCaptureRequester.AbstractScreenCaptureRequester {
        @Override public void request() { }
        ScreenCaptureRequester.Callback pending() { return callbackForRequest(); }
    }
}
