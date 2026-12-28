package com.stardust.autojs.runtime.api.shizuku;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.*;

public class ShellIdleGateTest {
    private final AtomicLong time = new AtomicLong();
    private final ShellIdleGate gate = new ShellIdleGate(time::get);

    @Test public void noWorkAndRepeatedObservationsDoNotRenewDeadline() {
        for (int i = 0; i < 30; i++) {
            assertFalse(gate.retireIfIdle());
            time.addAndGet(1000);
        }
        assertTrue(gate.retireIfIdle());
        assertFalse(gate.retireIfIdle());
        assertFalse(gate.acquire());
    }

    @Test public void threeSlotsAndCommandHoldUntilLastReleaseThenRestartGrace() {
        for (int i = 0; i < 4; i++) assertTrue(gate.acquire());
        for (int i = 0; i < 4; i++) {
            time.addAndGet(60_000);
            assertFalse(gate.retireIfIdle());
            gate.release();
        }
        time.addAndGet(29_999);
        assertFalse(gate.retireIfIdle());
        assertTrue(gate.acquire());
        time.incrementAndGet();
        assertFalse(gate.retireIfIdle());
        gate.release();
        time.addAndGet(30_000);
        assertTrue(gate.retireIfIdle());
    }

    @Test public void internalModeChangesDoNotAlterAnotherServiceDeadline() {
        ShellIdleGate external = new ShellIdleGate(time::get);
        gate.configure("continuous", false);
        time.set(30_000);
        assertTrue(external.retireIfIdle());
        assertFalse(gate.retireIfIdle());
        gate.configure("smart", true);
        time.addAndGet(2_000_000);
        assertFalse(gate.retireIfIdle());
        gate.configure("smart", false);
        time.addAndGet(899_999);
        assertFalse(gate.retireIfIdle());
        time.incrementAndGet();
        assertTrue(gate.retireIfIdle());
    }

    @Test public void switchingBackToEcoDoesNotDropCurrentDisplayOrCommand() {
        gate.configure("smart", true);
        assertTrue(gate.acquire());
        assertTrue(gate.acquire());
        gate.configure("eco", true);
        time.set(1_000_000);
        gate.release();
        assertFalse(gate.retireIfIdle());
        gate.release();
        time.addAndGet(29_999);
        assertFalse(gate.retireIfIdle());
        time.incrementAndGet();
        assertTrue(gate.retireIfIdle());
    }

    @Test public void unbalancedReleaseIsRejected() {
        try { gate.release(); fail(); } catch (IllegalStateException expected) { }
        assertTrue(gate.acquire());
    }
}
