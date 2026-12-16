ui.layout(panel.xml);
bindStudio(function (id) { return ui.findView(id); },
    function (view, click) { view.on("click", click); },
    function () { ui.finish(); });
