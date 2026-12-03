"rhino";
if (!requestScreenCapture()) {
    toastLog("需要手动授予截图权限");
    exit();
}
console.show();
events.observeTouch();
events.setTouchEventTimeout(150);
events.on("touch", function(point) {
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
});
