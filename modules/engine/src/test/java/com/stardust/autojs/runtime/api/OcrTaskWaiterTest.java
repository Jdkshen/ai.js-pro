package com.stardust.autojs.runtime.api;

import org.junit.Test;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

public class OcrTaskWaiterTest {
    @Test public void returnsActualResultAndFailureCause() throws Exception {
        assertEquals("2026", OcrTaskWaiter.await(CompletableFuture.completedFuture("2026"), 500));
        CompletableFuture<String> failed = new CompletableFuture<>();
        IllegalStateException cause = new IllegalStateException("native initialization failed");
        failed.completeExceptionally(cause);
        try { OcrTaskWaiter.await(failed, 500); fail("must propagate real failure"); }
        catch (ExecutionException expected) { assertSame(cause, expected.getCause()); }
    }

    @Test public void lostVendorCompletionHasABoundedWait() throws Exception {
        long started = System.nanoTime();
        try { OcrTaskWaiter.await(new CompletableFuture<>(), 30); fail("must time out"); }
        catch (TimeoutException expected) {
            assertTrue("dead vendor worker cannot block forever", (System.nanoTime()-started)/1_000_000 < 2000);
        }
    }

    @Test public void scriptStopInterruptsTheWaitImmediately() throws Exception {
        AtomicBoolean interrupted = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread script = new Thread(() -> {
            try { OcrTaskWaiter.await(new CompletableFuture<>(), 15000); }
            catch (InterruptedException expected) { interrupted.set(true); }
            catch (Throwable unexpected) { failure.set(unexpected); }
        });
        script.start(); script.interrupt(); script.join(1000);
        assertFalse("stop must not wait for the vendor deadline", script.isAlive());
        assertTrue(interrupted.get()); assertNull(failure.get());
    }

    @Test public void workerCompletionWakesTheCallingThreadWithoutAMainLooper() throws Exception {
        CompletableFuture<String> completion = new CompletableFuture<>();
        Thread worker = new Thread(() -> completion.complete("HELLO 2026"));
        worker.start();
        assertEquals("HELLO 2026", OcrTaskWaiter.await(completion, 1000));
        worker.join(1000);
    }
}
