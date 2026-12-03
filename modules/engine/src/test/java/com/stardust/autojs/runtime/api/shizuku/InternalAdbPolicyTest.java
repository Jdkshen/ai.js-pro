package com.stardust.autojs.runtime.api.shizuku;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import static org.junit.Assert.*;

public class InternalAdbPolicyTest {
    private final String token = UUID.randomUUID().toString();

    @Test public void shellIdentityAndFullApplicationUidMustMatch() {
        assertTrue(InternalAdbPolicy.acceptsAttach(2000, 10123, 10123));
        assertTrue(InternalAdbPolicy.acceptsAttach(2000, 1010123, 1010123));
        assertFalse(InternalAdbPolicy.acceptsAttach(0, 10123, 10123));
        assertFalse(InternalAdbPolicy.acceptsAttach(10123, 10123, 10123));
        assertFalse(InternalAdbPolicy.acceptsAttach(2000, 10123, 1010123));
        assertFalse(InternalAdbPolicy.acceptsAttach(2000, 2000, 2000));
    }

    @Test public void leakedServiceAndJobBindersDoNotAuthorizeOtherApplications() {
        assertTrue(InternalAdbPolicy.allowsCaller(10123, 10123, 400, 500));
        assertFalse(InternalAdbPolicy.allowsCaller(10123, 10124, 400, 500));
        assertFalse(InternalAdbPolicy.allowsCaller(10123, 0, 400, 500));
        assertFalse(InternalAdbPolicy.allowsCaller(10123, 2000, 400, 500));
        assertTrue(InternalAdbPolicy.allowsCaller(10123, 2000, 500, 500));
        // Existing external Shizuku's separate authorization contract remains intact.
        assertTrue(InternalAdbPolicy.allowsCaller(-1, 10124, 400, 500));
    }

    @Test public void expiredCancelledAndConsumedTokensNeverAttachAgain() {
        InternalAdbPolicy.Lease lease = new InternalAdbPolicy.Lease(token, 100, 1000);
        assertFalse(lease.consume(token, 2000, 10123, 10123, 99));
        assertFalse(lease.consume(token, 0, 10123, 10123, 101));
        assertFalse(lease.consume(UUID.randomUUID().toString(), 2000, 10123, 10123, 101));
        assertTrue(lease.consume(token, 2000, 10123, 10123, 1099));
        assertFalse(lease.consume(token, 2000, 10123, 10123, 1099));
        InternalAdbPolicy.Lease expired = new InternalAdbPolicy.Lease(token, 100, 1000);
        assertFalse(expired.consume(token, 2000, 10123, 10123, 1100));
        InternalAdbPolicy.Lease cancelled = new InternalAdbPolicy.Lease(token, 100, 1000);
        cancelled.cancel();
        assertFalse(cancelled.consume(token, 2000, 10123, 10123, 101));
    }

    @Test public void simultaneousHandoffsConsumeTheLeaseOnlyOnce() throws Exception {
        InternalAdbPolicy.Lease lease = new InternalAdbPolicy.Lease(token, 100, 1000);
        ExecutorService workers = Executors.newFixedThreadPool(8);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Boolean>> calls = new ArrayList<>();
            for (int i = 0; i < 24; i++) calls.add(workers.submit(() -> {
                start.await(); return lease.consume(token, 2000, 10123, 10123, 101);
            }));
            start.countDown();
            int accepted = 0;
            for (Future<Boolean> call : calls) if (call.get()) accepted++;
            assertEquals(1, accepted);
        } finally { workers.shutdownNow(); }
    }

    @Test public void activationWaitIsAlwaysBounded() {
        assertEquals(1, InternalAdbPolicy.timeout(-1));
        assertEquals(1, InternalAdbPolicy.timeout(0));
        assertEquals(1200, InternalAdbPolicy.timeout(1200));
        assertEquals(30_000, InternalAdbPolicy.timeout(Long.MAX_VALUE));
    }

    @Test public void commandUsesInstalledApkAndDetachesAllAdbStreams() {
        String command = InternalAdbPolicy.command("/data/app/AI js/base.apk", "com.example.app.shizuku.exec", 1010123, token);
        assertTrue(command.startsWith("/system/bin/setsid /system/bin/env 'CLASSPATH=/data/app/AI js/base.apk'"));
        assertTrue(command.contains("'--nice-name=aijs-internal-adb-1010123'"));
        assertTrue(command.contains("'com.example.app.shizuku.exec' 10 '" + token + "' internal 1010123"));
        assertTrue(command.endsWith(" </dev/null >/dev/null 2>&1 &"));
        assertFalse(command.contains("su "));
        assertFalse(command.contains("shizuku_starter"));
    }

    @Test public void shellQuotingCannotTurnAnApkPathIntoCommands() {
        String path = "/data/app/odd'$(touch /tmp/unwanted)/base.apk";
        String command = InternalAdbPolicy.command(path, "com.example.app.shizuku.exec", 10123, token);
        assertTrue(command.contains("'CLASSPATH=/data/app/odd'\\''$(touch /tmp/unwanted)/base.apk'"));
        for (String authority : new String[]{"com.example.app;id", "x'", "x\nfoo", "x/y"}) {
            try { InternalAdbPolicy.command("/data/app/base.apk", authority, 10123, token); fail("invalid authority"); }
            catch (IllegalArgumentException expected) { }
        }
    }
}
