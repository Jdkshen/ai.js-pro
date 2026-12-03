"nodejs";
// AI.js Pro：新建 Node.js 脚本，粘贴运行。只计算开局一步，不操作棋盘。
const position = "position startpos"; // 实战追加从开局开始的全部 moves
(async () => {
    const xq = await require("plugins").load("com.jdkshen.xiangqi.plugin");
    // threads: "auto" 按电池温度选 3/2/1（未知 2），每次算棋前复查；也可写固定数字。
    const engine = xq.engine.createUci({ threads: "auto", hashMb: 64, style: "balanced", drawPolicy: "avoid" });
    try {
        const started = await engine.start();
        if (!started.ok) throw new Error(started.error);
        console.log("线程 " + engine.status().threads + "（" + engine.thermalThreads().tier + "）");
        const result = await engine.analyzePosition(position, { movetime: 1000, multiPv: 1 });
        if (result.gameOver) console.log("对局结束：" + result.outcome);
        else if (result.thermalPaused) console.log("温控暂停，请等待降温后再算");
        else if (!result.ok) throw new Error(result.error);
        else console.log("着法 " + result.move + "，深度 " + result.depth);
    } finally {
        await engine.quit();
    }
})().catch(error => { console.error(error.stack || String(error)); process.exitCode = 1; });
