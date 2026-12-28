"rhino";
// 真实触摸监听依赖 Root 的 getevent 权限，ADB 模拟点按不会产生触摸设备事件。
if (!requestScreenCapture()) {
    toastLog("需要手动授予截图权限");
    exit();
}
// 结束示例时同时释放录屏通道。
events.on("exit", function () { images.stopScreenCapture(); });
if ($plugins.getDisplayInfo()) {
    // 物理触摸监听拿不到虚拟屏的坐标。只在这块屏幕覆盖透明取色层，15 秒后移除。
    // 手指回调只记录最新位置，截图和取色在脚本线程完成。
    toastLog("请在虚拟屏内滑动取色，15 秒后停止。取色期间触摸不会传到下方应用。");
    var pad = floaty.rawWindow('<frame id="area" bg="#00000000"/>');
    pad.setSize(-1, -1);
    var latest = new java.util.concurrent.atomic.AtomicReference();
    ui.run(function () {
        pad.area.setOnTouchListener(function (view, event) {
            latest.set({x: event.getRawX(), y: event.getRawY()});
            return true;
        });
    });
    var timer = setInterval(function () {
        var point = latest.getAndSet(null);
        if (point) sample(point);
    }, 150);
    setTimeout(function () {
        clearInterval(timer);
        pad.close();
        images.stopScreenCapture();
    }, 15000);
} else {
    console.show();
    events.observeTouch();
    var waitingForTouch = setTimeout(function () {
        toastLog("15 秒内未收到触摸事件，请确认设备支持 Root 触摸监听并实际触屏。已停止截图。");
        images.stopScreenCapture();
        exit();
    }, 15000);
    events.setTouchEventTimeout(150);
    events.on("touch", sample);
}
function sample(point) {
    if (waitingForTouch != null) clearTimeout(waitingForTouch);
    var image = captureScreen();
    if (!image) return;
    try {
        var x = Math.floor(point.x);
        var y = Math.floor(point.y);
        if (x < 0 || y < 0 || x >= image.width || y >= image.height) return;
        var color = colors.toString(images.pixel(image, x, y));
        log("(" + x + ", " + y + ") " + color);
    } finally {
        image.recycle();
    }
}
