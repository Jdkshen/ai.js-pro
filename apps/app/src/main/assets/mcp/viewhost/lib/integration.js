/* AI.js Pro integration. Public commands never dispatch the prototype's launch/kill/start handlers. */
var vhAcceptedRevision = 0, vhAppliedRevision = 0, vhLastUiError = null;
var VH_INDEX = "aijs.viewhost.v1.active";
var VH_PID = Number(android.os.Process.myPid());
var VH_ENGINE = String(engines.myEngine().id);
var VH_VIEW_CLASS = java.lang.Class.forName("android.view.View");
var vhClosing = false;
function vhUi(work) {
    var value, failure;
    ui.run(function () { try { value = work(); } catch (e) { failure = e; } });
    if (failure) throw failure;
    return value;
}
function vhSame(left,right) {
    if(left===right)return true;
    try{return !!left&&!!right&&left.equals(right);}catch(ignored){return false;}
}
function vhTargetGone(item) {
    if(item.dead)return true;
    if(item.a&&(item.a.isDestroyed()||item.a.isFinishing()))return true;
    if(item.decor&&!item.decor.isAttachedToWindow())return true;
    return false;
}
function vhRememberOriginal(item) {
    if(item.restoreRecord)return item.restoreRecord;
    var view=item.v,parent=view.getParent();
    if(!parent)throw new Error("Cannot host an already detached View");
    var explicit=android.os.Build.VERSION.SDK_INT<28||view.isPivotSet();
    var record={parent:parent,index:parent.indexOfChild(view),layout:view.getLayoutParams(),
        transform:{scaleX:view.getScaleX(),scaleY:view.getScaleY(),pivotX:view.getPivotX(),pivotY:view.getPivotY(),explicit:explicit},
        viewRestored:false};
    var decor=item.decor||(item.a?item.a.getWindow().getDecorView():null);
    var idx=decor?findWinIndex(decor):-1;
    if(idx>=0) {
        var params=winGlobal().params.get(idx);
        record.window={decor:decor,flags:Number(params.flags),alpha:Number(params.alpha),
            x:Number(params.x),y:Number(params.y),width:Number(params.width),height:Number(params.height)};
    }
    item.restoreRecord=record;return record;
}
function vhRestoreExpectedTransform(item,record) {
    Packages.com.jdkshen.aijspro.viewhost.ViewHostGeometry.restoreTransforms(item.v);
    if(!record || !record.transform)return;
    var transform=record.transform;
    // A hosted attach callback may have changed values before the first native geometry
    // update. The pre-detach record remains the authoritative restoration contract.
    if(item.v.getScaleX()!==transform.scaleX)item.v.setScaleX(transform.scaleX);
    if(item.v.getScaleY()!==transform.scaleY)item.v.setScaleY(transform.scaleY);
    if(!transform.explicit&&android.os.Build.VERSION.SDK_INT>=28) {
        if(item.v.isPivotSet())item.v.resetPivot();
    } else {
        if(item.v.getPivotX()!==transform.pivotX)item.v.setPivotX(transform.pivotX);
        if(item.v.getPivotY()!==transform.pivotY)item.v.setPivotY(transform.pivotY);
    }
}
function vhRestoreWindowNow(record) {
    if(!record||!record.window)return;
    var original=record.window,idx=findWinIndex(original.decor);
    if(idx<0)throw new Error("Original window disappeared during restore");
    var globals=winGlobal(),view=globals.views.get(idx),params=globals.params.get(idx);
    params.flags=original.flags;params.alpha=original.alpha;params.x=original.x;params.y=original.y;
    params.width=original.width;params.height=original.height;
    applyWinParams(view,params);
    // Keep all saved values until the actual WindowManager update succeeds.
    var key=hostWinKey(original.decor,idx);hiddenWins[key]=null;hiddenHostWins[key]=null;
}
function vhVerifyRestored(requireAll) {
    var errors=[];
    for(var i=0;i<reg.length;i++) {
        var item=reg[i],record=item.restoreRecord;
        if(item.restoreOutcome==="target_gone")continue;
        if(item.hosted) {if(requireAll)errors.push(item.name+": still hosted");continue;}
        if(!record)continue;
        if(vhTargetGone(item)) {errors.push(item.name+": target disappeared before cleanup");continue;}
        var view=item.v,t=record.transform;
        if(!record.viewRestored||!vhSame(view.getParent(),record.parent)||!vhSame(view.getLayoutParams(),record.layout)
            ||record.parent.indexOfChild(view)!==record.expectedIndex) {
            errors.push(item.name+": original parent/index/layout not restored");continue;
        }
        if(view.getScaleX()!==t.scaleX||view.getScaleY()!==t.scaleY
            ||(t.explicit&&(view.getPivotX()!==t.pivotX||view.getPivotY()!==t.pivotY))
            ||(!t.explicit&&android.os.Build.VERSION.SDK_INT>=28&&view.isPivotSet())) {
            errors.push(item.name+": original transform not restored");continue;
        }
        if(record.window) {
            var idx=findWinIndex(record.window.decor);
            if(idx<0){errors.push(item.name+": window missing during restore");continue;}
            var params=winGlobal().params.get(idx),win=record.window;
            if(Number(params.flags)!==win.flags||Math.abs(Number(params.alpha)-win.alpha)>0.00001
                ||Number(params.x)!==win.x||Number(params.y)!==win.y||Number(params.width)!==win.width||Number(params.height)!==win.height) {
                errors.push(item.name+": original window properties not restored");continue;
            }
            var key=hostWinKey(win.decor,idx);
            if(hiddenWins[key]||hiddenHostWins[key]){errors.push(item.name+": window restore record still pending");continue;}
        }
        item.restoreRecord=null;item.restoreFailure=null;item.restoreOutcome="restored";
    }
    if(errors.length){vhLastUiError=errors.join("; ");return false;}
    return true;
}

function vhError(code, message) { var e = new Error(message); e.viewhostCode = code; throw e; }
function vhInfo() {
    return { active: !closed, sessionId: VH_CONFIG.sessionId, ownerId: VH_CONFIG.ownerId, assetVersion: VH_CONFIG.assetVersion, engine: "rhino",
        engineId: VH_ENGINE, process: { pid: VH_PID, name: String(context.getPackageName()) + ":script" },
        backend: "native_geometry_rhino_control", acceptedRevision: vhAcceptedRevision,
        appliedRevision: vhAppliedRevision, targetGoneCount: reg.filter(function(item){return item.restoreOutcome==="target_gone";}).length, restoredTargetCount: reg.filter(function(item){return item.restoreOutcome==="restored";}).length, restorePending: reg.filter(function(item){return !!item.restoreRecord;}).length, applying: vhAppliedRevision < vhAcceptedRevision };
}
function vhOwnTargetId(item) {
    if (!item.vhTargetId) item.vhTargetId = VH_PID + ":" + (++vhTargetSequence) + ":" + VH_CONFIG.sessionId;
    return item.vhTargetId;
}
var vhTargetSequence = 0;
/* Leave user prototype instances and windows untouched; do not heal global alpha/flags. */
orphanWinHeal = function () {};
registerAutoHide = function () {};
unregisterAutoHide = function () {};
function vhScan() {
    sync();
    var globals = winGlobal();
    for (var wi = 0; wi < globals.views.size(); wi++) {
        var decor = globals.views.get(wi), lp = globals.params.get(wi);
        if (!decor || !lp || !decor.isAttachedToWindow()) continue;
        var type = Number(lp.type), cls = String(decor.getClass().getName());
        if (!(type === 2 || (type >= 1000 && type <= 1002))) continue;
        if (cls.indexOf("DecorView") < 0 && cls.indexOf("Popup") < 0) continue;
        if (isActivityDecor(decor) || decor.equals(win.root) || decor.equals(win.root.getRootView())) continue;
        var known = null;
        for (var ri = 0; ri < reg.length; ri++) if (!reg[ri].dead && reg[ri].decor && reg[ri].decor.equals(decor)) { known = reg[ri]; break; }
        if (known) { known.winIdx = wi; continue; }
        var content = contentOf(decor); if (!content || !content.v) continue;
        var item = { a: null, cv: content.cv, v: content.v, decor: decor, winIdx: wi,
            name: String(decor.getClass().getSimpleName()), ph: null, hosted: false, dead: false,
            autoTried: true, seq: ++_regSeq };
        reg.push(item); attachWinListener(item); dirty = true;
    }
    var found = [];
    for (var i = 0; i < reg.length; i++) {
        var it = reg[i]; if (it.dead) continue;
        found.push({ targetId: vhOwnTargetId(it), name: it.name, kind: it.decor ? "window" : "activity",
            processId: VH_PID, hosted: !!it.hosted, widthPx: it.vw || (it.v ? it.v.getWidth() : 0),
            heightPx: it.vh || (it.v ? it.v.getHeight() : 0) });
    }
    return found;
}
function vhTarget(params, requireHosted) {
    if (!params.targetId) vhError("TARGET_REQUIRED", "Use targets and supply its exact targetId");
    for (var i = 0; i < reg.length; i++) {
        var it = reg[i];
        if (vhOwnTargetId(it) !== String(params.targetId)) continue;
        if (it.dead || (it.a && (it.a.isDestroyed() || it.a.isFinishing()))) vhError("TARGET_GONE", "Target was destroyed");
        if (it.decor && !it.decor.isAttachedToWindow()) vhError("TARGET_GONE", "Target window was dismissed");
        if (requireHosted && !it.hosted) vhError("TARGET_NOT_HOSTED", "Host this target first");
        cur = i; return it;
    }
    vhError("TARGET_NOT_FOUND", "Target does not belong to this process/session");
}
function vhDrain(deadline) {
    if (!drainUiQueue(Math.max(1, Math.min(1500, deadline - Date.now())))) return false;
    while (Date.now() < deadline) {
        if (!_fitQueued && !_fitFollowupQueued && !_pendQueued && !_dragActive)
            return drainUiQueue(Math.max(1, Math.min(1000, deadline - Date.now())));
        sleep(10);
    }
    return false;
}
function vhMutationDone(data, deadline) {
    if (!vhDrain(deadline)) return { accepted: true, applied: false, unknownOutcome: true, result: data };
    if (vhLastUiError) vhError("UI_OPERATION_FAILED", vhLastUiError);
    if (!vhUi(function(){return vhVerifyRestored(false);})) vhError("RESTORE_FAILED",vhLastUiError);
    vhAppliedRevision = vhAcceptedRevision;
    return { accepted: true, applied: true, unknownOutcome: false, result: data };
}
function vhStrictNumber(params, name, min, max, fallback) {
    var value = params[name];
    if (value === undefined && fallback !== undefined) return fallback;
    if (typeof value !== "number" || !isFinite(value) || value < min || value > max)
        vhError("INVALID_ARGUMENT", name + " must be a finite number in " + min + ".." + max);
    return value;
}
function vhCommand(request) {
    var action = request.action, p = request.params || {}, data = {}, item;
    if (String(request.sessionId) !== VH_CONFIG.sessionId) vhError("SESSION_MISMATCH", "Session is not this service's session");
    if (request.ownerOnly && (!request.ownerId || request.ownerId !== VH_CONFIG.ownerId)) vhError("OWNER_MISMATCH","Automatic cleanup owner does not own this service");
    if (Date.now() >= request.deadline) vhError("REQUEST_EXPIRED", "Request expired before execution");
    if (vhClosing && action !== "state" && action !== "close") vhError("SERVICE_CLOSING", "Only state/close are accepted during cleanup");
    if (action === "state") {
        data = vhUi(function () { return stateData(); });
        data.targets = vhUi(vhScan); return data;
    }
    if (action === "targets") return { targets: vhUi(vhScan) };
    if (action === "query") return vhUi(function () {
        var it = vhTarget(p, true), out = []; walk(it.v, 0, 0, 0, out);
        return { targetId: vhOwnTargetId(it), nodes: out, truncated: out.length > 300, coordinateSpace: "natural_view_pixels" };
    });
    if (action === "close") {
        vhClosing = true; shuttingDown = true;
        var restored = teardownAndWait(Math.max(1, Math.min(2000, request.deadline - Date.now())));
        if (!restored) return { closed: false, restored: false, accepted: true, applied: false, unknownOutcome: true };
        _winClosed = true; vhUi(function () { win.close(); }); closed = true;
        return { closed: true, restored: true, accepted: true, applied: true, unknownOutcome: false };
    }
    if (["host", "resize", "fit", "tap", "setText", "snap", "restore"].indexOf(action) < 0)
        vhError("UNSUPPORTED_ACTION", "Unsupported viewhost action: " + action);
    vhLastUiError = null; vhAcceptedRevision++;
    if (action === "host") {
        item = vhUi(function () { vhScan(); var candidate=vhTarget(p, false);var check=hostPrecheck(candidate);if(!check.ok)vhError("TARGET_UNSUPPORTED",check.advice);vhRememberOriginal(candidate);return candidate; });
        vhUi(function () {
            if (item.decor && !item.wFlagsOff) { setWinTouchable(item.winIdx, false, item.decor); item.wFlagsOff = true; }
            item.hostFailure = null;
            if (item.hosted) showOnly(item); else doHost(item);
        });
        while (!item.hosted && !item.hostBlocked && !item.hostFailure && !item.dead && Date.now() < request.deadline) {
            if (item.a && (item.a.isDestroyed() || item.a.isFinishing())) { item.dead = true; break; }
            sleep(10);
        }
        if (item.dead) vhError("TARGET_GONE", "Target was destroyed while hosting");
        if (item.hostBlocked) vhError("TARGET_UNSUPPORTED", item.hostBlocked.why + ": " + item.hostBlocked.advice);
        if (item.hostFailure) vhError("HOST_FAILED", item.hostFailure);
        if (!item.hosted) return { accepted: true, applied: false, unknownOutcome: true };
        data = { targetId: vhOwnTargetId(item), hosted: true };
    } else if (action === "restore") {
        if (p.targetId) { item = vhUi(function () { return vhTarget(p, true); }); doUnhost(item); }
        else restoreAll();
        data = { restored: true };
    } else if (action === "resize") {
        var width = vhStrictNumber(p, "widthPx", 1, 16384), height = vhStrictNumber(p, "heightPx", 0, 16384, 0);
        var result = {}; cmdResize({ w: width / scale, h: height / scale }, result);
        if (result.err) vhError("INVALID_ARGUMENT", result.err); data = result.data;
    } else if (action === "fit") {
        if (p.mode !== "scale" && p.mode !== "stretch") vhError("INVALID_ARGUMENT", "mode must be scale or stretch");
        var fitResult = {}; vhUi(function () { cmdFit({mode:p.mode,uni:p.uni}, fitResult); });
        if (fitResult.err) vhError("INVALID_ARGUMENT", fitResult.err); data = fitResult.data;
    } else if (action === "tap") {
        data = vhUi(function () {
            var it = vhTarget(p, true), x, y;
            if (p.text !== undefined) {
                if (typeof p.text !== "string" || !p.text) vhError("INVALID_ARGUMENT", "text must be nonempty");
                var match = findByText(it, p.text); if (!match) vhError("NODE_NOT_FOUND", "No node text matched");
                x = match.cx; y = match.cy;
            } else { x = vhStrictNumber(p, "x", 0, it.vw); y = vhStrictNumber(p, "y", 0, it.vh); }
            dispatchTap(it, x, y); return { targetId: vhOwnTargetId(it), x:x,y:y, coordinateSpace:"natural_view_pixels" };
        });
    } else if (action === "setText") {
        data = vhUi(function () {
            var it = vhTarget(p, true), edits = findEditTexts(it);
            var index = vhStrictNumber(p, "index", 0, Math.max(0, edits.length - 1), 0);
            if (Math.floor(index) !== index) vhError("INVALID_ARGUMENT", "index must be an integer");
            if (typeof p.value !== "string" || p.value.length > 65536) vhError("INVALID_ARGUMENT", "value must be a string of at most 65536 characters");
            if (!edits.length) vhError("NODE_NOT_FOUND", "No editable node in target");
            edits[index].setText(p.value); edits[index].setSelection(edits[index].getText().length());
            return { targetId:vhOwnTargetId(it),index:index,value:String(edits[index].getText()) };
        });
    } else if (action === "snap") {
        data = vhUi(function () {
            var it = vhTarget(p, true);
            // Only the selected target. Export paths are intentionally private and session owned.
            var dest = p.path ? String(p.path) : (snapOutDir() + VH_CONFIG.sessionId + ".png"), result = {};
            if (it.vw * it.vh > 8000000) vhError("SNAP_TOO_LARGE", "View snapshot exceeds 8 million pixels");
            cmdSnap({path:dest,whole:false,full:false},result);
            if (result.err) vhError("SNAP_FAILED", result.err); return result.data;
        });
    }
    return vhMutationDone(data, request.deadline);
}
function vhPublishReady() {
    var current = String(java.lang.System.getProperty(VH_INDEX) || "");
    var info; try { info = JSON.parse(current); } catch (e) { vhError("SESSION_LOST", "Session reservation disappeared"); }
    if (info.sessionId !== VH_CONFIG.sessionId) vhError("SESSION_LOST", "Session reservation changed");
    var next = vhInfo(); next.status = "ready"; next.startedAt = info.startedAt; next.namespace = VH_CONFIG.namespace;
    if (!java.lang.System.getProperties().replace(VH_INDEX, current, JSON.stringify(next))) vhError("SESSION_LOST", "Session reservation changed");
    java.lang.System.setProperty(VH_CONFIG.namespace + "heartbeat", String(Date.now()));
}
function vhForget() {
    var current = String(java.lang.System.getProperty(VH_INDEX) || "");
    var pending = reg.some(function(item){return !!item.restoreRecord || !!item.hosted;});
    if (!_tornDown && pending) {
        var retained;
        try { retained=JSON.parse(current); if(retained.sessionId===VH_CONFIG.sessionId) {
            retained.active=false;retained.status="cleanup_failed";retained.unknownOutcome=true;
            retained.restoreError=vhLastUiError||"Restoration could not be confirmed";
            java.lang.System.getProperties().replace(VH_INDEX,current,JSON.stringify(retained));
        }} catch(retainError){}
        java.lang.System.setProperty(VH_CONFIG.namespace+"terminal",JSON.stringify({closed:false,restored:false,at:Date.now(),engineId:VH_ENGINE,error:vhLastUiError}));
        return;
    }
    try { if (JSON.parse(current).sessionId === VH_CONFIG.sessionId) java.lang.System.getProperties().remove(VH_INDEX,current); } catch (e) {}
    java.lang.System.setProperty(VH_CONFIG.namespace + "terminal", JSON.stringify({closed:closed,restored:_tornDown,at:Date.now(),engineId:VH_ENGINE}));
    var all = java.lang.System.getProperties().stringPropertyNames().toArray();
    for (var i=0;i<all.length;i++) {
        var key=String(all[i]);
        if (key.indexOf(VH_CONFIG.namespace)===0 && key!==VH_CONFIG.namespace+"terminal" && key.indexOf(RES_PREFIX)!==0) java.lang.System.clearProperty(key);
    }
}
