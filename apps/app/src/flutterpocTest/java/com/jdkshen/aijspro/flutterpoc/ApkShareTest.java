package com.jdkshen.aijspro.flutterpoc;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.Assert.*;

public class ApkShareTest {
    private final ApkShare share = new ApkShare();
    private final Queue<Runnable> worker = new ArrayDeque<>();
    private final Queue<Runnable> main = new ArrayDeque<>();
    private final List<Throwable> replies = new ArrayList<>();
    private int reads, opens;

    private void click() {
        share.submit(worker::add, main::add, () -> {
            reads++;
            return () -> opens++;
        }, replies::add);
    }

    @Test public void verificationWaitsForWorkerAndRepeatsCannotQueueAnotherChooser() {
        click();
        click();
        assertEquals(0, reads);
        assertEquals(1, worker.size());
        worker.remove().run();
        click();
        assertEquals(1, reads);
        assertEquals(0, opens);
        assertTrue(worker.isEmpty());
        assertEquals(2, replies.size());
        assertTrue(replies.get(0) instanceof IllegalStateException);
        assertTrue(replies.get(1) instanceof IllegalStateException);
        main.remove().run();
        assertEquals(1, opens);
        assertNull(replies.get(2));
        assertTrue(main.isEmpty());
    }

    @Test public void digestFailureOrLateOwnerCheckReleasesTheGateAndDoesNotLaunch() {
        share.submit(worker::add, main::add, () -> { throw new IOException("digest"); }, replies::add);
        worker.remove().run();
        assertTrue(replies.isEmpty());
        main.remove().run();
        assertEquals("digest", replies.get(0).getMessage());
        share.submit(worker::add, main::add, () -> () -> {
            throw new IllegalStateException("detached");
        }, replies::add);
        worker.remove().run();
        main.remove().run();
        assertEquals("detached", replies.get(1).getMessage());
        share.submit(job -> { throw new RejectedExecutionException(); }, main::add,
                () -> () -> opens++, replies::add);
        assertTrue(replies.get(2) instanceof RejectedExecutionException);
        assertEquals(0, opens);
        click();
        worker.remove().run();
        main.remove().run();
        assertEquals(1, opens);
        assertNull(replies.get(3));
    }
}
