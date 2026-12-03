"use strict";
// Per-search clocks only. No guessed clock or hidden game state.
function integer(value, min, max) {
    return typeof value === "number" && isFinite(value) && Math.floor(value) === value && value >= min && value <= max;
}
function normalize(options) {
    var opts = options || {};
    if (opts.clock === undefined) {
        return opts.moveOverheadMs == null ? { ok: true, clock: null }
            : { ok: false, error: "moveOverheadMs requires clock mode" };
    }
    var c = opts.clock;
    if (!c || typeof c !== "object" || Array.isArray(c)) return { ok: false, error: "clock must be an object" };
    if (opts.movetime != null || opts.movetimeMs != null || (opts.depth != null && opts.depth !== 0) || opts.nodes != null)
        return { ok: false, error: "clock cannot be combined with movetime, depth or nodes" };
    var fields = { wtime: [1, 86400000], btime: [1, 86400000], winc: [0, 3600000],
        binc: [0, 3600000], movestogo: [0, 1000] };
    var clock = {};
    for (var key in fields) {
        var value = c[key] == null && key !== "wtime" && key !== "btime" ? 0 : c[key];
        if (!integer(value, fields[key][0], fields[key][1])) return { ok: false, error: "invalid clock." + key };
        clock[key] = value;
    }
    var overhead = opts.moveOverheadMs == null ? 100 : opts.moveOverheadMs;
    if (!integer(overhead, 0, 5000)) return { ok: false, error: "invalid moveOverheadMs" };
    if (opts.timeout != null && opts.timeoutMs != null && opts.timeout !== opts.timeoutMs)
        return { ok: false, error: "timeout and timeoutMs disagree" };
    var timeout = opts.timeoutMs != null ? opts.timeoutMs : opts.timeout;
    if (timeout != null && !integer(timeout, 0, 600000)) return { ok: false, error: "invalid clock timeout" };
    if (!timeout) timeout = Math.min(600000, Math.max(8000, Math.max(clock.wtime, clock.btime) + 2000));
    return { ok: true, clock: clock, overheadMs: overhead, timeoutMs: timeout };
}
function command(limits) {
    var c = limits.clock;
    return "go wtime " + c.wtime + " btime " + c.btime + " winc " + c.winc + " binc " + c.binc
        + (c.movestogo > 0 ? " movestogo " + c.movestogo : "");
}
function metadata(limits) {
    return { mode: "clock", clock: limits.clock, moveOverheadMs: limits.overheadMs, timeoutMs: limits.timeoutMs };
}
module.exports = { normalize: normalize, command: command, metadata: metadata };
