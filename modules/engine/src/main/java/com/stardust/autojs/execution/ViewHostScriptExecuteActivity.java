package com.stardust.autojs.execution;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.view.ViewGroup;

import androidx.annotation.Keep;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Source Activity for a ViewHost child in :script. Its content is embedded in
 * the controller overlay without creating a system task.
 */
@Keep
public final class ViewHostScriptExecuteActivity extends ScriptExecuteActivity {
    private static final String TICKET = "aijs_viewhost_ticket";
    private static final Map<ViewHostScriptExecuteActivity, Boolean> LIVE = new WeakHashMap<>();
    private String ticket;

    @Override public Object getSystemService(String name) {
        Context isolated = ViewHostActivityOwner.autofillContextFor(this, name);
        return isolated == null ? super.getSystemService(name) : isolated.getSystemService(name);
    }

    static boolean requested(ExecutionConfig config) {
        // Also recognize the standalone ViewHost client's existing explicit marker.
        Object marker = config.getArgument("viewhost_headless");
        return Boolean.TRUE.equals(marker) || "1".equals(marker)
                || (marker instanceof Number && ((Number) marker).doubleValue() == 1d);
    }

    static void launchLocal(Context context, Intent intent, ExecutionConfig config,
                            ViewHostActivityOwner.Failure failure) {
        intent.setClass(context, ViewHostScriptExecuteActivity.class);
        Object key = config.getArgument(TICKET);
        if (key instanceof String) intent.putExtra(TICKET, (String) key);
        ViewHostActivityOwner.launch(context, intent, failure);
    }

    @Override protected void onCreate(Bundle state) {
        ticket = getIntent().getStringExtra(TICKET);
        super.onCreate(state);
        publishContent();
    }

    @Override public boolean isFinishing() {
        return super.isFinishing() || ViewHostActivityOwner.isClosing(this);
    }

    @Override public void onContentChanged() {
        super.onContentChanged();
        // QuickJS may install the content later, after onCreate has returned.
        publishContent();
    }

    private void publishContent() {
        if (isFinishing() || isDestroyed()) return;
        ViewGroup content = getWindow().getDecorView().findViewById(android.R.id.content);
        synchronized (LIVE) {
            LIVE.put(this, content != null && content.getChildCount() != 0);
            LIVE.notifyAll();
        }
    }

    @Override protected void onDestroy() {
        synchronized (LIVE) {
            LIVE.remove(this);
            LIVE.notifyAll();
        }
        super.onDestroy();
    }

    public static ViewHostScriptExecuteActivity[] snapshot() {
        synchronized (LIVE) {
            return LIVE.keySet().toArray(new ViewHostScriptExecuteActivity[0]);
        }
    }

    /** Never poll ActivityThread while a script is loading, or match a same-named window. */
    public static ViewHostScriptExecuteActivity awaitContent(String key, long timeoutMs)
            throws InterruptedException {
        if (key == null || key.isEmpty() || timeoutMs <= 0) return null;
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("UI wait");
        final long end = SystemClock.elapsedRealtime() + Math.min(timeoutMs, 30000L);
        synchronized (LIVE) {
            boolean observed = false;
            while (true) {
                boolean found = false;
                for (Map.Entry<ViewHostScriptExecuteActivity, Boolean> entry : LIVE.entrySet()) {
                    ViewHostScriptExecuteActivity activity = entry.getKey();
                    if (activity == null || !key.equals(activity.ticket)) continue;
                    if (Boolean.TRUE.equals(entry.getValue())) return activity;
                    found = true;
                }
                long remaining = end - SystemClock.elapsedRealtime();
                if (remaining <= 0 || (observed && !found)) return null;
                observed = found;
                LIVE.wait(remaining);
            }
        }
    }
}
