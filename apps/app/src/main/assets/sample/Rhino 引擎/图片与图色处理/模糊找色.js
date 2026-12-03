"rhino";
// 示例色块的红色通道与查询色相差 2，阈值为 3 时可以命中。
var canvas = new Canvas(64, 48);
canvas.drawColor(colors.parseColor("#f8fafc"));
var paint = new Paint();
paint.setColor(colors.parseColor("#9766ff"));
canvas.drawRect(12, 8, 24, 20, paint);

var image = canvas.toImage();
try {
    var point = images.findColor(image, "#9966ff", {threshold: 3});
    if (!point) throw new Error("未找到阈值范围内的示例色块");
    toastLog("模糊找色命中 (" + point.x + ", " + point.y + ")");
} finally {
    image.recycle();
}
