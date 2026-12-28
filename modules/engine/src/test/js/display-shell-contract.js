// Exercise the per-run adapters. No Android shell, child process or live device is used.
'use strict';
const assert = require('node:assert/strict');
const vm = require('node:vm');
const path = require('node:path');
const fs = require('node:fs');
const assets = path.resolve(__dirname, '../../main/assets');
const read = name => fs.readFileSync(path.join(assets, 'modules', name + '.js'), 'utf8');
const calls = [];
const result = cmd => {
  calls.push(cmd);
  return { code: 0, result: '', error: '' };
};
const rhino = { getScriptDisplay: () => ({}), shell: result };
const r = { shizuku: require(path.join(assets, 'modules/shizuku-api.js'))({}, rhino) };
r.shell = require(path.join(assets, 'modules/__shell__.js'))(rhino, r);
r.shell('input keyevent 4', true);
r.shell('input keyevent 3', {adb:true});
r.shizuku.shell('input text xyz');
assert.throws(() => r.shell('input tap 1 1', {displayId:0}), /VD_SHELL_UNSUPPORTED/);
assert.deepEqual(calls.splice(0), ['input keyevent 4', 'input keyevent 3', 'input text xyz']);

const stub = {module:{}, com:{jdkshen:{aijspro:{BuildConfig:{}}}},
  Packages:{com:{stardust:{autojs:{core:{content:{}}}}}}, android:{content:{Intent:function () {}}}, importClass(){},
  shell() {throw new Error('unexpected physical shell');} };
vm.runInNewContext(read('__app__'), stub);
const app = stub.module.exports({app:{},scriptDisplay:{},shell(cmd,root) {
  assert.equal(root, 0);
  return cmd === "am start  -n 'com.example/.Main'" ? result(cmd) : {code:-1,error:'VD_SHELL_UNSUPPORTED'};
}}, {context:{getPackageManager:() => ({getPackageInfo:() => ({})}), getPackageName:() => 'test'},__asGlobal__(){}});
const target = {root:true,packageName:'com.example',className:'.Main'};
app.startActivity(target);
assert.deepEqual(calls.splice(0), ["am start  -n 'com.example/.Main'"]);
assert.throws(() => app.startActivity({...target,displayId:0}), /VD_DISPLAY_MISMATCH/);
assert.throws(() => app.startActivity({...target,action:'SHOW'}), /VD_SHELL_UNSUPPORTED/);
assert.throws(() => app.startService(target), /VD_SHELL_UNSUPPORTED/);
assert.throws(() => app.sendBroadcast(target), /VD_SHELL_UNSUPPORTED/);

const q = vm.createContext({shell: result, __aiNativeShellIsShizukuAvailable: () => true});
vm.runInContext('const __aiDisplayShell = true;\n' + read('shizuku-api') + '\n' + read('qjs-pro-compat'), q);
q.shizuku.shell('input text xyz');
q.$shell('input keyevent 4', {root:true});
q.Tap(11,22);
q.Text('hello world');
q.__aiModernModules.shell('input keyevent 3');
assert.throws(() => new q.Shell(), /VD_SHELL_UNSUPPORTED/);
assert.throws(() => new q.RootAutomator2(), /VD_SHELL_UNSUPPORTED/);
assert.throws(() => q.shizuku.shell('input tap 1 2', {display:0}), /VD_SHELL_UNSUPPORTED/);
assert.deepEqual(calls.splice(0), ['input text xyz','input keyevent 4','input tap 11 22','input text "hello world"','input keyevent 3']);

globalThis.__ajsDisplayShell = true;
globalThis.__autojsHost = raw => {
  const req = JSON.parse(raw);
  if (req.kind === 'poll') return JSON.stringify({ok:true,value:{$events:[]}});
  if (req.kind === 'lifecycle') return JSON.stringify({ok:true,value:true});
  assert.equal(req.kind, 'shell');
  assert.equal(req.action, 'display');
  return JSON.stringify({ok:true, value:result(req.command)});
};
require(path.join(assets, 'node24/prelude.js'));
require(path.join(assets, 'node24/modules/root_automator.js'));
(async () => {
  const shell = require('shell');
  await shell.exec('input text xyz', {root:true});
  await require('shizuku').shell('input keyevent 4');
  await globalThis.$shell('input keyevent 3', {shizuku:true});
  await shell.Tap(11,22);
  await shell.InputText('hello world');
  assert.throws(() => shell.createShell(), /VD_SHELL_UNSUPPORTED/);
  assert.throws(() => require('root_automator'), /VD_SHELL_UNSUPPORTED/);
  await assert.rejects(shell.exec('input tap 1 2', {displayId:0}), /VD_SHELL_UNSUPPORTED/);
  assert.deepEqual(calls, ['input text xyz','input keyevent 4','input keyevent 3',"input tap '11' '22'","input text 'hello%sworld'"]);
  console.log('PASS Rhino/QuickJS/Node display shell wrappers');
})().catch(error => {console.error(error); process.exitCode = 1;});
