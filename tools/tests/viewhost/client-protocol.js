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
test('state for closed session returns terminal evidence',()=>{let h=environment();h.map.set('aijs.viewhost.v1.past.terminal',JSON.stringify({restored:true,at:1000}));let r=h.control({action:'state',sessionId:'past'});assert.equal(r.data.status,'closed');assert.equal(r.data.terminal.restored,true);});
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
