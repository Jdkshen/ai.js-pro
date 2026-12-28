package com.jdkshen.aijspro.ui.editor;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import androidx.core.graphics.PathParser;

import com.jdkshen.aijspro.ui.editor.NativeLayoutDocument.Node;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Rendering primitives shared by resource drawables, text and layout params. */
final class NativePreviewPaint {
    private static final Pattern DIMENSION = Pattern.compile("([-+]?(?:[0-9]+(?:\\.[0-9]+)?|\\.[0-9]+))(dp|dip|sp|px)?");
    final NativePreviewResources res;
    private final Context ctx;
    private final boolean dark;
    private final float density;
    private final Map<String, Bitmap> bitmaps;

    /** Decode only referenced image files on the preparation worker. Vector paths use the themed Context later. */
    static Map<String,Bitmap> decodeImages(NativePreviewResources res) {
        Map<String,Bitmap> images=new HashMap<>();
        long used=0;
        for (Map.Entry<String,byte[]> entry:res.images.entrySet()) {
            Bitmap bitmap=null;
            if (used<2_000_000L) {
                try { bitmap=bitmap(entry.getValue()); }
                catch (RuntimeException ignored) { /* Keep the placeholder and diagnostic. */ }
            }
            if (bitmap==null) res.note("图片无法解码或已超预览像素上限 "+entry.getKey());
            else used+=(long)bitmap.getWidth()*bitmap.getHeight();
            images.put(entry.getKey(),bitmap);
        }
        res.images.clear();
        return images;
    }
    private long pixels;
    final int foreground, surface, primary;

    NativePreviewPaint(Context ctx, NativePreviewResources res, boolean dark, Map<String,Bitmap> images) {
        bitmaps=new HashMap<>(images);
        for (Bitmap image:images.values()) if (image!=null) pixels+=(long)image.getWidth()*image.getHeight();
        this.ctx=ctx;
        this.res=res;
        this.dark=dark;
        density=ctx.getResources().getDisplayMetrics().density;
        foreground=dark?0xffe8e9ef:0xff202127;
        surface=dark?0xff17191f:0xfffafafd;
        primary=color("?attr/colorPrimary",dark?0xffc1ccff:0xff4057a2);
    }

    int dp(float v) { return Math.round(v*density); }

    float number(String value,float fallback) {
        try {
            if (value!=null) {
                float v=Float.parseFloat(res.resolve(value));
                if (Math.abs(v)<=100000) return v;
            }
        } catch (NumberFormatException ignored) {}
        return fallback;
    }

    int px(String value,int fallback) {
        if (value==null || value.isEmpty()) return fallback;
        Matcher match=DIMENSION.matcher(res.resolve(value));
        if (!match.matches()) { res.note("未解析尺寸 "+value); return fallback; }
        float n=number(match.group(1),0);
        int unit="px".equals(match.group(2))?TypedValue.COMPLEX_UNIT_PX:
                "sp".equals(match.group(2))?TypedValue.COMPLEX_UNIT_SP:TypedValue.COMPLEX_UNIT_DIP;
        int pixels=Math.round(TypedValue.applyDimension(unit,n,ctx.getResources().getDisplayMetrics()));
        return Math.min(16384,Math.max(-16384,pixels));
    }

    int color(String input, int fallback) { return color(input,fallback,0); }
    private int color(String input, int fallback, int depth) {
        if (input==null || depth>6) return fallback;
        String v=res.resolve(input);
        switch(v) {
            case "@null": case "@android:color/transparent": return Color.TRANSPARENT;
            case "@android:color/black": return Color.BLACK;
            case "@android:color/white": return Color.WHITE;
            case "?attr/colorPrimary": return dark?0xffc1ccff:0xff4057a2;
            case "?attr/colorAccent": case "?android:attr/colorAccent": return primary;
            case "?attr/colorOnPrimary": return dark?0xff142750:Color.WHITE;
            case "?android:attr/textColorPrimary": case "?attr/colorOnBackground":
            case "?attr/colorOnSurface": return foreground;
            case "?attr/colorSurface": case "?android:attr/colorBackground":
            case "?attr/colorBackground": case "?android:attr/windowBackground": return surface;
            default:
                try {
                    if (v.startsWith("#") && (v.length()==4 || v.length()==5)) {
                        StringBuilder expanded=new StringBuilder("#");
                        for (int i=1;i<v.length();i++) expanded.append(v.charAt(i)).append(v.charAt(i));
                        v=expanded.toString();
                    }
                    if (!v.isEmpty()) return Color.parseColor(v);
                } catch (IllegalArgumentException ignored) {}
                Node state=defaultItem(res.resource(v));
                if (state!=null) return color(state.attrs.get("android:color"),fallback,depth+1);
                res.note("未解析颜色 "+v);
                return fallback;
        }
    }

    private Node defaultItem(Node n) {
        if (n==null || !"selector".equals(n.tag) || n.children.isEmpty()) return null;
        for (Node it:n.children) {
            boolean state=false;
            for (String key:it.attrs.keySet()) if (key.startsWith("android:state_")) state=true;
            if (!state) return it;
        }
        return n.children.get(n.children.size()-1);
    }

    Drawable drawable(String ref) { return drawable(ref,0); }

    private Drawable drawable(String ref, int depth) {
        if (ref==null || depth>6) return null;
        String v=res.resolve(ref);
        Node n=res.resource(v);
        if (bitmaps.containsKey(v) || n!=null && "vector".equals(n.tag)) {
            if (!bitmaps.containsKey(v)) {
                Bitmap b=null;
                try {
                    if (pixels<2_000_000L) b=vector(n);
                } catch (RuntimeException ignored) { /* Render a missing image as a warning. */ }
                if (b!=null) pixels+=(long)b.getWidth()*b.getHeight();
                else res.note("图片无法解码或已超预览像素上限 "+v);
                bitmaps.put(v,b);
            }
            Bitmap b=bitmaps.get(v);
            return b==null?null:new BitmapDrawable(ctx.getResources(),b);
        }
        if (n!=null) {
            if ("shape".equals(n.tag)) return shape(n);
            Node item=defaultItem(n);
            if (item!=null) {
                if (item.attrs.containsKey("android:drawable")) return drawable(item.attrs.get("android:drawable"),depth+1);
                if (!item.children.isEmpty() && "shape".equals(item.children.get(0).tag)) return shape(item.children.get(0));
                return new ColorDrawable(color(item.attrs.get("android:color"),Color.TRANSPARENT));
            }
            if ("bitmap".equals(n.tag)) return drawable(n.attrs.get("android:src"),depth+1);
            res.note("暂不支持的图形 "+n.tag+" "+v);
            return null;
        }
        if (v.startsWith("@android:drawable/")) {
            String name=v.substring("@android:drawable/".length());
            if (name.matches("[a-z0-9_]{1,100}")) {
                int id=ctx.getResources().getIdentifier(name,"drawable","android");
                if (id!=0) try { return androidx.appcompat.content.res.AppCompatResources.getDrawable(ctx, id); }
                catch (RuntimeException ignored) { /* Non-drawable or unavailable on this release. */ }
            }
            return null;
        }
        if (v.startsWith("@drawable/") || v.startsWith("@mipmap/")) return null;
        return new ColorDrawable(color(v,Color.TRANSPARENT));
    }

    private static Bitmap bitmap(byte[] bytes) {
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
        if (opts.outWidth<1 || opts.outHeight<1 || opts.outWidth>16384 || opts.outHeight>16384) return null;
        opts.inSampleSize=1;
        while (Math.max(opts.outHeight,opts.outWidth)/opts.inSampleSize>768) opts.inSampleSize*=2;
        opts.inJustDecodeBounds=false;
        opts.inScaled=false;
        return BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
    }

    private GradientDrawable shape(Node n) {
        GradientDrawable g=new GradientDrawable();
        if ("oval".equals(n.attrs.get("android:shape"))) g.setShape(GradientDrawable.OVAL);
        for (Node it:n.children) {
            Map<String,String> a=it.attrs;
            switch (it.tag) {
                case "solid": g.setColor(color(a.get("android:color"),Color.TRANSPARENT)); break;
                case "stroke": g.setStroke(Math.max(0,px(a.get("android:width"),1)),color(a.get("android:color"),foreground)); break;
                case "size": g.setSize(px(a.get("android:width"),-1),px(a.get("android:height"),-1)); break;
                case "corners":
                    int r=px(a.get("android:radius"),0);
                    int tl=px(a.get("android:topLeftRadius"),r),tr=px(a.get("android:topRightRadius"),r);
                    int bl=px(a.get("android:bottomLeftRadius"),r),br=px(a.get("android:bottomRightRadius"),r);
                    g.setCornerRadii(new float[]{tl,tl,tr,tr,br,br,bl,bl});
                    break;
                case "gradient":
                    int l=color(a.get("android:startColor"),surface),h=color(a.get("android:endColor"),primary);
                    g.setColors(a.containsKey("android:centerColor")?
                            new int[]{l,color(a.get("android:centerColor"),surface),h}:new int[]{l,h});
                    GradientDrawable.Orientation[] angles={GradientDrawable.Orientation.LEFT_RIGHT,GradientDrawable.Orientation.BL_TR,
                            GradientDrawable.Orientation.BOTTOM_TOP,GradientDrawable.Orientation.BR_TL,GradientDrawable.Orientation.RIGHT_LEFT,
                            GradientDrawable.Orientation.TR_BL,GradientDrawable.Orientation.TOP_BOTTOM,GradientDrawable.Orientation.TL_BR};
                    g.setOrientation(angles[Math.floorMod(Math.round(number(a.get("android:angle"),0)/45),8)]);
                    break;
            }
        }
        return g;
    }

    private Bitmap vector(Node n) {
        float vw=number(n.attrs.get("android:viewportWidth"),24),vh=number(n.attrs.get("android:viewportHeight"),24);
        if (vw<0.01f || vh<0.01f) return null;
        int w=Math.max(1,Math.min(512,px(n.attrs.get("android:width"),dp(24))));
        int h=Math.max(1,Math.min(512,px(n.attrs.get("android:height"),dp(24))));
        Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        b.setDensity(ctx.getResources().getDisplayMetrics().densityDpi);
        Canvas c=new Canvas(b);
        c.scale(w/vw,h/vh);
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        int remaining=24000;
        for (Node part:n.children) {
            if (!"path".equals(part.tag)) { res.note("矢量图仅预览基础 path"); continue; }
            Map<String,String> a=part.attrs;
            String path=a.get("android:pathData");
            if (path==null || (remaining-=path.length())<0) break;
            Path p=PathParser.createPathFromPathData(path);
            if (p==null) continue;
            if ("evenOdd".equals(a.get("android:fillType"))) p.setFillType(Path.FillType.EVEN_ODD);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color(a.get("android:fillColor"),Color.TRANSPARENT));
            c.drawPath(p,paint);
            if (a.containsKey("android:strokeColor")) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(0,number(a.get("android:strokeWidth"),1)));
                paint.setColor(color(a.get("android:strokeColor"),foreground));
                c.drawPath(p,paint);
            }
        }
        return b;
    }
}
