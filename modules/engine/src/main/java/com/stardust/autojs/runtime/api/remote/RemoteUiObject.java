package com.stardust.autojs.runtime.api.remote;

import android.graphics.Rect;
import android.util.Log;

import com.stardust.autojs.runtime.exception.ScriptException;

import org.json.JSONArray;
import org.json.JSONObject;

/** Offline attributes and navigation for isolated scripts; guarded actions re-resolve in the host. */
public final class RemoteUiObject {

    private static final String TAG = "RemoteUiObject";

    private final RemoteAutomationBridge.Backend mBackend;
    /** 与主进程约定的选择器 JSON（只含契约支持的字段）。 */
    private final String mSelectorJson;
    /** 该节点在 findNodes 结果中的序号（契约 clickNode/setTextNode 的 index）。 */
    private final int mIndex;
    private final JSONObject mNode;
    /** true=选择器可直接下发给主进程（动作按 selector+index）；false=含本地过滤（动作走坐标）。 */
    private final boolean mProxyableSelector;
    /** R07：快照代次（每次向宿主取树自增）；不同代次的身份/游标不能混用。 */
    private final int mGeneration;
    /** R07：由宿主快照字段派生的可比较身份 token（path+id/class/pkg/text/desc/bounds/深度…）。 */
    private final String mToken;
    /** SEC-03: host run owning this node's display; a coordinate click sends it with the provider call. */
    private final String mAuthRunId;

    RemoteUiObject(RemoteAutomationBridge.Backend backend, String selectorJson, int index,
                   JSONObject node, boolean proxyableSelector) {
        this(backend, selectorJson, index, node, proxyableSelector, 0);
    }

    RemoteUiObject(RemoteAutomationBridge.Backend backend, String selectorJson, int index,
                   JSONObject node, boolean proxyableSelector, int generation) {
        this(backend, selectorJson, index, node, proxyableSelector, generation, null);
    }

    RemoteUiObject(RemoteAutomationBridge.Backend backend, String selectorJson, int index,
                   JSONObject node, boolean proxyableSelector, int generation, String authRunId) {
        mBackend = backend;
        mSelectorJson = selectorJson == null ? "{}" : selectorJson;
        mIndex = index;
        mNode = node == null ? new JSONObject() : node;
        mProxyableSelector = proxyableSelector;
        mGeneration = generation;
        mToken = tokenOf(mNode);
        mAuthRunId = authRunId;
    }

    // ---- 节点属性（与 UiObject 同名，脚本直接调用） --------------------------

    public String text() {
        return password() ? "" : mNode.optString("text", "");
    }

    public String desc() {
        return mNode.optString("desc", "");
    }

    public String id() {
        return mNode.optString("id", "");
    }

    public String className() {
        return mNode.optString("className", "");
    }

    public String packageName() {
        return mNode.optString("packageName", "");
    }

    public boolean clickable() {
        return mNode.optBoolean("clickable", false);
    }

    public boolean enabled() {
        return mNode.optBoolean("enabled", false);
    }

    public boolean scrollable() {
        return mNode.optBoolean("scrollable", false);
    }

    public int depth() {
        return mNode.optInt("depth", -1);
    }

    public int indexInParent() {
        return mNode.optInt("indexInParent", -1);
    }

    /** 节点在屏幕上的边界；快照里没有时返回空 Rect（0,0,0,0）。 */
    public Rect bounds() {
        JSONArray array = mNode.optJSONArray("bounds");
        if (array == null || array.length() < 4) {
            return new Rect();
        }
        return new Rect(array.optInt(0), array.optInt(1), array.optInt(2), array.optInt(3));
    }

    /** 契约里的节点路径（从根窗口到该节点的子下标序列），JSON 字符串。 */
    public String path() {
        JSONArray array = mNode.optJSONArray("path");
        return array == null ? "[]" : array.toString();
    }

    // ---- R07：可判过期的宿主快照 token / 代次 --------------------------------

    /**
     * 由宿主快照字段派生的身份 token（同一个节点在两次快照里 token 相同）。
     *
     * <p>解析协议没有宿主侧稳定的节点句柄，这里用宿主真正下发的字段组合出最严格的可用身份：
     * path + id + className + packageName + text/desc（密码节点不含明文）+ bounds + depth +
     * indexInParent + childCount。列表复用/插入删除后复用了同一个 path 时，只要内容或几何
     * 有变化 token 就会不同，{@link #isStale()} 因而能判过期。
     */
    public String token() {
        return mToken;
    }

    /** 该节点来自哪一次宿主快照；配合 {@link #token()} 判断是否过期。 */
    public int generation() {
        return mGeneration;
    }

    /**
     * 重新向宿主确认这个节点现在是否仍然存在且身份未变。
     *
     * <p>返回 true 表示「快照已过期」：节点消失、被别的节点复用（token 不同）或查询失败。
     * 动作入口本来就会用 path+属性保护选择器重新匹配，不会因为过期而误点别的节点；
     * 这个方法让脚本可以显式判断过期，而不必依赖动作返回 false 去猜。
     */
    public boolean isStale() {
        try {
            JSONObject current = live(true);
            return current == null || !tokenOf(current).equals(mToken);
        } catch (Throwable error) {
            return true;
        }
    }

    private static String tokenOf(JSONObject node) {
        if (node == null) { return ""; }
        boolean password = node.optBoolean("password", false);
        return "path=" + (node.optJSONArray("path") == null ? "[]" : node.optJSONArray("path"))
                + ";id=" + node.optString("id", "")
                + ";class=" + node.optString("className", "")
                + ";pkg=" + node.optString("packageName", "")
                + ";text=" + (password ? "" : node.optString("text", ""))
                + ";desc=" + node.optString("desc", "")
                + ";bounds=" + (node.optJSONArray("bounds") == null ? "[]" : node.optJSONArray("bounds"))
                + ";depth=" + node.optInt("depth", -1)
                + ";index=" + node.optInt("indexInParent", -1)
                + ";childCount=" + node.optInt("childCount", -1);
    }

    /** Revalidate the node against the live window instead of treating a snapshot as live. */
    public boolean exists() {
        try { return live(false) != null; }
        catch (Throwable error) { throw wrap("exists", error); }
    }

    /** Match the original identity, never retry an action against a different path/old coordinates. */
    int boundDisplayId() { return mNode.optInt("displayId", 0); }
    int boundWindowId() { return mNode.optInt("windowId", -1); }

    private JSONObject identity(boolean strictContent) throws Exception {
        JSONArray path = mNode.optJSONArray("path");
        if (path == null) return null;
        JSONObject selector = new JSONObject().put("path", new JSONArray(path.toString()));
        if (boundDisplayId() > 0) {
            if (boundWindowId() < 0) return null;
            selector.put("displayId", boundDisplayId()).put("windowId", boundWindowId());
        }
        for (String key : new String[]{"id", "className", "packageName"})
            if (!mNode.optString(key, "").isEmpty()) selector.put(key, mNode.getString(key));
        if (strictContent || mNode.optString("id", "").isEmpty())
            for (String key : new String[]{"text", "desc"})
                if (mNode.has(key) && !(key.equals("text") && password())) selector.put(key, mNode.optString(key, ""));
        return selector;
    }
    private JSONObject live(boolean strict) throws Exception {
        JSONObject selector = identity(strict);
        if (selector == null && !mProxyableSelector) return null;
        String raw = mBackend.getNodeInfo(selector == null ? mSelectorJson : selector.toString(), selector == null ? mIndex : 0);
        if (raw == null || raw.isEmpty() || "null".equals(raw)) return null;
        JSONObject value = new JSONObject(raw);
        if (boundDisplayId() > 0 && (boundDisplayId() != value.optInt("displayId", -1)
                || boundWindowId() != value.optInt("windowId", -1))) return null;
        return value.length() == 0 ? null : value;
    }
    boolean action(String name, Object... values) {
        try {
            JSONObject selector = identity(true);
            if (selector == null) return false;
            JSONArray args = new JSONArray(); for (Object value : values) args.put(value);
            return mBackend.nodeAction(selector.toString(), 0, name, args.toString());
        } catch (Throwable error) { throw wrap(name, error); }
    }
    public boolean click() {
        try { JSONObject selector = identity(true); return selector != null && mBackend.clickNode(selector.toString(), 0); }
        catch (Throwable error) { throw wrap("click", error); }
    }
    public boolean longClick() {
        try { JSONObject selector = identity(true); return selector != null && mBackend.longClickNode(selector.toString(), 0); }
        catch (Throwable error) { throw wrap("longClick", error); }
    }
    public boolean setText(String text) {
        try {
            JSONObject selector = identity(true); String value = text == null ? "" : text;
            if (selector == null || !mBackend.setTextNode(selector.toString(), 0, value)) return false;
            mNode.put("text", password() ? "" : value); return true;
        } catch (Throwable error) { throw wrap("setText", error); }
    }
    public boolean clickCenter() {
        try {
            JSONObject current = live(true); if (current == null) return false;
            JSONArray bounds = current.optJSONArray("bounds");
            if (bounds == null || bounds.length() != 4) return false;
            int left = bounds.getInt(0), top = bounds.getInt(1), right = bounds.getInt(2), bottom = bounds.getInt(3);
            if (left < 0 || top < 0 || right <= left || bottom <= top) return false;
            int x = (int) (((long) left + right) / 2), y = (int) (((long) top + bottom) / 2);
            if (boundDisplayId() > 0) {
                android.content.Context context = com.stardust.app.GlobalAppContext.get();
                if (context == null) return false;
                // The node was produced by a display-bound selector; keep its owning host run
                // so the provider can verify runId <-> displayId instead of trusting the id.
                return com.stardust.autojs.execution.ScriptUiDisplay.forDisplay(boundDisplayId(), mAuthRunId)
                        .tap(context, x, y);
            }
            return mBackend.click(x, y);
        } catch (Throwable error) { throw wrap("clickCenter", error); }
    }
    public boolean scrollForward() { return action("scrollForward"); }
    public boolean scrollBackward() { return action("scrollBackward"); }
    public boolean scrollUp() { return action("scrollUp"); }
    public boolean scrollDown() { return action("scrollDown"); }
    public boolean scrollLeft() { return action("scrollLeft"); }
    public boolean scrollRight() { return action("scrollRight"); }
    public boolean copy() { return action("copy"); }
    public boolean cut() { return action("cut"); }
    public boolean paste() { return action("paste"); }
    public boolean select() { return action("select"); }
    public boolean collapse() { return action("collapse"); }
    public boolean expand() { return action("expand"); }
    public boolean dismiss() { return action("dismiss"); }
    public boolean show() { return action("show"); }
    public boolean contextClick() { return action("contextClick"); }
    public boolean focus() { return action("focus"); }
    public boolean clearFocus() { return action("clearFocus"); }
    public boolean accessibilityFocus() { return action("accessibilityFocus"); }
    public boolean clearAccessibilityFocus() { return action("clearAccessibilityFocus"); }
    public boolean setSelection(int start, int end) {
        if (start < 0 || end < start) throw new IllegalArgumentException("setSelection 需要 0 <= start <= end");
        return action("setSelection", start, end);
    }
    public boolean setProgress(float value) {
        if (!Float.isFinite(value)) throw new IllegalArgumentException("setProgress 需要有限数字");
        return action("setProgress", value);
    }
    public boolean scrollTo(int row, int column) {
        if (row < 0 || column < 0) throw new IllegalArgumentException("scrollTo 行列不能为负数");
        return action("scrollTo", row, column);
    }

    // Read-only scalar snapshot attributes; mutations always go through the live host.
    public boolean editable() { return mNode.optBoolean("editable", false); }
    public boolean checkable() { return mNode.optBoolean("checkable", false); }
    public boolean checked() { return mNode.optBoolean("checked", false); }
    public boolean focusable() { return mNode.optBoolean("focusable", false); }
    public boolean focused() { return mNode.optBoolean("focused", false); }
    public boolean selected() { return mNode.optBoolean("selected", false); }
    public boolean longClickable() { return mNode.optBoolean("longClickable", false); }
    public boolean visibleToUser() { return mNode.optBoolean("visibleToUser", false); }
    public boolean password() { return mNode.optBoolean("password", false); }
    public boolean accessibilityFocused() { return mNode.optBoolean("accessibilityFocused", false); }
    public boolean contextClickable() { return mNode.optBoolean("contextClickable", false); }
    public boolean contentInvalid() { return mNode.optBoolean("contentInvalid", false); }
    public RangeInfo getRangeInfo() {
        if (!mNode.has("rangeInfo") || mNode.isNull("rangeInfo")) return null;
        try {
            JSONObject range = mNode.getJSONObject("rangeInfo");
            Object rawType=range.get("type");
            if (!(rawType instanceof Number)) throw new IllegalArgumentException("rangeInfo.type 必须是数字");
            double type=((Number)rawType).doubleValue();
            if (!Double.isFinite(type) || type < 0 || type > Integer.MAX_VALUE || type != Math.floor(type))
                throw new IllegalArgumentException("rangeInfo.type 不是非负整数");
            return new RangeInfo((int)type, rangeNumber(range,"min"), rangeNumber(range,"max"), rangeNumber(range,"current"));
        } catch (Exception error) { throw new ScriptException("无效 rangeInfo 数据：" + error.getMessage(), error); }
    }
    private static float rangeNumber(JSONObject range, String key) throws Exception {
        Object raw = range.get(key);
        if (!(raw instanceof Number)) throw new IllegalArgumentException("rangeInfo."+key+" 必须是数字");
        double value = ((Number)raw).doubleValue();
        if (!Double.isFinite(value) || Math.abs(value) > Float.MAX_VALUE)
            throw new IllegalArgumentException("rangeInfo."+key+" 超出有限 float 范围");
        return (float)value;
    }
    /** Snapshot equivalent of AccessibilityNodeInfoCompat.RangeInfoCompat. */
    public static final class RangeInfo {
        private final int type;
        private final float min, max, current;
        public RangeInfo(int type, float min, float max, float current) {
            this.type=type; this.min=min; this.max=max; this.current=current;
        }
        public int getType() { return type; }
        public float getMin() { return min; }
        public float getMax() { return max; }
        public float getCurrent() { return current; }
    }

    public boolean isHierarchically() { return mNode.optBoolean("isHierarchically", false); }
    public boolean multiLine() { return mNode.optBoolean("multiLine", false); }
    public boolean dismissable() { return mNode.optBoolean("dismissable", false); }
    public int drawingOrder() { return mNode.optInt("drawingOrder", 0); }
    public int row() { return mNode.optInt("row", -1); }
    public int column() { return mNode.optInt("column", -1); }
    public int rowCount() { return mNode.optInt("rowCount", 0); }
    public int columnCount() { return mNode.optInt("columnCount", 0); }
    public int rowSpan() { return mNode.optInt("rowSpan", 0); }
    public int columnSpan() { return mNode.optInt("columnSpan", 0); }
    public Rect boundsInParent() {
        JSONArray a = mNode.optJSONArray("boundsInParent");
        return a == null || a.length() < 4 ? new Rect() : new Rect(a.optInt(0), a.optInt(1), a.optInt(2), a.optInt(3));
    }
    private java.util.List<RemoteUiObject> relatives(int length, boolean direct) {
        java.util.List<RemoteUiObject> result = new java.util.ArrayList<>();
        try {
            if (live(true) == null) return result;
            JSONArray path = mNode.optJSONArray("path"); if (path == null) return result;
            JSONArray all = RemoteUiSelector.snapshotNodes(mBackend, boundDisplayId(), boundWindowId());
            for (int i = 0; i < all.length(); i++) {
                JSONObject raw = all.optJSONObject(i); if (raw == null) continue;
                JSONArray other = raw.optJSONArray("path"); if (other == null) continue;
                if (direct && other.length() != length || !direct && other.length() <= path.length()) continue;
                int common = Math.min(path.length(), other.length()); boolean match = true;
                for (int j = 0; j < common; j++) if (path.getInt(j) != other.getInt(j)) { match = false; break; }
                if (match) result.add(new RemoteUiObject(mBackend, "{}", 0, raw, false, mGeneration, mAuthRunId));
            }
            return result;
        } catch (Throwable error) { throw wrap("遍历", error); }
    }
    public RemoteUiObject parent() {
        JSONArray path = mNode.optJSONArray("path");
        if (path == null || path.length() == 0) return null;
        java.util.List<RemoteUiObject> values = relatives(path.length()-1, true);
        return values.isEmpty() ? null : values.get(0);
    }
    public RemoteUiObjectCollection children() {
        JSONArray path = mNode.optJSONArray("path");
        return new RemoteUiObjectCollection(path == null ? java.util.Collections.emptyList() : relatives(path.length()+1, true));
    }
    public RemoteUiObject child(int index) {
        if (index < 0) throw new IllegalArgumentException("child.index 不能为负数");
        for (RemoteUiObject child : children()) if (child.indexInParent() == index) return child;
        return null;
    }
    public int childCount() { return mNode.has("childCount") ? mNode.optInt("childCount", 0) : children().size(); }
    public RemoteUiObjectCollection find(RemoteUiSelector selector) {
        if (selector == null) throw new IllegalArgumentException("find 需要选择器");
        return selector.findWithin(this);
    }
    public RemoteUiObject findOne(RemoteUiSelector selector) {
        RemoteUiObjectCollection result = find(selector); return result.empty() ? null : result.get(0);
    }
    public java.util.List<RemoteUiObject> findByText(String text) {
        java.util.List<RemoteUiObject> values = new java.util.ArrayList<>();
        for (RemoteUiObject value : find(new RemoteUiSelector(boundDisplayId(), mAuthRunId).textContains(text))) values.add(value);
        return values;
    }
    public java.util.List<RemoteUiObject> findByViewId(String id) {
        java.util.List<RemoteUiObject> values = new java.util.ArrayList<>();
        for (RemoteUiObject value : find(new RemoteUiSelector(boundDisplayId(), mAuthRunId).id(id))) values.add(value);
        return values;
    }
    boolean isDescendantOf(RemoteUiObject root) {
        JSONArray parent = root.mNode.optJSONArray("path"), path = mNode.optJSONArray("path");
        if (parent == null || path == null || path.length() <= parent.length()) return false;
        for (int i = 0; i < parent.length(); i++) if (parent.optInt(i, -1) != path.optInt(i, -2)) return false;
        return root.packageName().equals(packageName());
    }

    @Override
    public String toString() {
        return "RemoteUiObject{class=" + className() + ", text=" + text()
                + ", id=" + id() + ", bounds=" + bounds() + "}";
    }

    private ScriptException unsupported(String api) {
        return new ScriptException("隔离进程暂不支持 UiObject." + api + "()（批一未代理，可改用 selector 链）");
    }

    private ScriptException wrap(String api, Throwable error) {
        if (error instanceof ScriptException) {
            return (ScriptException) error;
        }
        Log.w(TAG, "remote node action failed: " + api, error);
        String message = error == null ? "未知错误" : error.getMessage();
        return new ScriptException("主进程自动化服务调用失败（UiObject." + api + "）：" + message, error);
    }
}
