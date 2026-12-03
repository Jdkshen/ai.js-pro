/* Versioned, same-process client. Does not touch the user's original viewhost.* service. */
var VERSION_PREFIX = "aijs.viewhost.v1.", INDEX_KEY = VERSION_PREFIX + "active";
var ALLOWED = ["start","state","targets","host","resize","fit","query","tap","setText","snap","restore","close"];
function props() { return java.lang.System.getProperties(); }
function read(key) { return String(java.lang.System.getProperty(key) || ""); }
function write(key,value) { java.lang.System.setProperty(key,String(value)); }
function fail(code,message,sessionId,unknown) {
    return {ok:false,error:{code:code,message:String(message)},sessionId:sessionId||null,unknownOutcome:!!unknown};
}
function json(value) { try { return JSON.parse(String(value||"null")); } catch(e) { return null; } }
function uuid() { return String(java.util.UUID.randomUUID()); }
function index() { return json(read(INDEX_KEY)); }
function libRoot() {
    var uri=""; try { uri=String(module.uri||""); } catch(e){}
    uri=uri.replace(/^file:\/\//,"").replace(/\\/g,"/");
    if(uri && /\/client\.js$/.test(uri))return uri.substring(0,uri.lastIndexOf("/"));
    return String(files.cwd()).replace(/\/$/,"");
}
function assertWorker() {
    if(android.os.Looper.myLooper()===android.os.Looper.getMainLooper())throw new Error("ViewHost client must run off the Android UI thread");
}
function cleanupExpired() {
    var keys=props().stringPropertyNames().toArray(), current=index(), terminals=[];
    for(var i=0;i<keys.length;i++) {
        var key=String(keys[i]); if(key.indexOf(VERSION_PREFIX)!==0||key===INDEX_KEY)continue;
        if(key.indexOf(".res.")>=0) { var r=json(read(key));if(r&&r.expiresAt<Date.now())java.lang.System.clearProperty(key); }
        else if(/\.terminal$/.test(key)) { var t=json(read(key));if(t)terminals.push({key:key,time:t.at||0}); }
    }
    terminals.sort(function(a,b){return b.time-a.time;});
    for(var n=0;n<terminals.length;n++)if(n>=16||Date.now()-terminals[n].time>3600000)java.lang.System.clearProperty(terminals[n].key);
}
function namespace(session) { return VERSION_PREFIX+session+"."; }
function currentState(record) {
    if(!record)return {active:false,status:"inactive",assetVersion:null};
    var hb=Number(read(record.namespace+"heartbeat")||0);
    if(record.status==="ready" && hb && Date.now()-hb>30000)
        return {active:false,status:"unresponsive",sessionId:record.sessionId,assetVersion:record.assetVersion,unknownOutcome:true};
    return record;
}
function ask(record,action,params,timeout,scope) {
    var seq=uuid(), req=record.namespace+"req."+seq, res=record.namespace+"res."+seq;
    var deadline=Math.min(Date.now()+timeout,scope&&typeof scope.deadlineMs==="number"?scope.deadlineMs:Infinity);
    if(Date.now()>=deadline)return fail("REQUEST_EXPIRED","Request expired before dispatch",record.sessionId,false);
    var command={seq:seq,sessionId:record.sessionId,action:action,params:params||{},deadline:deadline,
        ownerOnly:!!(scope&&scope.ownerOnly),ownerId:scope&&scope.ownerId?String(scope.ownerId):null};
    write(req,JSON.stringify(command));write(record.namespace+"wake",seq);
    try {
        while(Date.now()<deadline) {
            var reply=json(read(res));
            if(reply) { java.lang.System.clearProperty(res);return reply; }
            var terminal=json(read(record.namespace+"terminal"));
            if(terminal) return fail(terminal.startFailure?"SERVICE_START_FAILED":"SERVICE_EXITED",terminal.startFailure||"ViewHost service exited before replying",record.sessionId,!terminal.restored);
            sleep(15);
        }
    } finally {java.lang.System.clearProperty(req);}
    return fail("REQUEST_TIMEOUT","Request may already have been applied; inspect state and revision before retrying",record.sessionId,true);
}
function validSession(value) { return typeof value==="string" && /^[a-zA-Z0-9-]{1,80}$/.test(value); }
function waitReady(record,timeout) {
    var deadline=Math.min(Date.now()+timeout,record.startDeadlineMs||Infinity);
    while(Date.now()<deadline) {
        var terminal=json(read(record.namespace+"terminal"));
        if(terminal)return fail(terminal.startFailureCode||"SERVICE_START_FAILED",terminal.startFailure||"Service exited during startup",record.sessionId,!terminal.restored);
        var active=index();
        if(!active||active.sessionId!==record.sessionId)return fail("SESSION_LOST","Session reservation disappeared",record.sessionId,true);
        if(active.status==="ready")return {ok:true,data:active};
        sleep(20);
    }
    return fail("START_TIMEOUT","Service startup outcome is unknown; inspect state before retrying",record.sessionId,true);
}
function start(request) {
    var prior=index(), version=String(request.assetVersion||"v1");
    if(prior) {
        if(request.sessionId&&request.sessionId!==prior.sessionId)return fail("SESSION_MISMATCH","An independent service session is already reserved",request.sessionId,false);
        if(prior.assetVersion!==version)return fail("VERSION_MISMATCH","Close the existing session before starting the updated assets",prior.sessionId,false);
        if(prior.status==="ready") { var reused=ask(prior,"state",{},request.timeoutMs,request);if(reused.ok)reused.data.created=false;return reused; }
        var waiting=waitReady(prior,request.timeoutMs);if(waiting.ok)waiting.data.created=false;return waiting;
    }
    if(!android.provider.Settings.canDrawOverlays(context))return fail("OVERLAY_PERMISSION_REQUIRED","Grant overlay permission manually in Android settings",null,false);
    var session=request.sessionId||request.requestId||uuid();
    if(!validSession(session))return fail("INVALID_SESSION","Invalid sessionId",null,false);
    var record={active:true,status:"starting",sessionId:session,namespace:namespace(session),assetVersion:version,
        startDeadlineMs:request.deadlineMs===undefined?Date.now()+request.timeoutMs:request.deadlineMs,
        ownerId:request.ownerId?String(request.ownerId):uuid(),startedAt:Date.now(),process:{pid:Number(android.os.Process.myPid()),name:String(context.getPackageName())+":script"}};
    if(Date.now()>=record.startDeadlineMs)return fail("REQUEST_EXPIRED","Request expired before reserving service",session,false);
    var raw=JSON.stringify(record), existing=props().putIfAbsent(INDEX_KEY,raw);
    if(existing!==null) return fail("SERVICE_BUSY","Another client has reserved a session; inspect state",session,false);
    try {
        engines.execScriptFile(libRoot()+"/lib/viewhost.js",{path:libRoot(),arguments:{viewhostConfig:JSON.stringify(record)}});
    } catch(e) {
        props().remove(INDEX_KEY,raw);
        return fail("SERVICE_START_FAILED",e,session,false);
    }
    var started=waitReady(record,request.timeoutMs);if(started.ok)started.data.created=true;return started;
}
function control(request) {
    try {
        request=request||{};
        if(request.deadlineMs!==undefined) {
            if(typeof request.deadlineMs!=="number"||!isFinite(request.deadlineMs))return fail("INVALID_ARGUMENT","deadlineMs must be a finite timestamp",request.sessionId,false);
            if(Date.now()>=request.deadlineMs)return fail("REQUEST_EXPIRED","Request expired while queued before client execution",request.sessionId,false);
        }
        assertWorker();cleanupExpired();
        var action=String(request.action||"state");
        if(ALLOWED.indexOf(action)<0)return fail("UNSUPPORTED_ACTION","Unsupported viewhost action: "+action,request.sessionId,false);
        var duration=Number(request.timeoutMs===undefined?15000:request.timeoutMs);
        if(!isFinite(duration)||duration<100||duration>30000)return fail("INVALID_ARGUMENT","timeoutMs must be 100..30000",request.sessionId,false);
        if(request.deadlineMs!==undefined)duration=Math.min(duration,request.deadlineMs-Date.now());
        if(duration<=0)return fail("REQUEST_EXPIRED","Request expired before execution",request.sessionId,false);
        request.timeoutMs=Math.max(1,Math.floor(duration));
        if(action==="start")return start(request);
        var active=index();
        if(action==="state") {
            if(request.sessionId && (!active||request.sessionId!==active.sessionId)) {
                var previous=validSession(request.sessionId)?json(read(namespace(request.sessionId)+"terminal")):null;
                if(previous)return {ok:true,data:{active:false,status:"closed",sessionId:request.sessionId,terminal:previous}};
                return fail("SESSION_MISMATCH","Requested session is not the active session",request.sessionId,false);
            }
            if(!active)return {ok:true,data:{active:false,status:"inactive"}};
            if(active.status!=="ready")return {ok:true,data:currentState(active)};
            return ask(active,"state",{},request.timeoutMs,request);
        }
        if(!active)return fail("SERVICE_NOT_RUNNING","Call start first",request.sessionId,false);
        if(!request.sessionId || request.sessionId!==active.sessionId)return fail("SESSION_MISMATCH","Use the exact sessionId returned by start",request.sessionId,false);
        if(active.status!=="ready")return fail("SERVICE_NOT_READY","Service is still starting",request.sessionId,true);
        if(action==="close" && request.ownerOnly && (!request.ownerId || String(request.ownerId)!==active.ownerId))
            return fail("OWNER_MISMATCH","Automatic cleanup owner does not own this service",request.sessionId,false);
        return ask(active,action,request.params||{},request.timeoutMs,request);
    } catch(e) { return fail("CLIENT_FAILED",e,request&&request.sessionId,true); }
}
module.exports={control:control};
