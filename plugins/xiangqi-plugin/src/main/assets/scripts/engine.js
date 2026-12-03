/**
 * 插件自带的象棋引擎门面。
 *
 * 形状与宿主 `$pikafish` **完全一致**（available/isRunning/start/analyze/analyzePosition/stop/quit），
 * 所以「象棋自动走棋」工程里的 `src/engine/pikafish-engine.js` 只要 `setDriver(engine)` 就能把后端
 * 换成插件自己的引擎，业务代码一行不用改。
 *
 * 分工：原生 + Java 只负责「启停 UCI 会话、把原始输出拿回来」，info 行解析在这里做。
 * 解析口径必须与宿主一致（宿主在 Java 侧解析，见 modules/engine/.../QuickJsHostBridge#pikafishAnalyze）：
 * 同一路 multipv 取最后一条 info、move = pv 头、顶层分数/深度取自 1 号路。
 *
 * ⚠️ 只传数字/字符串/布尔给 Java（QuickJS 的 Java 互操作不支持把 JS 对象当参数）。
 */
"use strict";
var timeControl = require("./time-control.js");
var strategyPolicy = require("./strategy.js");
var parseTerminal = require("./uci-parser.js").parseTerminal;

var DEFAULTS = { threads: 2, hashMb: 128, contempt: 0, movetime: 1200, timeoutSlackMs: 15000 };

function valueOf(sdk, name) {
    return sdk ? sdk[name] : null;
}

function call(sdk, name, args) {
    var fn = valueOf(sdk, name);
    if (typeof fn !== "function") {
        throw new Error("插件 SDK 缺少 " + name + "()（宿主或插件版本不匹配）");
    }
    return decode(fn.apply(sdk, args));
}

/**
 * 统一两边的 Java 返回口径：QuickJS 的互操作会把「长得像 JSON 的字符串」解码成对象，
 * Rhino 则原样给字符串。这里都归一到「是 JSON 就解析」，调用方才不用分引擎写。
 */
function decode(value) {
    if (typeof value === "string") {
        try {
            return JSON.parse(value);
        } catch (error) {
            return value;
        }
    }
    return value;
}

function tryCall(sdk, name, args) {
    try {
        return call(sdk, name, args);
    } catch (error) {
        return null;
    }
}

function safeBoolean(value) {
    return value === true;
}

function clampInt(value, min, max, fallback) {
    var number = Math.round(Number(value));
    if (!isFinite(number)) {
        return fallback;
    }
    return Math.max(min, Math.min(max, number));
}

/**
 * 温度分档自适应线程的默认值。分档与原生温控一致：
 * 电池 <40℃ 正常、40~42.9℃ 温热、>=43℃ 过热；读数未知时保守取 2。
 * 原生层仍会独立按电池/系统热状态做硬限制，这里只是把常用档位的线程数提前选好。
 */
var THERMAL_THREAD_DEFAULTS = {
    normalThreads: 3,
    warmThreads: 2,
    hotThreads: 1,
    unknownThreads: 2,
    maxThreads: 4
};

function thermalThreadConfig(options) {
    var source = options && typeof options === "object" ? options : {};
    var maxThreads = clampInt(source.maxThreads, 1, 128, THERMAL_THREAD_DEFAULTS.maxThreads);
    return {
        normalThreads: Math.min(maxThreads, clampInt(source.normalThreads, 1, 128, THERMAL_THREAD_DEFAULTS.normalThreads)),
        warmThreads: Math.min(maxThreads, clampInt(source.warmThreads, 1, 128, THERMAL_THREAD_DEFAULTS.warmThreads)),
        hotThreads: Math.min(maxThreads, clampInt(source.hotThreads, 1, 128, THERMAL_THREAD_DEFAULTS.hotThreads)),
        unknownThreads: Math.min(maxThreads, clampInt(source.unknownThreads, 1, 128, THERMAL_THREAD_DEFAULTS.unknownThreads)),
        maxThreads: maxThreads
    };
}

/** 原生 thermal JSON 的等级映射；没有原生状态时返回 -1。 */
function nativeRankOf(native) {
    if (!native || typeof native !== "object") {
        return -1;
    }
    var level = String(native.level == null ? "" : native.level);
    var named = level === "critical" ? 3 : level === "hot" ? 2 : level === "warm" ? 1 : -1;
    var rank = typeof native.rank === "number" && isFinite(native.rank)
        && native.rank === Math.floor(native.rank) && native.rank >= 0 && native.rank <= 3 ? native.rank : -1;
    // Guard reports rank 0 for both normal and unknown. Loss of sensors must
    // never turn that numeric zero into permission to raise the thread count.
    if (Math.max(named, rank) > 0) return Math.max(named, rank);
    if (level === "unknown" || native.sensorsAvailable === false) return -1;
    return level === "normal" || rank === 0 ? 0 : -1;
}

/** 读取电池桥 + 原生 thermal（同步 JNI 会话已启动时才有 native）。 */
function readThermalSample(sdk, includeNative) {
    var info = tryCall(sdk, includeNative ? "thermalInfo" : "thermalSampleInfo", []);
    if (!info && !includeNative) {
        // Compatibility with an older SDK, without querying another JNI
        // session (which may be blocked in a synchronous analyze call).
        var descriptor = tryCall(sdk, "uciInfo", []) || {};
        info = descriptor.thermal;
    }
    info = info || {};
    var bridge = info.batteryBridge || (info.thermal && info.thermal.batteryBridge);
    var batteryC = -1;
    var batteryAvailable = false;
    if (bridge && bridge.ready === true) {
        var raw = bridge.batteryC;
        if (raw != null && raw !== "") {
            var value = Number(raw);
            if (isFinite(value) && value >= 0 && value <= 100) {
                batteryC = value;
                batteryAvailable = true;
            }
        }
    }
    return {
        batteryAvailable: batteryAvailable,
        batteryC: batteryC,
        native: includeNative && info.native && typeof info.native === "object" ? info.native : null
    };
}

/**
 * 纯逻辑 + 一次读取：返回本轮建议线程数和分档。
 * 原生热等级（含系统热状态与过热恢复期）优先于电池读数；两者取更严格的一档。
 * @param options {normalThreads?, warmThreads?, hotThreads?, unknownThreads?, maxThreads?}
 * @param nativeOverride 可选：Node 异步引擎自己进程的 thermal JSON（不传则用同步 JNI 状态）
 * @returns {ok, tier, threads, batteryC, native, nativeRank, thresholds, config}
 */
function selectThermalThreads(sdk, options, nativeOverride) {
    var config = thermalThreadConfig(options);
    var sample = readThermalSample(sdk, nativeOverride === undefined);
    var native = nativeOverride === undefined ? sample.native : nativeOverride;
    var rank = nativeRankOf(native);
    var tier;
    if (rank >= 2 || (sample.batteryAvailable && sample.batteryC >= 43)) {
        tier = "hot";
    } else if (rank === 1 || (sample.batteryAvailable && sample.batteryC >= 40)) {
        tier = "warm";
    } else if (native && rank < 0) {
        tier = "unknown";
    } else if (rank === 0 || sample.batteryAvailable) {
        tier = "normal";
    } else {
        tier = "unknown";
    }
    var threads = tier === "hot" ? config.hotThreads
        : tier === "warm" ? config.warmThreads
        : tier === "unknown" ? config.unknownThreads
        : config.normalThreads;
    return {
        ok: true,
        tier: tier,
        threads: Math.max(1, Math.min(config.maxThreads, threads)),
        batteryC: sample.batteryAvailable ? sample.batteryC : null,
        native: native || null,
        nativeRank: rank >= 0 ? rank : null,
        thresholds: { warmC: 40, hotC: 43 },
        config: config
    };
}

/** Node 异步引擎的自动线程装饰器：每次 analyze/beginPonder 前查询本进程 thermal 并选线程。 */
function withAdaptiveThreads(engine, sdk, config) {
    var lastNative = null;
    function fallbackChoice() {
        var fallback = { level: "unknown", sensorsAvailable: false, stale: true };
        if (nativeRankOf(lastNative) > 0) {
            for (var key in lastNative) {
                if (Object.prototype.hasOwnProperty.call(lastNative, key)) fallback[key] = lastNative[key];
            }
            fallback.stale = true;
        }
        lastNative = fallback;
        return selectThermalThreads(sdk, config, fallback);
    }
    function currentChoice() {
        if (typeof engine.thermal !== "function") {
            return Promise.resolve(fallbackChoice());
        }
        return engine.thermal().then(function (status) {
            if (!status || status.ok !== true) {
                return fallbackChoice();
            }
            lastNative = status.thermal;
            return selectThermalThreads(sdk, config, lastNative || { level: "unknown" });
        }, function () {
            return fallbackChoice();
        });
    }
    function applyThreads(options, extra, choice) {
        if (typeof options === "number") {
            var numeric = { movetime: options, threads: choice.threads };
            if (extra && extra.timeout != null) numeric.timeout = extra.timeout;
            if (extra && extra.multiPv != null) numeric.multiPv = extra.multiPv;
            return numeric;
        }
        var next = {};
        if (options && typeof options === "object") {
            for (var key in options) {
                if (Object.prototype.hasOwnProperty.call(options, key)) {
                    next[key] = options[key];
                }
            }
        }
        if (next.threads == null || String(next.threads).toLowerCase() === "auto") {
            next.threads = choice.threads;
        }
        return next;
    }
    function runWithThreads(options, extra, call) {
        return currentChoice().then(function (choice) {
            return call(applyThreads(options, extra, choice));
        });
    }
    return {
        start: function () {
            if (!engine.status().running) lastNative = null;
            return engine.start();
        },
        analyze: function (fen, options, timeout, multiPv) {
            return runWithThreads(options, { timeout: timeout, multiPv: multiPv }, function (next) {
                return engine.analyze(fen, next);
            });
        },
        analyzePosition: function (command, options) {
            return runWithThreads(options || {}, null, function (next) {
                return engine.analyzePosition(command, next);
            });
        },
        beginPonder: function (fen, options) {
            return runWithThreads(options || {}, null, function (next) {
                return engine.beginPonder(fen, next);
            });
        },
        finishPonder: function (additionalMs) { return engine.finishPonder(additionalMs); },
        stop: function () { return engine.stop(); },
        quit: function () { return engine.quit().finally(function () { lastNative = null; }); },
        status: function () { return engine.status(); },
        /** 本进程实时的原生 thermal 状态（UCI thermal 命令）。 */
        thermal: function (timeoutMs) { return engine.thermal(timeoutMs); },
        /** 只读建议：电池桥 + 最近一次本 UCI 进程的状态，不查询其他 JNI 会话。 */
        thermalThreads: function (options) { return selectThermalThreads(sdk, options || config, lastNative); }
    };
}

function describe(error) {
    return error && error.message ? String(error.message) : String(error);
}

/** "+12" / "12" → 12；其它（含 "lowerbound"）→ null。 */
function intAt(tokens, index) {
    if (index >= tokens.length) {
        return null;
    }
    var text = tokens[index];
    if (!/^[+-]?[0-9]+$/.test(text)) {
        return null;
    }
    var value = parseInt(text, 10);
    return isFinite(value) ? value : null;
}

/**
 * 解析 "info depth 14 seldepth 22 multipv 2 score cp 12 nodes 123 time 789 pv h2e2 ..."。
 * @returns {multipv, move, pv, scoreCp?, mate?, depth?, seldepth?, nodes?, timeMs?}
 */
function parseInfoLine(line) {
    var info = { multipv: 1, move: "", pv: "" };
    var tokens = String(line == null ? "" : line).split(/\s+/);
    for (var i = 0; i < tokens.length; i++) {
        var token = tokens[i];
        if (token === "multipv") {
            var number = intAt(tokens, i + 1);
            if (number !== null && number > 0) {
                info.multipv = number;
            }
        } else if (token === "depth") {
            info.depth = intAt(tokens, i + 1);
        } else if (token === "seldepth") {
            info.seldepth = intAt(tokens, i + 1);
        } else if (token === "nodes") {
            info.nodes = intAt(tokens, i + 1);
        } else if (token === "time") {
            info.timeMs = intAt(tokens, i + 1);
        } else if (token === "score") {
            var score = intAt(tokens, i + 2);
            if (tokens[i + 1] === "cp") {
                info.scoreCp = score;
            } else if (tokens[i + 1] === "mate") {
                info.mate = score;
            }
        } else if (token === "pv") {
            info.pv = tokens.slice(i + 1).join(" ");
            break;   // pv 之后没有别的字段
        }
    }
    if (info.pv) {
        var space = info.pv.indexOf(" ");
        info.move = space > 0 ? info.pv.substring(0, space) : info.pv;
    }
    return info;
}

/**
 * 原生输出（"info ..." 行 + "bestmove ..." 行）→ 与宿主 `$pikafish.analyze` 同形状的结果。
 * @returns {ok:true, move, candidates:[…], pv, scoreCp?, mate?, depth?, seldepth?, nodes?, timeMs?, raw}
 *          或 {ok:false, error}
 */
function parseResult(rawText) {
    var raw = rawText == null ? "" : String(rawText);
    var terminal = parseTerminal(raw);
    if (terminal) return terminal;
    if (/(?:^|\n)info string thermal-paused:/.test(raw)) {
        return { ok: false, thermalPaused: true, error: "thermal-critical", raw: raw };
    }
    if (raw.indexOf("error:") === 0) {
        return { ok: false, error: raw.substring(6).trim() };
    }
    var bestmoveLine = null;
    var byPv = {};
    var multipvs = [];
    var lines = raw.split("\n");
    for (var i = 0; i < lines.length; i++) {
        var line = lines[i].trim();
        if (line.indexOf("bestmove") === 0) {
            bestmoveLine = line;
            continue;
        }
        if (line.indexOf("info ") !== 0) {
            continue;
        }
        var info = parseInfoLine(line);
        if (!info.move) {
            continue;   // 没有 pv 的 info（如 "info depth 1 currmove ..."）不算候选
        }
        if (byPv[info.multipv] === undefined) {
            multipvs.push(info.multipv);
        }
        byPv[info.multipv] = info;   // 同一路取最后一条：搜索逐层加深，后面的更深
    }
    multipvs.sort(function (a, b) { return a - b; });

    var bestmove = null;
    if (bestmoveLine) {
        var parts = bestmoveLine.split(/\s+/);
        bestmove = parts.length >= 2 ? parts[1] : null;
    }
    var usableBestmove = bestmove != null && /^[a-i][0-9][a-i][0-9]$/.test(bestmove);
    if (bestmoveLine && !usableBestmove) {
        return { ok: false, error: "引擎未返回合法着法", raw: raw };
    }
    if (multipvs.length === 0 && !usableBestmove) {
        return { ok: false, error: raw === "" ? "引擎没有输出" : raw };
    }
    if (multipvs.length === 0) {
        // 极快收敛（单步杀这类）可能只有 bestmove、没有 info：当成一个无分数的候选
        byPv[1] = { multipv: 1, move: bestmove, pv: bestmove };
        multipvs = [1];
    }

    var candidates = [];
    for (var j = 0; j < multipvs.length; j++) {
        var item = byPv[multipvs[j]];
        var entry = { multipv: item.multipv, move: item.move, pv: item.pv == null ? "" : item.pv };
        if (item.scoreCp != null) entry.scoreCp = item.scoreCp;
        if (item.mate != null) entry.mate = item.mate;
        if (item.depth != null) entry.depth = item.depth;
        if (item.seldepth != null) entry.seldepth = item.seldepth;
        if (item.nodes != null) entry.nodes = item.nodes;
        if (item.timeMs != null) entry.timeMs = item.timeMs;
        candidates.push(entry);
    }
    var top = candidates[0];
    var result = { ok: true, move: usableBestmove ? bestmove : top.move, candidates: candidates,
        pv: top.pv, raw: raw };
    if (top.scoreCp != null) result.scoreCp = top.scoreCp;
    if (top.mate != null) result.mate = top.mate;
    if (top.depth != null) result.depth = top.depth;
    if (top.seldepth != null) result.seldepth = top.seldepth;
    if (top.nodes != null) result.nodes = top.nodes;
    if (top.timeMs != null) result.timeMs = top.timeMs;
    return result;
}

/** 一次搜索：movetime 下限 1ms，multiPv 1..8，depth 0(不指定)..40（与宿主同口径）。 */
function search(sdk, input, withHistory, movetimeMs, timeoutMs, multiPv, depth) {
    var options = movetimeMs && typeof movetimeMs === "object" ? movetimeMs : null;
    if (options && (options.style != null || options.drawPolicy != null || options.contempt != null))
        return { ok: false, error: "请在 start/createUci 时设置棋风与和棋偏好" };
    var limits = timeControl.normalize(options || {});
    if (!limits.ok) return limits;
    if (options) {
        movetimeMs = options.movetime != null ? options.movetime : options.movetimeMs;
        timeoutMs = options.timeoutMs != null ? options.timeoutMs : options.timeout;
        multiPv = options.multiPv;
        depth = options.depth;
    }
    var movetime = clampInt(movetimeMs, 1, 600000, DEFAULTS.movetime);
    var timeout = clampInt(timeoutMs, 0, 600000, 0);
    var pv = clampInt(multiPv, 1, 8, 1);
    var limit = clampInt(depth, 0, 40, 0);
    var raw;
    try {
        if (limits.clock) {
            var c = limits.clock;
            raw = call(sdk, "engineAnalyzeClock", [String(input == null ? "" : input), withHistory === true,
                c.wtime, c.btime, c.winc, c.binc, c.movestogo, limits.overheadMs, limits.timeoutMs, pv]);
        } else {
            raw = call(sdk, "engineAnalyze", [String(input == null ? "" : input), movetime, timeout, pv, limit,
                withHistory === true]);
        }
    } catch (error) {
        return { ok: false, error: "插件引擎调用失败：" + describe(error) };
    }
    var result = parseResult(raw);
    if (limits.clock) result.timeControl = timeControl.metadata(limits);
    return result;
}

/**
 * 建立驱动对象。
 * @param sdk 插件 SDK 实例（XiangqiPlugin 的 Java 代理）
 */
function create(sdk) {
    var started = false;
    var lastStartError = "";
    var activeStrategy = strategyPolicy.normalize({});
    var adaptive = null;   // start({threads:"auto"}) 时记录上一次线程与其余参数
    function connectThermalBridge(info) {
        var bridge = info && info.thermal && info.thermal.batteryBridge;
        if (bridge && typeof bridge.path === "string" && bridge.path.length > 0 &&
                typeof process !== "undefined" && process.versions && process.versions.node && process.env) {
            // The Java bridge can run in a different host process. Set Node's
            // own environment as well so legacy raw-spawn clients inherit it.
            process.env.XIANGQI_THERMAL_SOURCE = bridge.path;
        }
        return info;
    }
    /** 在两次搜索之间按温度重选线程；只有档位变化才重设 UCI 选项（Threads 之外保持原参数）。 */
    function refreshAdaptiveThreads() {
        if (!adaptive) {
            return null;
        }
        var choice = selectThermalThreads(sdk, adaptive.config);
        adaptive.tier = choice.tier;
        adaptive.batteryC = choice.batteryC;
        if (choice.threads === adaptive.threads) {
            return { ok: true, changed: false, threads: choice.threads, tier: choice.tier,
                batteryC: choice.batteryC, native: choice.native, nativeRank: choice.nativeRank };
        }
        var result = tryCall(sdk, "engineStartStrategy", [
            adaptive.evalFile, choice.threads, adaptive.hashMb, adaptive.contempt, activeStrategy.styleCode
        ]);
        if (result == null || result.ok !== true) {
            return {
                ok: false,
                changed: false,
                error: "自适应线程切换失败：" + ((result && result.error) || "插件引擎不可用"),
                threads: adaptive.threads,
                tier: choice.tier
            };
        }
        adaptive.threads = choice.threads;
        return { ok: true, changed: true, threads: choice.threads, tier: choice.tier,
            batteryC: choice.batteryC, native: choice.native, nativeRank: choice.nativeRank };
    }
    function annotate(result, refreshed, input, withHistory) {
        if (result && typeof result === "object")
            result.strategy = strategyPolicy.metadata(activeStrategy, String(input || ""), withHistory === true);
        if (!adaptive || !result || typeof result !== "object") {
            return result;
        }
        result.threads = adaptive.threads;
        result.thermal = refreshed == null ? null : {
            tier: refreshed.tier, batteryC: refreshed.batteryC,
            nativeRank: refreshed.nativeRank,
            nativeLevel: refreshed.native && refreshed.native.level ? refreshed.native.level : null
        };
        return result;
    }
    return {
        DEFAULTS: DEFAULTS,
        strategies: strategyPolicy.profiles,
        drawPolicies: strategyPolicy.drawPolicies,
        THERMAL_THREAD_DEFAULTS: THERMAL_THREAD_DEFAULTS,
        /** Installed UCI process + bundled NNUE; available independently of host JNI. */
        uciInfo: function () {
            return connectThermalBridge(tryCall(sdk, "uciInfo", [])) || { ok: false, error: "请更新象棋引擎插件至 1.1.0" };
        },
        nativeInfo: function () {
            return tryCall(sdk, "engineNativeInfo", []) || { available: false, error: "请更新插件以查询同步引擎版本" };
        },
        /** Native protection capabilities; live per-process readings: UCI `thermal`. */
        thermalInfo: function () {
            return tryCall(sdk, "thermalInfo", []) || { enabled: false, error: "请更新象棋引擎插件至 1.1.4" };
        },
        /**
         * 温度分档建议线程数（只读，不改引擎）：电池 <40℃ 正常、40~42.9℃ 温热、>=43℃ 过热；
         * 已启动时同时读取原生 thermal 等级，两者取更严格的一档。读数未知时按未知档。
         * @param options {normalThreads?, warmThreads?, hotThreads?, unknownThreads?, maxThreads?}
         */
        thermalThreads: function (options) {
            return selectThermalThreads(sdk, options);
        },
        /**
         * Node-only asynchronous session: start/analyze/beginPonder/finishPonder/stop/quit/status.
         * threads:"auto" 时每次 analyze/beginPonder 前按当前电池温度重选线程（3/2/1，未知 2）。
         */
        createUci: function (options) {
            if (typeof process === "undefined" || !process.versions || !process.versions.node) {
                throw new Error("createUci 需要 Node 引擎；原同步算棋接口仍可使用");
            }
            var info = connectThermalBridge(call(sdk, "uciInfo", []));
            if (!info || info.ok !== true) { throw new Error(info && info.error || "插件预算引擎不可用"); }
            var source = options || {};
            var opts = Object.assign({}, source, { binary: info.binary });
            // 文件组件形态：二进制是 /system/bin/linker64，必须把 .so 路径作为参数带上。
            if (Array.isArray(source.binaryArgs)) { opts.binaryArgs = source.binaryArgs; }
            else if (Array.isArray(info.binaryArgs)) { opts.binaryArgs = info.binaryArgs; }
            if (opts.compatible === true) {
                opts.binary = info.compatibleBinary || info.binary;
                delete opts.binaryArgs; // 直接 exec 可执行文件时不需要链接器参数
            }
            if (!opts.evalFile) { opts.evalFile = info.evalFile; }
            var auto = typeof opts.threads === "string" && opts.threads.toLowerCase() === "auto";
            var config = thermalThreadConfig(source.thermalThreads);
            delete opts.thermalThreads;
            if (auto) {
                opts.threads = selectThermalThreads(sdk, config, null).threads;
            }
            var engine = require("./uci-client.js").create(opts);
            return auto ? withAdaptiveThreads(engine, sdk, config) : engine;
        },
        /** 插件的原生引擎在不在（.so 是否加载成功）。 */
        available: function () {
            return safeBoolean(tryCall(sdk, "engineAvailable", []));
        },
        /** 原生库加载失败原因（成功时是空串）。 */
        loadError: function () {
            var error = tryCall(sdk, "engineLoadError", []);
            return error == null ? "" : String(error);
        },
        isRunning: function () {
            return safeBoolean(tryCall(sdk, "engineRunning", []));
        },
        nnuePath: function () {
            var path = tryCall(sdk, "nnuePath", []);
            return path == null ? "" : String(path);
        },
        /** UCI 选项清单（自检用：确认 Contempt 等选项真的注册在引擎里）。 */
        options: function () {
            var value = tryCall(sdk, "engineOptions", []);
            return value == null ? [] : value;
        },
        configuredThreads: function () {
            var value = tryCall(sdk, "engineConfiguredThreads", []);
            return typeof value === "number" ? value : 0;
        },
        /**
         * 启动（或复用）会话；已启动但参数变化时，由原生侧在两次搜索之间重设 UCI 选项。
         * threads:"auto" 时按电池温度选 3/2/1（未知 2），并在之后的每次 analyze 前复查档位。
         * @param options {evalFile?, threads?("auto"|number), hashMb?, contempt?, thermalThreads?}
         */
        start: function (options) {
            var opts = options || {};
            var strategy = strategyPolicy.normalize(opts);
            if (!strategy.ok) return strategy;
            var auto = opts.threads != null && String(opts.threads).toLowerCase() === "auto";
            var config = thermalThreadConfig(opts.thermalThreads);
            var choice = auto ? selectThermalThreads(sdk, config) : null;
            var threads = choice ? choice.threads : clampInt(opts.threads, 1, 128, DEFAULTS.threads);
            var hashMb = clampInt(opts.hashMb, 16, 4096, DEFAULTS.hashMb);
            var contempt = strategy.contempt;
            var evalFile = opts.evalFile == null ? null : String(opts.evalFile);
            var result = tryCall(sdk, "engineStartStrategy", [evalFile, threads, hashMb, contempt, strategy.styleCode]);
            if (result == null || result.ok !== true) {
                started = false;
                adaptive = null;
                lastStartError = result && result.error ? String(result.error) : "插件引擎启动失败";
                return { ok: false, error: lastStartError };
            }
            started = true;
            activeStrategy = strategy;
            result.strategy = strategyPolicy.metadata(strategy, "", false);
            lastStartError = "";
            adaptive = auto ? {
                config: config, threads: threads, tier: choice.tier, batteryC: choice.batteryC,
                evalFile: evalFile, hashMb: hashMb, contempt: contempt
            } : null;
            if (result && typeof result === "object") {
                result.threads = threads;
                result.adaptive = auto;
                result.thermal = choice
                    ? { tier: choice.tier, batteryC: choice.batteryC, thresholds: choice.thresholds,
                        native: choice.native, nativeRank: choice.nativeRank }
                    : null;
            }
            return result;
        },
        lastError: function () {
            return lastStartError;
        },
        /** 算一步棋（阻塞）：与 `$pikafish.analyze(fen, movetime, timeout, multiPv, depth)` 同形状。 */
        analyze: function (fen, movetimeMs, timeoutMs, multiPv, depth) {
            var refreshed = refreshAdaptiveThreads();
            if (refreshed && refreshed.ok === false) {
                return { ok: false, error: refreshed.error, thermalThreads: refreshed };
            }
            return annotate(search(sdk, fen, false, movetimeMs, timeoutMs, multiPv, depth), refreshed, fen, false);
        },
        /** 从已确认着法历史搜索：与 `$pikafish.analyzePosition(command, …)` 同形状。 */
        analyzePosition: function (positionCommand, movetimeMs, timeoutMs, multiPv, depth) {
            var refreshed = refreshAdaptiveThreads();
            if (refreshed && refreshed.ok === false) {
                return { ok: false, error: refreshed.error, thermalThreads: refreshed };
            }
            return annotate(search(sdk, positionCommand, true, movetimeMs, timeoutMs, multiPv, depth), refreshed, positionCommand, true);
        },
        /** 打断正在跑的搜索（analyze 会带着 bestmove 正常返回）。 */
        stop: function () {
            tryCall(sdk, "engineStop", []);
        },
        /** 退出引擎线程（幂等；下次 start 重新拉起）。 */
        quit: function () {
            tryCall(sdk, "engineQuit", []);
            started = false;
            adaptive = null;
        }
    };
}

module.exports = {
    create: create,
    /** 纯函数（离线自检直接测）。 */
    parseResult: parseResult,
    parseInfoLine: parseInfoLine,
    selectThermalThreads: selectThermalThreads,
    thermalThreadConfig: thermalThreadConfig,
    THERMAL_THREAD_DEFAULTS: THERMAL_THREAD_DEFAULTS,
    DEFAULTS: DEFAULTS
};
