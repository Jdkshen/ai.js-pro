package com.jdkshen.aijspro.ui.editor;

import com.jdkshen.aijspro.ui.editor.StudioLegacyLiteral.Edit;
import com.jdkshen.aijspro.ui.editor.StudioLegacyXml.Field;
import com.jdkshen.aijspro.ui.editor.StudioLegacyXml.Tag;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.Locale;

import static com.jdkshen.aijspro.ui.editor.StudioLegacy.blocked;

/** Positions use Android layout margins. Keep the original parent, gravity and weight. */
final class StudioLegacyPosition {
    private StudioLegacyPosition() {}

    private static final String[] SIDES = {"Left", "Top", "Right", "Bottom"};
    private static final int LEADING = 0, CENTER = 1, TRAILING = 2;

    private static String kind(Tag parent) {
        if (parent==null) return "";
        return parent.name.substring(parent.name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
    }

    static boolean frame(Tag parent) {
        return kind(parent).matches("frame|framelayout|card|cardview");
    }

    static boolean row(Tag parent) {
        String name=kind(parent);
        Field orientation=parent==null?null:parent.get("orientation");
        return name.matches("row|horizontal") || name.matches("linear|linearlayout")
                && (orientation==null || !"vertical".equals(orientation.value));
    }

    // Frame gravity belongs to the child. LinearLayout uses child gravity (or its parent's
    // default) only on the cross axis. The main axis follows preceding siblings.
    private static int anchor(Tag tag,int axis) {
        if (tag.parent==null || !frame(tag.parent) && (axis==0)==row(tag.parent)) return LEADING;
        Field alignment=tag.get("layout_gravity","align");
        if (alignment==null && !frame(tag.parent)) alignment=tag.parent.get("gravity");
        if (alignment==null || alignment.value==null) return LEADING;
        for (String part:alignment.value.split("\\|")) {
            switch (part.trim()) {
                case "center": return CENTER;
                case "center_vertical": if (axis==1) return CENTER; break;
                case "center_horizontal": if (axis==0) return CENTER; break;
                case "end": case "right": if (axis==0) return TRAILING; break;
                case "bottom": if (axis==1) return TRAILING; break;
            }
        }
        return LEADING;
    }

    static int coordinate(Tag tag,int axis,int leading,int trailing,int extent,int size,int cursor) {
        switch (anchor(tag,axis)) {
            case TRAILING: return Math.max(0,extent-size-trailing);
            case CENTER: return Math.max(0,(extent-size)/2+leading-trailing);
            default: return Math.max(0,cursor+leading);
        }
    }

    private static Field side(Tag tag,int i) {
        return tag.get("margin"+SIDES[i],"layout_margin"+SIDES[i]);
    }

    // Dimensions.parseToIntPixelArray uses left, top, right, bottom. Two values are X/Y.
    private static String[] margins(Field field) {
        if (field==null) return new String[]{"0","0","0","0"};
        if (field.value==null) return null;
        String[] v=field.value.trim().split("[ ,]+");
        switch (v.length) {
            case 1: return new String[]{v[0],v[0],v[0],v[0]};
            case 2: return new String[]{v[0],v[1],v[0],v[1]};
            case 4: return v;
            default: return null;
        }
    }

    private static Integer dp(String s) {
        return s!=null && s.matches("[+-]?[0-9]{1,4}(dp|dip)?") ? Integer.parseInt(s.replaceAll("dip$|dp$","")) : null;
    }

    static int inset(Tag tag,int i) {
        Field single=side(tag,i);
        String[] all=margins(tag.get("margin","layout_margin"));
        Integer value=dp(single!=null ? single.value : all==null ? null : all[i]);
        return value==null ? 0 : Math.max(-2400,Math.min(2400,value));
    }

    // Positions are relative to the original document. If more than one sibling is
    // edited, don't apply the first change twice. Untouched siblings reflow normally.
    static final class Flow {
        private int shiftX,shiftY;

        boolean patch(StudioLegacy source,List<Edit> edits,Tag tag,JSONObject a,JSONObject b) throws JSONException {
            int dx=b.getInt("x")-a.getInt("x"),dy=b.getInt("y")-a.getInt("y");
            boolean moved=dx!=0 || dy!=0;
            if (moved) move(source,edits,tag,a,b,shiftX,shiftY);
            if (!frame(tag.parent) && !b.optBoolean("hidden")) {
                if (row(tag.parent)) {
                    shiftX=(dx==0?shiftX:dx)+b.getInt("width")-a.getInt("width");
                    if (tag.get("weight","layout_weight")!=null) shiftX=0;
                } else shiftY=(dy==0?shiftY:dy)+b.getInt("height")-a.getInt("height");
            }
            return moved;
        }
    }

    // Reject a guessed layout when the actual round trip doesn't reproduce the requested
    // axis, e.g. a clipped negative offset or a changing wrap-content container.
    static void verify(JSONObject old,JSONObject next,JSONObject actual) throws JSONException {
        JSONArray before=old.getJSONArray("children"),after=next.getJSONArray("children");
        for (int i=0;i<before.length();i++) {
            JSONObject a=before.getJSONObject(i),b=after.getJSONObject(i);
            String id=a.getString("id");
            for (String axis:new String[]{"x","y"}) if (a.getInt(axis)!=b.getInt(axis)) {
                JSONObject read=StudioV2.find(actual,id);
                if (read==null || read.getInt(axis)!=b.getInt(axis))
                    throw blocked(id+"."+axis+" 受原容器或相邻控件约束，边距回读不一致，未写入。请单独调整此控件");
            }
            if (a.has("children")) verify(a,b,actual);
        }
    }

    private static void move(StudioLegacy source, List<Edit> edits, Tag tag, JSONObject before,
                     JSONObject after, int shiftX, int shiftY) throws JSONException {
        String id=before.getString("id");
        String parent=kind(tag.parent);
        if (after.optBoolean("hidden")) throw blocked(id+" 已隐藏，请先显示控件再调整位置");
        if (!frame(tag.parent) && !parent.matches("horizontal|vertical|row|column|linear|linearlayout"))
            throw blocked(id+" 的父容器 "+parent+" 不能可靠地用边距定位");
        Field gravity=tag.get("layout_gravity","align");
        if (gravity==null && !frame(tag.parent)) gravity=tag.parent.get("gravity");
        Field orientation=tag.parent.get("orientation");
        if (gravity!=null && (gravity.value==null || gravity.value.startsWith("@"))
                || orientation!=null && (orientation.value==null || orientation.value.startsWith("@")))
            throw blocked(id+" 的对齐或排列方向由运行时决定");
        Field combined=tag.get("margin","layout_margin");
        String[] values=margins(combined);
        if (values==null) throw blocked(id+" 的 margin 含动态绑定或非标准格式");
        int[] delta=new int[4];
        for (int axis=0;axis<2;axis++) {
            String key=axis==0?"x":"y";
            int amount=after.getInt(key)-before.getInt(key);
            if (amount==0) continue;
            if (tag.get(axis==0?"translationX":"translationY")!=null ||
                    axis==0 && tag.get("marginStart","marginEnd","layout_marginStart","layout_marginEnd")!=null)
                throw blocked(id+" 的 "+key+" 有额外位移或相对边距，请先在源码中调整");
            String size=axis==0?"width":"height";
            int growth=after.getInt(size)-before.getInt(size);
            switch (anchor(tag,axis)) {
                case TRAILING: delta[axis+2]=-amount-growth; break;
                case CENTER:
                    // Android adds leading - trailing to the centered origin. Split the offset
                    // so wrap_content rows do not grow merely from dragging a centered label.
                    int distance=amount+growth/2;
                    delta[axis]=distance/2;
                    delta[axis+2]=delta[axis]-distance;
                    break;
                default: delta[axis]=amount-(axis==0?shiftX:shiftY);
            }
        }
        for (int i=0;i<4;i++) {
            Field attr=side(tag,i);
            if (combined!=null && attr!=null)
                throw blocked(id+" 同时设置 margin 和单边边距，请先统一边距格式");
            if (delta[i]==0) continue;
            String original=attr==null?values[i]:attr.value;
            Integer value=dp(original);
            if (value==null) throw blocked(id+" 的 margin"+SIDES[i]+" 含动态绑定或非 dp 单位，未覆盖原值");
            int next=value+delta[i];
            if (Math.abs(next)>2400) throw blocked(id+" 的 margin"+SIDES[i]+" 超出可编辑范围");
            String changed=next+(original.endsWith("dp")?"dp":original.endsWith("dip")?"dip":"");
            if (combined==null) StudioRewrite.attr(source,edits,tag,changed,"margin"+SIDES[i],"layout_margin"+SIDES[i]);
            else values[i]=changed;
        }
        if (combined!=null) StudioRewrite.attr(source,edits,tag,String.join(" ",values),"margin","layout_margin");
    }
}
