package com.stardust.autojs.engine.node24;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewParent;

import com.stardust.autojs.ScriptEngineService;
import com.stardust.autojs.execution.ScriptExecution;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * Only explicit script content roots are eligible, never decor, system windows
 * or the editor. Commands run on the root's UI thread, without entering JS.
 * Each preview owns only transforms. LayoutParams, text and listeners stay intact.
 */
public final class StudioLiveRoot {
    private StudioLiveRoot() {}
    private static final int LIMIT = 128;
    private static final long IDLE_MS = 5 * 60_000L;
    private static final WeakHashMap<View, Window> WINDOWS = new WeakHashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public static void activity(Activity owner, View content, String engine, String source) {
        if (content == null || owner == null) return;
        register(content, owner, engine, source);
    }

    public static void overlay(View content, String engine, int engineId, String source) {
        if (content == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(() -> overlay(content, engine, engineId, source));
            return;
        }
        String label = source;
        if ((label == null || label.isEmpty()) && engineId >= 0) {
            ScriptEngineService service = ScriptEngineService.getInstance();
            if (service != null) {
                for (ScriptExecution execution : service.getScriptExecutions()) {
                    com.stardust.autojs.engine.ScriptEngine active = execution.getEngine();
                    if (active != null && active.getId() == engineId && execution.getSource() != null) {
                        label = execution.getSource().toString();
                        break;
                    }
                }
            }
        }
        register(content, null, engine, label);
    }

    private static void register(View root, Activity owner, String engine, String source) {
        if (WINDOWS.containsKey(root)) return;
        if (owner != null) release(owner);
        String label = source == null ? "" : source.trim();
        // The ViewHost toolbar is itself implemented as a rawWindow. Its content may
        // contain the real target a second time, plus the host's own controls.
        if (owner == null && label.startsWith(root.getContext().getFilesDir().getAbsolutePath()+"/mcp-viewhost/"))
            return;
        if (label.length() > 160) label = "…" + label.substring(label.length() - 159);
        String title = (label.isEmpty() ? engine : label) + (owner == null ? " · 悬浮窗" : " · 界面");
        Window window = new Window(owner, engine, title);
        WINDOWS.put(root, window);
        root.addOnAttachStateChangeListener(window);
        StudioLiveEndpoint.install(root.getContext());
    }

    public static void release(Activity owner) {
        if (owner == null) return;
        for (View view : new ArrayList<>(WINDOWS.keySet())) {
            Window window = WINDOWS.get(view);
            if (window == null || window.owner.get() != owner) continue;
            window.onViewDetachedFromWindow(view);
            view.removeOnAttachStateChangeListener(window);
            WINDOWS.remove(view);
        }
    }

    public static JSONObject execute(JSONObject request) throws Exception {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("运行窗口需要主线程");
        String action = request.getString("action");
        boolean listing = "targets".equals(action);
        String id = listing ? "" : request.getString("targetId");
        JSONArray entries = new JSONArray();
        int skipped = 0;
        for (View root : new ArrayList<>(WINDOWS.keySet())) {
            Window window = WINDOWS.get(root);
            if (window == null || root == null) continue;
            Activity owner = window.owner.get();
            if (window.activity && (owner == null || owner.isDestroyed() || owner.isFinishing())) continue;
            if (!root.isAttachedToWindow() || (listing && (root.getWidth() <= 0 || root.getHeight() <= 0))) {
                skipped++;
                continue;
            }
            if (listing) {
                entries.put(new JSONObject().put("targetId", window.id).put("title", window.title)
                        .put("engine", window.engine));
                if (entries.length() >= LIMIT) break;
            } else if (window.id.equals(id)) {
                return window.command(root, action, request);
            }
        }
        if (listing) return new JSONObject().put("targets", entries).put("skippedWindowCount", skipped);
        throw new IllegalStateException("运行窗口已关闭或已重新挂载，请重新选择");
    }

    private static IllegalStateException stale() {
        return new IllegalStateException("运行控件已变化，请重新读取窗口后联动");
    }

    private static final class Query {
        final long created = SystemClock.elapsedRealtime();
        final ArrayList<Geometry> views = new ArrayList<>();
    }

    private static final class Window implements View.OnAttachStateChangeListener, Runnable {
        final WeakReference<Activity> owner;
        final String engine, title;
        final boolean activity;
        String id = newId();
        final LinkedHashMap<String, Query> queries = new LinkedHashMap<>();
        final HashMap<Integer, Geometry> bound = new HashMap<>();
        String token;
        long deadline;

        Window(Activity owner, String engine, String title) {
            this.owner = new WeakReference<>(owner);
            this.activity = owner != null;
            this.engine = engine;
            this.title = title;
        }

        static String newId() { return Process.myPid() + ":" + UUID.randomUUID(); }
        @Override public void onViewAttachedToWindow(View root) {}
        @Override public void onViewDetachedFromWindow(View root) {
            end(false);
            queries.clear();
            id = newId();
        }

        @Override public void run() {
            if (token == null) return;
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining > 0) MAIN.postDelayed(this, remaining);
            else end(false);
        }

        JSONObject command(View root, String action, JSONObject request) throws Exception {
            if (token != null && deadline <= SystemClock.elapsedRealtime()) end(false);
            float density = root.getResources().getDisplayMetrics().density;
            if ("query".equals(action)) return query(root, density);
            String key = request.getString("token");
            if (key.isEmpty() || key.length() > 128) throw new IllegalArgumentException("缺少联动凭据");
            if ("begin".equals(action)) {
                if (token != null) throw new IllegalStateException("该窗口正在联动，请先结束上一次联动");
                begin(root, key, request.getString("queryId"), request.getJSONArray("indices"));
                return new JSONObject().put("count", bound.size());
            }
            if (!key.equals(token)) throw new IllegalStateException("联动已失效，请重新读取窗口");
            if ("end".equals(action)) {
                int count = bound.size();
                end(request.getBoolean("keep"));
                return new JSONObject().put("count", count);
            }
            if (!"move".equals(action)) throw new IllegalArgumentException("不支持的联动操作");
            JSONArray changes = request.getJSONArray("changes");
            if (changes.length() > LIMIT) throw new IllegalArgumentException("一次最多移动 128 个控件");
            HashMap<Integer, Delta> plan = new HashMap<>();
            for (int i = 0; i < changes.length(); i++) {
                JSONObject change = changes.getJSONObject(i);
                int index = change.getInt("index");
                Geometry item = bound.get(index);
                if (item == null || plan.containsKey(index)) throw new IllegalArgumentException("控件未绑定或索引重复");
                plan.put(index, new Delta(root, item, change, density));
            }
            // Validate every item first. An invalid tail must not change earlier views.
            for (Delta delta : plan.values()) delta.apply();
            deadline = SystemClock.elapsedRealtime() + IDLE_MS;
            return new JSONObject().put("count", changes.length());
        }

        JSONObject query(View root, float density) throws Exception {
            NodeHostedActions.Tree tree = NodeHostedActions.scan(root, null, true);
            Query snapshot = new Query();
            String queryId = UUID.randomUUID().toString();
            JSONArray nodes = new JSONArray();
            int budget = 140_000; // Keep the UTF-16 Binder payload below 300 KiB.
            for (int i = 0; i < tree.ordered.size(); i++) {
                View view = tree.ordered.get(i);
                JSONObject node = tree.nodes.getJSONObject(i);
                Geometry geometry = editable(root, view) ? new Geometry(view) : null;
                if (geometry == null) node.put("editable", false);
                budget -= node.toString().length() + 1;
                if (budget < 0) { tree.truncated = true; break; }
                nodes.put(node);
                snapshot.views.add(geometry);
            }
            if (queries.size() >= 3) queries.remove(queries.keySet().iterator().next());
            queries.put(queryId, snapshot);
            return new JSONObject().put("targetId", id).put("queryId", queryId)
                    .put("title", title).put("engine", engine)
                    .put("nodes", nodes).put("truncated", tree.truncated)
                    .put("width", root.getWidth()).put("height", root.getHeight()).put("density", density)
                    .put("coordinateSpace", "natural_view_pixels");
        }

        void begin(View root, String key, String queryId, JSONArray indices) throws Exception {
            Query snapshot = queries.get(queryId);
            if (snapshot == null || SystemClock.elapsedRealtime() - snapshot.created > 120_000L) throw stale();
            if (indices.length() < 1 || indices.length() > LIMIT)
                throw new IllegalArgumentException("一次可联动 1 到 128 个控件");
            NodeHostedActions.Tree now = NodeHostedActions.scan(root, null, true);
            HashMap<Integer, Geometry> checked = new HashMap<>();
            for (int i = 0; i < indices.length(); i++) {
                int index = indices.getInt(i);
                if (index < 0 || index >= snapshot.views.size() || index >= now.ordered.size()) throw stale();
                Geometry item = snapshot.views.get(index);
                if (item == null || checked.containsKey(index)) throw new IllegalArgumentException("不可编辑或重复的控件");
                if (item.require(root) != now.ordered.get(index)) throw stale();
                checked.put(index, item);
            }
            queries.remove(queryId);
            bound.putAll(checked);
            token = key;
            deadline = SystemClock.elapsedRealtime() + IDLE_MS;
            MAIN.postDelayed(this, IDLE_MS);
        }

        void end(boolean keep) {
            if (token == null) return;
            MAIN.removeCallbacks(this);
            token = null;
            if (!keep) for (Geometry item : bound.values()) item.restore();
            bound.clear();
        }
    }

    private static boolean editable(View root, View view) {
        return view != root && view.getWidth() > 0 && view.getHeight() > 0
                && view.getScaleX() > 0 && view.getScaleY() > 0
                && view.getRotation() == 0 && view.getRotationX() == 0 && view.getRotationY() == 0
                && !NodeHostedActions.password(view);
    }

    private static final class Geometry {
        final WeakReference<View> view;
        final WeakReference<ViewParent> parent;
        final int id, width, height, left, top;
        final float tx, ty, sx, sy;
        float lastX, lastY, lastScaleX, lastScaleY;

        Geometry(View v) {
            view = new WeakReference<>(v);
            parent = new WeakReference<>(v.getParent());
            id = v.getId();
            width = v.getWidth();
            height = v.getHeight();
            left = v.getLeft();
            top = v.getTop();
            lastX = tx = v.getTranslationX();
            lastY = ty = v.getTranslationY();
            lastScaleX = sx = v.getScaleX();
            lastScaleY = sy = v.getScaleY();
        }

        View require(View root) {
            View v = view.get();
            if (v == null || !v.isAttachedToWindow() || !editable(root,v)
                    || v.getParent() != parent.get() || v.getId() != id
                    || v.getWidth() != width || v.getHeight() != height || v.getLeft() != left || v.getTop() != top
                    || v.getTranslationX() != lastX || v.getTranslationY() != lastY
                    || v.getScaleX() != lastScaleX || v.getScaleY() != lastScaleY) throw stale();
            ViewParent ancestor = v.getParent();
            while (ancestor instanceof View && ancestor != root) ancestor = ancestor.getParent();
            if (ancestor != root) throw stale();
            return v;
        }

        void restore() {
            View v = view.get();
            if (v == null || v.getParent() != parent.get() || v.getId() != id || NodeHostedActions.password(v)) return;
            // Leave transforms that the running app has since taken over untouched.
            if (lastX != tx && v.getTranslationX() == lastX) v.setTranslationX(tx);
            if (lastY != ty && v.getTranslationY() == lastY) v.setTranslationY(ty);
            if (lastScaleX != sx && v.getScaleX() == lastScaleX) v.setScaleX(sx);
            if (lastScaleY != sy && v.getScaleY() == lastScaleY) v.setScaleY(sy);
        }
    }

    private static final class Delta {
        final View v;
        final Geometry item;
        final float x, y, scaleX, scaleY;

        Delta(View root, Geometry item, JSONObject change, float density) {
            this.item = item;
            v = item.require(root);
            scaleX = item.sx + pixels(change, "dw", density) / item.width;
            scaleY = item.sy + pixels(change, "dh", density) / item.height;
            if (scaleX <= 0 || scaleY <= 0) throw new IllegalArgumentException("联动后的宽高必须大于 0");
            // Keep the top-left anchored without changing the script's own pivot.
            x = item.tx + pixels(change, "dx", density) + (scaleX - item.sx) * v.getPivotX();
            y = item.ty + pixels(change, "dy", density) + (scaleY - item.sy) * v.getPivotY();
        }

        private static float pixels(JSONObject change, String field, float density) {
            if (!change.has(field)) return 0;
            Object raw = change.opt(field);
            if (!(raw instanceof Number) || !(Math.abs(((Number)raw).doubleValue()) <= 16384))
                throw new IllegalArgumentException("联动参数 " + field + " 超出范围");
            return ((Number)raw).floatValue() * density;
        }

        void apply() {
            if (item.lastScaleX != scaleX) v.setScaleX(item.lastScaleX = scaleX);
            if (item.lastScaleY != scaleY) v.setScaleY(item.lastScaleY = scaleY);
            if (item.lastX != x) v.setTranslationX(item.lastX = x);
            if (item.lastY != y) v.setTranslationY(item.lastY = y);
        }
    }
}
