/* AI.js Pro integration. Public commands never dispatch the prototype's launch/kill/start handlers. */
var vhAcceptedRevision = 0, vhAppliedRevision = 0, vhLastUiError = null;
var VH_INDEX = "aijs.viewhost.v1.active";
var VH_PID = Number(android.os.Process.myPid());
var VH_ENGINE = String(engines.myEngine().id);
var VH_VIEW_CLASS = java.lang.Class.forName("android.view.View");
var vhClosing = false, vhInFlight = null, vhFailedRevision = 0;
var vhUnknownRevision = 0, vhLastDrain = null;
var vhLifecycle = "STARTING", vhInFlightId = null;
function vhOwnsIndex(record) {
    return !!record && record.sessionId===VH_CONFIG.sessionId &&
        record.generation===VH_CONFIG.generation && record.ownerId===VH_CONFIG.ownerId;
}
function vhCurrent() {
    try {return vhOwnsIndex(JSON.parse(String(java.lang.System.getProperty(VH_INDEX)||"null")));}
    catch(e) {return false;}
}
function vhRequestLive(request) {
    return !!request && request===vhInFlight && Date.now()<request.deadline &&
        (!vhInFlightId || (request.requestId===vhInFlightId && request.sessionId===VH_CONFIG.sessionId &&
            request.generation===VH_CONFIG.generation)) && vhCurrent();
}
// A newly launched page can still be inflating its first list or calendar.
// Allow its first layout to settle without extending the command's own deadline.
function vhLaunchHost(request) {
    return !!(request && request.action === "host" && request.params && request.params.launchTicket);
}
function vhUi(work) {
    var value, failure, request=vhInFlight, deadline=Date.now()+(vhLaunchHost(vhInFlight) ? 4500 : 1700);
    if(request) deadline=Math.min(deadline,request.deadline);
    var ran=Packages.com.jdkshen.aijspro.viewhost.ViewHostUi.runBefore(deadline,function () {
        try {
            if(request && !vhRequestLive(request))vhError("SESSION_LOST","Request expired or session reset");
            value = work();
        } catch (e) { failure = e; }
    });
    if(!ran)vhError("UI_TIMEOUT","Timed out waiting for the ViewHost UI thread");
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
    if(item.decor && (!item.decor.isAttachedToWindow() ||
            (item.popupToken && !vhSame(item.popupToken,item.decor.getWindowToken()))))return true;
    return false;
}
// WindowManagerGlobal keeps mutable LayoutParams. Never edit the live instance:
// a rejected update would otherwise compare equal to an unsubmitted restoration.
function vhWindowEntry(original) {
    var idx=findWinIndex(original.decor);
    if(idx<0) throw Error("WINDOW_MISSING");
    var g=winGlobal(), v=g.views.get(idx), p=g.params.get(idx);
    if(!p || !vhSame(v,original.decor) || !v.isAttachedToWindow() ||
            !vhSame(v.getWindowToken(),original.token) || !vhSame(p.token,original.owner))
        throw Error("WINDOW_REPLACED");
    return {view:v, params:p, index:idx};
}
function vhWindowCopy(params) {
    var copy=new android.view.WindowManager.LayoutParams();
    copy.copyFrom(params);
    return copy;
}
function vhOnScreen(view) {
    if (!view.isShown() || !view.isAttachedToWindow() || view.getWindowVisibility()!==0 ||
            Number(view.getAlpha())<=0 || !view.getWidth() || !view.getHeight() ||
            !view.getGlobalVisibleRect(new android.graphics.Rect())) return false;
    var xy=java.lang.reflect.Array.newInstance(java.lang.Integer.TYPE,2);
    view.getLocationOnScreen(xy);
    return xy[0]+view.getWidth()>0 && xy[1]+view.getHeight()>0 &&
        xy[0]<device.width && xy[1]<device.height;
}
function vhRememberOriginal(item) {
    if(item.restoreRecord)return item.restoreRecord;
    var view=item.v,parent=view.getParent();
    if(!parent)throw new Error("Cannot host an already detached View");
    var explicit=android.os.Build.VERSION.SDK_INT<28||view.isPivotSet();
    var record={parent:parent,index:parent.indexOfChild(view),layout:view.getLayoutParams(),
        transform:{scaleX:view.getScaleX(),scaleY:view.getScaleY(),pivotX:view.getPivotX(),pivotY:view.getPivotY(),explicit:explicit},
        viewRestored:false};
    // Embedded activities intentionally have no display window of their own.
    var decor=item.decor||(item.a&&!item.background?item.a.getWindow().getDecorView():null);
    if(decor) {
        var idx=findWinIndex(decor), token=decor.getWindowToken();
        if (idx<0 || !token || !vhSame(parent.getRootView(),decor)) throw Error("WINDOW_NOT_READY");
        var g=winGlobal(),params=g.params.get(idx);
        if (!params || !vhSame(g.views.get(idx),decor)) throw Error("WINDOW_REPLACED");
        if (item.decor && (!vhSame(token,item.popupToken) || !item.popupOwner ||
            vhPopupOwner(decor,params)!==item.popupOwner)) throw Error("WINDOW_OWNER_CHANGED");
        record.window={decor:decor,token:token,owner:params.token,flags:Number(params.flags),
            gravity:Number(params.gravity),dimAmount:Number(params.dimAmount),alpha:Number(params.alpha),
            x:Number(params.x),y:Number(params.y),width:Number(params.width),height:Number(params.height),
            wasVisible:Number(params.alpha)>0 && vhOnScreen(view)};
    }
    item.restoreOutcome=null;item.restoreFailure=null;
    item.restoreRecord=record;return record;
}
function vhHideOriginal(item) {
    var original=item.restoreRecord.window;
    if(!original || (!item.decor && !hideHost)) return;
    var entry=vhWindowEntry(original), p=vhWindowCopy(entry.params);
    p.flags|=16; // NOT_TOUCHABLE
    if(item.decor) {
        p.flags=(p.flags|8)&~2; // NOT_FOCUSABLE; suppress DIM_BEHIND while offscreen
        p.dimAmount=0; p.x=-5000;
    } else p.alpha=0;
    applyWinParams(entry.view,p);
    var actual=vhWindowEntry(original).params;
    if ((actual.flags&16)===0 || (item.decor ? actual.x!==-5000 : actual.alpha!==0))
        throw Error("WINDOW_HIDE_UNCONFIRMED");
    if(item.decor) { item.winIdx=entry.index;item.wFlagsOff=true; }
    else item.hostWinIdx=entry.index;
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
var vhWindowBits = 2|8|16; // DIM_BEHIND, NOT_FOCUSABLE, NOT_TOUCHABLE
function vhRestoreWindowNow(record) {
    if(!record||!record.window)return;
    var original=record.window, entry=vhWindowEntry(original), params=vhWindowCopy(entry.params);
    params.flags=(params.flags & ~vhWindowBits) | (original.flags & vhWindowBits);
    params.dimAmount=original.dimAmount;params.gravity=original.gravity;
    params.alpha=original.alpha;params.x=original.x;params.y=original.y;
    params.width=original.width;params.height=original.height;
    applyWinParams(entry.view,params);
}
function vhCheckOriginalWindow(item, win) {
    var params=vhWindowEntry(win).params;
    if (!vhSame(item.v.getRootView(),win.decor)) return "original window replaced";
    if (((Number(params.flags)^win.flags)&vhWindowBits)!==0 ||
        Math.abs(Number(params.alpha)-win.alpha)>0.00001 ||
        Math.abs(Number(params.dimAmount)-win.dimAmount)>0.00001 ||
        Number(params.gravity)!==win.gravity ||
        Number(params.x)!==win.x || Number(params.y)!==win.y ||
        Number(params.width)!==win.width || Number(params.height)!==win.height)
        return "original window properties not restored";
    // Do not foreground the user's other apps to prove visibility. Check actual
    // visible content only if it was visible and its task is still on screen.
    if (win.wasVisible && win.decor.getWindowVisibility()===0 && !vhOnScreen(item.v))
        return "restored content not visible";
    return null;
}
function vhVerifyRestored(requireAll, expected) {
    var errors=[];
    var items=expected || reg;
    for(var i=0;i<items.length;i++) {
        var item=items[i],record=item.restoreRecord;
        if(item.restoreOutcome==="target_gone" || item.dead) {
            if(expected)errors.push(item.name+": target ended during restoration");
            continue;
        }
        if(item.hosted || item.hosting) {if(requireAll || expected)errors.push(item.name+": still hosted");continue;}
        if(!record) {
            if(expected && item.restoreOutcome!=="restored")errors.push(item.name+": missing restore record");
            continue;
        }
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
            try {
                var issue=vhCheckOriginalWindow(item,record.window);
                if(issue) {item.restoreFailure=issue;errors.push(item.name+": "+issue);continue;}
            } catch(error) {item.restoreFailure=String(error);errors.push(item.name+": "+error);continue;}
        }
        item.restoreRecord=null;item.restoreFailure=null;item.restoreOutcome="restored";
    }
    if(errors.length){vhLastUiError=errors.join("; ");return false;}
    return true;
}

function vhError(code, message, detail) {
    var e = new Error(message);
    e.viewhostCode = code;
    if (detail && detail.topmost) e.vhTopmost=detail.topmost;
    if (detail && detail.candidates) {
        e.vhCandidates = detail.candidates;
        e.vhCandidateCount = detail.candidateCount;
    }
    throw e;
}
function vhAttachment(item) {
    if (item.dead || item.restoreOutcome==="target_gone") return "GONE";
    if (item.restorePending || item.restoreFailure || (!item.hosted && item.restoreRecord)) return "RESTORE_PENDING";
    if (item.hosted) return "HOSTED";
    return item.restored || item.restoreOutcome==="restored" ? "RESTORED" : "AVAILABLE";
}
function vhInfo() {
    return { active: !closed, sessionId: VH_CONFIG.sessionId, ownerId: VH_CONFIG.ownerId, assetVersion: VH_CONFIG.assetVersion, engine: "rhino",
        lifecycle: vhLifecycle, generation: VH_CONFIG.generation, correlationVersion: 2,
        windowState: _winClosed ? "CLOSED" : (collapsed ? "COLLAPSED" : "EXPANDED"),
        cleanupRetryable: vhLifecycle==="CLEANUP_FAILED" && !closed,
        cleanupError: vhLifecycle==="CLEANUP_FAILED" ? vhLastUiError : null,
        engineId: VH_ENGINE, process: { pid: VH_PID, name: String(context.getPackageName()) + ":script" },
        backend: "native_geometry_rhino_control", acceptedRevision: vhAcceptedRevision,
        appliedRevision: vhAppliedRevision, failedRevision: vhFailedRevision,
        unknownRevision: vhUnknownRevision, lastDrain: vhLastDrain,
        targetGoneCount: reg.filter(function(item){return item.restoreOutcome==="target_gone";}).length,
        restoredTargetCount: reg.filter(function(item){return item.restoreOutcome==="restored";}).length,
        restorePending: reg.filter(function(item){return !!item.restoreRecord && (!item.hosted || !!item.restoreFailure);}).length +
            vhNodeItems.filter(function(item){return !!item.restorePending;}).length,
        applying: vhAcceptedRevision > Math.max(vhAppliedRevision, vhFailedRevision, vhUnknownRevision) };
}
// A View or its position in reg is not an Activity identity. Retain no View,
// Activity or listener after pruning. A popup has no recreation contract.
var vhTargetSequence = 0, vhRetiredTargets = [];
function vhActivityIdentity(item) {
    if (!item.a || item.decor) return null;
    try {
        var a = item.a;
        var ticket = item.background ? String(a.getIntent().getStringExtra("aijs_viewhost_ticket") || "") : "";
        // A local child has no system task or application token. Only its
        // per-launch ticket is stable. Never match two children by task -1.
        if (ticket && a.getParent && a.getParent())
            return {task:-1, token:null, ticket:ticket, background:true};
        var task = Number(a.getTaskId());
        if (!isFinite(task) || task < 0) return null;
        // Use the Activity's application token, never the hosted View's token
        // (the latter belongs to the overlay and is shared across targets).
        var token = a.getWindow().getAttributes().token;
        if (!token && !ticket) return null;
        return {task:task, token:token, ticket:ticket, background:!!item.background};
    } catch (unavailable) { return null; }
}
function vhSameActivityIdentity(left, right) {
    if (!left || !right || left.task !== right.task || left.background !== right.background ||
        left.ticket !== right.ticket) return false;
    // A launch-behind Activity may not have a decor token yet. Only its unique
    // MCP launch ticket plus task may stand in for an unavailable token.
    return left.token && right.token ? vhSame(left.token,right.token) : !!left.ticket;
}
function vhRetireTarget(item) {
    if (!item.vhTargetId) return;
    vhRetiredTargets.push({id:item.vhTargetId, identity:item.vhIdentity});
    if (vhRetiredTargets.length > 64) vhRetiredTargets.shift();
}
function vhRecreatedId(item) {
    if (!item.vhIdentity || !vhRetiredTargets.length) return null;
    var match = -1, i;
    for (i = 0; i < vhRetiredTargets.length; i++) {
        if (!vhSameActivityIdentity(vhRetiredTargets[i].identity,item.vhIdentity)) continue;
        if (match >= 0) return null;
        match = i;
    }
    if (match < 0) return null;
    for (i = 0; i < reg.length; i++) {
        var other = reg[i];
        if (other !== item && !other.dead &&
            vhSameActivityIdentity(other.vhIdentity || vhActivityIdentity(other),item.vhIdentity)) return null;
    }
    return vhRetiredTargets.splice(match,1)[0].id;
}
function vhOwnTargetId(item) {
    if (!item.vhTargetId) {
        item.vhIdentity = vhActivityIdentity(item);
        item.vhTargetId = vhRecreatedId(item) || VH_PID + ":" + (++vhTargetSequence) + ":" + VH_CONFIG.sessionId;
    }
    return item.vhTargetId;
}
/* Leave user prototype instances and windows untouched; do not heal global alpha/flags. */
orphanWinHeal = function () {};
registerAutoHide = function () {};
unregisterAutoHide = function () {};
// Registration by class or by table index alone can select a newly created
// Activity. Accept an independent popup only with a unique live script token.
// All local tabs share the same WMS token. The bridge also pins the actual
// PopupWindow decor to its anchor's Activity, including launch-behind pages.
function vhPagePopup(item, decor) {
    return !!item && item.hosted && !item.dead && item.a && !item.a.isDestroyed() &&
        !item.a.isFinishing() && item.v && item.v.isShown() &&
        typeof item.a.getHostedDialogRoot === "function" &&
        vhSame(item.a.getHostedDialogRoot(), decor) && !stackMode && vhViewportActive(item);
}
function vhPopupOwner(decor,params) {
    if (!params || !params.token) return null;
    var owner=null;
    try {
        if (win.root && typeof win.root.getWindowToken === "function" &&
                vhSame(params.token, win.root.getWindowToken())) {
            var current = currentItem();
            return vhPagePopup(current, decor) ? current : null;
        }
        for (var i=0;i<reg.length;i++) {
            var item=reg[i];
            if (item.dead || !item.a || item.a.isFinishing() || item.a.isDestroyed()) continue;
            var w=item.a.getWindow(),root=w.peekDecorView();
            if (!root) continue;
            if (vhSame(root,decor)) return null;
            if (item.background || !root.isAttachedToWindow()) continue;
            if (!vhSame(params.token,root.getWindowToken()) && !vhSame(params.token,w.getAttributes().token)) continue;
            if (owner) return null;
            owner=item;
        }
    } catch (unreadable) { return null; }
    return owner;
}
function vhScan() {
    sync();
    var globals = winGlobal();
    for (var wi = 0; wi < globals.views.size(); wi++) {
        var decor = globals.views.get(wi), lp = globals.params.get(wi);
        if (!decor || !lp || !decor.isAttachedToWindow()) continue;
        var type = Number(lp.type), cls = String(decor.getClass().getName());
        if (!(type === 2 || (type >= 1000 && type <= 1002))) continue;
        if (cls.indexOf("DecorView") < 0 && cls.indexOf("Popup") < 0) continue;
        if (decor.equals(win.root) || decor.equals(win.root.getRootView())) continue;
        var owner=vhPopupOwner(decor,lp);
        if (!owner || !decor.getWindowToken()) continue;
        var known = null;
        for (var ri = 0; ri < reg.length; ri++) if (!reg[ri].dead && reg[ri].decor && reg[ri].decor.equals(decor)) { known = reg[ri]; break; }
        if (known) {
            if (known.popupOwner === owner && vhSame(known.popupToken,decor.getWindowToken()))
                known.winIdx = wi;
            continue;
        }
        // PopupDecorView may have only one child (a plain TextView) or a
        // whole menu with several rows. Never descend to only its first row.
        var observed = owner.hosted && vhPagePopup(owner,decor);
        var content = observed ? {cv:null, v:decor} : contentOf(decor);
        if (!content || !content.v) continue;
        var item = { a: null, cv: content.cv, v: content.v, decor: decor, winIdx: wi,
            popupOwner:owner,popupToken:decor.getWindowToken(),pagePopup:observed,
            name: String(decor.getClass().getSimpleName()), ph: null, hosted: false, dead: false,
            autoTried: true, seq: ++_regSeq };
        reg.push(item); attachWinListener(item); dirty = true;
    }
    var found = [];
    for (var i = 0; i < reg.length; i++) {
        var it = reg[i]; if (it.dead || it.nodeTab) continue;
        if (it.pagePopup && (vhTargetGone(it) || !vhPagePopup(it.popupOwner,it.decor))) continue;
        // First enumeration can precede decor attachment. Learn the token when
        // available without changing an ID that was already returned to MCP.
        if (it.vhTargetId && it.a && (!it.vhIdentity || !it.vhIdentity.token))
            it.vhIdentity = vhActivityIdentity(it) || it.vhIdentity;
        found.push({ targetId: vhOwnTargetId(it), name: it.name, kind: it.decor ? "window" : "activity",
            ownerTargetId:it.pagePopup ? vhOwnTargetId(it.popupOwner) : undefined,
            attachment:vhAttachment(it), ownedBySession:!!it.ownedLaunch,
            restorePending:!!it.restoreRecord && (!it.hosted || !!it.restoreFailure), restoreError:it.restoreFailure||null,
            processId: VH_PID, hosted: !!it.hosted, selected: currentItem() === it, launchBehind: !!it.background, widthPx: it.vw || (it.v ? it.v.getWidth() : 0),
            heightPx: it.vh || (it.v ? it.v.getHeight() : 0) });
    }
    return found;
}
function vhTarget(params, requireHosted) {
    if (!params.targetId) vhError("TARGET_REQUIRED", "Use targets and supply its exact targetId");
    for (var i = 0; i < reg.length; i++) {
        var it = reg[i];
        if (vhOwnTargetId(it) !== String(params.targetId)) continue;
        if (vhTargetGone(it)) vhError("TARGET_GONE", "Target ended. Refresh targets before hosting again");
        if (it.pagePopup) {
            if (!vhPagePopup(it.popupOwner,it.decor)) vhError("TARGET_GONE","托管弹出菜单已关闭或切换");
            if (requireHosted) return it.popupOwner;
            vhError("TARGET_UNSUPPORTED","临时弹出菜单跟随原页面，请使用 ownerTargetId 管理页面");
        }
        if (requireHosted && !it.hosted) vhError("TARGET_NOT_HOSTED", "Host this target first");
        // Query and snapshot must not silently retarget the visible tab.
        return it;
    }
    for (var j = 0; j < vhRetiredTargets.length; j++) {
        if (vhRetiredTargets[j].id === String(params.targetId))
            vhError("TARGET_GONE", "Target ended. Refresh targets before hosting again");
    }
    vhError("TARGET_NOT_FOUND", "Target does not belong to this process/session");
}
// A launch ticket is generated by the MCP bridge. No file path reaches the Rhino
// server and there is no fallback to a name, a selected item or the newest window.
// Called only inside vhUi. A dialog is a temporary interaction surface of its
// owning script, never a tab or a replacement for the View in the registry.
function vhViewportActive(it) {
    return !!it && (!showTabs || currentItem() === it) && !collapsed && barMode !== "dot";
}
function vhRequireInteraction(it) {
    if (!vhViewportActive(it))
        vhError("TARGET_NOT_VISIBLE", "请先用 host 展开并选中目标标签页");
}
function vhQueryVisibility(result, active) {
    if (!active && result.scope === "visible") {
        result.nodes = [];
        result.total = 0;
        result.nextOffset = null;
        result.truncated = result.scanTruncated = false;
        return result;
    }
    if (!active) (result.nodes || []).forEach(function (node) {
        node.vis = false;
        node.visibleBounds = null;
    });
    return result;
}
function vhLocalAction(it, action, p) {
    var surface = vhInteractionItem(it, action === "query");
    if (action !== "query") vhRequireInteraction(it);
    var api = Packages.com.stardust.autojs.engine.node24.NodeHostedActions;
    var result = JSON.parse(String(api.performLocal(surface.v,action,JSON.stringify(p))));
    if (result.code) vhError(result.code,result.message,result);
    result.targetId = vhOwnTargetId(it);
    result.dialog = surface !== it;
    return action === "query" ? vhQueryVisibility(result,vhViewportActive(it)) : result;
}
function vhInteractionItem(it, allowHiddenSnapshot) {
    if (!it.a || typeof it.a.getHostedDialogRoot !== "function") return it;
    var root = it.a.getHostedDialogRoot();
    if (!root) return it;
    var w = root.getWidth(), h = root.getHeight();
    if (!root.isAttachedToWindow() || (!allowHiddenSnapshot && !root.isShown()) || w <= 0 || h <= 0)
        vhError("VIEW_NOT_READY", "Dialog is not ready for interaction");
    return {a:it.a, v:root, decor:root, vw:w, vh:h, hosted:true, name:it.name};
}
// Only the private launch route may acquire ownership. Ordinary host(targetId)
// must never claim another task, even when its file and title are identical.
function vhCaptureLaunch(ticket, targetId) {
    var launch = Packages.com.stardust.autojs.execution.ViewHostLaunch.capture(String(ticket));
    if (!launch) vhError("VIEWHOST_SCRIPT_ENDED","找不到唯一的托管脚本执行记录");
    vhPruneLaunches();
    if (!targetId || vhOwnedLaunches[targetId])
        vhError("TARGET_AMBIGUOUS","托管目标已绑定其他执行记录");
    vhOwnedLaunches[targetId] = launch;
    return launch;
}
function vhLaunchedTarget(activity) {
    if (!activity) vhError("VIEW_NOT_READY", "No matching UI content before the deadline");
    var match = null;
    for (var i = 0; i < reg.length; i++) {
        var item = reg[i];
        if (!item.background || !vhSame(item.a,activity) || vhTargetGone(item)) continue;
        if (match) vhError("TARGET_AMBIGUOUS", "Multiple records for the launched Activity");
        match = item;
    }
    if (!match || !match.v) vhError("TARGET_GONE", "Launched Activity no longer has content");
    return vhTarget({targetId:vhOwnTargetId(match)}, false);
}
function vhLayoutFlags() {
    var flags=[];
    if (_fitQueued) flags.push("_fitQueued");
    if (_fitFollowupQueued) flags.push("_fitFollowupQueued");
    if (_pendQueued) flags.push("_pendQueued");
    if (_dragActive) flags.push("_dragActive");
    if (typeof _zoomActive !== "undefined" && _zoomActive) flags.push("_zoomActive");
    return flags;
}
function vhDrain(deadline, input) {
    var start=Date.now(), launch=vhLaunchHost(vhInFlight) ? vhInFlight : null;
    var end=input ? deadline-60 : deadline; // leave room for the IPC receipt
    function marker(cap) {
        var remaining=end-Date.now();
        if (remaining <= 0 || !drainUiQueue(Math.min(launch ? 4500 : cap,remaining))) return false;
        return Date.now()<deadline && (!launch || vhRequestLive(launch));
    }
    function record(phase, ok) {
        vhLastDrain={revision:vhAcceptedRevision, action:vhInFlight ? vhInFlight.action : null,
            phase:phase, confirmed:ok, elapsedMs:Date.now()-start, pending:vhLayoutFlags()};
        return ok;
    }
    if (!marker(1500)) return record("marker",false);
    // scroll and setText have already run synchronously. Drag/fit may continue
    // independently. Mount and teardown still require fully settled geometry.
    var until=input ? Math.min(end,Date.now()+350) : end;
    while (Date.now()<until && vhLayoutFlags().length) sleep(Math.min(10,Math.max(1,until-Date.now())));
    if (input) return record(vhLayoutFlags().length ? "layoutPending" : "applied",true);
    if (Date.now()>=deadline) return record("layout",false);
    return record("settledMarker",marker(1000));
}
function vhMutationDone(data, deadline, returns) {
    var input=!returns && vhInFlight && (vhInFlight.action==="scroll" || vhInFlight.action==="setText");
    if (!vhDrain(deadline, input)) {
        // An unconfirmed marker proves neither success nor failure.
        vhUnknownRevision=vhAcceptedRevision;
        return { accepted:true, applied:false, unknownOutcome:true,
            result:returns ? {restorePending:true} : data };
    }
    if (vhLastUiError) vhError(returns ? "RESTORE_FAILED" : "UI_OPERATION_FAILED", vhLastUiError);
    if(returns) {
        if(!vhUi(function(){return vhVerifyRestored(false,returns);}))
            vhError("RESTORE_FAILED",vhLastUiError);
        data.restored=true;
    }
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
// Node activities own their views in :node24_N. Keep a private ticket here and expose
// only the session-scoped targetId. No Java View or filesystem launcher crosses Binder.
var vhNodeItems = [], vhNodeHidden = false, vhEndedHidden = false;
// The session can host another script. Do not leave an empty touchable toolbar
// behind when the last one has died, or let the delayed first reveal reshow it.
function vhHideEndedHost() {
    if (closed || shuttingDown || findHosted() || vhEndedHidden) return;
    _revealed = true;
    if (!vhNodeHidden) {
        win.setTouchable(false);
        win.root.setVisibility(4);
    }
    try { win.disableFocus(); } catch (ignored) {}
    vhEndedHidden = true;
}
function vhResumeLocalHost() {
    if (!vhEndedHidden && !vhNodeHidden) return;
    win.setTouchable(true);
    vhEndedHidden = false;
    vhNodeHidden = false;
    _revealed = false; // revealWhenLaidOut runs after the new content is measured
}
function vhNodeApi() { return Packages.com.stardust.autojs.engine.node24.NodeHostedCommands; }
// Real Node views stay in their pool process. Only the SurfaceView is placed
// alongside local tabs, so drag, collapse, resize and hit testing share a window.
var vhPendingSurface = null, vhRestoreRequested = false;
function vhSharedNode() {
    return typeof android !== "undefined" && android.os && android.os.Build &&
        Number(android.os.Build.VERSION.SDK_INT) >= 30;
}
function vhSharedTabs() {
    stackMode = false;
    showTabs = true;
}
function vhTabName(engine) {
    var label = engine === "nodejs" ? "Node.js" : (engine === "quickjs" ? "QuickJS" : "Rhino");
    for (var n = 1; ; n++) {
        var name = label + (n === 1 ? "" : " " + n);
        if (!reg.some(function (other) { return !other.dead && other.name === name; })) return name;
    }
}
// The EditText belongs to the slot process. Only its active tab may acquire
// the overlay's focus. Ignore late releases from a previously selected slot.
var vhNodeEditor = null;
function vhReleaseEditor(tab) {
    if (!vhNodeEditor || (tab && vhNodeEditor !== tab)) return;
    vhNodeEditor = null;
    if (focusMode === "auto" && (typeof vhLocalInputOwner === "undefined" || !vhLocalInputOwner))
        setWinFocus(false);
}
function vhWatchNodeEditor(tab) {
    tab.surface.setEditorListener(new android.view.View.OnFocusChangeListener({
        onFocusChange:function (v, active) {
            if (!active) { vhReleaseEditor(tab); return; }
            if (tab.dead || !tab.hosted || tab !== currentItem() || closed || shuttingDown ||
                    collapsed || barMode === "dot" || !tab.v.isShown() || focusMode === "never") return;
            vhNodeEditor = tab;
            setWinFocus(true);
        }
    }));
}
function vhForgetSurface(node) {
    var tab = node.tab;
    if (!tab) return;
    vhReleaseEditor(tab);
    var current = currentItem();
    tab.hosted = false; tab.dead = true;
    node.tab = null;
    var index = reg.indexOf(tab);
    if (index >= 0) reg.splice(index, 1);
    cur = reg.indexOf(current);
    tab.surface.dispose();
    dirty = true;
    if (!closed && !shuttingDown) {
        relayoutPanel();
        if (!findHosted() && node.ended) vhHideEndedHost();
    }
}
function vhEmbedNode(node, params, deadline) {
    if (node.tab && node.hosted) {
        vhUi(function () {
            expandHostedPanel(); showOnly(node.tab); dirty = true;
        });
        return { targetId:node.id, hosted:true, backend:"node24_shared_surface", processId:node.pid };
    }
    var surface = vhUi(function () {
        vhSharedTabs();
        var bridge = Packages.com.stardust.autojs.engine.node24.NodeHostedSurface;
        var created = bridge.open(win.hostArea, node.ticket);
        vhPendingSurface = created.wrapper();
        return created;
    });
    var committed = false;
    try {
        var result = vhNodeInvoke(node,"host",params,deadline);
        if (!result.hosted || !surface.awaitAttached(Math.max(0, deadline-Date.now()-60)))
            vhError("VIEW_NOT_READY","Node 托管画面未能嵌入当前面板");
        vhUi(function () {
            if (!vhNodeApi().alive(node.ticket)) vhError("TARGET_GONE","Node 脚本已停止");
            var tab = { nodeTab:true, surface:surface, v:surface.content(), wrap:surface.wrapper(),
                vhTargetId:node.id, hosted:true, dead:false, background:true, autoTried:true,
                vw:Number(surface.naturalWidth()), vh:Number(surface.naturalHeight()),
                name:vhTabName("nodejs"), seq:++_regSeq };
            node.tab = tab;
            reg.push(tab);
            cur = reg.length-1; dirty = true;
            vhPendingSurface = null;
            vhResumeLocalHost();
            expandHostedPanel();
            applyFit(tab);
            vhWatchNodeEditor(tab);
        });
        committed = true;
        return result;
    } finally {
        if (!committed) {
            // Never leave an empty tab on a failed bind. A timed out launch is
            // also stopped by the MCP launcher using its own execution ID.
            if (node.hosted) try { vhNodeInvoke(node,"restore",{},deadline); } catch (ignored) {}
            postToWin(function () {
                if (vhSame(vhPendingSurface,surface.wrapper())) vhPendingSurface = null;
                if (node.tab && node.tab.surface === surface) vhForgetSurface(node);
                else surface.dispose();
            });
        }
    }
}
function vhRefreshSurfaces() {
    for (var i=vhNodeItems.length-1;i>=0;i--) {
        var node=vhNodeItems[i], tab=node.tab;
        if (!vhNodeApi().alive(node.ticket)) {
            node.ended = true;
            if (tab) vhUi(function () { vhForgetSurface(node); });
            vhNodeItems.splice(i,1);
        } else if (tab) {
            // A recreated Activity can publish another surface to the same tab.
            var w=Number(tab.surface.naturalWidth()), h=Number(tab.surface.naturalHeight());
            if (w>0 && h>0 && (w!==tab.vw || h!==tab.vh)) vhUi(function () {
                tab.vw=w; tab.vh=h;
                if (currentItem()===tab) fitHosted(tab);
            });
        }
    }
}
function vhNodeReconcile() {
    if (vhSharedNode()) return vhRefreshSurfaces();
    if (!vhNodeItems.length && !vhNodeHidden) return;
    var active=false, ended=false;
    for (var i=vhNodeItems.length-1; i>=0; i--) {
        var it=vhNodeItems[i];
        if (!vhNodeApi().alive(it.ticket)) { ended=ended || !!it.hosted; vhNodeItems.splice(i,1); continue; }
        if (it.hosted) active=true;
    }
    if (ended && !active && !findHosted() && !closed && !shuttingDown) {
        vhUi(vhHideEndedHost);
        vhNodeHidden=false;
        return;
    }
    for (var j=0; active && j<reg.length; j++)
        if (!reg[j].dead && reg[j].hosted) active=false;
    if (vhNodeHidden===active || closed || shuttingDown) return;
    vhUi(function () {
        _revealed=true;
        win.setTouchable(!active);
        win.root.setVisibility(active ? 4 : 0);
        if (!active) vhEndedHidden=false;
    });
    vhNodeHidden=active;
}
function vhNodeInvoke(item,action,p,deadline) {
    var ms=Math.min(30000,deadline-Date.now()-40);
    if(ms<1) vhError("REQUEST_EXPIRED","Node command expired");
    var reply=JSON.parse(String(vhNodeApi().call(item.ticket,
        JSON.stringify({action:action,params:p}),ms)));
    if(!reply.ok) {
        var reason=reply.error||{},err=new Error(reason.message||"Node ViewHost failed");
        err.viewhostCode=reason.code||"NODE_HOST_FAILED";
        if (reason.topmost) err.vhTopmost=reason.topmost;
        if (reason.candidates) {
            err.vhCandidates=reason.candidates;
            err.vhCandidateCount=reason.candidateCount;
        }
        err.unknownOutcome=!!reply.unknownOutcome;
        if ((action==="restore" || action==="host") && (err.unknownOutcome || err.viewhostCode==="RESTORE_FAILED")) {
            item.restorePending=true; item.restoreError=String(err.message); item.restored=false;
            if (action==="restore" && !err.unknownOutcome) vhFailedRevision=vhAcceptedRevision;
        }
        throw err;
    }
    var data=reply.data||{};
    data.targetId=item.id; data.backend=vhSharedNode() ? "node24_shared_surface" : "node24_local_overlay";
    var confirmed=data.hosted===false && !data.restorePending &&
        (data.restored===true || (action==="restore" && data.restored===undefined));
    if (action==="restore" && !confirmed) {
        item.restorePending=true;
        item.restoreError=String(data.restoreError||"Node restore not confirmed");
        vhError("RESTORE_FAILED",item.restoreError);
    }
    if (typeof data.mounted==="boolean") item.mounted=data.mounted;
    if (typeof data.ready==="boolean") item.ready=data.ready;
    if (confirmed) {
        item.restored=true;item.restorePending=false;item.restoreError=null;
        item.hosted=false;item.mounted=false;
        // The slot may have completed a previous request after its IPC deadline.
        if (item.tab) vhUi(function () {vhForgetSurface(item);});
    } else if (typeof data.hosted==="boolean" && !(action==="state" && item.tab && !data.hosted)) {
        item.hosted=data.hosted;
        if (typeof data.restored==="boolean" || data.hosted) item.restored=!!data.restored;
        if (data.restorePending || data.restoreError) {
            item.restorePending=true;item.restoreError=data.restoreError || null;
        } else if (action==="host" && data.hosted) {
            item.restorePending=false;item.restoreError=null;
        }
    }
    if (data.processId) item.pid=data.processId;
    if (data.widthPx) item.w=data.widthPx;
    if (data.heightPx) item.h=data.heightPx;
    return data;
}
function vhNodeTargets(out,deadline) {
    for (var i=0;i<vhNodeItems.length;i++) {
        var it=vhNodeItems[i],stale=false;
        try { vhNodeInvoke(it,"state",{},Math.min(deadline,Date.now()+450)); }
        catch(e) { stale=true; }
        var tab = it.tab;
        out.push({targetId:it.id,processId:it.pid,name:tab ? tab.name : "Node.js",kind:"activity",
            attachment:vhAttachment(it),ownedBySession:!!it.ownedLaunch,
            launchBehind:true,hosted:it.hosted,selected:tab ? currentItem()===tab : !!it.hosted,
            stale:stale,ready:it.ready,mounted:it.mounted,restored:!!it.restored,
            restorePending:!!it.restorePending,restoreError:it.restoreError||null,
            widthPx:tab ? tab.vw : it.w,heightPx:tab ? tab.vh : it.h,
            backend:vhSharedNode() ? "node24_shared_surface" : "node24_local_overlay"});
    }
    vhNodeReconcile();
    return out;
}
function vhNodeRestoreAll(deadline) {
    for (var i=0;i<vhNodeItems.length;i++) {
        var it=vhNodeItems[i];
        if ((it.hosted || it.restorePending || it.tab) && vhNodeApi().alive(it.ticket))
            vhNodeInvoke(it,"restore",{},deadline);
    }
    vhNodeReconcile();
}
// Whole snapshots are observational. Never select a tab, expand the bar or
// return the pixels of a different page when the requested tab isn't visible.
function vhRequireWholeTarget(it) {
    if (!it || it !== currentItem() || !it.hosted || vhTargetGone(it) ||
        !localWindowState().contentVisible || !it.v.isShown() || !it.v.isAttachedToWindow())
        vhError("TARGET_NOT_VISIBLE", "整窗截图需要目标位于当前展开的标签页");
    if (win.root.getWidth() * win.root.getHeight() > 8000000)
        vhError("SNAP_TOO_LARGE", "Whole snapshot exceeds 8 million pixels");
}
function vhDrawSnapshot(it, p, dialog) {
    var result = {};
    if (!p.whole && it.vw * it.vh > 8000000)
        vhError("SNAP_TOO_LARGE", "View snapshot exceeds 8 million pixels");
    cmdSnap({path:p.path,whole:p.whole === true,full:false},result,it);
    if (result.err) vhError("SNAP_FAILED", result.err);
    result.data.dialog = !!dialog;
    return result.data;
}
// Only the controller thread may sample pixels, encode PNG or touch the filesystem.
function vhSaveSnapshot(data, p, deadline, legacy) {
    var bmp = data.frame, request = vhInFlight;
    delete data.frame;
    if (!bmp) vhError("SNAP_FAILED","没有可编码的托管图像");
    try {
        var path = p.path ? String(p.path) : snapOutDir() + (legacy ? "hosted" : VH_CONFIG.sessionId) + ".png";
        if (path.charAt(0) !== "/") path = snapOutDir() + path.replace(/^\.\//, "");
        var px = [], w = data.w, h = data.h;
        var pts = [[4,4], [Math.round(w/2),Math.round(h/2)], [w-5,h-5]];
        for (var i=0;i<pts.length;i++) {
            try { px.push("#" + java.lang.Integer.toHexString(bmp.getPixel(pts[i][0], pts[i][1]))); } catch (ignored) {}
        }
        var current = function () {
            return Date.now() < deadline && (!request || vhRequestLive(request));
        };
        data.bytes = Number(Packages.com.stardust.autojs.engine.node24.ViewHostPng.write(
            bmp,path,!!legacy || !p.path,current));
        data.path = path;
        data.px = px.join(" ");
        return data;
    } catch (failure) {
        vhError(Date.now() >= deadline ? "REQUEST_EXPIRED" : "SNAP_FAILED", String(failure));
    } finally { bmp.recycle(); }
}
// A Node slot cannot see the controller's session lease. Let it write only a
// random sibling, then publish the final name from the still-live controller.
function vhNodePageSnapshot(target,p,deadline) {
    var dest = new java.io.File(String(p.path));
    var stage = new java.io.File(dest.getParentFile(), ".vh-node-" + java.util.UUID.randomUUID() + ".png");
    var path = String(stage.getAbsolutePath()), request = vhInFlight;
    try {
        var page = vhNodeInvoke(target,"snap",{path:path,whole:false},deadline);
        if (page.path !== path || !stage.isFile() || Number(stage.length()) !== page.bytes || !page.bytes)
            vhError("SNAP_FAILED","Node 托管页截图不完整");
        if (Date.now() >= deadline || !vhNodeApi().alive(target.ticket) || (request && !vhRequestLive(request)))
            vhError("REQUEST_EXPIRED","Node 托管截图已过期");
        if (dest.exists() || !stage.renameTo(dest)) vhError("SNAP_FAILED","截图无法发布或目标已存在");
        page.path = String(p.path);
        return page;
    } finally { stage["delete"](); }
}
function vhWholeNodeSnapshot(target,p,deadline) {
    var tab = vhUi(function () {
        vhRequireWholeTarget(target.tab);
        return target.tab;
    });
    // A SurfaceView is a separate compositor layer. Obtain the actual page from
    // its owner outside vhUi, then draw it once through the real tab transform.
    var path = snapOutDir() + "plane-" + java.util.UUID.randomUUID() + ".png", bitmap = null;
    try {
        var plane = vhNodeInvoke(target,"snap",{path:path,whole:true},deadline);
        if (!plane.whole || plane.path !== path || plane.w !== tab.vw || plane.h !== tab.vh)
            vhError("SNAP_FAILED","Node 托管页尺寸已变化，请重试");
        bitmap = android.graphics.BitmapFactory.decodeFile(path);
        if (!bitmap) vhError("SNAP_FAILED","Node 托管页读取失败");
        var drawn = vhUi(function () {
            if (target.tab !== tab || !vhNodeApi().alive(target.ticket))
                vhError("TARGET_GONE","Node 托管页已退出");
            vhRequireWholeTarget(tab);
            var bridge = Packages.com.stardust.autojs.engine.node24.NodeHostedSurface;
            bridge.setSnapshot(tab.v,bitmap);
            try {
                var data = vhDrawSnapshot(tab,p,plane.dialog);
                data.targetId = target.id;
                data.backend = plane.backend;
                return data;
            } finally { bridge.setSnapshot(tab.v,null); }
        });
        return vhSaveSnapshot(drawn,p,deadline);
    } finally {
        if (bitmap) bitmap.recycle();
        new java.io.File(path)["delete"]();
    }
}
function vhNodeRoute(action,p,deadline) {
    var launching=action==="host" && p.launchEngine==="nodejs" && !!p.launchTicket;
    var target=null,active=0;
    for(var i=0;i<vhNodeItems.length;i++) {
        var it=vhNodeItems[i];
        if (it.hosted) active++;
        if (it.id===p.targetId || (!p.targetId && (action==="resize"||action==="fit") && it.hosted))
            target=it;
    }
    var shared=vhSharedNode();
    if (launching) {
        if (!shared && active) {
            // The user may have pressed Restore directly on the Node window since the last request.
            vhNodeTargets([],deadline);
            active=vhNodeItems.filter(function (entry) { return entry.hosted; }).length;
            if (active) vhError("NODE_HOST_BUSY","Restore the current Node view before launching another one");
        }
        target={ticket:String(p.launchTicket),id:"node:"+(++vhTargetSequence)+":"+VH_CONFIG.sessionId,hosted:false};
    }
    if (!shared && target && !p.targetId && !launching && (action==="fit" || action==="resize")) {
        for (var j=0;j<reg.length;j++) if (!reg[j].dead && reg[j].hosted)
            vhError("TARGET_REQUIRED","Specify targetId when both Node and local views are hosted");
    }
    if (!target) {
        if (String(p.targetId||"").indexOf("node:")===0) vhError("TARGET_GONE","Node target unavailable");
        return null;
    }
    if (target.restorePending && action!=="restore")
        vhError("RESTORE_PENDING","Check state and retry Node restore before using this target");
    if (shared && (action==="resize" || action==="fit")) return null;
    if (!shared && action==="host" && findHosted()) vhError("VIEWHOST_LEGACY_SINGLE","Android 8–10 请先还原当前本地界面");
    if (!shared && action==="host" && !target.hosted && active) vhError("NODE_HOST_BUSY","Restore the current Node view first");
    if (!target.hosted && action!=="host" && action!=="restore")
        vhError("TARGET_NOT_HOSTED","Host this Node target first");
    if (launching) target.ownedLaunch=vhCaptureLaunch(p.launchTicket, target.id);
    if (shared && (action==="tap" || action==="setText" || action==="scroll"))
        vhUi(function () { vhRequireInteraction(target.tab); });
    if (shared && action==="host") vhLastUiError = null;
    if (action!=="query" && action!=="tap") vhAcceptedRevision++;
    var result = shared && action==="host" ? vhEmbedNode(target,launching?{}:p,deadline)
        : shared && action==="snap" && p.whole === true ? vhWholeNodeSnapshot(target,p,deadline)
        : action==="snap" && !p.whole && p.path ? vhNodePageSnapshot(target,p,deadline)
        : vhNodeInvoke(target,action,launching?{}:p,deadline);
    if (action==="tap") return vhTapReceipt(result);
    if (action==="host" && result.hosted!==true) vhError("HOST_FAILED","Node overlay not attached");
    if (launching) vhNodeItems.push(target);
    vhNodeReconcile();
    if (action==="query") return vhQueryVisibility(result, !shared || vhUi(function () {
        return vhViewportActive(target.tab);
    }));
    // applyBar and showOnly post to the local queue. Ending this request first
    // invalidates both callbacks and leaves a "full" tab in an 80px dot.
    if (shared && action==="host") return vhMutationDone(result, deadline);
    vhAppliedRevision=vhAcceptedRevision;
    return {accepted:true,applied:true,unknownOutcome:false,result:result};
}
function vhCommand(request) {
    var action = request.action, p = request.params || {}, data = {}, item, returns;
    if (String(request.sessionId) !== VH_CONFIG.sessionId) vhError("SESSION_MISMATCH", "Session is not this service's session");
    if (request.generation!==undefined && request.generation!==VH_CONFIG.generation) vhError("GENERATION_MISMATCH","Stale ViewHost session generation");
    if (request.ownerOnly && (!request.ownerId || request.ownerId !== VH_CONFIG.ownerId)) vhError("OWNER_MISMATCH","Automatic cleanup owner does not own this service");
    if (Date.now() >= request.deadline) vhError("REQUEST_EXPIRED", "Request expired before execution");
    if (action === "close" && p.targetId !== undefined)
        vhError("INVALID_ARGUMENT", "close 关闭整场会话。仅关闭一个标签请用 closeTarget");
    if (action === "closeTarget") return vhCloseTarget(p, request.deadline);
    if (vhClosing && action !== "state" && action !== "close") vhError("SERVICE_CLOSING", "Only state/close are accepted during cleanup");
    // A close retry must not reconcile a detached tab or enter an already stopped UI engine.
    if (action === "close") return vhClose(Math.max(1, Math.min(2000, request.deadline - Date.now())));
    if (vhClosing) return vhCloseReceipt();
    vhNodeReconcile();
    if (action === "state") {
        data = vhUi(function () { return stateData(); });
        data.targets = vhNodeTargets(vhUi(vhScan),request.deadline); return data;
    }
    if (action === "targets") return { targets: vhNodeTargets(vhUi(vhScan),request.deadline) };
    if (action==="restore" && !p.targetId) {
        vhNodeRestoreAll(request.deadline);
    } else if (action!=="close") {
        var nodeAnswer=vhNodeRoute(action,p,request.deadline);
        if (nodeAnswer) return nodeAnswer;
    }
    if (action === "query") return vhUi(function () {
        return vhLocalAction(vhTarget(p, true), action, p);
    });
    if (action === "tap") return vhAsyncTap(request, p);
    if (["host", "resize", "fit", "setText", "scroll", "snap", "restore"].indexOf(action) < 0)
        vhError("UNSUPPORTED_ACTION", "Unsupported viewhost action: " + action);
    vhLastUiError = null; vhAcceptedRevision++;
    if (action === "host") {
        if (!vhSharedNode() && vhNodeItems.some(function (it) { return it.hosted; }))
            vhError("VIEWHOST_LEGACY_SINGLE","Android 8–10 请先还原当前 Node 界面");
        var launched = p.launchTicket
            ? Packages.com.stardust.autojs.execution.ViewHostScriptExecuteActivity.awaitContent(
                    String(p.launchTicket), request.deadline - Date.now() - 200)
            : null;
        item = vhUi(function () {
            if (Date.now() >= request.deadline) vhError("REQUEST_EXPIRED", "Host request expired");
            vhScan();
            var candidate = p.launchTicket ? vhLaunchedTarget(launched) : vhTarget(p, false);
            if (p.launchTicket) { vhSharedTabs(); candidate.name=vhTabName(p.launchEngine); }
            var check = hostPrecheck(candidate);
            if (!check.ok) vhError("TARGET_UNSUPPORTED", check.advice);
            if (candidate.restoreRecord && (!candidate.hosted || candidate.restoreFailure))
                vhError("RESTORE_PENDING","Retry restore before hosting this target");
            return candidate;
        });
        if (p.launchTicket) item.ownedLaunch=vhCaptureLaunch(p.launchTicket, item.vhTargetId);
        vhUi(function () {
            item.hostFailure = null;
            if (item.hosted) { expandHostedPanel(); showOnly(item); dirty = true; }
            else doHost(item, true);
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
        if (p.targetId) {
            item=vhUi(function () {return vhTarget(p,false);});
            if (!item.hosted && !item.restoreRecord) vhError("TARGET_NOT_HOSTED","Nothing to restore for this target");
            returns=[item];
            doUnhost(item);
        } else returns=restoreAll();
    } else if (action === "resize") {
        var width = vhStrictNumber(p, "widthPx", 1, 16384), height = vhStrictNumber(p, "heightPx", 0, 16384, 0);
        var result = {};
        vhUi(function () {
            var target = p.targetId ? vhTarget(p, true) : null;
            if (target && currentItem() !== target) showOnly(target);
            cmdResize({ w: width / scale, h: height / scale, guardTarget: target, openPanel: true }, result);
        });
        if (result.err) vhError("INVALID_ARGUMENT", result.err); data = result.data;
    } else if (action === "fit") {
        if (p.mode !== "scale" && p.mode !== "stretch") vhError("INVALID_ARGUMENT", "mode must be scale or stretch");
        var fitResult = {}; vhUi(function () {
            var target = p.targetId ? vhTarget(p, true) : null;
            if (target && currentItem() !== target) showOnly(target);
            if (currentItem()) expandHostedPanel();
            cmdFit({mode:p.mode,uni:p.uni}, fitResult);
        });
        if (fitResult.err) vhError("INVALID_ARGUMENT", fitResult.err); data = fitResult.data;
    } else if (action === "scroll") {
        data = vhUi(function () { return vhLocalAction(vhTarget(p, true), action, p); });
    } else if (action === "setText") {
        data = vhUi(function () {
            var it = vhTarget(p, true);
            var index = vhStrictNumber(p, "index", 0, 4095, 0);
            if (Math.floor(index) !== index) vhError("INVALID_ARGUMENT", "index must be an integer");
            if (typeof p.value !== "string" || p.value.length > 65536) vhError("INVALID_ARGUMENT", "value must be a string of at most 65536 characters");
            return vhLocalAction(it, action, {index:index,value:p.value,autofill:p.autofill});
        });
    } else if (action === "snap") {
        data = vhUi(function () {
            var it = vhTarget(p, true);
            if (p.whole === true) vhRequireWholeTarget(it);
            var surface = vhInteractionItem(it, !p.whole);
            return vhDrawSnapshot(surface,p,surface !== it);
        });
        data = vhSaveSnapshot(data,p,request.deadline);
        // The draw already ran synchronously. No UI mutation remains to drain
        // after publication; a late marker would misreport a completed write.
        vhAppliedRevision=vhAcceptedRevision;
        return {accepted:true,applied:true,unknownOutcome:false,result:data};
    }
    return vhMutationDone(data, request.deadline, returns);
}
// UI exit and MCP close share one cleanup path. Stop requests and engine
// termination are independent of successful window restoration.
function vhCloseReceipt() {
    return { closed: closed, restored: vhClosedAfterRestore, lifecycle: vhLifecycle,
        stopRequestedCount: vhStopRequests, pendingStopCount: vhClosingLaunches ? vhClosingLaunches.length : 0,
        stopConfirmedCount: vhConfirmedStops(), accepted: true, applied: closed, unknownOutcome: !closed };
}
function vhClose(ms) {
    vhClosing = true; shuttingDown = true; vhLifecycle = "CLOSING";
    if (VH_CONFIG.namespace) vhPublishReady();
    vhLastUiError = null;
    try { closed = teardownAndWait(ms); }
    catch (failure) { closed = false; vhLastUiError = String(failure); }
    if (!closed && !vhLastUiError) vhLastUiError = "Restoration could not be confirmed";
    vhLifecycle = closed ? "CLOSED" : "CLEANUP_FAILED";
    return vhCloseReceipt();
}
function vhPublishReady() {
    var current = String(java.lang.System.getProperty(VH_INDEX) || "");
    var info; try { info = JSON.parse(current); } catch (e) { vhError("SESSION_LOST", "Session reservation disappeared"); }
    if (!vhOwnsIndex(info)) vhError("SESSION_LOST", "Session reservation changed");
    if (vhLifecycle==="STARTING") vhLifecycle="READY";
    var next = vhInfo(); next.status = "ready"; next.startedAt = info.startedAt; next.namespace = VH_CONFIG.namespace;
    next.generation = VH_CONFIG.generation;
    if (!java.lang.System.getProperties().replace(VH_INDEX, current, JSON.stringify(next))) vhError("SESSION_LOST", "Session reservation changed");
    java.lang.System.setProperty(VH_CONFIG.namespace + "heartbeat", String(Date.now()));
}
function vhForget() {
    var current = String(java.lang.System.getProperty(VH_INDEX) || "");
    var existing; try { existing=JSON.parse(current||"null"); } catch(e) { return; }
    if (!vhOwnsIndex(existing)) return;
    var pending = (typeof vhClosingLaunches !== "undefined" && vhClosingLaunches && vhClosingLaunches.length) ||
        reg.some(function(item){return !!item.restoreRecord || !!item.hosted;}) ||
        vhNodeItems.some(function(item){return !!item.hosted || !!item.restorePending;});
    if (!_tornDown && pending) {
        var failure={closed:false,restored:typeof vhClosedAfterRestore!=="undefined" && vhClosedAfterRestore,
            lifecycle:"CLEANUP_FAILED",generation:VH_CONFIG.generation,at:Date.now(),engineId:VH_ENGINE,
            cleanupRetryable:false,unknownOutcome:true,error:vhLastUiError||"Restoration could not be confirmed",
            stopRequestedCount:typeof vhStopRequests!=="undefined" ? vhStopRequests : undefined,
            stopConfirmedCount:typeof vhConfirmedStops==="function" ? vhConfirmedStops() : undefined,
            pendingStopCount:typeof vhClosingLaunches!=="undefined" && vhClosingLaunches ? vhClosingLaunches.length : undefined};
        java.lang.System.setProperty(VH_CONFIG.namespace+"terminal",JSON.stringify(failure));
        var retained;
        try { retained=JSON.parse(current); if(vhOwnsIndex(retained)) {
            retained.active=false;retained.status="cleanup_failed";retained.unknownOutcome=true;
            retained.lifecycle="CLEANUP_FAILED";retained.cleanupRetryable=false;
            retained.restored=failure.restored;retained.restoreError=failure.error;
            retained.stopRequestedCount=failure.stopRequestedCount;retained.stopConfirmedCount=failure.stopConfirmedCount;
            retained.pendingStopCount=failure.pendingStopCount;
            java.lang.System.getProperties().replace(VH_INDEX,current,JSON.stringify(retained));
        }} catch(retainError){}
        return;
    }
    java.lang.System.setProperty(VH_CONFIG.namespace + "terminal", JSON.stringify({closed:closed,restored:_tornDown,
        lifecycle:"CLOSED",generation:VH_CONFIG.generation,stopRequestedCount:vhStopRequests,
        stopConfirmedCount:vhConfirmedStops(),at:Date.now(),engineId:VH_ENGINE}));
    java.lang.System.getProperties().remove(VH_INDEX,current);
    var all = java.lang.System.getProperties().stringPropertyNames().toArray();
    for (var i=0;i<all.length;i++) {
        var key=String(all[i]);
        if (key.indexOf(VH_CONFIG.namespace)===0 && key!==VH_CONFIG.namespace+"terminal" && key.indexOf(RES_PREFIX)!==0) java.lang.System.clearProperty(key);
    }
}
