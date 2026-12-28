package com.stardust.autojs.core.accessibility;

import android.content.Context;

import com.stardust.autojs.runtime.exception.ScriptException;
import com.stardust.autojs.runtime.exception.ScriptInterruptedException;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** Per-execution consent, with no Android services, shell or permission changes. */
public class AccessibilityRequestTest {
    private final AccessibilityRequest.Session session = new AccessibilityRequest.Session();
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private final AtomicInteger prompts = new AtomicInteger();
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch answer = new CountDownLatch(1);
    private final CountDownLatch secondCaller = new CountDownLatch(1);
    private volatile boolean connected;
    private boolean mainThread;
    private String failure;
    private boolean connectOnApproval = true;

    @Before public void installHost() {
        AccessibilityRequest.install(new AccessibilityRequest.Host() {
            @Override public boolean ready(Context context) {
                if (entered.getCount() == 0) secondCaller.countDown();
                return connected;
            }

            @Override public boolean onMainThread() { return mainThread; }

            @Override public void request(Context context, String label, long timeout,
                                          AccessibilityRequest.Session owner) {
                assertEquals("test-script", label);
                assertTrue(timeout > 0 && timeout <= 60_000L);
                prompts.incrementAndGet();
                entered.countDown();
                try {
                    assertTrue("test host did not receive an answer", answer.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new ScriptInterruptedException(e);
                }
                if (failure != null) throw new ScriptException(failure);
                connected = connectOnApproval;
            }
        });
    }

    @After public void reset() throws InterruptedException {
        session.cancel();
        answer.countDown();
        workers.shutdownNow();
        AccessibilityRequest.install(null);
        assertTrue(workers.awaitTermination(2, TimeUnit.SECONDS));
    }

    private boolean request(long timeout) {
        return session.requestIfNeeded(null, "test-script", timeout);
    }

    private void assertFailure(String message, long timeout) {
        try {
            request(timeout);
            fail("request should have failed");
        } catch (ScriptException expected) {
            assertFalse(expected instanceof ScriptInterruptedException);
            assertTrue(String.valueOf(expected.getMessage()), expected.getMessage().contains(message));
        }
    }

    private Future<Boolean> beginRequest() throws Exception {
        Future<Boolean> first = workers.submit(() -> request(10_000));
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        return first;
    }

    private Future<Boolean> joinRequest() throws Exception {
        Future<Boolean> second = workers.submit(() -> request(10_000));
        assertTrue(secondCaller.await(2, TimeUnit.SECONDS));
        assertFalse("caller must not continue without consent", second.isDone());
        return second;
    }

    private void assertCancelled(Future<Boolean> result) throws Exception {
        try {
            result.get(2, TimeUnit.SECONDS);
            fail("cancelled request must not succeed");
        } catch (ExecutionException e) {
            assertTrue(e.getCause() instanceof ScriptInterruptedException);
        }
    }

    @Test public void noHostReturnsFalseForStandaloneRuntime() {
        AccessibilityRequest.install(null);
        assertFalse(request(1000));
        assertEquals(0, prompts.get());
    }

    @Test public void mainThreadNeverWaitsForConsent() {
        mainThread = true;
        assertFailure("界面线程", 60_000);
        connected = true;
        assertTrue(request(60_000));
        assertEquals(0, prompts.get());
    }

    @Test public void concurrentCallsShareOneSuccessfulRequest() throws Exception {
        Future<Boolean> first = beginRequest();
        Future<Boolean> second = joinRequest();
        answer.countDown();
        assertTrue(first.get(2, TimeUnit.SECONDS));
        assertTrue(second.get(2, TimeUnit.SECONDS));
        assertEquals(1, prompts.get());
    }

    @Test public void refusalDoesNotRepromptButManualEnablementIsHonored() {
        failure = "用户拒绝";
        answer.countDown();
        assertFailure(failure, 1000);
        assertFailure(failure, 1000);
        connected = true;
        assertTrue(request(1000));
        assertEquals(1, prompts.get());
        connected = false;
        failure = null;
        assertTrue(new AccessibilityRequest.Session().requestIfNeeded(null, "test-script", 1000));
        assertEquals(2, prompts.get());
    }

    @Test public void approvalWithoutConnectionIsNotSuccess() {
        connectOnApproval = false;
        answer.countDown();
        assertFailure("尚未连接", 1000);
        assertFailure("尚未连接", 1000);
        assertEquals(1, prompts.get());
    }

    @Test public void hostTimeoutCannotTriggerAnImmediateRetry() {
        failure = "确认超时";
        answer.countDown();
        assertFailure(failure, 0);
        failure = null;
        assertFailure("确认超时", 120_000);
        assertEquals(1, prompts.get());
    }

    @Test public void shortWaiterTimeoutLeavesTheOriginalRequestIntact() throws Exception {
        Future<Boolean> first = beginRequest();
        assertFailure("超时", 50);
        assertFalse(first.isDone());
        answer.countDown();
        assertTrue(first.get(2, TimeUnit.SECONDS));
        assertTrue(request(1000));
        assertEquals(1, prompts.get());
    }

    @Test public void cancelWakesWaiterAndRejectsLateApproval() throws Exception {
        Future<Boolean> first = beginRequest();
        Future<Boolean> second = joinRequest();
        session.cancel();
        assertTrue(session.isCancelled());
        assertCancelled(second);
        assertFalse(first.isDone());
        answer.countDown();
        assertCancelled(first);
        assertCancelled(workers.submit(() -> request(1000)));
        assertEquals(1, prompts.get());
    }
}
