package com.jdkshen.aijspro.flutterpoc;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import static org.junit.Assert.*;

public class FlutterBridgeProtocolTest {
    private final FlutterBridgeProtocol protocol = new FlutterBridgeProtocol();
    private final List<String> delivered = new ArrayList<>();
    private final List<FlutterBridgeProtocol.Call> jobs = new ArrayList<>();

    private JSONObject last() throws Exception { return new JSONObject(delivered.get(delivered.size() - 1)); }

    private void send(String frame) {
        protocol.handle(frame, delivered::add, (request, call) -> jobs.add(call));
    }

    private String session() throws Exception {
        protocol.handle("{\"method\":\"bootstrap\",\"bridgeMaxProtocol\":2}", delivered::add,
                (request, call) -> call.reply(call.json(new JSONObject(), null)));
        JSONObject data = last().getJSONObject("data");
        assertEquals(2, data.getInt("bridgeProtocol"));
        assertEquals(19, data.getJSONArray("bridgeMethods").length());
        delivered.clear();
        return data.getString("bridgeSession") + ".";
    }

    private String frame(String id, String method, JSONObject args) throws Exception {
        return new JSONObject().put("bridgeProtocol", 2).put("requestId", id).put("method", method)
                .put("args", args).toString();
    }

    @Test public void v1KeepsEnvelopeAndV2EchoesNullDataAndStructuredErrors() throws Exception {
        send("{\"method\":\"appearance\"}");
        jobs.get(0).reply(jobs.get(0).json(new JSONObject(), null));
        assertEquals(0, last().getJSONObject("data").length());
        assertFalse(last().has("requestId"));
        send("{\"method\":\"list\"}");
        jobs.get(1).reply(jobs.get(1).json(null, new IllegalArgumentException("path")));
        assertEquals(2, last().length());
        assertEquals("path", last().getString("error"));
        String prefix = session();
        send(frame(prefix + 1, "tasks", new JSONObject()));
        FlutterBridgeProtocol.Call first = jobs.get(2);
        assertTrue(first.reply(first.json(null, null)));
        assertTrue(last().has("data"));
        assertTrue(last().isNull("data"));
        assertEquals(prefix + 1, last().getString("requestId"));
        send(frame(prefix + 2, "projectBuild", new JSONObject().put("path", "/p")));
        FlutterBridgeProtocol.Call second = jobs.get(3);
        second.reply(second.json(null, new SecurityException("permission")));
        assertEquals("BRIDGE_PERMISSION_DENIED", last().getString("errorCode"));
        assertTrue(last().getBoolean("unknownOutcome"));
        assertFalse(last().getBoolean("retryable"));
    }

    @Test public void writesAreNeverReplayedAndOnlyQueueRejectionIsSafeToRetry() throws Exception {
        String prefix = session();
        String request = frame(prefix + 1, "run", new JSONObject().put("path", "main.js"));
        send(request);
        send(request);
        assertEquals("BRIDGE_DUPLICATE", last().getString("errorCode"));
        jobs.get(0).reply(jobs.get(0).json(true, null));
        send(request);
        assertEquals("BRIDGE_DUPLICATE", last().getString("errorCode"));
        assertTrue(last().getBoolean("unknownOutcome"));
        assertEquals(1, jobs.size());
        send(frame(prefix + 2, "tasks", new JSONObject()));
        jobs.get(1).rejected("legacy");
        assertEquals("BRIDGE_BUSY", last().getString("errorCode"));
        assertTrue(last().getBoolean("retryable"));
        assertFalse(last().getBoolean("unknownOutcome"));
    }

    @Test public void detachingInvalidatesEvenLegacyShareBeforeOpeningUi() {
        send("{\"method\":\"projectBuildShare\",\"args\":{\"id\":\"job\"}}");
        assertTrue(jobs.get(0).active());
        protocol.close();
        assertFalse(jobs.get(0).active());
    }

    @Test public void commonFlutterFixturesRoundTripOnceAcrossTheChannel() throws Exception {
        java.nio.file.Path path = java.nio.file.Paths.get("flutter-ui/test/fixtures/bridge_v2.json");
        if (!java.nio.file.Files.exists(path)) path = java.nio.file.Paths.get("../..").resolve(path);
        org.json.JSONArray samples = new org.json.JSONArray(new String(java.nio.file.Files.readAllBytes(path),
                java.nio.charset.StandardCharsets.UTF_8));
        String prefix = session();
        for (int i = 0; i < samples.length(); i++) {
            JSONObject sample = samples.getJSONObject(i);
            String id = prefix + (i + 1);
            String request = frame(id, sample.getString("method"), sample.getJSONObject("args"));
            send(request);
            assertEquals(i + 1, jobs.size());
            FlutterBridgeProtocol.Call call = jobs.get(i);
            assertTrue(call.reply(call.json(sample.get("data"), null)));
            assertEquals(id, last().getString("requestId"));
            assertEquals(sample.get("data").toString(), last().get("data").toString());
            send(request);
            assertEquals("BRIDGE_DUPLICATE", last().getString("errorCode"));
            assertEquals(i + 1, jobs.size());
        }
    }

    @Test public void invalidFramesNeverExecute() throws Exception {
        String prefix = session();
        send("{\"method\":\"run\",\"bridgeProtocol\":2}");
        assertEquals("BRIDGE_INVALID_ARGUMENT", last().getString("errorCode"));
        send(frame(prefix + 1, "stopTasks", new JSONObject()));
        assertEquals("BRIDGE_INVALID_ARGUMENT", last().getString("errorCode"));
        send(frame(prefix + 2, "run", new JSONObject()));
        send(frame(prefix + 3, "projectBuild", new JSONObject().put("path", false)));
        send(frame(prefix + 4, "cancelTask", new JSONObject().put("token", " ")));
        send(frame(prefix + 5, "unknown", new JSONObject()));
        send(frame("old-session.1", "tasks", new JSONObject()));
        assertEquals("BRIDGE_SESSION", last().getString("errorCode"));
        assertTrue(jobs.isEmpty());
    }

    @Test public void cancelDoesNotStopAnyJobOrReplyToANewPage() throws Exception {
        String prefix = session();
        send(frame(prefix + 1, "run", new JSONObject().put("path","app.js")));
        send(frame(prefix + 2, "logs", new JSONObject()));
        JSONObject args = new JSONObject().put("requestId", prefix + 1);
        send(frame(prefix + 3, "cancelBridgeWait", args));
        assertEquals(2, jobs.size());
        assertEquals("BRIDGE_CANCELLED", new JSONObject(delivered.get(0)).getString("errorCode"));
        assertTrue(last().getBoolean("data"));
        assertFalse(jobs.get(0).reply(jobs.get(0).json(true, null)));
        send(frame(prefix + 4, "cancelBridgeWait", args));
        assertFalse(last().getBoolean("data"));
        assertTrue(jobs.get(1).reply(jobs.get(1).json("current", null)));
        assertEquals("current", last().getString("data"));
        send(frame(prefix + 5, "tasks", new JSONObject()));
        protocol.close();
        assertFalse(jobs.get(2).reply(jobs.get(2).json(true, null)));
        FlutterBridgeProtocol replacement = new FlutterBridgeProtocol();
        replacement.handle(frame(prefix + 6, "run", new JSONObject().put("path", "main.js")),
                delivered::add, (request, call) -> fail("stale request was replayed"));
        assertEquals("BRIDGE_SESSION", last().getString("errorCode"));
    }

    @Test public void pagingAndArtifactChecksDoNotCoerceStringsOrRunPartialMutations() throws Exception {
        String prefix = session();
        JSONObject artifact = new JSONObject().put("path", "/p").put("id", "job")
                .put("action", "archive").put("expectedSha256", "digest").put("expectedStage", "trial");
        send(frame(prefix + 1, "projectBuildUpdate", artifact));
        assertEquals("BRIDGE_INVALID_ARGUMENT", last().getString("errorCode"));
        assertFalse(last().getBoolean("unknownOutcome"));
        send(frame(prefix + 2, "projectBuildUpdate", artifact.put("expectedArchived", "false")));
        send(frame(prefix + 3, "projectBuild", new JSONObject().put("path", "/p").put("compileSource", "true")));
        send(frame(prefix + 4, "logs", new JSONObject().put("window", 35.5)));
        send(frame(prefix + 5, "liveLogs", new JSONObject().put("textOnly", "true")));
        assertTrue(jobs.isEmpty());
        send(frame(prefix + 6, "projectBuildUpdate", artifact.put("expectedArchived", false)));
        send(frame(prefix + 7, "liveLogs", new JSONObject().put("textOnly", true).put("since", 3000000000L)));
        send(frame(prefix + 8, "list", new JSONObject().put("owner", "scripts")));
        assertEquals(3, jobs.size());
    }

    @Test public void racingCompletionAndCancellationProduceOneReplyEach() throws Exception {
        String prefix = session();
        for (int i = 0; i < 30; i++) {
            List<String> responses = java.util.Collections.synchronizedList(new ArrayList<>());
            String id = prefix + (2*i + 1);
            protocol.handle(frame(id, "tasks", new JSONObject()), responses::add, (req, call) -> jobs.add(call));
            FlutterBridgeProtocol.Call job = jobs.get(i);
            CountDownLatch start = new CountDownLatch(1);
            Thread worker = new Thread(() -> {
                try { start.await(); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                job.reply(job.json(true, null));
            });
            worker.start();
            start.countDown();
            protocol.handle(frame(prefix + (2*i + 2), "cancelBridgeWait", new JSONObject().put("requestId", id)),
                    responses::add, (req, call) -> fail("cancel must bypass the worker queue"));
            worker.join(2000);
            assertFalse(worker.isAlive());
            assertEquals(2, responses.size());
            assertNotEquals(new JSONObject(responses.get(0)).getString("requestId"),
                    new JSONObject(responses.get(1)).getString("requestId"));
        }
    }
}
