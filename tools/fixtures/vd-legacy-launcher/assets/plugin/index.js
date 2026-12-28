module.exports = function (plugin) {
    return {
        probe: function () { return JSON.parse(String(plugin.probe())); }
    };
};
