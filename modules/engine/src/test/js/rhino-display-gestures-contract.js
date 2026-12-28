"use strict";

const assert = require("node:assert/strict");
const factory = require("../../main/assets/modules/__automator__.js");
const calls = [];
function unexpected() { throw new Error("Unexpected main-display action"); }
const runtime = {
    getScriptDisplay: () => ({id: 37}),
    getScreenMetrics: unexpected,
    automator: {
        swipe: unexpected,
        press: unexpected,
        gesture: (...args) => calls.push(["single", ...args]),
        gestureAsync: (...args) => calls.push(["async", ...args]),
        gestures: unexpected,
        gesturesAsync: unexpected,
        displayGestures(json, async) {
            calls.push(["multi", JSON.parse(json), async]);
            return true;
        }
    }
};
const api = factory(runtime, {__asGlobal__() {}});
const curve = [120, [10, 40], [80, 42], [210, 90]];
const hold = [50, 130, [130, 90]];
api.gesture(...curve);
api.gestureAsync(...curve);
assert.equal(api.gestures(curve, hold), true);
api.gesturesAsync(curve, hold);
assert.deepEqual(calls, [
    ["single", 0, ...curve],
    ["async", 0, ...curve],
    ["multi", [curve, hold], false],
    ["multi", [curve, hold], true]
]);
runtime.automator.displayGestures = () => { throw new Error("VD_DISPLAY_CHANGED"); };
assert.throws(() => api.gestures(curve), /VD_DISPLAY_CHANGED/);
assert.throws(() => api.gesturesAsync(curve), /VD_DISPLAY_CHANGED/);
console.log("PASS Rhino virtual display gestures bridge");
