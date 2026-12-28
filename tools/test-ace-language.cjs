const assert=require('node:assert/strict'), fs=require('node:fs'), path=require('node:path'), vm=require('node:vm');
const folder=path.resolve(__dirname,'../apps/app/src/main/assets/editor/ace/language');
const workspace=new Map([['/workspace/helper.js','exports.answer = { value: 42, label: "ok" };']]);
const messages=[];
const sandbox={console,setTimeout,clearTimeout,Map,Set,Date,performance,URL,
    location:{href:'https://editor.aijspro.local/language/service.js?workspace=test-root'},self:null};
sandbox.self=sandbox;
sandbox.postMessage=m=>messages.push(m);
sandbox.XMLHttpRequest=class {
    open(method,url){this.url=decodeURIComponent(url.split('?')[0]);
        if(url.startsWith('/workspace/'))assert(url.includes('?workspace=test-root'),'workspace context retained by reused worker');}
    send(){const name=path.basename(this.url), local=this.url.startsWith('/language/')?path.join(folder,name):null;
        this.responseText=local && fs.existsSync(local)?fs.readFileSync(local,'utf8'):workspace.get(this.url);
        this.status=this.responseText===undefined?404:200;}
};
const context=vm.createContext(sandbox);
sandbox.importScripts=(...names)=>names.forEach(name=>vm.runInContext(fs.readFileSync(path.join(folder,name),'utf8'),context,{filename:name}));
vm.runInContext(fs.readFileSync(path.join(folder,'service.js'),'utf8'),context,{filename:'service.js'});
let id=0, version=0;
function notify(method,params){sandbox.onmessage({data:{jsonrpc:'2.0',method,params}});}
function open(text){version++;notify('textDocument/didOpen',{textDocument:{uri:'main.js',version,text}});}
function request(method,extra={}){
    const key=++id;
    sandbox.onmessage({data:{jsonrpc:'2.0',id:key,method,params:{textDocument:{uri:'main.js',version},...extra}}});
    const message=messages.findLast(m=>m.id===key);
    assert(message && !message.error,JSON.stringify(message));return message.result;
}
open('const person = { name: "Ada", age: 25 };\nperson.');
let items=request('textDocument/completion',{position:{line:1,character:7}});
assert(items.some(i=>i.label==='name') && items.some(i=>i.label==='age'),'inferred object properties');
open('const names = ["a", "b"];\nnames.');
items=request('textDocument/completion',{position:{line:1,character:6}});
assert(items.some(i=>i.label==='map'),'standard ES library');
open('toast(');
const signature=request('textDocument/signatureHelp',{position:{line:0,character:6}});
assert(signature.signatures.some(s=>s.label.includes('message')),'Android API signature');
open('const helper = require("./helper");\nhelper.answer.');
items=request('textDocument/completion',{position:{line:1,character:14}});
assert(items.some(i=>i.label==='value'),'relative CommonJS module');
workspace.set('/workspace/helper.js','exports.answer = { changed: true };');
items=request('textDocument/completion',{position:{line:1,character:14}});
assert(items.some(i=>i.label==='changed') && !items.some(i=>i.label==='value'),'changed sibling file');
const exactColorSample = path.resolve(__dirname,
    '../apps/app/src/main/assets/sample/Rhino 引擎/图片与图色处理/精确找色.js');
open(fs.readFileSync(exactColorSample, 'utf8'));
request('textDocument/diagnostic');
const drawingDiagnostics = messages.findLast(m => m.method === 'textDocument/publishDiagnostics');
assert.deepEqual(Array.from(drawingDiagnostics.params.diagnostics), [],
    'Rhino Canvas and Paint globals are available to the editor worker');
function diagnostics(text) {
    open(text);
    request('textDocument/diagnostic');
    const report=messages.findLast(m=>m.method==='textDocument/publishDiagnostics');
    assert.equal(report.params.version,version);
    return Array.from(report.params.diagnostics);
}
function members(expr) {
    open(expr);
    return Array.from(request('textDocument/completion',{position:{line:0,character:expr.length}}),i=>i.label);
}
const controllerSample=path.resolve(folder,'../../../sample/Rhino 引擎/项目与打包/悬浮控制/main.js');
assert.deepEqual(diagnostics(fs.readFileSync(controllerSample,'utf8')),[],
    'Rhino floating controller sample, including XML layout and dynamic view IDs');
const init=fs.readFileSync(path.resolve(__dirname,'../modules/engine/src/main/assets/init.js'),'utf8');
const aliases=init.match(/var aliasNames\s*=\s*\[([^\]]+)\]/)[1].match(/\w+/g);
assert(aliases.includes('floaty') && aliases.includes('engines') && aliases.includes('ui'));
assert.deepEqual(diagnostics(aliases.map(name=>'void $'+name+';').join('\n')),[],
    'the worker must recognize the Pro names exposed by the engine bootstrap');
for (const [name,method] of [['ui','layout'],['floaty','checkPermission'],['engines','startFloatingController'],
        ['dialogs','confirm'],['files','read']]) {
    const names=members(name+'.');
    assert(names.includes(method),name+'.'+method);
    assert.deepEqual(members('$'+name+'.'),names,'alias member completion for '+name);
}
const controllerCall='$engines.startFloatingController(';
open(controllerCall);
const controllerHelp=request('textDocument/signatureHelp',{position:{line:0,character:controllerCall.length}});
assert(controllerHelp.signatures.some(s=>s.label.includes('path: string') && s.label.includes('runImmediately')));
assert(members(controllerCall+'"worker.js").').includes('isRunning'));
assert.deepEqual(diagnostics('let ocr = $ocr.create({}); const $java = $autojs.java;'),[],
    'local variables may shadow runtime modules');
assert.deepEqual(diagnostics('floaty.window("<frame/>", {x: 20, visible: false});'),[],
    'QuickJS supports optional initial window properties');
assert(diagnostics('$engines.startFloatingController(42)').some(d=>d.code===2345),'invalid controller argument');
assert(diagnostics('$ui.layout(<vertical><text /></horizontal>)').some(d=>d.code===17002),'unbalanced XML');
assert(diagnostics('$floatz.checkPermission()').some(d=>[2304,2552].includes(d.code)),'misspelled global');
open('const broken = ;');
request('textDocument/diagnostic');
const d=messages.findLast(m=>m.method==='textDocument/publishDiagnostics');
assert(d.params.diagnostics.some(d=>d.severity===1),'syntax error diagnostic');
assert.equal(d.params.version,version,'diagnostic version');
notify('textDocument/didClose',{textDocument:{uri:'main.js'}});
assert.equal(request('textDocument/completion',{position:{line:0,character:0}}),null,'closed document released');
open('const fresh = { nextProperty: 1 };\nfresh.');
items=request('textDocument/completion',{position:{line:1,character:6}});
assert(items.some(i=>i.label==='nextProperty'),'worker reused after document switch');
console.log('PASS: inferred properties, standard library, API signature, module resolution, sibling refresh, diagnostics');
