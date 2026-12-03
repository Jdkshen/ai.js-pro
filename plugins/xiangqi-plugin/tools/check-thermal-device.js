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
    const plugin = await (globalThis.$plugins || require("plugins")).load("com.jdkshen.xiangqi.plugin");
    const info = await plugin.engine.uciInfo();
    assert.strictEqual(plugin.version, "1.1.5");
    assert.strictEqual(info.thermal.enabled, true);
    const result = { version: plugin.version, uiInput: false, info: info.thermal, variants: [] };
    // Baseline and optimized executables both contain their own thermal guard.
    const paths = Array.from(new Set([info.compatibleBinary, info.binary]));
    for (const binary of paths) {
        const s = session(binary);
        try {
            await s.command("uci", l => l === "uciok");
            s.send("setoption name Threads value 2");
            s.send("setoption name Hash value 64");
            s.send("setoption name EvalFile value " + info.evalFile);
            await s.command("isready", l => l === "readyok");
            const sensor = await s.thermal();
            assert.strictEqual(sensor.enabled, true);
            assert.strictEqual(sensor.active, false);
            assert.notStrictEqual(sensor.level, "critical", "device currently requires cooling");
            s.send("position fen " + FEN);
            const move = await s.command("go movetime 200", l => l.startsWith("bestmove "), 5000);
            assert.match(move, /^bestmove [a-i][0-9][a-i][0-9]/);
            const idle = await s.thermal();
            assert.strictEqual(idle.active, false);
            const entry = { binary, pid: s.child.pid, sensor, move, idle };
            if (binary === info.binary && sensor.rank < 2) {
                s.send("position fen " + FEN);
                const startedAt = Date.now();
                const best = s.wait(l => l.startsWith("bestmove "), 14000);
                s.send("go ponder infinite");
                entry.ponder = await s.thermal();
                assert.strictEqual(entry.ponder.active, true);
                assert.strictEqual(entry.ponder.pondering, true);
                entry.stoppedMove = await best;
                entry.backgroundMs = Date.now() - startedAt;
                entry.stopped = await s.thermal();
                assert.strictEqual(entry.stopped.active, false);
                assert.match(entry.stopped.stopReason, /ponder-budget|thermal-/);
                assert.ok(entry.backgroundMs <= 13000, "autonomous background budget");
                s.send("position fen " + FEN);
                entry.resumedMove = await s.command("go movetime 200", l => l.startsWith("bestmove "), 5000);
                assert.match(entry.resumedMove, /^bestmove [a-i][0-9][a-i][0-9]/);
                assert.strictEqual(s.child.pid, entry.pid, "same process retained");
            }
            result.variants.push(entry);
        } finally { await s.close(); }
    }
    // The shipped asynchronous JS client must handle native background completion
    // as a finished search, and must never turn it into a stale ponderhit.
    const uci = plugin.engine.createUci({ threads: 1, hashMb: 64 });
    try {
        assert.strictEqual((await uci.start()).ok, true);
        assert.strictEqual((await uci.analyze(FEN, { movetime: 150 })).ok, true);
        assert.strictEqual((await uci.beginPonder(FEN)).ok, true);
        await new Promise(resolve => setTimeout(resolve, 11000));
        assert.strictEqual(uci.status().phase, "idle");
        assert.strictEqual((await uci.finishPonder(100)).ok, false);
        assert.strictEqual((await uci.analyze(FEN, { movetime: 150 })).ok, true);
        result.sdkClient = "native stop drained; stale hit rejected; fresh search succeeded";
    } finally { await uci.quit(); }
    result.ok = true;
    console.log("PLUGIN-THERMAL-CHECK " + JSON.stringify(result));
})().catch(e => { console.error(String(e && e.stack || e)); process.exitCode = 1; });
