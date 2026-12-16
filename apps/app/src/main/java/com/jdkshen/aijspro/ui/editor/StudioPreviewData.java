package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/** Apply test values to a detached page tree, never to the user's document or script. */
final class StudioPreviewData {
    StudioDesign design;
    private final JSONObject source;
    private final int widthDp;
    final JSONObject dataErrors = new JSONObject();
    final StudioDesign.Layer click;
    final String requestedClickId;
    final Map<String,Object> inputs = new HashMap<>();
    final ArrayList<Step> steps = new ArrayList<>();
    int skippedSteps;
    private JSONArray sequence;

    // A dry run validates the declared navigation without constructing Android views.
    StudioPreviewData(JSONObject document, JSONObject request) throws JSONException {
        this(document, request, false);
    }

    static StudioPreviewData forRender(JSONObject document, JSONObject request) throws JSONException {
        return new StudioPreviewData(document, request, true);
    }

    private StudioPreviewData(JSONObject document, JSONObject request, boolean deferSteps) throws JSONException {
        JSONObject draft = StudioPatterns.expand(document);
        if (request.has("data")) {
            JSONObject data = request.optJSONObject("data");
            if (data == null) throw new IllegalArgumentException("data 需要以控件 ID 为键的对象");
            if (draft == document) draft = StudioPatterns.detached(document);
            boolean partial = "partial".equals(request.optString("dataMode"));
            for (Iterator<String> it = data.keys(); it.hasNext();) {
                String key = it.next();
                JSONObject node = StudioV2.find(draft, key);
                try {
                    if (node == null || !node.has("type"))
                        throw new IllegalArgumentException("data." + key + " 找不到对应控件");
                    bind(key, node, data.get(key));
                } catch (IllegalArgumentException invalid) {
                    if (!partial) throw invalid;
                    dataErrors.put(key, invalid.getMessage());
                }
            }
        }
        // Resolve after applying fixture labels so wrapped text and downstream controls reflow.
        widthDp = request.optInt("widthDp");
        design = StudioDesign.preview(StudioLayout.resolve(draft, widthDp));
        boolean interactive = request.has("steps") || request.has("clickId");
        source = !interactive ? null : draft == document ? StudioPatterns.detached(draft) : draft;
        String page = request.optString("pageId", design.pages.get(0).id);
        design.selected = design.find(page);
        if (design.selected == null || design.selected.parent != null)
            throw new IllegalArgumentException("找不到指定 pageId " + page);
        // No arbitrary file reads or asynchronous Glide loads over MCP. Treat paths as placeholders.
        for (StudioDesign.Layer l : design.layers) {
            if ("image".equals(l.type) && l.node.optString("text").startsWith("/")) {
                l.node.put("text", "");
                if (source != null) StudioV2.find(source, l.id).put("text", "");
            }
            if ("input".equals(l.type) && l.node.has("value")) {
                String initial = displayValue(l.node);
                l.node.put("value", initial);
                if (source != null) StudioV2.find(source, l.id).put("value", initial);
                inputs.put(l.id, initial);
            }
        }

        requestedClickId = request.optString("clickId");
        if (request.has("steps")) {
            if (request.has("clickId")) throw new IllegalArgumentException("steps 与 clickId 请只传一项");
            click = null;
            sequence = request.optJSONArray("steps");
            if (sequence == null || sequence.length() == 0 || sequence.length() > 32)
                throw new IllegalArgumentException("steps 需要 1..32 项操作数组");
            if (!deferSteps) walk(step -> true);
        } else if (request.has("clickId")) {
            click = receiver(target(request.opt("clickId"), design.selected, "clickId"));
        } else click = null;
    }

    // Called only after a visible native action has actually set the label.
    // Preserve the original sizing rules and all previous edits, not rounded
    // output coordinates. A fixed-size label only needs its native text changed.
    boolean textChanged(String id, String value) throws JSONException {
        StudioDesign.Layer label = design.find(id);
        if (value.equals(label.node.optString("text"))) return false;
        StudioV2.find(source, id).put("text", value);
        if (!label.node.optBoolean("autoHeight")) {
            label.node.put("text", value);
            return false;
        }
        int index = label.page.index;
        JSONObject resolved = design.doc;
        resolved.getJSONArray("pages").put(index, StudioLayout.previewPage(source, index, widthDp));
        design = StudioDesign.preview(resolved);
        design.selected = design.pages.get(index);
        return true;
    }

    static final class Step {
        final String op, requestedId;
        final StudioDesign.Layer target;
        final Object value;

        Step(String op, String requestedId, StudioDesign.Layer target, Object value) {
            this.op = op;
            this.requestedId = requestedId;
            this.target = target;
            this.value = value;
        }
    }

    boolean hasSteps() { return sequence != null || !steps.isEmpty(); }

    interface StepVisitor {
        boolean perform(Step step) throws JSONException;
    }

    // A clipped page/close action leaves us on the original page. Validate each
    // subsequent target only after the preceding native result is known.
    void walk(StepVisitor visitor) throws JSONException {
        JSONArray sequence = this.sequence;
        this.sequence = null; // Retain masked Step values only, never raw password input.
        String pageId = design.selected.id;
        for (int i = 0; i < sequence.length(); i++) {
            try {
                // A previous setText may have replaced the measured layers.
                StudioDesign.Layer page = design.find(pageId);
                Step step = step(sequence.optJSONObject(i), page);
                steps.add(step);
                JSONObject action = "click".equals(step.op) ? step.target.node.optJSONObject("action") : null;
                if (action != null && "setText".equals(action.optString("type")))
                    target(action.getString("target"), page, "action.target");
                if (!visitor.perform(step) || action == null) continue;
                switch (action.optString("type")) {
                    case "page":
                        pageId = action.getString("target");
                        break;
                    case "close":
                        skippedSteps = sequence.length() - i - 1;
                        return;
                }
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("steps[" + i + "] " + e.getMessage(), e);
            }
        }
    }

    private Step step(JSONObject item, StudioDesign.Layer page) {
        if (item == null) throw new IllegalArgumentException("需要含 op、id 的对象");
        String op = item.optString("op");
        for (Iterator<String> it = item.keys(); it.hasNext();) {
            String key = it.next();
            if (!key.equals("op") && !key.equals("id") && !(key.equals("value") && !op.equals("click")))
                throw new IllegalArgumentException("仅接受 op、id，非点击操作还需要 value");
        }
        StudioDesign.Layer layer = target(item.opt("id"), page, "id");
        Object value = item.opt("value");
        switch (op) {
            case "click":
                return new Step(op, layer.id, receiver(layer), null);
            case "input":
                if (!"input".equals(layer.type) || !(value instanceof String))
                    throw new IllegalArgumentException("input 需要输入框和字符串 value");
                value = maskPassword(layer.node, StudioDocument.literal(value, "value"));
                break;
            case "slide":
                if (!"slider".equals(layer.type))
                    throw new IllegalArgumentException("slide 只能用于 slider");
                int n = StudioDocument.number(value, "value");
                if (n < 0 || n > 100) throw new IllegalArgumentException("slide 的 value 需要 0..100 的整数");
                value = n;
                break;
            case "check":
                if (!("switch".equals(layer.type) || "checkbox".equals(layer.type)) || !(value instanceof Boolean))
                    throw new IllegalArgumentException("check 需要开关或复选框和布尔 value");
                break;
            default:
                throw new IllegalArgumentException("op 仅支持 click、input、slide、check");
        }
        return new Step(op, layer.id, layer, value);
    }

    private StudioDesign.Layer target(Object value, StudioDesign.Layer page, String key) {
        if (!(value instanceof String) || !((String)value).matches("[A-Za-z][A-Za-z0-9_]{0,31}"))
            throw new IllegalArgumentException(key + " 需要有效的控件 ID");
        String id = (String)value;
        StudioDesign.Layer requested = design.find(id);
        if (requested == null) throw new IllegalArgumentException(key + " 找不到控件 " + id);
        if (requested.parent == null) throw new IllegalArgumentException(key + " 不能是页面 " + id);
        if (requested.page != page)
            throw new IllegalArgumentException(key + " " + id + " 属于其他页面，当前 " + page.id + "，请先切换到 pageId=" + requested.page.id);
        if (requested.hidden) throw new IllegalArgumentException(key + " " + id + " 或其父控件已隐藏");
        return requested;
    }

    private static StudioDesign.Layer receiver(StudioDesign.Layer requested) {
        StudioDesign.Layer click = clickReceiver(requested);
        if (click.node.has("action")) return click;
        switch (click.type) {
            case "button": case "materialButton": case "fab": case "switch": case "checkbox":
            case "group": case "card": case "text": case "image":
                return click;
            default: throw new IllegalArgumentException("控件不支持点击 " + requested.id);
        }
    }

    private static StudioDesign.Layer clickReceiver(StudioDesign.Layer child) {
        // Passive labels and images don't swallow a tap on their card. Native
        // controls consume their own gestures even without a design action.
        for (StudioDesign.Layer l = child; l.parent != null; l = l.parent) {
            if (l.node.has("action")) return l;
            switch (l.type) {
                case "text": case "image": case "divider": case "progress":
                case "card": case "group":
                    if (l.node.optBoolean("scroll")) return child;
                    break;
                default: return child;
            }
        }
        return child;
    }

    static String displayValue(JSONObject node) throws JSONException {
        return maskPassword(node, node.getString("value"));
    }

    private static String maskPassword(JSONObject node, String value) {
        if (!node.optBoolean("password")) return value;
        char[] mask = new char[value.codePointCount(0, value.length())];
        Arrays.fill(mask, '•');
        return new String(mask);
    }

    private void bind(String id, JSONObject node, Object value) throws JSONException {
        String key = "data." + id;
        String type = node.getString("type");
        switch (type) {
            case "switch": case "checkbox":
                if (!(value instanceof Boolean)) throw new IllegalArgumentException(key + " 需要布尔值");
                node.put("checked", value);
                return;
            case "slider": case "progress":
                int n = StudioDocument.number(value, key);
                if (n < 0 || n > 100) throw new IllegalArgumentException(key + " 需要 0..100 的整数");
                node.put("value", n);
                return;
            case "image":
                String image = StudioDocument.literal(value, key);
                if (!image.isEmpty() && !image.startsWith("/") && !image.matches("[A-Za-z_][A-Za-z0-9_]*"))
                    throw new IllegalArgumentException(key + " 预览仅支持本地图片资源名");
                node.put("text", image);
                return;
            case "text": case "button": case "materialButton": case "fab": case "input":
                String text = StudioDocument.literal(value instanceof Number ? value.toString() : value, key);
                node.put("input".equals(type) ? "value" : "text", text);
                return;
            default: throw new IllegalArgumentException(key + " 不能直接设置此类控件的值");
        }
    }
}
