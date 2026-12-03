"rhino";
var superMario = images.read("./super_mario.jpg");
var mario = images.read("./mario.png");
try {
    if (!superMario || !mario) throw new Error("缺少找图素材，请从示例目录运行");
    var point = images.findImage(superMario, mario);
    toastLog(point ? "马里奥位置 (" + point.x + ", " + point.y + ")" : "没有找到马里奥");
} finally {
    if (superMario) superMario.recycle();
    if (mario) mario.recycle();
}
