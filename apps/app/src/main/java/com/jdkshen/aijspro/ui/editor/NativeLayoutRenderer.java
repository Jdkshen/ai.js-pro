package com.jdkshen.aijspro.ui.editor;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Space;
import android.widget.Switch;
import android.widget.TextView;

import androidx.cardview.widget.CardView;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.constraintlayout.widget.Guideline;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.chip.Chip;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.jdkshen.aijspro.ui.editor.NativeLayoutDocument.Node;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static com.jdkshen.aijspro.ui.editor.NativePreviewLayoutParams.gravity;

/**
 * Safe Android XML preview. A tag chooses a built-in widget from an allowlist;
 * neither class names nor listener names in project XML are ever invoked.
 */
public final class NativeLayoutRenderer {
    public static final class Result {
        public final View view;
        public final Map<String,View> views;
        public final List<String> warnings;
        private Result(View v,Map<String,View> ids,Set<String> notes) {
            view=v;
            views=Collections.unmodifiableMap(ids);
            warnings=Collections.unmodifiableList(new ArrayList<>(notes));
        }
    }

    public static final class Prepared {
        private final NativeLayoutDocument doc;
        private final NativePreviewResources resources;
        private final Map<String,Bitmap> images;
        private final int width,height;
        private final boolean dark;
        private Prepared(File file,NativeLayoutDocument doc,int width,int height,boolean dark) {
            this.doc=doc;
            this.width=width;
            this.height=height;
            this.dark=dark;
            resources=new NativePreviewResources(file,doc,dark,width>height);
            images=NativePreviewPaint.decodeImages(resources);
        }
    }

    /** Resource loading and XML parsing run on the caller's background executor. */
    public static Prepared prepare(File file,NativeLayoutDocument doc,int widthDp,int heightDp,boolean dark) {
        if (doc==null || widthDp<1 || heightDp<1) throw new IllegalArgumentException("无效的 XML 或预览尺寸");
        return new Prepared(file,doc,widthDp,heightDp,dark);
    }

    public static Result render(Context ctx,File file,NativeLayoutDocument doc,int widthDp,int heightDp,boolean dark) {
        return render(ctx,prepare(file,doc,widthDp,heightDp,dark));
    }

    /** Construct views on the main thread. Owner performs exact measure/layout and any scaling. */
    public static Result render(Context ctx,Prepared data) {
        return new NativeLayoutRenderer(ctx,data).result(data);
    }

    private final Context ctx;
    private final NativePreviewResources res;
    private final NativePreviewPaint p;
    private final Map<String,View> views=new LinkedHashMap<>();
    private final Set<Node> paths=new HashSet<>();
    private int created;

    private NativeLayoutRenderer(Context context,Prepared data) {
        Configuration config=new Configuration(context.getResources().getConfiguration());
        config.uiMode=(config.uiMode&~Configuration.UI_MODE_NIGHT_MASK)
                | (data.dark?Configuration.UI_MODE_NIGHT_YES:Configuration.UI_MODE_NIGHT_NO);
        config.orientation=data.width>data.height?Configuration.ORIENTATION_LANDSCAPE:Configuration.ORIENTATION_PORTRAIT;
        config.screenWidthDp=data.width;
        config.screenHeightDp=data.height;
        config.smallestScreenWidthDp=Math.min(data.width,data.height);
        int theme=data.dark?com.google.android.material.R.style.Theme_Material3_Dark_NoActionBar:
                com.google.android.material.R.style.Theme_Material3_Light_NoActionBar;
        ctx=new ContextThemeWrapper(context.createConfigurationContext(config),theme);
        res=data.resources;
        p=new NativePreviewPaint(ctx,res,data.dark,data.images);
    }

    private Result result(Prepared data) {
        FrameLayout root=new FrameLayout(ctx);
        root.setLayoutParams(new FrameLayout.LayoutParams(p.dp(data.width),p.dp(data.height)));
        root.setBackgroundColor(p.color("?android:attr/windowBackground",p.surface));
        root.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        if (android.os.Build.VERSION.SDK_INT>=26)
            root.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        add(root,data.doc.root,Collections.emptyMap(),true,0);
        return new Result(root,views,res.notes);
    }

    private static String tag(Node n) {
        String tag=n.tag;
        String name=tag.substring(tag.lastIndexOf('.')+1);
        return name.startsWith("AppCompat")?name.substring("AppCompat".length()):name;
    }

    private static boolean omit(Node n) {
        return "data".equals(n.tag) || "requestFocus".equals(n.tag) || "tag".equals(n.tag);
    }

    private void children(ViewGroup parent,Node node,boolean original,int depth) {
        Map<String,Integer> ids=new HashMap<>();
        for (Node child:node.children) if (!omit(child)) {
            String id=child.attrs.get("android:id");
            if (id!=null) ids.put(id.substring(id.indexOf('/')+1),View.generateViewId());
        }
        for (Node child:node.children) if (!omit(child)) {
            if (parent.getChildCount()>0 && (parent instanceof ScrollView || parent instanceof HorizontalScrollView
                    || parent instanceof TextInputLayout)) {
                res.note(node.key+" 仅展示首个子控件");
                break;
            }
            add(parent,child,ids,original,depth);
        }
    }

    private void add(ViewGroup parent,Node n,Map<String,Integer> ids,boolean original,int depth) {
        if (++created>320 || depth>24 || !paths.add(n)) {
            res.note("已截断循环引用、过多或过深的控件");
            return;
        }
        try {
            String type=tag(n);
            Map<String,String> a=res.attrs(n);
            if ("layout".equals(type) || "merge".equals(type)) {
                if (original) views.put(n.key,parent);
                children(parent,n,original,depth+1);
                return;
            }
            Node include="include".equals(type)?res.resource(a.get("layout")):null;
            if (include!=null) {
                // Include overrides belong to the source entry. Never expose the referenced file's IDs.
                Map<String,String> override=new HashMap<>(res.attrs(include));
                override.putAll(a);
                a=override;
            }
            Node source=include==null?n:include;
            if (include!=null) type=tag(include);
            View v="merge".equals(type)?new FrameLayout(ctx):widget(type,source,a);
            String id=a.get("android:id");
            Integer generated=id==null?null:ids.get(id.substring(id.indexOf('/')+1));
            v.setId(generated==null?View.generateViewId():generated);
            if (original) views.put(n.key,v);
            if (isList(type)) rows((LinearLayout)v,a,depth+1);
            else if (v instanceof ViewGroup && !source.children.isEmpty())
                children((ViewGroup)v,source,original && include==null,depth+1);
            configure(v,a);
            ViewGroup.MarginLayoutParams params=new NativePreviewLayoutParams(p,a,ids).build(parent);
            parent.addView(v,params);
        } finally { paths.remove(n); }
    }

    private static boolean isList(String type) {
        return "RecyclerView".equals(type) || "ListView".equals(type) || "GridView".equals(type);
    }

    private void rows(LinearLayout list,Map<String,String> a,int depth) {
        Node item=res.resource(a.get("tools:listitem"));
        boolean horizontal="horizontal".equals(a.get("android:orientation"));
        list.setOrientation(horizontal?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        int count=Math.max(1,Math.min(8,(int)p.number(a.get("tools:itemCount"),3)));
        if (item==null) res.note("列表缺少可读取的 tools:listitem，显示示意行");
        else res.note("列表以 tools:listitem 静态预览 "+count+" 行，未运行 Adapter");
        for (int i=0;i<count && created<=320;i++) {
            if (item!=null) add(list,item,Collections.emptyMap(),false,depth);
            else {
                TextView row=placeholder("列表项  "+(i+1));
                list.addView(row,new LinearLayout.LayoutParams(horizontal?p.dp(96):MATCH_PARENT,p.dp(52)));
            }
        }
    }

    private View widget(String type,Node n,Map<String,String> a) {
        switch(type) {
            case "FrameLayout": case "FragmentContainerView": return new FrameLayout(ctx);
            case "LinearLayout": case "LinearLayoutCompat": case "RadioGroup": {
                LinearLayout l=new LinearLayout(ctx);
                l.setOrientation("vertical".equals(a.get("android:orientation"))?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
                l.setGravity(gravity(a.get("android:gravity"),Gravity.TOP|Gravity.START));
                if (a.containsKey("android:weightSum")) l.setWeightSum(p.number(a.get("android:weightSum"),0));
                return l;
            }
            case "ConstraintLayout": return new ConstraintLayout(ctx);
            case "Guideline": return new Guideline(ctx);
            case "CardView": return new CardView(ctx);
            case "MaterialCardView": return new MaterialCardView(ctx);
            case "ScrollView": case "NestedScrollView": {
                ScrollView s=new ScrollView(ctx);
                s.setFillViewport(yes(a.get("android:fillViewport")));
                return s;
            }
            case "HorizontalScrollView": return new HorizontalScrollView(ctx);
            case "RecyclerView": case "ListView": case "GridView": return new LinearLayout(ctx);
            case "Toolbar": case "MaterialToolbar": {
                TextView title=new TextView(ctx);
                title.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
                title.setTextSize(21);
                title.setMinHeight(p.dp(56));
                title.setPadding(p.dp(16),0,p.dp(16),0);
                title.setText(text(first(a,"app:title","android:title")));
                res.note(n.key+" · 工具栏仅预览标题");
                return title;
            }
            case "TextView": case "MaterialTextView": return new TextView(ctx);
            case "EditText": case "AutoCompleteTextView": return new EditText(ctx);
            case "TextInputLayout": return new TextInputLayout(ctx);
            case "TextInputEditText": return new TextInputEditText(ctx);
            case "Button": return new Button(ctx);
            case "MaterialButton": return new MaterialButton(ctx);
            case "Chip": return new Chip(ctx);
            case "CheckBox": return new CheckBox(ctx);
            case "MaterialCheckBox": return new MaterialCheckBox(ctx);
            case "RadioButton": case "MaterialRadioButton": return new RadioButton(ctx);
            case "Switch": case "SwitchCompat": return new Switch(ctx);
            case "MaterialSwitch": case "SwitchMaterial": return new MaterialSwitch(ctx);
            case "ImageView": case "ImageButton": case "ShapeableImageView": return new ImageView(ctx);
            case "SeekBar": case "Slider": return new SeekBar(ctx);
            case "ProgressBar": case "LinearProgressIndicator":
                return new ProgressBar(ctx,null,android.R.attr.progressBarStyleHorizontal);
            case "View": case "MaterialDivider": return new View(ctx);
            case "Space": return new Space(ctx);
            default:
                res.note(n.key+" · "+type+" 以占位显示");
                if (n.children.isEmpty()) return placeholder(type);
                LinearLayout container=new LinearLayout(ctx);
                container.setOrientation(LinearLayout.VERTICAL);
                return container;
        }
    }

    private TextView placeholder(String type) {
        TextView label=new TextView(ctx);
        label.setText(type);
        label.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        label.setTextSize(13);
        label.setTextColor(p.foreground);
        label.setBackgroundColor((p.primary&0xffffff)|0x16000000);
        label.setPadding(p.dp(14),p.dp(10),p.dp(14),p.dp(10));
        return label;
    }

    private boolean yes(String value) { return "true".equals(res.resolve(value)); }
    private String text(String raw) {
        String s=res.resolve(raw);
        if (s!=null && (s.startsWith("@{") || s.startsWith("@={"))) {
            res.note("动态绑定仅显示 tools 样例数据");
            return "";
        }
        if (s!=null && s.startsWith("@string/")) res.note("未找到 "+s);
        return s!=null && s.length()>4096?s.substring(0,4096):s;
    }
    private static String first(Map<String,String> a,String... keys) {
        for (String k:keys) if (a.containsKey(k)) return a.get(k);
        return null;
    }
    private void configure(View v,Map<String,String> a) {
        String visibility=first(a,"tools:visibility","android:visibility");
        if ("gone".equals(visibility)) v.setVisibility(View.GONE);
        if ("invisible".equals(visibility)) v.setVisibility(View.INVISIBLE);
        if (a.containsKey("android:enabled")) v.setEnabled(yes(a.get("android:enabled")));
        v.setAlpha(Math.max(0,Math.min(1,p.number(a.get("android:alpha"),1))));
        v.setTranslationX(p.px(a.get("android:translationX"),0));
        v.setTranslationY(p.px(a.get("android:translationY"),0));
        if (a.containsKey("android:minHeight")) v.setMinimumHeight(Math.max(0,p.px(a.get("android:minHeight"),0)));
        if (a.containsKey("android:minWidth")) v.setMinimumWidth(Math.max(0,p.px(a.get("android:minWidth"),0)));
        if (a.containsKey("android:elevation")) v.setElevation(p.px(a.get("android:elevation"),0));
        String bg=a.get("android:background");
        String tint=first(a,"app:backgroundTint","android:backgroundTint","backgroundTint");
        if (v instanceof CardView) {
            CardView card=(CardView)v;
            String fill=first(a,"app:cardBackgroundColor","cardBackgroundColor","android:background");
            if (fill!=null) card.setCardBackgroundColor(p.color(fill,p.surface));
            String radius=first(a,"app:cardCornerRadius","cardCornerRadius");
            if (radius!=null) card.setRadius(Math.max(0,p.px(radius,0)));
            String elevation=first(a,"app:cardElevation","cardElevation");
            if (elevation!=null) card.setCardElevation(Math.max(0,p.px(elevation,0)));
            if (card instanceof MaterialCardView) {
                MaterialCardView material=(MaterialCardView)card;
                material.setStrokeColor(p.color(a.get("app:strokeColor"),Color.TRANSPARENT));
                material.setStrokeWidth(Math.max(0,p.px(a.get("app:strokeWidth"),0)));
            }
        } else {
            if (v instanceof MaterialButton) {
                MaterialButton b=(MaterialButton)v;
                if (a.containsKey("app:cornerRadius")) b.setCornerRadius(Math.max(0,p.px(a.get("app:cornerRadius"),0)));
                if (a.containsKey("app:icon")) b.setIcon(p.drawable(a.get("app:icon")));
                if (tint==null && bg==null) tint="?attr/colorPrimary";
            }
            if (bg!=null) v.setBackground(p.drawable(bg));
            if (tint!=null) v.setBackgroundTintList(ColorStateList.valueOf(p.color(tint,p.primary)));
        }
        if (v instanceof TextView) configureText((TextView)v,a);
        if (v instanceof CompoundButton) ((CompoundButton)v).setChecked(yes(first(a,"tools:checked","android:checked")));
        if (v instanceof TextInputLayout && a.containsKey("android:hint"))
            ((TextInputLayout)v).setHint(text(a.get("android:hint")));
        if (v instanceof ImageView) configureImage((ImageView)v,a);
        if (v instanceof ProgressBar) {
            ProgressBar b=(ProgressBar)v;
            b.setIndeterminate(false);
            b.setMax(Math.max(1,(int)p.number(a.get("android:max"),100)));
            b.setProgress((int)p.number(first(a,"tools:progress","android:progress","android:value"),0));
        }
        padding(v,a);
        v.setClickable(false);
        v.setLongClickable(false);
        v.setFocusable(false);
        v.jumpDrawablesToCurrentState();
    }

    private void configureText(TextView t,Map<String,String> a) {
        String label=text(first(a,"tools:text","android:text"));
        if (t instanceof EditText) {
            String type=a.get("android:inputType");
            if (yes(a.get("android:password")) || type!=null && type.toLowerCase(java.util.Locale.ROOT).contains("password")) {
                t.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
                if (label!=null && !label.isEmpty()) label="••••••";
            }
        }
        if (label!=null) t.setText(label);
        if (a.containsKey("android:hint")) t.setHint(text(a.get("android:hint")));
        if (a.containsKey("android:textColorHint")) t.setHintTextColor(p.color(a.get("android:textColorHint"),p.foreground));
        if (a.containsKey("android:includeFontPadding")) t.setIncludeFontPadding(yes(a.get("android:includeFontPadding")));
        if (a.containsKey("android:lineSpacingExtra") || a.containsKey("android:lineSpacingMultiplier")) {
            float spacing=Math.min(10,Math.max(0.1f,p.number(a.get("android:lineSpacingMultiplier"),1)));
            t.setLineSpacing(p.px(a.get("android:lineSpacingExtra"),0),spacing);
        }
        if (a.containsKey("android:letterSpacing"))
            t.setLetterSpacing(Math.max(-.5f,Math.min(5,p.number(a.get("android:letterSpacing"),0))));
        if (a.containsKey("android:textColor")) t.setTextColor(p.color(a.get("android:textColor"),p.foreground));
        else if (!(t instanceof Button)) t.setTextColor(p.color("?android:attr/textColorPrimary",p.foreground));
        int size=p.px(a.get("android:textSize"),0);
        if (size>0) t.setTextSize(TypedValue.COMPLEX_UNIT_PX,Math.min(512,size));
        String style=a.get("android:textStyle");
        if (style!=null) {
            boolean bold=style.contains("bold"), italic=style.contains("italic");
            int face=bold&&italic?Typeface.BOLD_ITALIC:(bold?Typeface.BOLD:(italic?Typeface.ITALIC:Typeface.NORMAL));
            t.setTypeface(t.getTypeface(),face);
        }
        if (a.containsKey("android:textAllCaps")) t.setAllCaps(yes(a.get("android:textAllCaps")));
        if (a.containsKey("android:gravity")) t.setGravity(gravity(a.get("android:gravity"),t.getGravity()));
        if ("center".equals(a.get("android:textAlignment"))) t.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        if ("textEnd".equals(a.get("android:textAlignment"))) t.setTextAlignment(View.TEXT_ALIGNMENT_TEXT_END);
        if ("textStart".equals(a.get("android:textAlignment"))) t.setTextAlignment(View.TEXT_ALIGNMENT_TEXT_START);
        if (a.containsKey("android:singleLine") && !(t instanceof Chip)) t.setSingleLine(yes(a.get("android:singleLine")));
        if (a.containsKey("android:maxLines") && !(t instanceof Chip))
            t.setMaxLines(Math.max(1,Math.min(512,(int)p.number(a.get("android:maxLines"),1))));
        String ellipsis=a.get("android:ellipsize");
        if ("end".equals(ellipsis)) t.setEllipsize(TextUtils.TruncateAt.END);
        if ("middle".equals(ellipsis)) t.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        if ("start".equals(ellipsis)) t.setEllipsize(TextUtils.TruncateAt.START);
    }

    private void configureImage(ImageView v,Map<String,String> a) {
        String src=first(a,"tools:src","app:srcCompat","android:src");
        if (src!=null) {
            Drawable d=p.drawable(src);
            if (d!=null) v.setImageDrawable(d);
            else res.note("未加载图片 "+src);
        }
        if (a.containsKey("android:adjustViewBounds")) v.setAdjustViewBounds(yes(a.get("android:adjustViewBounds")));
        String tint=first(a,"app:tint","android:tint");
        if (tint!=null) v.setImageTintList(ColorStateList.valueOf(p.color(tint,p.foreground)));
        String scale=a.get("android:scaleType");
        if ("centerCrop".equals(scale)) v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if ("centerInside".equals(scale)) v.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        if ("fitXY".equals(scale)) v.setScaleType(ImageView.ScaleType.FIT_XY);
        if ("center".equals(scale)) v.setScaleType(ImageView.ScaleType.CENTER);
    }

    private void padding(View v,Map<String,String> a) {
        int all=p.px(a.get("android:padding"),-1);
        int x=p.px(a.get("android:paddingHorizontal"),all),y=p.px(a.get("android:paddingVertical"),all);
        int l=p.px(first(a,"android:paddingStart","android:paddingLeft"),x);
        int r=p.px(first(a,"android:paddingEnd","android:paddingRight"),x);
        int t=p.px(a.get("android:paddingTop"),y),b=p.px(a.get("android:paddingBottom"),y);
        if (l<0 && r<0 && t<0 && b<0) return;
        l=l<0?v.getPaddingLeft():l;
        r=r<0?v.getPaddingRight():r;
        t=t<0?v.getPaddingTop():t;
        b=b<0?v.getPaddingBottom():b;
        if (v instanceof CardView) ((CardView)v).setContentPadding(l,t,r,b);
        else v.setPadding(l,t,r,b);
    }
}
