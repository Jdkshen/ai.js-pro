"ui quickjs";
// @aijs-studio-v1 eyJyb290Ijp7InBhZGRpbmciOjE2LCJjaGlsZHJlbiI6W3siaWQiOiJzdGF0dXMiLCJ0ZXh0Ijoi562J5b6F5qOA5rWLIiwidHlwZSI6InRleHQifSx7ImlkIjoic2ltdWxhdGUiLCJ0ZXh0Ijoi5qih5ouf5qOA5rWLIiwidHlwZSI6ImJ1dHRvbiJ9LHsiaWQiOiJjbG9zZSIsInRleHQiOiLlhbPpl60iLCJ0eXBlIjoiYnV0dG9uIn1dLCJ0eXBlIjoidmVydGljYWwifSwidmVyc2lvbiI6MSwiYWN0aW9ucyI6W3sic291cmNlIjoic2ltdWxhdGUiLCJldmVudCI6ImNsaWNrIiwidHlwZSI6InNldFRleHQiLCJ2YWx1ZSI6IuaooeaLn+WujOaIkO+8jOWPkeeOsCAyIOS4quebruaghyIsInRhcmdldCI6InN0YXR1cyJ9LHsic291cmNlIjoiY2xvc2UiLCJldmVudCI6ImNsaWNrIiwidHlwZSI6ImNsb3NlIn1dfQ==
// 编程器 → 其他 → 界面工作室，可从上面的源稿编辑并另存副本。
var panel = {
  "items": [
    {
      "id": "studio_status",
      "text": "等待检测"
    },
    {
      "id": "studio_simulate",
      "text": "模拟检测"
    },
    {
      "id": "studio_close",
      "text": "关闭"
    }
  ],
  "actions": [
    {
      "source": "studio_simulate",
      "type": "setText",
      "value": "模拟完成，发现 2 个目标",
      "target": "studio_status"
    },
    {
      "source": "studio_close",
      "type": "close"
    }
  ]
};
panel.xml = "<scroll w=\"*\" h=\"*\"><vertical w=\"*\" h=\"auto\" padding=\"16\"><text id=\"studio_status\" w=\"*\"/><button textAllCaps=\"false\" id=\"studio_simulate\" w=\"*\"/><button textAllCaps=\"false\" id=\"studio_close\" w=\"*\"/><\/vertical><\/scroll>";

// Rhino 和 QuickJS 共用 UI Activity，无需悬浮窗权限。
ui.layout(panel.xml);
panel.items.forEach(function (item) {
    ui.findView(item.id).setTextKeepState(item.text);
});
panel.actions.forEach(function (action) {
    ui.findView(action.source).on("click", function () {
        if (action.type === "close") {
            ui.finish();
            return;
        }
        ui.findView(action.target).setTextKeepState(action.value);
    });
});
