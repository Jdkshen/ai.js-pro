"rhino";
// 本例会打开 QQ，截图只用于本地找色，不写入文件。
if (!requestScreenCapture()) {
    toastLog("已取消截图");
    exit();
}
var img = null;
try {
    if (!launchApp("QQ")) throw new Error("无法启动 QQ，请检查是否已安装");
    sleep(2000);
    img = captureScreen();
    if (!img) throw new Error("截图没有返回画面");
    var point = findColor(img, "#f64d30");
    toastLog(point ? "x = " + point.x + ", y = " + point.y : "没有找到");
} finally {
    try { if (img) img.recycle(); }
    finally { images.stopScreenCapture(); }
}
