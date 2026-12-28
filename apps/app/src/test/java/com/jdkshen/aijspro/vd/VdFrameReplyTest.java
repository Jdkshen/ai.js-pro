package com.jdkshen.aijspro.vd;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public final class VdFrameReplyTest {
    private final List<String> freed = Collections.synchronizedList(new ArrayList<>());
    private final VdFrameReply<String> replies = new VdFrameReply<>(freed::add);

    @Test public void localConsumerOwnsResultAndEmptyReplyIsSafe() {
        assertFalse(replies.active());
        assertEquals("local", replies.track("local"));
        try (VdFrameReply<String>.Scope ignored = replies.begin()) { assertTrue(replies.active()); }
        assertFalse(replies.active());
        assertTrue(freed.isEmpty());
    }

    @Test public void evictionAndJpegReplacementDoNotInvalidateAnInFlightTransfer() {
        VdFrameReply.Shared<String> pixels = new VdFrameReply.Shared<>("image", freed::add);
        VdFrameReply<Runnable> writes = new VdFrameReply<>(Runnable::run);
        pixels.retain(); // same pixels used by the last JPEG
        try (VdFrameReply<Runnable>.Scope scope = writes.begin()) {
            pixels.retain();
            writes.track(pixels::release);
            pixels.release(); // ROI change
            pixels.release(); // new JPEG
            assertTrue(freed.isEmpty());
        }
        assertEquals(Collections.singletonList("image"), freed);
        assertThrows(IllegalStateException.class, pixels::retain);
        assertThrows(IllegalStateException.class, pixels::release);
    }

    @Test public void lateTimeoutDoesNotInvalidateConcurrentReader() throws Exception {
        VdFrameReply.Shared<String> pixels = new VdFrameReply.Shared<>("pending", freed::add);
        pixels.retain();
        pixels.retain();
        FutureTask<Void> timedOut = new FutureTask<>(pixels::release, null);
        new Thread(timedOut).start();
        pixels.release(); // detach the reader
        timedOut.get(5, TimeUnit.SECONDS);
        assertTrue(freed.isEmpty());
        pixels.release();
        assertEquals(Collections.singletonList("pending"), freed);
    }

    @Test public void failureDuringParcelWriteReleasesExactlyOnce() {
        VdFrameReply<String>.Scope scope = replies.begin();
        assertThrows(IllegalStateException.class, () -> {
            try (VdFrameReply<String>.Scope ignored = scope) {
                assertEquals("remote", replies.track("remote"));
                assertTrue(freed.isEmpty());
                throw new IllegalStateException("reply failed");
            }
        });
        scope.close();
        replies.track("next local");
        assertEquals(Collections.singletonList("remote"), freed);
    }

    @Test public void nestedTransactionRestoresOuterSender() {
        try (VdFrameReply<String>.Scope outer = replies.begin()) {
            try (VdFrameReply<String>.Scope inner = replies.begin()) {
                replies.track("nested");
            }
            replies.track("outer");
            assertEquals(Collections.singletonList("nested"), freed);
        }
        assertEquals(Arrays.asList("nested", "outer"), freed);
    }

    @Test public void concurrentRepliesHaveIndependentLifetimes() throws Exception {
        try (VdFrameReply<String>.Scope first = replies.begin()) {
            replies.track("first");
            FutureTask<Void> other = new FutureTask<>(() -> {
                replies.track("local");
                try (VdFrameReply<String>.Scope second = replies.begin()) {
                    replies.track("second");
                }
                return null;
            });
            new Thread(other).start();
            other.get(5, TimeUnit.SECONDS);
            assertEquals(Collections.singletonList("second"), freed);
        }
        assertEquals(Arrays.asList("second", "first"), freed);
    }
}
