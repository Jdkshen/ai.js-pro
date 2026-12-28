package com.jdkshen.aijspro.flutterpoc.scriptproc;

import android.os.Bundle;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.TransactionTooLargeException;

/** Bound diagnostic data, never the correlation keys of a host execution. */
public final class HostReceipt {
    private HostReceipt() {}

    public static String limit(String value, int units) {
        if (value == null || value.length() <= units) return value;
        int end = units - 1;
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end) + "…";
    }

    private static void bound(Bundle data, String key, int units) {
        String value = data.getString(key);
        if (value != null && value.length() > units) {
            data.putString(key, limit(value, units));
            data.putBoolean("receiptTruncated", true);
        }
    }

    // Only service-generated receipt fields are copied. Never retain the RUN request or its payload.
    static Bundle compact(Bundle original) {
        Bundle data = new Bundle(original);
        bound(data, "message", 512);
        bound(data, "name", 128);
        bound(data, "engine", 128);
        bound(data, "process", 256);
        bound(data, "errorType", 256);
        bound(data, "errorStack", 1024);
        bound(data, "result", 4096);
        return data;
    }

    public static void send(Messenger client, int what, Bundle data) throws RemoteException {
        bound(data, "message", 8192);
        bound(data, "name", 512);
        bound(data, "engine", 128);
        bound(data, "errorType", 512);
        bound(data, "errorStack", 16384);
        try {
            deliver(client, what, data);
        } catch (TransactionTooLargeException tooLarge) {
            // Retry only the rejected transaction. Never allocate a new eventSequence.
            Bundle compact = new Bundle(data);
            compact.remove("errorStack");
            compact.putBoolean("receiptTruncated", true);
            bound(compact, "message", 256);
            bound(compact, "name", 128);
            bound(compact, "result", 128);
            bound(compact, "errorType", 128);
            deliver(client, what, compact);
        }
    }

    private static void deliver(Messenger client, int what, Bundle data) throws RemoteException {
        Message reply = Message.obtain(null, what);
        reply.setData(data);
        client.send(reply);
    }
}
