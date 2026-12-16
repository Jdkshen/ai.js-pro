package com.jdkshen.aijspro.ui.editor;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;

/** Same-UID live geometry. The script and the editor keep their own lifetimes. */
public final class StudioLive {
    private StudioLive() {}

    public static JSONObject execute(Context context, JSONObject request) throws Exception {
        String action=request.getString("action");
        if ("runtime_targets".equals(action)) return StudioLiveChannel.targets(context);
        String target=request.getString("targetId");
        switch (action) {
            case "runtime_match":
            case "runtime_import":
                JSONObject query=StudioLiveChannel.command(obj("action","query","targetId",target));
                return analyze(request,query);
            case "runtime_begin":
                String token=UUID.randomUUID().toString();
                return StudioLiveChannel.command(obj("action","begin","token",token,"targetId",target,
                        "queryId",request.getString("queryId"),"indices",request.getJSONArray("indices"))).put("token",token);
            case "runtime_move":
                return StudioLiveChannel.command(obj("action","move","token",request.getString("token"),
                        "targetId",target,"changes",request.getJSONArray("changes")));
            case "runtime_end":
                return StudioLiveChannel.command(obj("action","end","token",request.getString("token"),
                        "targetId",target,"keep",request.optBoolean("keep",false)));
            default: throw new IllegalArgumentException("未知窗口操作");
        }
    }

    static JSONObject analyze(JSONObject request, JSONObject query) throws Exception {
        String target=request.getString("targetId");
        float density=(float)query.getDouble("density");
        if ("runtime_import".equals(request.getString("action")))
            return StudioRuntimeMatch.draft(query,density,"live",target);
        JSONObject result=StudioRuntimeMatch.compare(StudioDocument.parseAny(request.get("document").toString()),
                request.optString("pageId"),query,density,"live",target);
        Map<Integer,Boolean> editable=new HashMap<>();
        JSONArray nodes=query.getJSONArray("nodes");
        for (int i=0;i<nodes.length();i++) {
            JSONObject item=nodes.getJSONObject(i);
            editable.put(item.optInt("i",i),item.optBoolean("editable",true));
        }
        JSONArray matches=result.getJSONArray("matches"), indices=new JSONArray();
        for (int i=0;i<matches.length();i++) {
            JSONObject item=matches.getJSONObject(i);
            int index=item.getInt("index");
            boolean can=Boolean.TRUE.equals(editable.get(index));
            item.put("editable",can);
            if (can) indices.put(index);
        }
        return result.put("queryId",query.getString("queryId")).put("indices",indices);
    }

    // Deltas are local to the nearest bound ancestor. Applying a parent move to each child
    // again would make nested layouts move twice. Absolute deltas also make undo idempotent.
    static final class Geometry {
        private final Map<String,Integer> indices=new java.util.LinkedHashMap<>();
        private final String page;
        private final Map<String,int[]> original=new HashMap<>();
        private final Map<String,String> parents=new HashMap<>();

        Geometry(StudioDesign design,JSONObject result) {
            page=result.optString("pageId");
            JSONArray matches=result.optJSONArray("matches");
            for (int i=0;i<matches.length();i++) {
                JSONObject hit=matches.optJSONObject(i);
                if (hit.optBoolean("editable")) indices.put(hit.optString("id"),hit.optInt("index"));
            }
            for (StudioDesign.Layer l:design.layers) if (bound(l)) {
                StudioDesign.Layer parent=anchor(l);
                if (parent!=null) parents.put(l.id,parent.id);
                original.put(l.id,new int[]{l.left-(parent==null?0:parent.left),l.top-(parent==null?0:parent.top),l.w(),l.h()});
            }
        }

        boolean bound(StudioDesign.Layer l) { return page.equals(l.page.id) && indices.containsKey(l.id); }
        StudioDesign.Layer anchor(StudioDesign.Layer l) {
            for (StudioDesign.Layer p=l.parent;p!=null;p=p.parent) if (bound(p)) return p;
            return null;
        }

        JSONArray changes(StudioDesign design, StudioDesign.Drag drag) {
            JSONArray values=new JSONArray();
            for (StudioDesign.Layer l:design.layers) if (bound(l)) {
                int[] start=original.get(l.id);
                StudioDesign.Layer parent=anchor(l);
                if (start==null || !java.util.Objects.equals(parents.get(l.id),parent==null?null:parent.id))
                    throw new IllegalStateException("控件层级已变化，请重新联动");
                int dx=l.left-(parent==null?0:parent.left)-start[0],dy=l.top-(parent==null?0:parent.top)-start[1];
                int w=l.w(), h=l.h();
                if (drag!=null) {
                    for (StudioDesign.Layer at=l;at!=parent;at=at.parent) {
                        if (at==drag.item) {
                            dx+=drag.x-drag.startX;
                            dy+=drag.y-drag.startY;
                            if (at==l) { w=drag.width; h=drag.height; }
                        } else if (drag.flow && at.parent==drag.item.parent) {
                            if (drag.row) dx+=drag.siblingShift(at.index); else dy+=drag.siblingShift(at.index);
                        }
                    }
                }
                values.put(obj("index",indices.get(l.id),"dx",dx,"dy",dy,"dw",w-start[2],"dh",h-start[3]));
            }
            if (values.length()!=indices.size()) throw new IllegalStateException("控件已被删除或改名，请重新联动");
            return values;
        }
    }
}
