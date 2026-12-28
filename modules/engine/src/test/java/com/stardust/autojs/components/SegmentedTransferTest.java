package com.stardust.autojs.components;

import com.stardust.autojs.components.ComponentMultiSourceDownloadTest.Reply;
import com.stardust.autojs.components.ComponentMultiSourceDownloadTest.Request;
import com.stardust.autojs.components.ComponentMultiSourceDownloadTest.Server;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

/** Exercise the real HTTP and disk paths with a local, independently controlled mirror. */
public class SegmentedTransferTest {
    private static final int MIB = 1024 * 1024;
    private static final byte[] DATA = fixture(1877);

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static byte[] fixture(int seed) {
        byte[] data = new byte[8 * MIB + 37];
        new Random(seed).nextBytes(data);
        return data;
    }

    private static String sha(byte[] data) throws Exception {
        StringBuilder result = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) {
            result.append(String.format("%02x", b & 255));
        }
        return result.toString();
    }

    private static int start(Request request) {
        return Integer.parseInt(request.range.substring(6, request.range.indexOf('-')));
    }

    private static Reply range(Request request, byte[] data) {
        int from = start(request);
        int to = Integer.parseInt(request.range.substring(request.range.indexOf('-') + 1));
        Reply response = new Reply(Arrays.copyOfRange(data, from, to + 1));
        response.status = 206;
        response.contentRange = "bytes " + from + "-" + to + "/" + data.length;
        return response;
    }

    private static Reply unavailable() {
        Reply response = new Reply(new byte[0]);
        response.status = 503;
        return response;
    }

    private static boolean await(CountDownLatch latch) {
        try {
            return latch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static long get(File part, Server server, byte[] data, SegmentedTransfer.Progress listener)
            throws Exception {
        return SegmentedTransfer.download(part, server.url("/file"), data.length, sha(data),
                2000, 5000, true, listener);
    }

    private static void complete(File part, byte[] data) throws Exception {
        assertArrayEquals(data, Files.readAllBytes(part.toPath()));
        assertFalse(new File(part.getPath() + ".ranges").exists());
    }

    @Test public void boundedRangesOverlapAndProgressIsDeliveredOnTheCallingThread() throws Exception {
        File part = temporary.newFile();
        Thread caller = Thread.currentThread();
        List<Long> progress = new ArrayList<>();
        CountDownLatch concurrent = new CountDownLatch(2);
        AtomicLong served = new AtomicLong();
        try (Server server = new Server()) {
            server.handler.set(request -> {
                // Leave the first range unblocked so the client can discover 206 support.
                if (start(request) > 0) {
                    concurrent.countDown();
                    if (!await(concurrent)) return unavailable();
                }
                Reply response = range(request, DATA);
                served.addAndGet(response.body.length);
                return response;
            });
            assertEquals(DATA.length, get(part, server, DATA, (bytes, total) -> {
                assertSame(caller, Thread.currentThread());
                assertEquals(DATA.length, total);
                assertTrue(bytes >= 0 && bytes <= total);
                if (!progress.isEmpty()) assertTrue(bytes >= progress.get(progress.size() - 1));
                progress.add(bytes);
            }));
        }
        assertEquals(0, concurrent.getCount());
        assertEquals(DATA.length, served.get());
        assertEquals(0L, progress.get(0).longValue());
        assertEquals(DATA.length, progress.get(progress.size() - 1).longValue());
        complete(part, DATA);
    }

    @Test public void truncatedResponseResumesOnlyMissingBytesFromAnotherMirror() throws Exception {
        File part = temporary.newFile();
        AtomicBoolean truncated = new AtomicBoolean();
        try (Server first = new Server()) {
            first.handler.set(request -> {
                if (start(request) >= 7 * MIB) {
                    if (truncated.getAndSet(true)) return unavailable();
                    Reply response = range(request, DATA);
                    // Advertise the complete interval, but drop the connection halfway through it.
                    response.body = Arrays.copyOf(response.body, response.body.length / 2);
                    return response;
                }
                return range(request, DATA);
            });
            try {
                get(part, first, DATA, null);
                fail("Short HTTP body must not finish the transfer");
            } catch (IOException expected) {
                assertTrue(truncated.get());
            }
        }
        resume(part);
    }

    private static long resume(File part) throws Exception {
        AtomicLong served = new AtomicLong();
        AtomicLong initial = new AtomicLong(-1);
        try (Server mirror = new Server()) {
            mirror.handler.set(request -> {
                Reply response = range(request, DATA);
                served.addAndGet(response.body.length);
                return response;
            });
            long transferred = get(part, mirror, DATA,
                    (bytes, total) -> initial.compareAndSet(-1, bytes));
            assertTrue(initial.get() > 0 && initial.get() < DATA.length);
            assertEquals(DATA.length - initial.get(), served.get());
            assertEquals(served.get(), transferred);
        }
        complete(part, DATA);
        return initial.get();
    }

    @Test public void cancellingViaProgressLeavesAResumableCheckpoint() throws Exception {
        File part = temporary.newFile();
        CountDownLatch cancelled = new CountDownLatch(1);
        try (Server server = new Server()) {
            server.handler.set(request -> {
                if (start(request) >= 3 * MIB) {
                    await(cancelled);
                    return unavailable();
                }
                return range(request, DATA);
            });
            try {
                get(part, server, DATA, (bytes, total) -> {
                    if (bytes >= MIB) {
                        cancelled.countDown();
                        throw new CancellationException("pause");
                    }
                });
                fail("Progress cancellation was ignored");
            } catch (CancellationException expected) {
                assertEquals(0, cancelled.getCount());
            }
        }
        resume(part);
    }

    @Test public void interruptedCallerKeepsInterruptAndMakesNoRequest() throws Exception {
        File part = temporary.newFile();
        AtomicInteger requests = new AtomicInteger();
        try (Server server = new Server()) {
            server.handler.set(request -> {
                requests.incrementAndGet();
                return range(request, DATA);
            });
            Thread.currentThread().interrupt();
            try {
                get(part, server, DATA, null);
                fail("Download ignored an interrupted caller");
            } catch (CancellationException expected) {
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
        }
        assertEquals(0, requests.get());
        assertEquals(0, part.length());
    }

    private static void leaveGap(File part) throws Exception {
        CountDownLatch outOfOrder = new CountDownLatch(1);
        try (Server first = new Server()) {
            first.handler.set(request -> {
                if (start(request) == MIB) {
                    await(outOfOrder);
                    return unavailable();
                }
                return range(request, DATA);
            });
            try {
                get(part, first, DATA, (bytes, total) -> {
                    if (bytes >= 2 * MIB) outOfOrder.countDown();
                });
                fail("Broken range unexpectedly succeeded");
            } catch (IOException expected) {
                assertEquals(0, outOfOrder.getCount());
            }
        }
    }

    @Test public void sameDigestReusesOutOfOrderChunksBeyondAGap() throws Exception {
        File part = temporary.newFile();
        leaveGap(part);
        assertTrue(part.length() <= MIB);
        assertTrue(resume(part) >= 2 * MIB);
    }

    @Test public void newDigestIgnoresOutOfOrderChunksWithTheSameSize() throws Exception {
        File part = temporary.newFile();
        leaveGap(part);
        // The caller owns the contiguous prefix and discards it on a manifest change.
        Files.deleteIfExists(part.toPath());
        byte[] changed = fixture(1878);
        try (Server second = new Server()) {
            second.handler.set(request -> range(request, changed));
            assertEquals(changed.length, get(part, second, changed, null));
        }
        complete(part, changed);
    }

    @Test public void ignoredRangeConsumesOneFullBodyWithoutAppendingItToThePrefix() throws Exception {
        File part = temporary.newFile();
        Files.write(part.toPath(), Arrays.copyOf(DATA, MIB / 2));
        AtomicInteger requests = new AtomicInteger();
        try (Server server = new Server()) {
            server.handler.set(request -> {
                requests.incrementAndGet();
                return new Reply(DATA);
            });
            get(part, server, DATA, null);
        }
        assertEquals(1, requests.get());
        complete(part, DATA);
    }

    @Test public void invalidRangeAndServerErrorsNeverPublishData() throws Exception {
        for (String invalid : new String[] {null, "bytes 1-1048575/" + DATA.length,
                "bytes 0-1048576/" + DATA.length, "bytes 0-1048575/12345678", "503"}) {
            File part = temporary.newFile();
            try (Server server = new Server()) {
                server.handler.set(request -> {
                    if ("503".equals(invalid)) return unavailable();
                    Reply response = range(request, DATA);
                    response.contentRange = invalid;
                    return response;
                });
                try {
                    get(part, server, DATA, null);
                    fail("Accepted invalid range or error: " + invalid);
                } catch (IOException expected) {
                    assertEquals(0, part.length());
                }
            }
        }
    }
}
