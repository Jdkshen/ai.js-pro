"nodejs";
const assert = require("assert"), fs = require("fs"), crypto = require("crypto");
const FEN = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1";
(async () => {
    const xq = await require("plugins").load("com.jdkshen.xiangqi.plugin");
    assert.strictEqual(xq.version, "1.2.0");
    const result = { version: xq.version, native: xq.engine.nativeInfo(), uiInput: false, variants: [] };
    // PC runner optionally replaces this marker with the packaged client hash.
    const expectedHash = "CLIENT_HASH";
    if (expectedHash !== "CLIENT_" + "HASH") assert.strictEqual(crypto.createHash("sha256")
        .update(fs.readFileSync(xq.paths.scriptDir + "/uci-client.js")).digest("hex"), expectedHash);
    for (const compatible of [false, true]) {
        const engine = xq.engine.createUci({ threads: "auto", hashMb: 64, contempt: 0, compatible });
        try {
            assert((await engine.start()).ok);
            const row = { compatible, searches: [] };
            for (const black of [false, true]) {
                const clock = black ? {wtime:60000,btime:1000} : {wtime:1000,btime:60000};
                const started = Date.now();
                const r = await engine.analyze(black ? FEN.replace(" w ", " b ") : FEN,
                    { clock, moveOverheadMs:100, timeoutMs:5000 });
                assert(r.ok, JSON.stringify(r)); assert.strictEqual(r.timeControl.mode,"clock");
                row.searches.push({black,clock,elapsedMs:Date.now()-started,move:r.move,threads:r.threads});
            }
            const command = "position fen " + FEN + " moves h2e2 h7e7";
            const history = await engine.analyze(FEN, {positionCommand:command,
                clock:{wtime:6000,btime:6000,winc:50,binc:50,movestogo:20},timeoutMs:5000});
            assert(history.ok);assert.strictEqual(history.positionPlies,2);
            row.historyMove=history.move;
            assert.strictEqual((await engine.analyze(FEN,{clock:{wtime:1000,btime:1000},movetime:100})).ok,false);
            const fixed=await engine.analyze(FEN,{movetime:200,timeoutMs:5000});assert(fixed.ok);
            assert.strictEqual(fixed.timeControl,undefined);row.fixedMove=fixed.move;
            assert((await engine.thermal()).ok);
            result.variants.push(row);
        } finally { await engine.quit(); }
    }
    // A configured per-session watchdog also applies to clock searches.
    const bounded=xq.engine.createUci({threads:1,hashMb:64,contempt:0,analyzeTimeout:50});
    try {
        assert((await bounded.start()).ok);
        const r=await bounded.analyze(FEN,{clock:{wtime:600000,btime:600000}});
        assert.strictEqual(r.ok,false);assert.match(r.error,/50ms/);
        assert.strictEqual(bounded.status().running,false);
        assert((await bounded.start()).ok);
        assert((await bounded.analyze(FEN,{movetime:100,timeoutMs:5000})).ok);
        result.watchdogAndRestart=true;
    } finally {await bounded.quit();}
    result.ok=true;
    console.log("CLOCK-NODE "+JSON.stringify(result));
})().catch(error=>{console.error(error.stack||String(error));process.exitCode=1;});
