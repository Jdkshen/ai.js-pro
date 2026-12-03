"nodejs";
// AI.js Pro on K40. Private test samples affect only our child processes.
const assert = require("assert"), fs = require("fs"), path = require("path");
const { spawn } = require("child_process");
const FEN = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1";
const delay = ms => new Promise(resolve => setTimeout(resolve, ms));

(async () => {
    const xq = await require("plugins").load("com.jdkshen.xiangqi.plugin");
    assert.strictEqual(xq.version, "1.1.9");
    const descriptor = xq.engine.uciInfo();
    const source = process.env.XIANGQI_THERMAL_SOURCE;
    assert(source && descriptor.thermal.batteryBridge.ready);
    const summary = { version: xq.version, realBatteryC: descriptor.thermal.batteryBridge.batteryC,
        injectedSamples: true, uiInput: false, checks: [] };
    let engine = xq.engine.createUci({ threads: "auto", hashMb: 64, contempt: 0 });
    const sample = path.join(path.dirname(source), "reliability-test-" + Date.now() + ".v1");
    try {
        assert((await engine.start()).ok);
        let finished = false;
        const search = engine.analyze(FEN, { movetime: 3000 }).then(r => { finished = true; return r; });
        const limit = Date.now() + 5000;
        while (engine.status().phase !== "thinking" && Date.now() < limit) await delay(10);
        assert.strictEqual(engine.status().phase, "thinking");
        const id = engine.status().id, started = Date.now();
        const queries = await Promise.all([engine.thermal(1000), engine.thermal(1000), engine.thermal(1000)]);
        summary.foregroundQueryMs = Date.now() - started;
        assert(queries.every(r => r.ok && r.thermal.active));
        assert.strictEqual(finished, false);
        assert.strictEqual(engine.status().id, id);
        await engine.stop(); assert((await search).ok);
        summary.checks.push("thermal returns while foreground search is active; same search id preserved");
        assert((await engine.beginPonder(FEN)).ok);
        const ponderId = engine.status().id;
        const state = await engine.thermal();
        assert(state.ok && state.thermal.active && state.thermal.pondering);
        assert.strictEqual(engine.status().phase, "pondering");
        assert.strictEqual(engine.status().id, ponderId);
        assert((await engine.finishPonder(200)).ok);
        summary.checks.push("ponder query leaves search running; ponderhit still returns a move");
        await engine.quit();

        const uid = Number($autojs.java.findClass("android.os.Process").myUid());
        const clock = $autojs.java.findClass("android.os.SystemClock");
        function write(tenths, ageMs) {
            const now = Number(clock.uptimeMillis());
            fs.writeFileSync(sample, "XQTHERMAL1 " + uid + " " + (now - (ageMs || 0)) + " " + tenths + "\n", {mode: 0o600});
            fs.chmodSync(sample, 0o600);
        }
        function controlled() {
            return xq.engine.createUci({ threads: "auto", hashMb: 64, contempt: 0,
                spawn(binary, args, options) {
                    return spawn(binary, args, Object.assign({}, options, {
                        env: Object.assign({}, process.env, { XIANGQI_THERMAL_SOURCE: sample })
                    }));
                } });
        }
        assert(summary.realBatteryC < 40, "unknown-tier check requires real battery below 40C");
        write(350, 20000); engine = controlled(); assert((await engine.start()).ok);
        const unknown = await engine.thermal();
        assert(unknown.ok && unknown.thermal.level === "unknown" && unknown.thermal.rank === 0);
        const result = await engine.analyze(FEN, {movetime: 200});
        assert(result.ok); assert.strictEqual(engine.status().threads, 2);
        assert.strictEqual(engine.thermalThreads().tier, "unknown");
        summary.unknown = { native: unknown.thermal, requestedThreads: engine.status().threads,
            tier: engine.thermalThreads().tier };
        summary.checks.push("native unknown/rank0 overrides cool real battery; auto requests two threads");
        await engine.quit();

        write(437); engine = controlled(); assert((await engine.start()).ok);
        assert((await engine.analyze(FEN, {movetime: 200})).ok);
        assert.strictEqual(engine.status().threads, 1);
        write(350); await delay(5500);
        const recovery = await engine.thermal();
        assert(recovery.ok && recovery.thermal.rank === 2);
        assert((await engine.analyze(FEN, {movetime: 200})).ok);
        assert.strictEqual(engine.status().threads, 1);
        summary.recovery = { native: recovery.thermal, requestedThreads: engine.status().threads };
        summary.checks.push("own native hot recovery keeps one thread after test sample cools");
        assert.strictEqual(process.env.XIANGQI_THERMAL_SOURCE, source);
        summary.checks.push("real battery source and parent environment unchanged");
        summary.ok = true;
        console.log("THERMAL-RELIABILITY " + JSON.stringify(summary));
    } finally {
        await engine.quit();
        if (fs.existsSync(sample)) fs.unlinkSync(sample);
    }
})().catch(error => { console.error(error.stack || String(error)); process.exitCode = 1; });
