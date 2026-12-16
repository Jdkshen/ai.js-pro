'use strict';
const assert = require('assert'), fs = require('fs'), path = require('path'), vm = require('vm');
const script = path.resolve(__dirname, '项目', 'main.js');
let ui;
const calls = [], view = {};
const loader = { cancel(v) { assert.strictEqual(v, view); return true; } };
const load = ['loadImageBitmap','loadImageDrawable','loadImageInto','loadImageIntoBackground'];
const clear = ['clearMemoryCache','clearDiskCache'];
for (const method of [...load, ...clear]) {
    loader[method] = { invoke(receiver, args, mode) {
        assert.strictEqual(receiver, loader);
        assert.strictEqual(mode, 'io');
        calls.push({method, args: Array.from(args)});
        if (args[1] === 'content://invalid') throw new Error('decode failed');
        return Promise.resolve(method);
    } };
}
const session = { getImageLoader: () => loader, getActivity: () => ({}), setActivityCallbacks() {} };
const context = vm.createContext({
    console, require, setTimeout, clearTimeout, setInterval: () => 1, clearInterval() {},
    __ajsScriptFile: script, __ajsEnableJavaCallbacks() {},
    $autojs: {java: {findClass: name => name.endsWith('NodeUiLocalSession') ? session : function Listener() {}}},
    __ajsRegisterModule: (_name, factory) => { ui = factory({host: () => ({ok:true, events:[]})}); }
});
vm.runInContext(fs.readFileSync(path.resolve(__dirname, '../../main/assets/node24/ui.js'), 'utf8'), context);
(async () => {
    const api = ui.imageLoader;
    await assert.rejects(api.loadImageBitmap(view, './a.png'), /Java UI/);
    class Test extends ui.Activity { get layoutXml() { return '<text/>'; } }
    ui.setMainActivity(Test);
    for (const name of load) {
        for (const src of ['./测试.png','content://local/key','https://example.invalid/img','/sdcard/image.png','data:image/png;base64,AA==']) {
            assert.strictEqual(await api[name](view, src), name);
            const expected = src.startsWith('.') ? path.resolve(path.dirname(script), src) : src;
            assert.deepStrictEqual(calls.at(-1), {method:name, args:[view, expected]});
        }
        await assert.rejects(api[name](view, null), /View/);
        await assert.rejects(api[name](view, 'content://invalid'), /decode failed/);
    }
    assert.strictEqual(api.cancel(view), true);
    for (const name of clear) {
        assert.strictEqual(await api[name](), name);
        assert.deepStrictEqual(calls.at(-1).args, []);
    }
    console.log('PASS ui.imageLoader: seven methods, async IO, script paths and failure propagation');
})().catch(e => { console.error(e); process.exitCode = 1; });
