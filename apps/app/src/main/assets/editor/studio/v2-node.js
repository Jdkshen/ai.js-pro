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
