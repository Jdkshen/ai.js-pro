// One contract across Rhino, QuickJS and Node. Resolve the bridge only when needed.
(function (g) {
    'use strict';
    var bridge;
    function convert(method, value, encoding) {
        if (typeof value !== 'string' && !(value instanceof String)) {
            throw new TypeError('$base64.' + method + ' 需要字符串');
        }
        var charset = encoding == null || encoding === '' ? 'UTF-8' : String(encoding);
        var name = 'com.stardust.autojs.runtime.api.ScriptBase64';
        if (!bridge) {
            if (typeof process !== 'undefined' && process.versions && process.versions.node) {
                bridge = g.$autojs.java.findClass(name);
            } else if (g.Java && typeof g.Java.type === 'function') {
                bridge = g.Java.type(name);
            } else {
                bridge = g.Packages.com.stardust.autojs.runtime.api.ScriptBase64;
            }
        }
        return String(bridge[method](String(value), charset));
    }
    g.$base64 = {
        encode: function (text, encoding) { return convert('encode', text, encoding); },
        decode: function (text, encoding) { return convert('decode', text, encoding); }
    };
    if (typeof g.base64 === 'undefined') g.base64 = g.$base64;
})(typeof globalThis === 'object' ? globalThis : global);
