"rhino";
// 将本地模板绘入较大的场景，演示在全分辨率图像中定位目标。
var template = images.read("./hellokitty.jpg");
if (!template) throw new Error("缺少 hellokitty.jpg，请从找图示例目录运行");

var scene = null;
var objectFeatures = null;
var sceneFeatures = null;
try {
    var bitmap = template.getBitmap();
    var canvas = new Canvas(template.width + 160, template.height + 120);
    canvas.setDensity(bitmap.getDensity());
    canvas.drawColor(colors.parseColor("#eef2f7"));
    canvas.drawBitmap(bitmap, 80, 60, null);
    scene = canvas.toImage();
    var startedAt = Date.now();
    objectFeatures = images.detectAndComputeFeatures(template, {scale: 1});
    sceneFeatures = images.detectAndComputeFeatures(scene, {scale: 1});

    var output = files.path("./matches.jpg");
    var result = images.matchFeatures(sceneFeatures, objectFeatures, {drawMatches: output});
    if (!result || !result.center) throw new Error("示例场景没有匹配到模板");
    toastLog("特征匹配完成，耗时 " + (Date.now() - startedAt) + " ms");
    log("中心点 (" + result.center.x + ", " + result.center.y + ")");
    log("匹配图已输出到 " + output);
} finally {
    if (sceneFeatures) sceneFeatures.recycle();
    if (objectFeatures) objectFeatures.recycle();
    if (scene) scene.recycle();
    template.recycle();
}
