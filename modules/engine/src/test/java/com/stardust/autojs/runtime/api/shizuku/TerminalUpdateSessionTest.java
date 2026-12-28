package com.stardust.autojs.runtime.api.shizuku;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class TerminalUpdateSessionTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();
    private TerminalUpdateSession install(String path) {
        return new TerminalUpdateSession(files.getRoot(), path);
    }

    @Test public void requiresPackageReplacementAndOneShotAdmission() {
        String session = install("previous").remember(4321);
        TerminalUpdateSession next = install("next");
        assertTrue(next.candidate());
        assertFalse(next.take(4321, session, 1));
        assertTrue(next.open(20));
        assertFalse(next.open(20));
        assertFalse(install("next").candidate());
        assertFalse(next.take(4320, session, 21));
        assertFalse(next.take(4321, session + "x", 21));
        assertTrue(next.take(4321, session, 21));
        assertFalse(next.take(4321, session, 22));
    }

    @Test public void ordinaryRestartInvalidatesStaleRecord() {
        install("current").remember(4321);
        assertFalse(install("current").candidate());
        assertFalse(install("upgrade").candidate());
    }

    @Test public void directSwitchOnlyRearmsAnExistingLiveId() {
        TerminalUpdateSession owner = install("current");
        String id = owner.remember(4321);
        owner.clear();
        assertNull(owner.remember(4321, null));
        assertFalse(install("upgrade").candidate());
        assertEquals(id, owner.remember(4321, id));
        TerminalUpdateSession next = install("upgrade");
        assertTrue(next.open(50));
        assertTrue(next.take(4321, id, 51));
    }

    @Test public void timeoutCancellationAndFreshInstallFailClosed() {
        TerminalUpdateSession old = install("one");
        assertFalse(old.open(0));
        old.remember(123);
        old.clear();
        assertFalse(install("two").candidate());
        String secret = old.remember(321);
        TerminalUpdateSession next = install("two");
        assertTrue(next.open(12));
        assertFalse(next.take(321, secret, 11));
        assertFalse(next.take(321, secret, 12 + TerminalUpdateSession.WINDOW_MS));
        assertFalse(install("three").candidate());
    }

    @Test public void rotatingSessionRejectsPreviousProcessAndOldIdentifier() {
        TerminalUpdateSession old = install("one");
        String first = old.remember(42);
        String last = old.remember(43);
        TerminalUpdateSession next = install("two");
        assertTrue(next.open(100));
        assertFalse(next.take(42, first, 101));
        assertFalse(next.take(43, first, 101));
        assertTrue(next.take(43, last, 102));
        String third = next.remember(44);
        TerminalUpdateSession following = install("three");
        assertTrue(following.open(300));
        following.clear();
        assertFalse(following.take(44, third, 302));
    }
}
