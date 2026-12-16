"ui nodejs";
// @aijs-studio-v2 eyJwYWdlcyI6W3siY2hpbGRyZW4iOlt7InBhZGRpbmciOjE4LCJjaGlsZHJlbiI6W3siY29sb3IiOiIjQzdEQUZGIiwic2l6ZSI6MTQsIngiOjAsIndpZHRoIjoyNjAsInkiOjAsImlkIjoiYmFkZ2UiLCJ0ZXh0Ijoi5Zu+6Imy5bel5YW3IiwidHlwZSI6InRleHQiLCJoZWlnaHQiOjI0fSx7ImNvbG9yIjoiI0ZGRkZGRiIsInNpemUiOjI4LCJ4IjowLCJ3aWR0aCI6MjYwLCJ5IjozMCwiaWQiOiJ0aXRsZSIsInRleHQiOiLlm77niYfmo4DmtYsiLCJib2xkIjp0cnVlLCJ0eXBlIjoidGV4dCIsImhlaWdodCI6NDJ9LHsiY29sb3IiOiIjRkZGRkZGIiwieCI6MCwid2lkdGgiOjI2MCwieSI6ODAsImlkIjoic3RhdHVzIiwidGV4dCI6IuetieW+heajgOa1iyIsInR5cGUiOiJ0ZXh0IiwiaGVpZ2h0Ijo0Mn1dLCJiYWNrZ3JvdW5kIjoiIzE3MzU2NSIsIngiOjE2LCJ3aWR0aCI6MzA4LCJ5IjoxNiwiaWQiOiJoZXJvIiwidHlwZSI6ImNhcmQiLCJyYWRpdXMiOjIyLCJoZWlnaHQiOjE1OH0seyJzaXplIjoxNCwiY29sb3IiOiIjNTI2MzgwIiwieCI6MjAsIndpZHRoIjozMDAsInkiOjE4NiwiaWQiOiJub3RlIiwidGV4dCI6IuacrOWcsOaooeaLn++8jOS4jeivu+WPluWbvueJhyIsInR5cGUiOiJ0ZXh0IiwiaGVpZ2h0Ijo0MH0seyJ4IjoyMCwid2lkdGgiOjMwMCwieSI6MjI2LCJpZCI6Im1ldGVyIiwidHlwZSI6InByb2dyZXNzIiwidmFsdWUiOjY1LCJoZWlnaHQiOjE4fSx7IngiOjE2LCJ3aWR0aCI6MzA4LCJ5IjoyNjYsImFjdGlvbiI6eyJ0eXBlIjoic2V0VGV4dCIsInZhbHVlIjoi5qih5ouf5a6M5oiQ77yM5Y+R546wIDIg5Liq55uu5qCHIiwidGFyZ2V0Ijoic3RhdHVzIn0sImlkIjoicnVuIiwidGV4dCI6IuaooeaLn+ajgOa1iyIsInR5cGUiOiJtYXRlcmlhbEJ1dHRvbiIsInJhZGl1cyI6MTYsImhlaWdodCI6NTR9LHsiY29sb3IiOiIjMTUzRDgzIiwiYmFja2dyb3VuZCI6IiNERkU4RkIiLCJ4IjoxNiwid2lkdGgiOjE0OCwieSI6MzMyLCJhY3Rpb24iOnsidHlwZSI6InBhZ2UiLCJ0YXJnZXQiOiJwYWdlMiJ9LCJpZCI6InNldHRpbmdzIiwidGV4dCI6Iuiuvue9riIsInR5cGUiOiJidXR0b24iLCJyYWRpdXMiOjE0LCJoZWlnaHQiOjUwfSx7ImNvbG9yIjoiIzMwNDA1RiIsImJhY2tncm91bmQiOiIjRUFFRkY3IiwieCI6MTc2LCJ3aWR0aCI6MTQ4LCJ5IjozMzIsImFjdGlvbiI6eyJ0eXBlIjoiY2xvc2UifSwiaWQiOiJjbG9zZSIsInRleHQiOiLlhbPpl60iLCJ0eXBlIjoiYnV0dG9uIiwicmFkaXVzIjoxNCwiaGVpZ2h0Ijo1MH1dLCJiYWNrZ3JvdW5kIjoiI0Y1RjdGQiIsIm5hbWUiOiLpppbpobUiLCJ3aWR0aCI6MzQwLCJpZCI6InBhZ2UxIiwiaGVpZ2h0Ijo1NjB9LHsiY2hpbGRyZW4iOlt7InNpemUiOjI2LCJ4IjoyMCwid2lkdGgiOjMwMCwieSI6MjAsImlkIjoib3B0aW9uc1RpdGxlIiwidGV4dCI6Iuiuvue9riIsImJvbGQiOnRydWUsInR5cGUiOiJ0ZXh0IiwiaGVpZ2h0Ijo0NH0seyJzaXplIjoxNCwiY29sb3IiOiIjNTI2MzgwIiwieCI6MjAsIndpZHRoIjozMDAsInkiOjcyLCJpZCI6ImxhYmVsIiwidGV4dCI6Iua8lOekuuaOp+S7tu+8jOS7heS+m+ivleeUqCIsInR5cGUiOiJ0ZXh0IiwiaGVpZ2h0IjozMn0seyJ4IjoyMCwid2lkdGgiOjMwMCwieSI6MTE2LCJpZCI6InRhc2tOYW1lIiwidGV4dCI6IuS7u+WKoeWQjeensCIsInR5cGUiOiJpbnB1dCIsImhlaWdodCI6NTR9LHsieCI6MjAsIndpZHRoIjozMDAsInkiOjE4MiwiY2hlY2tlZCI6dHJ1ZSwiaWQiOiJhbGVydHMiLCJ0ZXh0Ijoi5a6M5oiQ5ZCO5o+Q6YaSIiwidHlwZSI6InN3aXRjaCIsImhlaWdodCI6NDh9LHsieCI6MjAsIndpZHRoIjozMDAsInkiOjIzNCwiaWQiOiJrZWVwIiwidGV4dCI6IuS/neeVmeajgOa1i+e7k+aenCIsInR5cGUiOiJjaGVja2JveCIsImhlaWdodCI6NDh9LHsiYmFja2dyb3VuZCI6IiNERkU4RkIiLCJ4IjoyMCwid2lkdGgiOjMwMCwieSI6Mjg4LCJpZCI6ImxpbmUiLCJ0eXBlIjoiZGl2aWRlciIsImhlaWdodCI6OH0seyJ4IjoyMCwid2lkdGgiOjMwMCwieSI6MzA4LCJpZCI6InRocmVzaG9sZExhYmVsIiwidGV4dCI6IuivhuWIq+mYiOWAvCIsInR5cGUiOiJ0ZXh0IiwiaGVpZ2h0IjozNn0seyJ4IjoyMCwid2lkdGgiOjMwMCwieSI6MzQ4LCJpZCI6InRocmVzaG9sZCIsInR5cGUiOiJzbGlkZXIiLCJ2YWx1ZSI6NjUsImhlaWdodCI6NDZ9LHsieCI6MTYsIndpZHRoIjozMDgsInkiOjQxMiwiYWN0aW9uIjp7InR5cGUiOiJwYWdlIiwidGFyZ2V0IjoicGFnZTEifSwiaWQiOiJiYWNrIiwidGV4dCI6Iui/lOWbnummlumhtSIsInR5cGUiOiJtYXRlcmlhbEJ1dHRvbiIsInJhZGl1cyI6MTQsImhlaWdodCI6NTB9LHsiY29sb3IiOiIjMzA0MDVGIiwiYmFja2dyb3VuZCI6IiNFQUVGRjciLCJ4IjoxNiwid2lkdGgiOjMwOCwieSI6NDc0LCJhY3Rpb24iOnsidHlwZSI6ImNsb3NlIn0sImlkIjoiY2xvc2VTZXR0aW5ncyIsInRleHQiOiLlhbPpl60iLCJ0eXBlIjoiYnV0dG9uIiwicmFkaXVzIjoxNCwiaGVpZ2h0Ijo1MH1dLCJiYWNrZ3JvdW5kIjoiI0Y1RjdGQiIsIm5hbWUiOiLorr7nva4iLCJ3aWR0aCI6MzQwLCJpZCI6InBhZ2UyIiwiaGVpZ2h0Ijo1NjB9XSwidmVyc2lvbiI6Mn0=
// 编程器 → 其他 → 界面工作室，可从上面的源稿编辑并另存副本。
var panel = {
  "pages": [
    "page1",
    "page2"
  ],
  "items": [
    {
      "id": "badge",
      "text": "图色工具",
      "type": "text"
    },
    {
      "id": "title",
      "text": "图片检测",
      "type": "text"
    },
    {
      "id": "status",
      "text": "等待检测",
      "type": "text"
    },
    {
      "id": "note",
      "text": "本地模拟，不读取图片",
      "type": "text"
    },
    {
      "action": {
        "type": "setText",
        "value": "模拟完成，发现 2 个目标",
        "target": "status"
      },
      "id": "run",
      "text": "模拟检测",
      "type": "materialButton"
    },
    {
      "action": {
        "type": "page",
        "target": "page2"
      },
      "id": "settings",
      "text": "设置",
      "type": "button"
    },
    {
      "action": {"type": "close"},
      "id": "close",
      "text": "关闭",
      "type": "button"
    },
    {
      "id": "optionsTitle",
      "text": "设置",
      "type": "text"
    },
    {
      "id": "label",
      "text": "演示控件，仅供试用",
      "type": "text"
    },
    {
      "id": "taskName",
      "text": "任务名称",
      "type": "input"
    },
    {
      "id": "alerts",
      "text": "完成后提醒",
      "type": "switch"
    },
    {
      "id": "keep",
      "text": "保留检测结果",
      "type": "checkbox"
    },
    {
      "id": "thresholdLabel",
      "text": "识别阈值",
      "type": "text"
    },
    {
      "action": {
        "type": "page",
        "target": "page1"
      },
      "id": "back",
      "text": "返回首页",
      "type": "materialButton"
    },
    {
      "action": {"type": "close"},
      "id": "closeSettings",
      "text": "关闭",
      "type": "button"
    }
  ]
};
panel.xml = "<frame w=\"*\" h=\"*\"><frame w=\"*\" h=\"*\" id=\"studio_page1\" bg=\"#F5F7FB\"><frame w=\"*\" h=\"auto\"><android.widget.HorizontalScrollView w=\"auto\" h=\"auto\" layout_gravity=\"center_horizontal\"><frame w=\"340\" h=\"560\"><card w=\"308\" h=\"158\" marginLeft=\"16\" marginTop=\"16\" cardBackgroundColor=\"#173565\" cardCornerRadius=\"22dp\" cardElevation=\"0dp\" cardPreventCornerOverlap=\"false\"><frame w=\"*\" h=\"*\" id=\"studio_hero\" padding=\"18\"><text w=\"260\" h=\"24\" marginLeft=\"0\" marginTop=\"0\" id=\"studio_badge\" gravity=\"start|center_vertical\" textColor=\"#C7DAFF\" textSize=\"14sp\"/><text w=\"260\" h=\"42\" marginLeft=\"0\" marginTop=\"30\" id=\"studio_title\" gravity=\"start|center_vertical\" textColor=\"#FFFFFF\" textSize=\"28sp\" textStyle=\"bold\"/><text w=\"260\" h=\"42\" marginLeft=\"0\" marginTop=\"80\" id=\"studio_status\" gravity=\"start|center_vertical\" textColor=\"#FFFFFF\" textSize=\"16sp\"/><\/frame><\/card><text w=\"300\" h=\"40\" marginLeft=\"20\" marginTop=\"186\" id=\"studio_note\" gravity=\"start|center_vertical\" textColor=\"#526380\" textSize=\"14sp\"/><progressbar w=\"300\" h=\"18\" marginLeft=\"20\" marginTop=\"226\" id=\"studio_meter\" style=\"@style/Base.Widget.AppCompat.ProgressBar.Horizontal\" max=\"100\" progress=\"65\" progressTint=\"#2962FF\"/><com.google.android.material.button.MaterialButton w=\"308\" h=\"54\" marginLeft=\"16\" marginTop=\"266\" backgroundTint=\"#2962FF\" cornerRadius=\"16dp\" id=\"studio_run\" padding=\"0\" gravity=\"center\" textColor=\"#FFFFFF\" textSize=\"16sp\" textAllCaps=\"false\"/><card w=\"148\" h=\"50\" marginLeft=\"16\" marginTop=\"332\" cardBackgroundColor=\"#DFE8FB\" cardCornerRadius=\"14dp\" cardElevation=\"0dp\" cardPreventCornerOverlap=\"false\"><button w=\"*\" h=\"*\" bg=\"#00000000\" id=\"studio_settings\" padding=\"0\" gravity=\"center\" textColor=\"#153D83\" textSize=\"16sp\" textAllCaps=\"false\"/><\/card><card w=\"148\" h=\"50\" marginLeft=\"176\" marginTop=\"332\" cardBackgroundColor=\"#EAEFF7\" cardCornerRadius=\"14dp\" cardElevation=\"0dp\" cardPreventCornerOverlap=\"false\"><button w=\"*\" h=\"*\" bg=\"#00000000\" id=\"studio_close\" padding=\"0\" gravity=\"center\" textColor=\"#30405F\" textSize=\"16sp\" textAllCaps=\"false\"/><\/card><\/frame><\/android.widget.HorizontalScrollView><\/frame><\/frame><frame w=\"*\" h=\"*\" id=\"studio_page2\" bg=\"#F5F7FB\" visibility=\"gone\"><frame w=\"*\" h=\"auto\"><android.widget.HorizontalScrollView w=\"auto\" h=\"auto\" layout_gravity=\"center_horizontal\"><frame w=\"340\" h=\"560\"><text w=\"300\" h=\"44\" marginLeft=\"20\" marginTop=\"20\" id=\"studio_optionsTitle\" gravity=\"start|center_vertical\" textColor=\"#192333\" textSize=\"26sp\" textStyle=\"bold\"/><text w=\"300\" h=\"32\" marginLeft=\"20\" marginTop=\"72\" id=\"studio_label\" gravity=\"start|center_vertical\" textColor=\"#526380\" textSize=\"14sp\"/><input w=\"300\" h=\"54\" marginLeft=\"20\" marginTop=\"116\" id=\"studio_taskName\" gravity=\"start|center_vertical\" textColor=\"#192333\" textSize=\"16sp\" singleLine=\"true\" textColorHint=\"#192333\"/><switch w=\"300\" h=\"48\" marginLeft=\"20\" marginTop=\"182\" id=\"studio_alerts\" gravity=\"start|center_vertical\" textColor=\"#192333\" textSize=\"16sp\" checked=\"true\"/><checkbox w=\"300\" h=\"48\" marginLeft=\"20\" marginTop=\"234\" id=\"studio_keep\" gravity=\"start|center_vertical\" textColor=\"#192333\" textSize=\"16sp\" checked=\"false\"/><frame w=\"300\" h=\"8\" marginLeft=\"20\" marginTop=\"288\" bg=\"#DFE8FB\" id=\"studio_line\"/><text w=\"300\" h=\"36\" marginLeft=\"20\" marginTop=\"308\" id=\"studio_thresholdLabel\" gravity=\"start|center_vertical\" textColor=\"#192333\" textSize=\"16sp\"/><seekbar w=\"300\" h=\"46\" marginLeft=\"20\" marginTop=\"348\" id=\"studio_threshold\" max=\"100\" progress=\"65\" progressTint=\"#2962FF\"/><com.google.android.material.button.MaterialButton w=\"308\" h=\"50\" marginLeft=\"16\" marginTop=\"412\" backgroundTint=\"#2962FF\" cornerRadius=\"14dp\" id=\"studio_back\" padding=\"0\" gravity=\"center\" textColor=\"#FFFFFF\" textSize=\"16sp\" textAllCaps=\"false\"/><card w=\"308\" h=\"50\" marginLeft=\"16\" marginTop=\"474\" cardBackgroundColor=\"#EAEFF7\" cardCornerRadius=\"14dp\" cardElevation=\"0dp\" cardPreventCornerOverlap=\"false\"><button w=\"*\" h=\"*\" bg=\"#00000000\" id=\"studio_closeSettings\" padding=\"0\" gravity=\"center\" textColor=\"#30405F\" textSize=\"16sp\" textAllCaps=\"false\"/><\/card><\/frame><\/android.widget.HorizontalScrollView><\/frame><\/frame><\/frame>";

// 仅绑定本地数据。切换页面只改变可见性，保留输入、勾选和滚动位置。
function bindStudio(find, listen, close) {
    function show(id) {
        panel.active = id;
        panel.pages.forEach(function (page) {
            find("studio_" + page).setVisibility(id === page ? 0 : 8);
        });
    }
    panel.items.forEach(function (item) {
        var view = find("studio_" + item.id);
        if (item.type === "input") {
            view.setHint(item.text);
            if (typeof item.value === "string") view.setText(item.value);
        } else if (item.type === "image") {
            var src = item.text;
            if (src) try {
                if (src.charAt(0) === "/") view.setSource("file://" + src);
                else if (/^[A-Za-z_][A-Za-z0-9_]*$/.test(src)) {
                    var ctx = view.getContext(), res = ctx.getResources();
                    var rid = res.getIdentifier(src, "drawable", ctx.getPackageName())
                        || res.getIdentifier(src, "mipmap", ctx.getPackageName());
                    if (rid) view.setImageResource(rid);
                    else if (src === "ic_launcher") view.setImageResource(ctx.getApplicationInfo().icon);
                    else console.warn("未找到本地图片：" + item.id);
                }
            } catch (error) { console.warn("本地图片读取失败：" + item.id); }
        } else if (/^(text|button|materialButton|fab|switch|checkbox)$/.test(item.type)) view.setText(item.text);
        var action = item.action;
        if (!action || item.hidden) return;
        function click() {
            if (action.type === "close") close();
            else if (action.type === "page") show(action.target);
            else if (action.type === "setText") {
                find("studio_" + action.target).setText(action.value);
                panel.items.forEach(function (target) {
                    if (target.id === action.target) target.text = action.value;
                });
            }
        }
        listen(view, click);
        if (item.tapId) listen(find("studio_" + item.tapId), click);
    });
    if (panel.active) show(panel.active);
}

require("rhino").install();
const ui = require("ui");
class StudioPages extends ui.Activity {
    get layoutXml() { return panel.xml; }
    onContentViewSet(root) {
        const token = this.current = {};
        const close = () => {
            if (this.current !== token) return;
            this.current = null;
            ui.close();
        };
        const apply = task => ui.runOnUiThread(() => {
            if (this.current === token) task();
        }).catch(error => {
            if (this.current !== token) return;
            console.error("[界面工作室] " + String(error));
            close();
        });
        apply(() => bindStudio(
            id => root.binding[id],
            (view, click) => view.setOnClickListener(() => apply(click)),
            close
        ));
    }
    onDestroy() { this.current = null; }
}
ui.setMainActivity(StudioPages, {hostResourcesOnly: true});
