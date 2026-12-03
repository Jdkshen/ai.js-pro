"use strict";
/**
 * 棋风与和棋偏好的纯函数归一化。
 *
 * 输入输出都只包含普通值；本模块不保存上一局/上一步，也不修改调用方对象。
 * 仅使用 ES5 和 CommonJS，Node 与 QuickJS 均可直接 require。
 */

var hasOwn = Object.prototype.hasOwnProperty;
var MOVE_RE = /^[a-i][0-9][a-i][0-9]$/;
var HISTORY_WARNING = "历史不完整：需要从开局开始的完整 moves 才能可靠识别先前重复局面，否则防重复走棋不可靠。";

function fail(error) {
    return { ok: false, error: error };
}

function provided(opts, key) {
    return hasOwn.call(opts, key) && opts[key] !== undefined;
}

function styleCodeOf(style) {
    switch (style) {
    case "balanced":
        return 0;
    case "aggressive":
        return 1;
    case "conservative":
        return 2;
    default:
        return -1;
    }
}

function drawContemptOf(policy) {
    switch (policy) {
    case "avoid":
        return 40;
    case "neutral":
        return 0;
    case "seek":
        return -40;
    default:
        return null;
    }
}

/**
 * 归一化时接收 style/drawPolicy/legacy contempt 三选二的组合。
 * style 与 drawPolicy 完全独立；drawPolicy 映射到固定的 Contempt。
 */
function normalize(options) {
    var opts = options;
    if (opts === undefined || opts === null) {
        opts = {};
    } else if (typeof opts !== "object" || Array.isArray(opts)) {
        return fail("options 必须是对象");
    }

    var style = provided(opts, "style") ? opts.style : "balanced";
    var styleCode = styleCodeOf(style);
    if (styleCode < 0) {
        return fail("style 必须是 balanced、aggressive 或 conservative");
    }

    var hasDrawPolicy = provided(opts, "drawPolicy");
    var hasLegacyContempt = provided(opts, "contempt");
    if (hasDrawPolicy && hasLegacyContempt) {
        return fail("drawPolicy 与 contempt 不能同时提供");
    }

    var drawPolicy;
    var contempt;
    if (hasDrawPolicy) {
        drawPolicy = opts.drawPolicy;
        contempt = drawContemptOf(drawPolicy);
        if (contempt === null) {
            // custom 只由下面的 legacy contempt 分支内部产生，外部不能直接传。
            return fail("drawPolicy 必须是 avoid、neutral 或 seek");
        }
    } else if (hasLegacyContempt) {
        var number;
        try {
            number = Number(opts.contempt);
        } catch (error) {
            return fail("contempt 必须是有限数值");
        }
        if (!isFinite(number)) {
            return fail("contempt 必须是有限数值");
        }
        contempt = Math.round(number);
        if (contempt > 200) {
            contempt = 200;
        } else if (contempt < -200) {
            contempt = -200;
        }
        if (contempt === 0) {
            contempt = 0; // 同时抹掉 -0，避免 JSON/深层比较出现负零。
        }
        drawPolicy = "custom";
    } else {
        drawPolicy = "neutral";
        contempt = 0;
    }

    return {
        ok: true,
        style: style,
        styleCode: styleCode,
        drawPolicy: drawPolicy,
        contempt: contempt
    };
}

function countMoves(tokens, start) {
    var count = 0;
    for (var i = start; i < tokens.length; i++) {
        if (MOVE_RE.test(tokens[i])) {
            count++;
        }
    }
    return count;
}

function noHistory() {
    return { provided: false, complete: false, plies: 0 };
}

/**
 * 只从显式 UCI position 文本取事实，不根据 FEN 回合数或当前局面猜历史。
 * startpos 从开局开始，所以即使没有 moves 也是完整历史；FEN 之前的历史未知，
 * 只有出现 moves 段时才视为提供了“不完整历史”。
 */
function parseHistory(input, withHistory) {
    if (withHistory !== true || typeof input !== "string") {
        return noHistory();
    }
    var text = input.replace(/^\s+|\s+$/g, "");
    if (!text) {
        return noHistory();
    }
    var tokens = text.split(/\s+/);
    if (tokens[0] !== "position") {
        return noHistory();
    }
    if (tokens[1] === "startpos") {
        if (tokens.length === 2) {
            return { provided: true, complete: true, plies: 0 };
        }
        if (tokens[2] === "moves") {
            return { provided: true, complete: true, plies: countMoves(tokens, 3) };
        }
        return noHistory();
    }
    if (tokens[1] === "fen") {
        var movesAt = -1;
        for (var i = 2; i < tokens.length; i++) {
            if (tokens[i] === "moves") {
                movesAt = i;
                break;
            }
        }
        if (movesAt < 0) {
            return noHistory();
        }
        return { provided: true, complete: false, plies: countMoves(tokens, movesAt + 1) };
    }
    return noHistory();
}

/**
 * 给搜索结果附加可诊断的策略元数据。normalized 必须来自 normalize()。
 * 偏好避和而历史不完整时给出警告；完整历史或非避和偏好时 warning 为空。
 */
function metadata(normalized, input, withHistory) {
    var state = normalized && typeof normalized === "object" ? normalized : {};
    var style = typeof state.style === "string" ? state.style : "balanced";
    var drawPolicy = typeof state.drawPolicy === "string" ? state.drawPolicy : "neutral";
    var contempt = typeof state.contempt === "number" && isFinite(state.contempt) ? state.contempt : 0;
    var history = parseHistory(input, withHistory);
    var warning = drawPolicy === "avoid" && !history.complete ? HISTORY_WARNING : "";
    return {
        style: style,
        drawPolicy: drawPolicy,
        contempt: contempt,
        history: history,
        warning: warning
    };
}

/** 每次返回全新对象，调用方修改查询结果不会污染后续 API 返回值。 */
function profiles() {
    return [
        {
            id: "balanced",
            label: "稳健",
            description: "沿用原引擎的最佳着法选择。"
        },
        {
            id: "aggressive",
            label: "进攻",
            description: "评分接近时偏好将军、吃子与主动推进。"
        },
        {
            id: "conservative",
            label: "保守",
            description: "评分接近时偏好减少对方将军机会和无保护受攻子。"
        }
    ];
}

function drawPolicies() {
    return [
        {
            id: "avoid",
            label: "避和",
            description: "Contempt 40：尽量避免和棋，主动争胜。"
        },
        {
            id: "neutral",
            label: "中性",
            description: "Contempt 0：不额外影响和棋判断。"
        },
        {
            id: "seek",
            label: "保和",
            description: "Contempt -40：更愿意接受和棋。"
        }
    ];
}

module.exports = {
    normalize: normalize,
    metadata: metadata,
    profiles: profiles,
    drawPolicies: drawPolicies
};
