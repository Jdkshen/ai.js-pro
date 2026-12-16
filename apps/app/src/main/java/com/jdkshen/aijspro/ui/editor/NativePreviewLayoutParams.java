package com.jdkshen.aijspro.ui.editor;

import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.constraintlayout.widget.ConstraintLayout;

import java.util.Map;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Maps layout attributes only to params owned by the actual preview parent. */
final class NativePreviewLayoutParams {
    private final NativePreviewPaint paint;
    private final Map<String,String> a;
    private final Map<String,Integer> ids;

    NativePreviewLayoutParams(NativePreviewPaint paint,Map<String,String> attrs,Map<String,Integer> ids) {
        this.paint=paint;
        a=attrs;
        this.ids=ids;
    }

    private int length(String name) {
        String raw=paint.res.resolve(a.get("android:layout_"+name));
        if ("match_parent".equals(raw) || "fill_parent".equals(raw)) return MATCH_PARENT;
        if (raw==null || "wrap_content".equals(raw)) return WRAP_CONTENT;
        return Math.max(0,paint.px(raw,0));
    }

    ViewGroup.MarginLayoutParams build(ViewGroup parent) {
        int w=length("width"),h=length("height");
        int g=gravity(a.get("android:layout_gravity"),-1);
        ViewGroup.MarginLayoutParams p;
        if (parent instanceof LinearLayout) {
            LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(w,h,Math.max(0,paint.number(a.get("android:layout_weight"),0)));
            l.gravity=g;
            p=l;
        } else if (parent instanceof ConstraintLayout) {
            ConstraintLayout.LayoutParams l=new ConstraintLayout.LayoutParams(w,h);
            constraints(l);
            p=l;
        } else p=new FrameLayout.LayoutParams(w,h,g);
        // Android resolves layout_margin and layout_marginHorizontal/Vertical before individual edges.
        if (a.containsKey("android:layout_margin")) {
            int all=margin("",0);
            p.setMargins(all,all,all,all);
            return p;
        }
        int x=margin("Horizontal",0),y=margin("Vertical",0);
        boolean horizontal=a.containsKey("android:layout_marginHorizontal");
        boolean vertical=a.containsKey("android:layout_marginVertical");
        p.setMargins(horizontal?x:margin("Left",0),vertical?y:margin("Top",0),
                horizontal?x:margin("Right",0),vertical?y:margin("Bottom",0));
        if (!horizontal && a.containsKey("android:layout_marginStart")) p.setMarginStart(margin("Start",0));
        if (!horizontal && a.containsKey("android:layout_marginEnd")) p.setMarginEnd(margin("End",0));
        return p;
    }

    private int margin(String side,int fallback) {
        return paint.px(a.get("android:layout_margin"+side),fallback);
    }

    static int gravity(String value,int fallback) {
        if (value==null) return fallback;
        int g=0;
        for (String v:value.split("\\|")) switch(v.trim()) {
            case "top": g|=Gravity.TOP; break;
            case "bottom": g|=Gravity.BOTTOM; break;
            case "left": g|=Gravity.LEFT; break;
            case "right": g|=Gravity.RIGHT; break;
            case "start": g|=Gravity.START; break;
            case "end": g|=Gravity.END; break;
            case "center": g|=Gravity.CENTER; break;
            case "center_horizontal": g|=Gravity.CENTER_HORIZONTAL; break;
            case "center_vertical": g|=Gravity.CENTER_VERTICAL; break;
            case "fill": g|=Gravity.FILL; break;
            case "fill_vertical": g|=Gravity.FILL_VERTICAL; break;
            case "fill_horizontal": g|=Gravity.FILL_HORIZONTAL; break;
        }
        return g==0?fallback:g;
    }

    private String extra(String name) { return a.get("app:layout_constraint"+name); }
    private int anchor(String name) {
        String value=extra(name);
        if (value==null) return -1;
        if ("parent".equals(value)) return 0;
        if (!value.startsWith("@id/") && !value.startsWith("@+id/")) return -1;
        String id=value.substring(value.indexOf('/')+1);
        Integer out=ids.get(id);
        if (out==null || value.equals(a.get("android:id")) || ("@+id/"+id).equals(a.get("android:id"))) {
            paint.res.note("约束锚点无效 "+value);
            return -1;
        }
        return out;
    }

    private int chain(String v) { return "packed".equals(v)?2:"spread_inside".equals(v)?1:0; }
    private float fraction(String name) { return Math.max(0,Math.min(1,paint.number(extra(name),.5f))); }

    private void constraints(ConstraintLayout.LayoutParams p) {
        p.startToStart=anchor("Start_toStartOf");
        p.startToEnd=anchor("Start_toEndOf");
        p.endToStart=anchor("End_toStartOf");
        p.endToEnd=anchor("End_toEndOf");
        p.leftToLeft=anchor("Left_toLeftOf");
        p.leftToRight=anchor("Left_toRightOf");
        p.rightToLeft=anchor("Right_toLeftOf");
        p.rightToRight=anchor("Right_toRightOf");
        p.topToTop=anchor("Top_toTopOf");
        p.topToBottom=anchor("Top_toBottomOf");
        p.bottomToTop=anchor("Bottom_toTopOf");
        p.bottomToBottom=anchor("Bottom_toBottomOf");
        p.baselineToBaseline=anchor("Baseline_toBaselineOf");
        p.horizontalBias=fraction("Horizontal_bias");
        p.verticalBias=fraction("Vertical_bias");
        p.horizontalWeight=paint.number(extra("Horizontal_weight"),-1);
        p.verticalWeight=paint.number(extra("Vertical_weight"),-1);
        p.horizontalChainStyle=chain(extra("Horizontal_chainStyle"));
        p.verticalChainStyle=chain(extra("Vertical_chainStyle"));
        p.dimensionRatio=extra("DimensionRatio");
        p.constrainedWidth="true".equals(a.get("app:layout_constrainedWidth"));
        p.constrainedHeight="true".equals(a.get("app:layout_constrainedHeight"));
        p.matchConstraintMinWidth=paint.px(extra("Width_min"),0);
        p.matchConstraintMinHeight=paint.px(extra("Height_min"),0);
        p.matchConstraintMaxWidth=paint.px(extra("Width_max"),0);
        p.matchConstraintMaxHeight=paint.px(extra("Height_max"),0);
        p.circleConstraint=anchor("Circle");
        if (p.circleConstraint>=0) {
            p.circleRadius=paint.px(extra("CircleRadius"),0);
            p.circleAngle=paint.number(extra("CircleAngle"),0);
        }
        if (extra("Width_percent")!=null) {
            p.matchConstraintDefaultWidth=ConstraintLayout.LayoutParams.MATCH_CONSTRAINT_PERCENT;
            p.matchConstraintPercentWidth=fraction("Width_percent");
        }
        if (extra("Height_percent")!=null) {
            p.matchConstraintDefaultHeight=ConstraintLayout.LayoutParams.MATCH_CONSTRAINT_PERCENT;
            p.matchConstraintPercentHeight=fraction("Height_percent");
        }
        p.goneStartMargin=paint.px(a.get("app:layout_goneMarginStart"),-1);
        p.goneEndMargin=paint.px(a.get("app:layout_goneMarginEnd"),-1);
        p.goneTopMargin=paint.px(a.get("app:layout_goneMarginTop"),-1);
        p.goneBottomMargin=paint.px(a.get("app:layout_goneMarginBottom"),-1);
        p.orientation="vertical".equals(a.get("android:orientation"))?1:0;
        p.guideBegin=paint.px(extra("Guide_begin"),-1);
        p.guideEnd=paint.px(extra("Guide_end"),-1);
        if (extra("Guide_percent")!=null) p.guidePercent=fraction("Guide_percent");
        p.validate();
    }
}
