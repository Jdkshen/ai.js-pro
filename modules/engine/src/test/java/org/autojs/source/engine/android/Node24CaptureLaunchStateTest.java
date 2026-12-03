package org.autojs.source.engine.android;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** No Android, permission prompts or real-time sleeps. */
public class Node24CaptureLaunchStateTest {
    @Test public void relayAcknowledgementIsAClaimedActivityNotASentBroadcast() throws Exception {
        Node24CaptureLaunchState<Object> state = state(new AtomicLong());
        assertFalse(state.awaitRelay(0L));
        Object page = new Object();
        assertTrue(state.claim(page));
        assertTrue(state.awaitRelay(1_200L));
        assertTrue(state.owns(page));
        assertFalse(state.startFallback(() -> fail("acknowledged relay must not start another page")));
    }

    @Test public void absentRelayAllowsOnlyOneDirectFallback() throws Exception {
        Node24CaptureLaunchState<Object> state = state(new AtomicLong());
        AtomicInteger launches = new AtomicInteger();
        assertFalse(state.awaitRelay(0L));
        assertTrue(state.startFallback(launches::incrementAndGet));
        assertFalse(state.startFallback(launches::incrementAndGet));
        assertEquals(1, launches.get());
        assertTrue(state.claim(new Object()));
    }

    @Test public void relayWaitAndResultWaitShareTheSame55SecondDeadline() {
        AtomicLong clock = new AtomicLong(500L);
        Node24CaptureLaunchState<Object> state = new Node24CaptureLaunchState<>(55_500L, clock::get);
        assertEquals(1_200L, state.relayWaitMillis(1_200L));
        clock.addAndGet(1_200L);
        assertEquals(53_800L, state.remainingMillis());
        clock.set(55_000L);
        assertEquals(500L, state.relayWaitMillis(1_200L));
        clock.set(55_501L);
        assertEquals(0L, state.remainingMillis());
        assertFalse(state.startFallback(() -> fail("expired request must not launch")));
        assertFalse(state.claim(new Object()));
    }

    @Test public void aLateDuplicateCannotShowPermissionOrCancelTheOwner() {
        Node24CaptureLaunchState<Object> state = state(new AtomicLong());
        Object owner = new Object();
        Object duplicate = new Object();
        assertTrue(state.claim(owner));
        assertFalse(state.claim(duplicate));
        assertFalse(state.runIfOwned(duplicate, () -> fail("duplicate dialog")));
        assertFalse(state.completeIfOwned(duplicate));
        assertFalse(state.isCompleted());
        AtomicInteger dialogs = new AtomicInteger();
        assertTrue(state.runIfOwned(owner, dialogs::incrementAndGet));
        assertEquals(1, dialogs.get());
        assertTrue(state.completeIfOwned(owner));
        assertFalse(state.completeIfOwned(owner));
    }

    @Test public void cancelBeforeOnCreateRejectsBothLateRelayAndFallback() throws Exception {
        Node24CaptureLaunchState<Object> state = state(new AtomicLong());
        assertTrue(state.complete());
        assertFalse(state.awaitRelay(1_200L));
        assertFalse(state.claim(new Object()));
        assertFalse(state.startFallback(() -> fail("cancelled direct launch")));
        assertFalse(state.complete());
    }

    @Test public void cancelAfterClaimButBeforeSystemLaunchPreventsTheDialog() {
        Node24CaptureLaunchState<Object> state = state(new AtomicLong());
        Object owner = new Object();
        assertTrue(state.claim(owner));
        assertTrue(state.complete());
        assertFalse(state.runIfOwned(owner, () -> fail("cancelled permission dialog")));
    }

    @Test public void cancellationWakesAThreadWaitingForRelayStartup() throws Exception {
        Node24CaptureLaunchState<Object> state = state(new AtomicLong());
        CountDownLatch waiting = new CountDownLatch(1);
        CountDownLatch returned = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            waiting.countDown();
            try { assertFalse(state.awaitRelay(55_000L)); }
            catch (Throwable error) { failure.set(error); }
            finally { returned.countDown(); }
        });
        worker.setDaemon(true);
        worker.start();
        assertTrue(waiting.await(1L, TimeUnit.SECONDS));
        assertTrue(state.complete());
        assertTrue("cancellation must release startup wait", returned.await(1L, TimeUnit.SECONDS));
        assertNull(failure.get());
    }

    @Test public void simultaneousRelayAndFallbackPagesHaveExactlyOneOwner() throws Exception {
        Node24CaptureLaunchState<Object> state = state(new AtomicLong());
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        AtomicInteger owners = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        for (int i = 0; i < 2; i++) {
            Thread worker = new Thread(() -> {
                ready.countDown();
                try {
                    go.await();
                    if (state.claim(new Object())) owners.incrementAndGet();
                } catch (Throwable error) { failure.set(error); }
                finally { done.countDown(); }
            });
            worker.setDaemon(true);
            worker.start();
        }
        assertTrue(ready.await(1L, TimeUnit.SECONDS));
        go.countDown();
        assertTrue(done.await(1L, TimeUnit.SECONDS));
        assertNull(failure.get());
        assertEquals(1, owners.get());
    }

    @Test public void recreationTransfersOwnershipWithoutStartingAFallback() {
        Node24CaptureLaunchState<Object> state = state(new AtomicLong());
        Object oldPage = new Object();
        Object replacement = new Object();
        assertTrue(state.claim(oldPage));
        state.releaseForRecreation(new Object());
        assertFalse(state.claim(replacement));
        state.releaseForRecreation(oldPage);
        assertFalse(state.startFallback(() -> fail("recreation already acknowledged startup")));
        assertFalse("a fresh late relay cannot take over a recreating page", state.claim(new Object()));
        assertTrue(state.claim(replacement, true));
        assertFalse(state.completeIfOwned(oldPage));
        assertTrue(state.completeIfOwned(replacement));
    }

    @Test public void cancellationDuringFallbackClosesBeforeTheLatePageCanClaim() {
        Node24CaptureLaunchState<Object> state = state(new AtomicLong());
        assertTrue(state.startFallback(state::complete));
        assertFalse(state.claim(new Object()));
        assertTrue(state.isCompleted());
    }

    private static Node24CaptureLaunchState<Object> state(AtomicLong clock) {
        return new Node24CaptureLaunchState<>(clock.get() + 55_000L, clock::get);
    }
}
