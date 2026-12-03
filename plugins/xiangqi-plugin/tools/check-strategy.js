"use strict";
// Pure strategy-module checks. No native build, engine process or network.
const assert = require("assert");
const strategy = require("../src/main/assets/scripts/strategy.js");
const FEN = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1";

let checks = 0;
let cases = 0;

function check(condition, message) {
    assert.ok(condition, message);
    checks += 1;
}

function equal(actual, expected, message) {
    assert.deepStrictEqual(actual, expected, message);
    checks += 1;
}

function test(name, body) {
    body();
    cases += 1;
    console.log("ok " + name);
}

function rejected(opts, label) {
    const result = strategy.normalize(opts);
    check(result.ok === false, label + " should be rejected");
    equal(Object.keys(result).sort(), ["error", "ok"], label + " should return only error fields");
    check(typeof result.error === "string" && result.error.length > 0, label + " should explain the error");
}

const DEFAULTS = {
    ok: true,
    style: "balanced",
    styleCode: 0,
    drawPolicy: "neutral",
    contempt: 0
};

test("默认值: 未传、undefined、null、空对象均为均衡中性", function () {
    equal(strategy.normalize(), DEFAULTS);
    equal(strategy.normalize(undefined), DEFAULTS);
    equal(strategy.normalize(null), DEFAULTS);
    equal(strategy.normalize({}), DEFAULTS);
});

test("三种棋风及 styleCode", function () {
    const styles = [
        ["balanced", 0],
        ["aggressive", 1],
        ["conservative", 2]
    ];
    for (const entry of styles) {
        equal(strategy.normalize({ style: entry[0] }), {
            ok: true,
            style: entry[0],
            styleCode: entry[1],
            drawPolicy: "neutral",
            contempt: 0
        }, entry[0]);
    }
});

test("三种和棋偏好映射固定 Contempt", function () {
    equal(strategy.normalize({ drawPolicy: "avoid" }), {
        ok: true, style: "balanced", styleCode: 0, drawPolicy: "avoid", contempt: 40
    });
    equal(strategy.normalize({ drawPolicy: "neutral" }), {
        ok: true, style: "balanced", styleCode: 0, drawPolicy: "neutral", contempt: 0
    });
    equal(strategy.normalize({ drawPolicy: "seek" }), {
        ok: true, style: "balanced", styleCode: 0, drawPolicy: "seek", contempt: -40
    });
});

test("棋风与和棋偏好完全独立: 3x3 组合", function () {
    const styles = [["balanced", 0], ["aggressive", 1], ["conservative", 2]];
    const draws = [["avoid", 40], ["neutral", 0], ["seek", -40]];
    for (const style of styles) {
        for (const draw of draws) {
            equal(strategy.normalize({ style: style[0], drawPolicy: draw[0] }), {
                ok: true,
                style: style[0],
                styleCode: style[1],
                drawPolicy: draw[0],
                contempt: draw[1]
            }, style[0] + "/" + draw[0]);
        }
    }
});

test("非法 style 必须报错", function () {
    const values = ["attack", "Balanced", "balanced ", "", "均衡", 0, 1, true, {}, []];
    for (const value of values) {
        rejected({ style: value }, "style=" + JSON.stringify(value));
    }
    rejected({ style: null }, "style=null");
});

test("非法 drawPolicy/custom 必须报错", function () {
    const values = ["custom", "Custom", "avoid ", "", "避和", 0, -40, true, {}, []];
    for (const value of values) {
        rejected({ drawPolicy: value }, "drawPolicy=" + JSON.stringify(value));
    }
    rejected({ drawPolicy: null }, "drawPolicy=null");
    rejected("avoid", "字符串 options");
    rejected([], "数组 options");
});

test("显式 drawPolicy 与显式 contempt 冲突", function () {
    rejected({ drawPolicy: "avoid", contempt: 0 }, "avoid + 0");
    rejected({ drawPolicy: "neutral", contempt: "0" }, "neutral + string 0");
    rejected({ drawPolicy: "seek", contempt: null }, "seek + null");
    rejected({ style: "aggressive", drawPolicy: "avoid", contempt: 40.6 }, "aggressive + avoid + legacy");
});

test("legacy contempt: Number 转换、round、夹紧与 custom 标记", function () {
    const values = [
        [40.6, 41],
        [40.5, 41],
        [-40.6, -41],
        [999, 200],
        [-999, -200],
        ["12.5", 13],
        [0, 0],
        [-0.2, 0]
    ];
    for (const entry of values) {
        const result = strategy.normalize({ contempt: entry[0] });
        equal(result, {
            ok: true,
            style: "balanced",
            styleCode: 0,
            drawPolicy: "custom",
            contempt: entry[1]
        }, "contempt=" + JSON.stringify(entry[0]));
        check(!Object.is(result.contempt, -0), "contempt must normalize -0 to 0");
    }
    equal(strategy.normalize({ style: "aggressive", contempt: "60" }), {
        ok: true,
        style: "aggressive",
        styleCode: 1,
        drawPolicy: "custom",
        contempt: 60
    }, "legacy 与 style 独立");
});

test("legacy contempt 非有限值必须报错", function () {
    for (const value of [NaN, Infinity, -Infinity, "abc", "Infinity", "-Infinity"]) {
        rejected({ contempt: value }, "contempt=" + String(value));
    }
});

test("normalize 不修改调用方对象", function () {
    const styleOpts = Object.freeze({ style: "conservative", drawPolicy: "seek" });
    equal(strategy.normalize(styleOpts), {
        ok: true,
        style: "conservative",
        styleCode: 2,
        drawPolicy: "seek",
        contempt: -40
    });
    equal(styleOpts, { style: "conservative", drawPolicy: "seek" });
    check(!Object.prototype.hasOwnProperty.call(styleOpts, "ok"), "normalize must not add fields");

    const legacyOpts = Object.freeze({ style: "balanced", contempt: "10.4" });
    equal(strategy.normalize(legacyOpts), {
        ok: true,
        style: "balanced",
        styleCode: 0,
        drawPolicy: "custom",
        contempt: 10
    });
    equal(legacyOpts, { style: "balanced", contempt: "10.4" });
});

test("profiles 返回三个新对象，API 修改不污染后续查询", function () {
    const first = strategy.profiles();
    const second = strategy.profiles();
    equal(first.map(function (item) { return item.id; }), ["balanced", "aggressive", "conservative"]);
    check(first.length === 3, "three profiles");
    check(first !== second, "profiles array must be fresh");
    check(first[0] !== second[0], "profile objects must be fresh");
    for (const item of first) {
        equal(Object.keys(item).sort(), ["description", "id", "label"], "profile shape");
        check(typeof item.label === "string" && item.label.length > 0, "profile label");
        check(typeof item.description === "string" && item.description.length > 0, "profile description");
    }
    first[0].id = "mutated";
    first.push({ id: "extra" });
    equal(strategy.profiles().map(function (item) { return item.id; }),
        ["balanced", "aggressive", "conservative"], "mutation isolation");
});

test("drawPolicies 返回三个新对象，API 修改不污染后续查询", function () {
    const first = strategy.drawPolicies();
    const second = strategy.drawPolicies();
    equal(first.map(function (item) { return item.id; }), ["avoid", "neutral", "seek"]);
    check(first.length === 3, "three draw policies");
    check(first !== second, "drawPolicies array must be fresh");
    check(first[0] !== second[0], "drawPolicies objects must be fresh");
    for (const item of first) {
        equal(Object.keys(item).sort(), ["description", "id", "label"], "draw policy shape");
        check(typeof item.label === "string" && item.label.length > 0, "draw policy label");
        check(typeof item.description === "string" && item.description.length > 0, "draw policy description");
    }
    first[0].id = "mutated";
    first.push({ id: "extra" });
    equal(strategy.drawPolicies().map(function (item) { return item.id; }),
        ["avoid", "neutral", "seek"], "mutation isolation");
});

test("历史语义: startpos 完整，FEN 前史不完整，普通 FEN 无历史", function () {
    const avoid = strategy.normalize({ drawPolicy: "avoid" });
    const full = strategy.metadata(avoid, "position startpos moves h2e2 h7e7", true);
    equal(full, {
        style: "balanced",
        drawPolicy: "avoid",
        contempt: 40,
        history: { provided: true, complete: true, plies: 2 },
        warning: ""
    }, "startpos moves is complete game history");

    equal(strategy.metadata(avoid, "position startpos", true).history,
        { provided: true, complete: true, plies: 0 }, "startpos with zero moves");

    const partial = strategy.metadata(avoid,
        "position fen " + FEN + " moves h2e2 h7e7 e0e1", true);
    equal(partial.history, { provided: true, complete: false, plies: 3 },
        "FEN history before the FEN is unknown");
    check(partial.warning.indexOf("开局") >= 0, "avoid warning mentions start of game");
    check(partial.warning.indexOf("完整") >= 0, "avoid warning mentions completeness");
    check(partial.warning.indexOf("moves") >= 0, "avoid warning mentions moves");
    check(partial.warning.indexOf("重复") >= 0, "avoid warning mentions repetition");

    const plain = strategy.metadata(avoid, FEN, false);
    equal(plain.history, { provided: false, complete: false, plies: 0 }, "non-history FEN");
    check(plain.warning.indexOf("开局") >= 0, "avoid warns even when no history was supplied");

    equal(strategy.metadata(avoid, "position fen " + FEN, true).history,
        { provided: false, complete: false, plies: 0 }, "FEN command without moves has no supplied history");
});

test("历史语义: 不伪造历史、plies 只数 moves 坐标、无隐藏状态", function () {
    const normalized = Object.freeze(strategy.normalize({ style: "aggressive", drawPolicy: "avoid" }));
    const normalizedSnapshot = JSON.parse(JSON.stringify(normalized));
    const fenWithCounter = "position fen rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 42";
    const withMoves = strategy.metadata(normalized, fenWithCounter + " moves h2e2 h0g2", true);
    equal(withMoves.history.plies, 2, "FEN move number is not historical plies");
    equal(withMoves.style, "aggressive", "style is preserved");
    equal(withMoves.contempt, 40, "draw preference is preserved");
    equal(normalized, normalizedSnapshot, "metadata must not modify normalized");

    const before = strategy.metadata(normalized, "position startpos moves h2e2", true);
    const other = strategy.metadata(normalized, "position fen " + FEN + " moves h2e2 h7e7", true);
    const again = strategy.metadata(normalized, "position startpos moves h2e2", true);
    equal(before.history, again.history, "no history state survives between calls");
    equal(other.history.complete, false, "different input is evaluated independently");
    check(before !== again && before.history !== again.history, "metadata returns fresh objects");

    equal(strategy.metadata(normalized, "position   startpos   moves   h2e2", true).history,
        { provided: true, complete: true, plies: 1 }, "normal whitespace still parses");

    const withHistoryFalse = strategy.metadata(normalized,
        "position startpos moves h2e2", false);
    equal(withHistoryFalse.history, { provided: false, complete: false, plies: 0 },
        "withHistory=false does not claim history");
    check(withHistoryFalse.warning.indexOf("开局") >= 0,
        "avoid warns when withHistory=false leaves history incomplete");

    const seek = strategy.normalize({ drawPolicy: "seek" });
    equal(strategy.metadata(seek, "position fen " + FEN + " moves h2e2", true).warning, "",
        "seek never emits avoid warning");

    const legacy = strategy.normalize({ contempt: 50 });
    const custom = strategy.metadata(legacy, "position fen " + FEN + " moves h2e2", true);
    equal(custom.drawPolicy, "custom", "legacy custom policy survives metadata");
    equal(custom.contempt, 50, "legacy contempt survives metadata");
    equal(custom.warning, "", "custom policy does not emit avoid warning");
});

test("metadata 非字符串/空输入安全降级且不修改参数", function () {
    const normalized = Object.freeze(strategy.normalize({ drawPolicy: "avoid" }));
    const normalizedSnapshot = JSON.parse(JSON.stringify(normalized));
    for (const input of [undefined, null, "", 123, {}, []]) {
        const result = strategy.metadata(normalized, input, true);
        equal(result.history, { provided: false, complete: false, plies: 0 },
            "unparseable input has no fabricated history");
        check(result.warning.length > 0, "avoid warning remains visible for missing history");
    }
    equal(normalized, normalizedSnapshot, "metadata must not mutate normalized");
});

console.log("PASS " + checks + " strategy checks (" + cases + " cases)");
