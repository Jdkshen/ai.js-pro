'use strict';
const fs=require('fs'),path=require('path'),vm=require('vm'),assert=require('assert');
process.env.VIEWHOST_LIB_DIR=path.resolve(__dirname,'../../../apps/app/src/main/assets/mcp/viewhost/lib');
const harness=require('./zoom-regression').harness;
const integration=fs.readFileSync(path.join(process.env.VIEWHOST_LIB_DIR,'integration.js'),'utf8');
function setup(){
 const h=harness(), c=h.c;let nativeRestores=0;
 c.VH_CONFIG={sessionId:'owned',namespace:'aijs.viewhost.v1.owned.',assetVersion:'test',ownerId:'owner'};
 c.ui={run:fn=>fn()};c.engines={myEngine:()=>({id:7})};c.android.os={Process:{myPid:()=>9},Build:{VERSION:{SDK_INT:36}}};
 c.java.lang.Class={forName:()=>function(){}};
 c.Packages={com:{jdkshen:{aijspro:{viewhost:{ViewHostGeometry:{restoreTransforms:v=>{nativeRestores++;v.sx=0.8;v.sy=0.9;v.px=13;v.py=17;v.explicit=true;return true;}}}}}}};
 vm.runInContext(integration,c);
 c.relayoutPanel=()=>{};c.unwatchFocus=()=>{};c.findWinIndex=()=>-1;
 const item=h.item('owned page',1080,1800), parent=new c.android.widget.FrameLayout();
 const originalLayout=new c.android.widget.FrameLayout.LayoutParams(333,444);
 item.restoreRecord={parent,index:0,layout:originalLayout,viewRestored:false,transform:{scaleX:0.8,scaleY:0.9,pivotX:13,pivotY:17,explicit:true}};
 item.v.getPivotX=()=>item.v.px;item.v.getPivotY=()=>item.v.py;item.v.isPivotSet=()=>item.v.explicit;
 return {h,c,item,parent,originalLayout,restores:()=>nativeRestores};
}
const tests=[];function test(n,f){tests.push([n,f]);}
test('rejecting original parent rolls back hosted content and keeps retry record',()=>{
 const x=setup();x.parent.addView=()=>{throw new Error('original parent rejected add');};
 x.c.doUnhost(x.item);x.h.flushPosts();
 assert.equal(x.item.v.getParent(),x.item.wrap);assert.equal(x.item.hosted,true);assert(x.item.restoreRecord);
 assert.equal(x.restores(),0,'transform snapshot was consumed before placement succeeded');
 assert.equal(x.c.vhVerifyRestored(true),false);assert(x.c.vhLastUiError.includes('still hosted'));
});
test('retry restores original parent/index/layout and consumes transform only after placement',()=>{
 const x=setup(), add=x.parent.addView;let reject=true;
 x.parent.addView=function(){if(reject)throw new Error('first attempt rejects');return add.apply(this,arguments);};
 x.c.doUnhost(x.item);x.h.flushPosts();reject=false;x.c.vhLastUiError=null;
 x.c.doUnhost(x.item);x.h.flushPosts();
 assert.equal(x.c.vhVerifyRestored(true),true);assert.equal(x.item.v.getParent(),x.parent);
 assert.equal(x.item.v.getLayoutParams(),x.originalLayout);assert.equal(x.parent.indexOfChild(x.item.v),0);
 assert.equal(x.restores(),1);assert.equal(x.item.restoreRecord,null);assert.equal(x.item.hosted,false);
});
test('wrong restored transform blocks successful close proof',()=>{
 const x=setup();x.c.doUnhost(x.item);x.h.flushPosts();x.item.v.sx=0.5;
 assert.equal(x.c.vhVerifyRestored(true),false);assert(x.item.restoreRecord);assert(x.c.vhLastUiError.includes('transform'));
});
test('window restore failure remains pending and retry does not reattach restored content',()=>{
 const x=setup();let first=true,calls=0;const normal=x.c.vhRestoreWindowNow;
 x.c.vhRestoreWindowNow=()=>{calls++;if(first)throw new Error('window manager rejected');};
 x.c.doUnhost(x.item);x.h.flushPosts();assert.equal(x.item.v.getParent(),x.parent);assert(x.item.restoreRecord);
 const adds=x.item.v.stats.add;first=false;x.c.vhLastUiError=null;x.c.doUnhost(x.item);x.h.flushPosts();
 assert.equal(x.item.v.stats.add,adds);assert.equal(calls,2);assert.equal(x.c.vhVerifyRestored(true),true);
});
test('destroyed target is cleaned without reattaching to a dead parent',()=>{
 const x=setup();x.item.dead=true;x.parent.addView=()=>{throw new Error('must never touch destroyed parent');};
 x.c.doUnhost(x.item);x.h.flushPosts();assert.equal(x.item.restoreOutcome,'target_gone');assert.equal(x.item.v.getParent(),null);
 assert.equal(x.item.restoreRecord,null);assert.equal(x.c.vhVerifyRestored(true),true);
});
test('queue drain alone never marks failed restoration torn down',()=>{
 const x=setup(), runtime=fs.readFileSync(path.join(process.env.VIEWHOST_LIB_DIR,'runtime.js'),'utf8');
 const code=runtime.substring(runtime.indexOf('function teardownAndWait('),runtime.indexOf('function shutdown('));
 vm.runInContext(code,x.c);x.c._tornDown=false;x.c.wakeHost=false;x.c.flushLog=()=>{};x.c.restoreBackedOffHosts=()=>{};x.c.unregisterAutoHide=()=>{};
 x.c.drainUiQueue=()=>{x.h.flushPosts();return true;};
 const add=x.parent.addView;x.parent.addView=()=>{throw new Error('parent rejects');};
 assert.equal(x.c.teardownAndWait(100),false);assert.equal(x.c._tornDown,false);assert(x.item.restoreRecord);
 x.parent.addView=add;assert.equal(x.c.teardownAndWait(100),true);assert.equal(x.c._tornDown,true);
});
test('unconfirmed forced exit retains active identity and failure evidence',()=>{
 const x=setup(),values=new Map(), key='aijs.viewhost.v1.active';
 values.set(key,JSON.stringify({sessionId:'owned',active:true,status:'ready'}));values.set('viewhost.req.user','untouched');
 x.c._tornDown=false;x.c.vhLastUiError='parent rejected';
 x.c.java.lang.System={getProperty:k=>values.get(k)||null,setProperty:(k,v)=>values.set(k,v),clearProperty:k=>values.delete(k),
  getProperties:()=>({replace:(k,old,value)=>{if(values.get(k)!==old)return false;values.set(k,value);return true;},remove:()=>{throw new Error('must retain identity');}})};
 x.c.vhForget();assert.equal(JSON.parse(values.get(key)).status,'cleanup_failed');
 assert.equal(JSON.parse(values.get('aijs.viewhost.v1.owned.terminal')).restored,false);assert.equal(values.get('viewhost.req.user'),'untouched');
});
test('failed exit-button restore keeps processing requests; successful exit still stops',()=>{
 const runtime=fs.readFileSync(path.join(process.env.VIEWHOST_LIB_DIR,'runtime.js'),'utf8');
 const start=runtime.lastIndexOf('while (true) {'), end=runtime.indexOf('\ntry { vhForget();',start), loop=runtime.substring(start,end);
 function exercise(succeeds,throws) {
  let polls=0,attempts=0;
  const c={closed:false,exitFlag:true,_tornDown:false,VH_CONFIG:{namespace:'owned.'},lastSync:0,fastScanUntil:0,
   java:{lang:{System:{setProperty:()=>{}}}},shutdown:()=>{attempts++;if(succeeds)c.closed=true;if(throws){c._tornDown=true;throw new Error('normal script exit signal');}},
   pollRequests:()=>{polls++;c.closed=true;},sleepUntilWoken:()=>{},logAlways:()=>{}};
  vm.createContext(c);vm.runInContext(loop,c,{timeout:1000});return {polls,attempts};
 }
 assert.deepEqual(exercise(false,false),{polls:1,attempts:1});
 assert.deepEqual(exercise(true,false),{polls:0,attempts:1});
 assert.deepEqual(exercise(true,true),{polls:0,attempts:1});
});
let failures=0;for(const[n,f]of tests){try{f();console.log('PASS '+n);}catch(e){failures++;console.error('FAIL '+n+'\n'+e.stack);}}
console.log((tests.length-failures)+'/'+tests.length+' passed');process.exitCode=failures?1:0;
