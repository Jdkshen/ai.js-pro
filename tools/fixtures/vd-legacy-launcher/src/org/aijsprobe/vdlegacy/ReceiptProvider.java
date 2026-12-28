package org.aijsprobe.vdlegacy;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Records just this test's launcher and finishes it on the caller's matching ticket. */
public final class ReceiptProvider extends ContentProvider {
    static final Uri URI = Uri.parse("content://org.aijsprobe.vdlegacy.receipts");
    private static Ticket pending;

    static final class Ticket {
        final String id;
        final long deadline = SystemClock.elapsedRealtime() + 15000;
        final CountDownLatch drawn = new CountDownLatch(1);
        final CountDownLatch destroyed = new CountDownLatch(1);
        final Bundle result = new Bundle();
        volatile LaunchActivity page;
        Ticket(String id) { this.id = id; }
    }

    static synchronized Ticket claim(LaunchActivity page) {
        if (pending == null || pending.page != null || pending.deadline < SystemClock.elapsedRealtime()) return null;
        pending.page = page;
        return pending;
    }

    private static synchronized Ticket request(String op, String id) {
        if ("prepare".equals(op)) {
            if (pending != null && pending.deadline >= SystemClock.elapsedRealtime())
                throw new IllegalStateException("Probe already in progress");
            pending = new Ticket(id);
        }
        if (pending == null || !pending.id.equals(id)) throw new IllegalStateException("Expired probe");
        Ticket ticket = pending;
        if ("finish".equals(op)) pending = null;
        return ticket;
    }

    @Override public Bundle call(String op, String id, Bundle args) {
        if (!"com.jdkshen.aijspro".equals(getCallingPackage()) || id == null || id.length() != 36)
            throw new SecurityException("Only the test host may read probe results");
        Ticket ticket = request(op, id);
        try {
            if ("prepare".equals(op)) return Bundle.EMPTY;
            if ("read".equals(op)) {
                if (!ticket.drawn.await(5, TimeUnit.SECONDS))
                    throw new IllegalStateException("No drawn Activity");
                return new Bundle(ticket.result);
            }
            if (!"finish".equals(op)) throw new IllegalArgumentException("Unknown probe operation");
            LaunchActivity page = ticket.page;
            if (page != null) new Handler(Looper.getMainLooper()).post(page::finishProbe);
            Bundle result = new Bundle();
            result.putBoolean("closed", page != null && ticket.destroyed.await(3, TimeUnit.SECONDS));
            return result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", interrupted);
        }
    }

    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Cursor query(Uri uri, String[] columns, String where, String[] values, String order) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String where, String[] values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String where, String[] args) { throw new UnsupportedOperationException(); }
}
