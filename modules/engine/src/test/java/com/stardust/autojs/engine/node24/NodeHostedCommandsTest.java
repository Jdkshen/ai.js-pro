package com.stardust.autojs.engine.node24;

import org.json.JSONObject;
import org.junit.Test;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class NodeHostedCommandsTest {
    private static final String OK = "{\"ok\":true,\"data\":{\"hosted\":true}}";
    private static String ticket() { return UUID.randomUUID().toString(); }

    private static void reject(Runnable task) {
        try {
            task.run();
            fail("Expected invalid launch");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    private static void error(String json, String expected, boolean uncertain) throws Exception {
        JSONObject reply = new JSONObject(json);
        assertFalse(reply.getBoolean("ok"));
        assertEquals(expected, reply.getJSONObject("error").getString("code"));
        assertEquals(uncertain, reply.getBoolean("unknownOutcome"));
    }

    @Test public void onlyExplicitPooledUiSessionsMayOptIn() {
        String token = ticket();
        assertNull(NodeHostedCommands.requested(null, null, false, false));
        assertEquals(token, NodeHostedCommands.requested("1", token, true, true));
        reject(() -> NodeHostedCommands.requested(null, token, true, true));
        reject(() -> NodeHostedCommands.requested("1", null, true, true));
        reject(() -> NodeHostedCommands.requested("1", "1-2-3-4-5", true, true));
        reject(() -> NodeHostedCommands.requested("1", token, true, false));
        reject(() -> NodeHostedCommands.requested("1", token, false, true));
    }

    @Test public void waitsForMatchingAcknowledgementAndForwardsOneExactRequest() throws Exception {
        String token = ticket();
        AtomicInteger calls = new AtomicInteger();
        String json = "{\"action\":\"query\",\"text\":\"业务状态\"}";
        NodeHostedCommands.Channel channel = (id, key, data, timeout) -> {
            assertEquals("selected", id);
            assertEquals(token, key);
            assertEquals(json, data);
            assertTrue(timeout > 0 && timeout <= 30000);
            calls.incrementAndGet();
            return OK;
        };
        CountDownLatch started = new CountDownLatch(1);
        FutureTask<String> answer = new FutureTask<>(() -> {
            started.countDown();
            return NodeHostedCommands.callWorker(token, json, Long.MAX_VALUE);
        });
        new Thread(answer).start();
        assertTrue(started.await(2, TimeUnit.SECONDS));
        try (NodeHostedCommands.Route ignored = NodeHostedCommands.bind(token, "selected", channel)) {
            NodeHostedCommands.ready(token, "wrong", channel);
            NodeHostedCommands.ready(token, "selected", (id, key, data, timeout) -> OK);
            assertFalse(NodeHostedCommands.alive(token));
            assertEquals(0, calls.get());
            NodeHostedCommands.ready(token, "selected", channel);
            assertTrue(NodeHostedCommands.alive(token));
            assertEquals(OK, answer.get(2, TimeUnit.SECONDS));
            assertEquals(1, calls.get());
        }
        assertFalse(NodeHostedCommands.alive(token));
    }

    @Test public void duplicateOrLateRegistrationNeverReplacesAnotherExecution() {
        String token = ticket();
        NodeHostedCommands.Channel channel = (id, key, data, timeout) -> OK;
        NodeHostedCommands.Route first = NodeHostedCommands.bind(token, "one", channel);
        try {
            NodeHostedCommands.bind(token, "two", channel);
            fail("Overwrote an active session");
        } catch (IllegalStateException expected) {
            assertNotNull(expected.getMessage());
        } finally {
            first.close();
        }
        try (NodeHostedCommands.Route ignored = NodeHostedCommands.bind(token, "two", channel)) {
            NodeHostedCommands.ready(token, "one", channel);
            assertFalse(NodeHostedCommands.alive(token));
            NodeHostedCommands.ready(token, "two", channel);
            first.close();
            assertTrue(NodeHostedCommands.alive(token));
        }
    }

    @Test public void timeoutAndSizeLimitPreventDispatch() throws Exception {
        String token = ticket();
        AtomicInteger calls = new AtomicInteger();
        String large = new String(new char[NodeHostedCommands.MAX_CHARS + 1]);
        NodeHostedCommands.Channel channel = (id,key,json,timeout) -> {
            calls.incrementAndGet();
            return large;
        };
        try (NodeHostedCommands.Route ignored = NodeHostedCommands.bind(token, "one", channel)) {
            error(NodeHostedCommands.callWorker(token, "{}", 1), "VIEWHOST_TIMEOUT", false);
            NodeHostedCommands.ready(token, "one", channel);
            error(NodeHostedCommands.callWorker(token, "{}", -1), "VIEWHOST_TIMEOUT", false);
            error(NodeHostedCommands.callWorker(token, large, 80), "VIEWHOST_REQUEST_SIZE", false);
            assertEquals(0, calls.get());
            error(NodeHostedCommands.callWorker(token, "{}", 80), "VIEWHOST_RESPONSE_SIZE", true);
            assertEquals(1, calls.get());
        }
    }

    @Test public void disconnectedTransportNeverRetriesOrReportsSuccess() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        String token = ticket();
        NodeHostedCommands.Channel channel = (id, key, json, timeout) -> {
            calls.incrementAndGet();
            throw new java.io.IOException();
        };
        try (NodeHostedCommands.Route ignored = NodeHostedCommands.bind(token, "one", channel)) {
            NodeHostedCommands.ready(token, "one", channel);
            error(NodeHostedCommands.callWorker(token, "{}", 2000), "VIEWHOST_DISCONNECTED", true);
            assertEquals(1, calls.get());
        }
    }

    @Test public void interruptionBeforeLaunchPreservesThreadFlagAndNoMutation() throws Exception {
        String token = ticket();
        try {
            Thread.currentThread().interrupt();
            String result = NodeHostedCommands.callWorker(token, "{}", 15000);
            assertTrue(Thread.currentThread().isInterrupted());
            error(result, "VIEWHOST_INTERRUPTED", false);
        } finally {
            Thread.interrupted();
        }
    }
}
