"rhino";
// 绘制一块纯色，再查找第一个完全相同的像素。
var canvas = new Canvas(64, 48);
canvas.drawColor(colors.parseColor("#f8fafc"));
var paint = new Paint();
paint.setColor(colors.parseColor("#006699"));
canvas.drawRect(12, 8, 24, 20, paint);

var image = canvas.toImage();
try {
    var point = images.findColorEquals(image, "#006699");
    if (!point) throw new Error("未找到示例色块");
    toastLog("精确找色命中 (" + point.x + ", " + point.y + ")");
} finally {
    image.recycle();
}
