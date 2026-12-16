package com.jdkshen.aijspro.ui.editor;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import com.bumptech.glide.Glide;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.ui.editor.StudioDesign.Layer;
import com.stardust.autojs.core.ui.inflater.util.LinearGradientSpec;
import com.stardust.autojs.core.ui.inflater.util.StudioImageDrawable;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.util.HashMap;
import java.util.Map;



/** Design, comparison and local interactive preview share a native view factory. */
final class StudioBoard extends FrameLayout implements StudioCanvas.Tool {
    interface Listener {
        void select(Layer layer);
        void commit(Layer layer, JSONObject props);
        default void preview(StudioDesign.Drag drag) {}
        default void reorder(Layer layer,int index) {}
        default void textChanged(String id, String value) {}
        void navigate(String page);
    }
    private final StudioDesign design;
    private final boolean run, resourcesOnly;
    private final Listener listener;
    private final Context themed;
    private final float density;
    private final Map<String,View> views = new HashMap<>();
    private final Map<String,FrameLayout> scrollContents = new HashMap<>();
    final JSONArray placeholderIds = new JSONArray();
    private final Map<String,Integer> origins = new HashMap<>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int maxHeight;
    int wide;
    boolean hand, snap=true;
    private StudioDesign.Drag moving;
    private float scale=1;

    StudioBoard(Context context,StudioDesign design,boolean run,boolean dark,Listener listener) {
        this(context,design,run,dark,listener,false);
    }

    StudioBoard(Context context,StudioDesign design,boolean run,boolean dark,Listener listener,boolean resourcesOnly) {
        super(context);
        this.resourcesOnly=resourcesOnly;
        this.design=design;
        this.run=run;
        this.listener=listener;
        themed = new ContextThemeWrapper(context,R.style.AppTheme);
        density=getResources().getDisplayMetrics().density;
        setClipChildren(false);
        Map<String,ViewGroup> hosts=new HashMap<>();
        for (Layer page: design.pages) {
            if (run && page!=design.selected.page) continue;
            origins.put(page.id,wide);
            if (!run) {
                TextView name=new TextView(context);
                name.setText(page.name());
                name.setTextColor(dark?0xffdee6f0:0xff405269);
                name.setTypeface(Typeface.DEFAULT_BOLD);
                name.setGravity(Gravity.CENTER_VERTICAL);
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                addView(name,at(wide,0,page.w(),34));
            }
            FrameLayout sheet = new FrameLayout(themed);
            String background = page.resolved.optString("background");
            sheet.setBackground(LinearGradientSpec.matches(background)
                    ? LinearGradientSpec.parse(background).drawable(run ? 0 : dp(12))
                    : shape(Color.parseColor(background),run?0:12));
            decorate(sheet,page,run?0:12);
            sheet.setClipToOutline(true);
            addView(sheet,at(wide,run?0:34,page.w(),page.h()));
            views.put(page.id,sheet);
            hosts.put(page.id,content(sheet,page));
            wide+=page.w()+(run?0:36);
            maxHeight=Math.max(maxHeight,page.h()+(run?0:34));
        }
        if (!run) wide-=36;
        for(Layer l:design.layers) {
            if (l.parent==null || l.hidden || !hosts.containsKey(l.parent.id)) continue;
            View v=control(l);
            views.put(l.id,v);
            LayoutParams lp = new LayoutParams(dp(l.w()), dp(l.h()), Gravity.LEFT | Gravity.TOP);
            lp.leftMargin = offsetPx(l.left, l.parent.left);
            lp.topMargin = offsetPx(l.top, l.parent.top);
            hosts.get(l.parent.id).addView(v,lp);
            if (l.children()!=null) hosts.put(l.id,content((ViewGroup)v,l));
        }
    }

    private ViewGroup content(ViewGroup outer,Layer layer) {
        int height=layer.resolved.optInt("contentHeight",layer.h());
        // An offscreen step can switch between fitting and overflowing. Keep
        // the same ScrollView so reflow never loses a user's simulated offset.
        if (!run || !layer.resolved.optBoolean("scroll") || (!resourcesOnly && height<=layer.h())) return outer;
        ScrollView scroll=new ScrollView(themed);
        scroll.setVerticalScrollBarEnabled(false);
        FrameLayout inner=new FrameLayout(themed);
        inner.setMinimumHeight(dp(height));
        if (resourcesOnly) scrollContents.put(layer.id, inner);
        // ScrollView handles gestures itself. A click on its unclaimed content
        // should reach the card, but be cancelled once a drag starts.
        if (layer.resolved.has("action")) inner.setOnClickListener(v -> outer.performClick());
        scroll.addView(inner,new LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT));
        outer.addView(scroll,new LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT));
        return inner;
    }

    View view(String id) { return views.get(id); }

    // Update existing views in place. Recreating the board would reset previous
    // input, slider and checkbox steps and could scroll the target into view.
    void reflowPreview(StudioDesign measured) {
        for (Layer layer : measured.layers) {
            View v = views.get(layer.id);
            if (v == null) continue;
            FrameLayout inner = scrollContents.get(layer.id);
            if (inner != null) inner.setMinimumHeight(dp(layer.resolved.optInt("contentHeight", layer.h())));
            if (layer.parent == null) continue;
            LayoutParams lp = (LayoutParams) v.getLayoutParams();
            int x = offsetPx(layer.left, layer.parent.left), y = offsetPx(layer.top, layer.parent.top);
            int w = dp(layer.w()), h = dp(layer.h());
            if (lp.width != w || lp.height != h || lp.leftMargin != x || lp.topMargin != y) {
                lp.width = w;
                lp.height = h;
                lp.leftMargin = x;
                lp.topMargin = y;
                v.setLayoutParams(lp);
            }
        }
    }

    void saveValues(Map<String,Object> saved) {
        for (Map.Entry<String,View> entry : views.entrySet()) {
            View view=entry.getValue();
            if (view instanceof CompoundButton) saved.put(entry.getKey(),((CompoundButton)view).isChecked());
            else if (view instanceof SeekBar) saved.put(entry.getKey(),((SeekBar)view).getProgress());
            else if (view instanceof TextView) saved.put(entry.getKey(),((TextView)view).getText().toString());
        }
    }

    void restoreValues(Map<String,Object> saved) {
        for (Map.Entry<String,Object> entry:saved.entrySet()) {
            View view=views.get(entry.getKey());
            Object value=entry.getValue();
            if (view instanceof CompoundButton && value instanceof Boolean) ((CompoundButton)view).setChecked((Boolean)value);
            else if (view instanceof SeekBar && value instanceof Integer) ((SeekBar)view).setProgress((Integer)value);
            else if (view instanceof TextView && value instanceof String) ((TextView)view).setText((String)value);
        }
    }

    int dp(float value) { return Math.round(value*density); }

    // Use one pixel grid for the entire page. At fractional densities,
    // rounding every local offset moves the same row when it is regrouped.
    private int offsetPx(int absolute, int parent) { return dp(absolute) - dp(parent); }

    private LayoutParams at(int left,int top,int width,int height) {
        LayoutParams lp=new LayoutParams(dp(width),dp(height),Gravity.LEFT|Gravity.TOP);
        lp.leftMargin=dp(left);
        lp.topMargin=dp(top);
        return lp;
    }

    @Override protected void onMeasure(int widthSpec,int heightSpec) {
        super.onMeasure(MeasureSpec.makeMeasureSpec(dp(wide),MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(dp(maxHeight),MeasureSpec.EXACTLY));
    }

    void focusPage(StudioCanvas view) {
        Layer p=design.selected.page;
        view.focus(dp(origins.get(p.id)),0,dp(p.w()),dp(p.h()+(run?0:34)));
    }

    private GradientDrawable shape(int color,int radius) {
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        return bg;
    }

    private void decorate(View view,Layer layer,int radius) {
        JSONObject n=layer.resolved;
        if (!n.has("backgroundImage")) return;
        if (!StudioImageDrawable.decorate(view,StudioBackground.source(n),
                n.optString("backgroundScale","cover"),dp(radius),resourcesOnly)) {
            // A missing photo reveals the base fill without disturbing any child.
            for (int i=0;i<placeholderIds.length();i++) if (layer.id.equals(placeholderIds.optString(i))) return;
            placeholderIds.put(layer.id);
        } else if (radius>0) view.setClipToOutline(true);
    }

    private View control(Layer l) {
        JSONObject n=l.resolved;
        String type=l.type, text=n.optString("text","");
        boolean fab="fab".equals(type), material=fab || "materialButton".equals(type);
        boolean button=material || "button".equals(type);
        boolean meter="slider".equals(type)||"progress".equals(type);
        int radius=n.optInt("radius",fab?Math.min(l.w(),l.h())/2:button?12:"card".equals(type)?16:0);
        String background=n.optString("background",button?"#2962FF":"card".equals(type)?"#FFFFFF":
                "divider".equals(type)?"#D4D9E2":"#00000000");
        boolean gradient=LinearGradientSpec.matches(background);
        boolean layered=gradient || n.has("backgroundImage");
        int fill=gradient ? Color.TRANSPARENT : Color.parseColor(background);
        Layer surface=l;
        while (surface.parent!=null && !surface.resolved.has("background") && !"card".equals(surface.type)) surface=surface.parent;
        String contrast=StudioExporter.foreground(surface.resolved.optString("background","#FFFFFF"));
        int ink=Color.parseColor(n.optString("color",button?StudioExporter.buttonForeground(n.optString("background","#2962FF")):meter?"#2962FF":contrast));
        View view;
        switch(type) {
            case "group": case "card": view=new FrameLayout(themed); break;
            case "image":
                ImageView image=new ImageView(themed);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                if (!resourcesOnly && text.startsWith("/")) {
                    // Never load a network URI from an imported layout.
                    Glide.with(themed).load(new File(text)).apply(new com.bumptech.glide.request.RequestOptions()
                            .override(Math.min(1024,dp(l.w())),Math.min(1024,dp(l.h())))
                            .error(android.R.drawable.ic_menu_gallery)).into(image);
                } else {
                    int id="ic_launcher".equals(text)?getContext().getApplicationInfo().icon:
                            text.isEmpty()?0:getResources().getIdentifier(text,"drawable",getContext().getPackageName());
                    try { if(id!=0) image.setImageResource(id); }
                    catch (RuntimeException e) { id=0; }
                    if (id==0 || image.getDrawable()==null) {
                        placeholderIds.put(l.id);
                        image.setImageResource(android.R.drawable.ic_menu_gallery);
                    }
                }
                if (n.has("color")) image.setImageTintList(ColorStateList.valueOf(ink));
                view=image;
                break;
            case "divider": view=new View(themed); break;
            case "slider": case "progress":
                ProgressBar progress="slider".equals(type)?new SeekBar(themed):
                        new ProgressBar(themed,null,android.R.attr.progressBarStyleHorizontal);
                progress.setMax(100);
                progress.setProgress(n.optInt("value"));
                progress.setProgressTintList(ColorStateList.valueOf(ink));
                if (progress instanceof SeekBar) ((SeekBar)progress).setThumbTintList(ColorStateList.valueOf(ink));
                view=progress;
                break;
            default:
                TextView t;
                switch(type) {
                    case "input":
                        EditText input=new EditText(themed);
                        input.setSingleLine(true);
                        input.setInputType(InputType.TYPE_CLASS_TEXT |
                                (n.optBoolean("password") ? InputType.TYPE_TEXT_VARIATION_PASSWORD : 0));
                        input.setHint(text);
                        if (n.has("value")) input.setText(n.optString("value"));
                        input.setHintTextColor((ink & 0xffffff)|0x99000000);
                        input.setFocusable(run);
                        t=input;
                        break;
                    case "switch": t=new Switch(themed); break;
                    case "checkbox": t=new CheckBox(themed); break;
                    case "materialButton": t=layered ? new TextView(themed) : new MaterialButton(themed); break;
                    case "fab": t=layered ? new TextView(themed) : new ExtendedFloatingActionButton(themed); break;
                    default: t=new TextView(themed);
                }
                if (!(t instanceof EditText)) t.setText(text);
                if (t instanceof CompoundButton) ((CompoundButton)t).setChecked(n.optBoolean("checked"));
                t.setAllCaps(false);
                t.setTextColor(ink);
                t.setTextSize((float) n.optDouble("size",16));
                int limit=StudioLayout.lineLimit(n);
                if (limit>0) {
                    t.setMaxLines(limit);
                    if (!"none".equals(n.optString("ellipsize"))) t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                }
                t.setMinWidth(0); t.setMinHeight(0);
                t.setTypeface(Typeface.DEFAULT,n.optBoolean("bold")?Typeface.BOLD:Typeface.NORMAL);
                String align=n.optString("align",button?"center":"start");
                t.setGravity(Gravity.CENTER_VERTICAL|("end".equals(align)?Gravity.END:"center".equals(align)?Gravity.CENTER_HORIZONTAL:Gravity.START));
                if (t instanceof MaterialButton) {
                    MaterialButton b=(MaterialButton)t;
                    b.setCornerRadius(dp(radius));
                    b.setBackgroundTintList(ColorStateList.valueOf(fill));
                    b.setInsetTop(0); b.setInsetBottom(0);
                    b.setStateListAnimator(null);
                    b.setElevation(0);
                }
                if (run && button) t.setClickable(true);
                view=t;
        }
        if (gradient) {
            view.setBackground(LinearGradientSpec.parse(background).drawable(dp(radius)));
            if (radius>0) view.setClipToOutline(true);
        } else if ((!material || layered) && (n.has("background") || layered || !(view instanceof EditText))) {
            GradientDrawable bg=shape(fill,radius);
            if (!run && l.children()!=null && l.children().length()==0)
                bg.setStroke(dp(1),0x8890a4b8,dp(5),dp(3));
            view.setBackground(bg);
            if (radius>0) view.setClipToOutline(true);
        }
        decorate(view,l,radius);
        if (l.children()==null && (!meter || n.has("padding") || l.insets.custom)) {
            view.setPadding(dp(l.insets.left),dp(l.insets.top),dp(l.insets.right),dp(l.insets.bottom));
        }
        view.setAlpha(n.optInt("alpha",100)/100f);
        view.setContentDescription(l.id);
        if (!run) { view.setFocusable(false); view.setClickable(false); }
        else if (n.has("action")) view.setOnClickListener(v -> performAction(n.optJSONObject("action")));
        return view;
    }

    // Bind only to the declaring view. Android dispatches to the innermost
    // consuming child first, so a button in a clickable card fires just once.
    private void performAction(JSONObject action) {
        if (action==null || listener==null) return;
        String target=action.optString("target");
        switch(action.optString("type")) {
            case "close": listener.navigate(null); break;
            case "page": listener.navigate(target); break;
            case "setText":
                View label=views.get(target);
                if (label instanceof TextView) {
                    ((TextView)label).setText(action.optString("value"));
                    listener.textChanged(target, action.optString("value"));
                }
                break;
        }
    }

    private int left(Layer l) { return origins.get(l.page.id)+l.left; }
    private int top(Layer l) { return 34+l.top; }
    private boolean contains(Layer l,float px,float py) {
        for(Layer p=l;p!=null;p=p.parent) {
            float dx=px-left(p),dy=py-top(p);
            if (dx<0 || dy<0 || dx>p.w() || dy>p.h()) return false;
        }
        return true;
    }

    @Override public boolean start(float px,float py,float factor) {
        if (hand || run) return false;
        float u=px/density,v=py/density;
        scale=factor;
        Layer sel=design.selected;
        boolean resize=sel.parent!=null && !sel.locked && !sel.hidden && !sel.parent.flow()
                && Math.hypot(u-left(sel)-sel.w(),v-top(sel)-sel.h()) < Math.min(18/scale,Math.min(sel.w(),sel.h())*.5);
        Layer picked=resize?sel:null;
        for (int i=design.layers.size()-1; picked==null && i>=0;i--) {
            Layer l=design.layers.get(i);
            if (!l.hidden && contains(l,u,v)) picked=l;
        }
        if (picked==null) return false;
        if (!picked.locked) picked=design.instance(picked);
        listener.select(picked);
        if (picked.parent==null || picked.locked || (picked.parent.flow() && design.linked(picked))) return false;
        moving=design.new Drag(picked,resize);
        return true;
    }

    // Only the preview view is translated. Source x/y (or flow order) change once, on UP.
    @Override public void drag(float dx,float dy) {
        StudioDesign.Drag d=moving;
        if (d==null) return;
        int oldTarget=d.target;
        d.preview(Math.round(dx/density),Math.round(dy/density),snap?5/scale:0);
        View view=views.get(d.item.id);
        view.setTranslationX(dp(d.x-d.startX));
        view.setTranslationY(dp(d.y-d.startY));
        view.setTranslationZ(dp(2));
        previewSize(view,d.width,d.height);
        if (oldTarget!=d.target) shiftSiblings(d,false);
        listener.preview(d);
        invalidate();
    }

    private void previewSize(View view,int width,int height) {
        LayoutParams lp=(LayoutParams)view.getLayoutParams();
        if (lp.width==dp(width) && lp.height==dp(height)) return;
        lp.width=dp(width);
        lp.height=dp(height);
        view.requestLayout();
    }

    private void shiftSiblings(StudioDesign.Drag d,boolean reset) {
        for (Layer layer:d.siblings) {
            if (layer==d.item || layer.hidden) continue;
            View view=views.get(layer.id);
            int shift=reset?0:dp(d.siblingShift(layer.index));
            if (d.row) view.setTranslationX(shift); else view.setTranslationY(shift);
        }
    }

    @Override public void finish(boolean changed,boolean cancel) {
        StudioDesign.Drag d=moving;
        moving=null;
        invalidate();
        if (d==null || !changed) return;
        Layer l=d.item;
        if (cancel || !d.changed()) {
            View view=views.get(l.id);
            view.setTranslationX(0);
            view.setTranslationY(0);
            view.setTranslationZ(0);
            previewSize(view,l.w(),l.h());
            if (d.flow) shiftSiblings(d,true);
            listener.select(l);
        } else if (d.flow) listener.reorder(l,d.target);
        else listener.commit(l,d.props());
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        Layer l=design.selected;
        if (run || l.hidden || !origins.containsKey(l.page.id)) return;
        float factor=getScaleX();
        float unit=density/Math.max(.1f,factor);
        int a=left(l), b=top(l);
        StudioDesign.Drag d=moving;
        if (d!=null && d.item==l) { a+=d.x-d.startX; b+=d.y-d.startY; }
        int right=dp(a+(d==null?l.w():d.width)), bottom=dp(b+(d==null?l.h():d.height));
        paint.setColor(l.locked?0xfff59f24:0xff338aff);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.6f*unit);
        canvas.drawRect(dp(a),dp(b),right,bottom,paint);
        if (l.parent==null || l.locked || l.parent.flow()) return;
        paint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(right,bottom,6*unit,paint);
        paint.setColor(Color.WHITE);
        canvas.drawCircle(right,bottom,3*unit,paint);
        paint.setStrokeWidth(unit);
        paint.setColor(0xffea589e);
        if (d==null) return;
        int guideX=d.guideX,guideY=d.guideY;
        if (guideX>=0) {
            int line=dp(left(l.parent)+l.parent.insets.left+guideX);
            canvas.drawLine(line,dp(top(l.parent)),line,dp(top(l.parent)+l.parent.h()),paint);
        }
        if (guideY>=0) {
            int line=dp(top(l.parent)+l.parent.insets.top+guideY);
            canvas.drawLine(dp(left(l.parent)),line,dp(left(l.parent)+l.parent.w()),line,paint);
        }
    }
}
