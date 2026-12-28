// SPDX-License-Identifier: MIT
package org.autojs.source.engine.android;

/**
 * The native runtime and its watchdog belong to the Linux process, not a
 * particular Android Service object. A new Service can bind before its
 * predecessor's worker has finished unwinding. The lease is a plain token
 * so the idle slot cannot retain a Job, Activity or script.
 */
final class NodeProcessSlot {
    private Object lease;
    private boolean busy;
    private boolean retiring;

    synchronized boolean acquire(Object token) {
        if (token == null || busy || retiring) return false;
        lease = token;
        busy = true;
        return true;
    }

    synchronized void release(Object token) {
        if (lease == token) busy = false;
    }

    synchronized boolean retire(Object token, boolean idleOnly) {
        if (retiring || token == null || token != lease) return false;
        if (idleOnly ? busy : !busy) return false;
        retiring = true;
        return true;
    }
}
