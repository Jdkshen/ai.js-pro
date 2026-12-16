package com.jdkshen.aijspro.ui.editor;

import com.jdkshen.aijspro.ui.editor.StudioLegacy.Row;
import com.jdkshen.aijspro.ui.editor.StudioLegacyLiteral.Edit;
import com.jdkshen.aijspro.ui.editor.StudioLegacyXml.Field;
import com.jdkshen.aijspro.ui.editor.StudioLegacyXml.Tag;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.jdkshen.aijspro.ui.editor.StudioLegacy.blocked;
import static com.jdkshen.aijspro.ui.editor.StudioLegacyPosition.coordinate;
import static com.jdkshen.aijspro.ui.editor.StudioLegacyPosition.inset;

/** Patch the first static layout in situ. JS code and its listener registrations are never regenerated.
 * XML offsets belong to one parse only. Reparse after updating attributes before moving sibling slots. */
final class StudioRewrite {
    private static final String[] WIDTH = {"w", "width", "layout_width"};
    private static final String[] HEIGHT = {"h", "height", "layout_height"};
    private static final String[] LEFT = {"marginLeft", "layout_marginLeft"};
    private static final String[] TOP = {"marginTop", "layout_marginTop"};
    private static final String[] BG = {"bg", "background", "backgroundColor"};

    private static boolean frame(Tag t) {
        return t != null && ("frame".equals(t.name) || "android.widget.FrameLayout".equals(t.name));
    }

    private static String value(Field f) { return f == null ? null : f.value; }

    private static int dp(Field f, int fallback) {
        String s = value(f);
        if (s == null || !s.matches("-?[0-9]{1,4}(dp)?")) return fallback;
        return Integer.parseInt(s.replace("dp",""));
    }

    private static int dim(Field f, int fallback) {
        int n = dp(f, fallback);
        return n >= 8 && n <= 2400 ? n : fallback;
    }

    private static int bounded(int v) { return Math.max(0, Math.min(2400, v)); }

    static void readRadius(JSONObject node, Row row) throws JSONException {
        String attr=row.radiusAttr();
        int radius=attr==null ? -1 : dp(row.tag.get(attr),-1);
        if (radius>=0 && radius<=200) node.put("radius",radius);
        else if ("card".equals(node.optString("type"))) node.put("radius",12);
    }

    private static String radiusProblem(Row row) {
        String attr=row==null ? null : row.radiusAttr();
        if (attr==null) return "原控件没有可直接设置的圆角属性。可手动用 card 包裹并设置 cardCornerRadius，保留内部控件 ID";
        Tag tag=row.tag;
        if ("radius".equals(attr) && tag.get("circle","radiusTopLeft","radiusTopRight","radiusBottomLeft","radiusBottomRight")!=null)
            return "图片使用圆形或单独圆角，请在原布局调整对应的圆角";
        Field current=tag.get(attr);
        if (tag.get("app:"+attr)!=null || current!=null && dp(current,-1)<0)
            return attr+" 含绑定、资源、百分比或特殊单位，请在原布局中修改";
        return null;
    }

    static JSONObject canvas(StudioLegacy old, JSONObject flow) {
        JSONObject result = StudioV2.upgrade(flow);
        try {
            JSONArray items = flow.getJSONObject("root").getJSONArray("children");
            JSONArray source = old.document().getJSONObject("root").getJSONArray("children");
            JSONObject page = result.getJSONArray("pages").getJSONObject(0);
            JSONArray rows = page.getJSONArray("children");
            int padding = flow.getJSONObject("root").getInt("padding"), y = padding;
            int bottom = page.getInt("height");
            int pageW=dim(old.root.get(WIDTH),340),pageH=dim(old.root.get(HEIGHT),0);
            if (pageW>=240 && pageW<=800) page.put("width",pageW);
            for (int i=0; i<items.length(); i++) {
                JSONObject n=rows.getJSONObject(i);
                int index=indexOf(source, n.getString("id"));
                if (index<0) continue;
                Row row=old.rows.get(index);
                Tag tag=row.tag;
                readRadius(n,row);
                int w=dim(tag.get(WIDTH), n.getInt("width"));
                int h=dim(tag.get(HEIGHT), n.getInt("height"));
                int x=padding+coordinate(tag,0,inset(tag,0),inset(tag,2),page.getInt("width")-2*padding,w,0);
                int top=frame(tag.parent) ? padding+coordinate(tag,1,inset(tag,1),inset(tag,3),
                        (pageH>0?pageH:page.getInt("height"))-2*padding,h,0) : y+inset(tag,1);
                n.put("width",w).put("height",h);
                n.put("x",bounded(x+dp(tag.get("translationX"),0)));
                n.put("y",bounded(top+dp(tag.get("translationY"),0)));
                y=top+h+8+inset(tag,3);
                bottom=Math.max(bottom,n.getInt("y")+h+padding);
                String bg=StudioLegacy.color(tag.get(BG));
                if (bg!=null) n.put("background",bg);
                int inset=dp(tag.get("padding"), -1);
                if (inset>=0 && inset<=96) n.put("padding",inset);
                String visibility=value(tag.get("visibility"));
                if ("gone".equals(visibility) || "invisible".equals(visibility)) n.put("hidden",true);
                String alpha=value(tag.get("alpha"));
                if (alpha!=null && alpha.matches("(?:0?(?:\\.[0-9]+)?|1(?:\\.0+)?)") && !alpha.isEmpty())
                    n.put("alpha",Math.round(Float.parseFloat(alpha)*100));
                if ("bold".equals(value(tag.get("textStyle")))) n.put("bold",true);
                String gravity=value(tag.get("gravity"));
                if ("center".equals(gravity)) n.put("align","center");
                if ("start|center_vertical".equals(gravity)) n.put("align","start");
                if ("end|center_vertical".equals(gravity)) n.put("align","end");
            }
            page.put("height",pageH>=240?pageH:bounded(bottom));
            StudioV2.validate(result);
            return result;
        } catch (JSONException e) { throw blocked("原布局坐标无法解析"); }
    }

    private static int indexOf(JSONArray list,String id) throws JSONException {
        for (int i=0;i<list.length();i++) if (id.equals(list.getJSONObject(i).getString("id"))) return i;
        return -1;
    }

    /** Compare against the imported layout, before any XML edits. Never reflow the imported
     * document: doing so would silently turn a flow-layout change into fixed coordinates. */
    static final class Changes {
        private static final int LIMIT=32;
        private final List<String> applied=new ArrayList<>(), design=new ArrayList<>(), rejected=new ArrayList<>(), skipped=new ArrayList<>();
        private final JSONObject reasons=new JSONObject();
        private final boolean reporting;

        Changes() { this(true); }
        private Changes(boolean reporting) { this.reporting=reporting; }

        // Only a caller receiving a field-level report may accept partial style edits.
        // Revert the skipped change on a detached copy before either patcher sees it.
        private void skip(JSONObject node, JSONObject original, String key, String reason) throws JSONException {
            String field=node.getString("id")+"."+key;
            if (!reporting) throw blocked(field+" "+reason);
            List<String> fields="action".equals(key)?design:skipped;
            fields.add(field);
            if (fields.size()<=LIMIT) reasons.put(field,reason);
            if (original!=null && original.has(key)) node.put(key,original.get(key));
            else node.remove(key);
        }

        private void inspect(JSONObject baseline, JSONObject node, JSONObject theme,
                             StudioLegacy old, StudioLegacyTree nested) throws JSONException {
            boolean tree=nested!=null;
            String id=node.getString("id");
            JSONObject original=StudioV2.find(baseline,id);
            // Only working on a detached copy. Never write image paths or generated template IDs into old XML.
            for (String field : new String[]{"backgroundImage", "backgroundScale"})
                if (node.has(field)) skip(node,original,field,"图片背景请使用工作室组件，保留旧 XML 背景");
            if (StudioBackground.inline(node))
                skip(node,original,"background","图片背景请使用工作室组件，保留旧 XML 背景");
            // Preserve the original key for diagnostics before gradient normalization.
            if (node.has("gradient")) {
                skip(node,original,"gradient","保留原 XML 背景，请导出独立组件使用渐变");
                if (!node.has("background") && original!=null && original.has("background"))
                    node.put("background",original.get("background"));
            }
            StudioLayout.resolveColors(node,theme);
            boolean page=!node.has("type");
            Set<String> keys=new LinkedHashSet<>();
            for (JSONObject obj:new JSONObject[]{node,original}) if (obj!=null)
                for (Iterator<String> it=obj.keys();it.hasNext();) keys.add(it.next());
            for (String key:keys) {
                // The patchers below enforce identity, type and sibling constraints.
                if ("id".equals(key) || "type".equals(key) || "children".equals(key)) continue;
                if (original!=null && !different(original,node,key)) continue;
                String field=id+"."+key;
                switch (key) {
                    case "action":
                        if (original==null || !original.has(key) || !node.has(key)
                                || !StudioLegacy.same(original.get(key),node.get(key)))
                            skip(node,original,key,"动作仅用于设计预览，原业务监听器保持不变");
                        break;
                    case "radius":
                        Row row=null;
                        if (tree) row=nested.row(id);
                        else if (original!=null) {
                            JSONArray rows=baseline.getJSONArray("pages").getJSONObject(0).getJSONArray("children");
                            int index=indexOf(rows,id);
                            if (index>=0) row=old.rows.get(index);
                        }
                        String problem=radiusProblem(row);
                        if (problem==null) applied.add(field);
                        else skip(node,original,key,problem);
                        break;
                    case "background":
                        if (node.has(key) && !node.optString(key).matches("#[0-9a-fA-F]{6}"))
                            skip(node,original,key,"旧 XML 只回写纯色背景，请使用 #RRGGBB 或导出独立组件");
                        else applied.add(field);
                        break;
                    case "locked": case "allowOverlap": case "name":
                        design.add(field);
                        break;
                    case "padding":
                        (page && !tree ? rejected : applied).add(field);
                        break;
                    case "value":
                        (tree && "input".equals(node.optString("type")) && node.has("value")
                                ? applied : rejected).add(field);
                        break;
                    case "checked":
                        (original==null && ("checkbox".equals(node.optString("type")) ||
                                "switch".equals(node.optString("type"))) ? applied : rejected).add(field);
                        break;
                    case "x": case "y": case "width": case "height": case "text": case "color":
                    case "size": case "hidden": case "alpha": case "bold": case "align":
                        applied.add(field);
                        break;
                    default:
                        rejected.add(field);
                }
            }
            JSONArray children=node.optJSONArray("children");
            if (children==null) return;
            JSONArray prior=original==null ? null : original.optJSONArray("children");
            boolean reordered=prior==null || prior.length()!=children.length();
            for (int i=0;i<children.length();i++) {
                JSONObject child=children.getJSONObject(i);
                if (!reordered && !child.getString("id").equals(prior.getJSONObject(i).getString("id"))) reordered=true;
                inspect(baseline,child,theme,old,nested);
            }
            if (reordered) applied.add(id+".children");
        }

        void report(JSONObject result) throws JSONException {
            result.put("appliedFields",new JSONArray(applied.subList(0,Math.min(LIMIT,applied.size()))))
                    .put("designOnlyFields",new JSONArray(design.subList(0,Math.min(LIMIT,design.size()))))
                    .put("unsupportedFields",new JSONArray(skipped.subList(0,Math.min(LIMIT,skipped.size()))))
                    .put("skippedReasons",reasons)
                    .put("fieldsTruncated",applied.size()>LIMIT || design.size()>LIMIT || skipped.size()>LIMIT);
        }
    }

    static String apply(StudioLegacy old,JSONObject doc) {
        return apply(old,doc,new Changes(false));
    }

    static String apply(StudioLegacy old,JSONObject doc,Changes changes) {
        StudioV2.validate(doc);
        if (StudioPatterns.uses(doc))
            throw blocked("旧内联布局不能直接写入 repeat 或 symbol，请导出组件并用展开后的 ID 绑定业务");
        try {
            // Theme references belong to the design document. Legacy XML accepts color literals only.
            doc=new JSONObject(doc.toString());
            JSONObject theme=doc.optJSONObject("theme");
            if (doc.remove("theme")!=null) changes.design.add("theme");
            JSONArray pages=doc.getJSONArray("pages");
            if (pages.length()!=1) throw blocked("原脚本只有一个内联布局，不能合并多页");
            JSONObject page=pages.getJSONObject(0);
            StudioLegacyTree tree=StudioLegacyTree.supports(old) ? new StudioLegacyTree(old,old.document()) : null;
            JSONObject baseline=tree!=null ? tree.document : canvas(old,old.document());
            changes.inspect(baseline,page,theme,old,tree);
            if (!changes.rejected.isEmpty())
                throw blocked("unsupportedFields "+changes.rejected+" 无法安全回写，未应用任何修改");
            if (tree!=null) return tree.rewrite(doc);
            JSONObject before=baseline.getJSONArray("pages").getJSONObject(0);
            JSONArray rows=before.getJSONArray("children"), nodes=page.getJSONArray("children");
            if (!before.getString("id").equals(page.getString("id"))) throw blocked("原页面 ID 已改变");
            if (nodes.length()>StudioDocument.MAX_CHILDREN) throw blocked("旧布局最多映射 24 个控件");
            boolean order=rows.length()!=nodes.length();
            for (int i=0;i<rows.length();i++) {
                JSONObject a=rows.getJSONObject(i);
                String id=a.getString("id");
                int j=indexOf(nodes,id);
                if (j<0) throw blocked(id+" 已删除、改名或移入其他容器，无法确认原代码引用");
                JSONObject b=nodes.getJSONObject(j);
                if (!a.getString("type").equals(b.getString("type"))) throw blocked(id+" 类型改变");
                if (a.has("action")!=b.has("action") || (a.has("action")
                        && !StudioLegacy.same(a.get("action"),b.get("action"))))
                    throw blocked(id+" 的模拟动作有变化，请在原监听器中修改业务");
                order|=i!=j;
            }
            List<Edit> edits=new ArrayList<>();
            Tag parent=old.rows.get(0).tag.parent;
            boolean flat=parent!=null && (frame(parent) || "vertical".equals(parent.name)
                    || "horizontal".equals(parent.name) || "column".equals(parent.name));
            for (Row r:old.rows) flat &= r.tag.parent==parent && r.tag!=old.root;
            for (Tag t:old.tags) if (t.parent==parent && !mapped(old,t)) flat=false;
            if (order && !flat) throw blocked("仅支持完整静态同级列表排序和添加");
            int padding=old.document().getJSONObject("root").getInt("padding");
            if (order && parent!=old.root && !frame(parent)) throw blocked("嵌套容器请按原层级移动");
            if (order && parent.get("padding")!=null && parent==old.root && dp(parent.get("padding"),-1)!=padding)
                throw blocked("父容器内边距无法精确映射");
            if (different(before,page,"background"))
                old.patch(edits,before,page,"background",old.root,old.root.get(BG),"bg","");
            if (different(before,page,"width")) attr(old,edits,old.root,page.getInt("width")+"",WIDTH);
            if (different(before,page,"height")) attr(old,edits,old.root,page.getInt("height")+"",HEIGHT);
            StudioLegacyPosition.Flow flow=new StudioLegacyPosition.Flow();
            boolean moved=false;
            for (int i=0;i<rows.length();i++) {
                JSONObject a=rows.getJSONObject(i);
                JSONObject b=nodes.getJSONObject(indexOf(nodes,a.getString("id")));
                Row row=old.rows.get(i);
                Tag t=row.tag;
                if (t==old.root && (different(before,page,"background","width","height")))
                    throw blocked("单控件根布局请直接修改控件");
                styles(old,edits,row,a,b);
                if (order) {
                    if (t.get("layout_weight","weight","layout_gravity","align","margin","layout_margin",
                            "layout_marginStart","marginStart","translationX","translationY")!=null)
                        throw blocked(a.getString("id")+" 带有冲突的权重、边距或定位");
                    attr(old,edits,t,b.getInt("width")+"",WIDTH);
                    attr(old,edits,t,b.getInt("height")+"",HEIGHT);
                    attr(old,edits,t,String.valueOf(b.getInt("x")-padding),LEFT);
                    attr(old,edits,t,String.valueOf(b.getInt("y")-padding),TOP);
                } else {
                    // Composite, partial or dynamic layouts: retain every parent and unmodelled sibling.
                    if (different(a,b,"width")) attr(old,edits,t,b.getInt("width")+"",WIDTH);
                    if (different(a,b,"height")) attr(old,edits,t,b.getInt("height")+"",HEIGHT);
                    moved|=flow.patch(old,edits,t,a,b);
                }
            }
            if (order && !frame(parent)) {
                edits.add(old.literal.edit(old.rows.get(0).tag.start,old.rows.get(0).tag.start,
                        "<frame w=\"*\" h=\"auto\">"));
                int end=old.rows.get(rows.length()-1).tag.end;
                edits.add(old.literal.edit(end,end,"</frame>"));
            }
            String out=old.applyEdits(edits);
            StudioLegacy copy=reparse(old,out,rows.length());
            if (order) out=sort(copy,nodes,rows,padding);
            StudioLegacy check=reparse(old,out,nodes.length());
            if (moved) StudioLegacyPosition.verify(before,page,check.canvas(check.document()));
            JSONArray checkedRows=check.document().getJSONObject("root").getJSONArray("children");
            for (int i=0;i<nodes.length();i++) {
                JSONObject item=nodes.getJSONObject(i);
                Row r=check.rows.get(i);
                if (order && !item.getString("id").equals(checkedRows.getJSONObject(i).getString("id"))) throw blocked("排序后控件标识不一致");
                if (!item.optString("text","").equals(r.caption==null?"":r.caption.value))
                    throw blocked("修改后的文字无法安全还原");
            }
            return out;
        } catch (JSONException e) { throw blocked("无法定位原控件或属性"); }
    }

    private static boolean mapped(StudioLegacy source,Tag tag) {
        for (Row r:source.rows) if (r.tag==tag) return true;
        return false;
    }

    private static StudioLegacy reparse(StudioLegacy source,String out,int size) {
        StudioLegacy parsed=source.reparse(out);
        if (parsed==null || parsed.rows.size()!=size) throw blocked("修改后布局无法完整还原");
        return parsed;
    }

    private static boolean different(JSONObject a,JSONObject b,String... keys) {
        for (String key:keys) if (!java.util.Objects.equals(a.opt(key),b.opt(key))) return true;
        return false;
    }

    static void styles(StudioLegacy old,List<Edit> edits,Row r,JSONObject a,JSONObject b) throws JSONException {
        Tag t=r.tag;
        if ("input".equals(b.optString("type"))) {
            old.patch(edits,a,b,"text",t,t.get("hint"),"hint","");
            old.patch(edits,a,b,"value",t,t.get("text"),"text","");
        } else old.patch(edits,a,b,"text",t,r.caption,"text","");
        old.patch(edits,a,b,"color",t,r.color(),"image".equals(b.optString("type"))?"tint":"textColor","");
        old.patch(edits,a,b,"size",t,r.size(),"textSize","sp");
        old.patch(edits,a,b,"background",t,t.get(BG),"bg","");
        if (different(a,b,"padding")) {
            if (!b.has("padding")) old.patch(edits,a,b,"padding",t,t.get("padding"),"padding","");
            else attr(old,edits,t,String.valueOf(b.getInt("padding")),"padding");
        }
        if (different(a,b,"hidden")) attr(old,edits,t,b.optBoolean("hidden")?"gone":"visible","visibility");
        if (different(a,b,"alpha")) attr(old,edits,t,String.valueOf(b.optInt("alpha",100)/100f),"alpha");
        if (different(a,b,"bold")) attr(old,edits,t,b.optBoolean("bold")?"bold":"normal","textStyle");
        if (different(a,b,"align")) {
            String gravity=b.optString("align",r.button?"center":"start");
            attr(old,edits,t,gravity.equals("center")?gravity:gravity+"|center_vertical","gravity");
        }
        if (different(a,b,"radius")) {
            attr(old,edits,t,b.optInt("radius",0)+"dp",r.radiusAttr());
        }
        if (different(a,b,"checked")) throw blocked("无法修改未映射的勾选状态");
    }

    static void attr(StudioLegacy source,List<Edit> edits,Tag t,String value,String... keys) {
        Field f=t.get(keys);
        if (f!=null && (f.value==null || f.value.trim().startsWith("@"))) throw blocked(t.name+"."+keys[0]+" 是绑定或资源");
        if (f==null) edits.add(source.literal.edit(t.insert,t.insert," "+keys[0]+"=\""+value+"\""));
        else if (!value.equals(f.value)) edits.add(source.literal.edit(f.begin,f.end,value));
    }

    private static String sort(StudioLegacy copy, JSONArray nodes, JSONArray rows, int padding) throws JSONException {
        Map<String,String> parts=new HashMap<>();
        for (int i=0;i<rows.length();i++) {
            Tag t=copy.rows.get(i).tag;
            String id=rows.getJSONObject(i).getString("id");
            Field originalId=t.get("id");
            if (originalId==null || originalId.value==null || !id.equals(originalId.value.replaceFirst("^@\\+?id/","")))
                throw blocked("排序需要每个控件都有唯一静态 ID");
            String part=copy.literal.xml.substring(t.start,t.end);
            if (part.contains("\n") || part.contains("\r") || part.contains("$"+"{") || t.content!=0 && part.indexOf('<',1)!=part.lastIndexOf('<'))
                throw blocked("排序不能移动跨行表达式或嵌套节点");
            parts.put(id,part);
        }
        List<Edit> edits=new ArrayList<>();
        for (int i=0;i<rows.length();i++) {
            Tag slot=copy.rows.get(i).tag;
            int count=i+1==rows.length()?nodes.length():i+1;
            StringBuilder xml=new StringBuilder();
            for (int j=i;j<count;j++) {
                JSONObject n=nodes.getJSONObject(j);
                String original=parts.get(n.getString("id"));
                xml.append(original==null?insert(n,padding):original);
            }
            edits.add(copy.literal.edit(slot.start,slot.end,xml.toString()));
        }
        return copy.applyEdits(edits);
    }

    /** A new static view never inherits a neighbouring business listener. */
    private static String insert(JSONObject n,int padding) throws JSONException {
        String type=n.getString("type"), id=n.getString("id");
        if (!type.matches("text|button|input|checkbox|switch") || n.has("action") || n.optInt("radius")>0)
            throw blocked(id+" 只能作为无动作的基础控件插入，不能自动创建监听器或外框");
        String text=n.optString("text","");
        if (text.trim().isEmpty() || StudioLegacyXml.dynamic(text) || text.matches("(?s).*[\\p{Cc}\\u2028\\u2029].*"))
            throw blocked(id+" 需要静态单行文字");
        StringBuilder xml=new StringBuilder("<").append(type);
        put(xml,"id",id);
        put(xml,"input".equals(type)?"hint":"text",text.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
                .replace("\"","&quot;").replace("'","&apos;").replace("\\","&#92;").replace(String.valueOf((char)96),"&#96;"));
        put(xml,"w",n.getInt("width"));
        put(xml,"h",n.getInt("height"));
        put(xml,"marginLeft",n.getInt("x")-padding);
        put(xml,"marginTop",n.getInt("y")-padding);
        if (n.has("color")) put(xml,"textColor",n.getString("color"));
        if (n.has("size")) put(xml,"textSize",n.getInt("size")+"sp");
        if (n.has("padding")) put(xml,"padding",n.getInt("padding"));
        if (n.has("background")) put(xml,"bg",n.getString("background"));
        if (n.has("alpha")) put(xml,"alpha",n.getInt("alpha")/100f);
        if (n.has("align")) put(xml,"gravity",n.getString("align")+"|center_vertical");
        if (n.optBoolean("hidden")) put(xml,"visibility","gone");
        if (n.optBoolean("bold")) put(xml,"textStyle","bold");
        if (n.optBoolean("checked") && (type.equals("checkbox") || type.equals("switch"))) put(xml,"checked","true");
        return xml.append("/>").toString();
    }

    private static void put(StringBuilder xml,String key,Object v) {
        xml.append(' ').append(key).append("=\"").append(v).append('"');
    }
}
