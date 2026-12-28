package com.jdkshen.aijspro.ui.editor;

import com.jdkshen.aijspro.R;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.ui.editor.StudioDesign.Layer;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;

/** The canvas keeps its camera across edits, while native test runs get their own camera. */
final class StudioWorkspace implements StudioBoard.Listener {
    interface Host {
        void refresh(boolean modified);
        default void drag(StudioDesign.Drag drag) {}
        default String liveState(Layer item) { return ""; }
        void more();
        void exitRun();
        void runEngine();
    }
    private final Activity activity;
    private final AppThemePalette palette;
    private final Host host;
    private final StudioCanvas.Position camera=new StudioCanvas.Position();
    final StudioDesign design;
    private boolean hand, snapping=true;
    private TextView selection, pageName;
    private StudioCanvas canvas;
    private StudioBoard board;
    private String focus;
    private final java.util.Map<String,Object> inputs=new java.util.HashMap<>();
    private RunText runText;
    private AlertDialog sheet;

    StudioWorkspace(Activity activity, AppThemePalette palette, Host host, JSONObject doc) {
        this.activity=activity;
        this.palette=palette;
        this.host=host;
        design=new StudioDesign(doc);
        focus=design.selected.page.id;
    }

    void release() {
        if (sheet!=null) sheet.dismiss();
        canvas=null;
        board=null;
        pageName=null;
        selection=null;
    }

    void render(LinearLayout parent, boolean run) {
        if (!run) { inputs.clear(); runText=null; }
        LinearLayout nav=row();
        pageName=key("",this::pagePicker);
        pageName.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        pageName.setTypeface(Typeface.DEFAULT_BOLD);
        nav.addView(pageName,weight());
        if (!run) {
            nav.addView(key("＋页",() -> change(design::addPage,true)));
            nav.addView(key("总览",() -> canvas.fit(true)));
        } else {
            nav.addView(key("引擎运行",host::runEngine));
            nav.addView(key("重置",() -> { inputs.clear();runText=null;host.refresh(false); }));
        }
        nav.addView(key(run?"结束":"更多",run?host::exitRun:host::more));
        parent.addView(nav);
        TextView zoom=key("100%",() -> board.focusPage(canvas));
        StudioDesign active=design;
        if (run) {
            if (runText==null) runText=new RunText(design.doc);
            Layer current=runText.design.find(design.selected.page.id);
            if (current!=null) runText.design.selected=current;
            active=runText.design;
        }
        board=new StudioBoard(activity,active,run,palette.isDark,this);
        if (run) board.restoreValues(inputs);
        canvas=new StudioCanvas(activity,board,dp(board.wide),zoom,run?new StudioCanvas.Position():camera,palette.isDark);
        canvas.setBackground(box(palette.isDark?0xff151a21:0xffe7edf6,17));
        canvas.tool=run?null:board;
        canvas.interactive=run;
        board.hand=hand;
        board.snap=snapping;
        parent.addView(canvas,new LinearLayout.LayoutParams(MATCH_PARENT,0,1));
        if (focus!=null || run) board.focusPage(canvas);
        focus=null;

        LinearLayout tools=row();
        tools.addView(key("−",() -> canvas.zoom(.8f)));
        tools.addView(zoom);
        tools.addView(key("＋",() -> canvas.zoom(1.25f)));
        if (!run) {
            tools.addView(toggle(hand?"平移中":"平移",hand,() -> {hand=!hand;host.refresh(false);}), weight());
            tools.addView(toggle("吸附",snapping,() -> {snapping=!snapping;host.refresh(false);}),weight());
        } else {
            TextView help=text("本地试用 · 不执行原脚本",12,palette.textSecondary);
            help.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
            tools.addView(help,weight());
        }
        parent.addView(tools);
        if (!run) {
            selection=text("",13,palette.textSecondary);
            selection.setSingleLine();
            selection.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            selection.setPadding(dp(8),dp(5),dp(8),dp(9));
            selection.setOnClickListener(v -> inspect());
            parent.addView(selection);
            LinearLayout footer=row();
            footer.setBackground(box(palette.surfacePrimary,16));
            footer.setPadding(dp(4),dp(4),dp(4),dp(4));
            footer.addView(key("＋ 组件",this::library),weight());
            footer.addView(key("图层",this::layers),weight());
            footer.addView(key("操作",() -> layerMenu(design.selected)),weight());
            footer.addView(toggle("属性",true,this::inspect),weight());
            parent.addView(footer);
        } else selection=null;
        select(design.selected);
    }

    private void pagePicker() {
        String[] labels=new String[design.pages.size()];
        for (Layer p:design.pages) labels[p.index]=(p.index+1)+"    "+p.name()+"   ·   "+p.w()+" × "+p.h();
        dialog().setTitle("切换页面").setItems(labels,(d,i) -> {
            Layer page=design.pages.get(i);
            design.selected=page;
            focus=page.id;
            host.refresh(false);
        }).show();
    }

    @Override public void select(Layer l) {
        host.drag(null);
        design.selected=l;
        pageName.setText(activity.getString(R.string.host_studio_page, l.page.index + 1, design.pages.size(), l.page.name()));
        if (selection!=null) {
            String label = activity.getString(R.string.host_studio_layer, l.id);
            if (l.hidden) label = activity.getString(R.string.host_studio_layer_hidden, label);
            else if (l.locked) label = activity.getString(R.string.host_studio_layer_locked, label);
            else if (design.linked(l)) label = activity.getString(R.string.host_studio_layer_template, label);
            String help;
            if (l.parent == null) help = activity.getString(R.string.host_studio_layer_resize);
            else if (l.parent.flow()) help = activity.getString(design.linked(l) ? R.string.host_studio_layer_order :
                    "row".equals(l.parent.node.optString("layout")) ? R.string.host_studio_layer_order_h : R.string.host_studio_layer_order_v);
            else help = activity.getString(R.string.host_studio_position, l.resolved.optInt("x"), l.resolved.optInt("y"));
            selection.setText(activity.getString(R.string.host_studio_selection, host.liveState(l), label, l.w(), l.h(), help));
        }
        board.invalidate();
    }
    @Override public void preview(StudioDesign.Drag d) {
        host.drag(d);
        if (selection==null) return;
        String info = d.flow ? activity.getString(d.row ? R.string.host_studio_drag_h : R.string.host_studio_drag_v, d.target + 1)
                : activity.getString(R.string.host_studio_drag_position, d.width, d.height, d.x, d.y);
        selection.setText(activity.getString(R.string.host_studio_drag, host.liveState(d.item), d.item.id, info));
    }
    @Override public void reorder(Layer l,int index) {
        if (!change(() -> design.move(l,l.parent,index),false)) host.refresh(false);
    }
    @Override public void commit(Layer l,JSONObject props) {
        if (!change(() -> design.update(l,props),false)) host.refresh(false);
    }
    @Override public void navigate(String page) {
        if (page==null) { host.exitRun(); return; }
        Layer next=design.find(page);
        if (next!=null) {
            board.saveValues(inputs);
            design.selected=next;
            focus=page;
            host.refresh(false);
        }
    }

    // 运行页的 setText 只改离屏副本；测量后的坐标通过 reflowPreview 写回现有视图，
    // 输入框内容、开关/滑块和滚动位置不会因重建视图而丢失。
    @Override public void textChanged(String id,String value) {
        if (runText==null || !runText.text(id,value)) return;
        Layer page=runText.design.find(design.selected.page.id);
        if (page!=null) runText.design.selected=page;
        board.reflowPreview(runText.design);
        board.requestLayout();
    }

    /** Detached 运行 measurement state; setText edits never touch the editable design. */
    static final class RunText {
        final JSONObject draft;
        StudioDesign design;

        RunText(JSONObject document) {
            JSONObject expanded=StudioPatterns.expand(document);
            try {
                draft=expanded==document?StudioPatterns.detached(document):expanded;
            } catch (JSONException e) { throw new IllegalArgumentException(e); }
            design=StudioDesign.preview(StudioLayout.resolve(draft,0));
        }

        /** Returns true after an autoHeight text change; the caller reflows the live board. */
        boolean text(String id,String value) {
            JSONObject node=StudioV2.find(draft,id);
            StudioDesign.Layer label=design.find(id);
            if (node==null || label==null || value.equals(node.optString("text"))) return false;
            try {
                node.put("text",value);
                if (!node.optBoolean("autoHeight")) {
                    label.node.put("text",value);
                    return false;
                }
            } catch (JSONException e) { throw new IllegalArgumentException(e); }
            design=StudioDesign.preview(StudioLayout.resolve(draft,0));
            return true;
        }
    }

    private boolean change(Runnable edit,boolean center) {
        try {
            edit.run();
            if (sheet!=null && sheet.isShowing()) sheet.dismiss();
            if (center) focus=design.selected.page.id;
            host.refresh(true);
            return true;
        } catch (IllegalArgumentException e) {
            toast(e.getMessage());
            return false;
        }
    }

    void undo(boolean redo) {
        if (redo && !design.canRedo() || !redo && !design.canUndo()) return;
        String before=design.selected.page.id;
        if (redo) design.redo(); else design.undo();
        if (!before.equals(design.selected.page.id)) focus=design.selected.page.id;
        host.refresh(true);
    }

    void replace(JSONObject doc) {
        design.replace(doc,null);
        focus=design.selected.page.id;
    }

    private void inspect() {
        if (design.selected.locked) { toast("先在图层中解锁控件或父容器"); return; }
        if (design.instance(design.selected)!=design.selected) {
            layerMenu(design.instance(design.selected));
            return;
        }
        StudioInspector.show(activity,palette,design,() -> host.refresh(true));
    }

    private void library() {
        Layer item=design.selected;
        Layer container=design.linked(item) ? design.instance(item).parent : item.children()==null?item.parent:item;
        if (container.locked || container.hidden) { toast("请先选中可编辑的容器或页面");return; }
        LinearLayout list=column();
        list.addView(text("添加至  "+container.name(),14,palette.textSecondary));
        patterns(list,container);
        String[] headings={"文字与操作","数值与媒体","布局","Material"};
        int[] starts={0,5,8,11,13};
        for (int section=0;section<headings.length;section++) {
            TextView heading=text(headings[section],13,palette.textSecondary);
            heading.setPadding(dp(6),dp(15),0,dp(5));
            list.addView(heading);
            LinearLayout line=null;
            for (int i=starts[section];i<starts[section+1];i++) {
                if ((i-starts[section])%2==0) {line=row();list.addView(line);}
                final String type=StudioDesign.TYPES[i];
                TextView add=key(StudioDesign.LABELS[i],() -> {
                    if (change(() -> design.add(type,container),false)) sheet.dismiss();
                });
                add.setBackground(box(palette.surfaceSecondary,12));
                LinearLayout.LayoutParams params=weight();
                params.setMargins(dp(3),dp(3),dp(3),dp(3));
                line.addView(add,params);
            }
        }
        modal("组件",list);
    }

    private void patterns(LinearLayout list, Layer target) {
        list.addView(key("＋  列表模板",() -> {
            sheet.dismiss();
            listEditor(target,null);
        }));
        JSONObject symbols=design.doc.optJSONObject("symbols");
        if (symbols==null || symbols.length()==0) return;
        list.addView(text("复用组件",13,palette.textSecondary));
        for (java.util.Iterator<String> keys=symbols.keys();keys.hasNext();) {
            String name=keys.next();
            LinearLayout bar=row();
            TextView add=key("＋  "+name,() -> {
                sheet.dismiss();
                String id=design.unique("item");
                JSONObject params=new JSONObject();
                collectArgs(symbols.optJSONObject(name), params);
                Runnable insert=() -> insertInstance(target,id,name,params);
                if (params.length()==0) change(insert,true);
                else objectEditor("填入组件参数",params,props -> insertInstance(target,id,name,props));
            });
            add.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            bar.addView(add,weight());
            bar.addView(key("编辑",() -> { sheet.dismiss();editSymbol(name); }));
            bar.addView(key("删除",() -> dialog().setTitle("删除组件 "+name+"？")
                    .setMessage("正在使用的组件需要先拆分全部实例。")
                    .setNegativeButton("取消",null).setPositiveButton("删除",(d,i) ->
                        change(() -> design.perform(obj("op","deleteSymbol","id",name),target.id),false)).show()));
            list.addView(bar);
        }
    }

    private void collectArgs(JSONObject definition,JSONObject props) {
        java.util.regex.Matcher keys=StudioPatterns.bindings(definition.toString());
        while(keys.find()) if (!"index".equals(keys.group(1))) {
            try {props.put(keys.group(1),"");} catch (org.json.JSONException e) {throw new IllegalArgumentException(e);}
        }
    }

    private void insertInstance(Layer target,String id,String name,JSONObject props) {
        JSONObject n=obj("id",id,"symbol",name,"props",props,"x",12,"y",nextY(target));
        design.perform(obj("op","add","parent",target.id,"node",n),id);
    }

    private int nextY(Layer target) {
        int y=12;
        if (!target.flow()) for(Layer l:design.layers) if (l.parent==target && !l.hidden)
            y=Math.max(y,l.resolved.optInt("y")+l.h()+8);
        return y+48>target.contentHeight()?12:y;
    }

    private EditText field(LinearLayout parent,String title,String preset,boolean lines) {
        TextView label=text(title,13,palette.textSecondary);
        label.setPadding(0,dp(12),0,dp(4));
        parent.addView(label);
        EditText edit=new EditText(activity);
        edit.setTextSize(15);
        edit.setTextColor(palette.textPrimary);
        edit.setSingleLine(!lines);
        if (lines) {
            edit.setMinLines(3);edit.setMaxLines(12);
            edit.setGravity(Gravity.TOP|Gravity.START);
            edit.setTypeface(Typeface.MONOSPACE);
            edit.setHorizontallyScrolling(false);
        }
        edit.setText(preset);
        edit.setBackground(box(palette.surfaceSecondary,12));
        edit.setPadding(dp(12),dp(10),dp(12),dp(10));
        parent.addView(edit,new LinearLayout.LayoutParams(MATCH_PARENT,WRAP_CONTENT));
        return edit;
    }

    private void form(String title,LinearLayout body,Runnable save) {
        ScrollView scroll=new ScrollView(activity);
        scroll.setPadding(dp(20),0,dp(20),dp(8));
        scroll.addView(body);
        AlertDialog d=dialog().setTitle(title).setView(scroll).setNegativeButton("取消",null)
                .setPositiveButton("应用",null).show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if(change(save,true)) d.dismiss();
        });
    }

    private interface ObjectChange { void apply(JSONObject value); }

    private void objectEditor(String title,JSONObject initial,ObjectChange save) {
        LinearLayout body=column();
        String json;
        try { json=initial.toString(2); } catch (org.json.JSONException e) { toast("格式无法读取");return; }
        EditText edit=field(body,"JSON 对象 · 应用前会校验整份稿件",json,true);
        form(title,body,() -> save.apply(StudioDocument.fragment(edit.getText().toString())));
    }

    private void editSymbol(String name) {
        objectEditor("编辑所有实例 · "+name,design.doc.optJSONObject("symbols").optJSONObject(name),
                definition -> design.perform(obj("op","setSymbol","id",name,"node",definition),design.selected.id));
    }

    private void makeSymbol(Layer l) {
        LinearLayout body=column();
        EditText name=field(body,"名称 · 字母开头，可用数字和下划线","block",false);
        TextView note=text("当前控件会成为第一个实例。内部 ID 加上实例前缀，绑定脚本时请核对新 ID。",13,palette.textSecondary);
        note.setSingleLine(false);note.setPadding(0,dp(12),0,0);body.addView(note);
        form("存为复用组件",body,() -> design.perform(obj("op","makeSymbol","id",design.sourceId(l),
                "symbol",name.getText().toString().trim()),l.id));
    }

    private void listEditor(Layer parent,Layer item) {
        String id=item==null?design.unique("row"):design.sourceId(item);
        JSONObject old=item==null?null:StudioV2.find(design.doc,id).optJSONObject("repeat");
        org.json.JSONArray rows=old==null?null:old.optJSONArray("data");
        boolean simple=item==null;
        StringBuilder values=new StringBuilder();
        if(rows!=null) {
            simple=true;
            for(int i=0;i<rows.length();i++) {
                if(!(rows.opt(i) instanceof String) || rows.optString(i).contains("\n")) {simple=false;break;}
                if(i>0)values.append('\n');
                values.append(rows.optString(i));
            }
            if (!simple) {
                objectEditor("编辑列表数据",old,spec -> design.perform(obj("op","update","id",id,
                        "props",obj("repeat",spec)),item.id));
                return;
            }
        }
        LinearLayout body=column();
        EditText data=field(body,simple?"每行一项，空行也会占一行":"重复数量 · 1 至 128",
                simple?(item==null?"通勤\n专注\n夜航":values.toString()):Integer.toString(old==null?3:old.optInt("count")),simple);
        if (!simple) data.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        EditText gap=parent.flow()?null:field(body,"间距 · 0 至 96 dp",Integer.toString(old==null?8:old.optInt("gap")),false);
        CheckBox horizontal=new CheckBox(activity);
        if(gap!=null) {
            gap.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            horizontal.setText("横向排列"); horizontal.setTextColor(palette.textPrimary);
            horizontal.setChecked(old!=null && "row".equals(old.optString("direction")));
            body.addView(horizontal);
        }
        if (item!=null && old==null) {
            TextView note=text("转换后控件 ID 会增加序号后缀。",13,palette.textSecondary);
            note.setPadding(0,dp(12),0,0);body.addView(note);
        }
        final boolean strings=simple;
        form(item==null?"新建列表":"列表设置",body,() -> {
            String input=data.getText().toString();
            JSONObject spec;
            try {
                spec=strings?obj("data",new org.json.JSONArray(java.util.Arrays.asList(input.split("\\n",-1))))
                        :obj("count",Integer.parseInt(input.trim()));
                if (gap!=null) spec.put("gap",Integer.parseInt(gap.getText().toString().trim()))
                        .put("direction",horizontal.isChecked()?"row":"column");
                else if(old!=null && old.has("gap")) spec.put("gap",old.optInt("gap"));
            } catch(NumberFormatException | org.json.JSONException e) {throw new IllegalArgumentException("请填写有效的整数");}
            if(item==null) {
                int width=parent.contentWidth()-24;
                if ("row".equals(spec.optString("direction")) || "row".equals(parent.node.optString("layout"))) {
                    int count=spec.optJSONArray("data").length();
                    int space=spec.optInt("gap",parent.node.optInt("gap"));
                    if (count>128 || space<0 || space>96) throw new IllegalArgumentException("请检查列表行数和间距");
                    width=(width-(count-1)*space)/count;
                }
                if (width<32) throw new IllegalArgumentException("可用宽度不足，请减少项目、缩小间距或切换为纵向列表");
                JSONObject row=obj("type","text","id",id,"x",12,"y",nextY(parent),
                        "width",width,"height",52,"size",16,
                        "text","{{item}}","background","#E8EEFF","color","#243867","radius",12,
                        "paddingLeft",Math.min(16,width/6),"repeat",spec);
                design.perform(obj("op","add","parent",parent.id,"node",row),id);
            } else design.perform(obj("op","update","id",id,"props",obj("repeat",spec)),id);
        });
    }

    private void layers() {
        LinearLayout list=column();
        list.addView(text("长按左侧手柄拖动排序 · 点名称定位",12,palette.textSecondary));
        for (Layer item:design.layers) {
            LinearLayout line=row();
            boolean root=item.parent==null;
            line.setPadding(dp(Math.min(36,item.depth*7)),0,0,0);
            int bg=item==design.selected?palette.accentMuted:root?palette.surfaceSecondary:0;
            line.setBackground(box(bg,10));
            if (!root) {
                TextView grip=key("⠿",() -> toast("长按拖动排序"));
                grip.setTextSize(19);
                grip.setContentDescription("拖动 "+item.id);
                grip.setOnLongClickListener(v -> v.startDrag(ClipData.newPlainText("layer",item.id),
                        new View.DragShadowBuilder(line),item,0));
                line.addView(grip);
            }
            TextView title=key(item.name(),() -> {
                sheet.dismiss();
                design.selected=item;
                focus=item.page.id;
                host.refresh(false);
            });
            title.setTextColor(item.hidden?palette.textSecondary:palette.textPrimary);
            title.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            if (root) title.setTypeface(Typeface.DEFAULT_BOLD);
            line.addView(title,weight());
            if (!root) {
                line.addView(key(item.node.optBoolean("hidden")?"显示":"隐藏",() -> flag(item,"hidden")));
                line.addView(key(item.node.optBoolean("locked")?"解锁":"锁定",() -> flag(item,"locked")));
            }
            line.addView(key("⋯",() -> { sheet.dismiss(); layerMenu(item); }));
            line.setOnDragListener((v,e) -> {
                Object local=e.getLocalState();
                if (!(local instanceof Layer)) return false;
                Layer source=(Layer)local;
                switch (e.getAction()) {
                    case DragEvent.ACTION_DRAG_STARTED: return !item.inside(source);
                    case DragEvent.ACTION_DRAG_ENTERED: v.setBackground(box(palette.accentMuted,10)); break;
                    case DragEvent.ACTION_DRAG_EXITED: case DragEvent.ACTION_DRAG_ENDED:
                        v.setBackground(box(bg,10)); break;
                    case DragEvent.ACTION_DROP:
                        Layer parent=root?item:item.parent;
                        int index=root?parent.children().length()-(source.parent==parent?1:0):item.index;
                        return change(() -> design.move(source,parent,index),true);
                }
                return true;
            });
            list.addView(line);
        }
        modal("图层",list);
    }

    private void flag(Layer l,String name) {
        if (change(() -> design.update(l,obj(name,!l.node.optBoolean(name))),false)) {
            if (sheet!=null && sheet.isShowing()) sheet.dismiss();
        }
    }

    private void layerMenu(Layer selected) {
        Layer l=design.instance(selected);
        design.selected=l;
        select(l);
        ArrayList<String> labels=new ArrayList<>();
        List<Runnable> actions=new ArrayList<>();
        labels.add("编辑属性"); actions.add(this::inspect);
        if (l.parent!=null) {
            String id=design.sourceId(l);
            JSONObject node=StudioV2.find(design.doc,id);
            if (!l.locked) {
                labels.add(node.has("repeat")?"编辑列表":"重复为列表");
                actions.add(() -> listEditor(l.parent,l));
                if (!node.has("symbol")) {
                    labels.add("存为复用组件");actions.add(() -> makeSymbol(l));
                } else {
                    labels.add("编辑组件定义 · 所有实例");
                    actions.add(() -> editSymbol(node.optString("symbol")));
                    labels.add("修改当前实例参数");
                    actions.add(() -> objectEditor("实例参数",node.has("props")?node.optJSONObject("props"):new JSONObject(),
                            props -> design.perform(obj("op","update","id",id,"props",obj("props",props)),l.id)));
                }
                if (design.linked(l)) {
                    boolean reflow = design.hasAutoStack(id);
                    labels.add(reflow ? "拆分图层 · 保留自动行高" : "拆分为独立图层");
                    actions.add(() -> change(() -> design.perform(obj("op","detach","id",id),selected.id),false));
                    if (reflow) {
                        labels.add("拆分图层 · 固定坐标");
                        actions.add(() -> change(() -> design.perform(
                                obj("op","detach","id",id,"fixed",true),selected.id),false));
                    }
                }
            }
            labels.add(l.node.optBoolean("locked")?"解锁":"锁定"); actions.add(() -> flag(l,"locked"));
            labels.add(l.node.optBoolean("hidden")?"显示":"隐藏"); actions.add(() -> flag(l,"hidden"));
            labels.add("移入页面或容器"); actions.add(() -> reparent(l));
            if (l.index>0) {
                labels.add("下移一层"); actions.add(() -> change(() -> design.move(l,l.parent,l.index-1),false));
            }
            if (l.index+1<l.parent.children().length()) {
                labels.add("上移一层"); actions.add(() -> change(() -> design.move(l,l.parent,l.index+1),false));
            }
            if (!l.parent.flow()) {
                labels.add("水平居中"); actions.add(() -> change(() -> design.update(l,obj("x",
                        Math.max(0,(l.parent.contentWidth()-l.w())/2))),false));
            }
        }
        labels.add(l.parent==null?"复制页面":"复制图层"); actions.add(() -> change(() -> design.duplicate(l),l.parent==null));
        String remove=design.linked(l) && StudioV2.find(design.doc,design.sourceId(l)).has("repeat")?"删除整个列表":"删除";
        labels.add(remove); actions.add(() -> dialog().setTitle(remove+"？").setMessage(l.name())
                .setNegativeButton("取消",null).setPositiveButton("删除",(d,i) -> change(() -> design.delete(l),true)).show());
        dialog().setTitle("#"+l.id).setItems(labels.toArray(new String[0]),(d,i) -> actions.get(i).run()).show();
    }

    private void reparent(Layer item) {
        List<Layer> targets=new ArrayList<>();
        List<String> names=new ArrayList<>();
        for (Layer container:design.layers) {
            if (container.children()==null || container.locked || design.linked(container) || container.inside(item) || item.parent==container) continue;
            targets.add(container);
            names.add(container.page.name()+(container.parent==null?"":"  /  #"+container.id));
        }
        if (targets.isEmpty()) {toast("请先新建其他容器或页面"); return;}
        dialog().setTitle("移入").setItems(names.toArray(new String[0]),(d,i) -> {
            Layer target=targets.get(i);
            change(() -> design.move(item,target,target.children().length()),true);
        }).show();
    }

    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(activity,palette.isDark?
                AlertDialog.THEME_DEVICE_DEFAULT_DARK:AlertDialog.THEME_DEVICE_DEFAULT_LIGHT);
    }
    private void modal(String title,LinearLayout content) {
        ScrollView scroll=new ScrollView(activity);
        scroll.setPadding(dp(10),dp(10),dp(10),0);
        scroll.addView(content);
        sheet=dialog().setTitle(title).setView(scroll).setNegativeButton("关闭",null).show();
    }

    private int dp(int value) {return Math.round(value*activity.getResources().getDisplayMetrics().density);}
    private void toast(String message) { Toast.makeText(activity,message,Toast.LENGTH_LONG).show(); }
    private LinearLayout.LayoutParams weight(){return new LinearLayout.LayoutParams(0,WRAP_CONTENT,1);}
    private LinearLayout row(){LinearLayout r=new LinearLayout(activity); r.setGravity(Gravity.CENTER_VERTICAL);return r;}
    private LinearLayout column(){LinearLayout c=row();c.setOrientation(LinearLayout.VERTICAL);return c;}
    private GradientDrawable box(int fill,int radius) {
        GradientDrawable bg=new GradientDrawable();
        bg.setCornerRadius(dp(radius));bg.setColor(fill);return bg;
    }
    private TextView text(String title,int size,int color){
        TextView t=new TextView(activity);
        t.setTextSize(size); t.setTextColor(color); t.setText(title);
        t.setSingleLine(true);t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }
    private TextView key(String title,Runnable action) {
        TextView t=text(title,14,palette.accent);
        t.setGravity(Gravity.CENTER);t.setMinHeight(dp(44));t.setMinWidth(dp(35));
        t.setPadding(dp(6),0,dp(6),0);
        t.setBackgroundResource(android.R.drawable.list_selector_background);
        t.setOnClickListener(v -> action.run());
        return t;
    }
    private TextView toggle(String title,boolean on,Runnable action) {
        TextView t=key(title,action);
        if (on) {
            t.setBackground(box(palette.accentMuted,12));t.setTextColor(palette.textPrimary);
            t.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return t;
    }
}
