"nodejs";
"use strict";
// Host long-task mode; requiring ui creates no window. All work ends after 600 s.
const longTask = require("ui");
const fs = require("fs");
const { spawn } = require("child_process");
const assert = require("assert");
const FEN = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1";
const DURATION_MS = 600000;
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));

function engineSession(binary) {
    const child = spawn(binary, [], { stdio: ["pipe", "pipe", "pipe"] });
    let tail = "", ended = false, messages = [], waiters = [], errors = "", lastInfo = {};
    child.stdout.on("data", chunk => {
        tail += String(chunk);
        const lines = tail.split(/\r?\n/); tail = lines.pop();
        for (const line of lines) {
            if (/^info depth /.test(line)) {
                for (const name of ["depth", "nodes", "nps", "time", "hashfull"]) {
                    const m = new RegExp("\\b" + name + " (\\d+)").exec(line);
                    if (m) lastInfo[name] = Number(m[1]);
                }
            }
            const i = waiters.findIndex(w => w.test(line));
            if (i >= 0) { const w = waiters.splice(i, 1)[0]; clearTimeout(w.timer); w.resolve(line); }
            else if (/^(bestmove |uciok$|readyok$|info string thermal \{)/.test(line)) {
                messages.push(line); if (messages.length > 32) messages.shift();
            }
        }
    });
    child.stderr.on("data", c => { errors = (errors + String(c)).slice(-4000); });
    function fail(error) {
        ended = true;
        for (const w of waiters.splice(0)) { clearTimeout(w.timer); w.reject(error); }
    }
    child.on("error", fail);
    child.on("exit", (code, signal) => fail(new Error("engine exited " + code + "/" + signal + " " + errors)));
    function wait(test, ms = 5000) {
        const i = messages.findIndex(test);
        if (i >= 0) return Promise.resolve(messages.splice(i, 1)[0]);
        if (ended) return Promise.reject(new Error("engine ended: " + errors));
        return new Promise((resolve, reject) => {
            const w = { test, resolve, reject };
            w.timer = setTimeout(() => { waiters = waiters.filter(x => x !== w); reject(new Error("UCI timeout " + ms)); }, ms);
            waiters.push(w);
        });
    }
    function send(line) { if (!ended) child.stdin.write(line + "\n"); }
    async function command(line, test, ms) { const reply = wait(test, ms); send(line); return await reply; }
    return { child, send, wait, command, info: () => ({ ...lastInfo }),
        async thermal() {
            const line = await command("thermal", l => l.startsWith("info string thermal {"));
            return JSON.parse(line.slice("info string thermal ".length));
        },
        async close() {
            if (ended) return;
            const exit = new Promise(resolve => child.once("exit", resolve));
            send("stop"); send("quit");
            const timer = setTimeout(() => child.kill("SIGKILL"), 2000);
            try { await exit; } finally { clearTimeout(timer); }
        }
    };
}

function batteryReader() {
    const ctx = $autojs.androidContext;
    const Filter = $autojs.java.findClass("android.content.IntentFilter");
    return () => {
        const intent = ctx.registerReceiver(null, new Filter("android.intent.action.BATTERY_CHANGED"));
        return { batteryC: Number(intent.getIntExtra("temperature", -9999)) / 10,
            batteryPercent: Number(intent.getIntExtra("level", -1)),
            plugged: Number(intent.getIntExtra("plugged", -1)),
            batteryStatus: Number(intent.getIntExtra("status", -1)),
            systemStatus: Number(ctx.getSystemService("power").getCurrentThermalStatus()) };
    };
}

(async function () {
    const plugin = await (globalThis.$plugins || require("plugins")).load("com.jdkshen.xiangqi.plugin");
    assert.strictEqual(plugin.version, "1.1.5");
    const info = await plugin.engine.uciInfo();
    assert.ok(info.ok && info.thermal && info.thermal.enabled);
    const readBattery = batteryReader();
    const initial = readBattery();
    assert.ok(initial.batteryC > 0 && initial.batteryC < 46, "battery must be cool enough to start");
    const dir = "/sdcard/脚本/xiangqi-thermal-check-20261025";
    fs.mkdirSync(dir, { recursive: true });
    const file = dir + "/soak10-" + Date.now() + ".json";
    const report = { version: plugin.version, variant: info.variant, binary: info.binary,
        requestedThreads: 2, hashMb: 256, foregroundMs: 8000, uiInput: false,
        targetMs: DURATION_MS, output: file, initial, samples: [], searches: [], phase: "starting",
        ok: false, complete: false, safetyCutoff: null };
    const s = engineSession(info.binary);
    let sampling = false, timer, endTimer, startedAt = 0, deadline = 0, closed = false, latest = null;
    function save() { fs.writeFileSync(file, JSON.stringify(report), "utf8"); }
    async function sample() {
        if (sampling || closed) return;
        sampling = true;
        try {
            const sensors = readBattery();
            const native = await s.thermal();
            latest = native;
            const entry = { at: Date.now(), elapsedMs: Date.now() - startedAt,
                phase: report.phase, ...sensors, native, search: s.info() };
            report.samples.push(entry);
            if (sensors.batteryC >= 46) { report.safetyCutoff = "battery>=46C"; s.send("stop"); }
            console.log("SOAK-SAMPLE " + JSON.stringify({ elapsedMs: entry.elapsedMs,
                batteryC: sensors.batteryC, systemStatus: sensors.systemStatus, level: native.level,
                threads: native.threads, phase: report.phase, cycles: report.searches.length }));
            save();
        } finally { sampling = false; }
    }
    async function search(command, mode, position, stopMs, hitMs) {
        report.phase = mode;
        s.send(position);
        const start = Date.now();
        let finished = false, stopTimer, hitTimer;
        const reply = s.wait(l => l.startsWith("bestmove "), 16000).then(line => { finished = true; return line; });
        s.send(command);
        if (hitMs != null) hitTimer = setTimeout(() => { if (!finished) { report.phase = "ponder-hit"; s.send("ponderhit"); } }, hitMs);
        if (stopMs != null) stopTimer = setTimeout(() => { if (!finished) s.send("stop"); }, stopMs);
        try {
            const line = await reply;
            const end = Date.now();
            const state = await s.thermal();
            latest = state;
            const entry = { mode, startedMs: start - startedAt, elapsedMs: end - start, bestmove: line,
                info: s.info(), thermal: state, truncatedByEnd: end >= deadline,
                safetyCutoff: report.safetyCutoff };
            report.searches.push(entry);
            save();
            console.log("SOAK-SEARCH " + JSON.stringify({ mode, elapsedMs: entry.elapsedMs,
                depth: entry.info.depth, stopReason: state.stopReason, bestmove: line }));
            return line;
        } finally { clearTimeout(stopTimer); clearTimeout(hitTimer); }
    }
    try {
        await s.command("uci", l => l === "uciok");
        s.send("setoption name Threads value 2");
        s.send("setoption name Hash value 256");
        s.send("setoption name Contempt value 0");
        s.send("setoption name EvalFile value " + info.evalFile);
        await s.command("isready", l => l === "readyok");
        startedAt = Date.now(); deadline = startedAt + DURATION_MS;
        report.startedAt = startedAt; report.pid = s.child.pid;
        endTimer = setTimeout(() => s.send("stop"), DURATION_MS);
        await sample();
        console.log("SOAK-START " + JSON.stringify({ startedAt, deadline, pid: report.pid, output: file, initial }));
        timer = setInterval(() => sample().catch(e => { report.sampleError = String(e); save(); }), 5000);
        let moves = [], cycle = 0;
        while (Date.now() < deadline && !report.safetyCutoff) {
            if (latest && latest.rank >= 3) { report.phase = "cooling"; await sleep(1000); continue; }
            if (moves.length >= 72) moves = [];
            const position = "position fen " + FEN + (moves.length ? " moves " + moves.join(" ") : "");
            const budget = Math.min(8000, deadline - Date.now());
            if (budget <= 0) break;
            const line = await search("go movetime " + budget, "foreground", position);
            const m = /^bestmove ([a-i][0-9][a-i][0-9])(?: ponder ([a-i][0-9][a-i][0-9]))?/.exec(line);
            if (Date.now() >= deadline || report.safetyCutoff) break;
            if (!m || !m[2]) { moves = []; continue; }
            moves.push(m[1], m[2]);
            const predicted = "position fen " + FEN + " moves " + moves.join(" ");
            const kind = cycle++ % 3;
            if (kind === 0) await search("go ponder infinite", "ponder-budget", predicted);
            else if (kind === 1) await search("go ponder infinite", "ponder-hit", predicted, 3800, 2000);
            else await search("go ponder infinite", "ponder-cancel", predicted, 3000);
        }
        report.complete = !report.safetyCutoff && Date.now() - startedAt >= DURATION_MS;
        report.ok = report.complete && !report.sampleError;
    } catch (e) { report.error = String(e && e.stack || e); }
    finally {
        clearInterval(timer); clearTimeout(endTimer);
        while (sampling) await sleep(25);
        try { await sample(); } catch (e) { report.finalSampleError = String(e); }
        closed = true;
        report.finishedAt = Date.now(); report.elapsedMs = startedAt ? report.finishedAt - startedAt : 0;
        report.phase = "finished";
        await s.close();
        report.childExited = true;
        save();
        console.log("SOAK-FINISH " + JSON.stringify({ ok: report.ok, complete: report.complete,
            elapsedMs: report.elapsedMs, samples: report.samples.length, searches: report.searches.length,
            error: report.error || null, safetyCutoff: report.safetyCutoff, output: file }));
    }
})().catch(e => { console.error(String(e && e.stack || e)); process.exitCode = 1; });
