package com.jdkshen.aijspro.ui.editor;

import java.util.Locale;
import java.util.Map;
import org.json.JSONObject;
import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;

/** Change layout parameters, not transforms. Keep constraints, resource tokens and listener IDs intact. */
final class NativeLayoutDrag {
    private NativeLayoutDrag(){}
    static JSONObject patch(NativeLayoutDocument.Node n,int dx,int dy,int width,int height,int parentW,int parentH,boolean resize) {
        if (n==null || n.parent==null) throw new IllegalArgumentException("根布局请使用属性面板修改");
        JSONObject out=new JSONObject();
        if (resize) {
            if(dx!=0)put(out,"android:layout_width",size(width+dx));
            if(dy!=0)put(out,"android:layout_height",size(height+dy));
        } else {
            axis(n,dx,true,parentW-width,out);
            axis(n,dy,false,parentH-height,out);
        }
        if(out.length()==0) throw new IllegalArgumentException("此方向由父容器或约束控制，请编辑属性");
        return out;
    }
    private static String size(int n) {return Math.min(4096,Math.max(1,n))+"dp";}
    private static void put(JSONObject out,String name,String val) {
        try {out.put(name,val);}catch(org.json.JSONException e){throw new IllegalArgumentException(e);}
    }
    private static int dimension(String s) {
        if(s==null || "0".equals(s))return 0;
        if(!s.matches("-?[0-9]{1,5}(?:\\.[0-9]+)?(?:dp|dip)"))throw new IllegalArgumentException("间距引用资源或动态值，请在属性中明确修改");
        return Math.round(Float.parseFloat(s.substring(0,s.indexOf('d'))));
    }
    private static boolean anchor(Map<String,String> attrs,String sides) {
        for(String k:attrs.keySet()) if(k.matches("app:layout_constraint("+sides+")_to.*Of"))return true;
        return false;
    }
    private static void axis(NativeLayoutDocument.Node n,int delta,boolean horizontal,int room,JSONObject out) {
        if(delta==0)return;
        Map<String,String> a=n.attrs;
        String parent=n.parent.tag;
        String gravity=a.get("android:layout_gravity");
        boolean flip=false;
        if(parent.endsWith("ConstraintLayout")) {
            boolean lead=anchor(a,horizontal?"Start|Left":"Top");
            boolean tail=anchor(a,horizontal?"End|Right":"Bottom");
            if(!lead && !tail)return;
            if(lead && tail) {
                String key=horizontal?"app:layout_constraintHorizontal_bias":"app:layout_constraintVertical_bias";
                if(room<=0 || "0dp".equals(a.get(horizontal?"android:layout_width":"android:layout_height")))return;
                float bias;
                try {bias=Float.parseFloat(a.containsKey(key)?a.get(key):"0.5");}
                catch(NumberFormatException e){throw new IllegalArgumentException("请先在属性中设置约束偏移");}
                put(out,key,String.format(Locale.ROOT,"%.4f",Math.max(0,Math.min(1,bias+delta/(float)room))));
                return;
            }
            flip=tail;
        } else if (parent.endsWith("FrameLayout") || parent.endsWith("LinearLayout") || parent.endsWith("CardView")) {
            if(gravity!=null) {
                if(gravity.contains(horizontal?"center_horizontal":"center_vertical") || java.util.Arrays.asList(gravity.split("\\|")).contains("center"))return;
                flip=horizontal?gravity.contains("end")||gravity.contains("right"):gravity.contains("bottom");
            }
        } else throw new IllegalArgumentException("该容器请在属性面板修改位置");
        String base="android:layout_margin", axis=base+(horizontal?"Horizontal":"Vertical");
        String side=horizontal?(flip?"End":"Start"):(flip?"Bottom":"Top");
        if(horizontal && !a.containsKey(base+side) && a.containsKey(base+(flip?"Right":"Left"))) side=flip?"Right":"Left";
        String key=base+side;
        if(a.containsKey(base)||a.containsKey(axis)) {
            // Android gives shorthand margins priority. Split them before changing a single edge.
            String group=a.containsKey(base)?base:axis;
            int margin=dimension(a.get(group));
            try {out.put(group,JSONObject.NULL);}catch(org.json.JSONException e){throw new IllegalArgumentException(e);}
            if (group.equals(base)) {
                for (String suffix:new String[]{"Horizontal","Vertical"}) if(a.containsKey(base+suffix))
                    try {out.put(base+suffix,JSONObject.NULL);}catch(org.json.JSONException e){throw new IllegalArgumentException(e);}
            }
            for(String suffix:new String[]{"Start","End","Top","Bottom"}) {
                if(group.equals(axis) && (horizontal!=("Start".equals(suffix)||"End".equals(suffix))))continue;
                if(!out.has(base+suffix))put(out,base+suffix,margin+"dp");
            }
            key=base+(horizontal?(flip?"End":"Start"):(flip?"Bottom":"Top"));
        }
        if(out.has(key) || a.containsKey(key) || !flip || delta<0) {
            int current=dimension(out.has(key)?out.optString(key):a.get(key));
            put(out,key,Math.max(0,Math.min(4096,current+(flip?-delta:delta)))+"dp");
        }
    }
}
