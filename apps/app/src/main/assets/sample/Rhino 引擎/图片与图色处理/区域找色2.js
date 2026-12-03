"rhino";
// region 和 threshold 可以一起传给 findColor。
var canvas = new Canvas(64, 48);
canvas.drawColor(colors.parseColor("#f8fafc"));
var paint = new Paint();
paint.setColor(colors.parseColor("#fd00cc"));
canvas.drawRect(4, 4, 12, 12, paint);
canvas.drawRect(32, 24, 40, 32, paint);

var image = canvas.toImage();
try {
    var point = images.findColor(image, "#ff00cc", {
        region: [24, 16, 32, 24],
        threshold: 3
    });
    if (!point) throw new Error("指定区域内未找到近似颜色的示例色块");
    toastLog("区域模糊找色命中 (" + point.x + ", " + point.y + ")");
} finally {
    image.recycle();
}
