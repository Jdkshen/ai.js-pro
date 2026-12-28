package com.jdkshen.aijspro.privilege;

import static org.junit.Assert.*;
import static com.jdkshen.aijspro.privilege.InternalAdbReconnectPolicy.restore;
import com.jdkshen.aijspro.adbkeepalive.KeepAliveMode;
import com.jdkshen.aijspro.privilege.InternalAdbReconnectPolicy.Restore;
import com.jdkshen.aijspro.privilege.InternalAdbReconnectPolicy.Trigger;
import org.json.JSONObject;
import org.junit.Test;

public class InternalAdbReconnectPolicyTest {
    private static JSONObject readyBroker() throws Exception {
        return new JSONObject().put("selected", true).put("backendOnDemand", true);
    }

    @Test public void onlyForegroundOrPackageUpdateMayRestoreAnOptedInSession() throws Exception {
        JSONObject broker = readyBroker();
        for (boolean updated : new boolean[]{false, true}) {
            boolean visible = !updated;
            for (KeepAliveMode mode : KeepAliveMode.values()) {
                assertEquals(mode == KeepAliveMode.CONTINUOUS ? Restore.CONNECT : Restore.NONE,
                        restore(mode, updated, visible, false, false, broker));
            }
            for (String key : new String[]{"selected", "backendOnDemand"}) {
                assertEquals(Restore.NONE, restore(KeepAliveMode.CONTINUOUS, updated, visible,
                        false, false, readyBroker().put(key, false)));
            }
            for (String key : new String[]{"starting", "stopping"}) {
                assertEquals(Restore.NONE, restore(KeepAliveMode.CONTINUOUS, updated, visible,
                        false, false, readyBroker().put(key, true)));
            }
            assertEquals(Restore.NONE, restore(KeepAliveMode.CONTINUOUS, updated, visible, false, true, broker));
        }
        assertEquals(Restore.NONE, restore(KeepAliveMode.CONTINUOUS, false, false, false, false, broker));
        assertEquals(Restore.NONE, restore(KeepAliveMode.CONTINUOUS, true, false, false, false, new JSONObject()));
    }

    @Test public void repeatedResumeAndBrokerAttachmentDoNotStartAnotherRecovery() throws Exception {
        JSONObject broker = readyBroker();
        assertEquals(Restore.CONNECT, restore(KeepAliveMode.CONTINUOUS, true, false, false, false, broker));
        assertEquals(Restore.NONE, restore(KeepAliveMode.CONTINUOUS, false, true, true, false, broker));
        assertEquals(Restore.NONE, restore(KeepAliveMode.CONTINUOUS, true, false, true, false, broker));
        broker.put("active", true);
        assertEquals(Restore.NOTIFICATION_ONLY, restore(KeepAliveMode.CONTINUOUS, false, true, false, false, broker));
        broker.put("backendOnDemand", false);
        assertEquals(Restore.NONE, restore(KeepAliveMode.CONTINUOUS, true, false, false, false, broker));
        assertEquals(Restore.NOTIFICATION_ONLY, restore(KeepAliveMode.CONTINUOUS, false, true, false, false, broker));
    }

    @Test public void sleepingWifiAtUpdateAllowsOneForegroundRetryUntilStoppedOrAttached() {
        InternalAdbReconnectPolicy.UpdateRetry pending = new InternalAdbReconnectPolicy.UpdateRetry();
        assertFalse(Trigger.UPDATE.retryAfterFailure());
        assertFalse(Trigger.UPDATE.allowed(KeepAliveMode.CONTINUOUS, false));
        assertTrue(Trigger.UPDATE.allowed(KeepAliveMode.CONTINUOUS, true));
        assertFalse(pending.take(4));
        pending.failed(4);
        assertTrue(pending.pending(4));
        assertTrue(pending.take(4));
        assertFalse(pending.take(4));
        pending.failed(5);
        assertFalse(pending.take(6));
        pending.failed(6);
        pending.clear();
        assertFalse(pending.take(6));
    }

    @Test public void notificationLossSuspendsContinuousRecoveryButUserStopClearsChoice() throws Exception {
        KeepAliveMode lost = InternalAdbReconnectPolicy.preferenceAfterNotification(true);
        assertEquals(KeepAliveMode.CONTINUOUS, lost);
        assertEquals(KeepAliveMode.ECO, lost.effective(false));
        assertFalse(Trigger.RESTORE.allowed(lost, false));
        assertFalse(Trigger.RETRY.allowed(lost, false));
        assertTrue(Trigger.DEMAND.allowed(lost, false));
        assertTrue(Trigger.RESTORE.allowed(lost, true));
        assertTrue(Trigger.RETRY.allowed(lost, true));
        KeepAliveMode stopped = InternalAdbReconnectPolicy.preferenceAfterNotification(false);
        assertEquals(KeepAliveMode.ECO, stopped);
        assertEquals(Restore.NONE, restore(stopped, true, false, false, false, readyBroker()));
        for (KeepAliveMode mode : new KeepAliveMode[]{KeepAliveMode.ECO, KeepAliveMode.SMART}) {
            assertFalse(Trigger.RESTORE.allowed(mode, true));
            assertTrue(Trigger.DEMAND.allowed(mode, false));
            assertTrue(Trigger.RETRY.allowed(mode, false));
        }
        assertFalse(Trigger.RESTORE.retryAfterFailure());
        assertTrue(Trigger.RETRY.retryAfterFailure());
        assertTrue(Trigger.DEMAND.retryAfterFailure());
    }

    @Test public void visibleNotificationAloneIsNotAConnectedBroker() throws Exception {
        JSONObject state = readyBroker().put("autoReconnect", true).put("paired", true)
                .put("componentInstalled", true).put("effectiveKeepAliveMode", "continuous");
        assertTrue(InternalAdbReconnectPolicy.status(state, "").contains("尚未连接"));
        assertEquals("正在发现", InternalAdbReconnectPolicy.status(state, "正在发现"));
        assertEquals("内置 ADB 已连接", InternalAdbReconnectPolicy.status(state.put("active", true), "正在发现"));
        state.put("active", false).put("effectiveKeepAliveMode", "eco");
        assertEquals("待命，使用时自动连接", InternalAdbReconnectPolicy.status(state, ""));
        assertEquals("未开启自动重连", InternalAdbReconnectPolicy.status(state.put("autoReconnect", false), "正在发现"));
    }

    @Test public void credentialFailuresMustNotBeRetried() {
        for (String code : new String[]{"ADB_PAIRING_REQUIRED","ADB_PAIRING_REJECTED","IDENTITY_KEY_UNAVAILABLE_REPAIR_REQUIRED"})
            assertTrue(InternalAdbReconnectPolicy.requiresPairing(code));
        assertFalse(InternalAdbReconnectPolicy.requiresPairing("ADB_TIMEOUT"));
        assertFalse(InternalAdbReconnectPolicy.requiresPairing("ADB_CONNECT_FAILED"));
    }

    @Test public void onlyExplicitlyTrustedIdleAndUnlockedInternalProviderIsEligible() {
        int admitted = 0;
        for (int bits = 0; bits < 256; ++bits) {
            boolean result = InternalAdbReconnectPolicy.eligible(
                    (bits & 1) != 0, (bits & 2) != 0, (bits & 4) != 0, (bits & 8) != 0,
                    (bits & 16) != 0, (bits & 32) != 0, (bits & 64) != 0, (bits & 128) != 0);
            if (result) {
                admitted++;
                assertEquals(1 | 2 | 4 | 128, bits);
            }
        }
        assertEquals(1, admitted);
    }

    @Test public void doesNotTrustPairPortMalformedOrEmptyDiscovery() {
        InternalAdbReconnectPolicy.Ports ports = new InternalAdbReconnectPolicy.Ports();
        assertEquals(0, ports.unique());
        ports.add("pair", 33333);
        ports.add("connect", 0);
        ports.add("connect", 65536);
        ports.add("unknown", 44444);
        assertEquals(0, ports.unique());
        ports.add("connect", 33333);
        assertEquals(0, ports.unique());
    }

    @Test public void samePortFromSeveralInterfacesIsFineButConflictsAreNot() {
        InternalAdbReconnectPolicy.Ports ports = new InternalAdbReconnectPolicy.Ports();
        ports.add("pair", 33333);
        ports.add("connect", 44444);
        ports.add("connect", 44444);
        assertEquals(44444, ports.unique());
        ports.add("connect", 55555);
        ports.add("connect", 44444);
        assertEquals(0, ports.unique());
    }

    @Test public void staleEntryIsDiscardedButTwoLiveOrUncertainEndpointsStayAmbiguous() {
        for (boolean oldRefused : new boolean[]{false, true}) {
            InternalAdbReconnectPolicy.Ports ports = new InternalAdbReconnectPolicy.Ports();
            for (int port : new int[]{40349, 38429}) {
                if (!InternalAdbReconnectPolicy.refused(InternalAdbPairingPolicy.CONNECT, port, p -> {
                    if (p == 40349 && oldRefused) throw new java.net.ConnectException();
                })) ports.add("connect", port);
            }
            assertEquals(oldRefused ? 38429 : 0, ports.unique());
        }
        assertFalse(InternalAdbReconnectPolicy.refused(InternalAdbPairingPolicy.CONNECT, 38429,
                p -> { throw new java.net.SocketTimeoutException(); }));
    }

    @Test public void pairingAndInvalidPortsNeverMakeAConnection() {
        InternalAdbReconnectPolicy.LocalConnect forbidden = p -> fail("unexpected check");
        assertFalse(InternalAdbReconnectPolicy.refused(InternalAdbPairingPolicy.PAIR, 32456, forbidden));
        assertFalse(InternalAdbReconnectPolicy.refused(InternalAdbPairingPolicy.CONNECT, 0, forbidden));
        assertFalse(InternalAdbReconnectPolicy.refused(InternalAdbPairingPolicy.CONNECT, 65536, forbidden));
    }

    @Test public void freshDemandIsEligibleAgainImmediatelyAfterIdleExit() {
        assertTrue(InternalAdbReconnectPolicy.eligible(true, true, true, false, false, false, false, true));
        assertFalse(InternalAdbReconnectPolicy.eligible(true, true, true, false, false, true, false, true));
        assertTrue(InternalAdbReconnectPolicy.eligible(true, true, true, false, false, false, false, true));
    }
}
