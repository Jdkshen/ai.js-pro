package com.jdkshen.aijspro.viewhost;

import android.graphics.Rect;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.Keep;

import com.stardust.autojs.runtime.api.Floaty;

import java.util.ArrayList;

/** One gesture owns a fixed set of already-attached layers. MOVE never enters the JS engine. */
@Keep
public final class ViewHostResizer implements View.OnTouchListener {
    @Keep public interface Listener {
        void begin(ViewHostResizer drag);
        void finish(int width, int height, boolean moved, ViewHostResizer stats);
    }

    private static final class Layer {
        final View view;
        final FrameLayout parent;
        final int w, h;
        Layer(View view, FrameLayout parent, int w, int h) {
            this.view = view;
            this.parent = parent;
            this.w = w;
            this.h = h;
        }
    }

    private final Floaty.JsRawWindow window;
    private final View root, area;
    private final Listener listener;
    private final ArrayList<Layer> layers = new ArrayList<>();
    private final Rect bounds = new Rect();
    private final int[] location = new int[2];
    private int startW, startH, minW, minH, maxW, maxH, boxW, boxH, slop;
    private int w, h, drawnW, drawnH;
    private float x, y;
    private boolean stretch, uniform, moved, queued;
    private double zoom;
    private volatile boolean active;
    private int pointer;
    public int moves, frames, mergedMoves, geometryUpdates;
    public long maxFrameMs, totalFrameMs;

    public ViewHostResizer(Floaty.JsRawWindow window, View root, View area, Listener listener) {
        this.window = window;
        this.root = root;
        this.area = area;
        this.listener = listener;
    }

    public void configure(int minWidth, int minHeight, int threshold, int naturalW, int naturalH,
                          boolean stretch, boolean uniform, double zoom) {
        startW = drawnW = w = root.getWidth();
        startH = drawnH = h = area.getHeight();
        this.stretch = stretch;
        this.uniform = uniform;
        this.zoom = zoom;
        minW = Math.min(startW, minWidth);
        minH = Math.min(startH, minHeight);
        slop = threshold;
        boxW = naturalW;
        boxH = naturalH;
        root.getWindowVisibleDisplayFrame(bounds);
        root.getLocationOnScreen(location);
        // Keep the grip reachable. If a window is already partially offscreen,
        // the first MOVE must not make it jump to the screen boundary.
        maxW = Math.max(startW, bounds.right - location[0]);
        maxH = Math.max(startH, bounds.bottom - location[1] - (root.getHeight() - startH));
    }

    public void addLayer(View view, FrameLayout parent, int width, int height) {
        if (view != null && parent != null && width > 0 && height > 0 && view.getParent() == parent) {
            layers.add(new Layer(view, parent, width, height));
        }
    }

    // Blend the two estimates continuously. Picking the largest axis per MOVE
    // jumps between two widths when the finger crosses the diagonal on a tall page.
    static int widthDelta(float dx, float dy, int width, int height) {
        if (width <= 0 || height <= 0 || dy == 0) return Math.round(dx);
        double ax = Math.abs(dx), ay = Math.abs(dy);
        double weight = ay * ay / (ax * ax + ay * ay);
        return (int) Math.round(dx + weight * (dy * (double) width / height - dx));
    }

    private void target(MotionEvent event) {
        float dx = event.getRawX() - x, dy = event.getRawY() - y;
        if (!moved && Math.max(Math.abs(dx), Math.abs(dy)) <= slop) return;
        moved = true;
        int delta = stretch ? Math.round(dx) : widthDelta(dx, dy, boxW, boxH);
        w = Math.max(minW, Math.min(startW + delta, maxW));
        if (stretch) {
            h = Math.max(minH, Math.min(startH + Math.round(dy), maxH));
        } else {
            w = Math.min(w, Math.max(startW, (int) (maxH * (double) boxW / boxH)));
        }
    }

    private final Runnable frame = () -> {
        queued = false;
        if (!active) return;
        try { drawLatest(); }
        catch (RuntimeException failure) {
            Log.w("ViewHost", "Resize interrupted", failure);
            finish(false);
        }
    };

    private void drawLatest() {
        if (w == drawnW && (!stretch || h == drawnH)) return;
        long start = SystemClock.uptimeMillis();
        // A later host/restore must never have its view attached back here.
        if (!root.isAttachedToWindow()) return;
        for (int i = 0; i < layers.size(); i++) {
            Layer l = layers.get(i);
            if (l.view.getParent() != l.parent || l.parent.getParent() != area) return;
        }
        int contentH = 1;
        for (int i = 0; i < layers.size(); i++) {
            Layer l = layers.get(i);
            double sx = (double) w / (!stretch && uniform ? boxW : l.w);
            if (!stretch && zoom > 0) sx = Math.min(zoom, sx);
            double sy = stretch ? (double) h / l.h : sx;
            int[] result = ViewHostGeometry.apply(l.view, l.parent, l.w, l.h, sx, sy, stretch);
            contentH = Math.max(contentH, result[0]);
            if ((result[1] & ViewHostGeometry.WRAPPER_LAYOUT_CHANGED) != 0) geometryUpdates++;
        }
        ViewGroup.LayoutParams lp = area.getLayoutParams();
        int next = stretch ? h : contentH;
        if (lp.height != next) { lp.height = next; area.setLayoutParams(lp); }
        if (w != drawnW) {
            lp = root.getLayoutParams();
            lp.width = w;
            root.setLayoutParams(lp);
            window.setSize(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        drawnW = w;
        drawnH = h;
        frames++;
        long elapsed = SystemClock.uptimeMillis() - start;
        totalFrameMs += elapsed;
        maxFrameMs = Math.max(maxFrameMs, elapsed);
    }

    private void clear() {
        if (queued) root.removeCallbacks(frame);
        queued = false;
        layers.clear();
    }

    public void cancel() {
        active = false;
        if (Looper.myLooper() == Looper.getMainLooper()) clear();
        else root.post(() -> { if (!active) clear(); });
    }

    private void finish(boolean commit) {
        if (!active) return;
        try {
            if (commit && moved) drawLatest();
        } catch (RuntimeException failure) {
            Log.w("ViewHost", "Cannot apply final drag geometry", failure);
        } finally {
            cancel();
            listener.finish(drawnW, drawnH, moved, this);
        }
    }

    @Override public boolean onTouch(View grip, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                cancel();
                pointer = e.getPointerId(0);
                x = e.getRawX();
                y = e.getRawY();
                moved = false;
                moves = frames = mergedMoves = geometryUpdates = 0;
                maxFrameMs = totalFrameMs = 0;
                listener.begin(this);
                active = !layers.isEmpty() && boxW > 0 && boxH > 0 && w > 0 && h > 0;
                if (!active) finishEmpty();
                break;
            case MotionEvent.ACTION_MOVE:
                if (!active || e.getPointerId(0) != pointer) break;
                target(e);
                if (!moved) break;
                moves++;
                if (!queued) { queued = true; root.postOnAnimation(frame); }
                else mergedMoves++;
                break;
            case MotionEvent.ACTION_POINTER_UP:
                if (e.getPointerId(e.getActionIndex()) == pointer) finish(true);
                break;
            case MotionEvent.ACTION_UP:
                if (active && e.getPointerId(0) == pointer) target(e);
                finish(true);
                break;
            case MotionEvent.ACTION_CANCEL:
                finish(true);
                break;
        }
        return true;
    }

    private void finishEmpty() {
        clear();
        listener.finish(w, h, false, this);
    }
}
