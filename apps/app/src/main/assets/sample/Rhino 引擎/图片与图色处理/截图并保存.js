"rhino";
if (!requestScreenCapture()) {
    toast("请求截图失败");
    exit();
}
var img = null;
try {
    // 等系统授权框退场，避免将确认框保存到 PNG。
    if (!$plugins.getDisplayInfo()) sleep(550);
    img = images.captureScreen({ fresh: true, timeout: 200 });
    if (!img) throw new Error("截图没有返回画面");
    var path = files.path("./capture-" + Date.now() + ".png");
    if (!images.save(img, path, "png")) throw new Error("无法保存截图");
    toastLog("截图已保存到 " + path);
} finally {
    try { if (img) img.recycle(); }
    finally { images.stopScreenCapture(); }
}
