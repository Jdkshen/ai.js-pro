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
 c.Packages.com.jdkshen.aijspro.viewhost.ViewHostUi={runBefore:(deadline,work)=>{work();return true;}};
 vm.runInContext(integration,c);
 c.relayoutPanel=()=>{};c.unwatchFocus=()=>{};c.findWinIndex=()=>-1;
 const item=h.item('owned page',1080,1800), parent=new c.android.widget.FrameLayout();
 const originalLayout=new c.android.widget.FrameLayout.LayoutParams(333,444);
 item.restoreRecord={parent,index:0,layout:originalLayout,viewRestored:false,transform:{scaleX:0.8,scaleY:0.9,pivotX:13,pivotY:17,explicit:true}};
 item.v.getPivotX=()=>item.v.px;item.v.getPivotY=()=>item.v.py;item.v.isPivotSet=()=>item.v.explicit;
 return {h,c,item,parent,originalLayout,restores:()=>nativeRestores};
}
const tests=[];function test(n,f){tests.push([n,f]);}
test('polling rejects stale requests before UI dispatch and preserves one retryable controller',()=>{
 const {c,item}=setup(),ns=c.VH_CONFIG.namespace,key='aijs.viewhost.v1.active';
 c.context={getPackageName:()=>'app'};c.VH_CONFIG.generation='test-generation';
 const props=new Map([[key,JSON.stringify(c.VH_CONFIG)]]),writes=[];
 c.java.lang.System={getProperty:k=>props.get(k),setProperty:(k,v)=>props.set(k,v),
  clearProperty:k=>props.delete(k),getProperties:()=>({
   stringPropertyNames:()=>({toArray:()=>[...props.keys()]}),
   replace:(k,old,value)=>{if(props.get(k)!==old)return false;props.set(k,value);
    if(k===key)writes.push(JSON.parse(value).lifecycle);return true;},
   remove:(k,old)=>props.get(k)===old&&props.delete(k)
  })};
 const js=fs.readFileSync(path.join(process.env.VIEWHOST_LIB_DIR,'runtime.js'),'utf8');
 vm.runInContext(js.slice(js.indexOf('function pollRequests('),js.indexOf('var lastSync = 0;')),c);
 c.REQ_PREFIX=ns+'req.';c.RES_PREFIX=ns+'res.';c.vhStopRequests=0;c.vhClosingLaunches=[];
 c.vhClosedAfterRestore=false;c.vhConfirmedStops=()=>0;c._tornDown=false;c.closed=false;
 let attempts=0;
 c.teardownAndWait=()=>{attempts++;if(attempts===1)return false;
  item.hosted=false;item.restoreRecord=null;c._tornDown=true;c._winClosed=true;c.vhClosedAfterRestore=true;return true;};
 function command(action,seq,generation='test-generation'){
  props.set(c.REQ_PREFIX+seq,JSON.stringify({action,seq,sessionId:'owned',generation,requestId:'caller',deadline:Date.now()+1500}));
  c.pollRequests();assert(!props.has(ns+'running'));assert.equal(c.vhInFlight,null);
  const reply=JSON.parse(props.get(c.RES_PREFIX+seq));
  assert.equal(reply.requestId,'caller');assert.equal(reply.seq,seq);assert.equal(reply.generation,'test-generation');
  return reply;
 }
 c.vhPublishReady();assert.equal(writes[0],'READY');
 assert.equal(command('close','stale','old').error.code,'GENERATION_MISMATCH');
 assert.equal(attempts,0);
 const first=command('close','one').data;
 assert.equal(first.cleanupRetryable,true);assert.equal(first.lifecycle,'CLEANUP_FAILED');
 assert.equal(command('state','read').data.lifecycle,'CLEANUP_FAILED');
 assert.equal(command('host','invalid').error.code,'SERVICE_CLOSING');
 const last=command('close','two').data;
 assert.equal(last.lifecycle,'CLOSED');assert.equal(last.cleanupRetryable,false);
 assert.equal(attempts,2);assert.equal(writes.filter(v=>v==='CLOSING').length,2);
 c.vhForget();assert.equal(props.has(key),false);
 assert.equal(JSON.parse(props.get(ns+'terminal')).closed,true);
});
test('window collapse and target restoration are independent of the session lifecycle',()=>{
 const {c,item}=setup(); c.context={getPackageName:()=>'app'}; c.vhLifecycle='READY';
 c.collapsed=true;item.hosted=true;
 assert.equal(c.vhInfo().windowState,'COLLAPSED');assert.equal(c.vhAttachment(item),'HOSTED');
 item.hosted=false;assert.equal(c.vhAttachment(item),'RESTORE_PENDING');
 item.restoreRecord=null;item.restoreOutcome='restored';
 assert.equal(c.vhAttachment(item),'RESTORED');assert.equal(c.vhInfo().lifecycle,'READY');
 c.collapsed=false;assert.equal(c.vhInfo().windowState,'EXPANDED');
 c._winClosed=true;assert.equal(c.vhInfo().windowState,'CLOSED');
});
test('queued UI work requires the original session, generation and request identity',()=>{
 const {c}=setup();c.vhCurrent=()=>true;c.VH_CONFIG.generation='first';c.vhInFlightId='id';
 const request={sessionId:'owned',generation:'first',requestId:'id',deadline:Date.now()+4000};
 c.vhInFlight=request;assert.strictEqual(c.vhRequestLive(request),true);
 for(const field of ['sessionId','generation','requestId']){
  const replaced={...request,[field]:'other'};c.vhInFlight=replaced;assert.strictEqual(c.vhRequestLive(replaced),false);
 }
 c.vhInFlight={...request};assert.strictEqual(c.vhRequestLive(request),false);
});
test('a UI rendezvous refuses expired, cancelled and late work from a superseded command',()=>{
 const {c}=setup(), real=c.Packages.com.jdkshen.aijspro.viewhost.ViewHostUi;
 let ran=0, late;
 c.vhInFlight={deadline:Date.now()+900};c.vhCurrent=()=>true;
 real.runBefore=(deadline,fn)=>{assert.equal(deadline,c.vhInFlight.deadline);late=fn;return false;};
 assert.throws(()=>c.vhUi(()=>ran++),e=>e.viewhostCode==='UI_TIMEOUT');
 c.vhInFlight=null;late();assert.equal(ran,0);
 real.runBefore=(deadline,fn)=>{fn();return true;};
 c.vhInFlight={deadline:Date.now()-1};
 assert.throws(()=>c.vhUi(()=>ran++),e=>e.viewhostCode==='SESSION_LOST');
 c.vhInFlight={deadline:Date.now()+900};c.vhCurrent=()=>false;
 assert.throws(()=>c.vhUi(()=>ran++),e=>e.viewhostCode==='SESSION_LOST');
 assert.equal(ran,0);
});
test('an old controller cannot publish or clear a replacement with the same public session ID',()=>{
 const {c}=setup(),key='aijs.viewhost.v1.active';
 c.VH_CONFIG.generation='previous';
 const current=JSON.stringify({...c.VH_CONFIG,generation:'replacement'});
 const values=new Map([[key,current]]);
 c.java.lang.System={getProperty:k=>values.get(k),setProperty:(k,v)=>values.set(k,v)};
 assert.throws(()=>c.vhPublishReady(),e=>e.viewhostCode==='SESSION_LOST');
 c.vhForget();assert.equal(values.get(key),current);assert.equal(values.size,1);
});
function activity(key) {
 return {key,isDestroyed:()=>false,isFinishing:()=>false,
  equals(other){return !!other&&other.key===key;},getClass:()=>({getSimpleName:()=>'ViewHostScriptExecuteActivity'})};
}
test('two wrappers for the same Activity retain one stable target across scans',()=>{
 const {c}=setup(); c.reg.length=0;
 const cv=new c.android.widget.FrameLayout();cv.addView(new c.android.widget.FrameLayout());
 c._regSeq=0;c.autoHost=false;c.hideHost=false;
 c.quickCheckWins=c.scanNewWindows=()=>{};
 c.scanActivities=()=>[{a:activity('mine'),cv,background:true}];
 c.sync();
 const target=c.vhOwnTargetId(c.reg[0]);
 c.sync();
 assert.equal(c.reg.length,1);
 assert.equal(c.vhOwnTargetId(c.vhLaunchedTarget(activity('mine'))),target);
});
test('embedded children keep their launch identity without a system task or shared overlay token',()=>{
 const {c}=setup();
 const identity=(ticket,background=true)=>c.vhActivityIdentity({background,a:{
  getParent:()=>({}),getIntent:()=>({getStringExtra:()=>ticket}),getTaskId:()=>-1
 }});
 const first=identity('ticket-a');
 assert(first);
 assert(c.vhSameActivityIdentity(first,identity('ticket-a')));
 assert(!c.vhSameActivityIdentity(first,identity('ticket-b')));
 assert.equal(identity(''),null);
 assert.equal(identity('ticket-a',false),null);
});
test('ticket selects the exact live Activity, not a matching name or current item',()=>{
 const {c,item}=setup();item.a=activity('unrelated');item.background=true;
 const mine={a:activity('mine'),background:true,name:item.name,v:{}};
 c.reg.push(mine);
 assert.strictEqual(c.vhLaunchedTarget(activity('mine')),mine);
 assert.throws(()=>c.vhLaunchedTarget(null),e=>e.viewhostCode==='VIEW_NOT_READY');
 assert.throws(()=>c.vhLaunchedTarget(activity('other')),e=>e.viewhostCode==='TARGET_GONE');
 mine.a.isFinishing=()=>true;
 assert.throws(()=>c.vhLaunchedTarget(activity('mine')),e=>e.viewhostCode==='TARGET_GONE');
});
test('unconfirmed and ambiguous targets never enter host or touch another view',()=>{
 const {c,item}=setup();item.a=activity('x');item.background=true;
 c.reg.push({a:activity('x'),background:true,v:{}});
 assert.throws(()=>c.vhLaunchedTarget(activity('x')),e=>e.viewhostCode==='TARGET_AMBIGUOUS');
 c.reg.length=1;item.background=false;
 assert.throws(()=>c.vhLaunchedTarget(activity('x')),e=>e.viewhostCode==='TARGET_GONE');
});
test('launch behind never rewrites the background window flags or hides a task',()=>{
 const {c,item}=setup(); item.restoreRecord=null;item.a=activity('view');item.background=true;
 item.a.getWindow=()=>{throw new Error('must not touch decor');};
 assert.equal(c.vhRememberOriginal(item).window,undefined);
 item.hosted=false;c.autoBack=true;c.hostPrecheck=()=>({ok:true,hits:[]});
 c.hostWinTranslucent=c.backOff=()=>{throw new Error('must not touch task');};
 assert.equal(c.doHost(item),true);
});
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
 const code=runtime.substring(runtime.indexOf('var vhClosingLaunches'),runtime.indexOf('function shutdown('));
 vm.runInContext(code,x.c);x.c._tornDown=false;x.c.wakeHost=false;x.c.flushLog=()=>{};x.c.restoreBackedOffHosts=()=>{};x.c.unregisterAutoHide=()=>{};
 x.c.win={close(){}};x.c.drainUiQueue=()=>{x.h.flushPosts();return true;};
 const add=x.parent.addView;x.parent.addView=()=>{throw new Error('parent rejects');};
 assert.equal(x.c.teardownAndWait(100),false);assert.equal(x.c._tornDown,false);assert(x.item.restoreRecord);
 x.parent.addView=add;assert.equal(x.c.teardownAndWait(100),true);assert.equal(x.c._tornDown,true);
});
test('unconfirmed forced exit retains active identity and failure evidence',()=>{
 const x=setup(),values=new Map(), key='aijs.viewhost.v1.active';
 values.set(key,JSON.stringify({sessionId:'owned',ownerId:'owner',active:true,status:'ready'}));values.set('viewhost.req.user','untouched');
 x.c._tornDown=false;x.c.vhLastUiError='parent rejected';
 x.c.vhStopRequests=2;x.c.vhConfirmedStops=()=>1;x.c.vhClosingLaunches=[{}];
 x.c.java.lang.System={getProperty:k=>values.get(k)||null,setProperty:(k,v)=>values.set(k,v),clearProperty:k=>values.delete(k),
  getProperties:()=>({replace:(k,old,value)=>{if(values.get(k)!==old)return false;values.set(k,value);return true;},remove:()=>{throw new Error('must retain identity');}})};
 x.c.vhForget();assert.equal(JSON.parse(values.get(key)).status,'cleanup_failed');
 const failure=JSON.parse(values.get('aijs.viewhost.v1.owned.terminal'));
 assert.strictEqual(failure.restored,false);assert.strictEqual(failure.unknownOutcome,true);assert.strictEqual(failure.cleanupRetryable,false);
 assert.equal(failure.error,'parent rejected');assert.equal(failure.stopRequestedCount,2);
 assert.equal(failure.stopConfirmedCount,1);assert.equal(failure.pendingStopCount,1);
 assert.equal(values.get('viewhost.req.user'),'untouched');
});
test('failed exit-button restore keeps processing requests; successful exit still stops',()=>{
 const runtime=fs.readFileSync(path.join(process.env.VIEWHOST_LIB_DIR,'runtime.js'),'utf8');
 const start=runtime.lastIndexOf('while (true) {'), end=runtime.indexOf('\ntry { vhForget();',start), loop=runtime.substring(start,end);
 function exercise(succeeds,throws) {
  let polls=0,attempts=0;
  const c={closed:false,exitFlag:true,_tornDown:false,VH_CONFIG:{namespace:'owned.'},vhCurrent:()=>true,lastSync:0,fastScanUntil:0,
   java:{lang:{System:{setProperty:()=>{}}}},shutdown:()=>{attempts++;if(succeeds)c.closed=true;if(throws){c._tornDown=true;throw new Error('normal script exit signal');}},
   pollRequests:()=>{polls++;c.closed=true;},sleepUntilWoken:()=>{},logAlways:()=>{}};
  vm.createContext(c);vm.runInContext(loop,c,{timeout:1000});return {polls,attempts};
 }
 assert.deepEqual(exercise(false,false),{polls:1,attempts:1});
 assert.deepEqual(exercise(true,false),{polls:0,attempts:1});
 assert.deepEqual(exercise(true,true),{polls:0,attempts:1});
});
test('local text and pixel taps enqueue natively without dispatching through a JS callback or draining the UI',()=>{
 const {c,item}=setup(),posts=[];
 const id=c.vhOwnTargetId(item), deadline=Date.now()+1500;
 c.VH_CONFIG.generation='generation-1';
 c.Packages.com.stardust={autojs:{engine:{node24:{ViewHostTap:{postLocal:(root,owner,decor,raw,sid,eid,generation,expires)=>{
   assert.equal(generation,'generation-1');
   assert.strictEqual(root,item.v);assert.equal(sid,'owned');assert.equal(eid,'7');assert.equal(expires,deadline);
   const p=JSON.parse(raw);posts.push(p);
   return JSON.stringify({queued:true,dispatch:p.text?'performClick':'touch',x:p.x??42,y:p.y??51,coordinateSpace:'natural_view_pixels'});
 }}}}}};
 c.vhDrain=c.dispatchTap=c.postToWin=()=>assert.fail('tap must not wait for the script or drain the UI');
 const tap=p=>c.vhCommand({sessionId:'owned',action:'tap',params:{targetId:id,...p},deadline});
 const result=tap({text:'点我改字'});
 assert(result.accepted&&result.queued&&!result.applied&&!result.unknownOutcome);
 assert.equal(result.result.targetId,id);assert.equal(result.result.dispatch,'performClick');
 const pixels=tap({x:0,y:42}).result;
 assert.equal(pixels.x,0);assert.equal(pixels.y,42);assert.equal(pixels.coordinateSpace,'natural_view_pixels');
 assert.equal(pixels.dispatch,'touch');
 assert.throws(()=>tap({x:item.vw,y:10}),e=>e.viewhostCode==='INVALID_ARGUMENT');
 item.dead=true;
 assert.throws(()=>tap({text:'点我改字'}),e=>e.viewhostCode==='TARGET_GONE');
 assert.equal(posts.length,2);assert.equal(c.vhAcceptedRevision,c.vhAppliedRevision);
});
test('rejected and unknown taps never leave the host applying a layout revision',()=>{
 const {c,item}=setup();
 const request={sessionId:'owned',action:'tap',params:{targetId:c.vhOwnTargetId(item),text:'missing'},deadline:Date.now()+1500};
 c.Packages.com.stardust={autojs:{engine:{node24:{ViewHostTap:{postLocal:()=>JSON.stringify({code:'NODE_NOT_FOUND',message:'missing'})}}}}};
 assert.throws(()=>c.vhCommand(request),e=>e.viewhostCode==='NODE_NOT_FOUND');
 assert.throws(()=>c.vhTapReceipt({}),e=>e.viewhostCode==='TAP_NOT_QUEUED');
 assert.equal(c.vhAcceptedRevision,0);assert.equal(c.vhAppliedRevision,0);
});
function nodeSlot() {
 const {c}=setup(),sent=[],visibility=[];
 c.android.os.Build.VERSION.SDK_INT=29;
 c.vhCaptureLaunch=t=>{assert.equal(t,'ticket-42');return {requestStop:()=>true};};
 c.reg.length=0;c.shuttingDown=c.closed=false;
 c.win={root:{setVisibility:n=>visibility.push(n)},setTouchable:()=>{}};
 let alive=false,hosted=false;
 c.vhNodeApi=()=>({alive:t=>alive && t==='ticket-42',call:(ticket,raw,timeout)=>{
   assert.equal(ticket,'ticket-42');assert(timeout>0);
   const q=JSON.parse(raw);sent.push(q);
   if(q.action==='host'){alive=true;hosted=true;}
   if(q.action==='restore')hosted=false;
   if(q.action==='tap')return JSON.stringify({ok:true,data:{queued:true,x:58,y:22,dispatch:'performClick',coordinateSpace:'natural_view_pixels'}});
   return JSON.stringify({ok:true,data:{hosted,processId:47,widthPx:300,heightPx:400}});
 }});
 const run=(action,p,sessionId='owned')=>c.vhCommand({action,params:p,sessionId,deadline:Date.now()+5000});
 const host=()=>run('host',{launchEngine:'nodejs',launchTicket:'ticket-42'});
 return {c,sent,visibility,run,host,end:()=>{alive=false;}};
}
test('Node host uses its own activity and exposes no private job ticket',()=>{
 const x=nodeSlot(),res=x.host();
 assert.equal(res.applied,true);assert.equal(res.result.hosted,true);
 assert.equal(res.result.backend,'node24_local_overlay');assert(!JSON.stringify(res).includes('ticket-42'));
 assert.deepEqual(x.sent[0].params,{});assert.deepEqual(x.visibility,[4]);
 const list=x.c.vhNodeTargets([],Date.now()+5000);
 assert.equal(list[0].processId,47);assert(!JSON.stringify(list).includes('ticket-42'));
});
test('Node checks session and target before sending commands, even after cold launch',()=>{
 const x=nodeSlot(),id=x.host().result.targetId;
 assert.throws(()=>x.run('tap',{targetId:id,text:'x'},'elsewhere'),e=>e.viewhostCode==='SESSION_MISMATCH');
 assert.throws(()=>x.run('query',{targetId:'node:999:owned'}),e=>e.viewhostCode==='TARGET_GONE');
 assert.throws(()=>x.host(),e=>e.viewhostCode==='NODE_HOST_BUSY');assert.equal(x.sent.length,2);assert.equal(x.sent.at(-1).action,'state');
 assert.equal(x.run('query',{targetId:id}).targetId,id);
 const revision=x.c.vhAcceptedRevision;
 const tap=x.run('tap',{targetId:id,text:'点我改字'});
 assert(tap.accepted&&tap.queued&&!tap.applied&&!tap.unknownOutcome);
 assert.equal(tap.result.targetId,id);assert.equal(tap.result.dispatch,'performClick');
 assert.equal(x.c.vhAcceptedRevision,revision);assert.equal(x.c.vhAppliedRevision,revision);
 for (const a of ['setText','resize','fit','snap']) assert.equal(x.run(a,{targetId:id}).applied,true);
 x.end();assert.throws(()=>x.run('query',{targetId:id}),e=>e.viewhostCode==='TARGET_GONE');
 assert.deepEqual(x.visibility,[4]); // death must not reshow an empty local toolbar
});
test('Node restore and re-host target the same job, teardown restores its window',()=>{
 const x=nodeSlot(),id=x.host().result.targetId;
 assert.equal(x.run('restore',{targetId:id}).result.hosted,false);
 assert.throws(()=>x.run('query',{targetId:id}),e=>e.viewhostCode==='TARGET_NOT_HOSTED');
 assert.equal(x.run('host',{targetId:id}).result.targetId,id);
 x.c.vhNodeRestoreAll(Date.now()+2000);
 assert.equal(x.sent.at(-1).action,'restore');assert.deepEqual(x.visibility,[4,0,4,0]);
});
test('Node launch times out without adding a phantom target or touching the main display',()=>{
 const x=nodeSlot();x.c.vhNodeApi=()=>({call:()=>JSON.stringify({ok:false,error:{code:'FAILED'},unknownOutcome:true})});
 assert.throws(()=>x.host(),e=>e.viewhostCode==='FAILED' && e.unknownOutcome);
 assert.equal(x.c.vhNodeItems.length,0);assert.deepEqual(x.visibility,[]);
});
function sharedSlot(ready=true) {
 const x=nodeSlot(), c=x.c;
 c.android.os.Build.VERSION.SDK_INT=30;
 c._regSeq=0;c.cur=-1;c.win.hostArea={};
 c.postToWin=fn=>fn();c.applyFit=()=>{};c.expandHostedPanel=()=>{};
 c.drainUiQueue=()=>true;
 c.android.view.View.OnFocusChangeListener=function(handler){return handler;};
 c.showOnly=page=>{c.cur=c.reg.indexOf(page);};
 c.vhHideEndedHost=()=>{};x.disposed=0;
 const wrapper={};
 c.Packages.com.stardust={autojs:{engine:{node24:{NodeHostedSurface:{
  open(area,ticket){
   assert.strictEqual(area,c.win.hostArea);assert.equal(ticket,'ticket-42');
   return {wrapper:()=>wrapper,content:()=>({}),naturalWidth:()=>1080,naturalHeight:()=>2100,
    setEditorListener:listener=>{x.editor=listener;},awaitAttached:()=>ready,dispose(){x.disposed++;}};
  }
 }}}}};
 return x;
}
test('shared Node lives next to an existing page in one logical panel',()=>{
 const x=sharedSlot(), c=x.c;
 const local={name:'Rhino',hosted:true};c.reg.push(local);
 const h=x.host().result;
 assert.equal(h.backend,'node24_shared_surface');
 assert.equal(c.reg.length,2);assert(c.showTabs);assert(!c.stackMode);
 assert.equal(c.currentItem(),c.reg[1]);assert.deepEqual(x.visibility,[]);
 const list=c.vhNodeTargets([],Date.now()+1500);
 assert.equal(list.length,1);assert(list[0].selected);
 assert.equal(list[0].widthPx,1080);assert(!JSON.stringify(list).includes('ticket-42'));
 c.cur=0;
 let queued=null, expanded=false;
 c.expandHostedPanel=()=>{queued=()=>{expanded=true;};};
 c.drainUiQueue=()=>{if(queued){queued();queued=null;}return true;};
 x.run('host',{targetId:h.targetId});
 assert(expanded,'shared host must drain the local expansion before completing the request');
 const tab=c.reg[1], focus=[];
 c.focusMode='auto';c.setWinFocus=active=>focus.push(active);tab.v.isShown=()=>true;
 x.editor.onFocusChange(tab.v,true);
 c.vhReleaseEditor(local);
 assert.deepEqual(focus,[true]);
 c.vhReleaseEditor(tab);c.cur=0;
 x.editor.onFocusChange(tab.v,true);
 assert.deepEqual(focus,[true,false],'off-tab editor cannot acquire host focus');
 c.cur=1;
 assert.equal(c.currentItem(),c.reg[1]);assert.equal(c.reg.length,2);
 x.run('restore',{targetId:h.targetId});
 assert.deepEqual(c.reg,[local]);assert.equal(x.disposed,1);
 assert.equal(x.run('host',{targetId:h.targetId}).result.targetId,h.targetId);
 x.end();c.vhNodeReconcile();
 assert.equal(c.reg.length,1);assert.equal(x.disposed,2);assert.equal(c.vhNodeItems.length,0);
});
test('shared Node failed surface rendezvous releases both ends and leaves live tabs',()=>{
 const x=sharedSlot(false),c=x.c;c.reg.push({name:'QuickJS',hosted:true});
 assert.throws(()=>x.host(),e=>e.viewhostCode==='VIEW_NOT_READY');
 assert.equal(x.sent.at(-1).action,'restore');assert.equal(x.disposed,1);
 assert.equal(c.vhNodeItems.length,0);assert.equal(c.reg.length,1);
 assert.equal(c.vhPendingSurface,null);assert.deepEqual(x.visibility,[]);
});
test('Android 8–10 rejects a second overlay without affecting a local tab',()=>{
 const x=nodeSlot();x.c.reg.push({name:'Rhino',hosted:true});
 assert.throws(()=>x.host(),e=>e.viewhostCode==='VIEWHOST_LEGACY_SINGLE');
 assert.deepEqual(x.sent,[]);assert.deepEqual(x.visibility,[]);
});
function stagedWindow(bits=0,alpha=.75,visible=true) {
 const x=setup(), {c,item,parent,h}=x;
 const decor={getWindowToken:()=>token,isAttachedToWindow:()=>true,getWindowVisibility:()=>visible?0:8};
 let token={}, current=decor, owner={}, p={token:owner,alpha,gravity:17,flags:bits,dimAmount:.625,x:37,y:52,width:920,height:1200};
 item.decor=decor;item.winIdx=1;
 const params=()=>p;
 const knobs={drop:false,reject:false,listed:true,off:false,screen:true};
 c.android.view.WindowManager={LayoutParams:class Params {copyFrom(a){Object.assign(this,a);}}};
 c.java.lang.Integer={TYPE:'integer'};c.java.lang.reflect={Array:{newInstance:()=>[0,0]}};
 c.android.graphics.Rect=function(){};
 Object.assign(item.v,{
   getRootView:()=>current,isShown:()=>visible,isAttachedToWindow:()=>true,getAlpha:()=>1,
   getGlobalVisibleRect:()=>knobs.screen,getLocationOnScreen:xy=>{xy[0]=knobs.off?-5000:p.x;xy[1]=p.y;},
   getWindowVisibility:()=>visible?0:8
 });
 c.findWinIndex=v=>knobs.listed && v===current ? 1 : -1;
 c.winGlobal=()=>({views:{get:i=>current},params:{get:i=>p}});
 c.applyWinParams=(v,next)=>{
     assert.strictEqual(v,decor);assert.notStrictEqual(p,next);
     if(knobs.reject)throw Error('update rejected');
     if(!knobs.drop)p=next;
 };
 c.drainUiQueue=()=>{h.flushPosts();return true;};
 c.vhDrain=c.drainUiQueue;
 item.restoreRecord.window={...p,decor,token,owner,wasVisible:alpha>0 && visible};
 parent.getRootView=()=>current;
 item.v.setPivotX(13);item.v.setPivotY(17);
 c.vhHideOriginal(item);
 const restore=()=>c.vhCommand({sessionId:'owned',action:'restore',params:{targetId:c.vhOwnTargetId(item)},deadline:Date.now()+2500});
 return { ...x,params,knobs,restore,replace(){token={};}, swap(){current={...decor};} };
}
test('window updates use copies and preserve flags, dim, gravity and non-service bits',()=>{
 for(const bits of [0,2,8,10,16,18,24,26]) {
   const x=stagedWindow(bits);
   assert.equal(x.params().flags,24);assert.equal(x.params().dimAmount,0);assert.equal(x.params().x,-5000);
   x.params().flags|=128;x.params().alpha=0;x.params().gravity=0;
   assert.equal(x.restore().result.restored,true);
   assert.equal(x.params().flags,128|bits);assert.equal(x.params().gravity,17);
   assert.equal(x.params().alpha,.75);assert.equal(x.params().x,37);assert.equal(x.params().y,52);
   assert.equal(x.params().dimAmount,.625);assert.equal(x.item.restoreRecord,null);
 }
});
test('intentionally transparent, hidden and background targets never require foreground',()=>{
 const x=stagedWindow(18,0,false);assert.equal(x.restore().applied,true);assert.equal(x.params().alpha,0);
 const y=stagedWindow(0);y.item.decor.getWindowVisibility=()=>8;y.knobs.screen=false;
 assert.equal(y.restore().applied,true);
 const z=setup();z.item.background=true;z.c.doUnhost(z.item);z.h.flushPosts();
 assert(z.c.vhVerifyRestored(false,[z.item]));
});
test('missing table entry cannot destroy the receipt, real retry is possible',()=>{
 const x=stagedWindow();
 x.knobs.listed=false;x.c.quickCheckWins();assert(!x.item.dead);
 assert.throws(x.restore,/WINDOW_MISSING/);
 assert.strictEqual(x.item.v.parent,x.item.wrap);
 x.knobs.listed=true;assert(x.restore().result.restored);
});
test('token change and replacement decor are rejected before detaching any content',()=>{
 for(const action of ['replace','swap']){
   const x=stagedWindow();x[action]();
   assert.throws(x.restore,/WINDOW_(MISSING|REPLACED)/);
   assert.strictEqual(x.item.v.parent,x.item.wrap);assert(x.item.restoreRecord);
 }
});
test('foreign reparent cannot be stolen by retry or rollback',()=>{
 const x=stagedWindow(), foreign=new x.c.android.widget.FrameLayout();
 x.item.wrap.removeView(x.item.v);foreign.addView(x.item.v);
 assert.throws(x.restore,/CONTENT_REPARENTED/);assert.strictEqual(x.item.v.parent,foreign);
});
test('lost and rejected WMS writes retain retry data even after content was reattached',()=>{
 for(const problem of ['drop','reject']){
  const x=stagedWindow();x.knobs[problem]=true;
  assert.throws(x.restore,e=>e.viewhostCode==='RESTORE_FAILED');
  assert.equal(x.params().x,-5000);
  assert.strictEqual(x.item.v.parent,x.parent);assert(x.item.restoreRecord);
  const before=x.parent.stats.add;x.knobs[problem]=false;
  assert(x.restore().result.restored);assert.equal(x.parent.stats.add,before);
 }
});
test('offscreen or clipped view is not confirmed as restored',()=>{
 for(const problem of ['off','screen']){
  const x=stagedWindow();x.knobs[problem]=problem==='off';
  assert.throws(x.restore,/not visible/);assert(x.item.restoreRecord);
  x.knobs[problem]=problem!=='off';assert(x.restore().result.restored);
 }
});
test('queue rejection, no-op submission and timeout cannot produce positive restore receipts',()=>{
 const x=stagedWindow();x.c.postToWin=()=>false;
 assert.throws(x.restore,e=>e.viewhostCode==='RESTORE_FAILED');
 x.c.vhDrain=()=>false;
 const receipt=x.restore();
 assert.strictEqual(receipt.applied,false);assert.strictEqual(receipt.unknownOutcome,true);
 assert(!receipt.result.restored);assert(x.item.restoreRecord);
 assert.equal(x.c.vhUnknownRevision,x.c.vhAcceptedRevision);assert.equal(x.c.vhFailedRevision,0);
});
test('Node restore failures and timeouts retain tab until state confirms removal',()=>{
 for (const mode of ['error','unknown','invalid']) {
   const x=sharedSlot(),c=x.c,id=x.host().result.targetId;
   let stage=mode;
   c.vhNodeApi=()=>({alive:()=>true,call:(ticket,raw)=>{
     const q=JSON.parse(raw);
     if(q.action==='state')return JSON.stringify({ok:true,data:stage==='restored'
       ? {ready:true,hosted:false,mounted:false,restorePending:false,restored:true}
       : {ready:true,hosted:true,mounted:false,restorePending:true,restored:false,restoreError:'WMS'}});
     return JSON.stringify(stage==='invalid'?{ok:true,data:{hosted:true}}:
       {ok:false,error:{code:'RESTORE_FAILED',message:'WMS'},unknownOutcome:stage==='unknown'});
   }});
   assert.throws(()=>x.run('restore',{targetId:id}),e=>e.viewhostCode==='RESTORE_FAILED');
   const s=c.vhNodeTargets([],Date.now()+2000)[0];
   assert.equal(x.disposed,0);assert(s.hosted && s.restorePending && s.restoreError==='WMS' && s.mounted===false);
   assert.throws(()=>x.run('host',{targetId:id}),e=>e.viewhostCode==='RESTORE_PENDING');
   stage='restored';
   const ack=c.vhNodeTargets([],Date.now()+2000)[0];
   assert(!ack.hosted && !ack.restorePending && ack.restored);assert.equal(x.disposed,1);
 }
});
test('standalone windows require a unique live script token before discovery',()=>{
 const {c,item}=setup(), rootToken={}, appToken={}, popup={}, root={isAttachedToWindow:()=>true,getWindowToken:()=>rootToken};
 item.a=activity('mine');
 item.a.getWindow=()=>({peekDecorView:()=>root,getAttributes:()=>({token:appToken})});
 assert.strictEqual(c.vhPopupOwner(root,{token:appToken}),null);
 assert.strictEqual(c.vhPopupOwner(popup,{token:{}}),null);
 assert.strictEqual(c.vhPopupOwner(popup,{token:appToken}),item);
 assert.strictEqual(c.vhPopupOwner(popup,{token:rootToken}),item);
 item.background=true;assert.strictEqual(c.vhPopupOwner(popup,{token:rootToken}),null);
 item.background=false;c.reg.push({...item});assert.strictEqual(c.vhPopupOwner(popup,{token:rootToken}),null);
 c.reg.pop();item.a.getWindow=()=>{throw Error('denied');};
 assert.strictEqual(c.vhPopupOwner(popup,{token:appToken}),null);
});
function mounting(action = 'host', ticket = 'cold', budget = 12000) {
 const {c}=setup(), waits=[];
 let clock=100;
 c.Date={now:()=>clock};c.vhCurrent=()=>true;c.vhAcceptedRevision=2;c.vhAppliedRevision=1;
 c._fitQueued=c._fitFollowupQueued=c._pendQueued=c._dragActive=c._zoomActive=false;
 c.vhInFlight={action,params:{launchTicket:ticket},deadline:clock+budget};
 c.drainUiQueue=ms=>{waits.push(ms);clock+=Math.min(2050,ms);return ms>=2050;};
 return {c,waits,finish:()=>c.vhMutationDone({hosted:true},c.vhInFlight.deadline)};
}
test('ticketed first layout can complete both queue markers after a two-second list draw',()=>{
 const {c,finish,waits}=mounting();
 assert.equal(finish().applied,true);assert.equal(c.vhAppliedRevision,2);
 assert.deepStrictEqual(waits,[4500,4500]);
});
test('a first layout exceeding the remaining budget is not marked applied or left applying',()=>{
 const {c,finish,waits}=mounting('host','cold',2250);
 const result=finish();assert.deepStrictEqual(waits,[2250,200]);
 assert(result.unknownOutcome&&!result.applied);
 assert.equal(c.vhAppliedRevision,1);assert.equal(c.vhUnknownRevision,2);assert.equal(c.vhFailedRevision,0);
});
test('revoked or expired first layout never acknowledges a late marker',()=>{
 for(const lost of [true,false]){
  const {c,finish}=mounting('host','cold',2050);
  if(lost){c.vhCurrent=()=>false;c.vhInFlight.deadline+=5000;}
  assert(!finish().applied);assert.equal(c.vhAppliedRevision,1);
 }
});
test('ordinary host, close and resize keep short queue deadlines',()=>{
 for(const op of ['host','close','resize']){
  const {finish,waits}=mounting(op,op==='host'?'':'ignored');
  assert(!finish().applied);assert.deepStrictEqual(waits,[1500]);
 }
});
let failures=0;for(const[n,f]of tests){try{f();console.log('PASS '+n);}catch(e){failures++;console.error('FAIL '+n+'\n'+e.stack);}}
console.log((tests.length-failures)+'/'+tests.length+' passed');process.exitCode=failures?1:0;

test('input marker confirms dispatch despite persistent fit or drag flags',()=>{
 for(const action of ['scroll','setText']) {
  const {c,finish}=mounting(action,null,2500);
  let clock=100,markers=0;c.Date={now:()=>clock};c.sleep=ms=>clock+=ms;
  c._fitFollowupQueued=c._dragActive=true;c.drainUiQueue=()=>{markers++;return true;};
  assert.equal(finish().applied,true);assert.equal(markers,1);assert.equal(clock,450);
  assert.equal(c.vhLastDrain.phase,'layoutPending');assert.equal(c.vhLastDrain.pending.join(), '_fitFollowupQueued,_dragActive');
  assert.equal(c.vhUnknownRevision,0);
 }
});
test('missing scroll marker remains unknown even with pending layout',()=>{
 const {c,finish}=mounting('scroll',null,300);
 c._pendQueued=true;c.drainUiQueue=()=>false;
 assert.equal(finish().unknownOutcome,true);assert.equal(c.vhFailedRevision,0);
 assert.equal(c.vhUnknownRevision,2);assert.equal(c.vhLastDrain.phase,'marker');
 assert.equal(c.vhLastDrain.pending.join(), '_pendQueued');
});
