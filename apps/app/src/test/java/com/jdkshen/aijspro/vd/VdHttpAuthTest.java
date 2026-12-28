package com.jdkshen.aijspro.vd;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** JVM tests for the 17802 loopback HTTP request boundary (SEC-01). */
public class VdHttpAuthTest {
    private static final String TOKEN =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String ZEROES =
            "0000000000000000000000000000000000000000000000000000000000000000";
    private static final int PORT = 17802;

    private static String head(String requestLine, String... headers) {
        StringBuilder out = new StringBuilder(requestLine).append("\r\n");
        for (String header : headers) out.append(header).append("\r\n");
        return out.append("\r\n").toString();
    }

    private static String authorizedHead() {
        return head("GET /status HTTP/1.1", "Host: 127.0.0.1:" + PORT, "X-VD-Token: " + TOKEN);
    }

    private static void rejects(int status, String code, String requestHead) {
        try {
            VdHttpAuth.parse(requestHead, PORT, TOKEN);
            fail("expected reject " + status + " " + code);
        } catch (VdHttpAuth.Rejected rejected) {
            assertEquals(status, rejected.status);
            assertEquals(code, rejected.code);
        }
    }

    @Test public void tokensAreRandomHexAndComparedExactly() {
        String first = VdHttpAuth.newToken();
        String second = VdHttpAuth.newToken();
        assertEquals(64, first.length());
        assertTrue(first.matches("[0-9a-f]{64}"));
        assertFalse(first.equals(second));
        assertTrue(VdHttpAuth.matches(TOKEN, TOKEN));
        assertFalse(VdHttpAuth.matches(TOKEN, TOKEN.toUpperCase()));
        assertFalse(VdHttpAuth.matches(TOKEN, TOKEN.substring(1)));
        assertFalse(VdHttpAuth.matches(null, TOKEN));
        assertFalse(VdHttpAuth.matches(TOKEN, null));
        assertFalse(VdHttpAuth.matches(TOKEN, ""));
    }

    @Test public void acceptsAuthenticatedLoopbackRequests() throws Exception {
        VdHttpAuth.Request request = VdHttpAuth.parse(authorizedHead(), PORT, TOKEN);
        assertEquals("GET", request.method);
        assertEquals("/status", request.path);
        assertEquals(0, request.contentLength);

        String post = head("POST /input/tap HTTP/1.1", "Host: localhost:" + PORT,
                "x-vd-token: " + TOKEN, "Content-Type: application/json", "Content-Length: 7");
        VdHttpAuth.Request typed = VdHttpAuth.parse(post, PORT, TOKEN);
        assertEquals("POST", typed.method);
        assertEquals("/input/tap", typed.path);
        assertEquals(7, typed.contentLength);

        // Host without a port is legal for HTTP/1.1 loopback clients.
        VdHttpAuth.Request bare = VdHttpAuth.parse(
                head("GET /shot HTTP/1.1", "Host: 127.0.0.1", "X-VD-Token: " + TOKEN), PORT, TOKEN);
        assertEquals("/shot", bare.path);
    }

    @Test public void rejectsRequestsWithoutOrWithWrongToken() {
        rejects(401, "missing-token",
                head("GET /shot HTTP/1.1", "Host: 127.0.0.1:" + PORT));
        rejects(403, "invalid-token",
                head("GET /shot HTTP/1.1", "Host: 127.0.0.1:" + PORT, "X-VD-Token: " + ZEROES));
        rejects(403, "invalid-token",
                head("POST /input/tap HTTP/1.1", "Host: 127.0.0.1:" + PORT,
                        "X-VD-Token: " + TOKEN.substring(0, 32)));
        // Fail closed when the service has no token configured (e.g. internal-ADB path).
        try {
            VdHttpAuth.parse(authorizedHead(), PORT, null);
            fail("an unconfigured token must reject every request");
        } catch (VdHttpAuth.Rejected rejected) {
            assertEquals(403, rejected.status);
            assertEquals("invalid-token", rejected.code);
        }
    }

    @Test public void rejectsBrowserOriginEvenWithAValidToken() {
        rejects(403, "origin-not-allowed", head("GET /display/stop HTTP/1.1",
                "Host: 127.0.0.1:" + PORT, "X-VD-Token: " + TOKEN, "Origin: http://evil.example"));
        rejects(403, "origin-not-allowed", head("GET /shot HTTP/1.1",
                "Host: 127.0.0.1:" + PORT, "X-VD-Token: " + TOKEN, "Origin: null"));
        rejects(403, "origin-not-allowed", head("GET /shot HTTP/1.1",
                "Host: 127.0.0.1:" + PORT, "X-VD-Token: " + TOKEN, "Origin: http://127.0.0.1:" + PORT));
    }

    @Test public void requiresALoopbackHostOnTheListeningPort() {
        rejects(403, "host-not-allowed", head("GET /shot HTTP/1.1", "X-VD-Token: " + TOKEN));
        rejects(403, "host-not-allowed", head("GET /shot HTTP/1.1",
                "Host: evil.example:" + PORT, "X-VD-Token: " + TOKEN));
        rejects(403, "host-not-allowed", head("GET /shot HTTP/1.1",
                "Host: 127.0.0.1:17803", "X-VD-Token: " + TOKEN));
        rejects(403, "host-not-allowed", head("GET /shot HTTP/1.1",
                "Host: 127.0.0.1.evil.example:" + PORT, "X-VD-Token: " + TOKEN));
        rejects(403, "host-not-allowed", head("GET /shot HTTP/1.1",
                "Host: [::1]:" + PORT, "X-VD-Token: " + TOKEN));
        assertTrue(VdHttpAuth.isLoopbackHost("LOCALHOST:" + PORT, PORT));
        assertFalse(VdHttpAuth.isLoopbackHost("localhost:17801", PORT));
    }

    @Test public void rejectsOversizedOrAmbiguousBodiesBeforeReading() {
        rejects(413, "body-too-large", head("POST /input/tap HTTP/1.1",
                "Host: 127.0.0.1:" + PORT, "X-VD-Token: " + TOKEN,
                "Content-Length: " + (VdHttpAuth.MAX_BODY_BYTES + 1)));
        // The exact cap stays accepted (the body itself is never read by parse).
        try {
            assertEquals(VdHttpAuth.MAX_BODY_BYTES, VdHttpAuth.parse(head("POST /input/tap HTTP/1.1",
                    "Host: 127.0.0.1:" + PORT, "X-VD-Token: " + TOKEN,
                    "Content-Length: " + VdHttpAuth.MAX_BODY_BYTES), PORT, TOKEN).contentLength);
        } catch (VdHttpAuth.Rejected rejected) {
            fail("body at the cap must be allowed through parse: " + rejected.code);
        }
        rejects(400, "bad-content-length", head("POST /input/tap HTTP/1.1",
                "Host: 127.0.0.1:" + PORT, "X-VD-Token: " + TOKEN, "Content-Length: -1"));
        rejects(400, "bad-content-length", head("POST /input/tap HTTP/1.1",
                "Host: 127.0.0.1:" + PORT, "X-VD-Token: " + TOKEN, "Content-Length: nope"));
        rejects(400, "conflicting-content-length", head("POST /input/tap HTTP/1.1",
                "Host: 127.0.0.1:" + PORT, "X-VD-Token: " + TOKEN,
                "Content-Length: 2", "Content-Length: 7"));
        rejects(400, "chunked-not-supported", head("POST /input/tap HTTP/1.1",
                "Host: 127.0.0.1:" + PORT, "X-VD-Token: " + TOKEN, "Transfer-Encoding: chunked"));
    }

    @Test public void rejectsMalformedAndDuplicateHeaders() {
        rejects(400, "bad-request-line", head("junk"));
        rejects(405, "method-not-allowed", head("DELETE /status HTTP/1.1",
                "Host: 127.0.0.1:" + PORT, "X-VD-Token: " + TOKEN));
        rejects(400, "bad-target", head("GET http://127.0.0.1:" + PORT + "/status HTTP/1.1",
                "Host: 127.0.0.1:" + PORT, "X-VD-Token: " + TOKEN));
        rejects(400, "obsolete-fold", head("GET /status HTTP/1.1",
                "Host: 127.0.0.1:" + PORT, " X-VD-Token: " + TOKEN));
        rejects(400, "bad-header", head("GET /status HTTP/1.1",
                "Host: 127.0.0.1:" + PORT, "X-VD-Token: " + TOKEN, "Broken"));
        rejects(400, "duplicate-token", head("GET /status HTTP/1.1",
                "Host: 127.0.0.1:" + PORT, "X-VD-Token: " + TOKEN, "X-VD-Token: " + TOKEN));
        rejects(400, "duplicate-host", head("GET /status HTTP/1.1",
                "Host: 127.0.0.1:" + PORT, "Host: 127.0.0.1:" + PORT, "X-VD-Token: " + TOKEN));
    }

    @Test public void readHeadIsBoundedAndStopsAtTheTerminator() throws Exception {
        byte[] wire = "GET / HTTP/1.1\r\n\r\nbody".getBytes(StandardCharsets.UTF_8);
        ByteArrayInputStream in = new ByteArrayInputStream(wire);
        assertEquals("GET / HTTP/1.1\r\n\r\n", VdHttpAuth.readHead(in));
        assertEquals('b', in.read());

        StringBuilder huge = new StringBuilder("GET / HTTP/1.1\r\n");
        while (huge.length() <= VdHttpAuth.MAX_HEADER_BYTES + 64) huge.append('a');
        try {
            VdHttpAuth.readHead(new ByteArrayInputStream(huge.toString().getBytes(StandardCharsets.UTF_8)));
            fail("oversized header must be rejected");
        } catch (VdHttpAuth.Rejected rejected) {
            assertEquals(431, rejected.status);
            assertEquals("headers-too-large", rejected.code);
        }
        try {
            VdHttpAuth.readHead(new ByteArrayInputStream("GET / HTTP/1.1\r\n".getBytes(StandardCharsets.UTF_8)));
            fail("EOF before the blank line must be rejected");
        } catch (VdHttpAuth.Rejected rejected) {
            assertEquals(400, rejected.status);
            assertEquals("incomplete-request", rejected.code);
        }
    }

    @Test public void readBodyRequiresExactlyTheDeclaredLength() throws Exception {
        ByteArrayInputStream in = new ByteArrayInputStream("{\"x\":1}".getBytes(StandardCharsets.UTF_8));
        assertEquals("{\"x\":1}", new String(VdHttpAuth.readBody(in, 7), StandardCharsets.UTF_8));
        try {
            VdHttpAuth.readBody(new ByteArrayInputStream("abc".getBytes(StandardCharsets.UTF_8)), 7);
            fail("short body must be rejected");
        } catch (VdHttpAuth.Rejected rejected) {
            assertEquals(400, rejected.status);
            assertEquals("incomplete-body", rejected.code);
        }
    }
}
