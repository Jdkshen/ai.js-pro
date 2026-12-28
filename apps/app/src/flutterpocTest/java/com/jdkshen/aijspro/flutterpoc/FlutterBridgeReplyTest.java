package com.jdkshen.aijspro.flutterpoc;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class FlutterBridgeReplyTest {
    @Test public void saturatedReaderRejectsBeforeExecutionAndKeepsLegacyMessage() throws Exception {
        ThreadPoolExecutor reader = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(1));
        CountDownLatch release = new CountDownLatch(1);
        List<String> replies = new ArrayList<>();
        try {
            reader.execute(() -> {
                try { release.await(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            reader.execute(() -> { });
            FlutterBridgeReply.submit(reader, () -> replies.add("executed"), replies::add);
            assertEquals(1, replies.size());
            JSONObject error = new JSONObject(replies.get(0));
            assertFalse(error.getBoolean("ok"));
            assertTrue(error.getBoolean("retryable"));
            assertTrue(error.getLong("retryAfterMs") > 0);
            assertEquals("BRIDGE_BUSY", error.getString("errorCode"));
            assertEquals(error.getString("error"), error.getString("message"));
            assertFalse(error.toString().contains("ThreadPoolExecutor"));
        } finally {
            release.countDown();
            reader.shutdown();
            assertTrue(reader.awaitTermination(5, TimeUnit.SECONDS));
        }
        assertEquals(1, replies.size());
    }

    @Test public void destroyedChannelDoesNotLeakReplyToReplacement() {
        List<String> delivered = new ArrayList<>();
        FlutterBridgeReply old = new FlutterBridgeReply();
        FlutterBridgeReply current = new FlutterBridgeReply();
        assertFalse(old.deliver(() -> false, delivered::add, "stale"));
        assertFalse(old.deliver(() -> true, delivered::add, "late"));
        assertTrue(current.deliver(() -> true, delivered::add, "ok"));
        assertFalse(current.deliver(() -> true, delivered::add, "duplicate"));
        assertEquals(java.util.Collections.singletonList("ok"), delivered);
    }
}
