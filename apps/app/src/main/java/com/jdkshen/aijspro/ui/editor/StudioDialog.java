package com.jdkshen.aijspro.ui.editor;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.jdkshen.aijspro.Pref;
import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.ui.filechooser.FileChooserDialogBuilder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Local design surface. Preview uses only TextViews and the two v1 actions. */
final class StudioDialog extends Dialog {
    interface Exported { void open(File file); }
    private enum Page { DESIGN, TRY, JSON, SAVE }
    private static final String[] FORMATS = {"rhino", "quickjs", "node", "json"};
    private static final String[] TITLES = {"Rhino", "QuickJS", "Node.js", "JSON"};
    private final Activity host;
    private final AppThemePalette colors;
    private final Exported exported;
    private final SharedPreferences drafts;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable saveDraft = this::persist;
    private final Map<String, TextView> widgets = new HashMap<>();
    private final ArrayList<EditText> fields = new ArrayList<>();
    private File input;
    private StudioProject project;
    private StudioProject.Match match;
    private String source, baseline;
    private StudioLink link;
    private boolean connecting;
    private boolean runtimeDraft;
    private String draftKey, origin, restoredMessage;
    private StudioSession session;
    private StudioWorkspace workspace;
    private String inferred;
    private int codeMode;
    private TextView generatedCode;
    private StudioLegacy legacy;
    private String customizedSource;
    private boolean runAfterSave;
    private boolean exportComponent;
    private String originalFormat;
    private final StudioCanvas.Position position = new StudioCanvas.Position();
    private StudioCanvas viewport;
    private AlertDialog proposal;
    private Page page = Page.DESIGN;
    private LinearLayout root, body;
    private ScrollView scroll;
    private View undo, save;
    private TextView hint;
    private EditText json;
    private String engine, baseName = "panel";
    private File directory;
    private int generation;
    private boolean writing, dirty, fieldError;
    private View edited;

    StudioDialog(Activity host, AppThemePalette colors, File input, String source, Exported exported) {
        super(host, colors.isDark ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        this.host = host;
        this.colors = colors;
        this.input = input;
        this.source = source;
        this.engine = StudioSession.inferEngine(input.getName(), source);
        inferred = engine;
        this.exported = exported;
        drafts = host.getSharedPreferences("studio_v1", Context.MODE_PRIVATE);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Window window = getWindow();
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        window.setStatusBarColor(colors.windowBackground);
        window.setNavigationBarColor(colors.windowBackground);
        androidx.core.view.WindowInsetsControllerCompat bars =
                new androidx.core.view.WindowInsetsControllerCompat(window, window.getDecorView());
        bars.setAppearanceLightStatusBars(!colors.isDark);
        bars.setAppearanceLightNavigationBars(!colors.isDark);
        root = column();
        root.setBackgroundColor(colors.windowBackground);
        root.setPadding(dp(12), dp(6), dp(12), 0);
        setContentView(root);
        root.addView(label("正在读取源稿…", 15, colors.textSecondary));
        discover();
    }

    private void discover() {
        ProCodeEditorActivity editor = (ProCodeEditorActivity)host;
        if (!input.getName().matches("(?i)(.*\\.(?:js|jsx|mjs|cjs|qjs|auto|ts|tsx)|project\\.json|package\\.json)")
                || source.trim().isEmpty() || editor.studioRoot(input)==null) {
            load();
            return;
        }
        File bound = editor.studioRoot(input);
        Map<File,String> buffers = editor.studioBuffers();
        worker.execute(() -> {
            try {
                StudioProject result = StudioProject.discover(input,source,bound,buffers);
                main.post(() -> {
                    if (!alive()) return;
                    project = result;
                    if (result.layouts.isEmpty()) {
                        if (result.fileCount>1 || !result.warnings.isEmpty() || input.getName().endsWith(".json")
                                || source.matches("(?s).*\\b(?:require|import|layout|inflate|setContentView|rawWindow)\\b.*"))
                            missingLayout("已读取 " + result.fileCount + " 个文件。" + warningText());
                        else load();
                    } else if (result.layouts.size()==1) selectLayout(result.layouts.get(0));
                    else pickLayout();
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (alive()) missingLayout(error.getMessage());
                });
            }
        });
    }

    private String warningText() {
        StringBuilder text = new StringBuilder();
        if (project!=null) {
            int count = Math.min(5,project.warnings.size());
            for (int i=0; i<count; i++) text.append('\n').append(project.warnings.get(i));
            if (count<project.warnings.size()) text.append("\n还有 ").append(project.warnings.size()-count).append(" 条提示");
        }
        return text.toString();
    }

    private void missingLayout(String detail) {
        proposal=alert().setTitle("未找到可编辑的静态界面")
                .setMessage(detail + "\n\n扫描不会运行脚本。动态拼接的路径或运行时创建的界面无法直接还原。可以打开定义布局的模块再试。")
                .setNegativeButton("返回编程器",(d,i) -> dismiss())
                .setNeutralButton("读取运行窗口",(d,i) -> chooseWindow(true))
                .setPositiveButton("新建设计稿",(d,i) -> { if (alive()) load(); })
                .setOnCancelListener(d -> dismiss()).show();
    }

    private void pickLayout() {
        List<StudioProject.Match> all=project.layouts;
        String[] options=new String[all.size()];
        for (int i=0; i<all.size(); i++) {
            StudioProject.Match item=all.get(i);
            options[i]=item.title+"\n"+item.path+"  ·  "+item.location;
        }
        proposal=alert().setTitle("选择界面 · "+all.size()+" 处")
                .setItems(options,(d,i) -> selectLayout(all.get(i)))
                .setNegativeButton("返回编程器",(d,i) -> dismiss())
                .setOnCancelListener(d -> dismiss()).show();
    }

    private void selectLayout(StudioProject.Match item) {
        if (!alive()) return;
        match=item;
        input=item.file;
        source=item.text;
        inferred=engine=item.engine;
        load();
    }

    private void sourceBar() {
        LinearLayout bar=row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView label=chip(originLabel()+"  ﹀",false,v -> showOrigin());
        label.setSingleLine();
        label.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        label.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        label.setTextSize(13);
        label.setContentDescription(match==null?input.getName():"项目界面 "+match.path+" 第 "+match.line+" 行");
        bar.addView(label,flex());
        bar.addView(chip("另存",false,v -> go(Page.SAVE)));
        TextView apply=chip("带回代码",false,v -> reviewPatch(false));
        apply.setTextSize(14);
        bar.addView(apply);
        bar.setBackground(box(colors.accentMuted,13,0));
        root.addView(bar,spaced(4));
    }

    private String originLabel() { return match==null?input.getName():match.path+"  ·  L"+match.line; }

    private void showOrigin() {
        String detail=match==null ? input.getPath() : "入口  "+StudioProject.relative(project.root,project.entry)
                +"\n界面  "+match.path+"\n"+match.location+"\n\n"
                +(legacy==null?"来自工作室源稿":legacy.summary())
                +"\n已读 "+project.fileCount+" 个文件，找到 "+project.layouts.size()+" 处界面。"+warningText();
        AlertDialog.Builder info=alert().setTitle(match==null?"当前源稿":match.title)
                .setMessage(detail+"\n\n保存原文件前自动备份，可回退该文件上一次保存。")
                .setNeutralButton("回退版本",(d,j) -> alert().setTitle("恢复上一次保存前的文件？")
                        .setMessage(input.getName()+"\n将替换整个文件，当前设计修改会丢弃。若编程器中另有未保存修改，将取消回退。")
                        .setNegativeButton("取消",null).setPositiveButton("回退",(a,b) -> stage(null,true)).show())
                .setNegativeButton("关闭",null);
        if (match!=null && project.layouts.size()>1) info.setPositiveButton("切换界面",(dialog,i) -> {
            if (writing) return;
            Runnable switchLayout=() -> {
                dismiss();
                main.post(() -> {
                    if (!host.isFinishing() && !host.isDestroyed()) ((ProCodeEditorActivity)host).showStudio();
                });
            };
            if (fieldError) discard(switchLayout); else switchLayout.run();
        });
        info.show();
    }

    private void stage(String code,boolean saveNow) {
        if (writing || !alive()) return;
        writing=true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        ((ProCodeEditorActivity)host).stageStudioEdit(input,baseline,code,saveNow,ok -> {
            writing=false;
            if (!alive()) return;
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
            if (!ok) return;
            if (saveNow) {
                dirty=false;
                main.removeCallbacks(saveDraft);
                if (draftKey!=null) drafts.edit().remove(draftKey).apply();
                unlink(code!=null);
                toast((code==null?"已回退 ":"已保存 ")+input.getName());
            }
            dismiss();
        });
    }

    private void reviewPatch(boolean saveNow) {
        if (fieldError) { toast("请先修正标出的属性"); return; }
        if (writing || baseline==null) return;
        hideKeyboard();
        final int token=generation;
        final JSONObject snapshot=document();
        worker.execute(() -> {
            try {
                boolean jsonFile=input.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".ui.json");
                String code=jsonFile ? (baseline.startsWith("\uFEFF")?"\uFEFF":"")+StudioFiles.format(snapshot)
                        : hasBusiness()?originalCopy(snapshot):StudioGeneratedCopy.rewrite(host.getApplicationContext(),baseline,snapshot,inferred);
                String changes=StudioProject.changes(baseline,code);
                main.post(() -> {
                    if (!alive() || token!=generation || document()!=snapshot) return;
                    if (code.equals(baseline)) { toast("没有源码改动"); return; }
                    proposal=alert().setTitle("检查界面改动")
                            .setMessage(originLabel()+"\n\n"+changes+(saveNow?
                                    "\n\n保存整个文件，包含编程器中的修改。自动备份原文件，不重启脚本。":
                                    "\n\n仅更新编程器中的这个文件，可撤销。点保存后才写入磁盘。"))
                            .setNegativeButton("继续设计",null)
                            .setPositiveButton(saveNow?"保存原文件":"带回编程器",(d,i) -> {
                                if (alive() && token==generation && document()==snapshot) stage(code,saveNow);
                            }).show();
                });
            } catch (Exception e) {
                main.post(() -> { if (alive() && token==generation) alert().setTitle("无法安全修改原布局")
                        .setMessage(e.getMessage()+"\n原文件未改动，可另存设计稿。")
                        .setPositiveButton("另存设计稿",(d,i) -> { engine="json";go(Page.SAVE); })
                        .setNegativeButton("继续设计",null).show(); });
            }
        });
    }

    private void load() {
        worker.execute(() -> {
            String data = null, key = null, message = null, customized = null;
            JSONObject initial = null;
            StudioLegacy parsed = null;
            try {
                data = StudioFiles.sourceData(input.getName(), source);
                if (data != null) {
                    initial = StudioDocument.parseAny(data);
                    if (!input.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".ui.json")
                            && ((match!=null && match.module) || StudioGeneratedCopy.customized(host.getApplicationContext(),source,initial,inferred)))
                        customized=source;
                }
                else if ((parsed = match==null ? StudioLegacy.parse(source) : match.legacy) != null) {
                    initial = StudioLegacyTree.supports(parsed) ? parsed.canvas(parsed.document()) : parsed.document();
                    data = initial.toString();
                } else if (source.contains("ui.layout") || source.contains("ui.inflate") || source.contains("layoutXml")) {
                    message = "没有可编辑的静态布局，已使用模板。\n动态布局与外部资源请在编程器修改，原文件保持不变。";
                }
                key = StudioFiles.key(input, parsed == null && customized == null ? data : source);
                if (match!=null && project.layouts.stream().anyMatch(item -> item!=match && item.file.equals(input)))
                    key=match.id;
                String previous = drafts.getString(key, null);
                if (previous != null) {
                    initial = StudioDocument.parseAny(previous);
                    message = "已恢复草稿";
                }
            } catch (IllegalArgumentException e) {
                message = "无法加载源稿，已保留原文件。\n" + e.getMessage();
                if (initial == null) {
                    data = null;
                    key = StudioFiles.key(input, "");
                }
            }
            File dir = new File(Pref.getScriptDirPath());
            if (initial == null) initial = StudioV2.sample();
            JSONObject v2 = initial.optInt("version")==2 ? initial : null;
            StudioSession ready = new StudioSession(v2==null ? initial :
                    parsed == null ? StudioDocument.sample() : parsed.document());
            String recovered = message, original = data, storage = key, userScript = customized;
            StudioLegacy imported = parsed;
            main.post(() -> {
                if (!alive()) return;
                session = ready;
                legacy = imported;
                customizedSource = userScript;
                if (hasBusiness()) {
                    String name = input.getName();
                    String lower = name.toLowerCase(java.util.Locale.ROOT);
                    originalFormat = lower.endsWith(".cjs") ? "cjs" : lower.endsWith(".mjs") ? "mjs" : lower.endsWith(".qjs") ? "qjs"
                            : lower.endsWith("." + engine + ".js") ? engine : "original";
                    baseName = name.replaceFirst("(?i)(\\.(node|quickjs|rhino))?\\.[mc]?js$", "") + "-副本";
                    engine = "original";
                    codeMode=4;
                }
                draftKey = storage;
                origin = original;
                baseline = !runtimeDraft && original!=null && ((ProCodeEditorActivity)host).studioRoot(input)!=null
                        && (match!=null || input.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".ui.json"))
                        ? source : null;
                source = null;
                File parent=input.getParentFile();
                directory = hasBusiness() && parent!=null && parent.isDirectory() && parent.canWrite()
                        && !input.getAbsolutePath().startsWith(host.getApplicationInfo().dataDir+"/") ? parent : dir;
                if (v2!=null) openWorkspace(v2);
                if (recovered != null && recovered.contains("\n")) {
                    alert().setTitle("使用内置模板").setMessage(recovered).setPositiveButton("知道了", null).show();
                } else restoredMessage = recovered;
                render(false);
            });
        });
    }

    private boolean alive() {
        return isShowing() && !host.isFinishing() && !host.isDestroyed();
    }

    private JSONObject document() {
        return workspace==null ? session.document() : workspace.design.doc;
    }

    private void openWorkspace(JSONObject doc) {
        if (workspace!=null) workspace.replace(doc);
        else workspace=new StudioWorkspace(host,colors,new StudioWorkspace.Host() {
            public void refresh(boolean modified) {
                if (modified) changed();
                else syncLive(null);
                render(false);
            }
            public void drag(StudioDesign.Drag drag) { syncLive(drag); }
            public String liveState(StudioDesign.Layer l) {
                if (link==null || l.parent==null) return "";
                return link.bound(l)?"联动 · ":"未匹配 · ";
            }
            public void more() { workspaceMenu(); }
            public void exitRun() { go(Page.DESIGN); }
            public void runEngine() { runGenerated(); }
        },doc);
    }

    private void applyDocument(JSONObject doc) {
        if (doc.optInt("version")==2) openWorkspace(doc);
        else if (workspace!=null) openWorkspace(legacy==null ? StudioV2.upgrade(doc) : legacy.canvas(doc));
        else session.replace(doc);
        page=Page.DESIGN;
        changed();
        render(false);
    }

    private void syncLive(StudioDesign.Drag drag) {
        if (link!=null && workspace!=null) link.update(workspace.design,drag);
    }

    private void unlink(boolean keep) {
        StudioLink active=link;
        link=null;
        if (active!=null) active.close(keep,why -> {
            if (!host.isDestroyed()) toast("窗口联动已结束，未能确认最后状态  "+why);
        });
    }

    private void liveMenu() {
        if (link==null) { chooseWindow(false); return; }
        alert().setTitle("运行窗口联动中")
                .setMessage("拖动和缩放会同步预览。断开仅影响运行窗口，设计稿仍可继续修改和保存。")
                .setNegativeButton("取消",null)
                .setNeutralButton("恢复原状",(d,i) -> { unlink(false);render(false); })
                .setPositiveButton("保留位置",(d,i) -> { unlink(true);render(false); }).show();
    }

    private void chooseWindow(boolean importOnly) {
        if (writing || connecting) return;
        connecting=true;
        worker.execute(() -> {
            try {
                JSONObject reply=StudioLiveChannel.targets(host.getApplicationContext());
                JSONArray list=reply.getJSONArray("targets");
                String[] choices=new String[list.length()];
                for (int i=0;i<choices.length;i++) {
                    JSONObject target=list.getJSONObject(i);
                    choices[i]=target.getString("engine")+"    ·    "+target.getString("title")+"\n"
                            +target.getString("targetId").split("-")[0];
                }
                main.post(() -> {
                    connecting=false;
                    if (!alive()) return;
                    if (choices.length==0) {
                        JSONArray warnings=reply.optJSONArray("warnings");
                        String message=StudioLiveChannel.DiscoveryReason.reason(reply.optString("discoveryStatus"))
                                +"。\n悬浮窗或托管窗口可与工作室同时查看。"
                                +(warnings!=null&&warnings.length()>0?"\n"+warnings.optString(0):"");
                        alert().setTitle("暂无运行窗口").setMessage(message)
                                .setPositiveButton("重新获取",(d,i) -> chooseWindow(importOnly))
                                .setNegativeButton("返回",(d,i) -> { if (importOnly) dismiss(); })
                                .setOnCancelListener(d -> { if (importOnly) dismiss(); }).show();
                        return;
                    }
                    alert().setTitle(importOnly?"读取运行窗口":"选择联动窗口")
                            .setItems(choices,(d,i) -> readWindow(list.optJSONObject(i),importOnly))
                            .setNegativeButton("取消",(d,i) -> { if (importOnly) dismiss(); })
                            .setOnCancelListener(d -> { if (importOnly) dismiss(); }).show();
                });
            } catch (Exception e) { windowError(e,importOnly); }
        });
    }

    private void windowError(Exception error,boolean importOnly) {
        main.post(() -> {
            connecting=false;
            if (!alive()) return;
            toast("无法连接运行窗口  "+error.getMessage());
            if (importOnly) dismiss();
        });
    }

    private void readWindow(JSONObject target,boolean importOnly) {
        if (connecting || !alive()) return;
        connecting=true;
        int current=generation;
        String targetId=target.optString("targetId");
        JSONObject command=importOnly?StudioDesign.obj("action","runtime_import","targetId",targetId)
                :StudioDesign.obj("action","runtime_match","targetId",targetId,
                        "pageId",workspace.design.selected.page.id,"document",document());
        worker.execute(() -> {
            try {
                JSONObject query=StudioLiveChannel.command(StudioDesign.obj("action","query","targetId",targetId));
                JSONObject mapping=StudioLive.analyze(command,query);
                main.post(() -> {
                    connecting=false;
                    if (!alive() || current!=generation) return;
                    if (importOnly) {
                        importWindow(mapping);
                        return;
                    }
                    JSONArray hits=mapping.optJSONArray("matches");
                    int count=mapping.optJSONArray("indices").length();
                    StringBuilder text=new StringBuilder(target.optString("title")).append("\n")
                            .append("可联动 ").append(count).append(" 个控件，未匹配 ").append(mapping.optInt("unmatchedCount")).append(" 个。");
                    for (int i=0,n=0;i<hits.length() && n<8;i++) {
                        JSONObject hit=hits.optJSONObject(i);
                        if (!hit.optBoolean("editable")) continue;
                        text.append("\n#").append(hit.optString("id")).append("  ·  ")
                                .append("id".equals(hit.optString("by"))?"ID":"唯一同类文字");
                        n++;
                    }
                    text.append("\n\n联动后拖动和缩放会同步到此窗口。直接退出恢复原状，保存原文件后保留位置。仅预览几何变化，不触发业务回调。");
                    AlertDialog.Builder dialog=alert().setTitle("核对运行控件").setMessage(text)
                            .setNegativeButton("取消",null)
                            .setNeutralButton("独立底稿",(d,i) -> {
                                if (dirty) persist();
                                try { importWindow(StudioRuntimeMatch.draft(query,(float)query.optDouble("density"),"live",targetId)); }
                                catch (Exception error) { toast(error.getMessage()); }
                            });
                    if (count>0) dialog.setPositiveButton("开始联动",(d,i) -> beginLink(mapping));
                    dialog.show();
                });
            } catch (Exception error) { windowError(error,importOnly); }
        });
    }

    private void importWindow(JSONObject mapping) {
        alert().setTitle("导入独立底稿？").setMessage("提取 "+mapping.optInt("nodeCount")+" 个可见控件。按位置平铺，不还原事件、样式、自绘内容或输入值。仅能另存，不覆盖原项目。")
                .setNegativeButton("取消",(d,i) -> { if (session==null) dismiss(); })
                .setOnCancelListener(d -> { if (session==null) dismiss(); })
                .setPositiveButton("导入",(d,i) -> {
                    unlink(false);
                    main.removeCallbacks(saveDraft);
                    if (workspace!=null) workspace.release();
                    workspace=null;
                    match=null;
                    project=null;
                    runtimeDraft=true;
                    dirty=false;
                    input=new File(Pref.getScriptDirPath(),"运行布局-"+System.currentTimeMillis()+".ui.json");
                    baseName="运行布局";
                    codeMode=0;
                    source=mapping.optJSONObject("document").toString();
                    engine="json";
                    load();
                }).show();
    }

    private void beginLink(JSONObject mapping) {
        if (!alive() || connecting || link!=null) return;
        connecting=true;
        int current=generation;
        StudioLink next=new StudioLink(worker,main,workspace.design,mapping,why -> {
            if (!alive()) return;
            unlink(false);
            toast("联动已断开  "+why);
            render(false);
        });
        worker.execute(() -> {
            try {
                next.begin();
                main.post(() -> {
                    connecting=false;
                    if (!alive() || current!=generation) {
                        if (!worker.isShutdown()) next.close(false,why -> {});
                        else new Thread(() -> {try { next.finish(false); } catch (Exception ignored) {} },"studio-release").start();
                        return;
                    }
                    link=next;
                    render(false);
                    toast("已联动，拖动控件查看运行效果");
                });
            } catch (Exception error) { windowError(error,false); }
        });
    }

    private void workspaceMenu() {
        String[] labels={"Stitch 导入","MCP 收件箱","新建空白稿","载入双页示例","列表与复用示例","重新载入当前源稿","回到原脚本编辑"};
        int count=legacy!=null ? 7 : origin!=null ? 6 : 5;
        choose("界面工作室",java.util.Arrays.copyOf(labels,count),i -> {
            switch(i) {
                case 0: importMenu(); break;
                case 1: inbox(); break;
                case 2: applyDocument(StudioDesign.obj("version",2,"pages",new JSONArray().put(
                        StudioDesign.obj("id","page1","name","首页","width",340,"height",560,
                                "background","#F5F7FB","children",new JSONArray())))); break;
                case 3: applyDocument(StudioV2.sample()); break;
                case 4: applyDocument(StudioPatternSample.create()); break;
                case 5: applyDocument(StudioDocument.parseAny(origin)); break;
                case 6:
                    alert().setTitle("退出自由设计？").setMessage("仅保留进入自由设计前的静态修改。要保留自由布局，请先另存。")
                            .setNegativeButton("取消",null).setPositiveButton("回到原脚本",(d,k) -> {
                                unlink(false);
                                workspace.release();
                                workspace=null;
                                engine="original";
                                changed();
                                render(false);
                            }).show();
                    break;
            }
        });
    }

    private boolean hasBusiness() { return legacy!=null || customizedSource!=null; }

    private String originalCopy(JSONObject revision) throws Exception {
        return legacy!=null ? legacy.rewrite(revision)
                : StudioGeneratedCopy.rewrite(host.getApplicationContext(),customizedSource,revision,inferred);
    }

    private void runGenerated() {
        if (match!=null && match.module && hasBusiness()) {
            choose("模块需要从项目入口运行",new String[]{"把修改带回模块代码","仅试运行生成的界面"}, index -> {
                if (index==0) reviewPatch(false); else runGeneratedOnly();
            });
        } else if (hasBusiness()) {
            choose("运行方式",new String[]{"另存并运行原业务 · "+inferred,"仅试运行生成的界面"}, index -> {
                if (index==1) runGeneratedOnly();
                else {
                    engine="original";
                    runAfterSave=true;
                    go(Page.SAVE);
                }
            });
        } else runGeneratedOnly();
    }

    private void runGeneratedOnly() {
        if (!(host instanceof ProCodeEditorActivity)) { toast("请从编程器进入工作室"); return; }
        int engines = FORMATS.length - 1; // JSON is export-only.
        String[] options = new String[engines * 2];
        for (int i=0; i<engines; i++) {
            options[i] = TITLES[i];
            options[i + engines] = "托管运行 · " + TITLES[i];
        }
        choose("运行生成的界面 · 不包含原业务脚本",options,i -> {
            int token=generation;
            JSONObject snapshot=document();
            boolean hosted=i>=engines;
            String format=FORMATS[i%engines];
            worker.execute(() -> {
                try {
                    File dir=new File(host.getCacheDir(),"studio-preview");
                    String generated=StudioExporter.generate(host.getApplicationContext(),snapshot,format);
                    File script=StudioFiles.writeNew(dir,"studio-"+java.util.UUID.randomUUID(),format,generated);
                    main.post(() -> {
                        if (!alive() || token!=generation || document()!=snapshot) { script.delete(); return; }
                        if (!((ProCodeEditorActivity)host).runStudioPreview(script,hosted)) script.delete();
                    });
                    File[] stale=dir.listFiles();
                    if (stale!=null) for (File old:stale) {
                        if (old.isFile() && old.getName().matches("studio-[a-f0-9-]{36}\\.(rhino|quickjs|node)\\.js")
                                && old.lastModified()<System.currentTimeMillis()-7L*24*3600*1000) old.delete();
                    }
                } catch (Exception e) {
                    main.post(() -> { if (alive() && token==generation) toast("未能生成试运行文件  "+e.getMessage()); });
                }
            });
        });
    }

    private void changed() {
        syncLive(null);
        dirty = true;
        main.removeCallbacks(saveDraft);
        main.postDelayed(saveDraft, 450);
        if (undo!=null) enable(undo,workspace!=null?workspace.design.canUndo():session.canUndo());
    }

    private void persist() {
        if (!dirty || draftKey == null || session == null) return;
        dirty = false;
        String value = document().toString();
        worker.execute(() -> {
            // A bounded recovery cache, separate from tabs, external providers and exported files.
            SharedPreferences.Editor update = drafts.edit();
            StringBuilder recent = new StringBuilder(draftKey);
            int count = 1;
            for (String key : drafts.getString("recent", "").split(",")) {
                if (key.isEmpty() || key.equals(draftKey)) continue;
                if (++count > 12) update.remove(key);
                else recent.append(',').append(key);
            }
            update.putString("recent", recent.toString()).putString(draftKey, value).apply();
        });
    }

    @Override public void dismiss() {
        unlink(false);
        if (workspace!=null) workspace.release();
        if (proposal != null) proposal.dismiss();
        if (!worker.isShutdown()) {
            main.removeCallbacks(saveDraft);
            persist();
            worker.shutdown();
        }
        super.dismiss();
    }

    @Override public void onBackPressed() { back(); }

    private void back() {
        if (writing) return;
        if (page != Page.DESIGN) go(Page.DESIGN);
        else if (fieldError) discard(this::dismiss);
        else dismiss();
    }

    private void discard(Runnable next) {
        alert().setTitle("放弃未应用的内容？").setMessage("上次有效的设计会保留。")
                .setNegativeButton("继续编辑", null).setPositiveButton("放弃", (d,i) -> next.run()).show();
    }

    private void go(Page target) {
        if (page == target || writing) return;
        Runnable next = () -> {
            if (target!=Page.SAVE) runAfterSave=false;
            page = target;
            render(false);
        };
        if (page == Page.JSON && jsonChanged()) {
            discard(next);
        } else if (fieldError) {
            discard(next);
        } else next.run();
    }

    private void render(boolean keepPosition) {
        int position = keepPosition && scroll != null ? scroll.getScrollY() : 0;
        int version = ++generation;
        hideKeyboard();
        fieldError = false;
        edited = null;
        widgets.clear();
        viewport = null;
        fields.clear();
        root.removeAllViews();
        generatedCode=null;
        json=null;
        boolean advanced=workspace!=null;
        LinearLayout header = row();
        header.addView(icon(R.drawable.ic_arrow_back_black_48dp, "返回", v -> back()));
        TextView title = label(page == Page.SAVE ? "另存副本" : "界面工作室", 18, colors.textPrimary);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(title, flex());
        undo = icon(R.drawable.ic_pro_editor_undo, "撤销", v -> {
            if (advanced) { workspace.undo(false); return; }
            if (!fieldError) {
                session.undo();
                changed();
            }
            render(true);
        });
        if (page == Page.DESIGN) header.addView(undo);
        enable(undo, advanced?workspace.design.canUndo():session.canUndo());
        if (advanced && page==Page.DESIGN) {
            View redo=icon(R.drawable.ic_pro_editor_redo,"重做",v -> workspace.undo(true));
            enable(redo,workspace.design.canRedo());
            header.addView(redo);
        }
        save = chip(page == Page.JSON ? codeMode==0?"应用":"复制" : page == Page.SAVE ? (runAfterSave ? "保存并运行" : "保存") : page==Page.DESIGN && baseline!=null ? "保存":"另存",
                true, v -> {
                    if (page==Page.JSON && codeMode!=0 && generatedCode!=null) {
                        android.content.ClipboardManager cb=(android.content.ClipboardManager)host.getSystemService(Context.CLIPBOARD_SERVICE);
                        cb.setPrimaryClip(android.content.ClipData.newPlainText("界面脚本",(String)generatedCode.getTag()));
                        toast("已复制生成的脚本");
                    } else if (page == Page.JSON) applyJson();
                    else if (page==Page.DESIGN && baseline!=null) reviewPatch(true);
                    else go(Page.SAVE);
                });
        header.addView(save);
        root.addView(header);
        if (page==Page.DESIGN && baseline!=null) sourceBar();
        if (page != Page.SAVE) {
            LinearLayout tabs = row();
            tabs.setPadding(dp(4), dp(4), dp(4), dp(4));
            tabs.setBackground(box(colors.surfacePrimary, 17, colors.divider));
            String[] names = advanced?new String[]{"设计","运行","源码"}:new String[]{"设计","试用","源稿"};
            for (int i = 0; i < names.length; i++) {
                Page choice = Page.values()[i];
                TextView tab = chip(names[i], false, v -> go(choice));
                tab.setSelected(page == choice);
                if (page == choice) {
                    tab.setBackground(box(colors.accentMuted, 13, 0));
                    tab.setTypeface(Typeface.DEFAULT_BOLD);
                } else tab.setTextColor(colors.textSecondary);
                tabs.addView(tab, flex());
            }
            if (advanced && page==Page.DESIGN) {
                TextView live=chip(link==null?"联动":"联动中",link!=null,v -> liveMenu());
                live.setContentDescription(link==null?"联动运行窗口":"断开运行窗口联动");
                tabs.addView(live,flex());
            }
            root.addView(tabs, spaced(10));
        }
        hint = label("", 13, colors.textSecondary);
        hint.setPadding(dp(6),dp(10),dp(6),dp(8));
        if (advanced && (page==Page.DESIGN || page==Page.TRY)) {
            scroll=null;
            body=null;
            if (restoredMessage!=null) { toast(restoredMessage); restoredMessage=null; }
            workspace.render(root,page==Page.TRY);
            return;
        }
        root.addView(hint);
        scroll = new ScrollView(getContext());
        scroll.setClipToPadding(false);
        scroll.setPadding(0, 0, 0, dp(24));
        body = column();
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        switch (page) {
            case DESIGN:
            case TRY:
                canvas();
                if (page == Page.DESIGN) properties();
                else body.addView(chip("恢复初始状态", false, v -> render(false)), spaced(12));
                break;
            case JSON: sourceEditor(); break;
            case SAVE: exportPage(version); break;
        }
        if (position > 0) scroll.post(() -> { if (version == generation) scroll.scrollTo(0, position); });
    }

    private void canvas() {
        boolean design = page == Page.DESIGN;
        String message = design ? (restoredMessage != null ? restoredMessage :
                legacy != null ? "原脚本 · 静态预览  ⓘ" : "点选编辑 · 双指缩放")
                : "本地模拟 · 不运行脚本";
        hint.setText(host.getString(R.string.host_studio_total, message, session.children().length()));
        if (legacy != null) hint.setOnClickListener(v -> alert().setTitle("原脚本预览")
                .setMessage(legacy.summary()).setPositiveButton("知道了", null).show());
        restoredMessage = null;
        int pad = dp(session.document().optJSONObject("root").optInt("padding"));
        LinearLayout board = card();
        String background = session.document().optJSONObject("root").optString("background", "");
        if (!background.isEmpty()) board.setBackground(box(Color.parseColor(background), 14, 0));
        board.setPadding(pad, pad, pad, pad);
        for (int i = 0; i < session.children().length(); i++) {
            JSONObject item = session.children().optJSONObject(i);
            int index = i;
            String id = item.optString("id");
            boolean button = "button".equals(item.optString("type"));
            boolean selected = design && index == session.selected();
            JSONObject wire = StudioSession.action(session.document(), id);
            boolean primary = button && "setText".equals(wire.optString("type")) && !item.has("color");
            TextView widget = label(item.optString("text"), item.optInt("size", 16),
                    primary ? colors.fabForeground : colors.textPrimary);
            if (item.has("color")) widget.setTextColor(Color.parseColor(item.optString("color")));
            else if (!button && !background.isEmpty())
                widget.setTextColor(Color.parseColor(StudioExporter.foreground(background)));
            widget.setGravity(button ? Gravity.CENTER : Gravity.START | Gravity.CENTER_VERTICAL);
            widget.setMinHeight(dp(46));
            widget.setPadding(dp(10), dp(7), dp(10), dp(7));
            int fill = primary ? colors.fabBackground : button ? colors.surfaceSecondary : Color.TRANSPARENT;
            widget.setBackground(ripple(box(fill, 12, 0)));
            if (design) {
                LinearLayout inset = column();
                inset.setPadding(dp(3), dp(3), dp(3), dp(3));
                if (selected) inset.setBackground(box(background.isEmpty() ? colors.accentMuted : 0x188899aa, 15, colors.accent));
                inset.addView(widget);
                board.addView(inset, spaced(i > 0 ? 5 : 0));
            } else board.addView(widget, spaced(i > 0 ? 5 : 0));
            widgets.put(id, widget);
            if (design) widget.setOnClickListener(v -> {
                if (fieldError) { toast("请先修正文案或撤销"); return; }
                if (session.selected() != index) { session.select(index); render(true); }
                // Keep the selected control and its editor within reach on long canvases.
                int version = generation;
                body.post(() -> {
                    if (version != generation) return;
                    View detail = body.getChildAt(body.getChildCount() - 1);
                    if (detail.getTop() + dp(146) > scroll.getHeight()+scroll.getScrollY()) {
                        scroll.smoothScrollTo(0, Math.max(0, detail.getTop() - scroll.getHeight() + dp(210)));
                    }
                });
            });
            else if (button) widget.setOnClickListener(v -> {
                if ("close".equals(wire.optString("type"))) {
                    restoredMessage = "已结束试用";
                    go(Page.DESIGN);
                } else {
                    TextView target = widgets.get(wire.optString("target"));
                    target.setText(wire.optString("value"));
                    target.announceForAccessibility(target.getText());
                    scroll.smoothScrollTo(0, Math.max(0, target.getTop() - dp(12)));
                }
            });
        }
        if (!design) {
            body.addView(board);
            return;
        }
        LinearLayout actions = row();
        actions.addView(chip("Stitch 导入", false, v -> importMenu()), flex());
        actions.addView(chip("MCP 收件箱", false, v -> inbox()), flex());
        actions.addView(chip("背景", false, v -> colorMenu(true)));
        body.addView(actions);
        body.addView(chip("进入自由设计   ·   组件 / 多页面 / 图层",true,v -> {
            if (fieldError) { toast("请先修正文案");return; }
            Runnable upgrade=() -> applyDocument(legacy==null ? StudioV2.upgrade(session.document()) : legacy.canvas(session.document()));
            if (legacy==null) upgrade.run();
            else alert().setTitle("使用静态布局创建自由稿").setMessage("可拖动、缩放和修改样式。另存时默认保留原事件和业务代码。预览中的动作为模拟，删除原控件、修改绑定或跨容器移动时会提示冲突。")
                    .setNegativeButton("取消",null).setPositiveButton("继续",(d,i) -> upgrade.run()).show();
        }),spaced(4));
        TextView percent = chip("100%", false, v -> viewport.fit(true));
        percent.setContentDescription("适合画布");
        viewport = plane(board, dp(300), percent, position);
        body.addView(viewport, new LinearLayout.LayoutParams(MATCH_PARENT, dp(276)));
        LinearLayout scale = row();
        scale.addView(chip("−", false, v -> viewport.zoom(.8f)));
        scale.addView(percent);
        scale.addView(chip("＋", false, v -> viewport.zoom(1.25f)));
        scale.addView(chip("适应", false, v -> viewport.fit(true)), flex());
        scale.addView(chip("复位", false, v -> viewport.fit(false)), flex());
        body.addView(scale);
    }

    private StudioCanvas plane(View board, int width, TextView percent, StudioCanvas.Position initial) {
        StudioCanvas view = new StudioCanvas(getContext(),board,width,percent,initial,colors.isDark);
        view.setBackground(box(colors.isDark ? 0xff161b23 : 0xffe9eef5, 18, colors.divider));
        return view;
    }

    private void importMenu() {
        if (fieldError) { toast("请先修正文案或撤销"); return; }
        choose("Stitch 导入", new String[]{"选择文件  ·  ZIP / HTML / DESIGN.md","粘贴 HTML 或 DESIGN.md"}, i -> {
            if (i == 0) {
                try {
                    if (host instanceof ProCodeEditorActivity) ((ProCodeEditorActivity) host).chooseStudioFile();
                    else toast("请在编程器中打开文件选择器");
                } catch (android.content.ActivityNotFoundException e) {
                    toast("没有可用的系统文件选择器，可粘贴内容");
                }
                return;
            }
            EditText text = input("粘贴导出的 HTML 或 DESIGN.md 内容", "");
            text.setMinLines(4);
            text.setMaxLines(8);
            text.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(524289)});
            alert().setTitle("粘贴设计").setView(text).setNegativeButton("取消", null)
                    .setPositiveButton("预览", (d,k) -> {
                        String raw = text.getText().toString();
                        if (raw.length() > 524288) { toast("内容超过 512 KiB"); return; }
                        readStitch(() -> new ByteArrayInputStream(raw.getBytes(StandardCharsets.UTF_8)));
                    }).show();
        });
    }

    void importStitch(android.net.Uri uri) {
        if (!alive() || page != Page.DESIGN || session == null) return;
        if (!"content".equals(uri.getScheme())) { toast("请使用系统选择器打开本地文档"); return; }
        readStitch(() -> host.getContentResolver().openInputStream(uri));
    }

    private interface Open { InputStream stream() throws Exception; }

    private void readStitch(Open file) {
        int version = generation;
        JSONObject current = document();
        String before = hint.getText().toString();
        hint.setText("正在解析设计文件…");
        worker.execute(() -> {
            try (InputStream stream = file.stream()) {
                List<StudioStitch.Page> pages = StudioStitch.read(stream, current);
                main.post(() -> {
                    if (!alive() || version != generation) return;
                    hint.setText(before);
                    if (current != document() || fieldError) { toast("设计已改变，请重新导入"); return; }
                    review(pages,0,null,null);
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (!alive() || version != generation) return;
                    hint.setText(before);
                    alert().setTitle("无法导入").setMessage(e.getMessage()).setPositiveButton("知道了",null).show();
                });
            }
        });
    }

    private void inbox() {
        if (fieldError) { toast("请先修正文案或撤销"); return; }
        int version = generation;
        worker.execute(() -> {
            try {
                JSONArray mail = StudioBridge.inbox(host);
                List<StudioStitch.Page> drafts = new ArrayList<>();
                for (int i = 0; i < mail.length(); i++) {
                    JSONObject entry = mail.getJSONObject(i);
                    drafts.add(new StudioStitch.Page(entry.getString("title"),
                            "来自 MCP · 只替换设计稿，不运行脚本", StudioDocument.parseAny(entry.getJSONObject("document").toString())));
                }
                main.post(() -> {
                    if (!alive() || generation != version || fieldError) return;
                    if (drafts.isEmpty()) {
                        alert().setTitle("MCP 收件箱").setMessage("暂无设计稿。连接手机 MCP 后，调用 ui_studio 的 submit 交稿。收到后在这里预览和应用。")
                                .setPositiveButton("知道了", null).show();
                    } else review(drafts,0,mail,null);
                });
            } catch (Exception e) { main.post(() -> { if (alive()) toast("收件箱读取失败"); }); }
        });
    }

    private void removeMail(JSONObject entry) {
        worker.execute(() -> {
            try { StudioBridge.update(host,null,entry.optString("id")); }
            catch (Exception e) { main.post(() -> { if (alive()) toast("未能移除设计稿"); }); }
        });
    }

    /** Compare the current revision and an untrusted proposal using inert native controls. */
    private LinearLayout miniature(String name, JSONObject doc) {
        LinearLayout pageView = column();
        TextView title = label(name,14,colors.textPrimary);
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        pageView.addView(title,spaced(0));
        if (doc.optInt("version")==2) {
            StudioDesign summary=new StudioDesign(doc);
            pageView.addView(label(summary.pages.size()+" 页  ·  "+(summary.layers.size()-summary.pages.size())+" 个图层",12,colors.textSecondary));
            StudioBoard board=new StudioBoard(getContext(),summary,true,colors.isDark,null);
            board.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            FrameLayout preview=new FrameLayout(getContext()) {
                @Override public boolean onInterceptTouchEvent(android.view.MotionEvent event) { return true; }
            };
            float fit=Math.min(230f/summary.selected.w(),412f/summary.selected.h());
            board.setScaleX(fit);board.setScaleY(fit);board.setPivotX(0);board.setPivotY(0);
            preview.addView(board,dp(summary.selected.w()),dp(summary.selected.h()));
            pageView.addView(preview,new LinearLayout.LayoutParams(dp(230),dp(Math.round(summary.selected.h()*fit))));
            return pageView;
        }
        LinearLayout sheet = card();
        JSONObject layout = doc.optJSONObject("root");
        String bg = layout.optString("background","");
        int inset = dp(layout.optInt("padding"));
        sheet.setPadding(inset,inset,inset,inset);
        if (!bg.isEmpty()) sheet.setBackground(box(Color.parseColor(bg),12,0));
        JSONArray children = StudioSession.children(doc);
        for (int i=0; i<children.length(); i++) {
            JSONObject c = children.optJSONObject(i);
            boolean button = "button".equals(c.optString("type"));
            int ink = c.has("color") ? Color.parseColor(c.optString("color"))
                    : button || bg.isEmpty() ? colors.textPrimary : Color.parseColor(StudioExporter.foreground(bg));
            TextView label = label(c.optString("text"),c.optInt("size",16),ink);
            label.setMaxLines(4);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            label.setGravity(button ? Gravity.CENTER : Gravity.START | Gravity.CENTER_VERTICAL);
            label.setMinHeight(dp(40));
            if (button) label.setBackground(box(colors.accentMuted,10,colors.divider));
            sheet.addView(label,spaced(i == 0 ? 0 : 6));
        }
        pageView.addView(sheet,spaced(6));
        return pageView;
    }

    private void review(List<StudioStitch.Page> pages, int index, JSONArray mail, AlertDialog previous) {
        if (previous != null) previous.dismiss();
        if (!alive()) return;
        StudioStitch.Page incoming = pages.get(index);
        JSONObject entry = mail == null ? null : mail.optJSONObject(index);
        LinearLayout panel = column();
        panel.setPadding(dp(12),dp(12),dp(12),0);
        LinearLayout nav = row();
        TextView picker = chip((index+1) + " / " + pages.size() + "   " + incoming.name, false, v -> {
            String[] names = new String[pages.size()];
            for (int i = 0; i<names.length; i++) names[i] = pages.get(i).name;
            choose("选择页面",names,i -> review(pages,i,mail,proposal));
        });
        picker.setMaxLines(2);
        picker.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nav.addView(picker,flex());
        if (pages.size() > 1) {
            nav.addView(chip("‹",false,v -> review(pages,(index+pages.size()-1)%pages.size(),mail,proposal)));
            nav.addView(chip("›",false,v -> review(pages,(index+1)%pages.size(),mail,proposal)));
        }
        panel.addView(nav);
        LinearLayout strip = row();
        strip.setGravity(Gravity.TOP);
        strip.addView(miniature("当前设计",document()),new LinearLayout.LayoutParams(dp(230), WRAP_CONTENT));
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(dp(230),WRAP_CONTENT);
        right.leftMargin = dp(18);
        strip.addView(miniature(entry == null ? "Stitch 导入" : "MCP 来稿",incoming.document), right);
        LinearLayout zoom = row();
        TextView percent = chip("100%",false,null);
        StudioCanvas board = plane(strip,dp(230)*2+dp(18),percent,new StudioCanvas.Position());
        int height = Math.max(128,Math.min(320,host.getResources().getConfiguration().screenHeightDp*37/100));
        panel.addView(board,new LinearLayout.LayoutParams(MATCH_PARENT,dp(height)));
        zoom.addView(chip("−",false,v -> board.zoom(.8f)),flex());
        percent.setOnClickListener(v -> board.fit(true));
        zoom.addView(percent,flex());
        zoom.addView(chip("＋",false,v -> board.zoom(1.25f)),flex());
        panel.addView(zoom);
        panel.addView(label(incoming.summary,13,colors.textSecondary));
        ScrollView frame = new ScrollView(getContext());
        frame.addView(panel);
        AlertDialog.Builder builder = alert().setView(frame).setNegativeButton("取消",null)
                .setPositiveButton("应用此页",(d,i) -> {
                    if (!alive() || fieldError) return;
                    if (incoming.document.optInt("version")==2 || workspace!=null) {
                        openWorkspace(incoming.document.optInt("version")==2?incoming.document:StudioV2.upgrade(incoming.document));
                    } else session.replace(incoming.document);
                    if (!hasBusiness() && entry != null && !entry.optString("engine").isEmpty()) engine = entry.optString("engine");
                    position.reset();
                    restoredMessage = "已应用 · 可撤销";
                    changed();
                    render(false);
                    if (entry != null) { main.removeCallbacks(saveDraft); persist(); removeMail(entry); }
                });
        if (entry != null) builder.setNeutralButton("删除来稿",(d,i) ->
                alert().setTitle("删除此来稿？").setMessage(incoming.name).setNegativeButton("取消",null)
                        .setPositiveButton("删除",(dlg,k) -> removeMail(entry)).show());
        proposal = builder.show();
        proposal.setOnDismissListener(d -> { if (proposal == d) proposal = null; });
    }

    private void properties() {
        JSONObject item = session.item();
        String id = item.optString("id");
        int index = session.selected();
        boolean button = "button".equals(item.optString("type"));
        JSONObject wire = StudioSession.action(session.document(), id);
        LinearLayout tools = row();
        tools.addView(chip("＋ 文本", false, v -> add(false)), flex());
        tools.addView(chip("＋ 按钮", false, v -> add(true)), flex());
        tools.addView(icon(R.drawable.ic_more_vert_black_24dp, "布局与模板", v -> layoutMenu()));
        body.addView(tools, spaced(4));

        LinearLayout detail = card();
        LinearLayout top = row();
        TextView title = label((button ? "按钮" : "文本") + "  #" + id, 15, colors.textPrimary);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setMaxLines(2);
        top.addView(title, flex());
        View up = icon(R.drawable.ic_arrow_upward_black_48dp, "上移", v -> change(() -> session.move(-1)));
        View down = icon(R.drawable.ic_arrow_downward_black_48dp, "下移", v -> change(() -> session.move(1)));
        enable(up, index > 0);
        enable(down, index + 1 < session.children().length());
        top.addView(up);
        top.addView(down);
        top.addView(icon(R.drawable.ic_pro_editor_delete, "删除控件", v -> change(session::remove)));
        detail.addView(top);
        caption(detail, button ? "按钮文案" : "初始文字", item.optString("text"), id, false);
        if (button) {
            boolean closes = "close".equals(wire.optString("type"));
            detail.addView(chip(closes ? "点击  ·  关闭界面  ﹀" : "点击  ·  修改 #" + wire.optString("target") + "  ﹀",
                    false, v -> actionMenu(id)), spaced(7));
            if (!closes) caption(detail, "点击后显示", wire.optString("value"), id, true);
        }
        LinearLayout style = row();
        style.addView(chip(item.has("size") ? item.optInt("size") + " sp" : "字号", false,
                v -> choose("文字大小", new String[]{"跟随控件", "12 sp", "14 sp", "16 sp", "18 sp", "20 sp", "24 sp", "28 sp", "32 sp"},
                        i -> setStyle("size", new Integer[]{null,12,14,16,18,20,24,28,32}[i]))), flex());
        style.addView(chip(item.optString("color", "文字颜色"), false, v -> colorMenu()), flex());
        detail.addView(style, spaced(6));
        body.addView(detail, spaced(6));
    }

    private void add(boolean button) {
        if (change(() -> session.add(button))) {
            int version = generation;
            scroll.post(() -> {
                if (version != generation) return;
                viewport.reveal(widgets.get(session.item().optString("id")));
                scroll.smoothScrollTo(0, Math.max(0, viewport.getBottom() - dp(130)));
            });
        }
    }

    private boolean change(Runnable action) {
        if (fieldError) { toast("请先修正文案或撤销"); return false; }
        try {
            action.run();
            changed();
            render(true);
            return true;
        } catch (IllegalArgumentException e) {
            toast(e.getMessage());
            return false;
        }
    }

    private void caption(LinearLayout section, String name, String initial, String id, boolean result) {
        section.addView(label(name, 13, colors.textSecondary), spaced(6));
        EditText field = input(name, initial);
        fields.add(field);
        section.addView(field, spaced(5));
        watch(field, value -> {
            boolean grouped = edited == field;
            try {
                session.edit(doc -> {
                    if (result) StudioSession.action(doc, id).put("value", value);
                    else StudioSession.children(doc).getJSONObject(session.selected()).put("text", value);
                }, grouped);
                fieldError = false;
                edited = field;
                for (EditText other : fields) other.setEnabled(true);
                field.setError(null);
                if (!result) widgets.get(id).setText(value);
                changed();
                enable(save, true);
            } catch (IllegalArgumentException e) {
                fieldError = true;
                for (EditText other : fields) if (other != field) other.setEnabled(false);
                field.setError(e.getMessage());
                enable(save, false);
                enable(undo, true);
            }
        });
    }

    private void actionMenu(String id) {
        ArrayList<String> targets = new ArrayList<>();
        ArrayList<String> labels = new ArrayList<>();
        labels.add("关闭界面");
        for (int i = 0; i < session.children().length(); i++) {
            JSONObject item = session.children().optJSONObject(i);
            if (!"text".equals(item.optString("type"))) continue;
            targets.add(item.optString("id"));
            labels.add("修改文字  ·  #" + item.optString("id"));
        }
        choose("点击按钮时", labels.toArray(new String[0]), i -> change(() -> session.edit(doc -> {
            JSONObject action = StudioSession.action(doc, id);
            if (i == 0) {
                action.put("type", "close");
                action.remove("value");
                action.remove("target");
            } else action.put("type", "setText").put("target", targets.get(i-1))
                    .put("value", action.optString("value", "已点击按钮"));
        }, false)));
    }

    private void layoutMenu() {
        String[] names = {"内边距  ·  " + session.document().optJSONObject("root").optInt("padding") + " dp",
                "载入图片检测模板", "重新载入当前源稿"};
        if (origin == null) names = java.util.Arrays.copyOf(names, 2);
        choose("布局与模板", names, i -> {
            if (i == 0) {
                choose("内边距", new String[]{"0 dp","8 dp","12 dp","16 dp","20 dp","24 dp","32 dp"},
                        k -> change(() -> session.edit(doc -> doc.getJSONObject("root")
                                .put("padding", new int[]{0,8,12,16,20,24,32}[k]), false)));
            } else {
                change(() -> session.replace(i == 1 ? StudioDocument.sample() : StudioDocument.parse(origin)));
            }
        });
    }

    private void colorMenu() {
        colorMenu(false);
    }

    private void colorMenu(boolean background) {
        String property = background ? "background" : "color";
        JSONObject target = background ? session.document().optJSONObject("root") : session.item();
        EditText hex = input("#RRGGBB", target.optString(property, ""));
        hex.setSingleLine(true);
        LinearLayout content = column();
        content.setPadding(dp(20), dp(12), dp(20), 0);
        content.addView(hex);
        AlertDialog dialog = alert().setTitle(background ? "页面背景" : "文字颜色").setView(content)
                .setPositiveButton("应用", null).setNegativeButton("取消", null)
                .setNeutralButton(background ? "跟随主题" : "跟随控件", (d,i) -> setStyle(property, null)).create();
        LinearLayout swatches = row();
        for (String color : background ? new String[]{"#FFFFFF","#ECF2FF","#D8EDE6","#222936","#111827"}
                : new String[]{"#5949C3", "#078373", "#2B71DC", "#D84D55", "#C17927"}) {
            TextView sample = chip("●", false, v -> hex.setText(color));
            sample.setTextColor(Color.parseColor(color));
            sample.setTextSize(23);
            sample.setContentDescription(color);
            swatches.addView(sample, flex());
        }
        content.addView(swatches);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = hex.getText().toString().trim();
            if (!value.matches("#[0-9a-fA-F]{6}")) { hex.setError("请输入 #RRGGBB"); return; }
            dialog.dismiss();
            setStyle(property, value);
        });
    }

    private void setStyle(String property, Object value) {
        change(() -> session.edit(doc -> {
            JSONObject item = "background".equals(property) ? doc.getJSONObject("root")
                    : StudioSession.children(doc).getJSONObject(session.selected());
            if (value == null) item.remove(property);
            else item.put(property, value);
        }, false));
    }

    private void sourceEditor() {
        hint.setText(codeMode==0?"编辑 JSON 后点应用":codeMode==4?"保留原脚本业务 · 点复制获取完整副本":hasBusiness()?"独立界面 · 不含原业务代码":"根据当前设计生成 · 点复制获取完整脚本");
        LinearLayout modes=row();
        String[] labels=hasBusiness() ? new String[]{"JSON","Rhino","QuickJS","Node.js","原业务"} : new String[]{"JSON","Rhino","QuickJS","Node.js"};
        for (int i=0;i<labels.length;i++) {
            int target=i;
            TextView tab=chip(labels[i],i==codeMode,v -> {
                if (target==codeMode) return;
                Runnable next=() -> {codeMode=target;render(false);};
                if (jsonChanged()) discard(next); else next.run();
            });
            tab.setTextSize(13);tab.setPadding(dp(2),0,dp(2),0);
            modes.addView(tab,flex());
        }
        body.addView(modes);
        if (codeMode!=0) {
            int version=generation;
            JSONObject current=document();
            boolean original=codeMode==4;
            String format=original?"original":FORMATS[codeMode-1];
            generatedCode=label("生成中…",13,colors.textPrimary);
            generatedCode.setTypeface(Typeface.MONOSPACE);
            generatedCode.setTextIsSelectable(true);
            body.addView(generatedCode,spaced(8));
            enable(save,false);
            worker.execute(() -> {
                try {
                    String text=original?originalCopy(current):StudioExporter.generate(host.getApplicationContext(),current,format);
                    main.post(() -> {
                        if (!alive() || version!=generation) return;
                        int begin=text.indexOf('\n'),end=text.indexOf('\n',begin+1);
                        generatedCode.setText(original ? (text.length()<=16000?text:text.substring(0,16000)+"\n… 复制时包含全部源码") : begin<0 || end<0 ? text : text.substring(0,begin)+"\n// 工作室源稿已折叠，复制时包含"+text.substring(end));
                        generatedCode.setTag(text);
                        enable(save,true);
                    });
                } catch (Exception e) {
                    main.post(() -> {if (alive() && version==generation) generatedCode.setText(e.getMessage());});
                }
            });
            return;
        }
        json = input("粘贴工作室 JSON", StudioFiles.format(document()));
        json.setMaxLines(Integer.MAX_VALUE);
        json.setMinLines(10);
        json.setTextSize(13);
        json.setTypeface(Typeface.MONOSPACE);
        body.addView(json);
    }

    private boolean jsonChanged() {
        return json!=null && !json.getText().toString().equals(StudioFiles.format(document()));
    }

    private void applyJson() {
        String raw = json.getText().toString();
        int token = generation;
        enable(save, false);
        worker.execute(() -> {
            try {
                JSONObject parsed = StudioDocument.parseAny(raw);
                main.post(() -> {
                    if (!alive() || token != generation) return;
                    enable(save, true);
                    if (!raw.equals(json.getText().toString())) return;
                    applyDocument(parsed);
                });
            } catch (IllegalArgumentException e) {
                main.post(() -> {
                    if (!alive() || token != generation) return;
                    enable(save, true);
                    if (raw.equals(json.getText().toString())) toast(e.getMessage());
                });
            }
        });
    }

    private void exportPage(int token) {
        hint.setText(runAfterSave?"保存后将执行副本的原业务代码":match!=null && match.module ?
                "另存不会更改项目引用。要更新原模块，请在设计页点「带回代码」。":"生成新文件并打开，不覆盖原文件");
        LinearLayout card = card();
        boolean original = "original".equals(engine);
        if (hasBusiness()) {
            card.addView(chip("保留原业务 · "+inferred, original, v -> {
                if (!writing && !original) { engine = "original"; render(false); }
            }), spaced(0));
            card.addView(label(original ? (legacy!=null ? StudioLegacyTree.supports(legacy) ? StudioLegacyTree.SUMMARY : legacy.summary() : "更新工作室布局，保留自定义业务代码。") : "导出设计不会复制原业务，组件可通过控件 ID 接回项目。",
                    13,colors.textSecondary), spaced(6));
        }
        LinearLayout formats = row();
        for (int i = 0; i < FORMATS.length; i++) {
            String format = FORMATS[i];
            TextView tab = chip(TITLES[i], engine.equals(format), v -> {
                if (engine.equals(format) || writing) return;
                engine = format;
                runAfterSave=false;
                render(false);
            });
            tab.setTextSize(13);
            tab.setPadding(dp(2), 0, dp(2), 0);
            tab.setSelected(engine.equals(format));
            formats.addView(tab, flex());
        }
        card.addView(formats);
        boolean canEmbed = workspace!=null && !original && !"json".equals(engine) && !runAfterSave;
        String componentId = canEmbed && exportComponent ? workspace.design.selected.page.id : null;
        if (canEmbed) {
            LinearLayout modes=row();
            modes.addView(chip("独立脚本", !exportComponent, v -> {
                if (!writing && exportComponent) { exportComponent=false; render(false); }
            }),flex());
            modes.addView(chip("当前页组件", exportComponent, v -> {
                if (!writing && !exportComponent) { exportComponent=true; render(false); }
            }),flex());
            card.addView(modes,spaced(8));
            if (componentId!=null) card.addView(label("页面 "+componentId+"  ·  在原项目的 UI 线程调用 mount(container, {data, on})，无需新建界面。",13,colors.textSecondary),spaced(6));
        }
        card.addView(label("文件名", 13, colors.textSecondary), spaced(14));
        LinearLayout file = row();
        EditText name = input("名称", baseName);
        name.setSingleLine(true);
        name.setSelection(name.length());
        watch(name, value -> baseName = value);
        file.addView(name, flex());
        String suffix = "json".equals(engine) ? ".ui.json" : "." + engine + ".js";
        if (original) suffix = "original".equals(originalFormat) ? ".js" :
                "." + originalFormat + (originalFormat.endsWith("js") && originalFormat.length() == 3 ? "" : ".js");
        file.addView(label("  " + suffix, 15, colors.textPrimary));
        card.addView(file, spaced(5));
        TextView dir = chip(host.getString(R.string.host_studio_location, directory), false, v -> {
            if (writing) return;
            new FileChooserDialogBuilder(host).dir(Environment.getExternalStorageDirectory().getPath(),
                    directory.isDirectory() ? directory.getPath() : Environment.getExternalStorageDirectory().getPath())
                    .chooseDir().singleChoice(chosen -> {
                        if (!alive() || token != generation || writing) return;
                        directory = chosen;
                        ((TextView) v).setText(host.getString(R.string.host_studio_location, directory));
                    }).title("选择保存位置").show();
        });
        dir.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        card.addView(dir, spaced(9));
        body.addView(card);
        body.addView(label(componentId!=null ? "组件源码  ·  使用 require 引入" : original ? "原脚本副本预览" : "json".equals(engine) ? "可重新打开的源稿" : "脚本预览  ·  内含工作室源稿", 14, colors.textSecondary),
                spaced(18));
        TextView code = label("生成中…", 13, colors.textPrimary);
        code.setTypeface(Typeface.MONOSPACE);
        code.setTextIsSelectable(true);
        code.setBackground(box(colors.surfacePrimary, 15, colors.divider));
        code.setPadding(dp(12), dp(12), dp(12), dp(12));
        body.addView(code, spaced(9));
        enable(save, false);
        JSONObject revision = document();
        String format = engine;
        worker.execute(() -> {
            try {
                String generated = original ? originalCopy(revision)
                        : componentId!=null ? StudioComponent.export(host.getApplicationContext(),revision,format,componentId,0)
                        : "json".equals(format) ? StudioFiles.format(revision)
                        : StudioExporter.generate(host.getApplicationContext(), revision, format);
                main.post(() -> {
                    if (!alive() || token != generation) return;
                    // The encoded source can be tens of kilobytes. Keep it out of the code
                    // preview by default, but always use the complete document on disk.
                    int begin = generated.indexOf(revision.optInt("version")==2?StudioFiles.MARKER_V2:StudioFiles.MARKER);
                    int end = generated.indexOf('\n', begin);
                    if (original && generated.length() > 8192) {
                        code.setText(host.getString(R.string.host_studio_preview_head, generated.substring(0, 8192)));
                    } else if (!original && !"json".equals(format) && begin >= 0 && end > begin) {
                        String readable = generated.substring(0, begin) + "// 工作室源稿（已折叠）" + generated.substring(end);
                        code.setText(readable);
                        TextView toggle = chip("显示完整源码", false, v -> {
                            boolean folded = !v.isSelected();
                            v.setSelected(folded);
                            ((TextView) v).setText(folded ? "折叠源稿" : "显示完整源码");
                            code.setText(folded ? generated : readable);
                        });
                        body.addView(toggle, body.indexOfChild(code));
                    } else code.setText(generated);
                    enable(save, true);
                    save.setOnClickListener(v -> writeExport(name, original ? originalFormat : format, generated));
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (alive() && token == generation) code.setText(host.getString(R.string.host_studio_export_error, error.getMessage()));
                });
            }
        });
    }

    private void writeExport(EditText name, String format, String generated) {
        if (writing) return;
        writing = true;
        enable(save, false);
        name.setEnabled(false);
        String stem = baseName;
        File folder = directory;
        worker.execute(() -> {
            try {
                File target = StudioFiles.writeNew(folder, stem, format, generated);
                main.post(() -> {
                    if (!alive()) return;
                    writing = false;
                    if (runAfterSave && host instanceof ProCodeEditorActivity)
                        ((ProCodeEditorActivity)host).runStudioSavedCopy(target);
                    dismiss();
                    exported.open(target);
                    toast("已保存  " + target.getName());
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (!alive()) return;
                    writing = false;
                    enable(save, true);
                    name.setEnabled(true);
                    name.setError(error.getMessage());
                    toast("保存失败  " + error.getMessage());
                });
            }
        });
    }

    private void toast(String text) {
        Toast.makeText(host, text, Toast.LENGTH_LONG).show();
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus == null) return;
        InputMethodManager imm = (InputMethodManager) host.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
        focus.clearFocus();
    }

    private AlertDialog.Builder alert() {
        return new AlertDialog.Builder(host, colors.isDark
                ? AlertDialog.THEME_DEVICE_DEFAULT_DARK : AlertDialog.THEME_DEVICE_DEFAULT_LIGHT);
    }

    private interface Choice { void choose(int index); }
    private void choose(String title, String[] items, Choice action) {
        alert().setTitle(title).setItems(items, (d,i) -> action.choose(i)).show();
    }

    private interface Changed { void accept(String value); }
    private void watch(EditText field, Changed action) {
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { action.accept(s.toString()); }
        });
    }

    private int dp(int value) {
        return Math.round(value * host.getResources().getDisplayMetrics().density);
    }

    private LinearLayout.LayoutParams flex() {
        return new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
    }

    private LinearLayout.LayoutParams spaced(int space) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        lp.topMargin = dp(space);
        return lp;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout card() {
        LinearLayout card = column();
        card.setBackground(box(colors.surfacePrimary, 18, colors.divider));
        card.setPadding(dp(14), dp(11), dp(14), dp(14));
        return card;
    }

    private GradientDrawable box(int fill, int radius, int stroke) {
        GradientDrawable box = new GradientDrawable();
        box.setColor(fill);
        box.setCornerRadius(dp(radius));
        if (stroke != 0) box.setStroke(Math.max(1, dp(1)), stroke);
        return box;
    }

    private RippleDrawable ripple(GradientDrawable content) {
        return new RippleDrawable(ColorStateList.valueOf(colors.accentMuted), content,
                box(Color.WHITE, 12, 0));
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private TextView chip(String title, boolean filled, View.OnClickListener click) {
        TextView view = label(title, 15, filled ? colors.fabForeground : colors.accent);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(44));
        view.setPadding(dp(11), dp(5), dp(11), dp(5));
        view.setBackground(ripple(box(filled ? colors.fabBackground : Color.TRANSPARENT, 13, 0)));
        view.setOnClickListener(click);
        view.setFocusable(true);
        return view;
    }

    private View icon(int resource, String description, View.OnClickListener click) {
        ImageView image = new ImageView(getContext());
        image.setLayoutParams(new LinearLayout.LayoutParams(dp(44),dp(44)));
        image.setImageResource(resource);
        image.setColorFilter(colors.iconPrimary);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setPadding(dp(11),dp(11),dp(11),dp(11));
        image.setContentDescription(description);
        image.setBackground(ripple(null));
        image.setOnClickListener(click);
        image.setFocusable(true);
        return image;
    }

    private void enable(View view, boolean on) {
        view.setEnabled(on);
        view.setAlpha(on ? 1f : .38f);
    }

    private EditText input(String title, String value) {
        EditText view = new EditText(getContext());
        view.setTextSize(16);
        view.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        view.setMaxLines(4);
        view.setMinHeight(dp(48));
        view.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        view.setTextColor(colors.textPrimary);
        view.setHintTextColor(colors.textSecondary);
        view.setBackground(box(colors.surfaceSecondary, 12, colors.divider));
        view.setPadding(dp(12), dp(10), dp(12), dp(10));
        view.setHint(title);
        view.setText(value);
        return view;
    }
}
