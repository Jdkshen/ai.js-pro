"rhino";
var target = $plugins.getDisplayInfo();
if (target) {
    // Android 的物理触摸监听没有虚拟屏坐标。只监听本屏示例自己的触摸板。
    var pad = floaty.rawWindow(
        '<frame><text id="area" text="虚拟屏触摸板 · 在这里滑动，15 秒后关闭" gravity="center"' +
        ' bg="#DD1D3557" textColor="#FFFFFF" padding="12"/></frame>'
    );
    pad.setPosition(Math.floor(target.width / 10), Math.floor(target.height / 4));
    pad.setSize(Math.floor(target.width * 0.8), Math.floor(target.height / 2));
    var lastMove = 0;
    ui.run(function () {
        pad.area.setOnTouchListener(function (view, event) {
            var now = Date.now();
            if (event.getAction() !== 2 || now - lastMove >= 30) {
                lastMove = now;
                log("虚拟屏 " + target.displayId + " · (" + event.getRawX() + ", " + event.getRawY() + ")");
            }
            return true;
        });
    });
    setTimeout(function () { pad.close(); }, 15000);
} else {
    events.observeTouch();

    events.setTouchEventTimeout(30);

    toast("请在日志中查看触摸的点的坐标");

    events.on("touch", function(point) {
        log(point);
    });
}
