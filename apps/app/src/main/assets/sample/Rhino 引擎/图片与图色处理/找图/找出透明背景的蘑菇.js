"rhino";
var superMario = images.read("./super_mario.jpg");
var mushroom = images.read("./mushroom.png");
try {
    if (!superMario || !mushroom) throw new Error("缺少找图素材，请从示例目录运行");
    // 掩膜让透明背景不参与模板比较。
    var results = images.matchTemplate(superMario, mushroom, {
        transparentMask: true,
        max: 1
    }).matches;
    var match = results[0];
    toastLog(match ? "蘑菇位置 (" + match.point.x + ", " + match.point.y + ")" : "没有找到蘑菇");
} finally {
    if (superMario) superMario.recycle();
    if (mushroom) mushroom.recycle();
}
