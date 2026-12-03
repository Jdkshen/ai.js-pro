"rhino";
if (!requestScreenCapture({async: true})) {
    toastLog("需要手动授予截图权限");
    exit();
}

var frames = 0;
var deadline = setTimeout(function () {
    images.stopScreenCapture();
    toastLog("已处理 " + frames + " 帧，异步截图结束");
    exit();
}, 8000);

images.on("screen_capture", function (frame) {
    try {
        if (frames >= 3) return;
        var point = images.findColor(frame, "#63a712");
        log("第 " + (++frames) + " 帧的颜色位置", point);
    } finally {
        frame.recycle();
    }

    if (frames === 3) {
        clearTimeout(deadline);
        images.stopScreenCapture();
    }
});
