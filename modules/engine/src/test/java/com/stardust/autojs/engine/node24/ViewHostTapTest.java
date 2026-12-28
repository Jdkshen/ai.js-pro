package com.stardust.autojs.engine.node24;

import org.junit.After;
import org.junit.Test;

import static org.junit.Assert.*;

/** A delayed tap cannot migrate to a replacement engine or a session which is being reset. */
public class ViewHostTapTest {
    private static final String KEY = "aijs.viewhost.v1.active";
    private static final String READY =
            "{\"sessionId\":\"abc\",\"engineId\":\"7\",\"generation\":\"one\",\"status\":\"ready\",\"active\":true}";
    private final String previous = System.getProperty(KEY);

    @After public void restoreIndex() {
        if (previous == null) System.clearProperty(KEY);
        else System.setProperty(KEY, previous);
    }

    @Test public void needsSameReadySessionAndEngine() {
        System.setProperty(KEY, READY);
        assertTrue(ViewHostTap.ownsSession("abc", "7", "one"));
        assertFalse(ViewHostTap.ownsSession("other", "7", "one"));
        assertFalse(ViewHostTap.ownsSession("abc", "8", "one"));
        assertFalse(ViewHostTap.ownsSession("abc", "7", "two"));
        for (String phase : new String[] {"CLOSING", "CLEANUP_FAILED", "CLOSED"}) {
            System.setProperty(KEY, READY.replace("{", "{\"lifecycle\":\"" + phase + "\","));
            assertFalse(ViewHostTap.ownsSession("abc", "7", "one"));
        }
        System.setProperty(KEY, READY.replace("ready", "cleanup_failed"));
        assertFalse(ViewHostTap.ownsSession("abc", "7", "one"));
        System.setProperty(KEY, READY.replace("true", "false"));
        assertFalse(ViewHostTap.ownsSession("abc", "7", "one"));
    }

    @Test public void noIndexOrMalformedIndexCannotDeliverClicks() {
        System.clearProperty(KEY);
        assertFalse(ViewHostTap.ownsSession("abc", "7", "one"));
        System.setProperty(KEY, "not-json");
        assertFalse(ViewHostTap.ownsSession("abc", "7", "one"));
    }
}
