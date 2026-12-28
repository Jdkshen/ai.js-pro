package org.autojs.source.engine.android;

import org.json.JSONObject;
import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public class NodeResultPayloadTest {
    @Test public void oversizedFailurePreservesIdentityAndValidUnicode() throws Exception {
        char[] text = new char[610000];
        Arrays.fill(text, 'Z');
        text[8190] = Character.highSurrogate(0x1F525);
        text[8191] = Character.lowSurrogate(0x1F525);
        JSONObject out = new JSONObject(NodeResultPayload.encode(new JSONObject()
                .put("id", "run").put("status", "SCRIPT_ERROR").put("message", new String(text))));
        assertTrue(out.getBoolean("messageTruncated"));
        assertEquals(8191, out.getString("message").length());
        assertEquals("run", out.getString("id"));
        assertEquals("SCRIPT_ERROR", out.getString("status"));
    }

    @Test public void escapedLogsCannotCrowdOutTheTerminalReply() throws Exception {
        JSONObject job = new JSONObject().put("status","CANCELLED").put("cancelled",true)
                .put("success", false).put("id","slot-id").put("exitCode",1);
        assertEquals(job.toString(), NodeResultPayload.encode(job));
        job.put("logs", new String(new char[80000]));
        JSONObject out = new JSONObject(NodeResultPayload.encode(job));
        assertTrue(out.getBoolean("payloadTruncated"));
        assertFalse(out.has("logs"));
        assertFalse(out.getBoolean("success"));
        assertEquals("slot-id", out.getString("id"));
        assertTrue(out.getBoolean("cancelled"));
        assertEquals(1, out.getInt("exitCode"));
    }
}
