package com.jdkshen.aijspro.ui.editor;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Messenger;
import android.os.Process;

/** The main process remembers only the endpoint. Every listing reads fresh views on their UI thread. */
public final class StudioLiveRegistry extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        if (Binder.getCallingUid() != Process.myUid()) throw new SecurityException("仅限应用内登记");
        if (!"register".equals(method) || extras == null) return null;
        IBinder endpoint = extras.getBinder("endpoint");
        if (endpoint == null || !endpoint.isBinderAlive()) return null;
        StudioLiveChannel.register(Binder.getCallingPid(), new Messenger(endpoint));
        return Bundle.EMPTY;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
}
