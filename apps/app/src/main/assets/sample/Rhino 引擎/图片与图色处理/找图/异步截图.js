"rhino";
// 录屏使用 screen_capture 事件。虚拟屏只支持同步取帧，改为定时读取并复用同一处理函数。
var target = $plugins.getDisplayInfo();
if (!requestScreenCapture({ async: !target })) {
    toastLog("请求截图失败");
    exit();
}

var frames = 0;
var pending = null;
var deadline = setTimeout(function () {
    stopCapture();
    toastLog("已处理 " + frames + " 帧，异步截图结束");
    exit();
}, 8000);

function stopCapture() {
    clearTimeout(deadline);
    if (pending != null) clearTimeout(pending);
    images.stopScreenCapture();
}

function onFrame(frame) {
    try {
        if (frames >= 3) return;
        var point = images.findColor(frame, "#63a712");
        log("第 " + (++frames) + " 帧的颜色位置", point);
    } finally {
        frame.recycle();
    }
    if (frames === 3) stopCapture();
}

if (target) {
    log("虚拟屏按间隔读取三次，静止画面可能复用同一帧");
    var readNext = function () {
        pending = null;
        try {
            onFrame(images.captureScreen());
            if (frames < 3) pending = setTimeout(readNext, 250);
        } catch (error) {
            stopCapture();
            throw error;
        }
    };
    readNext();
} else {
    images.on("screen_capture", onFrame);
}
