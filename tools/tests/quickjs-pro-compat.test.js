'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');

const base = path.resolve(__dirname, '../../modules/engine/src/main');
const read = file => fs.readFileSync(path.join(base, file), 'utf8');
const cpp = read('cpp/quickjs_jni.cpp');
const bootstrap = cpp.match(/const char kBootstrapScript\[\] = R"JS\(([\s\S]*?)\)JS";/)[1];
const host = read('java/com/stardust/autojs/engine/QuickJsHostBridge.java');
const assets = host.match(/String\[\] assets = \{([^}]+)\}/)[1].match(/modules\/[\w.-]+\.js/g);

test('real bootstrap and asset order expose compatibility APIs without loading Java eagerly', () => {
    const env = {};
    for (const name of bootstrap.match(/__aiNative\w+/g)) env[name] = () => 0;
    env.__aiNativeJavaContextHandle = () => 1;
    env.__aiNativeModernModulesScript = () => assets.map(file => read('assets/' + file)).join('\n;\n');
    vm.runInNewContext(bootstrap, env);
    for (const name of ['auto','app','automator','colors','events','threads','ui','images','http','crypto','timers','work_manager']) {
        assert.equal(env['$' + name], env[name], name);
    }
    assert.equal(typeof env.runtime.loadDex, 'function');
    assert.equal(typeof env.runtime.loadJar, 'function');
    assert.equal(typeof env.runtime.cwd, 'function');
    assert.equal(Object.isFrozen(env.runtime), true);
    assert.equal(env.requestScreenCaptureAsync, env.images.requestScreenCaptureAsync);
    let sensorRegistrations = 0;
    env.__aiNativeSensorsRegister = () => { sensorRegistrations++; return -1; };
    assert.throws(() => env.sensors.on('light', null), /listener must be a function/);
    assert.equal(sensorRegistrations, 0);
    assert.equal(typeof env.ui.bindStudioSlider, 'function');
    assert.equal(typeof env.ui.registerWidget, 'function');
    assert.equal(typeof env.$notifications.build, 'function');
    assert.equal(typeof env.$work_manager.addDailyTask, 'function');
    assert.equal(env.timers.addOneTimeTask, env.timers.addDisposableTask);
    assert.equal(typeof env.colors.isSimilar, 'function');
    assert.equal(env.colors.isSimilar, env.$colors.isSimilar);
    assert.equal(typeof env.$images.matchFeatures, 'function');
    assert.equal(typeof env.$http.postMultipart, 'function');
    assert.equal(typeof env.rawInput, 'function');
    assert.equal(typeof env.rawInput.tap, 'function');
    for (const name of ['automator','rawInput','util','crypto','zips','sqlite','context','io','web','continuation']) {
        assert.ok(env[name], name);
        assert.equal(env.require(name), env[name], name);
    }
    assert.equal(env.require('@autojs/opencv'), env.opencv);
    assert.equal(env.$engines, env.engines);
    assert.equal(env.require('engines').startFloatingController, env.engines.startFloatingController);
    assert.equal(typeof env.require('engines').broadcast, 'function');
    assert.equal(typeof env.$engines.startFloatingController, 'function');
});

test('virtual stream uses ordinary native frames and only releases owned handles', () => {
    const env = {}, sent = [], released = [];
    for (const name of bootstrap.match(/__aiNative\w+/g)) env[name] = () => 0;
    env.__aiNativeJavaContextHandle = () => 1;
    env.__aiNativeModernModulesScript = () => assets.map(file => read('assets/' + file)).join('\n;\n');
    env.__aiNativeFrameStream = json => {
        const query = JSON.parse(json);
        sent.push(query);
        if (query.op === 'open') return '{"id":8}';
        assert.equal(query.id, 8);
        if (query.op === 'stats') return '{"copies":1}';
        if (query.op === 'close') return '{}';
        if (query.options.after) return '{"status":"unchanged","ref":"a","cursor":"v2"}';
        return '{"status":"frame","ref":"a","cursor":"v1","image":{"id":7,"width":23,"height":32}}';
    };
    env.__aiNativeFramePixel = (id, x, y) => { assert.deepEqual([id, x, y], [7, 9, 10]); return 0xff336699; };
    env.__aiNativeFindColor = (...args) => {
        assert.deepEqual(args, [7, 0xff336699, 0, 0, 0, 23, 32]);
        return {x:9, y:10};
    };
    env.__aiNativeReleaseFrame = id => { released.push(id); return true; };
    vm.runInNewContext(bootstrap, env);
    assert.equal(env.images.openFrameStream, env.$images.openFrameStream);
    assert.throws(() => env.images.openFrameStream({displayId: -1}), /displayId/);
    const stream = env.images.openFrameStream({displayId: 72});
    const first = stream.read({region: [60, 70, 23, 32], waitMs: 180, compare:'exact'});
    assert.ok(first.image instanceof env.NativeFrame);
    assert.equal(first.image.getWidth(), 23);
    assert.equal(first.image.getHeight(), 32);
    assert.equal(env.images.pixel(first.image, 9, 10), 0xff336699);
    assert.equal(env.images.findColor(first.image, '#336699', {threshold:0}).x, 9);
    const next = stream.read({after:first.cursor});
    assert.equal(next.status, 'unchanged');
    assert.equal(next.image, undefined);
    assert.equal(next.ref, first.ref);
    assert.equal(stream.stats().copies, 1);
    assert.equal(stream.close(), true);
    assert.equal(stream.close(), false);
    assert.throws(() => stream.read(), /CLOSED/);
    assert.equal(first.image.pixel(9, 10), 0xff336699);
    first.image.recycle();
    first.image.recycle();
    assert.deepEqual(released, [7]);
    assert.throws(() => first.image.pixel(9, 10), /recycled/);
    assert.deepEqual(sent[0], {op:'open',displayId:72});
    assert.deepEqual(sent[1].options, {region:[60,70,23,32],waitMs:180,compare:'exact'});
    assert.equal(sent[2].options.after, 'v1');
});

function load(fields) {
    const env = Object.assign({console: {},runtime: {},auto() {},ui: {},images: {}},fields);
    vm.runInNewContext(read('assets/modules/qjs-pro-compat.js'), env);
    return env;
}

test('floating controller leaves default directory to host and preserves custom paths and arguments', () => {
    const calls = [], controller = {};
    const bridge = {startFloatingController(file, data, cwd, run) {
        calls.push({file, data: JSON.parse(data), cwd, run});
        return controller;
    }};
    const env = load({
        engines: {myEngine: () => ({id:7})},
        Java: {type: () => ({forEngine: id => {assert.equal(id, 7); return bridge;}})},
        files: {path: p => path.posix.resolve('/project', p)}
    });
    assert.throws(() => env.engines.startFloatingController(123), /path/);
    assert.throws(() => env.engines.startFloatingController(' '), /path/);
    assert.throws(() => env.engines.startFloatingController('x', {arguments: []}), /arguments/);
    assert.equal(env.$engines.startFloatingController('sub/child.js', null, null), controller);
    assert.deepEqual(calls[0], {file:'sub/child.js', data:{path:[]}, cwd:'', run:false});
    const config = {path:['lib','/shared'], workingDirectory:'work', delay:1, interval:2, loopTimes:3,
        arguments:{nested:{values:['yes',null]}}};
    assert.equal(env.engines.startFloatingController('./child.js', config, {runImmediately:true}), controller);
    assert.deepEqual(calls[1], {
        file:'./child.js', cwd:'work', run:true,
        data:{path:['lib','/shared'], delay:1, interval:2, loopTimes:3, arguments:config.arguments}
    });
    assert.deepEqual(config.path, ['lib','/shared']);
    env.engines.startFloatingController('../sibling.js', {path:'../lib', workingDirectory:'../work'});
    assert.deepEqual(calls[2], {file:'../sibling.js', data:{path:['../lib']}, cwd:'../work', run:false});
});

test('root and adb must use their own backends and validate the uid', () => {
    let permission = false, uid = '10123\n';
    const calls = [];
    const env = load({
        shizuku: {isAvailable: () => true,hasPermission: () => permission},
        shell: (cmd,opts) => { calls.push({cmd,opts}); return {code:0,result:uid}; }
    });
    assert.equal(env.shell.checkAccess('adb'),false);
    assert.equal(calls.length,0);
    permission = true;
    assert.equal(env.shell.checkAccess('adb'),false);
    assert.equal(calls.at(-1).opts.shizuku,true);
    assert.equal(env.shell.checkAccess('root'),false);
    assert.equal(calls.at(-1).opts.root,true);
    uid = '2000\n';
    assert.equal(env.shell.checkAccess('adb'),true);
    assert.equal(env.shell.checkAccess('root'),false);
    uid = '0\n';
    assert.equal(env.shell.checkAccess('root'),true);
    env.shell.setDefaultOptions({root:true});
    env.shell('example',{adb:true});
    assert.equal(calls.at(-1).opts.shizuku,true);
    assert.equal(calls.at(-1).opts.root,false);
    assert.throws(() => env.shell.checkAccess('unknown'), /Shell/);
});

test('registered leaf widgets merge attributes, preserve ids and run callbacks in order', () => {
    let xml, label;
    const events = [];
    const view = {setText(t) { label=t; }};
    const env = load({ui: {
        layout(value) { xml=value;return 4; },
        run(fn) { fn(); },
        findView(id) { return id === 'test' ? view : null; }
    }});
    class Button extends env.ui.Widget {
        constructor() {
            super();
            this.defineAttr('caption', (v,key,value) => { events.push(key);v.setText(value); });
        }
        render() { return '<button id="inner" w="36" />'; }
        onViewCreated(v) { assert.equal(v,view);events.push('created'); }
        onFinishInflation() { events.push('finished'); }
    }
    env.ui.registerWidget('my-button', Button);
    assert.equal(env.ui.layout('<vertical><my-button id="test" w="56" caption="Hello"/></vertical>'),4);
    assert.equal(xml,'<vertical><button id="test" w="56"/></vertical>');
    assert.equal(label,'Hello');
    assert.deepEqual(events,['created','caption','finished']);
});

test('multi-color checks honor offsets and stop at the first mismatch', () => {
    const calls = [];
    const env = load({images:{detectsColor(image,color,x,y,t) { calls.push([image,color,x,y,t]);return color!==3; }}});
    assert.equal(env.$images.detectsMultiColors(42,5,6,1,[[2,-1,2],[-1,0,3],[0,1,4]],{threshold:9}),false);
    assert.deepEqual(calls,[[42,1,5,6,9],[42,2,7,5,9],[42,3,4,6,9]]);
});

test('QuickJS uses an engine dispatcher for native broadcasts and suppresses stale deliveries', () => {
    const registrations = new Map(), received = [];
    let dispatch, n = 0;
    const bridge = {
        registerBroadcast(actions,categories,schemes,permission,exported,callback,token) {
            assert.equal(callback,41);
            assert.equal(typeof token,'number');
            assert.equal(exported,false);
            const id = 'bcr-' + ++n;
            registrations.set(id,token);
            return JSON.stringify({id,actions,categories,schemes,permission,exported});
        },
        unregisterBroadcast(id) { return registrations.delete(id); }
    };
    const sandbox = {
        console, __engine__:{name:'QuickJS'}, app:{viewFile(){}},
        engines:{myEngine:()=>({id:7})},
        __aiRegisterCallback(fn) { assert.equal(dispatch,undefined);dispatch=fn;return 41; },
        Java:{type(name) {
            assert.equal(name,'com.stardust.autojs.engine.QuickJsApiExtensions');
            return {forEngine(id) { assert.equal(id,7);return bridge; }};
        }}
    };
    vm.runInNewContext(read('assets/modules/pro-modern-compat.js'),sandbox);
    vm.runInNewContext(read('assets/modules/pro-modern-platform.js'),sandbox);
    const app = sandbox.app;
    const first = app.registerBroadcastReceiver('test.intent',intent=>received.push(intent.action));
    const second = app.registerBroadcastReceiver('other',{
        onReceive:()=>{throw new Error('receiver threw');},onError:err=>received.push(err.message)
    });
    const token = registrations.get(first.id);
    dispatch(token,{action:'test.intent'});
    dispatch(registrations.get(second.id),{action:'other'});
    assert.equal(first.unregister(),true);
    assert.equal(first.active,false);
    assert.equal(first.unregister(),false);
    dispatch(token,{action:'late'});
    assert.equal(app.unregisterBroadcastReceiver('foreign-id'),false);
    assert.equal(app.unregisterAllBroadcastReceivers(),1);
    assert.equal(second.active,false);
    assert.equal(registrations.size,0);
    assert.deepEqual(received,['test.intent','receiver threw']);
});

test('temporary image copies are released when comparison throws', () => {
    const cleanup = [];
    const bridge = {
        copyImage(mat) { return {recycle() { cleanup.push('image:' + mat.id); }}; },
        getImages() { return {getSimilarity(){ throw new Error('native failure'); }}; }
    };
    const env = load({
        Java:{type: () => ({forEngine:()=>bridge})},
        engines:{myEngine:()=>({id:2})},
        images:{toMat(id) { return {id,release() { cleanup.push('mat:' + id); }}; }}
    });
    assert.throws(() => env.images.getSimilarity('a','b'), /native failure/);
    assert.deepEqual(cleanup,['image:b','mat:b','image:a','mat:a']);
});
