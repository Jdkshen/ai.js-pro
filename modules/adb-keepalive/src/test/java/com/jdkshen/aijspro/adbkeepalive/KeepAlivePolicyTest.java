package com.jdkshen.aijspro.adbkeepalive;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.*;

public class KeepAlivePolicyTest {
    private final AtomicLong time = new AtomicLong();
    private final IdlePolicy idle = new IdlePolicy(time::get);
    private final ReconnectPlan plan = new ReconnectPlan();

    @Test public void everySelectionSurvivesReloadAndUnknownValuesDefaultToEco() {
        assertEquals(KeepAliveMode.ECO, KeepAliveMode.restore(null));
        assertEquals(KeepAliveMode.ECO, KeepAliveMode.restore("unknown"));
        for (KeepAliveMode mode : KeepAliveMode.values())
            assertEquals(mode, KeepAliveMode.restore(mode.id));
    }

    @Test public void continuousRequiresAVisibleNotificationAfterRestartAndAfterLoss() {
        KeepAliveMode saved = KeepAliveMode.restore("continuous");
        assertEquals(KeepAliveMode.ECO, saved.effective(false));
        assertEquals(30_000, saved.effective(false).idleMillis);
        assertEquals(KeepAliveMode.CONTINUOUS, saved.effective(true));
        assertEquals(0, saved.effective(true).idleMillis);
        assertEquals(KeepAliveMode.ECO, saved.effective(false));
        assertEquals("continuous", saved.id);
        assertEquals(KeepAliveMode.CONTINUOUS, saved.effective(true));
        for (boolean visible : new boolean[]{false, true}) {
            assertEquals(KeepAliveMode.ECO, KeepAliveMode.ECO.effective(visible));
            assertEquals(KeepAliveMode.SMART, KeepAliveMode.SMART.effective(visible));
        }
    }

    @Test public void invalidSelectionIsRejectedAndIdleDefaultsToEco() {
        assertEquals(0, KeepAliveMode.parse("continuous").idleMillis);
        assertThrows(IllegalArgumentException.class, () -> KeepAliveMode.parse("unbounded"));
        time.set(29_999); assertFalse(idle.retireIfIdle());
        time.incrementAndGet(); assertTrue(idle.retireIfIdle());
        assertFalse(idle.acquire());
        assertFalse(idle.retireIfIdle());
        assertThrows(IllegalStateException.class, () -> idle.configure(KeepAliveMode.SMART, true));
    }

    @Test public void threeEnginesShareOneDeadlineAndLastReleaseWins() {
        idle.configure(KeepAliveMode.SMART, false);
        for (int i=0; i<3; i++) assertTrue(idle.acquire());
        for (int i=0; i<3; i++) {
            time.addAndGet(999_999L);
            assertFalse(idle.retireIfIdle());
            idle.release();
        }
        time.addAndGet(899_999); assertFalse(idle.retireIfIdle());
        time.incrementAndGet(); assertTrue(idle.retireIfIdle());
    }

    @Test public void smartBridgesLongGapsBetweenCommandsAndIdenticalUpdatesDoNotExtendIdle() {
        idle.configure(KeepAliveMode.SMART, true);
        time.addAndGet(86_400_000); assertFalse(idle.retireIfIdle());
        idle.configure(KeepAliveMode.SMART, false);
        time.addAndGet(899_999); idle.configure(KeepAliveMode.SMART, false);
        assertFalse(idle.retireIfIdle());
        time.incrementAndGet(); assertTrue(idle.retireIfIdle());
    }

    @Test public void notificationStopRespectsCurrentCommandAndExistingDisplay() {
        idle.configure(KeepAliveMode.CONTINUOUS, false);
        time.set(1L << 38); assertFalse(idle.retireIfIdle());
        assertTrue(idle.acquire()); assertTrue(idle.acquire());
        idle.configure(KeepAliveMode.ECO, true);
        time.addAndGet(31_000); idle.release(); assertFalse(idle.retireIfIdle());
        time.addAndGet(31_000); assertFalse(idle.retireIfIdle());
        idle.release(); time.addAndGet(29_999); assertFalse(idle.retireIfIdle());
        time.incrementAndGet(); assertTrue(idle.retireIfIdle());
    }

    @Test public void ecoDoesNotKeepUnrelatedScriptsAlive() {
        idle.configure(KeepAliveMode.ECO, true);
        time.set(20_000); idle.configure(KeepAliveMode.ECO, false);
        time.set(30_000); assertTrue(idle.retireIfIdle());
    }

    @Test public void changingModeRecomputesTheGracePeriod() {
        time.set(10_000);
        idle.configure(KeepAliveMode.SMART, false);
        time.addAndGet(46_000); assertFalse(idle.retireIfIdle());
        idle.configure(KeepAliveMode.ECO, false);
        time.addAndGet(29_999); assertFalse(idle.retireIfIdle());
        time.incrementAndGet(); assertTrue(idle.retireIfIdle());
    }

    @Test public void failedConnectionHasOnlyFourRetries() {
        int attempt=0;
        for (long expected : new long[]{2000,5000,10000,30000}) {
            ReconnectPlan.Ticket ticket=plan.failed();
            assertEquals(expected,ticket.delayMillis);
            assertEquals(++attempt,ticket.attempt);
            assertNull(plan.failed());
            assertTrue(plan.begin(ticket)); assertFalse(plan.begin(ticket));
        }
        assertNull(plan.failed());
        assertTrue(plan.exhausted());
        plan.reset(); assertEquals(1, plan.failed().attempt);
    }

    @Test public void wifiRecoveryExpeditesOnlyOnceAndDoesNotAddRetries() {
        assertNull(plan.wifiReturned());
        ReconnectPlan.Ticket old=plan.failed();
        ReconnectPlan.Ticket fresh=plan.wifiReturned();
        assertTrue(fresh.delayMillis < old.delayMillis);
        assertNull(plan.wifiReturned()); assertFalse(plan.begin(old));
        assertTrue(plan.begin(fresh)); assertEquals(2, plan.failed().attempt);
    }

    @Test public void stopOrSwitchRejectsStaleCallbacks() {
        ReconnectPlan.Ticket one=plan.failed();
        plan.reset();
        assertNull(plan.wifiReturned());
        ReconnectPlan.Ticket two=plan.failed();
        assertFalse(plan.begin(one)); assertTrue(plan.begin(two));
        plan.reset(); assertFalse(plan.begin(two));
    }
}
