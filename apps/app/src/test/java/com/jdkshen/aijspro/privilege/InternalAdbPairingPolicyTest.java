package com.jdkshen.aijspro.privilege;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.net.InetAddress;
import java.net.Inet6Address;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public class InternalAdbPairingPolicyTest {
    @Test public void preservesLeadingZeroesAndUsesOnlyTheDiscoveredPairPort() {
        InternalAdbPairingPolicy.Input input = InternalAdbPairingPolicy.parse(" 001234 ", 37123);
        assertEquals(37123, input.port); assertEquals("001234", input.code);
        InternalAdbPairingPolicy.Input explicit = InternalAdbPairingPolicy.parse("43210 000001", 0);
        assertEquals(43210, explicit.port); assertEquals("000001", explicit.code);
        assertEquals(12345, InternalAdbPairingPolicy.parse("12345\t654321", 43210).port);
    }

    @Test public void missingPortAndInvalidInputDoNotEchoTheCode() {
        for (String text : new String[]{null, "", "123456", "12345", "1234567", "0 123456", "65536 123456",
                "99999 123456", "1234 12345", "1234 １２３４５６", "1234:123456", "1234 123456 extra", "1234 123\000456"}) {
            try { InternalAdbPairingPolicy.parse(text, 0); fail("invalid input accepted"); }
            catch (IllegalArgumentException rejected) {
                assertFalse(rejected.getMessage().contains("123456"));
                assertFalse(rejected.getMessage().contains("654321"));
            }
        }
    }

    @Test public void validatesPortBoundariesWithoutTreatingCodeAsPort() {
        assertEquals(1, InternalAdbPairingPolicy.parse("1 000001", 0).port);
        assertEquals(65535, InternalAdbPairingPolicy.parse("65535 000001", 0).port);
        assertFalse(InternalAdbPairingPolicy.validPort(0)); assertFalse(InternalAdbPairingPolicy.validPort(65536));
        assertFalse(InternalAdbPairingPolicy.validPort(-1));
    }

    @Test public void pairAndConnectServiceTypesStaySeparate() {
        assertEquals(InternalAdbPairingPolicy.PAIR, InternalAdbPairingPolicy.kind("_adb-tls-pairing._tcp"));
        assertEquals(InternalAdbPairingPolicy.CONNECT, InternalAdbPairingPolicy.kind("_adb-tls-connect._tcp."));
        assertEquals(InternalAdbPairingPolicy.CONNECT, InternalAdbPairingPolicy.kind("._adb-tls-connect._tcp"));
        assertEquals(InternalAdbPairingPolicy.PAIR, InternalAdbPairingPolicy.kind("._adb-tls-pairing._tcp"));
        assertEquals(InternalAdbPairingPolicy.CONNECT, InternalAdbPairingPolicy.kind("._ADB-TLS-CONNECT._TCP.local."));
        assertEquals(InternalAdbPairingPolicy.PAIR, InternalAdbPairingPolicy.kind("_adb-tls-pairing._tcp.local."));
        for (String type : new String[]{null, "", "_adb._tcp.", "evil_adb-tls-pairing._tcp.", "_adb-tls-connect._tcp.evil"})
            assertEquals(0, InternalAdbPairingPolicy.kind(type));
    }

    @Test public void androidResolvedLeadingDotIsCanonicalizedWithoutAcceptingForeignSuffixes() {
        for (String type : new String[]{"_adb-tls-connect._tcp", "_adb-tls-connect._tcp.", "._adb-tls-connect._tcp", "._adb-tls-connect._tcp.", "._ADB-TLS-CONNECT._TCP.local."})
            assertEquals(InternalAdbPairingPolicy.CONNECT, InternalAdbPairingPolicy.kind(type));
        for (String type : new String[]{".._adb-tls-connect._tcp", "instance._adb-tls-connect._tcp", "._adb-tls-connect._tcp.local.evil", "._adb-tls-connect._tcp.evil", "._adb-tls-connect._tcp.local.local"})
            assertEquals(0, InternalAdbPairingPolicy.kind(type));
    }

    @Test public void privateLanAddressesAreAcceptedOnlyWhenTheyBelongToThisDevice() throws Exception {
        InetAddress own = InetAddress.getByAddress(new byte[]{(byte) 192, (byte) 168, 10, 4});
        assertTrue(InternalAdbPairingPolicy.localAddress(own, Collections.singletonList(own)));
        assertFalse(InternalAdbPairingPolicy.localAddress(InetAddress.getByAddress(new byte[]{(byte) 192, (byte) 168, 10, 5}), Collections.singletonList(own)));
        assertTrue(InternalAdbPairingPolicy.localAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), Collections.emptyList()));
        assertFalse(InternalAdbPairingPolicy.localAddress(InetAddress.getByAddress(new byte[4]), Collections.emptyList()));
        assertFalse(InternalAdbPairingPolicy.localAddress(InetAddress.getByAddress(new byte[]{(byte) 224, 0, 0, 1}), Collections.emptyList()));
    }

    @Test public void localIpv6ScopeDoesNotGetForwardedToTheAdbComponent() throws Exception {
        byte[] address = new byte[16]; address[0] = (byte) 0xfe; address[1] = (byte) 0x80; address[15] = 7;
        InetAddress own = Inet6Address.getByAddress(null, address, 3);
        InetAddress discovered = Inet6Address.getByAddress(null, address, 7);
        assertTrue(InternalAdbPairingPolicy.localAddress(discovered, Arrays.asList(own)));
        address[15] = 8;
        assertFalse(InternalAdbPairingPolicy.localAddress(Inet6Address.getByAddress(null, address, 7), Arrays.asList(own)));
    }

    @Test public void mappedIpv4AddressStillRequiresExactLocalIdentity() throws Exception {
        byte[] mapped = new byte[16]; mapped[10] = mapped[11] = (byte) 0xff;
        mapped[12] = (byte) 192; mapped[13] = (byte) 168; mapped[14] = 10; mapped[15] = 4;
        InetAddress own = InetAddress.getByAddress(new byte[]{(byte) 192, (byte) 168, 10, 4});
        assertTrue(InternalAdbPairingPolicy.localAddress(Inet6Address.getByAddress(null, mapped, -1), Collections.singletonList(own)));
        mapped[15] = 5;
        assertFalse(InternalAdbPairingPolicy.localAddress(Inet6Address.getByAddress(null, mapped, -1), Collections.singletonList(own)));
    }

    @Test public void replyRequiresCurrentSessionRevisionAndCanBeConsumedOnlyOnce() {
        InternalAdbPairingPolicy.ReplyGate gate = new InternalAdbPairingPolicy.ReplyGate("current", 100);
        long old = gate.issue(101), current = gate.issue(102);
        assertFalse(gate.consume("other", current, 103));
        assertFalse(gate.consume("current", old, 103));
        assertTrue(gate.consume("current", current, 103));
        assertFalse(gate.consume("current", current, 104));
        long correctedInput = gate.issue(105);
        assertTrue(gate.consume("current", correctedInput, 106));
    }

    @Test public void cancelledExpiredAndClockRollbackRepliesCannotRestartTheSession() {
        InternalAdbPairingPolicy.ReplyGate gate = new InternalAdbPairingPolicy.ReplyGate("session", 100);
        long revision = gate.issue(101);
        assertFalse(gate.consume("session", revision, 99));
        assertFalse(gate.consume("session", revision, 120100));
        assertEquals(-1, gate.issue(120100));
        InternalAdbPairingPolicy.ReplyGate cancelled = new InternalAdbPairingPolicy.ReplyGate("session", 100);
        long active = cancelled.issue(101); cancelled.cancel();
        assertFalse(cancelled.consume("session", active, 102));
        assertEquals(-1, cancelled.issue(103));
    }

    @Test public void concurrentRemoteInputReplayAdmitsOnlyOneSubmission() throws Exception {
        InternalAdbPairingPolicy.ReplyGate gate = new InternalAdbPairingPolicy.ReplyGate("session", 100);
        long revision = gate.issue(101);
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Boolean>> attempts = new ArrayList<>();
            for (int i = 0; i < 24; i++) attempts.add(executor.submit(() -> { start.await(); return gate.consume("session", revision, 102); }));
            start.countDown(); int accepted = 0;
            for (Future<Boolean> result : attempts) if (result.get()) accepted++;
            assertEquals(1, accepted);
        } finally { executor.shutdownNow(); }
    }

    @Test public void oldPairedFlagCannotReplaceCurrentStructuredOperationSuccess() {
        String id = UUID.randomUUID().toString();
        assertEquals(InternalAdbPairingPolicy.Operation.WAITING, InternalAdbPairingPolicy.operation(id, id, true, "", "running", true));
        assertEquals(InternalAdbPairingPolicy.Operation.FAILURE, InternalAdbPairingPolicy.operation(id, id, false, "", "running", true));
        assertEquals(InternalAdbPairingPolicy.Operation.FAILURE, InternalAdbPairingPolicy.operation(id, id, false, "", "failed", true));
        assertEquals(InternalAdbPairingPolicy.Operation.FAILURE, InternalAdbPairingPolicy.operation(id, id, false, "failure", "succeeded", true));
        assertEquals(InternalAdbPairingPolicy.Operation.FAILURE, InternalAdbPairingPolicy.operation(id, id, false, "", "succeeded", false));
        assertEquals(InternalAdbPairingPolicy.Operation.SUCCESS, InternalAdbPairingPolicy.operation(id, new String(id), false, "", "succeeded", true));
    }

    @Test public void anotherOperationNeverCausesAutomaticActivation() {
        String id = UUID.randomUUID().toString();
        for (String wrong : new String[]{null, "", UUID.randomUUID().toString()})
            assertEquals(InternalAdbPairingPolicy.Operation.REPLACED, InternalAdbPairingPolicy.operation(id, wrong, false, "", "succeeded", true));
        assertEquals(InternalAdbPairingPolicy.Operation.REPLACED, InternalAdbPairingPolicy.operation("", "", false, "", "succeeded", true));
    }

    @Test public void resolveQueueSerializesBothTypesAndRejectsDuplicates() {
        InternalAdbPairingPolicy.ResolveQueue<String> queue = new InternalAdbPairingPolicy.ResolveQueue<>();
        Object owner = new Object();
        assertTrue(queue.add(owner, "pair", "pair")); assertFalse(queue.add(owner, "pair", "duplicate"));
        assertTrue(queue.add(owner, "connect", "connect"));
        InternalAdbPairingPolicy.ResolveQueue.Task<String> pair = queue.take();
        assertEquals("pair", pair.value); assertNull(queue.take()); assertFalse(queue.add(owner, "pair", "duplicate"));
        assertTrue(queue.finish(pair));
        assertEquals("connect", queue.take().value);
    }

    @Test public void cancellingDiscoveryKeepsAnInFlightResolveUntilItsRealCallback() {
        InternalAdbPairingPolicy.ResolveQueue<String> queue = new InternalAdbPairingPolicy.ResolveQueue<>();
        Object old = new Object(), fresh = new Object();
        queue.add(old, "active", "old active"); queue.add(old, "queued", "discard this");
        InternalAdbPairingPolicy.ResolveQueue.Task<String> pending = queue.take();
        queue.cancel(old); queue.add(fresh, "new", "new session");
        assertNull(queue.take());
        assertTrue(queue.finish(pending));
        InternalAdbPairingPolicy.ResolveQueue.Task<String> next = queue.take();
        assertEquals("new session", next.value);
        assertFalse(queue.finish(pending)); assertNull(queue.take());
        assertTrue(queue.finish(next)); assertNull(queue.take());
    }

    @Test public void resolveBacklogIsBounded() {
        InternalAdbPairingPolicy.ResolveQueue<Integer> queue = new InternalAdbPairingPolicy.ResolveQueue<>();
        Object owner = new Object();
        for (int i = 0; i < 32; i++) assertTrue(queue.add(owner, String.valueOf(i), i));
        assertFalse(queue.add(owner, "overflow", 33));
        queue.cancel(owner); assertNull(queue.take());
    }
}
