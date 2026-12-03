"use strict";

var engineModule = require("./engine.js");
var library = require("./library.js");
var REMOVED = "此版 AI.js Pro 象棋引擎插件不再附带旧工程、识别模板或棋规模块，请使用自己的工程接入 xq.engine";

function decodeJson(value) {
    if (typeof value !== "string") return value;
    try { return JSON.parse(value); } catch (ignore) { return null; }
}
function unavailable() { throw new Error(REMOVED); }

module.exports = function (plugin) {
    var sdk = plugin && typeof plugin.unwrap === "function" ? plugin.unwrap() : plugin;
    if (!sdk) throw new Error("AI.js Pro 没有传入插件 SDK 实例");
    var scriptDir = library.resolveScriptDir(plugin, sdk);
    var capabilities = decodeJson(typeof sdk.capabilities === "function" ? sdk.capabilities() : null) || {};
    capabilities.projectBundled = false;
    capabilities.boardAvailable = false;
    capabilities.rulesAvailable = false;
    return {
        version: capabilities.versionName == null ? "" : String(capabilities.versionName),
        capabilities: capabilities,
        paths: { scriptDir: scriptDir, glyphTemplates: null, templates: null },
        engine: engineModule.create(sdk),
        // Explicit compatibility errors; do not use stale host extraction files.
        rules: null,
        rulesError: REMOVED,
        board: { available: false, read: unavailable, readFile: unavailable,
            capture: unavailable, locate: unavailable, adapter: unavailable,
            locator: unavailable, releaseFrame: function () {}, release: function () {} },
        load: unavailable,
        installProject: function () { return { ok: false, code: "project-not-bundled", error: REMOVED }; },
        usePluginEngine: unavailable
    };
};
