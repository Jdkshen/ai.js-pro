/* Versioned, same-process client. Does not touch the user's original viewhost.* service. */
var VERSION_PREFIX = "aijs.viewhost.v1.", INDEX_KEY = VERSION_PREFIX + "active";
var ALLOWED = ["start","state","targets","host","resize","fit","query","tap","scroll","setText","snap","restore","closeTarget","close","reset"];
// The command deadline bounds the caller, not the lifetime of its controller.
// An already running Android callback (notably Autofill) may complete later.
var RECOVERY_GRACE_MS = 5000;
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
function staleReason(record) {
    if (record.status==="starting") return Date.now()>=record.startDeadlineMs ? "START_TIMEOUT" : null;
    if (record.status!=="ready") return record.status==="cleanup_failed" ? "CLEANUP_FAILED" : null;
    var running=json(read(record.namespace+"running"));
    if (running && (!running.generation || record.generation===running.generation)) {
        var grace = running.action && running.action!=="close" ? RECOVERY_GRACE_MS : 0;
        return Date.now()>=running.deadline+grace ? "REQUEST_TIMEOUT" : null;
    }
    var heartbeat=Number(read(record.namespace+"heartbeat")||record.startedAt||0);
    if (!heartbeat || Date.now()-heartbeat>3000) return "HEARTBEAT_EXPIRED";
    if (record.engineId && Date.now()-heartbeat>350) {
        try {
            var live=engines.all(), found=false;
            for(var i=0;i<live.length;i++) if(String(live[i].id)===String(record.engineId))found=true;
            if(live.length && !found)return "CONTROLLER_EXITED";
        } catch(ignore) {} // Fall back to the bounded heartbeat check.
    }
    if (record.applying || (record.acceptedRevision>record.appliedRevision &&
            record.acceptedRevision!==record.failedRevision && record.acceptedRevision!==record.unknownRevision)) return "REVISION_STALLED";
    return null;
}
function same(record,other) {
    return !!other && record.sessionId===other.sessionId && record.generation===other.generation &&
        record.namespace===other.namespace && record.ownerId===other.ownerId;
}
// Revoke only the observed incarnation. The service restores views on its own
// thread, even if the normal command queue is stalled. Never kill user engines.
function revoke(record,reason) {
    var raw=read(INDEX_KEY), current=json(raw);
    if(!same(record,current)||!props().remove(INDEX_KEY,raw)) return false;
    var evidence={at:Date.now(),reset:true,reason:reason,engineId:record.engineId,generation:record.generation,
        closed:false,restored:false,unknownOutcome:true};
    if(reason==="CLEANUP_FAILED") {
        evidence.lifecycle=reason;evidence.cleanupRetryable=false;
        evidence.restored=record.restored===true;
        evidence.error=record.restoreError||record.cleanupError;
        evidence.stopRequestedCount=record.stopRequestedCount;
        evidence.stopConfirmedCount=record.stopConfirmedCount;
        evidence.pendingStopCount=record.pendingStopCount;
    }
    props().putIfAbsent(record.namespace+"terminal",JSON.stringify(evidence));
    java.lang.System.clearProperty(record.namespace+"running");
    java.lang.System.clearProperty(record.namespace+"heartbeat");
    java.lang.System.clearProperty(record.namespace+"wake");
    return true;
}
function inactive(record,reason,restored) {
    if(!restored) {
        var receipt=terminalReceipt(record.sessionId,json(read(record.namespace+"terminal")),record.generation,"state");
        if(receipt)return receipt;
    }
    return {ok:true,data:{active:false,status:"inactive",sessionId:record.sessionId,
        reset:true,reason:reason,applying:false,restored:!!restored,unknownOutcome:!restored}};
}
// An inactive controller may have restored its window but failed to stop a
// script. Use the same evidence on eviction, subsequent reads and close retries.
function terminalReceipt(sessionId,terminal,generation,action) {
    if(!terminal)return null;
    if(generation && terminal.generation!==generation)
        return fail("GENERATION_MISMATCH","Stale terminal generation",sessionId,false);
    var failed=terminal.lifecycle==="CLEANUP_FAILED" || terminal.reason==="CLEANUP_FAILED";
    var startup=terminal.startFailureCode || terminal.startFailure;
    var closed=terminal.closed===true && !failed && !startup && !terminal.reset;
    if(action==="close" && !closed && !failed)return null;
    var data={active:false,status:closed?"closed":"inactive",sessionId:sessionId,closed:closed,
        restored:terminal.restored===true,unknownOutcome:!closed||terminal.restored!==true||terminal.unknownOutcome===true,
        generation:terminal.generation,stopRequestedCount:terminal.stopRequestedCount,
        stopConfirmedCount:terminal.stopConfirmedCount,pendingStopCount:terminal.pendingStopCount};
    if(closed && terminal.generation)data.lifecycle="CLOSED";
    if(action==="close" && closed)data.idempotent=true;
    else {
        data.applying=false;data.terminal=terminal;data.cleanupRetryable=false;
        if(terminal.reset)data.reset=true;
        if(failed) {
            data.lifecycle="CLEANUP_FAILED";data.reason="CLEANUP_FAILED";
            data.cleanupError=terminal.error || terminal.cleanupError || null;
        } else if(!closed) {
            data.reason=terminal.reason || terminal.startFailureCode || (startup ? "SERVICE_START_FAILED" : "SERVICE_EXITED");
        }
    }
    return {ok:true,data:data};
}
function reset(record,request) {
    var reason=staleReason(record);
    if(!reason && record.status==="ready" && !read(record.namespace+"running")) {
        var closed=ask(record,"close",{},Math.min(1200,request.timeoutMs),request);
        if(closed.ok && closed.data.closed && closed.data.restored) {
            // close has already restored the views. Do not wait for exit handlers.
            return inactive(record,"CLOSED",true);
        }
    }
    if(!revoke(record,reason||"RESET") && index() && !same(record,index()))
        return fail("SESSION_MISMATCH","Session changed during reset",record.sessionId,false);
    return inactive(record,reason||"RESET",false);
}
function uncertain(reply,record,command) {
    // Never copy value/text or reissue a write. A follow-up state/query sees
    // the original session; only explicit reset or failed liveness retires it.
    reply.unknownOutcome=true;
    reply.retrySameArguments=false;
    reply.generation=record.generation;
    if(command.params.targetId)reply.targetId=command.params.targetId;
    if(command.action==="setText" && reply.data && reply.data.result)delete reply.data.result.value;
    if((command.action==="setText" || command.action==="scroll") && reply.ok &&
            reply.data && reply.data.applied===false) {
        reply.ok=false;
        reply.error={code:"UI_TIMEOUT",message:"UI update could not be confirmed. Read state and query before retrying."};
    }
    return reply;
}
function ask(record,action,params,timeout,scope) {
    var seq=uuid(), req=record.namespace+"req."+seq, res=record.namespace+"res."+seq;
    var deadline=Math.min(Date.now()+timeout,scope&&typeof scope.deadlineMs==="number"?scope.deadlineMs:Infinity);
    if(Date.now()>=deadline)return fail("REQUEST_EXPIRED","Request expired before dispatch",record.sessionId,false);
    var command={seq:seq,requestId:scope.requestId||seq,sessionId:record.sessionId,action:action,params:params||{},deadline:deadline,
        generation:record.generation,
        ownerOnly:!!(scope&&scope.ownerOnly),ownerId:scope&&scope.ownerId?String(scope.ownerId):null};
    write(req,JSON.stringify(command));write(record.namespace+"wake",seq);
    try {
        while(Date.now()<deadline) {
            var reply=json(read(res));
            if(reply) {
                java.lang.System.clearProperty(res);
                // New services echo both the outer request ID and the unique transport sequence.
                // A scoped launch intentionally shares its request ID between state and host.
                if(record.correlationVersion===2 && (reply.seq!==seq || reply.requestId!==command.requestId ||
                        reply.sessionId!==record.sessionId || reply.generation!==record.generation))
                    return fail("REPLY_MISMATCH","Stale ViewHost reply",record.sessionId,true);
                var closedLast=action==="closeTarget" && reply.ok===true && reply.data &&
                    reply.data.closed===true && reply.data.targetId===command.params.targetId;
                if(action==="closeTarget" && reply.ok && (!reply.data || reply.data.targetId!==command.params.targetId))
                    return uncertain(fail("REPLY_MISMATCH","Wrong target in close receipt",record.sessionId,true),record,command);
                if(action!=="close" && !closedLast && !same(record,index()))
                    return fail("SESSION_LOST","Session changed before acknowledgement",record.sessionId,true);
                // Both state and a reused start go through this same ready controller.
                if(action==="state" && reply.ok && reply.data && reply.data.active===true && reply.data.status===undefined)
                    reply.data.status=record.status;
                if(reply.unknownOutcome || reply.data && reply.data.unknownOutcome ||
                        reply.error && (reply.error.code==="UI_TIMEOUT" || reply.error.code==="REQUEST_TIMEOUT"))
                    return uncertain(reply,record,command);
                return reply;
            }
            var terminal=json(read(record.namespace+"terminal"));
            if((action==="close" || action==="state") && terminal) {
                var receipt=terminalReceipt(record.sessionId,terminal,record.correlationVersion===2 ? record.generation : scope.generation,action);
                if(receipt)return receipt;
            }
            // Last-tab teardown may publish a session terminal just before
            // the target-specific receipt. Wait only for this request's reply.
            if(terminal && !(action==="closeTarget" && terminal.closed && terminal.generation===record.generation))
                return fail(terminal.startFailure?"SERVICE_START_FAILED":"SERVICE_EXITED",terminal.startFailure||"ViewHost service exited before replying",record.sessionId,!terminal.restored);
            sleep(15);
        }
    } finally {java.lang.System.clearProperty(req);}
    return uncertain(fail("REQUEST_TIMEOUT","Outcome unknown. Check state and query before any further changes.",
        record.sessionId,true),record,command);
}
function validSession(value) { return typeof value==="string" && /^[a-zA-Z0-9-]{1,80}$/.test(value); }
function waitReady(record,timeout,joining) {
    var deadline=Math.min(Date.now()+timeout,record.startDeadlineMs||Infinity);
    while(Date.now()<deadline) {
        var terminal=json(read(record.namespace+"terminal"));
        if(terminal)return fail(terminal.startFailureCode||"SERVICE_START_FAILED",terminal.startFailure||"Service exited during startup",record.sessionId,!terminal.restored);
        var active=index();
        if(!same(record,active))return fail("SESSION_LOST","Session reservation disappeared",record.sessionId,true);
        if(active.status==="ready")return {ok:true,data:active};
        sleep(20);
    }
    // A second caller with a shorter deadline must not cancel the original startup.
    if (!joining || Date.now()>=record.startDeadlineMs) revoke(record,"START_TIMEOUT");
    return fail("START_TIMEOUT","Service startup outcome is unknown; inspect state before retrying",record.sessionId,true);
}
function start(request) {
    var prior=index(), version=String(request.assetVersion||"v1");
    var reason=prior && staleReason(prior);
    if(request.generation && (!prior || prior.generation!==request.generation || reason))
        return fail("GENERATION_MISMATCH","Cannot start or recover a stale generation",request.sessionId,false);
    if(prior && request.sessionId && request.sessionId!==prior.sessionId)
        return fail("SESSION_MISMATCH","An independent service session is already reserved",request.sessionId,false);
    if(reason) {
        if(!revoke(prior,reason))return fail("SESSION_LOST","Session changed during recovery",prior.sessionId,false);
        request.sessionId=null;
        prior=null;
    }
    if(prior) {
        if(prior.lifecycle==="CLOSING" || prior.lifecycle==="CLEANUP_FAILED")
            return fail("SERVICE_CLOSING","Retry close before starting a new session",prior.sessionId,true);
        if(prior.assetVersion!==version)return fail("VERSION_MISMATCH","Close the existing session before starting the updated assets",prior.sessionId,false);
        var existingTimeout=Math.min(request.timeoutMs,3000);
        if(prior.status==="ready") { var reused=ask(prior,"state",{},existingTimeout,request);if(reused.ok)reused.data.created=false;return reused; }
        var waiting=waitReady(prior,existingTimeout,true);if(waiting.ok)waiting.data.created=false;return waiting;
    }
    if(!android.provider.Settings.canDrawOverlays(context))return fail("OVERLAY_PERMISSION_REQUIRED","Grant overlay permission manually in Android settings",null,false);
    var session=request.sessionId||request.requestId||uuid();
    if(!validSession(session))return fail("INVALID_SESSION","Invalid sessionId",null,false);
    if(read(namespace(session)+"terminal"))return fail("SESSION_RETIRED","Start without a sessionId to allocate a new session",session,false);
    var record={active:true,status:"starting",lifecycle:"STARTING",sessionId:session,generation:uuid(),namespace:namespace(session),assetVersion:version,
        darkChrome:request.darkChrome!==false,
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
    var started=waitReady(record,request.timeoutMs);
    if(started.ok) {started.data.created=true;if(reason)started.data.recoveredFrom=reason;}
    return started;
}
function control(request) {
    var reply=dispatch(request);
    reply.requestId=request && request.requestId || uuid();
    return reply;
}
function dispatch(request) {
    try {
        request=request||{};
        if(request.deadlineMs!==undefined) {
            if(typeof request.deadlineMs!=="number"||!isFinite(request.deadlineMs))return fail("INVALID_ARGUMENT","deadlineMs must be a finite timestamp",request.sessionId,false);
            if(Date.now()>=request.deadlineMs)return fail("REQUEST_EXPIRED","Request expired while queued before client execution",request.sessionId,false);
        }
        assertWorker();cleanupExpired();
        var action=String(request.action||"state");
        if(ALLOWED.indexOf(action)<0)return fail("UNSUPPORTED_ACTION","Unsupported viewhost action: "+action,request.sessionId,false);
        if(action==="close" && (request.targetId!==undefined || request.params && Object.keys(request.params).length))
            return fail("INVALID_ARGUMENT","close ends the whole session; use closeTarget with targetId",request.sessionId,false);
        if(action==="closeTarget" && (!request.params || typeof request.params.targetId!=="string" || !request.params.targetId.trim()))
            return fail("TARGET_REQUIRED","closeTarget needs an exact targetId",request.sessionId,false);
        var limit=action==="start"?12000:3000;
        var duration=Number(request.timeoutMs===undefined?limit:request.timeoutMs);
        if(!isFinite(duration)||duration<100||duration>30000)return fail("INVALID_ARGUMENT","timeoutMs must be 100..30000",request.sessionId,false);
        if(!(action==="host" && request.params && request.params.launchTicket))duration=Math.min(duration,limit);
        if(request.deadlineMs!==undefined)duration=Math.min(duration,request.deadlineMs-Date.now());
        if(duration<=0)return fail("REQUEST_EXPIRED","Request expired before execution",request.sessionId,false);
        request.timeoutMs=Math.max(1,Math.floor(duration));
        request.deadlineMs=Math.min(request.deadlineMs||Infinity,Date.now()+request.timeoutMs);
        if(request.generation!==undefined && (!validSession(request.generation) || !validSession(request.sessionId)))
            return fail("INVALID_ARGUMENT","generation requires a valid sessionId",request.sessionId,false);
        if(action==="start")return start(request);
        var active=index();
        if(request.generation && active && active.sessionId===request.sessionId && active.generation!==request.generation)
            return fail("GENERATION_MISMATCH","Stale ViewHost session generation",request.sessionId,false);
        if(action==="state") {
            if(request.sessionId && (!active||request.sessionId!==active.sessionId)) {
                var previous=validSession(request.sessionId)?json(read(namespace(request.sessionId)+"terminal")):null;
                if(previous)return terminalReceipt(request.sessionId,previous,request.generation,action);
                return fail("SESSION_MISMATCH","Requested session is not the active session",request.sessionId,false);
            }
            if(!active)return {ok:true,data:{active:false,status:"inactive"}};
            var reason=staleReason(active);
            if(reason) {
                if(revoke(active,reason))return inactive(active,reason,false);
                var recent=terminalReceipt(active.sessionId,json(read(active.namespace+"terminal")),active.generation,action);
                return recent||fail("SESSION_LOST","Session changed during state query",active.sessionId,true);
            }
            if(active.status!=="ready")return {ok:true,data:active};
            return ask(active,"state",{},request.timeoutMs,request);
        }
        if(!active) {
            if(action==="close" && validSession(request.sessionId)) {
                var receipt=terminalReceipt(request.sessionId,json(read(namespace(request.sessionId)+"terminal")),request.generation,action);
                if(receipt)return receipt;
            }
            return fail("SERVICE_NOT_RUNNING","Call start first",request.sessionId,false);
        }
        if(!request.sessionId || request.sessionId!==active.sessionId)return fail("SESSION_MISMATCH","Use the exact sessionId returned by start",request.sessionId,false);
        if(request.ownerOnly && (!request.ownerId || String(request.ownerId)!==active.ownerId))
            return fail("OWNER_MISMATCH","Automatic cleanup owner does not own this service",request.sessionId,false);
        if(action==="reset")return reset(active,request);
        var stale=staleReason(active);
        if(stale && revoke(active,stale)) {
            if(action==="close")return inactive(active,stale,false);
            return fail("SESSION_EXPIRED","Session expired: "+stale+". Call start again.",active.sessionId,true);
        }
        if(active.status!=="ready")return fail("SERVICE_NOT_READY","Service is still starting",request.sessionId,true);
        return ask(active,action,request.params||{},request.timeoutMs,request);
    } catch(e) { return fail("CLIENT_FAILED",e,request&&request.sessionId,true); }
}
module.exports={control:control};
