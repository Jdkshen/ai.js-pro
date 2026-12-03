"quickjs";
// AI.js Pro：新建 QuickJS 脚本，粘贴运行。只计算开局一步，不操作棋盘。
var xq = $plugins.load("com.jdkshen.xiangqi.plugin");
var position = "position startpos"; // 实战追加从开局开始的全部 moves
try {
    // threads: "auto" 按电池温度选 3/2/1（未知 2），每次算棋前复查；也可写固定数字。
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
