"rhino";
var x = 8;
var y = 6;
var canvas = new Canvas(16, 12);
canvas.drawColor(colors.parseColor("#73bdb6"));
var image = canvas.toImage();

try {
    var color = images.pixel(image, x, y);
    log("(" + x + ", " + y + ") " + colors.toString(color));
    log("R = " + colors.red(color) + ", G = " + colors.green(color) + ", B = " + colors.blue(color));
    // 对同一张图做取色和判色，避免截屏间画面变化。
    var matched = images.detectsColor(image, "#74bdb7", x, y, 3, "rgb");
    if (!matched) throw new Error("相近的示例颜色未通过检测");
    toastLog("相近颜色检测通过");
} finally {
    image.recycle();
}
