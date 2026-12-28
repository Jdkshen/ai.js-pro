// The same SDK entry runs in Rhino, QuickJS and Node.
module.exports = function (plugin) {
    var sdk = typeof plugin.unwrap === 'function' ? plugin.unwrap() : plugin;
    function exec(command) {
        if (typeof command !== 'string' && !Array.isArray(command)) {
            throw new TypeError("FFmpeg 需要命令字符串或参数数组");
        }
        if (Array.isArray(command)) {
            for (var i = 0; i < command.length; i++) {
                if (typeof command[i] !== 'string') throw new TypeError('FFmpeg 参数必须是字符串');
            }
        }
        return JSON.parse(String(sdk.execJson(JSON.stringify(command))));
    }
    return { inProcess: { exec: exec }, exec: exec, getVersion: function () { return String(sdk.getVersion()); } };
};
