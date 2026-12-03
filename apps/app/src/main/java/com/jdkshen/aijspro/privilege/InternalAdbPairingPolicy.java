package com.jdkshen.aijspro.privilege;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Arrays;
import java.net.InetAddress;
import java.util.Locale;

/** Pure validation/lifecycle policy; never retains a pairing code after dispatch. */
final class InternalAdbPairingPolicy {
    static final long SESSION_MILLIS = 120_000;
    static final int PAIR = 1, CONNECT = 2;
    static final String PAIR_TYPE = "_adb-tls-pairing._tcp.";
    static final String CONNECT_TYPE = "_adb-tls-connect._tcp.";
    private InternalAdbPairingPolicy() { }

    static int kind(String type) {
        if (type == null) return 0;
        // Legacy Android NSD adds the instance/type separator to resolved types:
        // found=_adb-tls-connect._tcp. -> resolved=._adb-tls-connect._tcp.
        // Normalize DNS presentation only; never accept arbitrary substring matches.
        String normalized = type.toLowerCase(Locale.ROOT);
        if (normalized.startsWith(".")) normalized = normalized.substring(1);
        if (normalized.endsWith(".")) normalized = normalized.substring(0, normalized.length() - 1);
        if (normalized.endsWith(".local")) normalized = normalized.substring(0, normalized.length() - 6);
        normalized += ".";
        return PAIR_TYPE.equals(normalized) ? PAIR : CONNECT_TYPE.equals(normalized) ? CONNECT : 0;
    }
    static boolean validPort(int port) { return port > 0 && port <= 65535; }

    static boolean localAddress(InetAddress candidate, Iterable<InetAddress> localAddresses) {
        if (candidate == null || candidate.isAnyLocalAddress() || candidate.isMulticastAddress()) return false;
        if (candidate.isLoopbackAddress()) return true;
        if (localAddresses == null) return false;
        for (InetAddress own : localAddresses)
            if (own != null && Arrays.equals(canonicalAddress(candidate.getAddress()), canonicalAddress(own.getAddress()))) return true;
        return false;
    }

    private static byte[] canonicalAddress(byte[] address) {
        if (address.length == 16) {
            boolean mapped = address[10] == (byte) 0xff && address[11] == (byte) 0xff;
            for (int i = 0; i < 10; i++) mapped &= address[i] == 0;
            if (mapped) return Arrays.copyOfRange(address, 12, 16);
        }
        return address;
    }

    static final class Input {
        final int port;
        final String code;
        Input(int port, String code) { this.port = port; this.code = code; }
    }

    static Input parse(CharSequence supplied, int discoveredPairPort) {
        if (supplied == null || supplied.length() > 64) throw new IllegalArgumentException("INVALID_PAIRING_INPUT");
        String text = supplied.toString().trim();
        if (text.matches("[0-9]{6}")) {
            if (!validPort(discoveredPairPort)) throw new IllegalArgumentException("PAIR_PORT_REQUIRED");
            return new Input(discoveredPairPort, text);
        }
        if (!text.matches("[0-9]{1,5}\\s+[0-9]{6}")) throw new IllegalArgumentException("INVALID_PAIRING_INPUT");
        String[] parts = text.split("\\s+");
        int port = Integer.parseInt(parts[0]);
        if (!validPort(port)) throw new IllegalArgumentException("INVALID_PAIRING_PORT");
        return new Input(port, parts[1]);
    }

    static final class ReplyGate {
        final String session;
        final long created;
        private long revision;
        private boolean consumed = true, cancelled;
        ReplyGate(String session, long created) { this.session = session; this.created = created; }
        synchronized boolean expired(long now) { return now < created || now - created >= SESSION_MILLIS; }
        synchronized long issue(long now) {
            if (cancelled || expired(now)) return -1;
            consumed = false;
            return ++revision;
        }
        synchronized boolean consume(String offeredSession, long offeredRevision, long now) {
            if (cancelled || consumed || expired(now) || !session.equals(offeredSession) || revision != offeredRevision) return false;
            consumed = true;
            return true;
        }
        synchronized void cancel() { cancelled = true; consumed = true; }
    }

    enum Operation { WAITING, SUCCESS, FAILURE, REPLACED }
    static Operation operation(String acceptedId, String observedId, boolean busy, String error, String outcome, boolean requiredState) {
        if (acceptedId == null || acceptedId.isEmpty() || !acceptedId.equals(observedId)) return Operation.REPLACED;
        if (busy) return Operation.WAITING;
        if (error != null && !error.isEmpty()) return Operation.FAILURE;
        return "succeeded".equals(outcome) && requiredState ? Operation.SUCCESS : Operation.FAILURE;
    }

    /** An old cancelled resolve remains active until its real platform callback arrives. */
    static final class ResolveQueue<T> {
        static final class Task<T> {
            final Object owner;
            final String key;
            final T value;
            Task(Object owner, String key, T value) { this.owner = owner; this.key = key; this.value = value; }
        }
        private final ArrayDeque<Task<T>> pending = new ArrayDeque<>();
        private Task<T> active;
        synchronized boolean add(Object owner, String key, T value) {
            if (pending.size() >= 32) return false;
            if (active != null && active.owner == owner && active.key.equals(key)) return false;
            for (Task<T> item : pending) if (item.owner == owner && item.key.equals(key)) return false;
            pending.add(new Task<>(owner, key, value)); return true;
        }
        synchronized Task<T> take() {
            if (active != null) return null;
            active = pending.poll(); return active;
        }
        synchronized boolean finish(Task<T> task) {
            if (active != task) return false;
            active = null; return true;
        }
        synchronized void cancel(Object owner) {
            Iterator<Task<T>> iterator = pending.iterator();
            while (iterator.hasNext()) if (iterator.next().owner == owner) iterator.remove();
        }
        synchronized Task<T> active(Object owner) { return active != null && active.owner == owner ? active : null; }
        synchronized Task<T> active() { return active; }
    }
}
