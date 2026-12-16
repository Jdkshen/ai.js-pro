package com.jdkshen.aijspro.ui.editor;

import com.jdkshen.aijspro.ui.editor.StudioLegacy.Row;
import com.jdkshen.aijspro.ui.editor.StudioLegacyLiteral.Edit;
import com.jdkshen.aijspro.ui.editor.StudioLegacyXml.Field;
import com.jdkshen.aijspro.ui.editor.StudioLegacyXml.Tag;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.*;

import static com.jdkshen.aijspro.ui.editor.StudioLegacy.blocked;
import static com.jdkshen.aijspro.ui.editor.StudioLegacyPosition.coordinate;
import static com.jdkshen.aijspro.ui.editor.StudioLegacyPosition.inset;

/** Static, non-executing view of nested XML. A list shows one template, never its data source. */
final class StudioLegacyTree {
    static final String SUMMARY = "容器、文字和尺寸按 XML 估算，列表只展示一行模板，方括号内容为动态占位。"
            + "拖动按原容器边距回写，流式布局会带动后续控件重排。保留动态绑定和事件。";
    private final StudioLegacy source;
    private final Map<Tag, List<Tag>> children = new IdentityHashMap<>();
    private final Map<Tag, String> ids = new IdentityHashMap<>();
    private final Map<Tag, JSONObject> edits = new IdentityHashMap<>();
    private final Map<String, Row> byId = new HashMap<>();
    private final Set<String> reserved = new HashSet<>();
    final JSONObject document;

    Row row(String id) { return byId.get(id); }

    static boolean supports(StudioLegacy legacy) {
        if (legacy.floating()) return true;
        for (Tag t : legacy.tags) {
            Row row = new Row(t);
            if (row.nativeControl() || row.kind.matches("list|listview|recyclerview|grid|scroll|scrollview|card|cardview|horizontal|row|linear|linearlayout|img|image|imageview|jsimageview|consoleview")) return true;
            if (t != legacy.root && row.container()) return true;
        }
        return false;
    }

    StudioLegacyTree(StudioLegacy legacy, JSONObject flow) {
        source = legacy;
        try {
            for (Tag t : legacy.tags) {
                children.computeIfAbsent(t.parent,k -> new ArrayList<>()).add(t);
                String id = val(t,"id").replaceFirst("^@\\+?id/","");
                if (id.matches("[A-Za-z][A-Za-z0-9_]{0,31}") && reserved.add(id)) ids.put(t,id);
            }
            JSONArray initial=legacy.document().getJSONObject("root").getJSONArray("children");
            JSONArray changed=flow.getJSONObject("root").getJSONArray("children");
            for (int i=0;i<legacy.rows.size();i++) {
                String id=initial.getJSONObject(i).getString("id");
                Tag tag=legacy.rows.get(i).tag;
                for (int j=0;j<changed.length();j++) {
                    JSONObject item=changed.getJSONObject(j);
                    if (id.equals(item.getString("id"))) edits.put(tag,item);
                }
            }
            int width=dim(legacy.root,340,"w","width","layout_width");
            if (width<240 || width>800) width=340;
            int height=Math.max(240,dim(legacy.root,560,"h","height","layout_height"));
            JSONObject root=flow.getJSONObject("root");
            JSONObject page=new JSONObject().put("id",unique("page1")).put("name","原脚本")
                    .put("width",width).put("height",height).put("background",root.optString("background","#F5F7FB"))
                    .put("padding",root.getInt("padding"));
            if (scroll(new Row(legacy.root).kind)) page.put("scroll",true);
            render(page,children.containsKey(legacy.root)?legacy.root:null,1,page.getString("background"));
            document=new JSONObject().put("version",2).put("pages",new JSONArray().put(page));
            StudioV2.validate(document);
        } catch (JSONException ex) { throw blocked("无法读取嵌套控件"); }
    }

    private String unique(String id) {
        String value=id;
        for (int i=2;!reserved.add(value);i++) value=id+"_"+i;
        return value;
    }

    private static String val(Tag t,String... keys) {
        Field f=t==null?null:t.get(keys);
        return f==null || f.value==null?"":f.value;
    }
    private static int number(String s,int fallback) {
        return s.matches("[0-9]{1,4}(dp|sp)?") ? Integer.parseInt(s.replace("dp","").replace("sp","")):fallback;
    }
    private static int dim(Tag t,int fallback,String... keys) {
        int v=number(val(t,keys),fallback);
        return v<8 || v>2400 ? fallback:v;
    }
    private static boolean scroll(String k) {return k.matches("list|grid|listview|recyclerview|scroll|scrollview");}

    private static String type(Row r) {
        if (r.kind.equals("materialbutton")) return "materialButton";
        if (r.button) return "button";
        switch (r.kind) {
            case "input": case "edittext": case "appcompatedittext": return "input";
            case "checkbox": case "pref-checkbox": return "checkbox";
            case "switch": case "switchcompat": return "switch";
            case "fab": case "floatingactionbutton": return "fab";
            case "slider": case "seekbar": return "slider";
            case "progressbar": return "progress";
            case "img": case "image": case "imageview": case "jsimageview": return "image";
            case "card": case "cardview": return "card";
            case "view": return "divider";
            default:return r.container() || scroll(r.kind)?"group":"text";
        }
    }

    // The canvas takes RGB; flatten translucent XML backgrounds only for display. Their
    // original literals stay intact unless the user explicitly edits that exact attribute.
    private static String background(Tag t,String surface) {
        Field field=t.get("bg","background","backgroundColor","cardBackgroundColor");
        String rgb=StudioLegacy.color(field);
        if (rgb!=null || field==null || field.value==null || !field.value.matches("#[a-fA-F0-9]{8}")) return rgb;
        int alpha=Integer.parseInt(field.value.substring(1,3),16);
        if (alpha==0) return null;
        int result=0;
        for (int i=1;i<=5;i+=2) {
            int fg=Integer.parseInt(field.value.substring(i+2,i+4),16);
            int bg=Integer.parseInt(surface.substring(i,i+2),16);
            result=(result<<8) | ((fg*alpha+bg*(255-alpha)+127)/255);
        }
        return String.format(Locale.ROOT,"#%06X",result);
    }

    private void render(JSONObject parent,Tag owner,int depth,String surface) throws JSONException {
        List<Tag> list=children.getOrDefault(owner,Collections.emptyList());
        if (depth>StudioV2.MAX_DEPTH && !list.isEmpty()) throw blocked("布局超过 6 层，无法安全映射");
        JSONArray out=new JSONArray();
        parent.put("children",out);
        String kind=owner==null?"":new Row(owner).kind;
        boolean row=StudioLegacyPosition.row(owner);
        boolean frame=StudioLegacyPosition.frame(owner);
        int pad=parent.optInt("padding");
        int w=Math.max(8,parent.getInt("width")-2*pad), h=Math.max(8,parent.getInt("height")-2*pad);
        int cursor=0, bottom=0;
        for (int i=0;i<list.size();i++) {
            Tag t=list.get(i);
            Row r=new Row(t);
            String type=type(r);
            if (children.containsKey(t) && !type.equals("card")) type="group";
            String id=ids.get(t);
            if (id==null) id=unique("view"+(byId.size()+1));
            byId.put(id,r);
            if (byId.size()>StudioV2.MAX_NODES) throw blocked("布局超过 128 项，不能省略部分控件");
            int left=inset(t,0), top=inset(t,1), right=inset(t,2), down=inset(t,3);
            int x=Math.max(0,left+(row?cursor:0)),y=Math.max(0,top+(row||frame?0:cursor));
            int avail=Math.max(8,w-x-right);
            int preferred=type.equals("fab")?56:row && !type.equals("input")? Math.max(8,avail/(list.size()-i)):avail;
            if (row && type.equals("checkbox")) preferred=Math.min(48,avail);
            if (row && (number(val(t,"weight","layout_weight"),0)>0 || "*".equals(val(t,"w","width")))) {
                preferred=avail;
                for (int j=i+1;j<list.size();j++) {
                    Tag later=list.get(j);
                    preferred-=dim(later,48,"w","width")+inset(later,0)+inset(later,2);
                }
            }
            int nw=dim(t,Math.max(8,preferred),"w","width","layout_width");
            int natural=type.equals("text")?24:48;
            if (type.equals("fab") || r.kind.equals("toolbar")) natural=56;
            boolean group=type.equals("group") || type.equals("card");
            if (group || r.kind.equals("consoleview") || "*".equals(val(t,"h","height"))) natural=Math.max(8,h-y-down);
            int nh=dim(t,natural,"h","height","layout_height");
            x=coordinate(t,0,left,right,w,nw,row?cursor:0);
            if (frame) y=coordinate(t,1,top,down,h,nh,0);
            JSONObject n=new JSONObject().put("id",id).put("type",type).put("x",x).put("y",y)
                    .put("width",nw).put("height",nh);
            out.put(n);
            String bg=background(t,surface);
            if (bg!=null) n.put("background",bg);
            int inset=number(val(t,"padding"),-1);
            if (inset>=0 && inset<=96) n.put("padding",inset);
            StudioRewrite.readRadius(n,r);
            // Floating windows commonly start folded and reveal their content in show().
            // Use the same expanded baseline for diffing, never write visibility on import.
            if ("gone".equals(val(t,"visibility")) && !(group && source.floating())) n.put("hidden",true);
            if (group) {
                if (scroll(r.kind)) n.put("scroll",true);
                render(n,t,depth+1,bg!=null?bg:type.equals("card")?"#FFFFFF":surface);
                nh=n.getInt("height");
                if (frame) n.put("y",y=coordinate(t,1,top,down,h,nh,0));
            } else {
                JSONObject item=edits.get(t);
                String label=item!=null?item.optString("text"):r.caption!=null?r.caption.value:null;
                if (type.equals("input")) {
                    Field value=t.get("text"), hint=t.get("hint");
                    if (value!=null && value.value!=null && r.caption==value) {
                        n.put("value",item==null ? value.value : item.optString("text",value.value));
                    }
                    if (value!=null || hint==null) label=hint==null?"":hint.value;
                }
                if (r.kind.equals("consoleview")) label="[ConsoleView · "+id+"]";
                if (label==null && type.equals("text")) label="["+id+"]";
                if ((label==null || label.isEmpty()) && type.equals("fab")) label="+";
                if (type.equals("image")) {
                    String src=val(t,"src");
                    if (src.matches("@drawable/[a-zA-Z_][a-zA-Z_0-9]{0,127}")) n.put("text",src.substring(10));
                } else if (label!=null) n.put("text",label);
                if (type.equals("input") && ("true".equals(val(t,"password")) ||
                        val(t,"inputType").toLowerCase(Locale.ROOT).contains("password"))) n.put("password",true);
                if (type.equals("switch") || type.equals("checkbox")) n.put("checked","true".equals(val(t,"checked")));
                String color=StudioLegacy.color(r.color());
                if (item!=null && item.has("color")) color=item.getString("color");
                if (color!=null) n.put("color",color);
                int size=item!=null && item.has("size")?item.getInt("size"):number(val(t,"textSize","size"),0);
                if (size>=10 && size<=48) n.put("size",size);
                if ("center".equals(val(t,"gravity"))) n.put("align","center");
            }
            if (!n.optBoolean("hidden")) {
                bottom=Math.max(bottom,y+nh+down);
                if (!frame) cursor=row?x+nw+right:bottom;
            }
        }
        // Center against the measured row, not the taller parent used for wrap-content estimation.
        if (row && bottom>0) {
            int measured = dim(owner,bottom+2*pad,"h","height","layout_height")-2*pad;
            for (int i=0;i<out.length();i++) {
                JSONObject node = out.getJSONObject(i);
                Tag t=list.get(i);
                node.put("y",coordinate(t,1,inset(t,1),inset(t,3),measured,node.getInt("height"),0));
            }
        }
        if (owner!=null && depth>1 && !scroll(kind) && !frame && !list.isEmpty()
                && dim(owner,0,"h","height","layout_height")==0 && !"*".equals(val(owner,"h","height")))
            parent.put("height",Math.max(8,Math.min(2400,bottom+2*pad)));
    }

    String rewrite(JSONObject edited) {
        try {
            List<Edit> edits=new ArrayList<>();
            JSONObject old=document.getJSONArray("pages").getJSONObject(0);
            JSONArray pages=edited.getJSONArray("pages");
            if (pages.length()!=1 || edited.has("theme")) throw blocked("原布局不支持增页或替换主题");
            JSONObject next=pages.getJSONObject(0);
            checkKeys(old,next,"background","children","padding","name");
            source.patch(edits,old,next,"background",source.root,source.root.get("bg","background","backgroundColor"),"bg","");
            source.patch(edits,old,next,"padding",source.root,source.root.get("padding"),"padding","");
            boolean moved=patchChildren(old,next,edits);
            String result=source.applyEdits(edits);
            StudioLegacy check=source.reparse(result);
            if (check==null || check.tags.size()!=source.tags.size()) throw blocked("修改后布局无法还原");
            if (moved) StudioLegacyPosition.verify(old,next,check.design());
            return result;
        } catch (JSONException e) { throw blocked("请保留原内联布局的结构和 ID"); }
    }
    private static void checkKeys(JSONObject a,JSONObject b,String... allowed) throws JSONException {
        Set<String> keys=new HashSet<>(Arrays.asList(allowed));
        for (JSONObject o:new JSONObject[]{a,b}) {
            for (Iterator<String> it=o.keys();it.hasNext();) {
                String k=it.next();
                if (!keys.contains(k) && !Objects.equals(a.opt(k),b.opt(k)))
                    throw blocked(a.optString("id")+"."+k+" 无法安全回写");
            }
        }
    }
    private boolean patchChildren(JSONObject a,JSONObject b,List<Edit> edits) throws JSONException {
        JSONArray before=a.getJSONArray("children"),after=b.getJSONArray("children");
        if (before.length()!=after.length()) throw blocked("不能增删原布局的子项");
        StudioLegacyPosition.Flow flow=new StudioLegacyPosition.Flow();
        boolean moved=false;
        for (int i=0;i<before.length();i++) {
            JSONObject n=before.getJSONObject(i),m=after.getJSONObject(i);
            String id=n.getString("id");
            Row r=byId.get(id);
            checkKeys(n,m,"x","y","width","height","children","text","value","color","size","background","padding","hidden","alpha","bold","align","radius","locked","allowOverlap");
            moved|=flow.patch(source,edits,r.tag,n,m);
            if (n.has("children")) moved|=patchChildren(n,m,edits);
            if (r.tag.get("cardBackgroundColor")!=null && !Objects.equals(n.opt("background"),m.opt("background")))
                throw blocked(id+" 使用原生 cardBackgroundColor，请在原布局修改");
            if (!Objects.equals(n.opt("text"),m.opt("text")) && (n.has("children") ||
                    r.caption==null && !r.nativeControl() && !r.styles || r.kind.equals("fab")))
                throw blocked(id+" 是模板占位，不能覆盖原绑定");
            if (n.getInt("width")!=m.getInt("width")) StudioRewrite.attr(source,edits,r.tag,m.getInt("width")+"","w","width","layout_width");
            if (n.getInt("height")!=m.getInt("height")) StudioRewrite.attr(source,edits,r.tag,m.getInt("height")+"","h","height","layout_height");
            StudioRewrite.styles(source,edits,r,n,m);
        }
        return moved;
    }
}
