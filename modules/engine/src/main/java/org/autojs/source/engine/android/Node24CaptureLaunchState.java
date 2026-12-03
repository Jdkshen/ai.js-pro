package org.autojs.source.engine.android;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** One consent request's launch acknowledgement, owner and monotonic time budget. */
final class Node24CaptureLaunchState<T> {
    interface Clock { long now(); }

    private final long deadlineMillis;
    private final Clock clock;
    private final CountDownLatch startup = new CountDownLatch(1);
    private T owner;
    private boolean started;
    private boolean fallbackStarted;
    private boolean completed;

    Node24CaptureLaunchState(long deadlineMillis, Clock clock) {
        this.deadlineMillis = deadlineMillis;
        this.clock = clock;
    }

    long remainingMillis() {
        return Math.max(0L, deadlineMillis - clock.now());
    }

    long relayWaitMillis(long maximumMillis) {
        return Math.min(Math.max(0L, maximumMillis), remainingMillis());
    }

    boolean awaitRelay(long maximumMillis) throws InterruptedException {
        startup.await(relayWaitMillis(maximumMillis), TimeUnit.MILLISECONDS);
        synchronized (this) {
            return started;
        }
    }

    synchronized boolean claim(T candidate) {
        return claim(candidate, false);
    }

    synchronized boolean claim(T candidate, boolean recreation) {
        if (candidate == null || completed || owner != null || started != recreation
                || remainingMillis() == 0L) {
            return false;
        }
        owner = candidate;
        started = true;
        startup.countDown();
        return true;
    }

    synchronized boolean owns(T candidate) {
        return candidate != null && owner == candidate;
    }

    synchronized void releaseForRecreation(T candidate) {
        if (owns(candidate)) owner = null;
    }

    synchronized boolean isCompleted() {
        return completed;
    }

    /** Serialize the final check with cancellation; a late page must not open a system dialog. */
    synchronized boolean runIfOwned(T candidate, Runnable action) {
        if (completed || !owns(candidate) || remainingMillis() == 0L) return false;
        action.run();
        return true;
    }

    synchronized boolean startFallback(Runnable launch) {
        if (completed || started || fallbackStarted || remainingMillis() == 0L) return false;
        fallbackStarted = true;
        launch.run();
        return true;
    }

    synchronized boolean completeIfOwned(T candidate) {
        return owns(candidate) && complete();
    }

    synchronized boolean complete() {
        if (completed) return false;
        completed = true;
        // Cancellation before onCreate must wake the relay wait as well as the result wait.
        startup.countDown();
        return true;
    }
}
