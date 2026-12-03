"nodejs";
// 启动子 Node 引擎，验证 arguments，通过临时文件传回结果。
const engines = require('engines');
const fs = require('fs');
const path = require('path');
const { delay } = require('lang');

async function main() {
    const work = fs.mkdtempSync(path.join(__dirname, '.aijs-child-'));
    const child = path.join(work, 'child.node.js');
    const result = path.join(work, 'result.json');
    let execution, finished = false;
    try {
        fs.writeFileSync(child, [
            '"nodejs";',
            'const fs = require("fs");',
            'const path = require("path");',
            'const engine = require("engines").myEngine();',
            'const target = path.join(__dirname, "result.json");',
            'fs.writeFileSync(target + ".tmp", JSON.stringify({args: engine.execArgv, engineId: engine.id}));',
            'fs.renameSync(target + ".tmp", target);'
        ].join('\n'), 'utf8');

        execution = engines.execScriptFile(child, { arguments: { from: 'Node示例', n: 7 } });
        const started = Date.now();
        while (!fs.existsSync(result) && Date.now() - started < 10000) await delay(100);
        if (!fs.existsSync(result)) throw new Error('等待子引擎结果超过 10 秒');
        const data = JSON.parse(fs.readFileSync(result, 'utf8'));
        finished = true;
        if (data.args.from !== 'Node示例' || data.args.n !== 7) {
            throw new Error('子引擎收到的参数不一致：' + JSON.stringify(data.args));
        }
        console.log(JSON.stringify({ ok: true, api: 'engines.execScriptFile', executionId: execution.id, child: data }));
    } finally {
        if (execution && !finished) {
            try { execution.forceStop(); } catch (error) { console.warn('停止子引擎：', String(error)); }
        }
        for (const file of [child, result, result + '.tmp']) {
            if (fs.existsSync(file)) fs.unlinkSync(file);
        }
        fs.rmdirSync(work);
    }
}

main().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
