"use strict";
// Actual plugin UCI client + a controlled protocol peer; no phone or NNUE.
const assert = require("assert");
const { EventEmitter } = require("events");
const { create } = require("../src/main/assets/scripts/uci-client.js");
const facade = require("../src/main/assets/scripts/engine.js");
const FEN = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1";
const tick = () => new Promise(resolve => setImmediate(resolve));
let count = 0;

function peer() {
    const child = new EventEmitter();
    child.stdout = new EventEmitter(); child.stderr = new EventEmitter();
    child.stdout.setEncoding = child.stderr.setEncoding = () => {};
    child.pid = 123;
    child.commands = []; child.search = false; child.hold = false; child.threads = 3;
    child.state = { level: "normal", rank: 0, sensorsAvailable: true };
    child.emitLine = line => setImmediate(() => child.stdout.emit("data", line + "\n"));
    child.finish = () => {
        if (!child.search) return;
        child.search = false;
        child.emitLine("info depth 12 score cp 24 pv h2e2 h7e7");
        child.emitLine("bestmove h2e2 ponder h7e7");
    };
    child.kill = () => { child.search = false; child.emit("exit", 0, null); };
    child.stdin = new EventEmitter();
    child.stdin.write = data => {
        for (const line of String(data).trim().split("\n")) {
            child.commands.push(line);
            if (line === "uci") { child.emitLine("id name Controlled peer"); child.emitLine("option name Play Style type combo default Balanced var Balanced var Aggressive var Conservative"); child.emitLine("uciok"); }
            else if (line === "isready") child.emitLine("readyok");
            else if (line.startsWith("setoption name Threads value ")) child.threads = Number(line.split(" ").pop());
            else if (line === "thermal") {
                if (child.silent) continue;
                child.emitLine("info string thermal " + (child.malformed || JSON.stringify(
                    Object.assign({}, child.state, { active: child.search, threads: child.threads }))));
            } else if (line.startsWith("go ")) {
                child.search = true;
                if (!line.includes("ponder") && !child.hold) setImmediate(child.finish);
            } else if (line === "stop" || line === "ponderhit") child.finish();
            else if (line === "quit") setImmediate(child.kill);
        }
        return true;
    };
    return child;
}
function setup(auto, overrides) {
    let child;
    let jniCalls = 0;
    const opts = { binary: "/controlled-peer", threads: auto ? "auto" : 3, hashMb: 64,
        stopTimeout: 100, quitTimeout: 100, spawn() { child = peer(); return child; } };
    Object.assign(opts, overrides || {});
    const sdk = {
        uciInfo() { return { ok: true, binary: opts.binary, evalFile: "/nnue", thermal: {} }; },
        thermalSampleInfo() { return { batteryBridge: { ready: true, batteryC: 35 } }; },
        thermalInfo() { ++jniCalls; throw new Error("a different JNI session is busy"); }
    };
    const engine = auto ? facade.create(sdk).createUci(opts) : create(opts);
    return { engine, child: () => child, jniCalls: () => jniCalls };
}
async function test(name, body) { await body(); ++count; console.log("ok " + name); }

(async () => {
    await test("ponder期间查询共享一次事务，不停止后台搜索", async () => {
        const h = setup(false), e = h.engine;
        try {
            assert((await e.start()).ok); assert((await e.beginPonder(FEN)).ok);
            const values = await Promise.all([e.thermal(), e.thermal(), e.thermal()]);
            assert(values.every(r => r.ok && r.thermal.active));
            assert.strictEqual(h.child().commands.filter(c => c === "thermal").length, 1);
            assert.strictEqual(e.status().phase, "pondering");
            assert(!h.child().commands.includes("stop"));
            assert((await e.finishPonder(10)).ok);
        } finally { await e.quit(); }
    });
    await test("前台尚未结束即可查询温控，不等待整次analyze", async () => {
        const h = setup(false), e = h.engine;
        try {
            await e.start(); h.child().hold = true;
            let finished = false;
            const move = e.analyze(FEN, {movetime: 1000}).then(r => { finished = true; return r; });
            for (let i = 0; i < 5; i++) await tick();
            assert.strictEqual(e.status().phase, "thinking");
            const r = await e.thermal(100);
            assert(r.ok && r.thermal.active); assert.strictEqual(finished, false);
            await e.stop(); assert((await move).ok);
        } finally { await e.quit(); }
    });
    await test("auto采用自己进程等级，不调用其他JNI会话", async () => {
        const h = setup(true), e = h.engine;
        try {
            await e.start(); h.child().state = {level: "hot", rank: 2};
            assert((await e.analyze(FEN, {movetime: 10})).ok);
            assert.strictEqual(e.status().threads, 1);
            assert.strictEqual(e.thermalThreads().threads, 1);
            assert.strictEqual(h.jniCalls(), 0);
            h.child().state = {level: "unknown", rank: 0, sensorsAvailable: false};
            await e.analyze(FEN, {movetime: 10}); assert.strictEqual(e.status().threads, 2);
            assert.strictEqual(e.thermalThreads().tier, "unknown");
            h.child().state = {level: "normal", rank: 0, sensorsAvailable: true};
            await e.analyze(FEN, {movetime: 10}); assert.strictEqual(e.status().threads, 3);
        } finally { await e.quit(); }
    });
    await test("查询失败保持自己的高温等级，成功后才解除缓存保护", async () => {
        const h = setup(true), e = h.engine;
        try {
            await e.start(); h.child().state = {level: "hot", rank: 2};
            await e.analyze(FEN, {movetime: 10});
            h.child().malformed = "not-json";
            assert((await e.analyze(FEN, {movetime: 10})).ok);
            assert.strictEqual(e.status().threads, 1);
            h.child().malformed = null; h.child().state = {level: "normal", rank: 0};
            await e.analyze(FEN, {movetime: 10}); assert.strictEqual(e.status().threads, 3);
        } finally { await e.quit(); }
    });
    await test("无历史的查询失败走unknown；单次数字线程覆盖仍有效", async () => {
        const h = setup(true), e = h.engine;
        try {
            await e.start(); h.child().malformed = "null";
            await e.analyze(FEN, {movetime: 10}); assert.strictEqual(e.status().threads, 2);
            await e.analyze(FEN, {movetime: 10, threads: 4}); assert.strictEqual(e.status().threads, 4);
        } finally { await e.quit(); }
    });
    await test("非法thermal JSON类型不报成功", async () => {
        const h = setup(false), e = h.engine;
        try {
            await e.start();
            for (const value of ["null", "[]", "3", '"normal"']) {
                h.child().malformed = value; assert.strictEqual((await e.thermal()).ok, false);
            }
        } finally { await e.quit(); }
    });
    await test("查询超时后仍可搜索和重新查询", async () => {
        const h = setup(false), e = h.engine;
        try {
            await e.start(); h.child().silent = true;
            assert.strictEqual((await e.thermal(10)).ok, false);
            assert((await e.analyze(FEN, 10)).ok);
            h.child().silent = false; assert((await e.thermal()).ok);
        } finally { await e.quit(); }
    });
    await test("quit排空未完成查询，新进程不复用旧查询", async () => {
        const h = setup(false), e = h.engine;
        await e.start(); h.child().silent = true;
        const query = e.thermal(1000); await e.quit();
        assert.strictEqual((await query).ok, false);
        try { await e.start(); assert((await e.thermal()).ok); }
        finally { await e.quit(); }
    });
    await test("棋钟命令与操作预留正确，固定用时后续不受影响", async () => {
        const h=setup(false),e=h.engine;
        try {
            await e.start();
            const r=await e.analyze(FEN,{clock:{wtime:60000,btime:50000,winc:1000,binc:500,movestogo:20},moveOverheadMs:75,timeoutMs:1000});
            assert(r.ok); assert.strictEqual(r.timeControl.mode,"clock");
            assert(h.child().commands.includes("setoption name Move Overhead value 75"));
            assert(h.child().commands.includes("go wtime 60000 btime 50000 winc 1000 binc 500 movestogo 20"));
            assert(!h.child().commands.some(c=>c.startsWith("go movetime")));
            const before=h.child().commands.length;
            assert.strictEqual((await e.analyze(FEN,{clock:{wtime:0,btime:1000}})).ok,false);
            assert.strictEqual(h.child().commands.length,before);
            assert.strictEqual((await e.beginPonder(FEN,{clock:{wtime:1000,btime:1000}})).ok,false);
            assert.strictEqual(h.child().commands.length,before);
            const fixed=await e.analyze(FEN,20); assert(fixed.ok);assert.strictEqual(fixed.timeControl,undefined);
            assert(h.child().commands.includes("go movetime 20"));
        } finally {await e.quit();}
    });
    await test("自动线程装饰器保留棋钟参数", async () => {
        const h=setup(true),e=h.engine;
        try {
            await e.start();h.child().state={level:"hot",rank:2};
            const r=await e.analyze(FEN,{clock:{wtime:10000,btime:10000},timeoutMs:1000});
            assert(r.ok);assert.strictEqual(e.status().threads,1);
            assert(h.child().commands.includes("go wtime 10000 btime 10000 winc 0 binc 0"));
        } finally {await e.quit();}
    });
    await test("棋钟模式尊重会话看门狗，单次timeout可覆盖", async () => {
        const h=setup(false,{analyzeTimeout:10}),e=h.engine;
        try {
            await e.start();h.child().hold=true;
            const r=await e.analyze(FEN,{clock:{wtime:60000,btime:60000}});
            assert.strictEqual(r.ok,false);assert.match(r.error,/10ms/);
        } finally {await e.quit();}
        const next=setup(false,{analyzeTimeout:1}),n=next.engine;
        try {
            await n.start();next.child().hold=true;
            const promise=n.analyze(FEN,{clock:{wtime:60000,btime:60000},timeoutMs:500});
            setTimeout(()=>next.child().finish(),30);
            assert((await promise).ok);
        } finally {await n.quit();}
    });
    await test("异步棋风与和棋偏好入UCI，auto线程变更不重置棋风", async () => {
        const h=setup(true,{style:"aggressive",drawPolicy:"avoid"}),e=h.engine;
        try {
            const started=await e.start();assert(started.ok);
            assert(h.child().commands.includes("setoption name Play Style value Aggressive"));
            assert(h.child().commands.includes("setoption name Contempt value 40"));
            h.child().state={level:"hot",rank:2};
            const r=await e.analyzePosition("position startpos moves h2e2 h7e7",{movetime:10});
            assert(r.ok);assert.strictEqual(r.strategy.style,"aggressive");assert(r.strategy.history.complete);
            assert.strictEqual(e.status().threads,1);
        } finally {await e.quit();}
    });
    await test("异步终局保留和棋与判负结果，不回退旧着法", async () => {
        const h=setup(false,{drawPolicy:"avoid"}),e=h.engine;
        try {
            await e.start();
            for(const outcome of ["draw","loss"]) {
                h.child().finish=()=>{h.child().search=false;h.child().emitLine("info string xq-terminal "+outcome+" reason engine-rule");h.child().emitLine("bestmove 0000");};
                const r=await e.analyzePosition("position startpos",{movetime:10});
                assert(r.gameOver);assert.strictEqual(r.outcome,outcome);assert.strictEqual(r.move,null);assert(r.strategy.history.complete);
            }
        } finally {await e.quit();}
    });
    await test("策略冲突启动前拒绝，无历史避和警告可见", async () => {
        const bad=setup(false,{style:"aggressive",drawPolicy:"avoid",contempt:0});
        assert.strictEqual((await bad.engine.start()).ok,false);assert.strictEqual(bad.child(),undefined);
        const h=setup(false,{drawPolicy:"avoid"}),e=h.engine;
        try {
            await e.start();const r=await e.analyze(FEN,{movetime:10});
            assert(r.ok);assert(!r.strategy.history.complete);assert(r.strategy.warning.length>0);
        } finally {await e.quit();}
    });
    console.log("PASS " + count + " adaptive UCI regression groups");
})().catch(error => { console.error(error.stack || error); process.exitCode = 1; });
