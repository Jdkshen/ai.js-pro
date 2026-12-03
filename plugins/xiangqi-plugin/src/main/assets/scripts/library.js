"use strict";

// Resolve only the AI.js Pro entry directory; never load old extracted projects.
function resolveScriptDir(plugin, sdk) {
    var path = null;
    try {
        if (plugin && typeof plugin.getMainScriptPath === "function") path = plugin.getMainScriptPath();
        else if (plugin && plugin.mainScriptPath != null) path = plugin.mainScriptPath;
    } catch (ignore) { }
    if (path) {
        path = String(path);
        return path.substring(0, Math.max(path.lastIndexOf("/"), path.lastIndexOf("\\")));
    }
    if (sdk && typeof sdk.scriptDir === "function") return String(sdk.scriptDir());
    throw new Error("AI.js Pro 未提供插件脚本目录");
}

module.exports = { resolveScriptDir: resolveScriptDir };
