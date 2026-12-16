package com.jdkshen.aijspro.ui.editor;

import android.os.Handler;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;

/** One window, one binding. Slow receivers see only the newest pending geometry, including final undo. */
final class StudioLink {
    private final Executor sender;
    private final Handler main;
    private final Consumer<String> failure;
    private final String target, token=UUID.randomUUID().toString();
    private final JSONObject mapping;
    private final StudioLive.Geometry geometry;
    private final AtomicReference<JSONArray> pending=new AtomicReference<>();
    private boolean sending, closed;
    private volatile boolean broken;
    private final java.util.Map<Integer,JSONObject> appliedFrames=new java.util.HashMap<>();

    StudioLink(Executor sender,Handler main,StudioDesign design,JSONObject mapping,Consumer<String> failure) {
        this.sender=sender;
        this.main=main;
        this.failure=failure;
        this.mapping=mapping;
        target=mapping.optString("targetId");
        geometry=new StudioLive.Geometry(design,mapping);
    }

    void begin() throws Exception {
        StudioLiveChannel.command(obj("action","begin","token",token,"targetId",target,
                "queryId",mapping.getString("queryId"),"indices",mapping.getJSONArray("indices")));
    }

    boolean bound(StudioDesign.Layer layer) { return geometry.bound(layer); }

    void update(StudioDesign design,StudioDesign.Drag d) {
        if (closed || broken) return;
        try {
            pending.set(geometry.changes(design,d));
            flush();
        } catch (IllegalStateException error) { failure.accept(error.getMessage()); }
    }

    private void flush() {
        if (sending || closed || broken || pending.get()==null) return;
        sending=true;
        sender.execute(() -> {
            try {
                move(pending.getAndSet(null));
                main.post(() -> { sending=false;flush(); });
            } catch (Exception e) {
                broken=true;
                main.post(() -> { if (!closed) failure.accept(e.getMessage()); });
            }
        });
    }

    private void move(JSONArray values) throws Exception {
        if (values==null || broken) return;
        JSONArray changed=new JSONArray();
        for (int i=0;i<values.length();i++) {
            JSONObject now=values.getJSONObject(i);
            JSONObject before=appliedFrames.get(now.getInt("index"));
            if (differs(before,now,"dx") || differs(before,now,"dy")
                    || differs(before,now,"dw") || differs(before,now,"dh")) changed.put(now);
        }
        if (changed.length()==0) return;
        StudioLiveChannel.command(obj("action","move","token",token,"targetId",target,"changes",changed));
        for (int i=0;i<changed.length();i++) {
            JSONObject sent=changed.getJSONObject(i);
            appliedFrames.put(sent.getInt("index"),sent);
        }
    }

    private static boolean differs(JSONObject before,JSONObject now,String axis) {
        return (before==null?0:before.optInt(axis))!=now.optInt(axis);
    }

    // Called on the serialized worker, after all queued previews. Always release the binding.
    void finish(boolean keep) throws Exception {
        boolean applied=false;
        try {
            if (keep) move(pending.getAndSet(null));
            applied=keep && !broken;
        } finally {
            StudioLiveChannel.command(obj("action","end","token",token,"targetId",target,"keep",applied));
        }
    }

    void close(boolean keep, Consumer<String> error) {
        if (closed) return;
        closed=true;
        sender.execute(() -> {
            try { finish(keep); }
            catch (Exception e) { main.post(() -> error.accept(e.getMessage())); }
        });
    }
}
