/**
 * 离线自检：不装真机也能验证插件的 JS 半边（入口契约、引擎解析和纯引擎分发边界）。
 *
 *   node plugins/xiangqi-plugin/tools/check-plugin-api.js
 *
 * 做法：用「假插件对象 + 假 SDK」调用 assets/scripts/index.js，SDK 的返回口径按 Java 侧来
 * （字符串 JSON，Rhino 就是这样；QuickJS 会自己解码成对象，两条路都要能走）。
 */
"use strict";

const assert = require("assert");
const fs = require("fs");
const path = require("path");

const PLUGIN_ROOT = path.resolve(__dirname, "..");
const SCRIPTS_DIR = path.join(PLUGIN_ROOT, "src", "main", "assets", "scripts");
const CONTRACT_DIR = SCRIPTS_DIR;

const START_FEN = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1";
const SEARCH_RAW = [
    "info depth 12 seldepth 18 multipv 1 score cp 24 nodes 1000 time 100 pv h2e2 h7e7",
    "info depth 12 seldepth 18 multipv 2 score mate 3 nodes 900 time 100 pv b2e2 h7e7",
    "bestmove h2e2"
].join("\n");

const results = [];
function check(name, body) {    try {
        body();
        results.push(true);
        console.log("  ok   " + name);
    } catch (error) {
        results.push(false);
        console.log("  FAIL " + name + "\n       " + (error && error.message ? error.message : error));
    }
}

/** 插件脚本在真机上用的是宿主 `files` API；离线自检里补一份同形状的实现。 */
globalThis.files = {
    exists: (p) => fs.existsSync(p),
    isFile: (p) => fs.existsSync(p) && fs.statSync(p).isFile(),
    isDir: (p) => fs.existsSync(p) && fs.statSync(p).isDirectory(),
    listDir: (p) => fs.readdirSync(p),
    ensureDir: (p) => { fs.mkdirSync(p, { recursive: true }); return true; },
    copy: (from, to) => { fs.copyFileSync(from, to); return true; },
    dirname: (p) => path.dirname(p),
    join: (...parts) => path.join(...parts),
    cwd: () => process.cwd()
};

/** 假 SDK：模拟 XiangqiPlugin（Java）的方法名与返回口径。 */
function fakeSdk(state) {
    return {
        capabilities: function () {
            return JSON.stringify({
                versionName: "1.0.0", versionCode: 1, assetsScriptDir: "scripts",
                engineAvailable: state.available, engineLoadError: state.loadError || "",
                nnue: "/data/user/0/com.jdkshen.xiangqi.plugin/files/pikafish.nnue",
                hostRuntime: "com.example.HostRuntime", hostScope: "com.example.HostScope"
            });
        },
        engineAvailable: function () { return state.available; },
        engineLoadError: function () { return state.loadError || ""; },
        engineRunning: function () { return state.running; },
        engineStart: function (evalFile, threads, hashMb, contempt) {
            state.start = { evalFile: evalFile, threads: threads, hashMb: hashMb, contempt: contempt };
            if (!state.available) {
                return JSON.stringify({ ok: false, error: "插件的原生引擎不可用（" + state.loadError + "）" });
            }
            state.running = true;
            return JSON.stringify({ ok: true, running: true, threads: threads, hashMb: hashMb,
                contempt: contempt, evalFile: evalFile, options: ["option name Contempt type spin"] });
        },
        engineStartStrategy: function (evalFile, threads, hashMb, contempt, style) {
            state.style = style;
            return this.engineStart(evalFile, threads, hashMb, contempt);
        },
        engineAnalyze: function (input, movetimeMs, timeoutMs, multiPv, depth, withHistory) {
            state.search = { input: input, movetimeMs: movetimeMs, timeoutMs: timeoutMs, multiPv: multiPv,
                depth: depth, withHistory: withHistory };
            if (!state.available) {
                return "error: 插件的原生引擎不可用（" + state.loadError + "）";
            }
            return state.raw;
        },
        engineAnalyzeClock: function () {
            state.clockSearch = Array.from(arguments);
            return state.raw;
        },
        engineNativeInfo: function () { return { available: true, variant: "armv8-dotprod", clockSupported: true }; },
        engineOptions: function () { return JSON.stringify(["option name Contempt type spin"]); },
        engineConfiguredThreads: function () { return 2; },
        engineStop: function () { state.running = false; },
        engineQuit: function () { state.running = false; },
        resolveNnue: function () { return "/data/user/0/com.jdkshen.xiangqi.plugin/files/pikafish.nnue"; },
        nnuePath: function () { return "/data/user/0/com.jdkshen.xiangqi.plugin/files/pikafish.nnue"; },
        uciInfo: function () { return JSON.stringify({ ok: true, protocol: "uci", ponder: true,
            binary: "/data/app/plugin/lib/arm64/libxiangqi_uci.so", evalFile: "/data/user/0/host/files/pikafish.nnue",
            thermal: state.thermal }); },
        thermalSampleInfo: function () {
            return JSON.stringify({ batteryBridge: state.thermalBridge || { ready: false, batteryC: null } });
        },
        thermalInfo: function () {
            return JSON.stringify({ enabled: true, implementation: "native", nativeLoaded: true,
                batteryBridge: state.thermalBridge || { ready: false, path: "", batteryC: null, error: "no sample" },
                native: state.nativeThermal || null });
        },
        scriptDir: function () { return CONTRACT_DIR; }
    };
}

function loadPlugin(state, scriptDirOverride) {
    const sdk = fakeSdk(state);
    const dir = scriptDirOverride || CONTRACT_DIR;
    const plugin = {
        getMainScriptPath: function () { return path.join(dir, "index.js"); },
        getAssetsScriptDir: function () { return "scripts"; },
        getVersion: function () { return "1.0.0"; },
        unwrap: function () { return sdk; }
    };
    return require(path.join(SCRIPTS_DIR, "index.js"))(plugin);
}

console.log("xiangqi plugin API check");

// ---------------------------------------------------------------- 入口形状
const good = loadPlugin({ available: true, running: false, raw: SEARCH_RAW, loadError: "" });
check("入口保留引擎与明确的旧接口兼容错误", function () {
    assert.strictEqual(typeof good.engine.analyze, "function");
    assert.strictEqual(typeof good.engine.analyzePosition, "function");
    assert.strictEqual(typeof good.board.read, "function");
    assert.strictEqual(typeof good.board.readFile, "function");
    assert.strictEqual(typeof good.board.capture, "function");
    assert.strictEqual(typeof good.load, "function");
    assert.strictEqual(typeof good.usePluginEngine, "function");
});
check("版本与路径来自插件 SDK", function () {
    assert.strictEqual(good.version, "1.0.0");
    assert.strictEqual(good.paths.scriptDir, CONTRACT_DIR);
    assert.strictEqual(good.paths.glyphTemplates, null);
    assert.strictEqual(good.paths.templates, null);
});
check("能力清单可读（宿主 runtime/scope 有记录）", function () {
    assert.strictEqual(good.capabilities.engineAvailable, true);
    assert.strictEqual(good.capabilities.hostRuntime, "com.example.HostRuntime");
    assert.strictEqual(good.capabilities.nnue.indexOf("pikafish.nnue") > 0, true);
});

// ---------------------------------------------------------------- 引擎（与 $pikafish 同形状）
check("available()/isRunning() 直通 SDK", function () {
    assert.strictEqual(good.engine.available(), true);
    assert.strictEqual(good.engine.isRunning(), false);
    good.engine.start({ threads: 4, hashMb: 256, contempt: 0 });
    assert.strictEqual(good.engine.isRunning(), true);
});
check("预算使用安装目录的独立引擎，与同步 JNI 会话独立", function () {
    const info = good.engine.uciInfo();
    assert.strictEqual(info.ponder, true);
    assert.strictEqual(info.binary, "/data/app/plugin/lib/arm64/libxiangqi_uci.so");
    const uci = good.engine.createUci({ threads: 2, hashMb: 64 });
    assert.strictEqual(typeof uci.beginPonder, "function");
    assert.strictEqual(typeof uci.finishPonder, "function");
    assert.strictEqual(uci.status().running, false);
    assert.strictEqual(uci.status().phase, "idle");
});
check("start() 只把基本类型传给 Java（越界值夹到引擎接受的区间）", function () {
    assert.strictEqual(good.engine.DEFAULTS.threads, 2);
    const state = { available: true, running: false, raw: "", loadError: "" };
    const api = loadPlugin(state);
    api.engine.start({ threads: 4, hashMb: 256, contempt: -2000 });
    assert.deepStrictEqual(state.start, { evalFile: null, threads: 4, hashMb: 256, contempt: -200 });
    api.engine.quit();
    assert.strictEqual(state.running, false);
});
check("analyze() 解析 info/bestmove（MultiPV 候选、mate、depth）", function () {
    const result = good.engine.analyze(START_FEN, 1200);
    assert.strictEqual(result.ok, true);
    assert.strictEqual(result.move, "h2e2");
    assert.strictEqual(result.candidates.length, 2);
    assert.strictEqual(result.candidates[0].scoreCp, 24);
    assert.strictEqual(result.candidates[1].mate, 3);
    assert.strictEqual(result.candidates[1].move, "b2e2");
    assert.strictEqual(result.depth, 12);
    assert.strictEqual(result.pv, "h2e2 h7e7");
});
check("analyze() 透传 movetime/multiPv/depth 且不带历史", function () {
    const state = { available: true, running: true, raw: SEARCH_RAW, loadError: "" };
    const api = loadPlugin(state);
    api.engine.analyze(START_FEN, 900, 30000, 5, 12);
    assert.deepStrictEqual(state.search, { input: START_FEN, movetimeMs: 900, timeoutMs: 30000,
        multiPv: 5, depth: 12, withHistory: false });
});
check("analyzePosition() 走棋谱历史分支", function () {
    const state = { available: true, running: true, raw: SEARCH_RAW, loadError: "" };
    const api = loadPlugin(state);
    api.engine.analyzePosition("position fen " + START_FEN + " moves h2e2 h7e7", 1200);
    assert.strictEqual(state.search.withHistory, true);
    assert.strictEqual(state.search.input.indexOf("moves h2e2 h7e7") > 0, true);
});
check("只有 bestmove 也当成一个候选（单步杀）", function () {
    const api = loadPlugin({ available: true, running: true, raw: "bestmove h2e2", loadError: "" });
    const result = api.engine.analyze(START_FEN, 500);
    assert.strictEqual(result.ok, true);
    assert.strictEqual(result.move, "h2e2");
    assert.strictEqual(result.candidates.length, 1);
});
check("原生报错转成 {ok:false, error}", function () {
    const api = loadPlugin({ available: true, running: true, raw: "error: 无效 FEN", loadError: "" });
    const result = api.engine.analyze("bad", 500);
    assert.strictEqual(result.ok, false);
    assert.strictEqual(result.error, "无效 FEN");
});
check("温控能力可读", function () {
    assert.strictEqual(good.engine.thermalInfo().nativeLoaded, true);
});
check("温度分档：正常 3 / 温热 2 / 过热 1 / 未知 2", function () {
    const cases = [
        [{ ready: true, batteryC: 35.0 }, "normal", 3],
        [{ ready: true, batteryC: 39.9 }, "normal", 3],
        [{ ready: true, batteryC: 40.0 }, "warm", 2],
        [{ ready: true, batteryC: 42.9 }, "warm", 2],
        [{ ready: true, batteryC: 43.0 }, "hot", 1],
        [{ ready: true, batteryC: 46.5 }, "hot", 1],
        [{ ready: false, batteryC: null }, "unknown", 2],
        [{ ready: true, batteryC: null }, "unknown", 2]
    ];
    for (const item of cases) {
        const api = loadPlugin({ available: true, running: false, raw: SEARCH_RAW, thermalBridge: item[0] });
        const choice = api.engine.thermalThreads();
        assert.strictEqual(choice.tier, item[1], "tier for " + JSON.stringify(item[0]));
        assert.strictEqual(choice.threads, item[2], "threads for " + JSON.stringify(item[0]));
        assert.strictEqual(choice.ok, true);
    }
});
check("原生 unknown/rank0 和无效 rank 不会被当作正常", function () {
    const mod = require(path.join(SCRIPTS_DIR, "engine.js"));
    for (const bridge of [{ ready: false }, { ready: true, batteryC: 35 }]) {
        const sdk = fakeSdk({ thermalBridge: bridge });
        for (const native of [{ level: "unknown", rank: 0, sensorsAvailable: false },
            { rank: null }, { rank: "" }, { rank: false }, { rank: 0.5 }, {}]) {
            const choice = mod.selectThermalThreads(sdk, {}, native);
            assert.strictEqual(choice.tier, "unknown", JSON.stringify(native));
            assert.strictEqual(choice.threads, 2);
            assert.strictEqual(choice.nativeRank, null);
        }
    }
});
check("传感器失联仍保留 warm/hot/critical 的既有等级", function () {
    const mod = require(path.join(SCRIPTS_DIR, "engine.js"));
    const sdk = fakeSdk({ thermalBridge: { ready: true, batteryC: 35 } });
    for (const [level, rank, threads] of [["warm", 1, 2], ["hot", 2, 1], ["critical", 3, 1]]) {
        const choice = mod.selectThermalThreads(sdk, {}, { level, rank, sensorsAvailable: false });
        assert.strictEqual(choice.threads, threads);
        assert.strictEqual(choice.nativeRank, rank);
    }
});
check("异步状态覆盖不查询同步 JNI，会话元数据缺失时兼容旧 SDK", function () {
    const mod = require(path.join(SCRIPTS_DIR, "engine.js"));
    const sdk = { thermalInfo() { throw new Error("unexpected JNI query"); },
        uciInfo() { return { thermal: { batteryBridge: { ready: true, batteryC: 35 } } }; } };
    assert.strictEqual(mod.selectThermalThreads(sdk, {}, null).threads, 3);
    assert.strictEqual(mod.selectThermalThreads(sdk, {}, { level: "hot", rank: 2 }).threads, 1);
});
check("自适应可调档位与 maxThreads 夹取", function () {
    const api = loadPlugin({ available: true, running: false, raw: SEARCH_RAW,
        thermalBridge: { ready: true, batteryC: 35.0 } });
    assert.strictEqual(api.engine.thermalThreads({ normalThreads: 4, maxThreads: 4 }).threads, 4);
    assert.strictEqual(api.engine.thermalThreads({ normalThreads: 4, maxThreads: 2 }).threads, 2);
    assert.strictEqual(api.engine.thermalThreads({ normalThreads: 0 }).threads, 1);
    assert.strictEqual(api.engine.thermalThreads({ warmThreads: 4 }).threads, 3); // 正常档不受 warm 覆盖影响
    assert.strictEqual(api.engine.thermalThreads({ maxThreads: 1, normalThreads: 4 }).threads, 1);
});
check("start({threads:'auto'}) 按当前温度选择 3 线程并标记 adaptive", function () {
    const state = { available: true, running: false, raw: SEARCH_RAW,
        thermalBridge: { ready: true, batteryC: 35.0 } };
    const api = loadPlugin(state);
    const started = api.engine.start({ threads: "auto", hashMb: 256, contempt: 5 });
    assert.strictEqual(started.ok, true);
    assert.strictEqual(state.start.threads, 3);
    assert.strictEqual(started.threads, 3);
    assert.strictEqual(started.adaptive, true);
    assert.deepStrictEqual(started.thermal, { tier: "normal", batteryC: 35,
        thresholds: { warmC: 40, hotC: 43 }, native: null, nativeRank: null });
});
check("温度跨档后下次 analyze 先重设 native 线程，保留 hash/contempt", function () {
    const state = { available: true, running: false, raw: SEARCH_RAW,
        thermalBridge: { ready: true, batteryC: 35.0 } };
    const api = loadPlugin(state);
    api.engine.start({ threads: "auto", hashMb: 256, contempt: 5 });
    api.engine.analyze(START_FEN, 500);
    assert.strictEqual(state.start.threads, 3);
    state.thermalBridge.batteryC = 41.0;   // warm
    let result = api.engine.analyze(START_FEN, 500);
    assert.deepStrictEqual(state.start, { evalFile: null, threads: 2, hashMb: 256, contempt: 5 });
    assert.strictEqual(result.ok, true);
    assert.strictEqual(result.threads, 2);
    assert.strictEqual(result.thermal.tier, "warm");
    state.thermalBridge.batteryC = 44.0;   // hot
    result = api.engine.analyze(START_FEN, 500);
    assert.strictEqual(state.start.threads, 1);
    assert.strictEqual(result.thermal.tier, "hot");
    state.thermalBridge.batteryC = 36.0;   // 降温回 normal
    result = api.engine.analyze(START_FEN, 500);
    assert.strictEqual(state.start.threads, 3);
});
check("显式数字线程不随温度变化", function () {
    const state = { available: true, running: false, raw: SEARCH_RAW,
        thermalBridge: { ready: true, batteryC: 35.0 } };
    const api = loadPlugin(state);
    api.engine.start({ threads: 2, hashMb: 64 });
    state.thermalBridge.batteryC = 45.0;
    const result = api.engine.analyze(START_FEN, 500);
    assert.strictEqual(state.start.threads, 2);
    assert.strictEqual(result.threads, undefined);
    assert.strictEqual(result.thermal, undefined);
});
check("原生热等级优先于电池读数（过热恢复期不提前加线程）", function () {
    const engineModule = require(path.join(SCRIPTS_DIR, "engine.js"));
    const sdk = fakeSdk({ available: true, running: false, raw: SEARCH_RAW,
        thermalBridge: { ready: true, batteryC: 35.0 } });
    assert.strictEqual(engineModule.selectThermalThreads(sdk, {}, { level: "normal", rank: 0 }).threads, 3);
    assert.strictEqual(engineModule.selectThermalThreads(sdk, {}, { level: "warm", rank: 1 }).threads, 2);
    assert.strictEqual(engineModule.selectThermalThreads(sdk, {}, { level: "hot", rank: 2 }).threads, 1);
    assert.strictEqual(engineModule.selectThermalThreads(sdk, {}, { level: "critical", rank: 3 }).threads, 1);
    assert.strictEqual(engineModule.selectThermalThreads(sdk, {}, { level: "hot", rank: 2 }).tier, "hot");
    assert.strictEqual(engineModule.selectThermalThreads(sdk, {}, { level: "hot", rank: 2 }).nativeRank, 2);
    const unknown = engineModule.selectThermalThreads(fakeSdk({ available: true }), {}, null);
    assert.strictEqual(unknown.tier, "unknown");
    assert.strictEqual(unknown.threads, 2);
});
check("已启动会话的原生热等级会覆盖电池档位并触发重设", function () {
    const state = { available: true, running: false, raw: SEARCH_RAW,
        thermalBridge: { ready: true, batteryC: 35.0 }, nativeThermal: { level: "normal", rank: 0 } };
    const api = loadPlugin(state);
    api.engine.start({ threads: "auto", hashMb: 64, contempt: 0 });
    assert.strictEqual(state.start.threads, 3);
    api.engine.analyze(START_FEN, 500);
    state.nativeThermal = { level: "hot", rank: 2 };
    const result = api.engine.analyze(START_FEN, 500);
    assert.strictEqual(state.start.threads, 1);
    assert.strictEqual(result.threads, 1);
    assert.strictEqual(result.thermal.tier, "hot");
    assert.strictEqual(result.thermal.nativeRank, 2);
    assert.strictEqual(result.thermal.nativeLevel, "hot");
});
check("createUci({threads:'auto'}) 暴露 thermalThreads，未 start 不拉起进程", function () {
    const api = loadPlugin({ available: true, running: false, raw: SEARCH_RAW,
        thermalBridge: { ready: true, batteryC: 35.0 } });
    const uci = api.engine.createUci({ threads: "auto", hashMb: 64 });
    assert.strictEqual(typeof uci.analyze, "function");
    assert.strictEqual(typeof uci.beginPonder, "function");
    assert.strictEqual(typeof uci.thermalThreads, "function");
    assert.strictEqual(uci.thermalThreads().threads, 3);
    assert.strictEqual(uci.thermalThreads({ normalThreads: 2 }).threads, 2);
    assert.strictEqual(uci.status().running, false);
});
check("电池暂不可用时仍向旧 Node 调用传递通道，允许原生按未知限载", function () {
    const original = process.env.XIANGQI_THERMAL_SOURCE;
    try {
        const api = loadPlugin({ available: true, running: false, raw: "", thermal: {
            batteryBridge: { ready: false, path: "/private/cache/xq-test.v1" }
        } });
        api.engine.uciInfo();
        assert.strictEqual(process.env.XIANGQI_THERMAL_SOURCE, "/private/cache/xq-test.v1");
    } finally {
        if (original == null) delete process.env.XIANGQI_THERMAL_SOURCE;
        else process.env.XIANGQI_THERMAL_SOURCE = original;
    }
});
check("严重过热返回暂停，不把 UCI 空着 0000 当合法棋步", function () {
    const raw = "info string thermal-paused: cooling required\nbestmove 0000\n";
    const api = loadPlugin({ available: true, running: true, raw: raw, loadError: "" });
    const result = api.engine.analyze(START_FEN, 500);
    assert.strictEqual(result.ok, false);
    assert.strictEqual(result.thermalPaused, true);
    const parser = require(path.join(SCRIPTS_DIR, "uci-parser.js"));
    assert.strictEqual(parser.parseUci(raw).thermalPaused, true);
    assert.strictEqual(parser.parseUci("bestmove 0000").ok, false);
    assert.strictEqual(require(path.join(SCRIPTS_DIR, "engine.js")).parseResult("bestmove 0000").ok, false);
});
check("引擎缺失时 start/analyze 都给出明确原因", function () {
    const api = loadPlugin({ available: false, running: false, raw: "",
        loadError: "UnsatisfiedLinkError: libxiangqi_engine.so" });
    const started = api.engine.start();
    assert.strictEqual(started.ok, false);
    assert.strictEqual(started.error.indexOf("UnsatisfiedLinkError") > 0, true);
    const result = api.engine.analyze(START_FEN, 500);
    assert.strictEqual(result.ok, false);
    assert.strictEqual(result.error.indexOf("libxiangqi_engine.so") > 0, true);
});
check("暂停提示优先于已有 PV，空着不能回退旧 PV", function () {
    const sync = require(path.join(SCRIPTS_DIR, "engine.js")).parseResult;
    const async = require(path.join(SCRIPTS_DIR, "uci-parser.js")).parseUci;
    const pv = "info depth 12 score cp 24 pv h2e2 h7e7\n";
    for (const parse of [sync, async]) {
        const paused = parse(pv + "info string thermal-paused: cooling required\nbestmove 0000");
        assert.strictEqual(paused.thermalPaused, true);
        assert.strictEqual(paused.ok, false);
        assert.strictEqual(paused.move, undefined);
        for (const empty of ["0000", "(none)", "bad"]) {
            const result = parse(pv + "bestmove " + empty);
            assert.strictEqual(result.ok, false);
            assert.strictEqual(result.move, undefined);
        }
        assert.strictEqual(parse(pv + "bestmove h2e2").move, "h2e2");
    }
});

// ---------------------------------------------------------------- 纯引擎分发边界
check("明确声明不附带工程、识别和棋规", function () {
    assert.strictEqual(good.capabilities.projectBundled, false);
    assert.strictEqual(good.capabilities.boardAvailable, false);
    assert.strictEqual(good.capabilities.rulesAvailable, false);
    assert.strictEqual(good.board.available, false);
    assert.strictEqual(good.rules, null);
});
check("旧工程安装入口返回明确错误，完全不读取或写入文件", function () {
    const saved = globalThis.files;
    globalThis.files = new Proxy({}, { get() { throw new Error("unexpected file access"); } });
    try {
        const result = good.installProject("/sdcard/脚本/正式工程", { overwrite: true });
        assert.strictEqual(result.ok, false);
        assert.strictEqual(result.code, "project-not-bundled");
        assert.match(result.error, /AI.js Pro/);
    } finally { globalThis.files = saved; }
});
check("旧模块和识别入口不加载宿主残留缓存", function () {
    for (const call of [() => good.load("src/engine/uci.js"), () => good.usePluginEngine(),
        () => good.board.read({}), () => good.board.capture("full")]) {
        assert.throws(call, /不再附带旧工程/);
    }
    assert.strictEqual(good.engine.analyze(START_FEN, 500).ok, true);
});
check("不存在的工程目录不影响引擎启动和搜索", function () {
    const api = loadPlugin({ available: true, running: false, raw: SEARCH_RAW },
        path.join(PLUGIN_ROOT, "build", "missing-project-dir"));
    assert.strictEqual(api.rules, null);
    assert.strictEqual(api.engine.start({ threads: 2, hashMb: 64 }).ok, true);
    assert.strictEqual(api.engine.analyze(START_FEN, 500).ok, true);
});
check("直接 Java SDK 入口与脚本路径回退仍可用", function () {
    const api = require(path.join(SCRIPTS_DIR, "index.js"))(fakeSdk({available:true,raw:SEARCH_RAW}));
    assert.strictEqual(api.paths.scriptDir, CONTRACT_DIR);
    assert.strictEqual(api.engine.analyze(START_FEN, 500).ok, true);
});

check("同步棋钟接口传递双方剩余时间、加秒与操作预留", function () {
    const state = { available: true, raw: SEARCH_RAW };
    const api = loadPlugin(state);
    const r = api.engine.analyze(START_FEN, { clock: {wtime:60000,btime:50000,winc:1000,binc:500,movestogo:20},
        moveOverheadMs:75,timeoutMs:8000,multiPv:2 });
    assert(r.ok); assert.strictEqual(r.timeControl.mode,"clock");
    assert.deepStrictEqual(state.clockSearch,[START_FEN,false,60000,50000,1000,500,20,75,8000,2]);
    assert.strictEqual(state.search,undefined);
});
check("带历史的棋钟模式与原固定用时对象调用兼容", function () {
    const state={available:true,raw:SEARCH_RAW};const api=loadPlugin(state);
    const position="position fen "+START_FEN+" moves h2e2";
    assert(api.engine.analyzePosition(position,{clock:{wtime:1000,btime:1000}}).ok);
    assert.strictEqual(state.clockSearch[1],true);
    assert(api.engine.analyze(START_FEN,{movetime:200,timeoutMs:8000,multiPv:1}).ok);
    assert.strictEqual(state.search.movetimeMs,200);
    assert.strictEqual(api.engine.nativeInfo().variant,"armv8-dotprod");
});
check("无效或冲突棋钟在进入Java前拒绝", function () {
    const state={available:true,raw:SEARCH_RAW};const api=loadPlugin(state);
    for(const opts of [{clock:null},{clock:{}},{clock:{wtime:0,btime:1000}},
        {clock:{wtime:1000,btime:1000},movetime:1},{clock:{wtime:1000,btime:1000},moveOverheadMs:-1}]) {
        assert.strictEqual(api.engine.analyze(START_FEN,opts).ok,false);
    }
    assert.strictEqual(state.clockSearch,undefined);
    assert.strictEqual(state.search,undefined);
});

check("同步默认稳健中性，棋风与和棋偏好独立传入原生", function () {
    const state={available:true,raw:SEARCH_RAW};const api=loadPlugin(state);
    assert(api.engine.start({}).ok);assert.strictEqual(state.start.contempt,0);assert.strictEqual(state.style,0);
    for(const [style,code] of [["balanced",0],["aggressive",1],["conservative",2]]) {
        assert(api.engine.start({style,drawPolicy:"avoid"}).ok);
        assert.strictEqual(state.start.contempt,40);assert.strictEqual(state.style,code);
        const r=api.engine.analyzePosition("position startpos moves h2e2 h7e7",100);
        assert(r.ok);assert.strictEqual(r.strategy.style,style);assert(r.strategy.history.complete);
    }
});
check("终局和棋优先于旧PV，不回退到可执行着法", function () {
    const state={available:true,raw:SEARCH_RAW+"\ninfo string xq-terminal draw reason engine-rule\nbestmove 0000"};
    const api=loadPlugin(state);const r=api.engine.analyzePosition("position startpos",100);
    assert.strictEqual(r.ok,false);assert(r.gameOver);assert.strictEqual(r.outcome,"draw");assert.strictEqual(r.move,null);
});
check("长将判负不误作和棋，避和时提示不完整历史", function () {
    const state={available:true,raw:"info string xq-terminal loss reason engine-rule\nbestmove 0000"};
    const api=loadPlugin(state);assert(api.engine.start({drawPolicy:"avoid"}).ok);
    const r=api.engine.analyze(START_FEN,100);
    assert(r.gameOver);assert.strictEqual(r.outcome,"loss");assert(r.strategy.warning.length>0);
    assert.strictEqual(r.strategy.history.complete,false);
});
check("非法或冲突策略不启动原生，不接受单步隐式切换", function () {
    const state={available:true,raw:SEARCH_RAW};const api=loadPlugin(state);
    assert.strictEqual(api.engine.start({style:"attack"}).ok,false);
    assert.strictEqual(api.engine.start({drawPolicy:"avoid",contempt:0}).ok,false);
    assert.strictEqual(state.start,undefined);
    assert.strictEqual(api.engine.analyze(START_FEN,{style:"aggressive"}).ok,false);
    assert.strictEqual(state.search,undefined);
});

check("同步自适应温度换档保留进攻棋风与避和值", function () {
    const state={available:true,raw:SEARCH_RAW,thermalBridge:{ready:true,batteryC:35}};
    const api=loadPlugin(state);assert(api.engine.start({threads:"auto",style:"aggressive",drawPolicy:"avoid"}).ok);
    state.thermalBridge={ready:true,batteryC:44};
    const r=api.engine.analyzePosition("position startpos",100);
    assert(r.ok);assert.strictEqual(state.style,1);assert.strictEqual(state.start.contempt,40);
    assert.strictEqual(state.start.threads,1);assert.strictEqual(r.strategy.style,"aggressive");
});

const failed = results.filter(function (ok) { return !ok; }).length;
console.log("\n" + (results.length - failed) + "/" + results.length + " checks passed");
process.exit(failed === 0 ? 0 : 1);
