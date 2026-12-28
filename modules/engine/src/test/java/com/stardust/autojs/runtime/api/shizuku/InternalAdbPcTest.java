package com.stardust.autojs.runtime.api.shizuku;

import org.junit.Test;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** Host-side tests only. Generated command text is never executed. */
public final class InternalAdbPcTest {
    private static final int APP = 10123;
    private static final String APK = "/data/app/~~ab8-vQ==/com.jdkshen.aijspro-CD_E9w==/base.apk";
    private static final String OLD = "/data/app/com.jdkshen.aijspro-1/base.apk";
    private static final String PKG = "com.jdkshen.aijspro";
    private static final long START = 271L;

    private static InternalAdbPolicy.Lease prepare() {
        return new InternalAdbPolicy.Lease(new InternalAdbPc(PKG, APP, APK), START);
    }

    private static String request(InternalAdbPolicy.Lease lease) {
        return lease.pc.handoffId();
    }

    @Test public void repeatedCommandsGetDistinctHandoffsWithoutChangingTheLauncher() {
        InternalAdbPc first = prepare().pc;
        InternalAdbPc second = prepare().pc;
        assertFalse(first.handoffId().equals(second.handoffId()));
        assertFalse(first.matches(second.handoffId(), APK, APP));
        for (InternalAdbPc request : new InternalAdbPc[]{first, second})
            assertFalse(InternalAdbPc.command(APP).contains(request.handoffId()));
    }

    @Test public void requiresSelectedIdleBackendAndPrimaryApp() {
        for (int b = 0; b < 32; b++) {
            assertEquals(b == 1, InternalAdbPc.eligible((b & 1) != 0, (b & 2) != 0,
                    (b & 4) != 0, (b & 8) != 0, (b & 16) != 0));
        }
        assertTrue(InternalAdbPc.supported(PKG, APP));
        assertFalse(InternalAdbPc.supported(PKG + ".other", APP));
        for (int uid : new int[]{0, 2000, 9999, 20000, 110123})
            assertFalse(InternalAdbPc.supported(PKG, uid));
    }

    @Test public void onlyInstalledBasePathCanEnterFixedUsbCommand() {
        for (String path : new String[]{null, "", "/sdcard/base.apk", APK + ":other",
                APK.replace(PKG, "com.other.app"), APK.replace("base.apk", "split.apk"),
                APK.replace("CD_E9w", "x'"), APK.replace("CD_E9w", "a;z"),
                APK.replace("CD_E9w", "$(x)"), APK.replace("CD_E9w", "../z"), APK + "\n"}) {
            try {
                new InternalAdbPc(PKG, APP, path);
                fail("invalid installation path");
            } catch (IllegalArgumentException expected) { }
        }
        new InternalAdbPc(PKG, APP, OLD);
        InternalAdbPolicy.Lease lease = prepare();
        String id = request(lease);
        assertFalse(ShizukuCompatPolicy.validToken(id));
        String phone = InternalAdbPc.phoneCommand(APP);
        assertEquals("adb -d shell '" + phone + "'", InternalAdbPc.command(APP));
        assertTrue(phone.contains("/system/bin/pm path --user 0 " + PKG));
        assertTrue(phone.endsWith("ShizukuCompatMain request 10123"));
        for (String privateValue : new String[]{id, lease.token, APK, OLD})
            assertFalse(phone.contains(privateValue));
        assertEquals(APP, InternalAdbPc.readUid(new String[]{"request", "10123"}, APK, 2000));
        assertEquals(APP, InternalAdbPc.readUid(new String[]{"pc", "10123", id}, APK, 2000));
        assertArrayEquals(new String[]{"/system/bin/setsid", "/system/bin/app_process", "/system/bin",
                "--nice-name=aijs-internal-adb-10123", InternalAdbPc.MAIN, "pc", "10123", id},
                InternalAdbPc.launchArgs(APP, id));
        for (String value : new String[]{null, "", "x;test", lease.token, id + " "}) {
            try { InternalAdbPc.launchArgs(APP, value); fail("invalid handoff"); }
            catch (SecurityException expected) { }
        }
    }

    @Test public void entryChecksIdentityAndArgumentShapeWithoutEchoingId() {
        String id = request(prepare());
        String[] valid = {"pc", "10123", id};
        rejectEntry(new String[]{"request", "10123"}, APK, APP, id);
        rejectEntry(new String[]{"request", "10123", id}, APK, 2000, id);
        rejectEntry(new String[]{"request", "10123"}, APK + ":x", 2000, id);
        rejectEntry(new String[]{"pc", "10123"}, APK, 2000, id);
        rejectEntry(valid, APK, 0, id);
        rejectEntry(valid, APK, APP, id);
        rejectEntry(valid, APK + ":other", 2000, id);
        rejectEntry(new String[]{"pc", "10123", id, "extra"}, APK, 2000, id);
        rejectEntry(new String[]{"pc", "110123", id}, APK, 2000, id);
        rejectEntry(new String[]{"pc", "10123", UUID.randomUUID().toString()}, APK, 2000, id);
    }

    private static void rejectEntry(String[] args, String path, int uid, String id) {
        try {
            InternalAdbPc.readUid(args, path, uid);
            fail("invalid startup request");
        } catch (SecurityException denied) {
            assertFalse(denied.getMessage().contains(id));
        }
    }

    @Test public void pcAndWirelessAreDisjointIncludingMixedRequests() {
        InternalAdbPolicy.Lease pc = prepare();
        String id = request(pc);
        InternalAdbPolicy.Lease wireless = new InternalAdbPolicy.Lease(
                UUID.randomUUID().toString(), START, 10_000);
        assertFalse(wireless.consume(null, id, APK, 2000, APP, APP, START));
        assertFalse(wireless.consume(wireless.token, id, APK, 2000, APP, APP, START));
        assertFalse(pc.consume(pc.token, 2000, APP, APP, START));
        assertFalse(pc.consume(wireless.token, id, APK, 2000, APP, APP, START));
        assertFalse(pc.consume(null, id, APK, 0, APP, APP, START));
        assertFalse(pc.consume(null, id, APK, 2000, APP + 1, APP, START));
        assertFalse(pc.consume(null, id, APK, 2000, APP + 1, APP + 1, START));
        assertFalse(pc.consume(null, id, OLD, 2000, APP, APP, START));
        assertTrue(wireless.consume(wireless.token, 2000, APP, APP, START));
        assertTrue(pc.consume(null, id, APK, 2000, APP, APP, START));
    }

    @Test public void cancelExpiryAndFreshWindowInvalidateEarlierIds() {
        InternalAdbPolicy.Lease first = prepare();
        String old = request(first);
        assertFalse(first.valid(START - 1));
        assertTrue(first.valid(START + InternalAdbPc.HANDOFF_MS - 1));
        assertFalse(first.consume(null, old, APK, 2000, APP, APP, START + InternalAdbPc.HANDOFF_MS));
        InternalAdbPolicy.Lease second = prepare();
        String current = request(second);
        assertFalse(old.equals(current));
        assertFalse(second.consume(null, old, APK, 2000, APP, APP, START));
        second.cancel();
        assertFalse(second.consume(null, current, APK, 2000, APP, APP, START));
    }

    @Test public void simultaneousHandoversAdmitOnlyOneService() throws InterruptedException {
        InternalAdbPolicy.Lease lease = prepare();
        String id = request(lease);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger successful = new AtomicInteger();
        Thread[] calls = new Thread[8];
        for (int i = 0; i < calls.length; i++) {
            calls[i] = new Thread(() -> {
                try { release.await(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                if (lease.consume(null, id, APK, 2000, APP, APP, START + 10)) successful.incrementAndGet();
            });
            calls[i].start();
        }
        release.countDown();
        for (Thread thread : calls) thread.join();
        assertEquals(1, successful.get());
    }
}
