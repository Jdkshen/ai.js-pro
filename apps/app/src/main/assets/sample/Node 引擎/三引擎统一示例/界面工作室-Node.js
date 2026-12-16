"ui nodejs";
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

require("rhino").install();
const ui = require("ui");
class StudioPanel extends ui.Activity {
    get layoutXml() { return panel.xml; }
    onContentViewSet(root) {
        const binding = root.binding;
        const token = this.current = {};
        const apply = task => ui.runOnUiThread(() => {
            if (this.current === token) task();
        }).catch(error => {
            if (this.current !== token) return;
            console.error("[界面工作室] " + String(error));
            this.current = null;
            ui.close();
        });
        apply(() => {
            // Node UI 的宿主可透明，给整页铺上当前主题的底色。
            const dark = (root.getResources().getConfiguration().uiMode & 0x30) === 0x20;
            root.setBackgroundColor(panel.background ? (0xff000000 | parseInt(panel.background.slice(1), 16)) : (dark ? 0xff151620 : 0xfff5f5fb) | 0);
            for (const item of panel.items) binding[item.id].setText(item.text);
            for (const action of panel.actions) {
                binding[action.source].setOnClickListener(() => {
                    if (this.current !== token) return;
                    if (action.type === "close") {
                        this.current = null;
                        ui.close();
                        return;
                    }
                    apply(() => {
                        binding[action.target].setText(action.value);
                        panel.items.find(item => item.id === action.target).text = action.value;
                    });
                });
            }
        });
    }
    onDestroy() { this.current = null; }
}
ui.setMainActivity(StudioPanel, {hostResourcesOnly: true});
