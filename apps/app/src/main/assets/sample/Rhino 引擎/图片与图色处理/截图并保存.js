"rhino";
if (!requestScreenCapture()) {
    toast("请求截图失败");
    exit();
}
var img = captureScreen();
if (!img) throw new Error("截图没有返回画面");
try {
    var path = files.path("./capture.png");
    if (!images.save(img, path, "png")) throw new Error("无法保存截图");
    toastLog("截图已保存到 " + path);
} finally {
    img.recycle();
}
