package com.stardust.autojs.engine;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class QuickJsWorkerStopTest {
    @Test public void immediateShutdownWaitsForWorkerInitAndDoesNotStopSiblings() {
        QuickJsWorkerStop first = new QuickJsWorkerStop();
        QuickJsWorkerStop sibling = new QuickJsWorkerStop();
        AtomicInteger stops = new AtomicInteger();
        first.request(() -> { throw new AssertionError("not initialized"); });
        first.request(() -> { throw new AssertionError("duplicate request"); });
        sibling.onStart(() -> { throw new AssertionError("wrong worker"); });
        assertEquals(0, stops.get());
        first.onStart(stops::incrementAndGet);
        first.request(stops::incrementAndGet);
        assertEquals(1, stops.get());
    }

    @Test public void runningWorkerStopsOutsideTheStateLock() {
        QuickJsWorkerStop worker = new QuickJsWorkerStop();
        AtomicInteger stops = new AtomicInteger();
        worker.onStart(() -> { throw new AssertionError("not requested"); });
        worker.request(() -> {
            assertFalse(Thread.holdsLock(worker));
            stops.incrementAndGet();
        });
        worker.request(stops::incrementAndGet);
        assertEquals(1, stops.get());
    }

    @Test public void concurrentInitAndShutdownDeliverExactlyOnce() throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            QuickJsWorkerStop worker = new QuickJsWorkerStop();
            CountDownLatch gate = new CountDownLatch(1);
            AtomicInteger stops = new AtomicInteger();
            Thread starter = new Thread(() -> {
                try { gate.await(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                worker.onStart(stops::incrementAndGet);
            });
            starter.start();
            gate.countDown();
            worker.request(stops::incrementAndGet);
            starter.join();
            assertEquals(1, stops.get());
        }
    }
}
