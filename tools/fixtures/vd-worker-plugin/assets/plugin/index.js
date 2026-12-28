module.exports = function (plugin) {
    return {
        probe: function () { return JSON.parse(String(plugin.probe())); },
        finish: function () { return Boolean(plugin.finish()); }
    };
};
