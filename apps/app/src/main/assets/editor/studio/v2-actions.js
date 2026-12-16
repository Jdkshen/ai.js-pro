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
