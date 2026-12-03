"nodejs";
"use strict";
// Run inside the Android host. Does not capture the screen or send UI input.
const assert = require("assert");
const { spawn } = require("child_process");
const FEN = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1";

function session(binary, options) {
    const child = spawn(binary, [], Object.assign({ stdio: ["pipe", "pipe", "pipe"] }, options || {}));
    let tail = "", ended = false, messages = [], waiters = [], errors = "", history = [];
    child.stdout.on("data", chunk => {
        tail += String(chunk);
        const lines = tail.split(/\r?\n/); tail = lines.pop();
        for (const line of lines) {
            history.push(line); if (history.length > 4096) history.shift();
            const i = waiters.findIndex(w => w.test(line));
            if (i >= 0) { const w = waiters.splice(i, 1)[0]; clearTimeout(w.timer); w.resolve(line); }
            else messages.push(line);
        }
    });
    child.stderr.on("data", chunk => { errors = (errors + String(chunk)).slice(-4000); });
    child.on("error", e => {
        ended = true;
        for (const w of waiters.splice(0)) { clearTimeout(w.timer); w.reject(e); }
    });
    child.on("exit", code => {
        ended = true;
        for (const w of waiters.splice(0)) { clearTimeout(w.timer); w.reject(new Error("engine exit " + code + " " + errors)); }
    });
    function wait(test, ms = 5000) {
        const i = messages.findIndex(test);
        if (i >= 0) return Promise.resolve(messages.splice(i, 1)[0]);
        if (ended) return Promise.reject(new Error("engine already exited: " + errors));
        return new Promise((resolve, reject) => {
            const w = { test, resolve, reject };
            w.timer = setTimeout(() => { waiters = waiters.filter(x => x !== w); reject(new Error("engine response timeout: " + errors)); }, ms);
            waiters.push(w);
        });
    }
    function send(line) { child.stdin.write(line + "\n"); }
    async function command(line, test, ms) { const reply = wait(test, ms); send(line); return await reply; }
    async function thermal() {
        const line = await command("thermal", l => l.startsWith("info string thermal {"));
        return JSON.parse(line.slice("info string thermal ".length));
    }
    return { child, send, wait, command, thermal, drainRaw() { const raw = history.join("\n"); history = []; return raw; }, async close() {
        if (ended) return;
        const exit = new Promise(resolve => child.once("exit", resolve));
        send("stop"); send("quit");
        const timer = setTimeout(() => child.kill("SIGKILL"), 2000);
        try { await exit; } finally { clearTimeout(timer); }
    } };
}


(async function () {
    const fs = require("fs"), path = require("path");
    const plugin = await (globalThis.$plugins || require("plugins")).load("com.jdkshen.xiangqi.plugin");
    assert.strictEqual(plugin.version, "1.1.5");
    const info = await plugin.engine.uciInfo(), bridge = info.thermal.batteryBridge;
    assert.ok(info.thermal.nativeLoaded && bridge.ready);
    assert.strictEqual(process.env.XIANGQI_THERMAL_SOURCE, bridge.path);
    const Clock = $autojs.java.findClass("android.os.SystemClock");
    const uid = Number($autojs.java.findClass("android.os.Process").myUid());
    const fake = path.join(path.dirname(bridge.path), "test-" + Date.now() + ".v1");
    const symlink = fake + ".link";
    const sessions = [], record = { version: plugin.version, uiInput: false, injectedSamples: true, checks: [] };
    const nap = ms => new Promise(resolve => setTimeout(resolve, ms));
    function sample(tenths, age = 0) {
        fs.writeFileSync(fake + ".tmp", "XQTHERMAL1 " + uid + " " +
            (Number(Clock.uptimeMillis()) - age) + " " + tenths + "\n", { mode: 0o600 });
        fs.chmodSync(fake + ".tmp", 0o600); fs.renameSync(fake + ".tmp", fake);
    }
    async function open(source) {
        const env = Object.assign({}, process.env);
        if (source) env.XIANGQI_THERMAL_SOURCE = source;
        const s = session(info.binary, { env }); sessions.push(s);
        await s.command("uci", l => l === "uciok");
        s.send("setoption name Threads value 2"); s.send("setoption name Hash value 64");
        s.send("setoption name EvalFile value " + info.evalFile);
        await s.command("isready", l => l === "readyok");
        return s;
    }
    try {
        const real = await open();
        record.real = await real.thermal();
        assert.ok(Number.isFinite(record.real.batteryC) && record.real.batteryC > 0);
        assert.strictEqual(record.real.batterySource, "android-broadcast");
        assert.ok(Math.abs(record.real.batteryC - bridge.batteryC) < 2);
        record.checks.push("real Android battery reaches raw UCI child");
        await nap(16000);
        record.realAfterIdle = await real.thermal();
        assert.strictEqual(record.realAfterIdle.batterySource, "android-broadcast");
        assert.ok(Number.isFinite(record.realAfterIdle.batteryC));
        record.checks.push("Java sampling continues without SDK calls beyond sample expiry");
        await real.close();

        sample(407);
        const warm = await open(fake);
        record.warm = await warm.thermal();
        assert.strictEqual(record.warm.level, "warm"); assert.strictEqual(record.warm.batteryC, 40.7);
        warm.send("position fen " + FEN);
        const warmStart = Date.now(), warmBest = warm.wait(l => l.startsWith("bestmove "), 5000);
        warm.send("go ponder infinite");
        assert.strictEqual((await warm.thermal()).threads, 1);
        await warmBest; record.warmBackgroundMs = Date.now() - warmStart;
        assert.ok(record.warmBackgroundMs >= 2900 && record.warmBackgroundMs < 4000);
        record.checks.push("40.7C caps background to one thread and three seconds");
        sample(437); await nap(5200);
        record.hot = await warm.thermal(); assert.strictEqual(record.hot.level, "hot");
        warm.send("position fen " + FEN);
        const hotStart = Date.now(), hotBest = warm.wait(l => l.startsWith("bestmove "), 6000);
        warm.send("go movetime 8000");
        assert.strictEqual((await warm.thermal()).threads, 1);
        assert.match(await hotBest, /^bestmove [a-i][0-9][a-i][0-9]/);
        record.hotForegroundMs = Date.now() - hotStart;
        assert.ok(record.hotForegroundMs >= 3500 && record.hotForegroundMs < 5000);
        record.checks.push("43.7C caps foreground to one thread and four seconds");
        await warm.close();

        sample(355);
        const critical = await open(fake);
        assert.strictEqual((await critical.thermal()).rank, 0);
        critical.drainRaw(); critical.send("position fen " + FEN);
        const interrupted = critical.wait(l => l.startsWith("bestmove "), 9000);
        critical.send("go movetime 12000");
        await nap(300); sample(467);
        assert.strictEqual(await interrupted, "bestmove 0000");
        record.interruptedRaw = critical.drainRaw();
        const syncParser = require(plugin.paths.scriptDir + "/engine.js").parseResult;
        const asyncParser = require(plugin.paths.scriptDir + "/uci-parser.js").parseUci;
        for (const parse of [syncParser, asyncParser]) {
            const result = parse(record.interruptedRaw);
            assert.strictEqual(result.ok, false); assert.strictEqual(result.thermalPaused, true);
            assert.strictEqual(result.move, undefined);
        }
        record.critical = await critical.thermal(); assert.strictEqual(record.critical.rank, 3);
        record.checks.push("46.7C interrupts live foreground; both parsers reject old PV");
        critical.drainRaw(); critical.send("position fen " + FEN);
        assert.strictEqual(await critical.command("go movetime 200", l => l.startsWith("bestmove ")), "bestmove 0000");
        assert.strictEqual(syncParser(critical.drainRaw()).thermalPaused, true);
        record.checks.push("critical blocks new go with explicit pause");
        sample(355, 20000); await nap(5200);
        record.lost = await critical.thermal();
        assert.strictEqual(record.lost.rank, 3); assert.strictEqual(record.lost.sensorsAvailable, false);
        record.checks.push("stale battery cannot clear critical state despite system status zero");
        await critical.close();

        const stale = await open(fake);
        record.stale = await stale.thermal();
        assert.strictEqual(record.stale.level, "unknown"); assert.strictEqual(record.stale.batteryC, null);
        await stale.close();
        record.checks.push("fresh process treats expired sample as unknown");
        sample(355); fs.chmodSync(fake, 0o644);
        const permissions = await open(fake);
        assert.strictEqual((await permissions.thermal()).batteryC, null); await permissions.close();
        record.checks.push("world-readable sample rejected");
        fs.chmodSync(fake, 0o600); fs.symlinkSync(fake, symlink);
        const linked = await open(symlink);
        assert.strictEqual((await linked.thermal()).batteryC, null); await linked.close();
        record.checks.push("symlink sample rejected");
        assert.strictEqual(process.env.XIANGQI_THERMAL_SOURCE, bridge.path);
        record.ok = true;
        console.log("BATTERY-BRIDGE-CHECK " + JSON.stringify(record));
    } finally {
        for (const s of sessions) await s.close();
        for (const f of [fake, fake + ".tmp", symlink]) { try { fs.unlinkSync(f); } catch (e) { } }
    }
})().catch(e => { console.error(String(e && e.stack || e)); process.exitCode = 1; });
