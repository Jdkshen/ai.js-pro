package com.jdkshen.aijspro.flutterpoc;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

import com.stardust.autojs.engine.ScriptUiTasks;

/** Private command endpoint. No Activity, engine, or JS callback crosses the process boundary. */
public final class FloatingControllerProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String id, Bundle args) {
        if (Binder.getCallingUid() != Process.myUid()) throw new SecurityException("Same UID required");
        if (id == null || id.isEmpty()) throw new IllegalArgumentException("缺少控制条 ID");
        Bundle reply = new Bundle();
        long identity = Binder.clearCallingIdentity();
        try {
            ScriptUiTasks.runAndWait(() -> {
                try {
                    reply.putBoolean("result", PocFloatingBar.command(getContext(), id, method, args));
                } catch (Exception error) {
                    String message = error.getMessage();
                    reply.putString("error", message != null ? message : error.toString());
                }
            }, 4000);
            return reply;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public Cursor query(Uri uri, String[] columns, String where, String[] args, String order) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String where, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String where, String[] args) { return 0; }
}
