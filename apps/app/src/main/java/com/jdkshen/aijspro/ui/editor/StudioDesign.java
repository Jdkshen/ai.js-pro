package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** UI history is local. All document mutations go through the same validator as MCP. */
final class StudioDesign {
    static final String[] TYPES = {"text","button","input","switch","checkbox","slider","progress",
            "image","card","group","divider","materialButton","fab"};
    static final String[] LABELS = {"文本","按钮","输入框","开关","复选框","滑动条","进度条",
            "图片","卡片","容器","分割线","Material 按钮","悬浮按钮"};

    static JSONObject obj(Object... pairs) {
        JSONObject out = new JSONObject();
        try {
            for (int i=0;i<pairs.length;i+=2) out.put((String)pairs[i],pairs[i+1]);
        } catch (JSONException e) { throw new IllegalArgumentException(e); }
        return out;
    }

    static String title(String type) {
        for (int i=0;i<TYPES.length;i++) if (TYPES[i].equals(type)) return LABELS[i];
        return "页面";
    }

    static float offset(float requested, int viewport, float content, float gap, boolean free) {
        float room=viewport-content;
        if (free) {
            // Each end page can reach the center even if it is shorter than the entire strip.
            float safe=Math.min(content*.5f,viewport*.5f);
            return Math.max(safe-content,Math.min(requested,viewport-safe));
        }
        if (room>=0) {
            float pad=Math.min(room*.5f,gap);
            return Math.max(pad,Math.min(requested,room-pad));
        }
        return Math.max(room-gap,Math.min(requested,gap));
    }

    static final class Layer {
        // Keep the editable source (tokens and flow rules) separate from drawing coordinates.
        final JSONObject node, resolved;
        final String id, type;
        final Layer parent, page;
        final int index, depth, left, top;
        final boolean locked, hidden;

        Layer(JSONObject node, JSONObject resolved, Layer parent, int index) {
            this.node = node;
            this.resolved = resolved;
            this.parent = parent;
            this.index = index;
            id = node.optString("id");
            type = node.optString("type","page");
            page = parent == null ? this : parent.page;
            depth = parent == null ? 0 : parent.depth+1;
            left = parent == null ? 0 : parent.left + parent.insets.left + resolved.optInt("x");
            top = parent == null ? 0 : parent.top + parent.insets.top + resolved.optInt("y");
            insets = new StudioLayout.Insets(resolved);
            locked = node.optBoolean("locked") || parent != null && parent.locked;
            hidden = node.optBoolean("hidden") || parent != null && parent.hidden;
        }

        final StudioLayout.Insets insets;
        int contentWidth() { return w() - insets.horizontal(); }
        int contentHeight() { return h() - insets.vertical(); }
        int w() { return resolved.optInt("width"); }
        int h() { return resolved.optInt("height"); }
        boolean flow() { return !"absolute".equals(node.optString("layout","absolute")); }
        JSONArray children() { return node.optJSONArray("children"); }
        String name() {
            if (parent == null) return node.optString("name");
            String text = node.optString("text").trim().replace('\n',' ');
            return title(type) + "  " + (text.isEmpty() || "image".equals(type) ? "#"+id : text);
        }
        boolean inside(Layer outer) {
            for (Layer l = this; l != null; l = l.parent) if (l == outer) return true;
            return false;
        }
    }

    private static final class Revision {
        final JSONObject doc;
        final String selected;
        Revision(JSONObject doc,String selected) { this.doc=doc; this.selected=selected; }
    }

    private final ArrayDeque<Revision> history = new ArrayDeque<>(), future = new ArrayDeque<>();
    final List<Layer> layers = new ArrayList<>(), pages = new ArrayList<>();
    // Layers are concrete render instances. Undo, saving and source export retain the linked draft.
    private final java.util.Map<String,String> owners = new java.util.HashMap<>();
    private final java.util.Set<String> autoStacks = new java.util.HashSet<>();
    boolean hasAutoStack(String id) { return autoStacks.contains(id); }
    JSONObject doc;
    Layer selected;

    StudioDesign(JSONObject initial) {
        restore(new Revision(initial, null));
    }

    private StudioDesign() {}

    /** Read-only snapshot of validated, resolved layers. Derived sizes are not source properties. */
    static StudioDesign preview(JSONObject resolved) {
        StudioDesign design = new StudioDesign();
        design.restore(new Revision(resolved, null), resolved);
        return design;
    }

    private void visit(JSONArray items, JSONArray resolved, Layer parent) {
        if (items == null) return;
        for (int i=0;i<items.length();i++) {
            Layer layer = new Layer(items.optJSONObject(i),resolved.optJSONObject(i),parent,i);
            layers.add(layer);
            if (parent == null) pages.add(layer);
            visit(layer.children(),layer.resolved.optJSONArray("children"),layer);
        }
    }

    Layer find(String id) {
        for (Layer l: layers) if (l.id.equals(id)) return l;
        return null;
    }

    private void restore(Revision rev) {
        restore(rev,StudioLayout.resolve(rev.doc,0));
    }

    private void restore(Revision rev,JSONObject resolved) {
        doc=rev.doc;
        layers.clear();
        pages.clear();
        owners.clear();
        JSONObject canvas = rev.doc == resolved ? doc : StudioPatterns.expand(doc, owners);
        autoStacks.clear();
        for (java.util.Map.Entry<String, StudioPatterns.VerticalItem> row : StudioPatterns.verticalItems(canvas).entrySet()) {
            if (row.getValue().auto) autoStacks.add(owners.get(row.getKey()));
        }
        if (canvas != resolved) StudioPatterns.positionEditableRows(canvas, resolved);
        visit(canvas.optJSONArray("pages"),resolved.optJSONArray("pages"),null);
        selected=find(rev.selected);
        if (selected == null && rev.selected != null) selected = find(rev.selected + "_0");
        if (selected == null) selected=pages.get(0);
    }

    private Revision snapshot() { return new Revision(doc,selected.id); }
    boolean canUndo() { return !history.isEmpty(); }
    boolean canRedo() { return !future.isEmpty(); }
    void undo() {
        if (canUndo()) { future.push(snapshot()); restore(history.pop()); }
    }
    void redo() {
        if (canRedo()) { history.push(snapshot()); restore(future.pop()); }
    }
    void replace(JSONObject next,String id) {
        JSONObject resolved=StudioLayout.resolve(next,0);
        history.push(snapshot());
        if (history.size()>20) history.removeLast();
        future.clear();
        restore(new Revision(next,id),resolved);
    }
    void perform(JSONObject op, String id) {
        replace(StudioV2.edit(doc,op),id);
    }
    void update(Layer layer, JSONObject props) {
        String id = sourceId(layer);
        if (linked(layer)) {
            Layer root = instance(layer);
            if (root != layer) throw new IllegalArgumentException("请先编辑复用组件或拆分，再修改内部图层");
            JSONObject base = StudioV2.find(doc,id);
            if (base.has("repeat")) {
                // Dragging a later row moves the origin by the same delta.
                for (String axis:new String[]{"x","y"}) if (props.has(axis))
                    try { props.put(axis,Math.max(0,base.optInt(axis)+props.getInt(axis)-layer.node.optInt(axis))); }
                    catch (JSONException e) { throw new IllegalArgumentException(e); }
            }
        }
        perform(obj("op","update","id",id,"props",props),layer.id);
    }
    boolean linked(Layer l) { return l != null && owners.containsKey(l.id); }
    String sourceId(Layer l) { return linked(l) ? owners.get(l.id) : l.id; }
    Layer instance(Layer l) {
        if (!linked(l)) return l;
        while (linked(l.parent)) l=l.parent;
        return l;
    }
    private int sourceIndex(Layer parent, String id) {
        JSONArray items=StudioV2.find(doc,parent.id).optJSONArray("children");
        for (int i=0;i<items.length();i++) if (items.optJSONObject(i).optString("id").equals(id)) return i;
        throw new IllegalArgumentException("找不到原图层");
    }
    void delete(Layer l) {
        perform(obj("op","delete","id",sourceId(l)),l.parent == null ? null : l.parent.id);
    }
    void duplicate(Layer l) {
        l=instance(l);
        JSONObject copy = StudioV2.edit(doc,obj("op","duplicate","id",sourceId(l)));
        JSONArray list = l.parent == null ? copy.optJSONArray("pages") : StudioV2.find(copy,l.parent.id).optJSONArray("children");
        JSONObject item = list.optJSONObject(list.length()-1);
        replace(copy,item.optString("id"));
    }

    void move(Layer l, Layer parent, int index) {
        if (parent == null || l.parent == null || parent.children()==null || parent.inside(l))
            throw new IllegalArgumentException("请选择有效的目标容器");
        if (linked(parent) || instance(l)!=l) throw new IllegalArgumentException("请先拆分模板再移动内部图层");
        if (l.parent==parent && l.index==index) return;
        String id=sourceId(l);
        int position;
        if (index>=parent.children().length() || (l.parent==parent && index==parent.children().length()-1)) {
            position=StudioV2.find(doc,parent.id).optJSONArray("children").length()-(l.parent==parent?1:0);
        } else {
            Layer target=find(parent.children().optJSONObject(index).optString("id"));
            position=sourceIndex(parent,sourceId(target));
        }
        JSONObject next = StudioV2.edit(doc,obj("op","move","id",id,"parent",parent.id,"index",position));
        if (l.parent!=parent && !parent.flow()) {
            int x = Math.max(0,Math.min(l.left-parent.left-parent.insets.left,parent.contentWidth()-l.w()));
            int y = Math.max(0,Math.min(l.top-parent.top-parent.insets.top,parent.contentHeight()-l.h()));
            next = StudioV2.edit(next,obj("op","update","id",id,"props",obj("x",x,"y",y)));
        }
        replace(next,l.id);
    }

    String unique(String prefix) {
        int n=1;
        while (find(prefix+n)!=null || StudioV2.find(doc,prefix+n)!=null) n++;
        return prefix+n;
    }

    void addPage() {
        String id = unique("page");
        JSONObject page = obj("id",id,"name","页面 "+(pages.size()+1),"width",selected.page.w(),
                "height",selected.page.h(),"background",StudioGradient.background(selected.page.node,"#FFFFFF"),"children",new JSONArray());
        perform(obj("op","addPage","page",page),id);
    }

    void add(String type, Layer parent) {
        if (parent == null || parent.children()==null) throw new IllegalArgumentException("请先选中页面或容器");
        String id=unique(type);
        int available=Math.max(8,parent.contentWidth()), height=Math.max(8,parent.contentHeight());
        int w=180,h=46;
        switch(type) {
            case "card": case "group": w=290; h=180; break;
            case "image": w=96; h=96; break;
            case "divider": w=290; h=8; break;
            case "fab": w=h=56; break;
            case "input": case "slider": case "progress": w=260; break;
        }
        w=Math.min(w,Math.max(8,available-24)); h=Math.min(h,height);
        int y=12;
        for (Layer l: layers) if (l.parent == parent && !l.hidden)
            y=Math.max(y,l.resolved.optInt("y")+l.h()+12);
        if (y+h>height) y=Math.min(height-h,12+(parent.children().length()%6)*18);
        JSONObject n=obj("type",type,"id",id,"x",Math.min(12,available-w),"y",Math.min(y,height-h),"width",w,"height",h);
        try {
            switch(type) {
                case "group": case "card": n.put("children",new JSONArray()); break;
                case "slider": case "progress": n.put("value",55); break;
                case "fab": n.put("text","＋"); break;
                case "image": n.put("text","ic_launcher"); break;
                case "input": n.put("text","请输入内容"); break;
                case "divider": break;
                default: n.put("text",title(type));
            }
        } catch (JSONException e) { throw new IllegalArgumentException(e); }
        perform(obj("op","add","parent",parent.id,"node",n),id);
    }

    /** A gesture is calculated against the same immutable revision until release. */
    final class Drag {
        final Layer item;
        final boolean resize, flow, row;
        final int startX, startY;
        final Layer[] siblings;
        int x, y, width, height, guideX=-1, guideY=-1, target;

        Drag(Layer item,boolean resize) {
            this.item=item;
            flow=item.parent.flow();
            row="row".equals(item.parent.node.optString("layout"));
            this.resize=resize && !flow;
            startX=x=item.resolved.optInt("x");
            startY=y=item.resolved.optInt("y");
            width=item.w();
            height=item.h();
            target=item.index;
            siblings=flow ? new Layer[item.parent.children().length()] : null;
            if (flow) for (Layer l:layers) if (l.parent==item.parent) siblings[l.index]=l;
        }

        void preview(int dx,int dy,float tolerance) {
            int pw=item.parent.contentWidth(), ph=item.parent.contentHeight();
            guideX=guideY=-1;
            if (resize) {
                width=Math.max(8,Math.min(Math.max(pw-startX,item.w()),item.w()+dx));
                height=Math.max(8,Math.min(Math.max(ph-startY,item.h()),item.h()+dy));
                return;
            }
            boolean fill=item.node.optBoolean("fillWidth");
            int maxX=Math.max(startX,pw-(fill?8:item.w())), maxY=Math.max(startY,ph-item.h());
            x=Math.max(0,Math.min(maxX,startX+dx));
            y=Math.max(0,Math.min(maxY,startY+dy));
            if (flow) {
                if (row) y=startY; else x=startX;
                target=flowTarget(row?dx:dy);
                return;
            }
            if (tolerance>0 && dx!=0 && !fill) {
                Snap sx=snap(item,true,x,width,tolerance);
                if (sx.result+width<=pw) { x=sx.result; guideX=sx.guide; }
            }
            if (tolerance>0 && dy!=0) {
                Snap sy=snap(item,false,y,height,tolerance);
                if (sy.result+height<=ph) { y=sy.result; guideY=sy.guide; }
            }
            if (fill) width=Math.max(8,pw-x);
        }

        // Move through siblings only after crossing their midpoint. The source order
        // remains intact until release, including hidden rows and locked boundaries.
        private int flowTarget(int delta) {
            int index=item.index;
            if (delta==0) return index;
            int step=delta>0 ? 1 : -1;
            int edge=(row?startX:startY)+delta+(step>0?(row?width:height):0);
            for (int i=index+step;i>=0 && i<siblings.length;i+=step) {
                Layer other=siblings[i];
                if (other.hidden) continue;
                if (other.locked || linked(other)) break;
                int mid=other.resolved.optInt(row?"x":"y")+(row?other.w():other.h())/2;
                if (step*(edge-mid)<0) break;
                index=i;
            }
            return index;
        }

        int siblingShift(int index) {
            if (!flow || target==item.index) return 0;
            int amount=(row?width:height)+item.parent.resolved.optInt("gap");
            if (index>=target && index<item.index) return amount;
            if (index<=target && index>item.index) return -amount;
            return 0;
        }

        boolean changed() {
            if (flow) return target!=item.index;
            return resize ? width!=item.w() || height!=item.h() : x!=startX || y!=startY;
        }

        JSONObject props() {
            if (!resize) return obj("x",x,"y",y);
            JSONObject props=new JSONObject();
            try {
                if (width!=item.w()) {
                    props.put("width",width);
                    if (item.node.optBoolean("fillWidth")) props.put("fillWidth",false);
                }
                if (height!=item.h()) {
                    props.put("height",height);
                    if (item.node.optBoolean("autoHeight")) props.put("autoHeight",false);
                }
            } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
            return props;
        }
    }

    /** Snap start, center or end to the parent bounds or a visible sibling, in design dp. */
    static final class Snap {
        int result, guide=-1;
        private float distance;
        private final int size, raw;
        Snap(int pos,int size,float tolerance) {
            result = raw = pos;
            this.size=size;
            distance=tolerance;
        }
        void compare(int start,int width) {
            for(int edge=0;edge<=2;edge++) {
                int line=start+width*edge/2;
                for(int align=0;align<=2;align++) {
                    int target=line-size*align/2;
                    int d=Math.abs(target-raw);
                    if (d<distance && target>=0) { distance=d; result=target; guide=line; }
                }
            }
        }
    }
    Snap snap(Layer l, boolean horizontal, int start, int extent, float tolerance) {
        Snap s=new Snap(start,extent,tolerance);
        s.compare(0,horizontal ? l.parent.contentWidth() : l.parent.contentHeight());
        for (Layer other: layers) if (other!=l && other.parent==l.parent && !other.hidden) {
            s.compare(other.resolved.optInt(horizontal?"x":"y"),horizontal ? other.w() : other.h());
        }
        return s;
    }
}
