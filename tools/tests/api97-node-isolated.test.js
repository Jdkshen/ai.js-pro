'use strict';

// Probe the shipped Node API, intercepting only its native/process boundary.
// No Android connection, external process, real timer or real clipboard.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const {EventEmitter} = require('node:events');
const {Console} = require('node:console');
const {Writable} = require('node:stream');

const assets = path.resolve(__dirname, '../../modules/engine/src/main/assets/node24');
const ids = [];
const calls = [];
const exits = [];
let terminal = '';
let clip = 'test-only';
let imageId = 100;
let wrongRequest = false;
let answer = true;

function java(req) {
    switch (req.op) {
        case 'class': return {$class: req.name};
        case 'newRef': return {$obj: 1, $class: req.cls};
        case 'context': return {$obj: 2, $class: 'android.content.Context'};
        case 'member': return {kind: req.name.startsWith('$') ? 'missing' : 'method'};
        case 'static':
        case 'call':
            if (req.method === 'getPackageName') return 'org.api97';
            if (req.method === 'parse') return {$obj: 3, $class: 'android.net.Uri'};
            if (req.method === 'setData' || req.method === 'addFlags') return {$obj: 1, $class: 'android.content.Intent'};
            if (req.method === 'startActivity') return null;
    }
    throw new Error('Unexpected Java request ' + JSON.stringify(req));
}

function nativeResult(req) {
    switch (req.kind) {
        case 'java': return java(req);
        case 'app':
            if (req.action === 'getClipboard') return clip ?? '';
            if (req.action === 'hasClipboard') return clip !== null;
            if (req.action === 'clearClipboard') { clip = null; return true; }
            if (req.action === 'setClipboard') { clip = req.args[0]; return true; }
            if (req.action === 'toast' || req.action === 'requestIgnoreBatteryOptimizations') return answer;
            break;
        case 'device': return {wakeUp: answer};
        case 'engines':
            if (req.action === 'stopAll') return 2;
            if (req.action === 'list') return [{id: 11}, {id: 12}];
            if (req.action === 'my') return {id: 11};
            if (req.action === 'emit') return true;
            break;
        case 'automation':
            if (req.action === 'findNodes') return [{path:[0],id:'a',scrollable:true}, {path:[1],id:'b',scrollable:true}];
            if (req.action === 'captureIndependent') {
                return {status:'frame', image:{id:++imageId, width:10, height:8},
                    meta:{requestId:wrongRequest ? 'wrong' : req.requestId, displayId:4, epoch:'x', timebase:'uptimeMillis',
                        observedAt:7, source:'PIXEL_COPY_FLOATING', transport:'raw', independent:true, cached:false, width:10, height:8}};
            }
            return answer;
        case 'image':
        case 'notification':
        case 'accessibility':
        case 'lifecycle': return answer;
        case 'shell': return {code:0,error:''};
    }
    throw new Error('Unexpected native request ' + JSON.stringify(req));
}

function host(raw) {
    const req = JSON.parse(raw);
    calls.push(req);
    if (req.kind === 'ui' && req.op === 'floatingWindow') {
        return JSON.stringify({ok:true,overlayId:'w1',text:req.text,x:req.x,y:req.y});
    }
    return JSON.stringify({ok:true,value:nativeResult(req)});
}

const sink = new Writable({write(data, encoding, done) { terminal += data.toString(); done(); }});
sink.isTTY = true;
const proc = Object.assign(new EventEmitter(), {
    cwd: () => '/memory', exit: code => exits.push(code), env:{}, versions:{}, platform:'android', hrtime:process.hrtime
});
const loader = {
    builtinModules: [],
    _load(id) {
        if (id === 'module' || id === 'node:module') return loader;
        if (/^(node:)?(path|events|util|url)$/.test(id)) return require(id);
        throw new Error('Blocked module ' + id);
    }
};
const noop = () => {};
const timer = () => ({ref:noop, unref:noop});
const ctx = vm.createContext({
    process:proc, console:new Console({stdout:sink,stderr:sink}), __ajsDisplayShell:true, __autojsHost:host,
    Buffer, URL, URLSearchParams, TextEncoder, TextDecoder, require:id=>loader._load(id),
    setTimeout:timer, setInterval:timer, setImmediate:timer, clearTimeout:noop, clearInterval:noop, clearImmediate:noop
});
for (const script of ['prelude','modules/console','modules/images','modules/accessibility_extra','modules/floating_window','modules/legacy-runtime']) {
    vm.runInContext(fs.readFileSync(path.join(assets, script + '.js'), 'utf8'), ctx, {filename:script + '.js'});
}

async function check(kind, id, test) {
    calls.length = 0;
    answer = true;
    wrongRequest = false;
    try {
        await test();
        ids.push([kind, id]);
        console.log(kind + ' ' + id);
    } catch (error) {
        process.exitCode = 1;
        console.error(kind, id, error.stack, JSON.stringify(calls));
    }
}
const checkModule = (id, test) => check('require',id,test);
const appCall = (action,...args) => ({kind:'app',action,args});
const uiCall = (action,params={}) => ({kind:'ui',op:'floatingWindow',action,...params});
const overlay = {text:'test',x:17,y:21};

async function main() {
    await check('global','console.clear',()=>{
        terminal = '';
        // Node's built-in Console skips ANSI rendering when the parent terminal is dumb.
        const old = process.env.TERM;
        try {
            process.env.TERM = 'xterm';
            assert.equal(ctx.console.clear(), undefined);
        } finally {
            if (old === undefined) delete process.env.TERM;
            else process.env.TERM = old;
        }
        assert.equal(terminal, '\x1b[1;1H\x1b[0J');
    });
    await check('global','toast',()=>{
        assert.equal(ctx.toast('test'),undefined);
        assert.deepEqual(calls,[appCall('toast','test')]);
    });
    for (const kind of ['global','require']) {
        const api = name => kind === 'global' ? ctx[name] : ctx.require(name);
        await check(kind, 'app.getClipboard',()=>{
            assert.equal(api('app').getClipboard(), 'test-only');
            assert.deepEqual(calls,[appCall('getClipboard')]);
        });
        for (const method of ['stopAll','stopAllAndToast']) {
            await check(kind, 'engines.' + method,()=>{
                assert.equal(api('engines')[method](),2);
                assert.deepEqual(calls,[{kind:'engines',action:'stopAll',args:{}}]);
            });
        }
        await check(kind, 'engines.broadcast',()=>{
            assert.equal(api('engines').broadcast('topic',97),undefined);
            assert.deepEqual(calls.filter(c=>c.action==='emit'), [11,12].map(target=>({
                kind:'engines',action:'emit',args:{target,event:'topic',args:[97]}
            })));
        });
        await check(kind,kind==='global'?'exit':'lang.exit',()=>{
            exits.length = 0;
            (kind==='global'?ctx:api('lang')).exit(12);
            assert.deepEqual(exits,[12]);
            assert.deepEqual(calls, [
                {kind:'lifecycle',action:'exitRequested',args:{code:12}},
                {kind:'lifecycle',action:'prepareExit',args:{}}
            ]);
        });
        await check(kind,'images.captureIndependent',async()=>{
            const images = api('images');
            const frame = await images.captureIndependent({waitMs:97});
            const req = calls[0];
            assert.ok(req.requestId);
            assert.deepEqual(req,{kind:'automation',action:'captureIndependent',requestId:req.requestId,trace:false,waitMs:97});
            assert.equal(frame.status,'frame');
            assert.equal(frame.meta.requestId,req.requestId);
            assert.equal(frame.image.width,10);
            assert.equal(frame.image.getHeight(),8);
            frame.image.recycle();
            assert.deepEqual(calls.at(-1),{kind:'image',action:'recycle',id:imageId});
            wrongRequest = true;
            const bad = await images.captureIndependent({waitMs:97});
            assert.equal(bad.status,'reset');
            assert.equal(bad.reason,'VD_UNPROVEN_FRAME');
            assert.deepEqual(calls.at(-1),{kind:'image',action:'recycle',id:imageId});
        });
    }

    for (const method of ['setClip','getClip','hasClip','clearClip']) {
        await checkModule('clip_manager.' + method,()=>{
            const clips = ctx.require('clip_manager');
            if (method === 'setClip' || method === 'clearClip') {
                const next = method === 'setClip' ? 'demo' : null;
                assert.equal(method === 'setClip' ? clips.setClip(next) : clips.clearClip(),undefined);
                assert.equal(clip,next);
                assert.deepEqual(calls,[method === 'setClip' ? appCall('setClipboard',next) : appCall('clearClipboard')]);
            } else {
                clip = 'demo';
                assert.equal(clips[method](), method==='getClip' ? 'demo' : true);
                assert.deepEqual(calls,[appCall(method==='getClip' ? 'getClipboard' : 'hasClipboard')]);
                clip = '';
                if (method === 'hasClip') assert.equal(clips.hasClip(),true);
                clip = null;
                assert.equal(clips[method](), method==='getClip' ? '' : false);
            }
        });
    }
    await checkModule('power_manager.requestIgnoreBatteryOptimizations',()=>{
        assert.equal(ctx.require('power_manager').requestIgnoreBatteryOptimizations(true,'org.api97'),true);
        assert.deepEqual(calls,[appCall('requestIgnoreBatteryOptimizations','org.api97',true)]);
    });
    await checkModule('power_manager.wakeUp',()=>{
        assert.equal(ctx.require('power_manager').wakeUp(),true);
        assert.deepEqual(calls,[{kind:'device',action:'wakeUp',args:{}}]);
        answer = false;
        assert.equal(ctx.require('power_manager').wakeUp(),false);
    });
    for (const action of ['back','home','scrollBackward','scrollForward']) {
        await checkModule('accessibility.'+action,async()=>{
            const a11y = ctx.require('accessibility');
            if (action.startsWith('scroll')) {
                assert.equal(await a11y[action](1),true);
                assert.deepEqual(calls,[{kind:'automation',action:'findNodes',selector:{scrollable:true}},
                    {kind:'automation',action:'nodeAction',selector:{path:[1],id:'b'},index:0,actionName:action,arguments:[]}]);
            } else {
                assert.equal(await a11y[action](),true);
                assert.deepEqual(calls,[{kind:'automation',action}]);
                answer = false;
                assert.equal(await a11y[action](),false);
            }
        });
    }
    for (const action of ['show','close','closeAll']) {
        await checkModule('floating_window.'+action,()=>{
            const fw = ctx.require('floating_window');
            const handle = fw.show(overlay);
            assert.equal(handle.overlayId,'w1');
            assert.deepEqual({text:handle.text,x:handle.x,y:handle.y},overlay);
            assert.deepEqual(calls,[uiCall('show',overlay)]);
            if (action !== 'show') {
                assert.equal(action==='close' ? fw.close(handle) : fw.closeAll(),true);
                assert.deepEqual(calls.at(-1),uiCall(action,action==='close'?{overlayId:'w1'}:{}));
            }
        });
    }
    for (const [module,method,action] of [
        ['floating_window','manageDrawOverlays','android.settings.action.MANAGE_OVERLAY_PERMISSION'],
        ['notification','goToNotificationListenerSettings','android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS']
    ]) {
        await checkModule(module+'.'+method,()=>{
            const isOverlay = module === 'floating_window';
            assert.equal(ctx.require(module)[method](),isOverlay?true:undefined);
            const intent = calls.find(c=>c.op==='newRef');
            assert.equal(intent.cls,'android.content.Intent');
            assert.deepEqual(intent.args,[action]);
            const call = name => calls.find(c=>c.method===name);
            if (isOverlay) {
                assert.deepEqual(call('parse').args,['package:org.api97']);
                assert.deepEqual(call('setData').args,[{$obj:3}]);
            }
            assert.deepEqual(call('addFlags').args,[0x10000000]);
            assert.deepEqual(call('startActivity').args,[{$obj:1}]);
        });
    }
    for (const action of ['cancelAll','stopListeningNotifications','requestListeningNotifications']) {
        await checkModule('notification.'+action,async()=>{
            const notes = ctx.require('notification');
            if (action === 'requestListeningNotifications') {
                const service = await notes[action]({field:'test'});
                assert.equal(service.on('notification',noop),service);
                assert.equal(service.off('notification',noop),service);
                assert.deepEqual(calls,[{kind:'accessibility',action:'subscribe'},{kind:'notification',action,field:'test'}]);
            } else {
                assert.equal(await notes[action](),true);
                assert.deepEqual(calls,[{kind:'notification',action}]);
            }
        });
    }
    for (const [name,args,command] of [
        ['InputText',['a b'],"input text 'a%sb'"], ['SendKey',[4],"input keyevent '4'"],
        ['Swipe',[3,7,8,9,110],"input swipe '3' '7' '8' '9' '110'"], ['Tap',[3,7],"input tap '3' '7'"]
    ]) {
        await checkModule('shell.'+name,async()=>{
            assert.equal(await ctx.require('shell')[name](...args),undefined);
            assert.deepEqual(calls,[{kind:'shell',action:'display',command}]);
        });
    }
}
const watchdog = setTimeout(() => {
    console.error("Unresolved isolated API probe");
    process.exit(1);
}, 15000);
main().then(() => {
    assert.equal(ids.length, 36);
    assert.equal(new Set(ids.map(pair => JSON.stringify(pair))).size, ids.length);
    console.log(JSON.stringify(ids));
}).catch(e => {
    process.exitCode = 1;
    console.error(e);
}).finally(() => clearTimeout(watchdog));
