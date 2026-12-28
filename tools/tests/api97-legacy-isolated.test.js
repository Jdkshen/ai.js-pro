// Validate the actual bridge entry points without touching Android system services.
'use strict';
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const assert = require('node:assert/strict');
const base = path.resolve(__dirname,'../../modules/engine/src/main');
const read = p=>fs.readFileSync(path.join(base,p),'utf8').replace(/\r\n/g,'\n');
const source = name=>read('assets/modules/__'+name+'__.js');
const rows=[];
function checked(e,n){rows.push([e,'global',n]);}
const calls=[];
const effect = key=>function(...args){calls.push([key,...args]);return 17;};
function test(engine, name, fn, expected) {
  calls.length=0;
  fn();
  assert.deepEqual(calls,[expected],name);
  checked(engine,name);
}
function section(text,start,end) {
  const pos=text.indexOf(start), stop=text.indexOf(end,pos+start.length);
  assert(pos>=0 && stop>pos, start); return text.slice(pos,stop);
}
const rh='rhino', q='quickjs';
const init=read('assets/init.js');
const rt={
  setScreenMetrics(){},requiresApi(){}, exit:effect('exit'), getClip:effect('read'),setClip:effect('write'),
  getRootShell(){return {KeyCode:effect('key'),Text:effect('text'),Screencap:effect('snap')};},
  floaty:{closeAll:effect('close'),requestPermission:effect('request')},
  engines:{stopAll:effect('stopAll'), stopAllAndToast:effect('stopNotify'),
    myEngine:()=>({getTag:()=>({arguments:{entrySet:()=>({iterator:()=>({hasNext:()=>false})})}})})},
  automator:{back:effect('back'),home:effect('home')}, events:{},
  debug:{dumpHprof:effect('heap'),dumpAndSendHprof:effect('send'),setMemoryLeakDetectionEnabled:effect('detect')},
  powerManager:{requestIgnoreBatteryOptimizations:effect('power')},
};
const ctx=vm.createContext({runtime:rt,android:{view:{KeyEvent:{}}},importClass(){},KeyEvent:{}});
ctx.global=ctx;
const exec=js=>vm.runInContext(js,ctx);
function legacy(name) {
  ctx.module={exports:null};
  exec(source(name));
  return ctx.module.exports(rt,ctx);
}
legacy('globals');
legacy('shell');
for (const name of ['exit','stop']) test(rh,name,()=>ctx[name](),['exit']);
test(rh,'getClip',()=>assert.equal(ctx.getClip(),17),['read']);
test(rh,'setClip',()=>ctx.setClip('Probe97'),['write','Probe97']);
for (const [name,value] of [['Back',4],['Home',3]]) test(rh,name,()=>ctx[name](),['key',value]);
for (const n of ['Text','Input']) test(rh,n,()=>ctx[n]('API 97'),['text','API 97']);
test(rh,'Screencap',()=>ctx.Screencap('test.png'),['snap','test.png']);
const floaty=legacy('floaty');
test(rh,'floaty.closeAll',()=>floaty.closeAll(),['close']);
test(rh,'floaty.requestPermission',()=>floaty.requestPermission(),['request']);
const engines=legacy('engines');
test(rh,'engines.stopAll',()=>engines.stopAll(),['stopAll']);
test(rh,'engines.stopAllAndToast',()=>engines.stopAllAndToast(),['stopNotify']);
exec(section(init,'global.__asGlobal__ =','\n    }\n')+'\n    };');
exec(source('automator').split('\n').find(s=>s.includes("global.__asGlobal__(runtime.automator, ['back'")));
for (const n of ['back','home']) test(rh,n,()=>ctx[n](),[n]);
for (const key of ['$debug','$power_manager']) {
  exec(init.split('\n').find(s=>s.trimStart().startsWith('global.'+key+' =')));
}
test(rh,'$debug.dumpHprof',()=>ctx.$debug.dumpHprof('test.hprof'),['heap','test.hprof']);
test(rh,'$debug.dumpAndSendHprof',()=>ctx.$debug.dumpAndSendHprof(),['send']);
test(rh,'$debug.setMemoryLeakDetectionEnabled',()=>ctx.$debug.setMemoryLeakDetectionEnabled(false),['detect',false]);
test(rh,'$power_manager.requestIgnoreBatteryOptimizations',()=>ctx.$power_manager.requestIgnoreBatteryOptimizations(),['power']);
const observed=['observeKey','observeNotification','observeToast','observeTouch','observeGesture','observeFingerprintGesture','onPrimaryClipChanged'];
for (const key of observed) rt.events[key]=effect(key);
const events=legacy('events');
for(const key of observed) {
  const args=key==='onPrimaryClipChanged'?[()=>{}]:[];
  test(rh,'events.'+key,()=>events[key](...args),[key,...args]);
}
ctx.app={};ctx.BroadcastReceivers={unregisterAll:effect('unregister')};
exec(section(source('app'),'app.unregisterAllBroadcastReceivers =','};')+'};');
test(rh,'app.unregisterAllBroadcastReceivers',()=>assert.equal(ctx.app.unregisterAllBroadcastReceivers(),17),['unregister']);
ctx.images={};ctx.javaImages={select:effect('select')};
exec(section(source('images'),'images.select =','}')+'};');
test(rh,'images.select',()=>ctx.images.select(),['select']);

const cpp=read('cpp/quickjs_jni.cpp');
const qctx=vm.createContext({rootShellCommand:effect('command'),__aiNativeGlobalAction:effect('action'),
  shell(cmd){calls.push(['shell',cmd]);return {code:0};}});
qctx.global=qctx;
qctx.g=qctx;
qctx.extend=Object.assign;
const qexec=js=>vm.runInContext(js,qctx);
qexec(section(cpp,'global.KeyCode = function','global.Power = function'));
qexec(cpp.split('\n').find(s=>s.includes('global.Input = function')));
qexec(section(cpp,'global.rawInput = (function ()','    })();')+'})();');
qexec(section(read('assets/modules/qjs-pro-compat.js'),'const keyCodes = {Home:','g.keys = extend(g.keys, keys);')+'g.keys = keys;');
for(const [name,value] of [['Back',4],['Home',3]]) {
  test(q,name,()=>qctx[name](),['command','input keyevent '+value]);
  test(q,'keys.'+name,()=>qctx.keys[name](),['shell','input keyevent '+value]);
  const n=name.toLowerCase();
  qexec(cpp.split('\n').find(s=>s.includes('global.'+n+' = function () { return __aiNativeGlobalAction')));
  test(q,n,()=>qctx[n](),['action',n]);
}
for (const n of ['Text','Input']) test(q,n,()=>qctx[n]('API 97'),['command',"input text 'API%s97'"]);
for (const [mod,key] of [['keys','Text'],['rawInput','text']]) test(q,mod+'.'+key,()=>qctx[mod][key]('API 97'),['shell',"input text 'API%s97'"]);
test(q,'Screencap',()=>qctx.Screencap('test.png'),['command','screencap -p test.png']);
console.log(JSON.stringify(rows));
