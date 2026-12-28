'use strict';
const assert=require('assert'), fs=require('fs'),path=require('path'),vm=require('vm');
const script=fs.readFileSync(path.resolve(__dirname,'../../../apps/app/src/main/assets/mcp/viewhost/client.js'),'utf8');
function environment(existing) {
 const map=existing||new Map(), requests=[], launches=[];let now=1000,uid=0,replies=true,permission=true;
 const index='aijs.viewhost.v1.active';
 const properties={stringPropertyNames:()=>({toArray:()=>Array.from(map.keys())}),putIfAbsent:(k,v)=>{const before=map.get(k);if(before===undefined)map.set(k,v);return before===undefined?null:before;},
  remove:(k,v)=>{if(map.get(k)!==v)return false;map.delete(k);return true;}};
 const system={getProperty:k=>map.get(String(k))||null,setProperty:(k,v)=>map.set(String(k),String(v)),clearProperty:k=>map.delete(String(k)),getProperties:()=>properties};
 function pump(){if(!replies)return;for(const [k,v]of map){if(k.indexOf('.req.')<0)continue;const req=JSON.parse(v);requests.push(req);map.delete(k);const ns=k.substring(0,k.indexOf('req.'));
   map.set(ns+'res.'+req.seq,JSON.stringify({ok:true,data:{sessionId:req.sessionId,active:true,action:req.action,params:req.params},expiresAt:now+30000}));}}
 const exports={};const context={module:{exports,uri:'/private/mcp/viewhost/client.js'},context:{getPackageName:()=> 'aijs'},files:{cwd:()=>'/private/mcp/viewhost'},Date:{now:()=>now},
  android:{os:{Process:{myPid:()=>88},Looper:{myLooper:()=>null,getMainLooper:()=> 'UI'}},provider:{Settings:{canDrawOverlays:()=>permission}}},
  java:{lang:{System:system},util:{UUID:{randomUUID:()=> 'owned-'+(++uid)}}},
  sleep:ms=>{now+=ms;pump();},engines:{execScriptFile:(file,config)=>{launches.push({file,config});const record=JSON.parse(config.arguments.viewhostConfig);record.status='ready';record.engineId=71;map.set(index,JSON.stringify(record));map.set(record.namespace+'heartbeat',String(now));}}};
 vm.createContext(context);vm.runInContext(script,context);
 return {control:r=>JSON.parse(JSON.stringify(context.module.exports.control(r))),map,requests,launches,index,context,
  setReplies:v=>{replies=v;},setPermission:v=>{permission=v;},advance:ms=>{now+=ms;}};
}
const cases=[];function test(name,run){cases.push([name,run]);}
test('generation is checked before queuing work, reset or start, even when the session id matches',()=>{
 const h=environment(), initial=h.control({action:'start'}).data;
 for(const action of ['state','start','reset','host','close']) {
  const result=h.control({action,sessionId:initial.sessionId,generation:'previous'});
  assert.equal(result.error.code,'GENERATION_MISMATCH');
 }
 assert.equal(h.requests.length,0);assert.equal(h.launches.length,1);
 assert.equal(JSON.parse(h.map.get(h.index)).generation,initial.generation);
});
test('new service replies must correlate session, generation, request and transport sequence',()=>{
 const h=environment(), initial=h.control({action:'start'}).data;
 h.map.set(h.index,JSON.stringify({...initial,correlationVersion:2,lifecycle:'READY'}));
 const pump=h.context.sleep;
 for(const field of ['requestId','seq','sessionId','generation',null]){
  h.context.sleep=ms=>{
   pump(ms);const req=h.requests.at(-1);
   assert.equal(req.generation,initial.generation);
   const reply={...req,ok:true,data:{active:true}};if(field)reply[field]='other';
   h.map.set(initial.namespace+'res.'+req.seq,JSON.stringify(reply));
  };
  const result=h.control({action:'state',sessionId:initial.sessionId,generation:initial.generation});
  if(field)assert.equal(result.error.code,'REPLY_MISMATCH');else assert.equal(result.ok,true);
 }
});
test('a reply from the prior generation cannot appear as the result of a replacement',()=>{
 const h=environment(), initial=h.control({action:'start'}).data,pump=h.context.sleep;
 h.context.sleep=ms=>{pump(ms);h.map.set(h.index,JSON.stringify({...initial,generation:'new'}));};
 const result=h.control({action:'tap',sessionId:initial.sessionId});
 assert.equal(result.error.code,'SESSION_LOST');assert.strictEqual(result.unknownOutcome,true);
 assert.equal(JSON.parse(h.map.get(h.index)).generation,'new');
});
test('cleanup failure retains the active generation and close receipts retain stop evidence',()=>{
 const h=environment(), initial=h.control({action:'start'}).data;
 h.map.set(h.index,JSON.stringify({...initial,lifecycle:'CLEANUP_FAILED'}));
 assert.equal(h.control({action:'start'}).error.code,'SERVICE_CLOSING');
 assert.equal(h.launches.length,1);assert.equal(h.requests.length,0);
 h.map.delete(h.index);
 h.map.set(initial.namespace+'terminal',JSON.stringify({generation:initial.generation,closed:true,restored:true,
  stopRequestedCount:2,stopConfirmedCount:1,at:h.context.Date.now()}));
 const receipt=h.control({action:'close',sessionId:initial.sessionId,generation:initial.generation}).data;
 assert.equal(receipt.lifecycle,'CLOSED');assert.equal(receipt.stopRequestedCount,2);assert.equal(receipt.stopConfirmedCount,1);
});
test('start, active state and reused start share a ready status',()=>{
 const h=environment(),first=h.control({action:'start'}).data;
 const current=h.control({action:'state',sessionId:first.sessionId}).data;
 const reused=h.control({action:'start',sessionId:first.sessionId}).data;
 for(const row of [first,current,reused]){
  assert.equal(row.status,'ready');assert.strictEqual(row.active,true);assert.equal(row.sessionId,first.sessionId);
 }
 assert.strictEqual(first.created,true);assert.strictEqual(reused.created,false);assert.equal(h.launches.length,1);
});
test('close retry uses terminal evidence without touching the replacement session',()=>{
 const h=environment(),s=h.control({action:'start'}).data,request={action:'close',sessionId:s.sessionId};
 const pump=h.context.sleep;
 h.context.sleep=ms=>{
  h.advance(ms);
  const key=[...h.map.keys()].find(k=>k.startsWith(s.namespace+'req.'));
  const req=JSON.parse(h.map.get(key));
  h.map.delete(key);h.map.delete(h.index);
  h.map.set(s.namespace+'res.'+req.seq,JSON.stringify({ok:true,data:{closed:true,restored:true}}));
  h.map.set(s.namespace+'terminal',JSON.stringify({closed:true,restored:true,at:h.context.Date.now()}));
 };
 const first=h.control({...request});h.context.sleep=pump;
 assert.strictEqual(first.data.closed,true);assert(!first.data.idempotent);
 const again=h.control({...request,requestId:'retry'});
 assert.equal(again.requestId,'retry');assert.strictEqual(again.ok,true);
 assert.deepStrictEqual(again.data,{sessionId:s.sessionId,active:false,status:'closed',closed:true,restored:true,unknownOutcome:false,idempotent:true});
 const next=h.control({action:'start'}).data;
 assert.equal(h.control({...request}).error.code,'SESSION_MISMATCH');
 assert.equal(JSON.parse(h.map.get(h.index)).sessionId,next.sessionId);assert.equal(h.requests.length,0);
});
test('concurrent close observes a terminal instead of a missing reply',()=>{
 const h=environment(),s=h.control({action:'start'}).data;
 h.context.sleep=ms=>{
  h.advance(ms);h.map.delete(h.index);
  h.map.set(s.namespace+'terminal',JSON.stringify({closed:true,restored:true,at:h.context.Date.now()}));
 };
 const r=h.control({action:'close',sessionId:s.sessionId});
 assert.strictEqual(r.ok,true);assert.strictEqual(r.data.idempotent,true);assert.strictEqual(r.data.restored,true);
 assert(![...h.map.keys()].some(k=>k.startsWith(s.namespace+'req.')));
});
test('retry does not invent closure or restoration after timeout, startup or teardown failures',()=>{
 const h=environment(),key='aijs.viewhost.v1.past.terminal',close=()=>h.control({action:'close',sessionId:'past'});
 for(const t of [{reset:true,closed:false},{closed:true,startFailure:'startup'},{closed:false,error:'teardown'},{restored:true}]){
  h.map.set(key,JSON.stringify({...t,at:1000}));assert.equal(close().error.code,'SERVICE_NOT_RUNNING');
 }
 h.map.set(key,JSON.stringify({closed:true,restored:false,at:1000}));
 const r=close();assert.strictEqual(r.data.restored,false);assert.strictEqual(r.data.unknownOutcome,true);
 h.advance(3600001);assert.equal(close().error.code,'SERVICE_NOT_RUNNING');
});
test('cold controller can take 4s but reusing it cannot inherit the startup budget',()=>{
 const h=environment(),exec=h.context.engines.execScriptFile;
 h.context.engines.execScriptFile=(...args)=>{h.advance(4000);exec(...args);};
 const r=h.control({action:'start',timeoutMs:20000});
 assert(r.ok && r.data.created);
 assert.equal(r.data.startDeadlineMs-r.data.startedAt,12000);
 h.setReplies(false);
 const time=h.context.Date.now();
 assert.equal(h.control({action:'start'}).error.code,'REQUEST_TIMEOUT');
 assert(h.context.Date.now()-time<=3015);
});
test('a shorter joining start cannot retire the original starting controller',()=>{
 const h=environment(),r=h.control({action:'start'}).data;
 r.status='starting';
 h.map.set(h.index,JSON.stringify(r));
 assert.equal(h.control({action:'start',timeoutMs:200}).error.code,'START_TIMEOUT');
 assert.equal(JSON.parse(h.map.get(h.index)).generation,r.generation);
 assert(!h.map.has(r.namespace+'terminal'));
});
test('a stale ready heartbeat is reaped without sending another request',()=>{
 const h=environment(), old=h.control({action:'start'}).data;
 h.setReplies(false);h.advance(1091780);
 const state=h.control({action:'state',sessionId:old.sessionId});
 assert.equal(state.data.status,'inactive');assert.equal(state.data.restored,false);
 assert.equal(state.data.reason,'HEARTBEAT_EXPIRED');assert.equal(h.map.has(h.index),false);
 assert.equal(h.control({action:'state',sessionId:old.sessionId}).data.terminal.unknownOutcome,true);
 assert.notEqual(h.control({action:'start'}).data.sessionId,old.sessionId);
});
test('a rejected revision can settle without claiming UI success, stalled revisions trigger fresh start',()=>{
 const h=environment(),old=h.control({action:'start'}).data;
 Object.assign(old,{appliedRevision:1,acceptedRevision:2,failedRevision:2});
 h.map.set(h.index,JSON.stringify(old));
 assert.equal(h.control({action:'start'}).data.created,false);
 old.acceptedRevision++;old.unknownRevision=old.acceptedRevision;
 h.map.set(h.index,JSON.stringify(old));
 assert.equal(h.control({action:'start'}).data.created,false);
 old.acceptedRevision++;h.map.set(h.index,JSON.stringify(old));
 const r=h.control({action:'start',sessionId:old.sessionId});
 assert.equal(r.data.recoveredFrom,'REVISION_STALLED');
 assert.notEqual(r.data.sessionId,old.sessionId);assert.equal(h.launches.length,2);
});
test('reset bypasses a stalled request, refuses other owners and never tears down the next incarnation',()=>{
 const h=environment(),old=h.control({action:'start',ownerId:'one'}).data;
 h.map.set(old.namespace+'running',JSON.stringify({requestId:'stuck',deadline:9000}));
 assert.equal(h.control({action:'reset',sessionId:'wrong'}).error.code,'SESSION_MISMATCH');
 assert.equal(h.control({action:'reset',sessionId:old.sessionId,ownerOnly:true,ownerId:'two'}).error.code,'OWNER_MISMATCH');
 const result=h.control({action:'reset',sessionId:old.sessionId,requestId:'r1'});
 assert.equal(result.requestId,'r1');assert.equal(result.data.status,'inactive');
 assert.equal(result.data.unknownOutcome,true);assert.equal(h.requests.length,0);
 const replacement=h.control({action:'start'}).data;
 assert.equal(h.context.revoke(old,'LATE'),false);
 assert.equal(JSON.parse(h.map.get(h.index)).sessionId,replacement.sessionId);
});
test('ordinary calls keep their request id, time out within 3s and preserve the controller',()=>{
 const h=environment(),s=h.control({action:'start'}).data,sessionId=s.sessionId;
 h.control({action:'targets',requestId:'caller',sessionId});
 assert.equal(h.requests[0].requestId,'caller');
 h.setReplies(false);
 const start=h.context.Date.now();
 const r=h.control({action:'query',sessionId,requestId:'caller2',timeoutMs:30000});
 assert(h.context.Date.now()-start<=3015);assert.equal(r.requestId,'caller2');
 assert(r.unknownOutcome && !r.reset);assert.equal(r.retrySameArguments,false);
 assert.equal(JSON.parse(h.map.get(h.index)).generation,s.generation);
 h.map.set(s.namespace+'heartbeat',String(h.context.Date.now()));h.setReplies(true);
 assert.equal(h.control({action:'state'}).data.status,'ready');
});
test('setText timeout never replays a write, echoes its value or retires a sibling tab',()=>{
 for(const response of [{ok:false,error:{code:'UI_TIMEOUT'}},
   {ok:true,data:{applied:false,accepted:true,unknownOutcome:true,result:{value:'private-text'}}}]) {
  const h=environment(),s=h.control({action:'start'}).data,pump=h.context.sleep;
  h.context.sleep=ms=>{
   pump(ms);const req=h.requests.at(-1);
   h.map.set(s.namespace+'res.'+req.seq,JSON.stringify(response));
  };
  const r=h.control({action:'setText',sessionId:s.sessionId,params:{targetId:'tab1',value:'private-text'}});
  assert.strictEqual(r.ok,false);assert.equal(r.error.code,'UI_TIMEOUT');
  assert.equal(r.targetId,'tab1');assert.equal(r.generation,s.generation);
  assert.strictEqual(r.retrySameArguments,false);assert.strictEqual(r.unknownOutcome,true);
  assert(!JSON.stringify(r).includes('private-text'));
  h.context.sleep=pump;
  assert(h.control({action:'query',sessionId:s.sessionId,params:{targetId:'tab2'}}).ok);
  assert.deepStrictEqual(h.requests.map(r=>r.action),['setText','query']);
 }
});
test('an over-budget UI operation gets bounded recovery grace without extending client wait',()=>{
 const h=environment(),s=h.control({action:'start'}).data;
 h.map.set(s.namespace+'running',JSON.stringify({generation:s.generation,requestId:'busy',deadline:1100,action:'setText'}));
 h.setReplies(false);
 const r=h.control({action:'setText',sessionId:s.sessionId,requestId:'busy',params:{targetId:'tab'},timeoutMs:100});
 assert.equal(r.error.code,'REQUEST_TIMEOUT');assert.equal(r.retrySameArguments,false);assert.equal(r.targetId,'tab');
 assert(h.context.Date.now()<=1115);
 h.advance(3900);assert.equal(h.context.staleReason(s),null);
 h.advance(1200);
 const state=h.control({action:'state',sessionId:s.sessionId});
 assert.equal(state.data.status,'inactive');assert.equal(state.data.reason,'REQUEST_TIMEOUT');
 assert.strictEqual(state.data.unknownOutcome,true);
});
test('close with a target and targetless closeTarget fail before dispatch, scroll stays scoped',()=>{
 const h=environment(),s=h.control({action:'start'}).data,sessionId=s.sessionId;
 assert.equal(h.control({action:'close',sessionId,params:{targetId:'one'}}).error.code,'INVALID_ARGUMENT');
 assert.equal(h.control({action:'close',sessionId,targetId:'one'}).error.code,'INVALID_ARGUMENT');
 assert.equal(h.control({action:'closeTarget',sessionId}).error.code,'TARGET_REQUIRED');
 assert.equal(h.requests.length,0);
 const params={targetId:'one',id:'list',dy:300};
 assert(h.control({action:'scroll',sessionId,params}).ok);
 assert.deepStrictEqual(h.requests[0].params,params);
});
test('closing the last tab requires a matching scoped acknowledgement, never a generic terminal',()=>{
 for(const targetId of ['one','other',null]){
  const h=environment(),s=h.control({action:'start'}).data,pump=h.context.sleep;
  let key;
  h.context.sleep=ms=>{
   pump(ms);
   if(!key){
    key=s.namespace+'res.'+h.requests.at(-1).seq;
    h.map.delete(key);h.map.delete(h.index);
    h.map.set(s.namespace+'terminal',JSON.stringify({generation:s.generation,closed:true,restored:true,at:h.context.Date.now()}));
   }else if(targetId)h.map.set(key,JSON.stringify({ok:true,data:{targetId,closed:true,active:false}}));
  };
  const r=h.control({action:'closeTarget',sessionId:s.sessionId,params:{targetId:'one'},timeoutMs:100});
  if(targetId==='one')assert.strictEqual(r.data.closed,true);
  else {assert.strictEqual(r.ok,false);assert.equal(r.error.code,targetId?'REPLY_MISMATCH':'REQUEST_TIMEOUT');}
 }
});
test('legacy IPC preserves timeout evidence and never resends a write after failed preflight',()=>{
 const ipc=fs.readFileSync(path.resolve(__dirname,'../../../apps/app/src/main/assets/mcp/viewhost/lib/ipc.js'),'utf8');
 let state={ok:true,data:{active:true,sessionId:'s',generation:'g'}};
 const calls=[],timeout={ok:false,error:{code:'UI_TIMEOUT',message:'unknown'},requestId:'failure',generation:'g',
   sessionId:'s',targetId:'tab',unknownOutcome:true,retrySameArguments:false};
 const context={module:{},require:()=>({control:r=>{calls.push(r);return r.action==='state'?state:timeout;}})};
 vm.runInNewContext(ipc,context);
 const result=context.module.exports.ask('setText',{targetId:'tab',value:'secret'});
 assert.strictEqual(result.retrySameArguments,false);assert.strictEqual(result.unknownOutcome,true);
 assert.equal(result.targetId,'tab');assert.equal(calls[1].generation,'g');assert(!JSON.stringify(result).includes('secret'));
 state=timeout;
 assert.equal(context.module.exports.ask('setText',{targetId:'tab',value:'secret'}).requestId,'failure');
 assert.deepStrictEqual(calls.map(r=>r.action),['state','setText','state']);
});
test('late start or forget of a previous generation cannot acquire the replacement',()=>{
 const h=environment(),old=h.control({action:'start'}).data;
 const next=Object.assign({},old,{generation:'replacement'});
 h.map.set(h.index,JSON.stringify(next));
 assert.equal(h.context.revoke(old,'LATE'),false);
 assert.equal(h.context.waitReady(old,100).error.code,'SESSION_LOST');
 assert.equal(JSON.parse(h.map.get(h.index)).generation,'replacement');
});
test('expired startup reservation can be replaced without an earlier service response',()=>{
 const h=environment(),old=h.control({action:'start'}).data;
 Object.assign(old,{status:'starting',startDeadlineMs:999});h.map.set(h.index,JSON.stringify(old));
 const result=h.control({action:'start'});
 assert.equal(result.data.recoveredFrom,'START_TIMEOUT');assert.notEqual(result.data.sessionId,old.sessionId);
});
test('state never creates a service',()=>{let h=environment();assert.equal(h.control({action:'state'}).data.active,false);assert.equal(h.launches.length,0);});
test('start launches only versioned owned service and reports actual ready',()=>{let h=environment();let r=h.control({action:'start',assetVersion:'abc'});assert.equal(r.ok,true);assert.equal(r.data.engineId,71);assert.equal(h.launches.length,1);assert.equal(h.launches[0].file,'/private/mcp/viewhost/lib/viewhost.js');assert.equal(r.data.assetVersion,'abc');});
test('permission is reported without starting or requesting it',()=>{let h=environment();h.setPermission(false);let r=h.control({action:'start'});assert.equal(r.error.code,'OVERLAY_PERMISSION_REQUIRED');assert.equal(h.launches.length,0);assert.equal(h.map.size,0);});
test('start reuse never force stops or replaces existing service',()=>{let h=environment();let first=h.control({action:'start'});let next=h.control({action:'start'});assert.equal(next.data.sessionId,first.data.sessionId);assert.equal(h.launches.length,1);});
test('different client asset version refuses implicit replacement',()=>{let h=environment();h.control({action:'start',assetVersion:'old'});assert.equal(h.control({action:'start',assetVersion:'new'}).error.code,'VERSION_MISMATCH');assert.equal(h.launches.length,1);});
test('mutations require exact session',()=>{let h=environment();h.control({action:'start'});assert.equal(h.control({action:'host',sessionId:'wrong'}).error.code,'SESSION_MISMATCH');assert.equal(h.requests.length,0);});
test('same requestId from independent calls gets distinct transport UUIDs',()=>{let h=environment();let id=h.control({action:'start'}).data.sessionId;h.control({action:'resize',sessionId:id,requestId:'same',params:{widthPx:600}});h.control({action:'resize',sessionId:id,requestId:'same',params:{widthPx:700}});assert.notEqual(h.requests[0].seq,h.requests[1].seq);assert.equal(h.requests[0].params.widthPx,600);assert.equal(h.requests[1].params.widthPx,700);});
test('unrelated prototype properties are never touched',()=>{let h=environment();h.map.set('viewhost.req.1','user');h.map.set('viewhost.res.1','user');let id=h.control({action:'start'}).data.sessionId;h.control({action:'state',sessionId:id});assert.equal(h.map.get('viewhost.req.1'),'user');assert.equal(h.map.get('viewhost.res.1'),'user');});
test('timeout removes only own pending request and declares unknown outcome',()=>{let h=environment();let id=h.control({action:'start'}).data.sessionId;h.setReplies(false);let r=h.control({action:'resize',sessionId:id,timeoutMs:100,params:{widthPx:600}});assert.equal(r.error.code,'REQUEST_TIMEOUT');assert.equal(r.unknownOutcome,true);assert.equal([...h.map.keys()].filter(k=>k.indexOf('.req.')>=0).length,0);});
test('expired reply cleanup keeps live replies',()=>{let h=environment();h.map.set('aijs.viewhost.v1.old.res.expired',JSON.stringify({expiresAt:1}));h.map.set('aijs.viewhost.v1.old.res.live',JSON.stringify({expiresAt:99999}));h.control({action:'state'});assert.equal(h.map.has('aijs.viewhost.v1.old.res.expired'),false);assert.equal(h.map.has('aijs.viewhost.v1.old.res.live'),true);});
test('launch and kill prototype actions are not public',()=>{let h=environment();for(const action of ['kill','launch','hostWindow','exit','startActivity'])assert.equal(h.control({action}).error.code,'UNSUPPORTED_ACTION');assert.equal(h.launches.length,0);});
test('a cleanup failure is stable across reads and close, even after a replacement starts',()=>{
 for(const restored of [false,true]) {
  const h=environment(),s=h.control({action:'start'}).data;
  const target={sessionId:s.sessionId,generation:s.generation};
  const terminal={closed:false,restored,lifecycle:'CLEANUP_FAILED',generation:s.generation,
   at:h.context.Date.now(),stopRequestedCount:2,stopConfirmedCount:1,pendingStopCount:1,error:'teardown'};
  h.map.set(h.index,JSON.stringify({...s,...terminal,status:'cleanup_failed',active:false}));
  h.map.set(s.namespace+'terminal',JSON.stringify(terminal));
  const read=action=>h.control({...target,action});
  const first=read('state').data;
  assert.equal(first.status,'inactive');assert.strictEqual(first.active,false);
  assert.equal(first.reason,'CLEANUP_FAILED');assert.equal(first.lifecycle,'CLEANUP_FAILED');
  assert.strictEqual(first.closed,false);assert.strictEqual(first.restored,restored);
  assert.strictEqual(first.unknownOutcome,true);assert.strictEqual(first.cleanupRetryable,false);
  assert.equal(first.cleanupError,'teardown');assert.equal(first.generation,s.generation);
  assert.equal(first.stopRequestedCount,2);assert.equal(first.stopConfirmedCount,1);assert.equal(first.pendingStopCount,1);
  for(const action of ['state','close']) {
   assert.deepStrictEqual(read(action).data,first);
   assert.equal(h.control({...target,action,generation:'wrong'}).error.code,'GENERATION_MISMATCH');
  }
  const next=h.control({action:'start'}).data;
  assert.deepStrictEqual(read('state').data,first);
  assert.equal(read('close').error.code,'SESSION_MISMATCH');
  assert.deepStrictEqual(JSON.parse(h.map.get(h.index)).generation,next.generation);
  assert.equal(h.requests.length,0);
 }
});
test('state requires explicit close evidence, including after startup and restore',()=>{
 const h=environment(),key='aijs.viewhost.v1.past.terminal';
 for(const t of [{restored:true},{closed:false,restored:true},{closed:true,startFailure:'startup'},{reset:true,closed:true}]){
  h.map.set(key,JSON.stringify({...t,at:1000}));
  const r=h.control({action:'state',sessionId:'past'});
  assert.equal(r.data.status,'inactive');assert.strictEqual(r.data.unknownOutcome,true);
 }
 h.map.set(key,JSON.stringify({closed:true,restored:true,at:1000}));
 const r=h.control({action:'state',sessionId:'past'});
 assert.equal(r.data.status,'closed');assert.strictEqual(r.data.terminal.restored,true);
 assert.strictEqual(r.data.closed,true);assert.strictEqual(r.data.unknownOutcome,false);
});
test('UI thread call fails before starting or waiting',()=>{let h=environment();h.context.android.os.Looper.myLooper=()=> 'UI';let r=h.control({action:'start'});assert.equal(r.error.code,'CLIENT_FAILED');assert.equal(h.launches.length,0);});
test('new start uses unique bridge requestId as cleanup identity',()=>{let h=environment();let r=h.control({action:'start',requestId:'bridge-owned-uuid'});assert.equal(r.data.sessionId,'bridge-owned-uuid');assert.equal(r.data.created,true);});
test('explicit session takes precedence over requestId',()=>{let h=environment();let r=h.control({action:'start',sessionId:'explicit-owned',requestId:'bridge-owned'});assert.equal(r.data.sessionId,'explicit-owned');});
test('reusing an active session ignores new requestId and reports created false',()=>{let h=environment();let first=h.control({action:'start',requestId:'original-owned'});let second=h.control({action:'start',requestId:'new-owned'});assert.equal(second.data.sessionId,first.data.sessionId);assert.equal(second.data.created,false);assert.equal(h.launches.length,1);});
test('zero timeout is rejected before launching',()=>{let h=environment();assert.equal(h.control({action:'start',timeoutMs:0}).error.code,'INVALID_ARGUMENT');assert.equal(h.launches.length,0);});
test('owner-only cleanup rejects a different bridge owner without dispatch',()=>{let h=environment();let id=h.control({action:'start',ownerId:'creator'}).data.sessionId;let r=h.control({action:'close',sessionId:id,ownerOnly:true,ownerId:'someone-else'});assert.equal(r.error.code,'OWNER_MISMATCH');assert.equal(h.requests.length,0);});
test('owner-only cleanup forwards matching ownership to service',()=>{let h=environment();let id=h.control({action:'start',ownerId:'creator'}).data.sessionId;assert.equal(h.control({action:'close',sessionId:id,ownerOnly:true,ownerId:'creator'}).ok,true);assert.equal(h.requests[0].ownerOnly,true);assert.equal(h.requests[0].ownerId,'creator');});
test('explicit known-session close remains allowed independently of auto owner',()=>{let h=environment();let id=h.control({action:'start',ownerId:'creator'}).data.sessionId;assert.equal(h.control({action:'close',sessionId:id,ownerId:'another-bridge'}).ok,true);assert.equal(h.requests[0].ownerOnly,false);});
test('absolute queued deadline rejects start before any launch or reservation',()=>{let h=environment();let r=h.control({action:'start',requestId:'expired-owner',deadlineMs:999});assert.equal(r.error.code,'REQUEST_EXPIRED');assert.equal(r.unknownOutcome,false);assert.equal(h.launches.length,0);assert.equal(h.map.size,0);});
test('absolute deadline clamps dispatched command instead of renewing queue budget',()=>{let h=environment();let id=h.control({action:'start'}).data.sessionId;let r=h.control({action:'resize',sessionId:id,deadlineMs:1030,timeoutMs:10000,params:{widthPx:600}});assert.equal(r.ok,true);assert.equal(h.requests[0].deadline,1030);});
test('new service carries its original absolute startup deadline',()=>{let h=environment();let r=h.control({action:'start',requestId:'deadline-owner',deadlineMs:1100,timeoutMs:10000});assert.equal(r.ok,true);assert.equal(JSON.parse(h.launches[0].config.arguments.viewhostConfig).startDeadlineMs,1100);});
test('late service startup fails before creating a window and clears only its reservation',()=>{
 const entry=fs.readFileSync(path.resolve(__dirname,'../../../apps/app/src/main/assets/mcp/viewhost/lib/viewhost.js'),'utf8');
 const core=fs.readFileSync(path.resolve(__dirname,'../../../apps/app/src/main/assets/mcp/viewhost/lib/core.js'),'utf8');
 for(const lateDuringLoad of [false,true]) {
  const values=new Map(), session='delayed-owned', ns='aijs.viewhost.v1.'+session+'.';let now=lateDuringLoad?1000:2000,reads=0,windows=0;
  const config={sessionId:session,namespace:ns,startDeadlineMs:1500};values.set('aijs.viewhost.v1.active',JSON.stringify(config));
  const context={Date:{now:()=>now},device:{width:1080},engines:{myEngine:()=>({execArgv:{viewhostConfig:JSON.stringify(config)},getSource:()=>'/private/lib/viewhost.js'})},
   files:{read:()=>{reads++;now=2000;return core.substring(0,core.indexOf('var win ='))+'floaty.rawWindow();';}},
   floaty:{rawWindow:()=>{windows++;}},
   java:{lang:{System:{getProperty:k=>values.get(k)||null,setProperty:(k,v)=>values.set(k,v),getProperties:()=>({remove:(k,old)=>{if(values.get(k)===old)values.delete(k);}})}}}};
  vm.createContext(context);assert.throws(()=>vm.runInContext(entry,context),/expired/);
  assert.equal(windows,0);assert.equal(reads,lateDuringLoad?1:0);assert.equal(values.has('aijs.viewhost.v1.active'),false);
  assert.equal(JSON.parse(values.get(ns+'terminal')).startFailureCode,'REQUEST_EXPIRED');
 }
});
let failed=0;for(const[name,run]of cases){try{run();console.log('PASS '+name);}catch(e){failed++;console.error('FAIL '+name+'\n'+e.stack);}}console.log((cases.length-failed)+'/'+cases.length+' passed');process.exitCode=failed?1:0;
