package com.stardust.autojs.core.image.capture;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class SelectImageRequestsTest {
    @Test public void deniedLaunchSettlesExactlyOnce() {
        AtomicInteger calls = new AtomicInteger();
        int id = SelectImageRequests.register((image, uri) -> {
            assertNull(image);
            assertNull(uri);
            calls.incrementAndGet();
        });
        SelectImageRequests.cancelPending(id);
        SelectImageRequests.cancelPending(id);
        assertNull(SelectImageRequests.resolve(id));
        assertEquals(1, calls.get());
    }

    @Test public void timeoutCannotStealClaimedRequestOrAnotherScript() {
        AtomicInteger calls = new AtomicInteger();
        int first = SelectImageRequests.register((image, uri) -> calls.incrementAndGet());
        int second = SelectImageRequests.register((image, uri) -> calls.addAndGet(10));
        try {
            SelectImageRequests.Handler owner = SelectImageRequests.resolve(first);
            assertNotNull(owner);
            SelectImageRequests.cancelPending(first);
            assertEquals(0, calls.get());
            owner.onPicked(null, null);
            assertEquals(1, calls.get());
            SelectImageRequests.cancelPending(second);
            assertEquals(11, calls.get());
        } finally {
            SelectImageRequests.discard(first);
            SelectImageRequests.discard(second);
        }
    }
}
