package com.jdkshen.aijspro.vd;

import static org.junit.Assert.assertEquals;
import org.junit.Test;

public class VdHomeResultTest {
    static class Fake implements VdHomeResult.Probe {
        long clock;
        int reads;
        long ready = Long.MAX_VALUE;
        boolean current = true;
        public boolean current() { return current; }
        public boolean homeVisible() { reads++; return clock >= ready; }
        public long now() { return clock; }
        public void pause(long ms) { clock += ms; }
    }

    @Test public void submissionAloneIsNotSuccess() {
        Fake f = new Fake();
        assertEquals("ERR VD_HOME_NOT_CONFIRMED", VdHomeResult.verify("OK", f));
        assertEquals(450, f.clock);
    }

    @Test public void returnsOnFirstVisibleHome() {
        Fake f = new Fake();
        f.ready = 80;
        assertEquals("OK", VdHomeResult.verify("OK", f));
        assertEquals(100, f.clock);
    }

    @Test public void preservesInputError() {
        Fake f = new Fake();
        assertEquals("ERR VD_INPUT_FAILED", VdHomeResult.verify("ERR VD_INPUT_FAILED", f));
        assertEquals(0, f.reads);
    }

    @Test public void ignoresReplacedScreen() {
        Fake f = new Fake() {
            public boolean homeVisible() { current = false; return true; }
        };
        assertEquals("ERR VD_DISPLAY_CHANGED", VdHomeResult.verify("OK", f));
    }
}
