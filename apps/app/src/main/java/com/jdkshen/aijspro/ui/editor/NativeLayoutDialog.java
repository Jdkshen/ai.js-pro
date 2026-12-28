package com.jdkshen.aijspro.ui.editor;

import com.jdkshen.aijspro.R;
import android.app.*;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.text.*;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import androidx.core.view.WindowInsetsControllerCompat;
import com.jdkshen.aijspro.external.fileprovider.AppFileProvider;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.vd.VdHost;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;
import static android.view.ViewGroup.LayoutParams.*;
import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;

/** Non-executing visual editor for project Android XML. Only the Run tab starts a build. */
final class NativeLayoutDialog extends Dialog implements NativeLayoutCanvas.Listener {
    interface Saved {void update(String source);}
    private final Activity host;
    private final File file;
    private final Saved saved;
    private final AppThemePalette p;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final ArrayDeque<String> prev=new ArrayDeque<>(),next=new ArrayDeque<>();
    private final Runnable redraw=this::prepare;
    private final TextView[] tabs=new TextView[4];
    private String baseline,source,currentId,job;
    private int width=360,height=720,mode=1,rev;
    private boolean dark,editing,busy,ended;
    private NativeLayoutDocument doc;
    private NativeLayoutCanvas canvas;
    private EditText code;
    private TextView selected,notice,title,theme,dimensions,runStatus,save,actions;
    private LinearLayout stage,runBox,inspector,tools;
    private ScrollView logScroll;
    private String warnings="";
    private JSONObject artifact;

    NativeLayoutDialog(Activity activity,AppThemePalette palette,File file,String original,String draft,Saved callback){
        super(activity,palette.isDark?android.R.style.Theme_Material_NoActionBar:android.R.style.Theme_Material_Light_NoActionBar);
        host=activity;this.file=file;saved=callback;p=palette;
        dark=p.isDark;baseline=original;source=draft;
    }
    private int dp(float value){return Math.round(value*host.getResources().getDisplayMetrics().density);}
    private LinearLayout box(boolean vertical){
        LinearLayout v=new LinearLayout(getContext());v.setOrientation(vertical?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        v.setGravity(vertical?Gravity.START:Gravity.CENTER_VERTICAL);return v;
    }
    private GradientDrawable shape(int fill,int r){
        GradientDrawable d=new GradientDrawable();d.setColor(fill);d.setCornerRadius(dp(r));return d;
    }
    private TextView label(String value,int sp,int ink) {
        TextView v=new TextView(getContext());v.setTextSize(sp);v.setTextColor(ink);v.setText(value);
        v.setGravity(Gravity.CENTER_VERTICAL);v.setPadding(dp(8),0,dp(8),0);return v;
    }
    private TextView button(String text,Runnable click){
        TextView v=label(text,14,p.accent);v.setSingleLine();v.setGravity(Gravity.CENTER);
        v.setMinWidth(dp(44));v.setMinHeight(dp(42));v.setOnClickListener(ignored->click.run());v.setBackgroundResource(android.R.drawable.list_selector_background);
        return v;
    }
    private LinearLayout.LayoutParams weight(){ return new LinearLayout.LayoutParams(0,MATCH_PARENT,1); }
    private LinearLayout.LayoutParams fill(){ return new LinearLayout.LayoutParams(MATCH_PARENT,0,1); }
    private AlertDialog.Builder dialog(){return new AlertDialog.Builder(getContext());}
    private static String message(Throwable t){return t.getMessage()==null?t.getClass().getSimpleName():t.getMessage();}
    private void toast(String text){Toast.makeText(host,text,Toast.LENGTH_SHORT).show();}
    private static String simple(String tag){return tag.substring(tag.lastIndexOf('.')+1);}
    private static boolean same(String a,String b){return a!=null && a.equals(b);}

    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        Window w=getWindow();w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        w.setStatusBarColor(p.windowBackground);w.setNavigationBarColor(p.windowBackground);
        WindowInsetsControllerCompat bars=new WindowInsetsControllerCompat(w,w.getDecorView());
        bars.setAppearanceLightStatusBars(!p.isDark);bars.setAppearanceLightNavigationBars(!p.isDark);
        LinearLayout base=box(true);base.setBackgroundColor(p.windowBackground);base.setPadding(dp(8),0,dp(8),dp(6));
        LinearLayout nav=box(false);nav.addView(button("‹ 返回",this::onBackPressed));
        title=label(file.getName(),16,p.textPrimary);title.setTypeface(null,Typeface.BOLD);title.setSingleLine();title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        nav.addView(title,weight());nav.addView(button("历史",this::history));save=button("保存",()->review(false));nav.addView(save);
        base.addView(nav,MATCH_PARENT,dp(50));
        tools=box(false);tools.setBackground(shape(p.surfacePrimary,14));
        dimensions=button("",this::sizeMenu);theme=button("",()->{dark=!dark;schedule(0);});
        tools.addView(dimensions,weight());tools.addView(button("横竖",()->size(height,width)));tools.addView(theme);
        tools.addView(button("适应",()->canvas.reset()));tools.addView(button("撤销",()->undo(false)));tools.addView(button("重做",()->undo(true)));
        base.addView(tools,MATCH_PARENT,dp(44));
        stage=box(true);
        code=new EditText(getContext());code.setTypeface(Typeface.MONOSPACE);code.setTextSize(13);code.setGravity(Gravity.TOP|Gravity.START);
        code.setTextColor(p.textPrimary);code.setBackground(shape(p.editorBackground,12));code.setPadding(dp(10),dp(10),dp(10),dp(10));
        code.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        code.setSingleLine(false);code.setHorizontallyScrolling(false);code.setText(source);code.setId(View.NO_ID);
        code.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){}
            public void afterTextChanged(Editable value){if(!editing) changed(value.toString(),true);}
        });
        canvas=new NativeLayoutCanvas(getContext(),p,this);
        stage.addView(canvas,fill());stage.addView(code,fill());base.addView(stage,fill());
        runBox=box(true);
        runBox.addView(button("编译当前工程",this::confirmBuild),MATCH_PARENT,dp(48));
        runStatus=label("只编译已保存的工程。请先安装对应工具链。",14,p.textPrimary);
        runStatus.setPadding(dp(14),dp(14),dp(14),dp(14));runStatus.setTextIsSelectable(true);
        logScroll=new ScrollView(getContext());logScroll.setBackground(shape(p.surfacePrimary,14));logScroll.addView(runStatus);
        runBox.addView(logScroll,fill());
        LinearLayout commands=box(false);
        commands.addView(button("安装 APK",this::install),weight());
        commands.addView(button("虚拟屏运行",this::launch),weight());
        commands.addView(button("查看画面",this::showFrame),weight());
        runBox.addView(commands,MATCH_PARENT,dp(48));base.addView(runBox,fill());
        inspector=box(false);inspector.setBackground(shape(p.surfacePrimary,14));
        inspector.addView(button("图层",this::layers));selected=button("",this::inspect);selected.setTextColor(p.textPrimary);
        selected.setEllipsize(TextUtils.TruncateAt.END);inspector.addView(selected,weight());actions=button("属性",this::inspect);
        inspector.addView(actions);base.addView(inspector,MATCH_PARENT,dp(46));
        notice=label("",12,p.textSecondary);notice.setMaxLines(2);notice.setEllipsize(TextUtils.TruncateAt.END);
        notice.setOnClickListener(v->dialog().setTitle("预览说明").setMessage(warnings).setPositiveButton("知道了",null).show());
        base.addView(notice,MATCH_PARENT,dp(39));
        LinearLayout modes=box(false);String[] titles={"源码","设计","分屏","运行"};
        for(int i=0;i<4;i++){
            final int to=i;tabs[i]=button(titles[i],()->setMode(to));modes.addView(tabs[i],weight());
        }
        base.addView(modes,MATCH_PARENT,dp(46));setContentView(base);setCanceledOnTouchOutside(false);
        setMode(1);schedule(0);
    }

    private void setMode(int to){
        mode=to;
        if(to==1 || to==3) {
            ((InputMethodManager)host.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(code.getWindowToken(),0);
            code.clearFocus();
        }
        for(int i=0;i<tabs.length;i++){
            tabs[i].setTextColor(to==i?p.accent:p.textSecondary);
            tabs[i].setBackground(to==i?shape(p.accentMuted,14):null);
        }
        boolean side=host.getResources().getConfiguration().screenWidthDp>=600;
        stage.setOrientation(side?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        code.setLayoutParams(side?weight():fill());canvas.setLayoutParams(side?weight():fill());
        stage.setVisibility(to==3?View.GONE:View.VISIBLE);
        inspector.setVisibility(to==3?View.GONE:View.VISIBLE);tools.setVisibility(to==3?View.GONE:View.VISIBLE);
        runBox.setVisibility(to==3?View.VISIBLE:View.GONE);
        code.setVisibility(to==1?View.GONE:View.VISIBLE);canvas.setVisibility(to==0?View.GONE:View.VISIBLE);
        if(to==3 && job==null){
            try {runStatus.setText(host.getString(R.string.host_layout_compile_hint, NativeLayoutBuild.projectRoot(file).getPath()));}
            catch(Exception e){runStatus.setText(message(e));}
        }
    }
    private void sizeMenu(){
        String[] labels={"紧凑手机 · 320 × 640","常规手机 · 360 × 720","大屏手机 · 412 × 892","平板 · 600 × 900","横屏 · 800 × 400","自定义尺寸"};
        int[][] values={{320,640},{360,720},{412,892},{600,900},{800,400}};
        dialog().setTitle("预览尺寸 · dp").setItems(labels,(d,i)->{
            if(i<values.length)size(values[i][0],values[i][1]);
            else{
                LinearLayout body=box(true);body.setPadding(dp(18),0,dp(18),0);
                EditText a=input(body,"宽度 240–960",String.valueOf(width)),b=input(body,"高度 240–1200",String.valueOf(height));
                a.setInputType(InputType.TYPE_CLASS_NUMBER);b.setInputType(InputType.TYPE_CLASS_NUMBER);
                dialog().setTitle("自定义尺寸").setView(body).setPositiveButton("应用",(v,k)->{
                    try {size(Integer.parseInt(a.getText().toString()),Integer.parseInt(b.getText().toString()));}
                    catch(Exception e){toast("请填写有效尺寸");}
                }).setNegativeButton("取消",null).show();
            }
        }).show();
    }
    private void size(int w,int h) {
        try {NativeLayoutImage.check(w,h);width=w;height=h;schedule(0);}
        catch(IllegalArgumentException e){toast(message(e));}
    }
    private void schedule(long delay){
        rev++;main.removeCallbacks(redraw);main.postDelayed(redraw,delay);
        title.setText(source.equals(baseline) ? file.getName() : host.getString(R.string.host_modified_title, file.getName()));
        dimensions.setText(host.getString(R.string.host_view_size, width, height));
        theme.setText(dark ? R.string.host_layout_dark : R.string.host_layout_light);
        save.setEnabled(!busy);save.setAlpha(busy?.45f:1);
    }
    private void prepare(){
        if(ended)return;
        final int generation=rev,w=width,h=height;final String xml=source;final boolean night=dark;
        io.execute(()->{
            try {
                NativeLayoutDocument parsed=NativeLayoutDocument.parse(xml);
                NativeLayoutRenderer.Prepared ready=NativeLayoutRenderer.prepare(file,parsed,w,h,night);
                main.post(()->{
                    if(ended||rev!=generation)return;
                    try{
                        NativeLayoutRenderer.Result rendered=NativeLayoutRenderer.render(host,ready);
                        canvas.show(parsed,rendered,w,h,night);
                        doc=parsed;
                        select(doc.find(currentId)==null?doc.root.key:currentId);
                        if(rendered.warnings.isEmpty()) info("轻触选中 · 双击编辑 · 拖动右下角调尺寸 · 双指缩放");
                        else info("预览提示 "+rendered.warnings.size()+" 项   "+TextUtils.join("\n",rendered.warnings));
                    } catch(RuntimeException e){failure(e);}
                });
            }catch(Exception e){main.post(()->{if(!ended&&generation==rev)failure(e);});}
        });
    }
    private void failure(Exception e) {
        notice.setTextColor(p.danger);
        warnings = host.getString(R.string.host_layout_failure, message(e));
        notice.setText(warnings);
    }
    @Override public void info(String msg){
        warnings=msg;notice.setTextColor(p.textSecondary);notice.setText(msg);
    }
    @Override public void select(String id){
        if(doc==null||id==null||doc.find(id)==null)return;
        currentId=id;canvas.select(id);selected.setText(host.getString(R.string.host_joined_label, simple(doc.find(id).tag), id));
    }
    private boolean fresh(){
        if(doc!=null && source.equals(doc.source))return true;
        toast("请等待 XML 校验完成或先修正源码");return false;
    }
    @Override public void edit(String id,JSONObject attrs){
        if(busy||!fresh())return;
        try {changed(doc.edit(new JSONArray().put(obj("id",id,"attrs",attrs))),false);}
        catch(IllegalArgumentException e){toast(message(e));}
    }
    private void remember(ArrayDeque<String> history,String value){
        history.push(value);
        while(history.size()>Math.min(32,Math.max(2,1024*1024/Math.max(1,value.length()))))history.removeLast();
    }
    private long typed;
    private void changed(String value,boolean typing){
        if(source.equals(value))return;
        long now=SystemClock.uptimeMillis();
        if(!typing||now-typed>600||typed==0) remember(prev,source);
        next.clear();typed=typing?now:0;
        setSource(value,typing);
    }
    private void setSource(String value,boolean typing) {
        source=value;
        if(!typing) {
            int offset=code.getSelectionStart();
            editing=true;code.setText(value);code.setSelection(Math.max(0,Math.min(offset,value.length())));editing=false;
        }
        schedule(typing?280:0);
    }
    private void undo(boolean redo) {
        if(busy)return;
        ArrayDeque<String> from=redo?next:prev;
        if(from.isEmpty()){toast(redo?"没有可重做的修改":"没有可撤销的修改");return;}
        remember(redo?prev:next,source);typed=0;setSource(from.pop(),false);
    }
    private void layers(){
        if(!fresh())return;
        final NativeLayoutDocument tree=doc;
        String[] lines=new String[tree.nodes.size()];
        int row=0;
        for(int i=0;i<lines.length;i++){
            NativeLayoutDocument.Node n=tree.nodes.get(i);String indent="";
            for(NativeLayoutDocument.Node parent=n.parent;parent!=null&&indent.length()<16;parent=parent.parent)indent+="  ";
            if(n.key.equals(currentId))row=i;
            lines[i]=indent+simple(n.tag)+" · "+n.key;
        }
        dialog().setTitle("图层   "+lines.length).setSingleChoiceItems(lines,row,(d,k)->{
            select(tree.nodes.get(k).key);d.dismiss();
            if(mode==0)setMode(2);
        }).setNegativeButton("关闭",null).show();
    }
    private EditText input(LinearLayout box,String name,String preset) {
        TextView head=label(name,13,p.textSecondary);head.setPadding(dp(5),dp(10),0,dp(4));box.addView(head);
        EditText v=new EditText(getContext());v.setTextSize(15);v.setSingleLine();v.setText(preset);v.setTextColor(p.textPrimary);
        v.setHintTextColor(p.textDisabled);v.setBackground(shape(p.surfaceSecondary,10));v.setPadding(dp(10),0,dp(10),0);
        v.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.addView(v,MATCH_PARENT,dp(44));return v;
    }
    @Override public void inspect(){
        if(!fresh()||busy)return;
        NativeLayoutDocument.Node n=doc.find(currentId);if(n==null)return;
        ScrollView scroll=new ScrollView(getContext());LinearLayout form=box(true);
        form.setPadding(dp(17),dp(6),dp(17),dp(16));scroll.addView(form);
        form.addView(label("保留原有资源引用，清空表示移除此属性。",12,p.textSecondary));
        LinkedHashSet<String> keys=new LinkedHashSet<>();
        if(n.tag.contains("Text")||n.tag.contains("Button")||n.tag.contains("Switch")||n.tag.contains("CheckBox")){
            Collections.addAll(keys,"android:text","android:textColor","android:textSize","android:gravity","android:maxLines");
            if(n.tag.contains("Edit")) keys.add("android:hint");
        }
        if(n.tag.contains("Image"))Collections.addAll(keys,"android:src","android:scaleType");
        Collections.addAll(keys,"android:layout_width","android:layout_height","android:background");
        if(n.tag.endsWith("CardView")) Collections.addAll(keys,"app:cardBackgroundColor","app:cardCornerRadius");
        if(n.tag.endsWith("MaterialButton"))Collections.addAll(keys,"app:backgroundTint","app:cornerRadius");
        if(n.tag.endsWith("LinearLayout"))keys.add("android:orientation");
        if(n.parent!=null && n.parent.tag.endsWith("LinearLayout")) keys.add("android:layout_weight");
        if(n.parent!=null && n.parent.tag.endsWith("ConstraintLayout"))
            Collections.addAll(keys,"app:layout_constraintHorizontal_bias","app:layout_constraintVertical_bias");
        Collections.addAll(keys,"android:padding","android:layout_margin","android:layout_marginStart","android:layout_marginTop",
                "android:layout_marginEnd","android:layout_marginBottom","android:visibility","android:alpha");
        if(n.tag.endsWith("RecyclerView"))keys.add("tools:listitem");
        for(String k:n.attrs.keySet())if(k.startsWith("app:layout_constraint")||k.startsWith("android:padding"))keys.add(k);
        Map<String,EditText> fields=new LinkedHashMap<>();
        for(String key:keys){
            String old=n.attrs.get(key);
            EditText v=input(form,key,old==null?"":old);v.setHint("未设置");
            if(old!=null&&(old.startsWith("@{")||old.startsWith("@={")))v.setEnabled(false);
            fields.put(key,v);
        }
        AlertDialog d=dialog().setTitle(simple(n.tag)+"  ·  "+n.key).setView(scroll)
                .setNegativeButton("取消",null).setPositiveButton("应用",null).show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            try {
                JSONObject attrs=new JSONObject();
                for(Map.Entry<String,EditText> entry:fields.entrySet()){
                    String k=entry.getKey(), old=n.attrs.get(k), value=entry.getValue().getText().toString();
                    if(!value.equals(old==null?"":old)) attrs.put(k,value.isEmpty()?JSONObject.NULL:value);
                }
                if(attrs.length()>0)changed(doc.edit(new JSONArray().put(obj("id",n.key,"attrs",attrs))),false);
                d.dismiss();
            } catch(Exception e){toast(message(e));}
        });
    }
    private void history(){
        dialog().setTitle("文件历史").setItems(new String[]{"查看修改差异","重新读取磁盘文件","回退到上次保存前"},(d,k)->{
            if(busy)return;
            if(k==0){review(false);return;}
            if(k==2){
                if(!source.equals(baseline)){toast("请先保存或放弃当前修改");return;}
                dialog().setTitle("回退已保存版本？").setMessage("仅恢复当前 XML。若磁盘版本已改变，将停止回退。")
                     .setPositiveButton("回退",(a,b)->commit(true,false)).setNegativeButton("取消",null).show();return;
            }
            dialog().setTitle("重新读取？").setMessage("当前未保存的修改将被磁盘文件替换。")
                .setPositiveButton("重新读取",(a,b)->{
                    try {adopt(NativeLayoutFiles.read(file));}
                    catch(Exception e){toast(message(e));}
                }).setNegativeButton("取消",null).show();
        }).show();
    }
    private void review(boolean close){
        if(busy)return;
        if(source.equals(baseline)){toast("没有待保存的修改");return;}
        try {NativeLayoutDocument.parse(source);}
        catch(IllegalArgumentException e){failure(e);toast(message(e));return;}
        TextView diff=label(NativeLayoutDocument.diff(baseline,source),13,p.textPrimary);
        diff.setTypeface(Typeface.MONOSPACE);diff.setTextIsSelectable(true);diff.setPadding(dp(20),dp(10),dp(20),dp(16));
        ScrollView body=new ScrollView(getContext());body.addView(diff);
        dialog().setTitle("确认修改 · "+file.getName()).setView(body)
                .setPositiveButton("保存 XML",(a,b)->commit(false,close)).setNegativeButton("继续编辑",null).show();
    }
    private void adopt(String version) {
        baseline=version;typed=0;prev.clear();next.clear();
        saved.update(version);setSource(version,false);
    }
    private void commit(boolean rollback,boolean close){
        if(busy)return;
        String expected=NativeLayoutFiles.sha(baseline),edited=source;
        busy=true;code.setEnabled(false);save.setEnabled(false);
        io.execute(()->{
            try{
                String value=rollback?NativeLayoutFiles.rollback(host,file,expected):NativeLayoutFiles.apply(host,file,expected,edited);
                main.post(()->{
                    if(ended)return;
                    busy=false;code.setEnabled(true);adopt(value);toast(rollback?"已回退":"已保存布局");
                    if(close)dismiss();
                });
            }catch(Exception e){
                main.post(()->{if(!ended){busy=false;save.setEnabled(true);code.setEnabled(true);failure(e);toast(message(e));}});
            }
        });
    }
    private void confirmBuild(){
        if(busy)return;
        if(!source.equals(baseline)){toast("请先保存 XML，再编译");review(false);return;}
        if(job!=null && artifact==null){ toast("工程正在编译"); return; }
        try {
            File project=NativeLayoutBuild.projectRoot(file);
            boolean gradle=com.jdkshen.aijspro.autojs.build.NativeApkCompiler.detect(project)
                    ==com.jdkshen.aijspro.autojs.build.NativeApkCompiler.Route.GRADLE;
            String warning=gradle?"\n\nGradle 默认执行 assembleDebug。请确认构建任务包含当前模块和资源变体。":"";
            dialog().setTitle("编译 Android 工程？").setMessage(project.getPath()+warning+"\n\n编译会运行工程的构建脚本。请确认信任工程来源。生成后需手动确认系统安装。")
                .setPositiveButton("开始编译",(a,b)->{
                    try {
                        artifact=null;job=null;
                        JSONObject data=NativeLayoutBuild.start(host,file,NativeLayoutFiles.sha(baseline),null);
                        job=data.optString("jobId");poll();
                    }catch(Exception e){runStatus.setText(message(e));}
                }).setNegativeButton("取消",null).show();
        }catch(Exception e){runStatus.setText(message(e));}
    }
    private void poll(){
        if(ended || job==null)return;
        try {
            JSONObject item=NativeLayoutBuild.status(host,job);
            String state=item.optString("status");
            boolean ok=state.equals("succeeded"),error=state.equals("failed");
            String status = host.getString(ok ? R.string.host_layout_compile_ok :
                    error ? R.string.host_layout_compile_error : R.string.host_layout_compiling);
            runStatus.setText(host.getString(R.string.host_build_details, status, item.optString("route"),
                    item.optString("project"), item.optString("log"), item.optString(ok ? "apkPath" : "error")));
            if(ok)artifact=item;
            else if(error)job=null;
            else main.postDelayed(this::poll,900);
        } catch(Exception e){runStatus.setText(message(e));job=null;}
    }
    private boolean artifactReady(){
        if(artifact==null){toast("请先完成编译");return false;}
        if(!source.equals(baseline)||!NativeLayoutFiles.sha(source).equals(artifact.optString("sha256"))){
            toast("布局已改变，请保存并重新编译");return false;
        }
        return true;
    }
    private void install(){
        if(!artifactReady())return;
        final JSONObject built=artifact;
        io.execute(()->{
            try{
                File apk=new File(built.getString("apkPath"));
                if(!built.getString("apkSha256").equals(NativeLayoutBuild.hashFile(apk)))throw new IllegalArgumentException("安装包已变化");
                NativeLayoutFiles.requireVersion(NativeLayoutFiles.read(file),built.getString("sha256"));
                Intent open=new Intent(Intent.ACTION_VIEW).setDataAndType(AppFileProvider.getUriForFile(host,apk),
                        "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                main.post(()->{if(!ended && artifact==built && artifactReady())try {host.startActivity(open);}catch(Exception e){toast(message(e));}});
            }catch(Exception e){problem(e);}
        });
    }
    private void problem(Exception e){main.post(()->{if(!ended){runStatus.setText(message(e));toast(message(e));}});}
    private void launch(){
        if(!artifactReady())return;
        final JSONObject built=artifact;
        runStatus.setText("正在核对安装版本和虚拟屏…");
        io.execute(()->{
            try {
                NativeLayoutFiles.requireVersion(NativeLayoutFiles.read(file),built.getString("sha256"));
                String result=NativeLayoutBuild.launch(host,built);
                main.post(()->{if(!ended)runStatus.setText(result);});
            }catch(Exception e){problem(e);}
        });
    }
    private void showFrame(){
        if(!artifactReady())return;
        io.execute(()->{
            try {
                com.google.gson.JsonObject result=VdHost.INSTANCE.statusBinder();
                if(!result.has("ok") || !result.get("ok").getAsBoolean())throw new IllegalArgumentException(result.toString());
                com.google.gson.JsonObject args=new com.google.gson.JsonObject();
                args.addProperty("op","pip");args.addProperty("on",true);
                if(ended)return;
                com.google.gson.JsonObject preview=com.jdkshen.aijspro.mcp.McpVdTool.INSTANCE.call(args);
                if(!preview.get("ok").getAsBoolean())throw new IllegalStateException(preview.toString());
            }catch(Exception e){problem(e);}
        });
    }
    @Override public void onBackPressed(){
        if(busy)return;
        if(source.equals(baseline)){dismiss();return;}
        dialog().setTitle("保留工作室的修改？").setMessage("退出不保存时，之前在编程器中的内容会保留。")
                .setPositiveButton("查看差异",(a,b)->review(true)).setNegativeButton("继续编辑",null)
                .setNeutralButton("退出不保存",(a,b)->dismiss()).show();
    }
    @Override protected void onStop(){
        super.onStop();
        if(!isShowing()) release();
    }
    private void release(){ended=true;rev++;main.removeCallbacksAndMessages(null);io.shutdownNow();}
    @Override public void dismiss(){release();super.dismiss();}
}
