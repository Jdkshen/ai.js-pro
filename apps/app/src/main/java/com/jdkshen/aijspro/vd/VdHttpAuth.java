package com.jdkshen.aijspro.vd;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Locale;

/**
 * Request boundary for the legacy vd2 loopback HTTP endpoint (127.0.0.1:17802).
 *
 * The port is reachable from every app on the device, so a request must prove
 * possession of the per-service random token (delivered only over the existing
 * Binder status call) and must look like a direct loopback client. Origin-bearing
 * browser requests are rejected outright. The reader also enforces hard header
 * and body limits before anything is allocated from the peer's numbers, which
 * removes the pre-auth memory/DoS surface of the old unbounded parser.
 *
 * Deliberately pure Java (no android.*) so every reject path is covered by JVM
 * unit tests.
 */
final class VdHttpAuth {
    static final int MAX_HEADER_BYTES = 8 * 1024;
    static final int MAX_BODY_BYTES = 64 * 1024;
    static final int MAX_TARGET_LENGTH = 1024;
    static final String TOKEN_HEADER = "x-vd-token";

    static final int BAD_REQUEST = 400;
    static final int UNAUTHORIZED = 401;
    static final int FORBIDDEN = 403;
    static final int METHOD_NOT_ALLOWED = 405;
    static final int PAYLOAD_TOO_LARGE = 413;
    static final int HEADER_TOO_LARGE = 431;

    private VdHttpAuth() { }

    /** A rejected request, carrying the HTTP status the server should answer with. */
    static final class Rejected extends Exception {
        final int status;
        final String code;

        Rejected(int status, String code) {
            super(code);
            this.status = status;
            this.code = code;
        }
    }

    static final class Request {
        final String method;
        final String path;
        final int contentLength;

        Request(String method, String path, int contentLength) {
            this.method = method;
            this.path = path;
            this.contentLength = contentLength;
        }
    }

    /** 32 random bytes, hex encoded. Never reused across service instances. */
    static String newToken() {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        StringBuilder text = new StringBuilder(random.length * 2);
        for (byte b : random) text.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        return text.toString();
    }

    /** Compare SHA-256 digests so neither length nor prefix timing leaks the token. */
    static boolean matches(String expected, String provided) {
        if (expected == null || expected.isEmpty() || provided == null || provided.isEmpty()) return false;
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            return MessageDigest.isEqual(
                    sha.digest(expected.getBytes(StandardCharsets.UTF_8)),
                    sha.digest(provided.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            return false;
        }
    }

    /** Read up to the terminating blank line, refusing to buffer more than MAX_HEADER_BYTES. */
    static String readHead(InputStream in) throws IOException, Rejected {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int last = 0;
        while (last != 0x0d0a0d0a) {
            int c = in.read();
            if (c < 0) throw new Rejected(BAD_REQUEST, "incomplete-request");
            out.write(c);
            if (out.size() > MAX_HEADER_BYTES) throw new Rejected(HEADER_TOO_LARGE, "headers-too-large");
            last = (last << 8) | c;
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /**
     * Validate the request line, Host/Origin and token before any body is read.
     * A missing token is 401; a wrong token is 403 (kept distinct for logs/tests).
     */
    static Request parse(String head, int port, String expectedToken) throws Rejected {
        if (head == null) throw new Rejected(BAD_REQUEST, "bad-request");
        String[] lines = head.split("\r\n", -1);
        if (lines.length == 0) throw new Rejected(BAD_REQUEST, "bad-request-line");
        String[] first = lines[0].split(" ", -1);
        if (first.length != 3 || first[0].isEmpty() || first[1].isEmpty() || first[2].isEmpty())
            throw new Rejected(BAD_REQUEST, "bad-request-line");
        String method = first[0];
        if (!"GET".equals(method) && !"POST".equals(method))
            throw new Rejected(METHOD_NOT_ALLOWED, "method-not-allowed");
        String target = first[1];
        if (target.length() > MAX_TARGET_LENGTH || !target.startsWith("/"))
            throw new Rejected(BAD_REQUEST, "bad-target");
        if (!first[2].startsWith("HTTP/1.")) throw new Rejected(BAD_REQUEST, "bad-version");

        String host = null;
        String origin = null;
        String token = null;
        int contentLength = -1;
        boolean chunked = false;
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if (line.isEmpty()) break;
            if (line.charAt(0) == ' ' || line.charAt(0) == '\t')
                throw new Rejected(BAD_REQUEST, "obsolete-fold");
            int colon = line.indexOf(':');
            if (colon <= 0) throw new Rejected(BAD_REQUEST, "bad-header");
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            if ("host".equals(name)) {
                if (host != null) throw new Rejected(BAD_REQUEST, "duplicate-host");
                host = value;
            } else if ("origin".equals(name)) {
                if (origin != null) throw new Rejected(BAD_REQUEST, "duplicate-origin");
                origin = value;
            } else if (TOKEN_HEADER.equals(name)) {
                if (token != null) throw new Rejected(BAD_REQUEST, "duplicate-token");
                token = value;
            } else if ("content-length".equals(name)) {
                int parsed;
                try { parsed = Integer.parseInt(value); }
                catch (NumberFormatException invalid) { throw new Rejected(BAD_REQUEST, "bad-content-length"); }
                if (parsed < 0) throw new Rejected(BAD_REQUEST, "bad-content-length");
                if (contentLength >= 0 && contentLength != parsed)
                    throw new Rejected(BAD_REQUEST, "conflicting-content-length");
                contentLength = parsed;
            } else if ("transfer-encoding".equals(name)) {
                chunked = true;
            }
        }
        // A browser page can issue GETs without reading responses; any Origin means
        // the request did not come from the app's own loopback HTTP client.
        if (origin != null) throw new Rejected(FORBIDDEN, "origin-not-allowed");
        if (host == null || !isLoopbackHost(host, port)) throw new Rejected(FORBIDDEN, "host-not-allowed");
        if (token == null || token.isEmpty()) throw new Rejected(UNAUTHORIZED, "missing-token");
        if (!matches(expectedToken, token)) throw new Rejected(FORBIDDEN, "invalid-token");
        if (chunked) throw new Rejected(BAD_REQUEST, "chunked-not-supported");
        if (contentLength > MAX_BODY_BYTES) throw new Rejected(PAYLOAD_TOO_LARGE, "body-too-large");
        return new Request(method, target, contentLength < 0 ? 0 : contentLength);
    }

    static boolean isLoopbackHost(String value, int port) {
        String host = value.toLowerCase(Locale.ROOT);
        String suffix = ":" + port;
        if (host.endsWith(suffix)) host = host.substring(0, host.length() - suffix.length());
        else if (host.indexOf(':') >= 0) return false;
        return "127.0.0.1".equals(host) || "localhost".equals(host);
    }

    /** Read exactly the declared body; a short peer is a protocol error, not an empty body. */
    static byte[] readBody(InputStream in, int length) throws IOException, Rejected {
        byte[] body = new byte[length];
        int read = 0;
        while (read < length) {
            int n = in.read(body, read, length - read);
            if (n <= 0) throw new Rejected(BAD_REQUEST, "incomplete-body");
            read += n;
        }
        return body;
    }

    static String errorJson(String code) {
        return "{\"error\":\"" + code + "\"}";
    }

    static String reason(int status) {
        switch (status) {
            case BAD_REQUEST: return "Bad Request";
            case UNAUTHORIZED: return "Unauthorized";
            case FORBIDDEN: return "Forbidden";
            case 404: return "Not Found";
            case METHOD_NOT_ALLOWED: return "Method Not Allowed";
            case PAYLOAD_TOO_LARGE: return "Payload Too Large";
            case HEADER_TOO_LARGE: return "Request Header Fields Too Large";
            case 503: return "Service Unavailable";
            case 504: return "Gateway Timeout";
            default: return "Error";
        }
    }
}
