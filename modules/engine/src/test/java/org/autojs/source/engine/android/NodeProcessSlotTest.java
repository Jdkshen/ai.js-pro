package org.autojs.source.engine.android;

import static org.junit.Assert.*;
import org.junit.Test;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;

public class NodeProcessSlotTest {
    @Test public void replacementCannotStartInsideOldServiceCleanup() {
        NodeProcessSlot slot = new NodeProcessSlot();
        Object a = new Object(), b = new Object();
        assertTrue(slot.acquire(a));
        assertFalse(slot.acquire(b));
        assertFalse(slot.retire(a, true));
        slot.release(a);
        assertFalse(slot.retire(a, false));
        assertTrue(slot.acquire(b));
        slot.release(a);
        assertFalse(slot.retire(a, true));
        assertFalse(slot.retire(a, false));
        assertFalse(slot.acquire(new Object()));
        assertTrue(slot.retire(b, false));
        slot.release(b);
        assertFalse(slot.acquire(new Object()));
    }

    @Test public void delayedLegacyHaltAndNewLeaseAreMutuallyExclusive() throws Exception {
        for (int round = 0; round < 40; round++) {
            NodeProcessSlot slot = new NodeProcessSlot();
            Object a = new Object(), b = new Object();
            assertTrue(slot.acquire(a));
            slot.release(a);
            CountDownLatch go = new CountDownLatch(1);
            FutureTask<Boolean> halt = new FutureTask<>(() -> { go.await(); return slot.retire(a,true); });
            new Thread(halt).start();
            go.countDown();
            boolean started = slot.acquire(b);
            assertNotEquals(started,halt.get());
            assertFalse(slot.acquire(new Object()));
        }
    }
}
