/* runtime.js —— 退出收尾、内存通道收发、哨兵唤醒、主循环
 * 退出顺序（不可调换）：标记 _exiting 放行 postToWin → restoreAll → 抽干 UI 队列 → 拉回被退回后台的宿主
 *   → 验证并关窗 → 定向停止 → 回执后退出。先关 UI 再停止脚本，避免进入已中断的 Rhino 上下文。 */
var closed = false, _tornDown = false;
var vhClosingLaunches = null, vhStopRequests = 0, vhClosedAfterRestore = false;
var vhRequestedLaunches = [];
// Ownership is independent of the overlay. ViewHostLaunch keeps only a weak
// reference to the original execution and rechecks its private ticket at stop.
var vhOwnedLaunches = Object.create(null);
function vhLaunchReleased(launch) {
    try { return !!launch.isReleased(); }
    catch (unknown) { return false; } // Keep the handle for a checked stop/retry.
}
function vhPruneLaunches() {
    for (var id in vhOwnedLaunches)
        if (vhLaunchReleased(vhOwnedLaunches[id])) delete vhOwnedLaunches[id];
}
function vhConfirmedStops() {
    var count = 0;
    for (var i=0;i<vhRequestedLaunches.length;i++)
        if (vhLaunchReleased(vhRequestedLaunches[i])) count++;
    return count;
}

/* 抽干 UI 队列：往同一个 handler 再排一个「标记」，它跑到了就说明之前的还原指令都跑完了。
 * 少了这步，win.close() 一关，队里没跑的活儿就永远不跑了（宿主停在占位牌上）。 */
function drainUiQueue(ms_) {
    var onUi = false;
    try { onUi = (android.os.Looper.myLooper() === android.os.Looper.getMainLooper()); } catch (e0) { }
    if (onUi) { logVerbose("（在 UI 线程上收尾：不能等自己，直接关）"); return false; }
    var to_ = false;
    if (_winClosed) return false;                       // 窗口已关：没有队列可抽
    try { win.bar.post(function () { to_ = true; }); } catch (e) { logAlways("抽干队列失败: " + e); return false; }
    var limit_ = ms_ || 1200;
    var until = Date.now() + limit_;
    while (!to_) {
        var left = until - Date.now();
        if (left <= 0) break;
        sleep(Math.min(10, left));
    }
    if (!to_) logAlways("⚠ 等待界面队列超时 " + limit_ + "ms");
    return to_;
}

/* 托管时若因为「宿主窗口不透明」把它 moveTaskToBack 退了后台，退出时得拉回来；
 * 只拉本服务退过的（item.backedOff），用户自行切走的不处理。 */
function restoreBackedOffHosts(force_) {
    /* wakeHost=false（默认）= 禁止后台唤起宿主：这条路上一个 Activity 都不许拉起来。
       强制=true 只在 {"op":"wake"} 手动叫一次时用（用户明说要回看）。 */
    var n = 0, remain_ = 0;
    if (!wakeHost && !force_) {
        for (var i0 = 0; i0 < reg.length; i0++) if (reg[i0].backedOff && !reg[i0].dead && reg[i0].a) remain_++;
        if (remain_) logAlways("禁止后台唤起宿主 → " + remain_ + " 个宿主留在后台（界面内容在浮窗里，要看请手动切回）");
        return 0;
    }
    for (var i = 0; i < reg.length; i++) {
        var it = reg[i];
        if (!it.backedOff || it.dead || !it.a) continue;
        it.backedOff = false;
        try {
            var am = context.getSystemService(android.content.Context.ACTIVITY_SERVICE);
            am.moveTaskToFront(it.a.getTaskId(), 0);      // binder 调用，脚本线程也能打
            n++;
        } catch (e1) {
            try {
                var ii = new android.content.Intent(context, it.a.getClass());
                ii.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                context.startActivity(ii);
                n++;
            } catch (e2) { logAlways("拉回宿主失败（" + it.name + "）: " + e1 + " / " + e2); }
        }
    }
    if (n) logAlways("宿主拉回前台 ×" + n);
    return n;
}

/* 还原一切并等它真落地（幂等：只跑一次） */
function teardownAndWait(ms_) {
    if (_tornDown) return true;
    // Restore may already have dropped an entire tab. Snapshot session-owned
    // handles, never infer ownership from the visible tabs or script names.
    if (vhClosingLaunches === null) {
        vhClosingLaunches = vhRetryStops.slice();
        for (var id in vhOwnedLaunches) {
            var launch = vhOwnedLaunches[id];
            if (vhClosingLaunches.indexOf(launch) < 0) vhClosingLaunches.push(launch);
        }
    }
    // Calling back into the UI thread after forceStop can enter a stopped
    // Rhino context and interrupt the controller before it posts the reply.
    if (!vhClosedAfterRestore && !vhRestoreAndCloseWindow(ms_)) return false;
    vhLastUiError = null;
    for (var i = vhClosingLaunches.length - 1; i >= 0; --i) {
        try {
            var pending = vhClosingLaunches[i];
            if (!vhLaunchReleased(pending)) {
                if (pending.requestStop()) {
                    vhStopRequests++;
                    vhRequestedLaunches.push(pending);
                } else if (!pending.isReleased()) {
                    throw Error("停止请求未送达");
                }
            }
            vhClosingLaunches.splice(i, 1);
        } catch (stopError) {
            vhLastUiError = "托管脚本停止失败: " + stopError;
            logAlways(vhLastUiError);
        }
    }
    _tornDown = vhClosingLaunches.length === 0;
    return _tornDown;
}
function vhRestoreAndCloseWindow(ms_) {
    if (typeof vhNodeRestoreAll==="function" && vhNodeItems.length) {
        try { vhNodeRestoreAll(Date.now()+ms_); }
        catch (err) { vhLastUiError="Node 还原失败: "+err; logAlways(vhLastUiError); return false; }
    }
    vhLastUiError = null;
    _exiting = true;                                     // 放行 postToWin（否则全被 shuttingDown 挡掉）
    try { flushLog(); } catch (eFL) { }                                // 收尾前把日志的重复折叠计数补出来
    try { restoreAll(); } catch (e) { vhLastUiError="restoreAll fail: "+e;logAlways(vhLastUiError); }
    try { unregisterAutoHide(); } catch (e3) { logVerbose("摘自隐回调异常: " + e3); }   // 回调必须在引擎死之前摘掉
    try { restoreBackedOffHosts(); } catch (e2) { logAlways("拉回宿主异常: " + e2); }
    try {
        if (!drainUiQueue(ms_) || vhLastUiError) return false;
        return vhUi(function () {
            if (!vhVerifyRestored(true) || vhLastUiError) return false;
            for(var i=0;i<reg.length;i++) {
                var item=reg[i];
                if(item.winLsn_ && item.decor) {
                    item.decor.removeOnAttachStateChangeListener(item.winLsn_);
                    item.winLsn_=null;
                }
            }
            win.close();
            _winClosed = true;
            vhClosedAfterRestore = true;
            return true;
        });
    } finally { _exiting = false; }
}

// A click captures the actual tab object, never its index, label or a later currentItem().
// Only the controller may restore a Surface, drain the UI queue or stop an execution.
var vhTabRequest = null, vhLastTabCloseAt = 0;
var vhRetryStops = [], vhEmptyTab = {};
// Retain only the ticket-checked stop handle, never an Activity or a disposed Node tab.
var vhRetryByTarget = Object.create(null), vhFinalTarget = null;
function vhQueueTabClose(item) {
    if (closed || vhTabRequest || Date.now() - vhLastTabCloseAt < 350) return;
    if (vhClosing || shuttingDown) {
        if (vhClosing) { exitFlag = true; signalWake(); }
        return;
    }
    if (!item) {
        // Never enqueue a future global shutdown on an empty toolbar.
        if (!findHosted()) { vhTabRequest = vhEmptyTab; signalWake(); }
        return;
    }
    if (!item.hosted || item.dead || reg.indexOf(item) < 0) return;
    vhTabRequest = item;
    signalWake();
}
function vhOtherTabOpen(item, owner) {
    // Closing the last visible tab must not also close a restored execution.
    // Keep this controller available for an explicit closeTarget/close.
    vhPruneLaunches();
    for (var id in vhOwnedLaunches) {
        var launch = vhOwnedLaunches[id];
        if (launch !== owner.ownedLaunch && vhRetryStops.indexOf(launch) < 0) return true;
    }
    return reg.some(function (other) {
        return other !== item && !other.dead && (other.hosted || other.hosting || other.restoreRecord);
    }) || vhNodeItems.some(function (node) {
        return node !== owner && (node.hosted || node.restorePending || node.tab);
    });
}
function vhTargetReceipt(id, launch, requested) {
    var confirmed = false;
    if (launch && requested) {
        try { confirmed = !!launch.isReleased(); } catch (unknown) {}
    }
    return { targetId:id, targetClosed:true, closed:false, restored:true, ownedBySession:!!launch,
        stopRequestedCount:requested ? 1 : 0, stopConfirmedCount:confirmed ? 1 : 0,
        pendingStopCount:0, accepted:true, applied:true, unknownOutcome:false };
}
function vhRememberStop(id, launch) {
    if (!launch) return;
    if (vhRetryStops.indexOf(launch) < 0) vhRetryStops.push(launch);
    vhRetryByTarget[id] = launch;
}
function vhStopRestoredTarget(id, launch) {
    // A view attached with host(targetId) may belong to a pre-existing script.
    if (!launch) return vhTargetReceipt(id, null, false);
    var requested;
    try {
        requested = launch.requestStop();
        if (!requested && !launch.isReleased()) throw Error("停止请求未送达");
    } catch (failure) {
        vhRememberStop(id, launch);
        vhError("STOP_FAILED", "页面已还原，未确认停止。请用原 targetId 重试：" + failure);
    }
    var at = vhRetryStops.indexOf(launch);
    if (at >= 0) vhRetryStops.splice(at, 1);
    delete vhRetryByTarget[id];
    if (vhOwnedLaunches[id] === launch) delete vhOwnedLaunches[id];
    return vhTargetReceipt(id, launch, requested);
}
function vhFinishLastTarget(deadline) {
    var receipt = vhClose(Math.max(1, Math.min(2000, deadline - Date.now())));
    receipt.targetId = vhFinalTarget.id;
    receipt.ownedBySession = vhFinalTarget.owned;
    receipt.targetClosed = receipt.closed;
    return receipt;
}
function vhCloseResolvedTab(item, node, id, deadline, remote) {
    var owner = node || item, launch = owner.ownedLaunch;
    // On the last page the window must close before interrupting Rhino. A targeted
    // request must never retry another tab's failed stop as a side effect.
    if (!vhOtherTabOpen(item, owner) && (!remote || !vhRetryStops.length)) {
        if (!remote) return shutdown();
        vhFinalTarget = {id:id, owned:!!launch};
        vhClosingLaunches = launch ? [launch] : [];
        return vhFinishLastTarget(deadline);
    }
    vhLastUiError = null;
    if (node) {
        try {
            vhNodeInvoke(node, "restore", {}, deadline); // verifies before disposing the tab
            // Disposing a shared surface posts layout of the next tab. Wait
            // before retiring the request, otherwise its UI work is discarded.
            if (remote && item && (!vhDrain(deadline) || vhLastUiError))
                vhError("RESTORE_FAILED", vhLastUiError || "未确认标签布局，请用原 targetId 重试");
        } catch (error) {
            if (!node.hosted) {
                // A state read can acknowledge the remote restore before the
                // next closeTarget. Keep the unsent stop independently, but
                // only after both remote restore and local surface disposal.
                if (node.restored && !node.tab) vhRememberStop(id, launch);
                node.restorePending = true;
                node.restoreError = String(error);
            }
            throw error;
        }
    } else {
        doUnhost(item);
        if (!vhDrain(deadline) || vhLastUiError ||
                !vhUi(function () { return vhVerifyRestored(false, [item]); }))
            vhError("RESTORE_FAILED", vhLastUiError || "未确认页面还原");
    }
    dirty = true;
    return vhStopRestoredTarget(id, launch);
}
function vhCloseTab(item) {
    if (!item || item.dead || !item.hosted || reg.indexOf(item) < 0) return;
    var node = null;
    if (item.nodeTab) {
        var matches = vhNodeItems.filter(function (candidate) { return candidate.tab === item; });
        if (matches.length !== 1) throw Error("Node 标签已失效");
        node = matches[0];
    }
    return vhCloseResolvedTab(item, node, node ? node.id : vhOwnTargetId(item), Date.now()+2400, false);
}
// Invoked on the same serial controller as the manual close queue. A hidden tab
// is valid; a selected tab, its index or its name is never an implicit fallback.
function vhCloseTarget(p, deadline) {
    var id = p.targetId, item = null, node = null, result;
    if (typeof id !== "string" || !id) vhError("TARGET_REQUIRED", "closeTarget 需要 targetId");
    if (vhClosing) {
        if (!vhFinalTarget || vhFinalTarget.id !== id) vhError("SERVICE_CLOSING", "只能重试正在关闭的目标");
        vhAcceptedRevision++;
        result = vhFinishLastTarget(deadline);
    } else {
        var nodes = vhNodeItems.filter(function (candidate) { return candidate.id === id; });
        if (nodes.length > 1) vhError("TARGET_AMBIGUOUS", "Node 标签不唯一");
        if (nodes.length) {
            node = nodes[0];
            if (!vhNodeApi().alive(node.ticket)) vhError("TARGET_GONE", "Node 脚本已停止");
            if (!vhSharedNode()) {
                // The legacy overlay has no local tab and may have been restored directly.
                vhNodeInvoke(node, "state", {}, deadline);
            }
            item = node.tab || null;
            if (item && (item.dead || item.vhTargetId !== id || reg.indexOf(item) < 0 ||
                    vhNodeItems.some(function (other) { return other !== node && other.tab === item; })))
                vhError("TARGET_GONE", "Node 标签已失效");
        } else if (!vhRetryByTarget[id] || reg.some(function (raw) { return raw.vhTargetId === id && raw.hosted; })) {
            item = vhUi(function () { return vhTarget(p, false); });
            if (item.nodeTab) vhError("TARGET_GONE", "Node 标签已失效");
        }
        var owner = node || item;
        if (owner && vhOwnedLaunches[id] && owner.ownedLaunch !== vhOwnedLaunches[id])
            vhError("TARGET_GONE", "目标已更换，请刷新标签");
        if (owner && vhRetryByTarget[id] && owner.ownedLaunch !== vhRetryByTarget[id])
            vhError("TARGET_GONE", "目标已更换，请刷新标签");
        if (vhRetryByTarget[id] && (!owner || !owner.hosted)) {
            vhAcceptedRevision++;
            result = vhStopRestoredTarget(id, vhRetryByTarget[id]);
            if (node && node.restored && !node.tab) {
                node.restorePending = false;
                node.restoreError = null;
            }
        } else if (!owner.hosted && !owner.restoreRecord && !owner.restorePending) {
            var launch = vhOwnedLaunches[id];
            if (!launch || owner.hosting || (node && node.tab))
                vhError("TARGET_NOT_HOSTED", "目标不在托管中");
            if (vhLaunchReleased(launch)) vhError("TARGET_GONE", "目标脚本已停止");
            vhAcceptedRevision++;
            result = vhStopRestoredTarget(id, launch);
        } else {
            if (node && vhSharedNode() && !item && !node.restorePending)
                vhError("TARGET_GONE", "Node 标签已失效");
            vhAcceptedRevision++;
            result = vhCloseResolvedTab(item, node, id, deadline, true);
        }
    }
    if (result.applied) vhAppliedRevision = vhAcceptedRevision;
    return result;
}
function vhProcessTabClose() {
    var item = vhTabRequest;
    if (!item) return;
    try {
        if (item === vhEmptyTab) {
            if (!findHosted() && !reg.some(function(page) {return page.hosting;}) &&
                !vhNodeItems.some(function(node) {return node.hosted;})) shutdown();
        } else vhCloseTab(item);
    }
    catch (error) {
        logAlways("单页关闭未完成 " + item.name + ": " + error);
        toastHint(item.hosted ? "关闭未完成，请重试" : "未确认停止，请检查运行中任务");
    } finally {
        vhLastTabCloseAt = Date.now();
        vhTabRequest = null;
    }
}

function shutdown() {
    if (closed) return;
    /* ⚠ shuttingDown 一开始就置位：收尾那趟有 _exiting 兜着照常排队，
       收尾一结束（_exiting=false）后面的 post 全丢掉 —— 否则窗口已经 close 了，
       再 post 就是 `win.bar` 为 null，刷一屏 "post fail: ... getContentView() ..." 的噪音。 */
    shuttingDown = true;
    logAlways("退出：还原宿主并停止本次托管启动的脚本");
    if (!vhClose(1500).closed) { vhPublishReady();logAlways("关闭未完成，保留本服务供重试"); }
}
events.on("exit", function () {
    if (_tornDown) { vhForget(); return; }
    logAlways("退出事件 → 还原宿主（强停这条路也要把宿主还回去）");
    shuttingDown = true;                 // 同上：收尾期靠 _exiting 放行，收尾后一律丢
    try {
        vhInFlight=null;
        teardownAndWait(800);
    } finally { vhForget(); }
});

/* ---------------- 主循环（没人叫就 90ms 一拍、快扫期 60ms；所有指令与视图操作都在这个线程上） ---------------- */
/* 浮窗尺寸/外观取自源码常量（无状态文件）。 */
registerAutoHide();          // 宿主不唤起：新界面第一帧前 alpha=0（只在本进程生效）
applySize(0, 0);
paintWinBg();      // 启动就把各层底色刷成实色（XML 的 bg 在最外层不生效）
/* 首帧前先把面板收起来、把窗口露出来：
 * 建窗时 root 是 invisible（否则 XML 的 340dp 实黑方块会先合成一帧，看着就是"闪一下"）；
 * 尺寸/底色/位置都排完之后才显形，屏幕上直接就是终态。 */
syncPanelVisibility();
revealSoon(1500);      // 内容排好会先显形（applyFit/applyStack 末尾）；这里只是"什么都不托管"时的兜底
vhUi(function(){ sync(); }); rebuildList(); dirty = false;
startWakeWatch();
vhPublishReady();
logAlways("启动 pid=" + android.os.Process.myPid() + " 通道 内存:<" + REQ_PREFIX + "*>" + (_wakeThread ? " 唤醒:哨兵" : " 唤醒:仅超时"));
/* 单实例：服务侧不做自动闸门（端口/属性闸门实测会被同进程的另一个实例误伤）——
   冷启动那套"停旧→等退出→起→等就绪"在客户端 lib/ipc.js 的 ensure() 里。 */

/* ---------------- 通道：进程内内存（java.lang.System 属性）----------------
 * 不落盘、不开端口、不要权限。请求 System.setProperty("viewhost.req." + seq, JSON)，
 * 回复 System.getProperty("viewhost.res." + seq)；服务端每拍扫 viewhost.req.* → 执行 → 写回包 → 清请求键。
 * 注：是 java.lang.System（进程内内存），不是落盘的 android.os.SystemProperties。 */
/* ---------------- 唤醒门：调用方发指令后立即唤醒主循环，不再等下一拍 ----------------
 * 主循环睡在 ReentrantLock 条件上；调用方 setProperty 后 signal 一下，主循环立即处理指令并回包；
 * 无信号时 90ms 超时唤醒（保底做 sync）。原固定 90ms tick 的指令平均延迟为 93ms。
 * 调用方协议（向后兼容：不 set 则退回 90ms 超时节奏）：
 *       java.lang.System.setProperty("viewhost.wake", String(seq))
var wakeLock = new java.util.concurrent.locks.ReentrantLock();
var wakeCond = wakeLock.newCondition();
var wakeSeq = new java.util.concurrent.atomic.AtomicInteger(0);
var _seenWake = 0;
/* 哨兵键：调用方发完指令后 setProperty("viewhost.wake", 任意新值)，服务端后台线程见其变化即 signal。
 * 不用 AtomicInteger：跨引擎拿不到服务端 JS 对象，而 System 属性表全进程共享。不 set 则退回 90ms 节奏。 */
var WAKE_KEY = VH_CONFIG.namespace + "wake";
var _wakeThread = null;
function startWakeWatch() {
    try {
        _wakeThread = new java.lang.Thread(new java.lang.Runnable({ run: function () {
            var last = null;
            while (!shuttingDown && !closed) {
                try {
                    var cur = java.lang.System.getProperty(WAKE_KEY);
                    if (cur && cur !== last) {
                        last = cur;
                        java.lang.System.clearProperty(WAKE_KEY);
                        wakeLock.lock();
                        try { wakeSeq.incrementAndGet(); wakeCond.signalAll(); } finally { wakeLock.unlock(); }
                    }
                } catch (eW) { }
                try { java.lang.Thread.sleep(10); } catch (e2) { }
            }
        }}));
        _wakeThread.setDaemon(true);
        _wakeThread.start();
    } catch (e) { _wakeThread = null; logAlways("哨兵线程启动失败（退回纯超时模式）: " + e); }
}
function sleepUntilWoken(ms_) {
    /* 哨兵键快路径：键还在 = 有人叫过还没消费 → 不睡（连发时 signal 落在 await 间隙也不丢） */
    try {
        var w = java.lang.System.getProperty(WAKE_KEY);
        if (w) return;                       // 哨兵没被清 = 有新唤醒 → 立刻继续
    } catch (e0) { }
    try {
        wakeLock.lock();
        try {
            var now = wakeSeq.get();
            if (now !== _seenWake) { _seenWake = now; return; }   // 已经有人叫过 → 不睡
            wakeCond.await(Math.max(1, ms_), java.util.concurrent.TimeUnit.MILLISECONDS);
            _seenWake = wakeSeq.get();
        } finally { wakeLock.unlock(); }
    } catch (e) { try { sleep(Math.min(ms_, 90)); } catch (e2) { } }   // 锁不可用 → 退回老 sleep
}
/* 主动叫醒主循环（搬运回调置位 hosted 后调，托管确认的轮询立刻醒，省 25ms 粗轮询） */
function signalWake() {
    try {
        wakeLock.lock();
        try { wakeSeq.incrementAndGet(); wakeCond.signalAll(); } finally { wakeLock.unlock(); }
    } catch (e) { }
}

function pollRequests() {
    var keys = java.lang.System.getProperties().stringPropertyNames().toArray();
    for (var i2 = 0; i2 < keys.length; i2++) {
        var k = String(keys[i2]);
        if (k.indexOf(RES_PREFIX) === 0) {
            try { var old=JSON.parse(String(java.lang.System.getProperty(k)||"{}"));
                if (old.expiresAt < Date.now()) java.lang.System.clearProperty(k); } catch (eOld) { java.lang.System.clearProperty(k); }
            continue;
        }
        if (k.indexOf(REQ_PREFIX) !== 0) continue;
        var raw = String(java.lang.System.getProperty(k) || "");
        java.lang.System.clearProperty(k);
        if (!raw) continue;
        var o; try { o=JSON.parse(raw); } catch(eParse) {continue;}
        if (!o.seq || k !== REQ_PREFIX + o.seq) continue;
        if (!vhCurrent()) return;
        var reply={requestId:o.requestId,sessionId:VH_CONFIG.sessionId,generation:VH_CONFIG.generation,
            seq:o.seq,expiresAt:Date.now()+30000};
        var before=vhAcceptedRevision;
        if(typeof o.requestId!=="string" || !o.requestId || typeof o.deadline!=="number" || !isFinite(o.deadline)) continue;
        vhInFlight=o;vhInFlightId=o.requestId;
        var running=JSON.stringify({requestId:o.requestId,generation:o.generation,seq:o.seq,deadline:o.deadline,action:o.action});
        java.lang.System.setProperty(VH_CONFIG.namespace+"running",running);
        try {
            if (!o.generation || o.generation!==VH_CONFIG.generation) vhError("GENERATION_MISMATCH","Stale ViewHost session generation");
            var answer=vhCommand(o);
            if (answer.unknownOutcome && vhAcceptedRevision>before && vhAppliedRevision<vhAcceptedRevision)
                vhUnknownRevision=vhAcceptedRevision;
            var info=vhInfo();
            for(var field in info) if(Object.prototype.hasOwnProperty.call(info,field)) {
                if(answer[field]===undefined)answer[field]=info[field];
            }
            reply.ok=true;reply.data=answer;
        } catch(eCommand) {
            var unknown=!!eCommand.unknownOutcome || eCommand.viewhostCode==="UI_TIMEOUT" ||
                eCommand.viewhostCode==="REQUEST_TIMEOUT";
            if (vhAcceptedRevision>before && vhAppliedRevision<vhAcceptedRevision) {
                if (unknown) vhUnknownRevision=vhAcceptedRevision;
                else vhFailedRevision=vhAcceptedRevision;
            }
            reply.ok=false;reply.error={code:eCommand.viewhostCode||"VIEW_HOST_ERROR",message:String(eCommand.message||eCommand)};
            if (eCommand.vhTopmost) reply.error.topmost=eCommand.vhTopmost;
            if (eCommand.vhCandidates) {
                reply.error.candidates=eCommand.vhCandidates;
                reply.error.candidateCount=eCommand.vhCandidateCount;
            }
            if (unknown) reply.unknownOutcome=true;
            reply.sessionId=VH_CONFIG.sessionId;
        } finally {
            vhInFlight=null;vhInFlightId=null;
            // Keep the in-flight marker until the refreshed revision and heartbeat
            // are both visible to concurrent readers after a slow UI operation.
            try { if (!closed && vhCurrent()) vhPublishReady(); }
            finally { java.lang.System.getProperties().remove(VH_CONFIG.namespace+"running",running); }
        }
        if (!vhCurrent()) return;
        if (Date.now() < o.deadline) java.lang.System.setProperty(RES_PREFIX + o.seq,JSON.stringify(reply));
        if (closed) return;
    }
}


var lastSync = 0;
var exitFlag = false;           // ✕ 点过就置位（点击回调在 UI 线程，只插旗）
/* 常驻循环：每拍取指令 + sync/快查 + 睡在唤醒门上。被 signal 立即醒（指令延迟约几 ms），否则 90ms
 * 超时醒；快扫窗口内超时改 60ms（保持弹窗抓取灵敏度）。 */
while (true) {
    try {
        if (closed) break;                                    // 已经在收尾/关窗了 → 出循环
        if (!vhCurrent()) {
            // Revoked outside the command queue. Only release what this controller owns.
            shuttingDown=true;
            try { teardownAndWait(1000); }
            finally {
                closed=true; _winClosed=true;
                try {
                    if (!vhClosedAfterRestore) win.close();
                    var terminalKey=VH_CONFIG.namespace+"terminal";
                    var prior=String(java.lang.System.getProperty(terminalKey)||"null");
                    var receipt=JSON.parse(prior);
                    if(receipt && receipt.reset && (!receipt.generation || receipt.generation===VH_CONFIG.generation) && _tornDown) {
                        receipt.closed=true;receipt.restored=true;receipt.unknownOutcome=false;
                        receipt.lifecycle="CLOSED";
                        java.lang.System.getProperties().replace(terminalKey,prior,JSON.stringify(receipt));
                    }
                } catch(ignore) {}
            }
            break;
        }
        if (exitFlag) { exitFlag = false; shutdown(); if (closed) break; }
        java.lang.System.setProperty(VH_CONFIG.namespace + "heartbeat", String(Date.now()));
        pollRequests();
        if (closed) break;
        if (vhClosing || vhClosedAfterRestore) { sleepUntilWoken(90); continue; }
        if (vhNodeItems.length) vhNodeReconcile();
        if (vhTabRequest) {
            vhProcessTabClose();
            if (closed) break;
            if (vhClosing) continue;
        }
        if (vhRestoreRequested) {
            vhRestoreRequested=false;
            try {
                var deadline=Date.now()+2400;
                vhLastUiError=null;
                vhNodeRestoreAll(deadline);
                var expected=restoreAll();
                dirty=true;
                if (!vhDrain(deadline) || vhLastUiError || !vhUi(function(){return vhVerifyRestored(false,expected);}))
                    throw Error(vhLastUiError || "RESTORE_TIMEOUT");
            } catch (failed) {
                logAlways("还原托管页失败: "+failed);
                try {toast("还原未确认，请重试");} catch(ignoredToast) {}
            }
        }
        var nowT = Date.now();
        /* 大扫降频 600→1200ms：sync 的 JNI 工作约 90ms，占线时指令只能排队（毛刺主因）。
           补偿：已托管项的死活检查每拍做（零 JNI，isDestroyed 直问），界面死亡照常 ~90ms 内发现。 */
        if (nowT - lastSync >= 1200) { lastSync = nowT; vhUi(function(){ quickCheckWins(); }); }
        else {
            vhUi(function(){ quickCheckWins(); });          // 窗口项快查（只碰 mViews）：弹窗关掉 → 承载框 60~90ms 内摘掉，不再等 sync 的 600ms
            // Integrated mode only enumerates/hosts windows after an explicit target request.
            // scanNewWindows();          // 新弹窗**每拍**都扫：以前这件活在 sync() 里，而 sync 已降频到 1200ms → 弹窗最长得等 1.2s
            /* 托管项看门（零 JNI）：dead 就标脏，摘死项留给 dirty 路径，不加额外开销 */
            for (var wz = 0; wz < reg.length; wz++) {
                var wz0 = reg[wz];
                if (wz0.dead || wz0.winIdx !== undefined && wz0.winIdx !== null) continue;
                try { if (wz0.a && (wz0.a.isDestroyed() || wz0.a.isFinishing())) { wz0.dead = true; dirty = true; logAlways("界面失效 → 移除 " + wz0.name); } } catch (e0) { }
            }
        }

        if (dirty) { pruneDead(); rebuildList(); dirty = false; }
        /* 不在主循环里做"键盘收起即交还焦点"的巡检：实测两条判据都不通 ——
         * ① getWindowVisibleDisplayFrame 对 overlay 浮窗测不出键盘；② 主循环在脚本线程，直接调
         * requestFocus/disableFocus 会跨线程抛异常。交还焦点由焦点监听驱动（输入框真失焦时触发）；
         * 点 Button 后 EditText 仍持有窗口焦点无害，用户点其他窗口时系统会移走焦点。 */
    } catch (e) { if (!_tornDown) logAlways("loop fail: " + e); }   // 收尾那趟的 ScriptInterruptedException 是正常解栈，不记
    sleepUntilWoken((Date.now() < fastScanUntil) ? 60 : 90);
}

try { vhForget(); } finally { /* engine exit listener also preserves restore ordering */ }
