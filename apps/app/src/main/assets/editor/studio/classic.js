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
