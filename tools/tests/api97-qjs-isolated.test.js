'use strict';

// Execute the production QuickJS bootstrap and its ordered compatibility assets
// with memory-only host endpoints. This checks JS contracts, not Android privileges.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const base = path.resolve(__dirname, '../../modules/engine/src/main');
const read = name => fs.readFileSync(path.join(base, name), 'utf8');
const cpp = read('cpp/quickjs_jni.cpp');
const java = read('java/com/stardust/autojs/engine/QuickJsHostBridge.java');
const bootstrap = cpp.match(/const char kBootstrapScript\[\] = R"JS\(([\s\S]*?)\)JS";/)[1];
const modules = java.match(/String\[\] assets = \{([^}]+)\}/)[1].match(/modules\/[\w.-]+\.js/g);
const compat = modules.map(file => read('assets/'+file)).join('\n;\n');
const g = {};
const calls = [];
let clip = null;
for (const name of bootstrap.match(/__aiNative\w+/g)) g[name] = () => 0;
// The bootstrap captures getClip directly, unlike the other late-bound endpoints.
endpoint('GetClip',()=>clip);
endpoint('SetClip',value=>{clip=value;});
g.__aiNativeJavaContextHandle = () => 1;
g.__aiNativeModernModulesScript = () => compat;
g.__aiNativeEnginesMyEngineId = () => '{"handle":0,"id":97}';
g.__aiNativeDeviceInfo = key => key === 'sdkInt' ? '34' : '';
vm.runInNewContext(bootstrap, g, {filename:'QuickJS bootstrap',timeout:3000});

const results = [];
function record(name, answer) {
    return (...args) => {
        calls.push([name,...args]);
        return typeof answer === 'function' ? answer(...args) : answer;
    };
}
function endpoint(suffix, answer) {
    const symbol = '__aiNative' + suffix;
    assert(cpp.includes('"'+symbol+'"'), 'missing JNI registration '+symbol);
    g[symbol] = record(suffix,answer);
}
function check(name, test, access='global') {
    calls.length = 0;
    test();
    results.push([access,name]);
}
function expect(...expected) {
    assert.deepEqual(calls,expected);
}
const platform = {
    debug: {
        dumpHprof: record('dumpHprof','/memory/test.hprof'),
        dumpAndSendHprof: record('dumpAndSendHprof','/memory/test.zip'),
        setMemoryLeakDetectionEnabled: record('leak')
    },
    powerManager: {requestIgnoreBatteryOptimizations:record('battery')}
};
const scriptService = {
    stopAll: record('stopModern'), stopAllAndToast: record('stopModernToast'),
    getEngines: record('getEngines',[])
};
function forEngine(id) {
    assert.equal(id,97);
    return {
        getRuntime: () => platform,
        sjbcCall: record('sjbc','{"ok":true,"steps":17,"prints":["probe"]}')
    };
}
g.Java.type = name => {
    switch(name) {
        case 'com.stardust.autojs.engine.QuickJsHostBridge':
        case 'com.stardust.autojs.engine.QuickJsApiExtensions':
            return {forEngine};
        case 'com.stardust.autojs.ScriptEngineService':
            return {getInstance:()=>scriptService};
        case 'android.widget.Toast':
            return {makeText(context,text,duration) {
                assert.equal(context,g.context);
                return {show:()=>{calls.push(['toastJava',text,duration]);}};
            }};
        default: throw Error('unexpected Java service '+name);
    }
};
for (const [method, file] of [['dumpHprof','test.hprof'],['dumpAndSendHprof','test.zip']]) {
    check('debug.'+method,()=>{
        assert.equal(g.debug[method](file),'/memory/'+file);
        expect([method,file]);
    });
}
check('debug.setMemoryLeakDetectionEnabled',()=>{
    assert.equal(g.debug.setMemoryLeakDetectionEnabled(true),undefined);
    assert.equal(g.debug.setMemoryLeakDetectionEnabled(false),undefined);
    expect(['leak',true],['leak',false]);
});
check('power_manager.requestIgnoreBatteryOptimizations',()=>{
    assert.equal(g.power_manager.requestIgnoreBatteryOptimizations(false,'local.test'),undefined);
    expect(['battery',false,'local.test']);
});
for (const key of ['run','runEntry']) {
    check('sjbc.'+key,()=>{
        const data=key==='run'?g.sjbc.run('test.sjbc'):g.sjbc.runEntry('test.sjbc',2);
        assert.equal(data.ok,true);
        assert.equal(data.steps,17);
        assert.deepEqual([...data.prints],['probe']);
        assert.throws(()=>g.sjbc[key](''),/需要非空路径/);
        expect(['sjbc',key,'test.sjbc',key==='run'?'':'2']);
    });
}
for (const [module,method,suffix] of [
    ['device','cancelVibration','DeviceCancelVibration'],
    ['device','wakeUp','DeviceWakeUp'],
    ['engines','stopAllAndToast','EnginesStopAllAndToast'],
    ['floaty','closeAll','FloatyCloseAll'],
    ['floaty','requestPermission','FloatyRequestPermission'],
    ['pikafish','stop','PikafishStop'],
    ['pikafish','quit','PikafishQuit']
]) {
    endpoint(suffix);
    check(module+'.'+method,()=>{
        assert.equal(g[module][method](),undefined);
        expect([suffix]);
    });
}
endpoint('DeviceVibrate');
check('device.vibrate',()=>{
    assert.equal(g.device.vibrate('37'),undefined);
    assert.equal(g.device.vibrate(),undefined);
    expect(['DeviceVibrate',37],['DeviceVibrate',200]);
});
endpoint('EnginesStopAll',4);
check('engines.stopAll',()=>{
    assert.equal(g.engines.stopAll(),4);
    expect(['EnginesStopAll']);
});
endpoint('DrawClose');
endpoint('DrawUpdate');
check('drawing.update',()=>{
    assert.equal(g.drawing.update([{bounds:{x:3,y:4,width:8,height:12},label:'probe',score:.9}],97),undefined);
    assert.equal(calls.length,1);
    assert.equal(calls[0][0],'DrawUpdate');
    const [rect]=JSON.parse(calls[0][1]);
    assert.deepEqual([rect.x1,rect.y1,rect.x2,rect.y2,rect.label,rect.score],[3,4,11,16,'probe',.9]);
    assert.equal(calls[0][2],'97');
});
for (const method of ['clear','hide']) {
    check('drawing.'+method,()=>{
        g.drawing.drawLine(1,2,3,4);
        assert.equal(g.drawing[method](),undefined);
        g.drawing.update();
        expect(method==='clear'?['DrawUpdate','[]','']:['DrawClose'],['DrawUpdate','[]','']);
    });
}
let timer=0;
const active=new Set();
g.__aiNativeSetInterval=()=>{active.add(++timer);return timer;};
g.__aiNativeClearTimer=id=>active.delete(id);
endpoint('EventsStopAll');
for (const [part,kind] of Object.entries({
    Clip:'clip',FingerprintGesture:'fingerprint_gesture',Gesture:'gesture',Key:'key',
    Notification:'notification',Toast:'toast',Touch:'touch'
})) {
    const key='observe'+part;
    check('events.'+key,()=>{
        endpoint('EventsObserve',false);
        assert.equal(g.events[key](),false);
        assert.equal(active.size,0);
        endpoint('EventsObserve',true);
        assert.equal(g.events[key](),true);
        assert.equal(active.size,1);
        g.events.stopObserving();
        assert.equal(active.size,0);
        expect(['EventsObserve',kind],['EventsObserve',kind],['EventsStopAll']);
    });
}
endpoint('WebCreate',17);
endpoint('WebCall','{"t":"s","v":"about:blank"}');
for (const scope of ['','web.']) {
    check(scope+'newInjectableWebView',()=>{
        const view=(scope?g.web:g).newInjectableWebView();
        view.loadData('test');
        assert.equal(view.getUrl(),'about:blank');
        expect(['WebCreate',true],['WebCall',17,'loadData','["test","text/html","utf-8"]'],
               ['WebCall',17,'getUrl','[]']);
    });
}
endpoint('YoloIsAvailable',true);
endpoint('YoloLoad',81);
endpoint('YoloClose',true);
check('YoloDetector',()=>{
    assert.throws(()=>new g.YoloDetector(),/created by yolo.load/);
    const y=g.yolo.load({model:'test.onnx',inputSize:160,threads:1});
    assert(y instanceof g.YoloDetector);
    assert.equal(y.isClosed(),false);
    assert.equal(y.close(),true);
    assert.equal(y.isClosed(),true);
    expect(['YoloIsAvailable','opencv'],['YoloLoad','opencv','test.onnx','','',160,160,1],['YoloClose',81]);
});
const modern = g.require('engines');
g.context = {getSystemService(name) {
    assert.equal(name,'clipboard');
    return {
        hasPrimaryClip:record('has',()=>clip!==null),
        clearPrimaryClip:record('clear',()=>{clip=null;})
    };
}};
check('setClip',()=>{
    assert.equal(g.setClip(42),undefined);
    assert.equal(clip,'42');
    expect(['SetClip','42']);
});
check('getClip',()=>{
    clip='abc';
    assert.equal(g.getClip(),'abc');
    expect(['GetClip']);
});
const clipboard=g.require('clip_manager');
check('clip_manager.setClip',()=>{
    assert.equal(clipboard.setClip('测试'),undefined);
    assert.equal(clip,'测试');
    expect(['SetClip','测试']);
},'require');
check('clip_manager.getClip',()=>{
    clip=null;
    assert.equal(clipboard.getClip(),null);
    clip='读';
    assert.equal(clipboard.getClip(),'读');
    expect(['has'],['has'],['GetClip']);
},'require');
check('clip_manager.hasClip',()=>{
    clip='yes';
    assert.equal(clipboard.hasClip(),true);
    clip=null;
    assert.equal(clipboard.hasClip(),false);
    expect(['has'],['has']);
},'require');
check('clip_manager.clearClip',()=>{
    clip='clear me';
    assert.equal(clipboard.clearClip(),undefined);
    assert.equal(clip,null);
    expect(['clear']);
},'require');
endpoint('SharedBusEmit',true);
check('engines.broadcast',()=>{
    assert.equal(modern.broadcast('hello',3,{id:44}),undefined);
    assert.throws(()=>modern.broadcast('bad',undefined),/JSON serializable/);
    expect(['SharedBusEmit','__ai_modern_broadcast__:hello','{"name":"__ai_modern_broadcast__:hello","args":[3,{"id":44}]}'],
           ['getEngines']);
},'require');
check('engines.stopAll',()=>{
    assert.equal(modern.stopAll(),undefined);
    assert.equal(modern.stopAll({toast:true}),undefined);
    expect(['stopModern'],['stopModernToast']);
},'require');
endpoint('Toast');
check('toast.showToast',()=>{
    const t=g.require('toast');
    assert.equal(t.showToast(17),undefined);
    assert.equal(t.showToast('long',{duration:'long'}),undefined);
    expect(['Toast','17'],['toastJava','long',1]);
},'require');
console.log(JSON.stringify(results));
