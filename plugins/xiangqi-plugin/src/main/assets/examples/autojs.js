// Auto.js Pro：新建普通 JavaScript 脚本，粘贴运行。只计算开局一步，不操作棋盘。
// 使用 Rhino 同步接口，不添加 "quickjs" 或 "nodejs" 指令。
var xq = plugins.load("com.jdkshen.xiangqi.plugin");
var position = "position startpos"; // 实战追加从开局开始的全部 moves
try {
    // 普通脚本在工作线程运行；UI 脚本请用 threads.start 包裹整个计算过程。
    var started = xq.engine.start({ threads: "auto", hashMb: 64, style: "balanced", drawPolicy: "avoid" });
    if (!started.ok) throw new Error(started.error);
    log("线程 " + started.threads + "（" + started.thermal.tier + "）");
    var result = xq.engine.analyzePosition(position, 1000, 8000, 1, 0);
    if (result.gameOver) log("对局结束：" + result.outcome);
    else if (result.thermalPaused) log("温控暂停，请等待降温后再算");
    else if (!result.ok) throw new Error(result.error);
    else log("着法 " + result.move + "，深度 " + result.depth);
} finally {
    xq.engine.quit();
}
