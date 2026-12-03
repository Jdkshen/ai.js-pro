"rhino";
// 同色的两个色块分别在区域内外，findColorInRegion 只搜索指定矩形。
var canvas = new Canvas(64, 48);
canvas.drawColor(colors.parseColor("#f8fafc"));
var paint = new Paint();
paint.setColor(colors.parseColor("#75438a"));
canvas.drawRect(4, 4, 12, 12, paint);
canvas.drawRect(32, 24, 40, 32, paint);

var image = canvas.toImage();
try {
    // 区域参数依次是左边、顶部、宽、高。
    var point = images.findColorInRegion(image, "#75438a", 24, 16, 32, 24, 0);
    if (!point) throw new Error("指定区域内未找到示例色块");
    toastLog("区域找色命中 (" + point.x + ", " + point.y + ")");
} finally {
    image.recycle();
}
