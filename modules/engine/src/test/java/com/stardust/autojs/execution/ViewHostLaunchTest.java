package com.stardust.autojs.execution;

import com.stardust.autojs.engine.ScriptEngine;
import com.stardust.autojs.script.ScriptSource;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.*;

public class ViewHostLaunchTest {
    private static final String TICKET = "16deb625-3122-42ef-a966-3dff6debd3c7";
    private static final String OTHER = "e5024942-355f-4470-b9f9-282c9748fbb2";
    private static final String KEY = "aijs_viewhost_ticket";
    private static final String MARKER = "viewhost_headless";

    private static final class Execution implements ScriptExecution {
        private final int id;
        private final ExecutionConfig config = new ExecutionConfig();

        Execution(int id, String ticket, String marker) {
            this.id = id;
            if (ticket != null) config.setArgument(KEY, ticket);
            if (marker != null) config.setArgument(MARKER, marker);
        }

        @Override public int getId() { return id; }
        @Override public ExecutionConfig getConfig() { return config; }
        @Override public ScriptEngine getEngine() { return null; }
        @Override public ScriptSource getSource() { return null; }
        @Override public ScriptExecutionListener getListener() { return null; }

        // AbstractScriptExecution compares by id. A replacement can compare
        // equal without owning the launch that the old session is closing.
        @Override public boolean equals(Object o) {
            return o instanceof Execution && ((Execution) o).id == id;
        }
        @Override public int hashCode() { return id; }
    }

    @Test public void missingOrEmptyTicketCannotClaimAnExecution() {
        assertNull(ViewHostLaunch.find(null, Collections.singletonList(new Execution(1, null, "1"))));
        assertNull(ViewHostLaunch.find("", Collections.singletonList(new Execution(2, "", "1"))));
        assertNull(ViewHostLaunch.find(TICKET, Collections.emptyList()));
    }

    @Test public void ticketAndHeadlessMarkerAreBothRequired() {
        assertNull(ViewHostLaunch.find(TICKET, Arrays.asList(
                new Execution(1, TICKET, null), new Execution(2, TICKET, "0"),
                new Execution(3, OTHER, "1"), new Execution(4, null, "1"))));
    }

    @Test public void ambiguousTicketNeverSelectsTheFirstOrLastExecution() {
        assertNull(ViewHostLaunch.find(TICKET, Arrays.asList(
                new Execution(1, TICKET, "1"), new Execution(2, OTHER, "1"),
                new Execution(3, TICKET, "1"))));
    }

    @Test public void onlyOriginalInstanceOwnsThisLaunchEvenWhenIdAndTicketAreReused() {
        Execution original = new Execution(4, TICKET, "1");
        Execution other = new Execution(5, OTHER, "1");
        Execution replacement = new Execution(4, TICKET, "1");
        ViewHostLaunch launch = ViewHostLaunch.find(TICKET, Arrays.asList(
                new Execution(3, TICKET, null), original, other));
        assertNotNull(launch);
        assertTrue(launch.matches(original));
        assertFalse(launch.matches(other));
        assertEquals(original, replacement);
        assertFalse(launch.matches(replacement));
        assertFalse(launch.matches(null));
    }

    @Test public void closeRechecksTicketAndHeadlessMarkerBeforeStopping() {
        Execution original = new Execution(6, TICKET, "1");
        ViewHostLaunch launch = ViewHostLaunch.find(TICKET, Collections.singletonList(original));
        assertNotNull(launch);
        original.config.setArgument(KEY, OTHER);
        assertFalse(launch.matches(original));
        original.config.setArgument(KEY, TICKET);
        original.config.setArgument(MARKER, "0");
        assertFalse(launch.matches(original));
    }
}
