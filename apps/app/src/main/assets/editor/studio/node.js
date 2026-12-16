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
