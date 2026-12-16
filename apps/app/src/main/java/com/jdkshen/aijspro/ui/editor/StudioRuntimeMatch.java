package com.jdkshen.aijspro.ui.editor;

import com.jdkshen.aijspro.ui.editor.StudioDesign.Layer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;

/** A single read-only ViewHost query. Never execute the project or infer listeners from runtime data. */
public final class StudioRuntimeMatch {
    private StudioRuntimeMatch() {}

    private static final Pattern ID = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,31}");

    public static JSONObject compare(JSONObject document, String pageId, JSONObject queryData,
                                     float density, String sessionId, String targetId) {
        Snapshot snapshot = new Snapshot(queryData, density, sessionId, targetId);
        if (document == null) throw new IllegalArgumentException("需要待匹配的设计稿");
        StudioDesign design = new StudioDesign(document.optInt("version") == 1
                ? StudioV2.upgrade(document) : document);
        Layer page = pageId == null || pageId.isEmpty() ? design.pages.get(0) : design.find(pageId);
        if (page == null || page.parent != null) throw new IllegalArgumentException("找不到指定页面");

        List<Layer> visible = new ArrayList<>();
        Map<String,Integer> labels = new HashMap<>();
        int hidden = 0;
        for (Layer layer : design.layers) {
            if (layer.page != page || layer == page) continue;
            if (layer.hidden) { hidden++; continue; }
            visible.add(layer);
            String key = labelKey(layer.type, layer.node.optString("text"));
            if (key != null) labels.put(key, labels.getOrDefault(key, 0) + 1);
        }

        JSONArray matches = new JSONArray(), missing = new JSONArray();
        for (Layer layer : visible) {
            // An ID conflict cannot be repaired by matching a caption on a different control.
            // The three exporters namespace IDs to avoid collisions with the host's resource table.
            String keyId=layer.id;
            if (!snapshot.ids.containsKey(keyId) && design.find("studio_"+keyId)==null)
                keyId="studio_"+keyId;
            boolean named = snapshot.ids.containsKey(keyId);
            Node hit = snapshot.ids.get(keyId);
            if (!named && !snapshot.truncated) {
                String key = labelKey(layer.type, layer.node.optString("text"));
                if (key != null && labels.getOrDefault(key,0) == 1) {
                    Node candidate = snapshot.labels.get(key);
                    if (candidate != null && candidate.id.isEmpty()) hit = candidate;
                }
            }
            boolean generated=keyId.startsWith("studio_") && !keyId.equals(layer.id);
            if (hit == null || !hit.visible || !(family(layer.type).equals(family(hit.type))
                    || generated && (isContainer(layer.type) && isContainer(hit.type)
                    || "fab".equals(layer.type) && "button".equals(hit.type)
                    || "divider".equals(layer.type) && "group".equals(hit.type)))) {
                missing.put(layer.id);
                continue;
            }
            matches.put(obj("id", layer.id, "index", hit.index, "by", named ? "id" : "text+type",
                    "x", Math.round(hit.x / density), "y", Math.round(hit.y / density),
                    "width", Math.round(hit.width / density), "height", Math.round(hit.height / density),
                    "px", rect(hit.x,hit.y,hit.width,hit.height),
                    "design", rect(layer.left,layer.top,layer.w(),layer.h())));
        }
        if (missing.length() > 0)
            snapshot.warnings.put("无唯一匹配、不可见或类型不符的控件已跳过，未按顺序或位置猜测。");
        return obj("sessionId",sessionId, "targetId",targetId, "pageId",page.id,
                "coordinateSpace","absolute_dp", "density",density, "matches",matches,
                "matchedCount",matches.length(), "unmatchedCount",missing.length(),
                "unmatchedIds",missing, "hiddenCount",hidden, "truncated",snapshot.truncated,
                "warnings",snapshot.warnings, "written",false,
                "notes","x/y 为托管内容原点起算的 dp，px 是原始像素，design 为原设计绝对 dp。未改动稿件。");
    }

    /** A standalone, flat editable draft. A query can omit containers, so depth is not a parent identifier. */
    public static JSONObject draft(JSONObject queryData, float density, String sessionId, String targetId) {
        Snapshot snapshot = new Snapshot(queryData, density, sessionId, targetId);
        int right = 0, bottom = 0;
        for (Node n : snapshot.nodes) {
            if (!n.visible) continue;
            right = Math.max(right,n.x + n.width);
            bottom = Math.max(bottom,n.y + n.height);
        }
        if (right == 0 || bottom == 0) throw new IllegalArgumentException("目标没有可见控件，请在布局完成后重试");
        double scale = Math.min(1,Math.min(800.0 * density/right,2400.0 * density/bottom));
        double dp = scale/density;
        int width = Math.max(240,round(right*dp)), height = Math.max(240,round(bottom*dp));
        JSONArray children = new JSONArray();
        Set<String> reserved = new HashSet<>(snapshot.ids.keySet());
        String pageId = unique(reserved,"runtime");
        boolean limited = false, adjusted = false, images = false;
        for (Node n : snapshot.nodes) {
            // Do not turn a large ScrollView, a list or a generic container into a selectable
            // rectangle over its own children. There is no reliable hierarchy in the flat query.
            if (!n.visible || n.type.isEmpty() || isContainer(n.type)) continue;
            if (children.length() == StudioV2.MAX_NODES) { limited = true; break; }
            String id = snapshot.ids.get(n.id) == n && ID.matcher(n.id).matches() ? n.id : unique(reserved,"live" + (n.index+1));
            int x = clamp(round(n.x*dp),0,width-8), y = clamp(round(n.y*dp),0,height-8);
            int w = clamp(round((n.x+n.width)*dp)-x,8,width-x);
            int h = clamp(round((n.y+n.height)*dp)-y,8,height-y);
            adjusted |= n.x<0 || n.y<0 || n.width*dp<8 || n.height*dp<8;
            JSONObject node = obj("id", id, "type", n.type, "x", x, "y", y, "width", w, "height", h,
                    "text", n.label.isEmpty() ? null : n.label, "password", n.password ? true : null);
            if ("image".equals(n.type)) images = true;
            children.put(node);
        }
        if (children.length()==0) throw new IllegalArgumentException("没有可转换的可见控件，列表容器和自绘内容无法单独还原");
        JSONObject page = obj("id",pageId,"name","运行界面","background","#F5F7FB",
                "width",width,"height",height,"children",children);
        JSONObject document = obj("version",2,"pages",new JSONArray().put(page));
        StudioV2.validate(document);
        snapshot.warnings.put("独立底稿按可见控件平铺，尺寸由控件范围估算。容器层次、自绘内容、样式和业务事件未还原。输入框不保留内容。");
        if (images) snapshot.warnings.put("图片仅保留位置和尺寸。");
        if (adjusted) snapshot.warnings.put("部分控件位于边界外或小于 8 dp，已适配到画布。");
        if (limited) snapshot.warnings.put("仅保留前 128 个可转换控件。");
        if (scale<1) snapshot.warnings.put("原始范围过大，底稿已按 scale 等比缩小。");
        return obj("sessionId",sessionId,"targetId",targetId,"coordinateSpace","absolute_dp",
                "density",density,"scale",scale,"document",document,"pageId",pageId,"nodeCount",children.length(),
                "skippedCount",snapshot.nodes.size()-children.length(),"truncated",limited || snapshot.truncated,
                "sourceLinked",false,"written",false,"warnings",snapshot.warnings);
    }

    private static int round(double value) { return (int)Math.round(value); }
    private static int clamp(int value,int min,int max) { return Math.max(min,Math.min(max,value)); }

    private static String unique(Set<String> used,String stem) {
        String id = stem;
        for (int i=2; !used.add(id); i++) id=stem+"_"+i;
        return id;
    }

    private static JSONObject rect(int x,int y,int width,int height) {
        return obj("x",x,"y",y,"width",width,"height",height);
    }

    private static String family(String type) {
        return "materialButton".equals(type) ? "button" : type;
    }

    private static boolean isContainer(String type) {
        return "group".equals(type) || "card".equals(type);
    }

    private static boolean caption(String type) {
        return "text".equals(type) || "button".equals(family(type))
                || "switch".equals(type) || "checkbox".equals(type);
    }

    private static String labelKey(String type, String label) {
        if (!caption(type) || label.trim().isEmpty() || label.endsWith("…") || label.contains("{{")) return null;
        return family(type) + "\n" + label;
    }

    private static String controlType(String name) {
        String cls = name.substring(name.lastIndexOf('.')+1);
        if (cls.startsWith("Js")) cls = cls.substring(2);
        if (cls.startsWith("AppCompat")) cls = cls.substring(9);
        switch (cls) {
            case "TextView": case "MaterialTextView": return "text";
            case "Button": return "button";
            case "MaterialButton": return "materialButton";
            case "Switch": case "SwitchCompat": case "SwitchMaterial": case "MaterialSwitch": return "switch";
            case "CheckBox": case "MaterialCheckBox": return "checkbox";
            case "EditText": case "TextInputEditText": case "AutoCompleteTextView": return "input";
            case "ImageView": case "ImageButton": case "ShapeableImageView": return "image";
            case "SeekBar": case "Slider": return "slider";
            case "ProgressBar": return "progress";
            case "FloatingActionButton": case "ExtendedFloatingActionButton": return "fab";
            case "CardView": case "MaterialCardView": return "card";
            case "LinearLayout": case "FrameLayout": case "RelativeLayout": case "ConstraintLayout":
            case "ScrollView": case "RecyclerView": case "ListView": case "GridView": return "group";
            default: return "";
        }
    }

    private static final class Node {
        final int index, x, y, width, height;
        final String id, type, label;
        final boolean visible, password;

        Node(JSONObject raw, int position) {
            index = raw.has("i") ? integer(raw,"i",0,4096) : position;
            x = integer(raw,"x",-131072,131072);
            y = integer(raw,"y",-131072,131072);
            width = integer(raw,"w",0,131072);
            height = integer(raw,"h",0,131072);
            visible = Boolean.TRUE.equals(raw.opt("vis")) && width>0 && height>0 && x+width>0 && y+height>0;
            String name = raw.opt("id") instanceof String ? raw.optString("id") : "";
            if (name.startsWith("@+id/") || name.startsWith("@id/") || name.contains(":id/"))
                name = name.substring(name.lastIndexOf('/')+1);
            id = ID.matcher(name).matches() || name.startsWith("studio_") && ID.matcher(name.substring(7)).matches() ? name : "";
            type = raw.optBoolean("isInput") ? "input" : controlType(raw.optString("cls"));
            boolean input = "input".equals(type);
            boolean masked = raw.optBoolean("password") || raw.optBoolean("isPassword");
            password = input && masked;
            boolean sensitive = masked || raw.optBoolean("editable") || raw.optBoolean("isEditable")
                    || raw.optBoolean("sensitive");
            // input.text is always the hint. Even legacy queries may contain live text.
            if (input) label = literal(raw.opt("hint"), StudioDocument.MAX_TEXT);
            else if (!sensitive && caption(type)) label = literal(raw.opt("text"), 41);
            else label = "";
        }

        private static String literal(Object value, int limit) {
            if (!(value instanceof String) || ((String)value).length() > limit) return "";
            try { return StudioDocument.literal(value, "text"); }
            catch (IllegalArgumentException invalid) { return ""; }
        }

        private static int integer(JSONObject node, String key, int min, int max) {
            int value = StudioDocument.number(node.opt(key),key);
            if (value<min || value>max) throw new IllegalArgumentException("ViewHost 控件 "+key+" 超出范围");
            return value;
        }
    }

    private static final class Snapshot {
        final List<Node> nodes = new ArrayList<>();
        final Map<String,Node> ids = new HashMap<>(), labels = new HashMap<>();
        final JSONArray warnings = new JSONArray();
        final boolean truncated;

        Snapshot(JSONObject data, float density, String session, String target) {
            if (session==null || !session.matches("[A-Za-z0-9-]{1,80}") || target==null
                    || target.trim().isEmpty() || target.length()>256 || data==null
                    || !session.equals(data.opt("sessionId")) || !target.equals(data.opt("targetId")))
                throw new IllegalArgumentException("ViewHost 会话或目标已变化，请重新查询");
            if ((data.has("active") && !Boolean.TRUE.equals(data.opt("active")))
                    || data.optBoolean("applying") || data.optBoolean("stale") || data.optBoolean("unknownOutcome"))
                throw new IllegalArgumentException("ViewHost 目标不可用或正在变更，请稍后重新查询");
            if (!"natural_view_pixels".equals(data.opt("coordinateSpace")))
                throw new IllegalArgumentException("需要 ViewHost query 的自然像素坐标");
            if (!(density>=0.1f && density<=16f)) throw new IllegalArgumentException("无效的屏幕密度");
            JSONArray list = data.optJSONArray("nodes");
            // The legacy JS walker reports truncation after adding its 301st record.
            if (list==null || list.length()>301) throw new IllegalArgumentException("需要 ViewHost 控件树，最多 301 项");
            truncated=data.optBoolean("truncated") || list.length()>300;
            if (truncated) warnings.put("ViewHost 控件树不完整，已停用文字匹配。");
            for (int i=0; i<list.length();i++) {
                JSONObject raw = list.optJSONObject(i);
                if (raw==null) throw new IllegalArgumentException("控件 nodes["+i+"] 应为对象");
                Node node = new Node(raw,i);
                nodes.add(node);
                if (!node.id.isEmpty()) index(ids,node.id,node);
                String key = labelKey(node.type,node.label);
                if (key!=null) index(labels,key,node);
            }
        }

        // A repeated key stays ambiguous, including when one item is hidden.
        private static void index(Map<String,Node> map, String key, Node node) {
            map.put(key,map.containsKey(key) ? null : node);
        }
    }
}
