"rhino";
var superMario = images.read("./super_mario.jpg");
var block = images.read("./block.png");
try {
    if (!superMario || !block) throw new Error("缺少找图素材，请从示例目录运行");
    var matches = images.matchTemplate(superMario, block, {threshold: 0.8}).matches;
    matches.forEach(function (match) {
        log("(" + match.point.x + ", " + match.point.y + ")，相似度 " + match.similarity);
    });
    toastLog("找到 " + matches.length + " 个问号方块");
} finally {
    if (superMario) superMario.recycle();
    if (block) block.recycle();
}
