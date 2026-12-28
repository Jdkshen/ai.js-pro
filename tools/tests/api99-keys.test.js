'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const root = path.resolve(__dirname, '../../modules/engine/src/main');
const read = file => fs.readFileSync(path.join(root, file), 'utf8');
const cwd = read('cpp/quickjs_jni.cpp');
const boot = cwd.match(/const char kBootstrapScript\[\] = R"JS\(([\s\S]*?)\)JS";/)[1];

function make(engine, display=false, sdk=37) {
    const calls = [], opts = {permission:true, result:0, demand:false};
    function run(cmd, via) {
        calls.push([cmd,via]);
        return {code:opts.result, result:'', error:opts.result ? 'timeout' : ''};
    }
    const shizuku = {
        hasPermission:() => opts.permission,
        getState:() => ({provider:'internal-adb', selected:true, backendOnDemand:opts.demand}),
        shell:cmd=>run(cmd,'adb')
    };
    const g = {device:{sdkInt:sdk},shizuku};
    if (engine==='rhino') {
        g.module = {};
        vm.runInNewContext(read('assets/modules/__shell__.js'),g);
        g.shell = g.module.exports({
            getScriptDisplay:() => display ? {id:99} : null,
            getRootShell:() => ({KeyCode:n=>run('input keyevent '+n,display?'virtual':'root')})
        },g);
    } else {
        for (const name of boot.match(/__aiNative\w+/g)) g[name] = () => 0;
        g.__aiNativeJavaContextHandle = () => 1;
        g.__aiNativeShellExecute = (cmd,su,adb) => JSON.stringify(run(cmd, adb?'adb':su?'root':display?'virtual':'normal'));
        g.__aiNativeShellIsRootAvailable = () => true;
        g.__aiNativeModernModulesScript = () => (display?'const __aiDisplayShell=true;\n':'') +
            read('assets/modules/qjs-pro-compat.js');
        vm.runInNewContext(boot,g);
        g.shizuku=shizuku;
        g.device={sdkInt:sdk};
    }
    return {g, calls, opts};
}
const actions = {Home:3,Menu:82,Power:26,Camera:27,VolumeDown:25,VolumeUp:24,OK:23};
for (const e of ['rhino','quickjs']) {
    test(e+' uses an authorized route and sends one main-display key per call', () => {
        const {g,calls}=make(e);
        for (const [name,code] of Object.entries(actions)) {
            const r=g[name]();
            if (e==='rhino') assert.equal(r,undefined); else assert.equal(r.code,0);
            assert.deepEqual(calls.shift(),['input -d 0 keyevent '+code,'adb']);
            if (e==='quickjs') {
                assert.equal(g.keys[name](),true);
                assert.deepEqual(calls.shift(),['input -d 0 keyevent '+code,'adb']);
            }
        }
        assert.equal(calls.length,0);
    });
    test(e+' never retries a failed command; user-selected root and paired standby work', () => {
        const {g,calls,opts}=make(e);
        opts.result=1;
        assert.throws(()=>g.Power(), /timeout/);
        assert.deepEqual(calls.splice(0),[['input -d 0 keyevent 26','adb']]);
        opts.result=0;
        g.shell.setDefaultOptions({root:true});
        g.Home();
        g.shell.setDefaultOptions({});
        opts.permission=false;
        g.Home();
        opts.demand=true;
        g.Home();
        assert.deepEqual(calls.map(c=>c[1]),['root','root','adb']);
    });
    test(e+' uses pre-Q syntax on older systems', () => {
        const {g,calls}=make(e,false,28);
        g.VolumeUp();
        assert.deepEqual(calls,[['input keyevent 24','adb']]);
    });
    test(e+' explicit adb shortcuts never send unknown keys through su', () => {
        const {g,calls} = make(e);
        g.shell.setDefaultOptions({adb:true});
        assert.throws(()=>g.KeyCode('24;exit'), /ADB/);
        assert.throws(()=>g.KeyCode(32109), /ADB/);
        if (e==='quickjs') assert.equal(g.rawInput.key('24;exit'),false);
        assert.equal(calls.length,0);
    });
    test(e+' virtual scripts never run these commands as physical-shell actions', () => {
        const {g,calls}=make(e,true);
        for (const k in actions) g[k]();
        if (e==='quickjs') { g.rawInput.roll(0,1); g.keys.Power(); }
        assert.ok(calls.length>=7 && calls.every(c=>c[1]==='virtual'&&!c[0].includes('-d 0')));
    });
}
test('QuickJS raw input retains boolean results and rejects nonnumeric offsets', () => {
    const {g,calls,opts}=make('quickjs');
    assert.equal(g.rawInput.roll(1.2,-2),true);
    assert.equal(g.rawInput.roll('2;exit',3),false);
    opts.result=1;
    assert.equal(g.rawInput.key(24),false);
    assert.equal(g.rawInput.roll(5,0),false);
    assert.deepEqual(calls,[['input -d 0 roll 1 -2','adb'],['input -d 0 keyevent 24','adb'],['input -d 0 roll 5 0','adb']]);
});
