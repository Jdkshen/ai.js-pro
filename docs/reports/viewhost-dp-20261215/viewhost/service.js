/* ============================================================================
 * service.js —— 视图托管服务（单文件）
 *
 * 把本进程的 Activity / Dialog / PopupWindow 视图搬进悬浮窗，供外部读控件树、
 * 派发触摸、填字、截图，并可随时还原。不需要无障碍 / root / 截图授权。
 *
 * 通道：进程内内存属性。请求 viewhost.req.<seq>，回复 viewhost.res.<seq>，
 *       唤醒哨兵 viewhost.wake。客户端见同目录 api.js。
 * 启动：dev_script(本文件, wait=false)；停止：{"op":"exit"} 或点 ✕。
 *
 * 设计约束（改代码前先看）：
 *   1. 尺寸只有一个自由度：窗口宽 W，高度恒为「内容高 × 缩放比」。
 *   2. 缩放统一用 min(W/最宽, 可用高/最高) × zoom，天然保证装得下。
 *   3. 排布只有 layout()，按托管项签名决定是否重建视图树（避免打断进行中的手势）。
 *   4. 宿主隐藏只做 moveTaskToBack，不抹全透明（抹了会整屏黑）。
 *   5. 协议防串台三件套：指令带 ts（60s 过期丢弃）、ask 前清同号残留回包、
 *      回包清扫按 ts 不按 seq 大小（多客户端 seq 各自起头，按大小清会误杀）。
 * ========================================================================== */

/* ================= 1. 常量与工具 ================= */
var REQ = "viewhost.req.", RES = "viewhost.res.", WAKE = "viewhost.wake", CANCEL = "viewhost.cancel.";
var SERVICE_IDENTITY = "aijs.viewhost.service.v1";
var LEASE_OWNER_KEY = "viewhost.lease.owner";
var DEFAULT_WAIT_SEC = 30;
var MAX_WAIT_SEC = 120;
var MAX_REQ_AGE_MS = 60000;
var MAX_PRECHECK_NODES = 4000;
var SNAP_DEFAULT_MAX_PIXELS = 24000000;   // 默认像素预算（约 96MB ARGB 位图）
var SNAP_DEFAULT_MEM_MB = 96;            // 默认截图内存预算（MB）
var TAG_HELD = 0x7f0f0f01;   // content 上的"视图已被搬走"锚点（服务重启后靠它把原视图接回来）
var TAG_PH = 0x7f0f0f02;     // 占位牌标记
var SERVICE_PATH = (function () {
    try {
        var s = String(engines.myEngine().getSource() || "");
        if (s && s.indexOf("/") >= 0) return s;
    } catch (e0) { }
    try {
        if (typeof module !== "undefined" && module.id) return String(module.id);
    } catch (e1) { }
    return "";
})();
var INSTANCE_ID = (function () {
    var p = 0, nt = 0;
    try { p = android.os.Process.myPid(); } catch (e0) { }
    try { nt = java.lang.System.nanoTime(); } catch (e1) { nt = Date.now(); }
    return "vh-" + p + "-" + Date.now() + "-" + String(nt).slice(-6);
})();

/* 落盘目录：与主服务共用 core/config.js 的 WRITE_DIR（换位置只改那一处）。
 * 本文件跑在**独立引擎**里（dev_script 启动），global 里没有 __MCP_ROOT，
 * 所以自己从 module.id 往上找项目根 —— 和 server/runtime.js 同一套自定位做法。
 * 找不到就退回原来的固定路径，保证单独跑本文件也不会挂。 */
var OUT_DIR = (function () {
    try {
        var id = String(typeof module !== "undefined" ? module.id : "");
        var d = id.substring(0, id.lastIndexOf("/"));      // .../autojs-mcp/server/viewhost
        for (var i = 0; i < 4 && d.length > 1; i++) {
            var p = d + "/core/config.js";
            if (files.exists(p)) {
                var c = require(p);
                if (c && c.WRITE_DIR) {
                    return String(c.WRITE_DIR).replace(/\/?$/, "/");
                }
                break;
            }
            d = d.substring(0, d.lastIndexOf("/"));
        }
    } catch (e) { }
    try { return String(android.os.Environment.getExternalStorageDirectory().getAbsolutePath()) + "/AjMcp/"; }
    catch (e) { return "/storage/emulated/0/AjMcp/"; }
})();

/* 实时屏幕尺寸。
 * ⚠ 不能用 device.width / device.height：AutoJS 里这两个是**物理尺寸，不随旋转更新** ——
 *   横屏后仍然是 1080×2310（Display.getSize() 已经是 2208×1080）。
 *   拿它算浮窗尺寸/位置/缩放上限，横屏下全错：
 *   底部直接怼出屏幕外。
 * 所有「跟当前屏幕方向有关」的计算一律走这里。 */
var _ssCache = null, _ssAt = 0, _ssPt = null;
function screenSize() {
    /* 缓存 500ms：getDefaultDisplay().getSize() 实测 303μs（binder 调用），
     * 而 rescale() / bindResize 在拖动时每帧都调它 —— 不缓存的话拖一次窗口
     * 就要烧掉几十毫秒在取屏幕尺寸上。
     * 屏幕尺寸只在旋转/分屏/折叠时变，500ms 滞后用户感知不到。 */
    var nowMs = Date.now();
    if (_ssCache && (nowMs - _ssAt) < 500) return _ssCache;
    try {
        var wm = context.getSystemService(android.content.Context.WINDOW_SERVICE);
        var d = wm.getDefaultDisplay();
        if (!_ssPt) _ssPt = new android.graphics.Point();
        d.getSize(_ssPt);
        if (_ssPt.x > 0 && _ssPt.y > 0) {
            _ssCache = { w: _ssPt.x, h: _ssPt.y };
            _ssAt = nowMs;
            return _ssCache;
        }
    } catch (e) { }
    /* 兜底：不写缓存，下次再试 */
    return { w: device.width, h: device.height };
}

var dpr = device.width / 1080;                 // 1080 基准 → 本机像素
function dp(n) { return Math.round(n * dpr); }
function i32(v) { return v | 0; }              // 0xff0b0f14 这类 >2^31 的颜色必须转 32 位整数
function now() {
    try { return Number(android.os.SystemClock.uptimeMillis()); } catch (e) { return Date.now(); }
}
function monoNow() { return now(); }
function str(v) { return String(v === null || v === undefined ? "" : v); }
function L(s) { try { console.log("[vh] " + s); } catch (e) { } }

var shuttingDown = false;
var shutdownInProgress = false;
var shutdownCompleted = false;
var _seenReqs = {};
var _seenReqOrder = [];

function buildReqCtx(o) {
    if (!o || typeof o !== "object") return null;
    var tMono = monoNow(), tWall = Date.now();
    var dlMono = null, dlWall = null;
    if (o.deadlineMono !== undefined && o.deadlineMono !== null && isFinite(Number(o.deadlineMono))) {
        dlMono = Number(o.deadlineMono);
    }
    if (o.deadline !== undefined && o.deadline !== null && isFinite(Number(o.deadline))) {
        dlWall = Number(o.deadline);
    }
    if (o.budgetMs !== undefined && o.budgetMs !== null && isFinite(Number(o.budgetMs))) {
        var bMs = Number(o.budgetMs);
        if (o.sentMono !== undefined && isFinite(Number(o.sentMono))) {
            var m2 = Number(o.sentMono) + bMs;
            dlMono = (dlMono === null) ? m2 : Math.min(dlMono, m2);
        }
        if (o.ts !== undefined && isFinite(Number(o.ts))) {
            var w2 = Number(o.ts) + bMs;
            dlWall = (dlWall === null) ? w2 : Math.min(dlWall, w2);
        }
    }
    if (dlWall === null && o.ts !== undefined && o.ts !== null && isFinite(Number(o.ts))) {
        dlWall = Number(o.ts) + MAX_REQ_AGE_MS;
    }
    if (dlMono === null && dlWall !== null) {
        dlMono = tMono + (dlWall - tWall);
    }
    return {
        reqId: o.reqId ? String(o.reqId) : null,
        op: str(o.op),
        deadlineMono: dlMono,
        deadlineWall: dlWall,
        cancelled: false
    };
}
function reqRemainingMs(ctx) {
    if (!ctx) return 1e9;
    var rem = 1e9;
    if (ctx.deadlineMono !== null && ctx.deadlineMono !== undefined) {
        rem = Math.min(rem, ctx.deadlineMono - monoNow());
    }
    if (ctx.deadlineWall !== null && ctx.deadlineWall !== undefined) {
        rem = Math.min(rem, ctx.deadlineWall - Date.now());
    }
    return rem;
}
function isReqCancelled(ctx) {
    if (shuttingDown) return true;
    if (!ctx) return false;
    if (ctx.cancelled) return true;
    if (ctx.reqId) {
        try {
            if (java.lang.System.getProperty(CANCEL + ctx.reqId)) {
                ctx.cancelled = true;
                try { java.lang.System.clearProperty(CANCEL + ctx.reqId); } catch (eCl) { }   // 一次性取消标记：消费后清掉，避免阻止同 reqId 重试
                return true;
            }
        } catch (e) { }
    }
    return false;
}
function isReqExpired(ctx) {
    if (isReqCancelled(ctx)) return true;
    if (ctx && reqRemainingMs(ctx) <= 0) return true;
    return false;
}

/* 主线程投递：所有碰浮窗视图的活都必须回到建窗线程 */
var MH = new android.os.Handler(android.os.Looper.getMainLooper());
var uiClosed = false;    // 浮窗已 close：之后的 post() 一律丢弃（否则刷一屏 RawWindow NPE）
var pend = 0;            // 排队中的 UI 任务数：收尾/还原要等它归零，否则关窗时队里的活永远不跑了
function post(fn) {
    if (uiClosed) return;
    pend++;
    try {
        MH.post(new java.lang.Runnable({
            run: function () {
                try { fn(); } catch (e) { L("ui: " + e); }
                pend--;
            }
        }));
    } catch (e) { pend--; L("post: " + e); }
}
/* 等 UI 队列跑空（收尾与还原必须等它，否则 win.close() 一关队里的活就永远不跑） */
function drainUi(ms) {
    waitFor(function () { return pend <= 0; }, ms || 1500, 10);
}

/* 关键步骤的异常兜底：不抛出，但要**说出来**。
 * 为什么要有它：有些地方失败会静默丢功能（视图没搬走、锚点没设上、窗口没压下去），
 * 而空 catch 让它看起来一切正常 —— 排查时完全没有线索（如 CalledFromWrongThreadException 长期被静默吞掉。
 * CalledFromWrongThreadException 被静默吞掉，找了三四轮才定位）。
 * 用法：tryLog("摘视图", function(){ ... });
 * 注意：**只用在关键路径**。读属性/探活这类「失败就算了」的仍用空 catch，否则日志会被刷爆。 */
function tryLog(what, fn) {
    try { return fn(); } catch (e) { L(what + " 失败: " + e); return null; }
}

/* 轮询等待：probe() 返回 truthy 即成功，超时返回 null */
function waitFor(probe, ms, step) {
    var s = step || 20, t0 = Date.now();
    while (Date.now() - t0 < ms) {
        var v = null;
        try { v = probe(); } catch (e) { }
        if (v) return v;
        sleep(s);
    }
    return null;
}

/* ================= 2. 反射句柄（每样只解一次） ================= */
/* 这几个句柄每秒被扫几十次，重复 Class.forName / getDeclaredField 的跨 JNI 开销能拖垮整个服务。 */
var _ATacts = null, _recActF = {};
function activityRecords() {
    if (!_ATacts) {
        var c = java.lang.Class.forName("android.app.ActivityThread");
        var th = c.getMethod("currentActivityThread").invoke(null);
        var f = c.getDeclaredField("mActivities");
        f.setAccessible(true);
        _ATacts = f.get(th);
    }
    return _ATacts;
}
function recActivity(rec) {
    var n = String(rec.getClass().getName());
    var f = _recActF[n];
    if (!f) {
        f = rec.getClass().getDeclaredField("activity");
        f.setAccessible(true);
        _recActF[n] = f;
    }
    return f.get(rec);
}

/* Java 对象身份 key。
 * ⚠ 不能用 `===` 比 Activity：Rhino 每次通过反射 get() 出来的 Java 对象是**新的 JS 代理**，
 *   `reg[j].a === a` 会判成「不是同一个」，后果是同一个 Activity 被反复登记（会登记多份），
 *   托管/还原只作用到其中一份 → 状态全乱、占位牌堆积。
 *   用 System.identityHashCode 做 key，跨代理稳定。 */
function akey(a) {
    if (!a) return 0;
    try { return java.lang.System.identityHashCode(a); } catch (e) { return 0; }
}

/* ===== 透明托管（translucent host）=====
 * 旧方案：宿主 moveTaskToBack → 窗口 token 失去焦点 → PopupWindow/Dialog 弹出即 dismiss。
 * 新方案：借系统正式协议 convertToTranslucent 把宿主转成半透明 Activity 留在前台，
 *   窗口 token 活着、焦点还在，弹窗正常弹出停留；还原时 convertFromTranslucent 转回。
 * 转换失败（机型/系统限制）自动退回旧的压后台路径，行为不变。 */
var _cTT = null, _cFT = null, _tcl = null;
function transMethods() {
    if (_cTT) return { tt: _cTT, ft: _cFT };
    var AC = java.lang.Class.forName("android.app.Activity");
    var dcs = AC.getDeclaredClasses();
    for (var i = 0; i < dcs.length; i++) {
        try { if (String(dcs[i].getSimpleName()).indexOf("TranslucentConversionListener") >= 0) { _tcl = dcs[i]; break; } } catch (e) { }
    }
    if (!_tcl) throw new Error("找不到 TranslucentConversionListener");
    _cTT = AC.getDeclaredMethod("convertToTranslucent", _tcl, android.app.ActivityOptions);
    _cTT.setAccessible(true);
    try { _cFT = AC.getDeclaredMethod("convertFromTranslucent"); _cFT.setAccessible(true); } catch (e) { _cFT = null; }
    return { tt: _cTT, ft: _cFT };
}
/* 宿主转透明并保持前台。转换抛错时立即回滚窗口/decor 背景，避免残破状态。 */
function transHost(a) {
    var w = null, origWinBg = null, origDecorBg = null, savedBg = false;
    try {
        var m = transMethods();
        w = a.getWindow();
        if (w) {
            try { origWinBg = w.getDecorView() ? w.getDecorView().getBackground() : null; } catch (e0) { }
            try { origDecorBg = origWinBg; savedBg = true; } catch (e1) { }
            try { w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0)); } catch (e) { }
            try { if (w.getDecorView()) w.getDecorView().setBackground(null); } catch (e) { }
        }
        var opts = null;
        try {
            var g = java.lang.Class.forName("android.app.Activity").getDeclaredMethod("getActivityOptions");
            g.setAccessible(true);
            opts = g.invoke(a);
        } catch (e) { }
        m.tt.invoke(a, null, opts);
        bringToFront(a);
        L("透明托管: " + String(a.getClass().getSimpleName()));
        return { ok: true, winBg: origWinBg, decorBg: origDecorBg };
    } catch (e) {
        if (w && savedBg) {
            try { if (w.getDecorView()) w.getDecorView().setBackground(origDecorBg); } catch (eRb1) { }
        }
        L("透明托管失败（已回滚背景并退回压后台）: " + e);
        return false;
    }
}
/* 宿主转回不透明。优先使用转换前保存的原背景，拿不到才按主题底色复原。 */
function unTransHost(a, savedBg) {
    try {
        var m = transMethods();
        if (m.ft) m.ft.invoke(a);
    } catch (e) { L("转回不透明失败: " + e); }
    try {
        var w = a.getWindow();
        if (w) {
            if (savedBg) {
                try { if (w.getDecorView()) w.getDecorView().setBackground(savedBg); return; } catch (e0) { }
            }
            var c0 = themeBg(a);
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(i32(c0 !== null ? c0 : 0xffffffff)));
        }
    } catch (e) { }
}

var _WMinst = null, _WMviews = null, _WMparams = null;
function winTable() {
    if (!_WMviews) {
        var c = java.lang.Class.forName("android.view.WindowManagerGlobal");
        _WMinst = c.getMethod("getInstance").invoke(null);
        var fv = c.getDeclaredField("mViews"); fv.setAccessible(true);
        var fp = c.getDeclaredField("mParams"); fp.setAccessible(true);
        _WMviews = fv.get(_WMinst);
        _WMparams = fp.get(_WMinst);
    }
    return { views: _WMviews, params: _WMparams };
}
/* 在窗口表里找视图的下标。
 *
 * ⚠ 用 identityHashCode 而不是 equals：实测扫 4 个条目一轮 equals 要 60.4μs，
 *   identityHashCode 只要 9.6μs（快 6.3 倍）。原因是 equals 走完整 Object.equals 语义，
 *   而我们要的本来就是「同一个对象实例」，identity 语义更准也更快。
 * 调用点：syncWindows（每个 win 项一次）/ showWin / measureWin / prune / sweepOrphanWins。 */
function indexOfView(views, v) {
    if (!v) return -1;
    var hv = 0;
    try { hv = java.lang.System.identityHashCode(v); } catch (e0) { return -1; }
    try {
        for (var i = 0; i < views.size(); i++) {
            var x = views.get(i);
            if (!x) continue;
            /* hash 命中再走一次 equals 兜底（hash 冲突概率极低，但错了代价高） */
            if (java.lang.System.identityHashCode(x) === hv && x.equals(v)) return i;
        }
    } catch (e) { }
    return -1;
}
/* updateViewLayout 在 Android 10+ 是隐藏 API（Rhino 报 Cannot find function）→ 兜底走公开 API */
function applyWinParams(v, p) {
    try {
        _WMinst.updateViewLayout(v, p);
        return true;
    } catch (e1) { }
    try {
        var wm = v.getContext().getSystemService(android.content.Context.WINDOW_SERVICE);
        wm.updateViewLayout(v, p);
        return true;
    } catch (e2) { L("更新窗口参数失败: " + e2); return false; }
}

/* ================= 3. 登记表与扫描 ================= */
/* 一项 = 一个可托管的界面。
 *   kind="act" → Activity：{a, cv=android.R.id.content, v=要搬的内容视图}
 *   kind="win" → Dialog/PopupWindow：{decor=窗口根视图, cv, v}
 * 两种在搬运/还原上完全同构（都是"从 cv 里摘下 v，塞进浮窗"），所以只有 kind 一个分叉点。 */
var reg = [];
var cur = -1;
var seqN = 0;

var autoWin = true;       // 新出现的 Dialog/PopupWindow 自动搬进来
var hideHost = true;      // 托管 Activity 后把它整个 task 压到后台（屏幕上只剩浮窗）

function markDead(it, why) {
    if (!it || it.dead) return;
    it.dead = true;
    L("失效（" + why + "）: " + it.name);
}

/* 扫本进程所有存活的 Activity。
 * 返回值里 ok=false 表示"这次扫描本身失败了"（反射拿不到 mActivities），跟"真没有界面"必须分开 ——
 * 混在一起的话，一次反射异常就会被当成"界面全没了"而把整张表清空。 */
function scanActivities() {
    var out = [];
    var map = null;
    try { map = activityRecords(); } catch (e) {
        L("拿不到 mActivities: " + e);
        return { ok: false, list: out };
    }
    if (!map) return { ok: false, list: out };
    try {
        var it = map.values().iterator();
        while (it.hasNext()) {
            var rec = it.next();
            if (!rec) continue;
            var a = null;
            try { a = recActivity(rec); } catch (e) { continue; }
            if (!a) continue;
            var destroyed = false;
            try { destroyed = a.isDestroyed() || a.isFinishing(); } catch (e) { }
            if (destroyed) continue;
            var cv = null;
            try { cv = a.findViewById(android.R.id.content); } catch (e) { }
            if (!cv) continue;
            /* 空壳 Activity（content 里没东西）不登记。
             * ⚠ 只跳过登记，**绝不 finish**：脚本刚起、正在 setContentView 的 Activity
             *   在第一拍也是空的，finish 它会直接杀掉正在启动的界面（launch 会失败）。
             * 已经不在 reg 里的空壳，等脚本把内容塞进来下一拍自然会登记。
             * 历史上「前台出现空页」是 bringHostsBack 的 startActivity 兜底新建的空实例，
             *   那个兜底已移除，不会再产生新的空壳。 */
            if (cv.getChildCount() === 0) continue;
            out.push({ a: a, cv: cv });
        }
    } catch (e) { L("扫界面失败: " + e); return { ok: false, list: out }; }
    return { ok: true, list: out };
}

/* 取 content 里"该搬的视图"，顺带做孤儿自愈。
 * ⚠ 孤儿放回失败时绝不清除 TAG_HELD，也不清占位牌或记成功（保持可重试状态）。 */
function pickView(cv) {
    var held = null;
    try { held = cv.getTag(TAG_HELD); } catch (e) { }
    if (held) {
        var alive = null;
        tryLog("判断视图是否还挂着（孤儿自愈）", function () { alive = !!held.isAttachedToWindow(); });
        if (alive === true) return held;
        if (alive === null) return null;   // 状态未知时不动现有父级或锚点
        var okAttach = false;
        var errAttach = null;
        var doReattach = function () {
            try {
                var curP = held.getParent ? held.getParent() : null;
                if (curP && akey(curP) === akey(cv)) {
                    okAttach = true;
                } else {
                    if (curP) curP.removeView(held);
                    try {
                        cv.addView(held);
                        okAttach = true;
                    } catch (eAdd) {
                        try {
                            held.setLayoutParams(new android.widget.FrameLayout.LayoutParams(-1, -1));
                            cv.addView(held);
                            okAttach = true;
                        } catch (eAdd2) {
                            errAttach = eAdd2;
                            okAttach = false;
                        }
                    }
                }
            } catch (eOp) {
                errAttach = eOp;
                okAttach = false;
            }
            if (okAttach) {
                cleanPlaceholders(cv);
                try { cv.setTag(TAG_HELD, null); } catch (eTag) { }
            }
        };
        if (typeof runOnUi === "function") {
            var uiRes = runOnUi(function () { doReattach(); return okAttach; }, 2000);
            if (uiRes === true) okAttach = true;
        } else {
            doReattach();
        }
        if (okAttach) {
            L("自愈：上一个实例崩溃留下的孤儿视图已放回原处");
            return null;
        }
        L("孤儿视图放回失败（保留锚点）: " + (errAttach || "UI线程未完成"));
        return null;
    }
    try { return cv.getChildCount() > 0 ? cv.getChildAt(0) : null; } catch (e) { return null; }
}

/* 当前还活着的脚本引擎集合（规范路径 + 引擎 ID）。
 * 返回 { ok, files, engineIds }：ok=false 表示枚举失败（未知状态，不得当作脚本已死）。 */
function liveScriptFiles() {
    var set = {};
    var idSet = {};
    try {
        var es = engines.all();
        if (!es) return { ok: false, files: set, engineIds: idSet };
        for (var i = 0; i < es.length; i++) {
            var eng = es[i];
            if (!eng) continue;
            try {
                if (eng.id !== undefined && eng.id !== null) idSet[String(eng.id)] = true;
            } catch (eId) { }
            try {
                var src = String(eng.getSource());
                if (src) set[normPath(src)] = true;
            } catch (e) { return { ok: false, files: set, engineIds: idSet }; }
        }
        return { ok: true, files: set, engineIds: idSet };
    } catch (e) {
        return { ok: false, files: {}, engineIds: {} };
    }
}

var _zombieSince = {};     // akey → 首次发现「僵尸 Activity」的时间戳
/* 僵尸 Activity 回收：必须同时证明归属明确、脚本已死、生命周期已暂停并停止、且持续满足观察期。
 * 任何未知状态（无 file 归属、引擎枚举失败、ClientRecord 或 paused/stopped 不可读）均重置计时，绝不自动 finish。 */
function sweepZombieActivities() {
    var n = 0;
    var nowMs = Date.now();
    var seen = {};
    var live = liveScriptFiles();
    if (!live.ok) {
        _zombieSince = {};
        return 0;
    }
    for (var i = 0; i < reg.length; i++) {
        var it = reg[i];
        if (it.kind !== "act" || it.dead || !it.a) continue;
        var ka = it.akey;
        if (!ka) continue;
        if (it.hosted || it.hosting || it.everHosted || it.restoring || it.blocked) {
            delete _zombieSince[ka];
            continue;
        }
        /* 无明确 file 归属 → 未知状态，绝不自动结束 */
        if (!it.file) {
            delete _zombieSince[ka];
            continue;
        }
        var scriptDead = !live.files[normPath(it.file)];
        if (it.engineId !== undefined && it.engineId !== null && live.engineIds[String(it.engineId)]) {
            scriptDead = false;
        }
        if (!scriptDead) {
            delete _zombieSince[ka];
            continue;
        }
        var rec = findActRecord(it.a);
        if (!rec) { delete _zombieSince[ka]; continue; }
        var pFlag = readRecFlag(rec, "paused");
        var sFlag = readRecFlag(rec, "stopped");
        if (pFlag !== true || sFlag !== true) {
            delete _zombieSince[ka];
            continue;
        }
        seen[ka] = true;
        if (!_zombieSince[ka]) { _zombieSince[ka] = nowMs; continue; }
        if (nowMs - _zombieSince[ka] < 6000) continue;
        /* 执行 finish 前再次核验全部条件 */
        var live2 = liveScriptFiles();
        if (!live2.ok || live2.files[normPath(it.file)] ||
            (it.engineId !== undefined && it.engineId !== null && live2.engineIds[String(it.engineId)])) {
            delete _zombieSince[ka];
            continue;
        }
        var rec2 = findActRecord(it.a);
        if (!rec2 || readRecFlag(rec2, "paused") !== true || readRecFlag(rec2, "stopped") !== true) {
            delete _zombieSince[ka];
            continue;
        }
        if (it.hosted || it.hosting || it.everHosted || it.restoring || it.blocked) {
            delete _zombieSince[ka];
            continue;
        }
        try {
            var src = it.file || "";
            it.a.finish();
            markDead(it, "僵尸界面回收");
            n++;
            delete _zombieSince[ka];
            L("回收僵尸界面: " + it.name + " (" + src + ") —— 归属明确、脚本已结束、已 stopped、持续 6s");
        } catch (eF) { L("回收僵尸界面失败: " + eF); }
    }
    for (var k in _zombieSince) { if (!seen[k]) delete _zombieSince[k]; }
    return n;
}

function actScriptFile(a) {
    if (!a) return "";
    /* mScriptSource 声明在 ScriptExecuteActivity；dev-1777 可能出现子类（如 ViewHostScriptExecuteActivity），
     * 单层 getDeclaredField 会漏 → 沿父类链查找。 */
    try {
        var cls = a.getClass();
        for (var depth = 0; depth < 8 && cls; depth++) {
            try {
                var f = cls.getDeclaredField("mScriptSource");
                f.setAccessible(true);
                var src = f.get(a);
                if (src) {
                    var s2 = String(src.toString());
                    return (s2.charAt(0) === "/") ? s2 : "";
                }
            } catch (eF) { }
            try { cls = cls.getSuperclass(); } catch (eS) { cls = null; }
        }
    } catch (e) { }
    return "";
}

function syncActivities() {
    var sc = scanActivities();
    var found = sc.list, seen = [];
    for (var i = 0; i < found.length; i++) {
        var a = found[i].a, cv = found[i].cv, it = null;
        var ka = akey(a);
        for (var j = 0; j < reg.length; j++) if (reg[j].akey === ka) { it = reg[j]; break; }
        if (!it) {
            var sSeq = ++seqN;
            var detectedFile = actScriptFile(a) || null;
            it = {
                kind: "act", a: a, akey: ka, cv: cv, v: pickView(cv), ph: null,
                name: String(a.getClass().getSimpleName()),
                file: detectedFile,
                engineId: null, launchToken: null,
                targetId: "act-" + sSeq, gen: 1,
                hosted: false, hosting: false, restoring: false, dead: false,
                wrapOwned: false, hiddenBySelf: false, seq: sSeq
            };
            var _shA = _selfAlphaHidden[ka];
            if (_shA) { it.alphaModifiedBySelf = true; it.savedAlpha = _shA.savedAlpha; }
            if (_setAside && _setAside.indexOf(ka) >= 0) it.movedBackBySelf = true;
            reg.push(it);
            L("发现界面 " + it.name);
            /* 重建自动接续：禁止仅凭类名相同继承 file；必须自身已有匹配的规范路径或同一引擎标识 */
            if (it.file || it.engineId !== null) {
                for (var dI = 0; dI < reg.length; dI++) {
                    var dIt = reg[dI];
                    if (dIt === it || dIt.kind !== "act" || !dIt.dead) continue;
                    var sameFile = it.file && dIt.file && normPath(it.file) === normPath(dIt.file);
                    var sameEng = (it.engineId !== null && dIt.engineId !== null && it.engineId === dIt.engineId);
                    if ((sameFile || sameEng) && dIt.hosted && dIt.name === it.name) {
                        if (!it.file && dIt.file) it.file = dIt.file;
                        if (dIt.engineId !== null && it.engineId === null) it.engineId = dIt.engineId;
                        doHost(it);
                        L("界面重建 → 自动重新托管: " + it.name);
                        break;
                    }
                }
            }
        } else {
            it.cv = cv;
            if (!it.targetId) it.targetId = "act-" + (it.seq || (++seqN));
            if (!it.file) { var _af = actScriptFile(a); if (_af) it.file = _af; }
            if (!it.hosted && !it.hosting && !it.restoring) {
                it.v = pickView(cv);
                if (it.blocked && it.blockedFor && it.blockedFor !== akey(it.v)) {
                    it.blocked = null;
                    it.blockedFor = 0;
                }
            }
        }
        seen.push(it);
    }
    if (!sc.ok) return;
    for (var k = 0; k < reg.length; k++) {
        var r = reg[k];
        if (r.kind !== "act" || r.dead) continue;
        var alive = false;
        for (var s = 0; s < seen.length; s++) if (seen[s] === r) { alive = true; break; }
        if (!alive) markDead(r, "界面没了");
    }
}

/* 扫 Dialog / PopupWindow。只认 PopupDecorView（type=2 里混着 AutoJS 自己的空面板） */
/* 显式登记只处理调用方选中的 decor，不消费自动扫描的指纹，也不触发其他弹窗的搬移。 */
function syncWindows(manualDecor) {
    var g = winTable(), vs = g.views, ps = g.params, n = 0;
    try { n = vs.size(); } catch (e) { return; }

    /* 快速指纹：条目数 + 每个条目的 identityHashCode。
     * 没有弹窗的常规状态下窗口表是不变的 → 指纹不变 → 直接返回，省掉整轮扫描。
     * ⚠ 但有 win 项存在时不能跳（要复检内容是否还在），有 dead 项也不能跳（要清）。
     *
     * ⚠ 先比条目数（一次 size()，零成本）：窗口表条目数没变时，绝大多数拍子可以直接返回，
     *   不用算 n 次 identityHashCode（实测每个 3.5μs，4 个窗口一轮 33.6μs × 40 拍/秒）。
     *   只有条目数变了才去算完整指纹 —— 那时才可能真有窗口增删。 */
    var hasWinItem = false;
    for (var wi = 0; wi < reg.length; wi++) {
        var _rw = reg[wi];
        if (_rw.dead || _rw.kind === "win") { hasWinItem = true; break; }
    }
    var _pend = syncWindows._pendingEmpty || 0;
    /* 无窗口且无待处理项：快速返回。窗口表非空时仍要每拍算指纹（数量不变也要识别「同数替换」）；
     * 上次扫描有「内容为空待复查」的窗口时强制复扫（C31：空窗后内容就绪要能发现）。 */
    if (!hasWinItem && n === 0 && n === _lastWinN) return;
    /* 条目数变了（或有 win/dead 项要复检）→ 算完整指纹。
     * 用数组 + join 拼：字符串 += 在窗口多时会产生大量中间字符串（实测 1.55μs/次）。 */
    var fpParts = [String(n)];
    for (var fi = 0; fi < n; fi++) {
        try { fpParts.push(String(java.lang.System.identityHashCode(vs.get(fi)))); } catch (eFp) { fpParts.push("?"); }
    }
    var fp2 = fpParts.join(",");
    if (!manualDecor) {
        if (!hasWinItem && fp2 === _lastWinFp && !_pend) return;
        _lastWinFp = fp2;
        _lastWinN = n;
    }

    /* ① 已知窗口项：还在表里就更新下标，不在了就标死 */
    for (var i = 0; i < reg.length; i++) {
        var r = reg[i];
        if (r.kind !== "win" || r.dead || manualDecor) continue;
        var idx = indexOfView(vs, r.decor);
        if (idx < 0) { markDead(r, "窗口关了"); continue; }
        r.winIdx = idx;
        /* 窗口还在表里、但内容已经只剩占位牌（或干脆没了）→ 这个弹窗实际上已经不可用了。
         * 不判死的话它会一直挂在那里：state 里一条幽灵项，占位牌一直留在那个窗口里。 */
        if (!r.live) {
            if (!r.hosted) {
                var still = contentOf(r.decor);
                if (!still) markDead(r, "窗口内容已没了");
                else { r.cv = still.cv; if (!r.hosting) r.v = still.v; }
            } else {
                /* 托管中的窗口项：确认「承载框还在浮窗里」。
                 * ⚠ 不能用 r.v.isAttachedToWindow() 判：宿主脚本被 forceStop 后视图仍搬在浮窗里，
                 *   浮窗活着 → 它依然 attached（实测僵尸项 att=true），判不出来。
                 * 也不能用窗口 x=-5000 判：正常托管中弹窗窗口同样被移到 -5000。
                 * 正确判据：承载框 wrap 是否还挂在浮窗的 hostArea 下。
                 *   正常托管：wrap 在 hostArea 里（attached）；
                 *   宿主已死 / 被 prune 摘掉：wrap 脱离浮窗 → 孤儿，清掉。
                 * 另外「宿主 Activity 全没了」也是强信号（弹窗依附的 Activity 已销毁）。 */
                /* ⚠ 托管中的窗口项：判据是「wrap 还在不在浮窗的 hostArea 下」。
                 *
                 * 为什么需要这条：弹窗 dismiss 后窗口被 showWin 移到 x=-5000，
                 * **但仍在窗口表里** → indexOfView 返回有效下标 → 上面的「窗口关了」判不死；
                 * attachWinListener 的 detach 也不触发（视图没 detach，只是位置变了）。
                 * 结果就是该项永久残留（实测：state 里挂着 908×418 的幽灵项，
                 * 浮窗里多一个空框，且 currentItem() 可能指向它导致 tap 打错界面）。
                 *
                 * 不能用的判据（都试过，会误杀）：
                 *   ① r.v.isAttachedToWindow() —— 视图搬在浮窗里，浮窗活着它就 attached；
                 *   ② 宿主 Activity 是否存活 —— 弹窗 context 是 ContextThemeWrapper 不是 Activity；
                 *   ③ r.v.getParent()===r.wrap —— layout() 重建视图树时会摘下再加回，那一刻不成立。
                 * 可靠判据：wrap 在不在 hostArea 下。正常托管时 layout() 保证它在；
                 *   被 prune 摘过（或从未成功挂上）时它的 parent 是 null。 */
                /* ⚠ 托管中的窗口项**不做自动判死**（这里踩过坑，别再试）。
                 *
                 * 试过的判据及失败原因：
                 *   ① r.v.isAttachedToWindow() —— 视图搬在浮窗里，浮窗活着它就 attached；
                 *   ② 宿主 Activity 是否存活 —— 弹窗 context 是 ContextThemeWrapper 不是 Activity；
                 *   ③ r.v.getParent()===r.wrap —— layout() 重建视图树时会摘下再加回，那一刻不成立；
                 *   ④ wrap 不在 hostArea 链上 —— layout() 因签名变化 removeAllViews() 时
                 *      wrap 短暂脱离，这一拍就 markDead，prune 摘掉 wrap，下一拍 syncWindows
                 *      又把同一窗口当新弹窗重新登记 → 无限循环，state 里堆幽灵项（实测踩过）。
                 *
                 * 结论：正常关闭走 attachWinListener 的 detach 回调 + indexOfView 判「窗口没了」，
                 *   够用。残留窗口交给 sweepOrphanWins（每 2 秒，判据见那里）。 */
            }
        }
    }

    if (!autoWin && !manualDecor) { syncWindows._pendingEmpty = 0; return; }

    var _pendingEmpty = 0;
    /* ② 新窗口：按视图身份判重（窗口下标会随增删整体漂移，只比下标会把同一个弹窗登记两次） */
    for (var w = 0; w < n; w++) {
        var v = null, p = null;
        try { v = vs.get(w); p = ps.get(w); } catch (e) { continue; }
        if (!v || !p) continue;
        if (manualDecor && !v.equals(manualDecor)) continue;
        var t = p.type;
        /* ⚠ 允许的窗口类型必须包含 TYPE_APPLICATION_OVERLAY(2038)：
         *   AutoJS 的 dialogs.build() 弹的是 **overlay 窗口**，不是 TYPE_APPLICATION(2)，
         *   原来只认 2 和 1000~1002 → AutoJS 的 Dialog 永远扫不到（README 承诺的
         *   「新出现的 Dialog/PopupWindow 会自动搬进来」实际没生效）。
         *   实测：dialogs.build() 打开后窗口表里是 DecorView type=2038，state 里一个新项都没有。
         * 2038 里混着 AutoJS 自己的悬浮球/控制台 → 靠下面的「类名必须是 DecorView/Popup」
         * 和「content 必须有内容视图」两道关筛掉。 */
        if (t !== 2 && t !== 2038 && !(t >= 1000 && t <= 1003)) continue;   // Dialog / Popup / SubPanel / AttachedDialog / Overlay
        var cn = "";
        try { cn = String(v.getClass().getName()); } catch (e) { continue; }
        /* 只认「窗口根」类：DecorView（Dialog / Activity）或 PopupDecorView（PopupWindow）。
         *
         * ⚠ 千万别写成「只认 Popup」—— Dialog 的窗口根类名就是 DecorView，不含 Popup，
         *   那样写会让 **Dialog 永远不被托管**（弹 Dialog 后窗口表里有 type=2 的 DecorView，
         *   但 state 里一个新项都没有）。
         *   排除 AutoJS 自己的空面板/控制台，靠下面「content 必须有内容视图」那一关，不靠类名。 */
        if (cn.indexOf("DecorView") < 0 && cn.indexOf("Popup") < 0) continue;
        if (win && v.equals(win.root)) continue;                     // 自己的浮窗
        if (isActivityDecor(v)) continue;                            // Activity 自己的窗口（类名同样是 DecorView）
        var known = false;
        for (var q = 0; q < reg.length; q++) {
            var rq = reg[q];
            if (rq.kind !== "win" || rq.dead || !rq.decor) continue;
            try { if (rq.decor.equals(v)) { rq.winIdx = w; known = true; break; } } catch (e) { }
        }
        if (known) continue;
        var cc = contentOf(v);
        if (!cc) {
            if (manualDecor) return null;
            /* content 里没有真内容。可能是「内容还没塞进去」（下一拍再看），
             * 也可能是「上一任残留的空壳」（全是占位牌）→ 后者要清掉，否则会永久残留。
             * 判据：content 存在且子视图全是占位牌 → 僵尸空壳，直接移除不登记。 */
            var _cvz = null;
            try { _cvz = v.findViewById(android.R.id.content); } catch (eCV) { }
            if (_cvz) {
                var _cz = countPlaceholders(_cvz);
                if (_cz && _cz.cnt > 0 && _cz.phs === _cz.cnt) {
                    if (dropPlaceholderWin(v, _cvz, "残留空壳")) L("清掉上一任残留的弹窗空壳（content 全是占位牌）");
                    continue;
                }
            }
            _pendingEmpty++;
            continue;                    // 内容还没塞进去，下一拍再看（保留待复查，下一拍强制复扫）
        }
        /* ⚠ 这里**不能**用「尺寸 > 0」当门槛。
         *   宿主 Activity 被我们压到后台之后，它弹的 Dialog 依附于那个 Activity，
         *   **永远不会走 layout** —— Dialog 窗口恒为 0x0（content 子视图也是 0x0），
         *   加尺寸门槛就等于「Dialog 永远不被托管」，点了按钮毫无反应。
         *   尺寸交给 doHost 里的 measureWin() 现量（它对 win 项会强制 measure 一次）。 */
        var _cw = 0, _chh = 0;
        try { _cw = cc.v.getWidth(); _chh = cc.v.getHeight(); } catch (e) { }
        if (_cw <= 0 || _chh <= 0) L("托管弹窗 " + cn.substring(cn.lastIndexOf(".") + 1) + "：尺寸还是 0，交给 measureWin 现量");
        var wSeq = ++seqN;
        var item = {
            kind: "win", a: null, decor: v, cv: cc.cv, v: cc.v, ph: null, winIdx: w,
            name: "W·" + String(v.getClass().getSimpleName()),
            targetId: "win-" + wSeq, gen: 1,
            hosted: false, hosting: false, restoring: false, dead: false,
            wrapOwned: false, hiddenBySelf: false, seq: wSeq
        };
        reg.push(item);
        attachWinListener(item);      // 弹窗一 dismiss 就立刻摘承载框（否则留个空白框慢慢消失）
        if (manualDecor && !(autoWin && transMode)) {
            item.manualWindow = true;
            return item;   // 交回 hostWindow 做预检、期限检查与挂载
        }
        /* 透明托管：弹窗不搬、不藏 —— 它就是屏幕上的真实窗口（宿主 token 有焦点，不会自 dismiss）。
         * live=true 标记：query/tap 直连原窗口 View 树操作（sendTouch 同进程注入）。
         * 搬移模式（旧）在透明转换失败时照旧走。 */
        if (transMode) {
            item.live = true;
            item.hosted = true;       // 让 candidates()/pickCands() 能看到它
            item.hostState = "live";
            if (!folded) {
                folded = true;
                post(function () { try { win.panel.setVisibility(8); updateTitle(); positionCorner(); syncSize(0); } catch (e) { } });
                item.foldedByVh = true;
            }
            for (var tI = 0; tI < reg.length; tI++) {
                var tIt = reg[tI];
                if (tIt.kind === "act" && tIt.translucent && tIt.a && !tIt.dead) {
                    tryLog("弹窗出现→宿主转回不透明", function () { unTransHost(tIt.a, tIt.savedBg); });
                    tIt.translucent = false;
                    tIt.savedBg = null;
                    tIt.unTransByLive = true;   // T12：记录「因 live 弹窗改回不透明」，最后一个相关弹窗关闭后恢复
                }
            }
            L("发现弹窗（live 直连，不搬） " + item.name);
            if (manualDecor) return item;
        } else {
            var pcW = precheck(cc.v);
            if (!pcW.ok) {
                item.blocked = pcW.advice;
                item.blockedFor = akey(cc.v);
                item.hostState = "failed";
                item.hostError = pcW.advice;
                if (item.hidden && item.hiddenBySelf) { try { showWin(w, v, false); } catch (eUnhide) { } item.hidden = false; item.hiddenBySelf = false; }
                L("弹窗预检拒绝（保持原显示，不隐藏不搬运） " + item.name + ": " + pcW.advice);
            } else {
                showWin(w, v, true);
                item.hidden = true;
                item.hiddenBySelf = true;
                L("发现弹窗 " + item.name);
                doHost(item);
            }
        }
    }
    if (!manualDecor) syncWindows._pendingEmpty = _pendingEmpty;
}

/* 弹窗 dismiss 时**立即**摘承载框。
 * 为什么必须挂：不挂就只能靠扫描发现（syncWindows 每拍 + prune），
 * 中间那几十~几百毫秒里，浮窗上还留着一个**空白承载框**，表现为
 * 「点了取消，后面那个空白窗口慢慢才消失」（）。
 * OnAttachStateChangeListener 的 detach 回调跑在 UI 线程，触发即是「窗口已经没了」。
 * ⚠ 回调在 UI 线程：只做「标死 + prune()」（prune 内部是 post 到 UI，排队执行，不会死锁）。 */
function attachWinListener(it) {
    if (!it || !it.decor || it.winLsn) return;
    try {
        it.winLsn = new android.view.View.OnAttachStateChangeListener({
            onViewAttachedToWindow: function (v) { },
            onViewDetachedFromWindow: function (v) {
                if (!it || it.dead) return;
                /* ⚠ 这里只「标死」，不调 prune()：
                 *   本回调跑在 **UI 线程**，而主循环（脚本线程）每拍也在 prune()，
                 *   两个线程同时 splice 同一个 reg 数组会互相踩。
                 *   标死就够了 —— 主循环每 25ms 一次 prune，调用方无感知。 */
                it.dead = true;
                var _otherLive = null;
                for (var _ri = 0; _ri < reg.length; _ri++) {
                    var _rr = reg[_ri];
                    if (_rr && _rr !== it && _rr.kind === "win" && _rr.live && !_rr.dead) { _otherLive = _rr; break; }
                }
                /* T12：折叠归属转交给仍开着的 live 弹窗；只有最后一个相关弹窗关闭才展开；用户主动折叠不碰 */
                if (it.foldedByVh && typeof folded !== "undefined" && folded) {
                    it.foldedByVh = false;
                    if (_otherLive) {
                        _otherLive.foldedByVh = true;
                        L("live 弹窗还有一个未关 → 折叠归属转交: " + _otherLive.name);
                    } else {
                        L("最后一个 live 弹窗已关 → 浮窗自动展开");
                        post(function () {
                            try {
                                folded = false;
                                win.panel.setVisibility(0);
                                updateTitle();
                                positionCorner();
                                layout();
                            } catch (e) { }
                        });
                    }
                }
                /* T12：最后一个 live 弹窗关闭 → 恢复「因弹窗被改回不透明」的宿主透明；原本不透明的宿主不碰 */
                if (!_otherLive) {
                    for (var _ti = 0; _ti < reg.length; _ti++) {
                        var _th = reg[_ti];
                        if (!_th || _th === it || _th.dead || _th.kind !== "act" || !_th.unTransByLive || !_th.a) continue;
                        try {
                            var _tr = transHost(_th.a);
                            if (_tr && _tr.ok) {
                                _th.translucent = true;
                                _th.savedBg = _tr.decorBg || _tr.winBg || null;
                                _th.unTransByLive = false;
                                L("最后一个 live 弹窗已关 → 宿主恢复透明: " + _th.name);
                            } else {
                                L("宿主恢复透明失败（保持标记）: " + _th.name);
                            }
                        } catch (eTr) { L("宿主恢复透明异常: " + eTr); }
                    }
                }
                L("弹窗 dismiss → 待摘除: " + it.name);                L("弹窗 dismiss → 待摘除: " + it.name);
            }
        });
        it.decor.addOnAttachStateChangeListener(it.winLsn);
    } catch (e) {
        it.winLsn = null;
        L("挂弹窗 detach 监听失败: " + e);
    }
}

function isActivityDecor(decor) {
    if (!decor) return false;
    /* ⚠ getDecorView() 实测 0.085ms，是 equals 的 8.5 倍（跨 JNI 取 Window 再取 DecorView）。
     *   这里对每个 act 项都要调一次，在「新窗口」循环里又被每个窗口调一次 → 开销放大。
     *   先用 decor 自己的 identityHashCode 做快速排除：Activity 的 DecorView 不可能等于
     *   当前这个 overlay 窗口的 decor（它们本来就是不同窗口），但为了正确性仍保留 equals 兜底。 */
    var dih = 0;
    try { dih = java.lang.System.identityHashCode(decor); } catch (e0) { }
    for (var i = 0; i < reg.length; i++) {
        var x = reg[i];
        if (x.kind !== "act" || !x.a) continue;
        try {
            var dv = x.a.getWindow().getDecorView();
            /* hash 相同 → 再走 equals 确认（保证语义和原来完全一致）；
             * hash 不同 → 一定是不同对象，跳过 equals。 */
            if (java.lang.System.identityHashCode(dv) === dih && dv.equals(decor)) return true;
        } catch (e) { }
    }
    return false;
}

/* 窗口根视图里的内容视图 */
function contentOf(decor) {
    /* 取窗口里「真正的内容视图」。两条必须遵守的规则：
     *
     * ① 有 android.R.id.content 就**只认它**。里面没有「非占位牌」子视图 → 内容已经被搬进浮窗，
     *    返回 null。绝不能因为 getChildCount()>0 就当成有内容 —— 搬走之后剩下的就是占位牌，
     *    把它当内容会导致已搬走的弹窗被永久重新登记成幽灵项（实测跨服务重启还活着）。
     *
     * ② 只有压根没有 R.id.content 的窗口（PopupWindow / PopupDecorView）才退到子视图里找。
     *    ⚠ 那一支必须跳过 ViewStub：Dialog 的 DecorView 结构是
     *      DecorView → LinearLayout → [ViewStub, FrameLayout(content), ...]，
     *      ViewStub 是个占位控件，不是内容（实测被误当成内容 → 幽灵项去不掉）。
     */
    var isPh = function (x) { try { return x.getTag(TAG_PH) != null; } catch (e) { return false; } };
    var isStub = function (x) { try { return (x instanceof android.view.ViewStub); } catch (e) { return false; } };

    var c = null;
    try { c = decor.findViewById(android.R.id.content); } catch (e) { }
    if (c) {
        var cn = 0;
        try { cn = c.getChildCount(); } catch (e) { }
        for (var i = 0; i < cn; i++) {
            var ch = null;
            try { ch = c.getChildAt(i); } catch (e) { }
            if (ch && !isPh(ch) && !isStub(ch)) return { cv: c, v: ch };
        }
        return null;                    // content 在但没有真内容 → 内容已搬走
    }

    /* 没有 R.id.content：PopupWindow 之类，从 decor 的容器里找第一个非占位、非 stub 的子视图 */
    try {
        if (decor instanceof android.view.ViewGroup) {
            for (var d0 = 0; d0 < decor.getChildCount(); d0++) {
                var d = decor.getChildAt(d0);
                if (!d || !(d instanceof android.view.ViewGroup) || isStub(d)) continue;
                for (var j = 0; j < d.getChildCount(); j++) {
                    var cj = d.getChildAt(j);
                    if (cj && !isPh(cj) && !isStub(cj)) return { cv: d, v: cj };
                }
            }
        }
    } catch (e2) { }
    return null;
}

/* 摘掉死项 + 修正 cur + 让面板重排。
 * ⚠ 归属校验：绝不从原父级摘走 live、从未托管、或已被原窗口接回的视图！ */
function prune() {
    var any = false;
    for (var i = 0; i < reg.length; i++) if (reg[i].dead) { any = true; break; }
    if (!any) return;
    var curIt = (cur >= 0 && cur < reg.length) ? reg[cur] : null;
    var dead = [], keep = [];
    for (var j = 0; j < reg.length; j++) (reg[j].dead ? dead : keep).push(reg[j]);
    reg = keep;
    cur = (curIt && !curIt.dead) ? reg.indexOf(curIt) : (reg.length ? 0 : -1);
    post(function () {
        for (var k = 0; k < dead.length; k++) {
            var it = dead[k];
            var wasOwnedInWrap = !it.live && !!(it.hosted || it.hosting || it.wrapOwned) && !!it.wrap;
            it.hosted = false;
            it.hosting = false;
            /* 界面没了也要摘掉监听器，别让闭包吊着 */
            dropItemListeners(it);
            /* 只有当前视图仍由本项的 wrap 实际承载时，才从 wrap 摘除（绝不动原窗口里的视图） */
            if (wasOwnedInWrap && it.v) {
                try {
                    var vp = it.v.getParent ? it.v.getParent() : null;
                    if (vp && akey(vp) === akey(it.wrap)) {
                        vp.removeView(it.v);
                    }
                } catch (e) { }
            }
            if (it.wrap) {
                try {
                    var wp = it.wrap.getParent ? it.wrap.getParent() : null;
                    if (wp && (!win || !win.hostArea || akey(wp) === akey(win.hostArea))) {
                        wp.removeView(it.wrap);
                    }
                } catch (eW) { }
            }
            if (it.kind === "win" && it.decor && it.hidden && it.hiddenBySelf) {
                showWin(it.winIdx, it.decor, false);
                it.hidden = false;
                it.hiddenBySelf = false;
            }
            /* 僵尸弹窗占位牌清理：仅在有本项占位或确认为自己放的占位且窗口已不在窗口表时才清 */
            if (it.kind === "win" && it.cv && !it.live && wasOwnedInWrap) {
                try {
                    var _g = winTable();
                    var _alive = it.decor ? (indexOfView(_g.views, it.decor) >= 0) : false;
                    if (!_alive) { cleanPlaceholders(it.cv); }
                } catch (eZw) { L("清僵尸弹窗占位牌失败: " + eZw); }
            }
            if (it.decor) {
                try { var _hk = winKey(it.decor, it.winIdx); if (hiddenWins[_hk]) { hiddenWins[_hk] = null; delete hiddenWins[_hk]; } } catch (eH) { }
            }
        }
        layout();
    });
}

function sync() {
    try {
        syncActivities();
        syncWindows();
        prune();
    } catch (e) { L("同步失败: " + e); }
}

/* ================= 4. 搬运 / 还原 ================= */
function hostedItems() {
    var a = [];
    for (var i = 0; i < reg.length; i++) {
        var x = reg[i];
        if (x.hosted && !x.dead && x.v && !x.live) a.push(x);   // live 弹窗不进浮窗排布（它留在屏幕上）
    }
    return a;
}
function currentItem() {
    if (cur >= 0 && cur < reg.length && reg[cur].hosted && !reg[cur].dead) return reg[cur];
    var h = hostedItems();
    return h.length ? h[h.length - 1] : null;
}
/* 顶层操作目标：live 直连弹窗是真实屏幕顶层（未搬进浮窗），默认 query/tap/setText 应优先它；
 * 没有 live 项时退回 currentItem。state.current 仍保留旧语义（测试/旧字段契约）。 */
function topItem() {
    for (var _li = reg.length - 1; _li >= 0; _li--) {
        var _lx = reg[_li];
        if (_lx && !_lx.dead && _lx.live && _lx.kind === "win" && _lx.hosted) return _lx;
    }
    return currentItem();
}
/* 找界面项：支持 name、file、targetId，给出多个条件时必须**同时满足**（AND）。
 * 同路径多实例若没有 targetId 消歧，禁止擅自取第 1 项，返回 null / 歧义错误。 */
function matchItems(name, file, targetId, opts) {
    var nm = str(name), fk = file ? normPath(file) : "", tid = str(targetId);
    var filterHosted = !!(opts && opts.requireHosted);
    var allowLive = !(opts && opts.allowLive === false);
    var kindFilter = (opts && opts.kind) ? String(opts.kind) : "";
    var out = [];
    for (var i = 0; i < reg.length; i++) {
        var x = reg[i];
        if (!x || x.dead) continue;
        if (kindFilter && x.kind !== kindFilter) continue;
        if (filterHosted && !x.hosted) continue;
        if (!allowLive && x.live) continue;
        if (tid && str(x.targetId) !== tid) continue;
        if (nm && str(x.name).indexOf(nm) < 0) continue;
        if (fk) {
            if (!x.file || normPath(x.file) !== fk) continue;
        }
        out.push(x);
    }
    return out;
}
function findItem(name, file, targetId) {
    var nm = str(name), fk = file ? normPath(file) : "", tid = str(targetId);
    if (!nm && !fk && !tid) return currentItem();
    var cands = matchItems(nm, fk, tid);
    if (!cands.length) return null;
    if (tid) return cands[0];
    if (cands.length === 1) return cands[0];
    /* 有多个匹配时：若按 name 且刚好只有一个精确相等，取之；否则（含同 file 多实例）拒绝猜测，需传 targetId */
    if (nm) {
        var exactName = [];
        for (var i = 0; i < cands.length; i++) {
            if (str(cands[i].name) === nm) exactName.push(cands[i]);
        }
        if (exactName.length === 1) return exactName[0];
    }
    return null;
}
function listItems() {
    var a = [];
    for (var i = 0; i < reg.length; i++) {
        var x = reg[i];
        if (x.dead) continue;
        /* 带上文件名：多个脚本同名（都是 ScriptExecuteActivity）时，光看名字分不清谁是谁 */
        var tag = x.name;
        if (x.file) {
            var parts = String(x.file).split("/");
            tag += "(" + parts[parts.length - 1] + ")";
        }
        a.push(tag + (x.hosted ? "*" : ""));
    }
    return a.length ? a.join(", ") : "（一个都没有）";
}

/* 窗口项的真实尺寸：show() 出来还没走 layout，getWidth() 全是 0，必须现量。
 * 量的是窗口根视图（内容视图在窗口里是 MATCH_PARENT，量根就是它在窗口里的真实尺寸）。
 * 直接拿屏幕高兜底会把 918×269 的小弹窗撑成 918×2125（旧版"对话框被拉长"就是这个）。 */
function measureWin(decor) {
    try {
        var MS = android.view.View.MeasureSpec;
        var _ms = screenSize();
        var aw = _ms.w, ah = Math.round(_ms.h * 0.98);
        /* 一次 winTable() 就够：原来连调两次（第二次只是取 params），白走一遍函数。 */
        var lp = null;
        var _g = winTable();
        var i = indexOfView(_g.views, decor);
        if (i >= 0) lp = _g.params.get(i);
        var w = (lp && lp.width > 0) ? lp.width : 0;
        var h = (lp && lp.height > 0) ? lp.height : 0;
        if (!w || !h) {
            decor.measure(MS.makeMeasureSpec(aw, MS.AT_MOST), MS.makeMeasureSpec(ah, MS.AT_MOST));
            var mw = decor.getMeasuredWidth(), mh = decor.getMeasuredHeight();
            if (!w) w = (lp && lp.width === -1) ? aw : (mw || aw);
            if (!h) h = (lp && lp.height === -1) ? ah : (mh || 0);
        }
        if (w > 0 && h > 0) return { w: w, h: h };
    } catch (e) { L("量弹窗尺寸失败: " + e); }
    return null;
}

/* 清掉 content 里所有占位牌（按 TAG_PH 标记认，不依赖 item.ph 引用）。
 * ⚠ 必须按标记清：服务重启后 reg 是重建的，item.ph 是 null ——
 *   靠 item.ph 去 removeView 只能清掉「本任服务自己加的那一个」，
 *   上一任留下的占位牌会一直堆在 content 里（会累积，还原后界面被占位牌盖住）。 */
/* 数一个 content 里有多少子视图、其中多少是占位牌。
 * cleanZombieWins 和 sweepOrphanWins 各写了一遍同样的双层循环。
 * 返回 { cnt, phs }，取不到返回 null。 */
function countPlaceholders(cv) {
    if (!cv) return null;
    var cnt = 0, phs = 0;
    try {
        cnt = cv.getChildCount();
        for (var k = 0; k < cnt; k++) {
            try { if (cv.getChildAt(k).getTag(TAG_PH) != null) phs++; } catch (e) { }
        }
    } catch (e) { return null; }
    return { cnt: cnt, phs: phs };
}

/* 摘掉一个「content 全是占位牌」的窗口：清占位牌 + removeViewImmediate。
 * 两个清理函数（启动时跑一次 / 运行期每 2 秒）共用这段。返回 true = 真移除了。 */
/* 遍历窗口表里「可能是弹窗」的窗口，对每个调 visit(v, cv)。
 *
 * cleanZombieWins 和 sweepOrphanWins 原本各写一遍同样的遍历 + 三道筛选
 * （type=2038 / 类名含 DecorView / 有 R.id.content），只有中间判据不同。
 * 倒序遍历：visit 里可能 removeViewImmediate，正序会漏掉后面的项。 */
function eachPopupWin(visit) {
    try {
        var g = winTable(), vs = g.views, ps = g.params;
        var total = vs.size();
        for (var i = total - 1; i >= 0; i--) {
            var v = null, p = null;
            try { v = vs.get(i); p = ps.get(i); } catch (e) { continue; }
            if (!v || !p) continue;
            if (p.type !== 2038) continue;
            var cn = "";
            try { cn = String(v.getClass().getName()); } catch (e) { continue; }
            if (cn.indexOf("DecorView") < 0) continue;
            var cv = null;
            try { cv = v.findViewById(android.R.id.content); } catch (e) { }
            if (!cv) continue;
            try { visit(v, cv); } catch (eV) { }
        }
    } catch (e) { }
}

/* 在 UI 线程上跑 fn 并同步拿结果。
 *
 * ⚠ 关键是「已在 UI 线程就直接执行」：两个调用方线程不同 ——
 *   cleanZombieWins 在 post() 里（UI 线程）、sweepOrphanWins 在主循环（脚本线程）。
 *   如果无脑用 onUiSync，UI 线程那个会「自己等自己」必然超时
 *   （实测：cleanZombieWins 从来没成功清过任何窗口，日志里一条都没有）。 */
function runOnUi(fn, ms, reqCtx) {
    var onUi = false;
    try { onUi = (android.os.Looper.myLooper() === android.os.Looper.getMainLooper()); } catch (e) { }
    if (onUi) { try { return fn(); } catch (e) { return undefined; } }
    try { return onUiSync(fn, ms || 3000, reqCtx); } catch (e2) { return undefined; }
}

function dropPlaceholderWin(v, cv, label) {
    /* ⚠ removeViewImmediate 是视图操作，必须在 UI 线程：
     *   在脚本线程直接调会抛 CalledFromWrongThreadException
     *   （实测孤儿窗口因此永远清不掉）。 */
    var r = runOnUi(function () {
        try { cleanPlaceholders(cv); } catch (e) { }
        /* ⚠ 先判 attached：视图已经脱离窗口管理器时调 removeViewImmediate 会抛
         *   IllegalArgumentException: View not attached to window manager
         *   （实测让「清残留空壳」那步完全失效，空壳没清掉就被重新登记，累积成幽灵项）。
         *   不 attached 说明它本来就不在窗口里了，清掉占位牌就够了。 */
        var _att = true;
        try { _att = v.isAttachedToWindow(); } catch (eA) { _att = true; }
        if (!_att) return true;
        try {
            var wm = context.getSystemService(android.content.Context.WINDOW_SERVICE);
            wm.removeViewImmediate(v);
            return true;
        } catch (e) {
            /* not attached 的竞态兜底：当作已移除（视图确实不在窗口里了） */
            if (String(e).indexOf("not attached") >= 0) return true;
            L("移除窗口失败（" + (label || "?") + "）: " + e);
            return false;
        }
    }, 3000);
    if (r === undefined) L("移除窗口超时（" + (label || "?") + "）");
    return r === true;
}

function cleanPlaceholders(cv) {
    if (!cv) return 0;
    var n = 0;
    try {
        for (var i = cv.getChildCount() - 1; i >= 0; i--) {
            var c = cv.getChildAt(i);
            var t = null;
            try { t = c.getTag(TAG_PH); } catch (e) { }
            if (t != null) { cv.removeView(c); n++; }
        }
    } catch (e) { }
    return n;
}

function makePlaceholder() {
    var tv = new android.widget.TextView(context);
    tv.setText("视图已托管到浮窗\n（浮窗点 ⟲ 可放回）");
    tv.setGravity(android.view.Gravity.CENTER);
    tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12);
    tv.setTextColor(i32(0xff888888));
    tv.setTag(TAG_PH, java.lang.Boolean.TRUE);
    return tv;
}

/* 在 ActivityThread.mActivities 里找指定 Activity 的 ClientRecord。
 * 找不到（或反射失败）返回 null。
 * ⚠ 用 akey 比，别用 ===：Rhino 每次反射 get() 出来的是新代理，=== 会判成不同对象。 */
function findActRecord(a) {
    if (!a) return null;
    try {
        var m = activityRecords();
        if (!m) return null;
        var it = m.values().iterator();
        while (it.hasNext()) {
            var rec = it.next();
            var x = null;
            try { x = recActivity(rec); } catch (e) { continue; }
            if (akey(x) === akey(a)) return rec;
        }
    } catch (e) { }
    return null;
}
/* 读 ClientRecord 上的布尔字段（paused / stopped）。
 * readRecFlag 返回 true/false，读取失败时返回 null（未知状态，不得当作已死）。
 * recFlag 保留向后兼容（未知返回 true），仅限 isActForeground / waitActStopped 使用。 */
function readRecFlag(rec, name) {
    if (!rec) return null;
    try {
        var f = rec.getClass().getDeclaredField(name);
        f.setAccessible(true);
        var val = f.get(rec);
        if (val === null || val === undefined) return null;
        return !!val;
    } catch (e) { return null; }
}
function recFlag(rec, name) {
    var v = readRecFlag(rec, name);
    return v === null ? true : v;
}

/* Activity 现在是不是在前台（已 resumed）？读 ActivityThread 记录里的 paused/stopped，不靠无障碍。 */
function isActForeground(a) {
    var rec = findActRecord(a);
    if (!rec) return false;
    return readRecFlag(rec, "paused") === false && readRecFlag(rec, "stopped") === false;
}

/* 等 Activity 真的 stopped（= 已经不在屏幕上了）。超时返回 false，不影响后续流程。 */
function waitActStopped(a, ms) {
    var t0 = Date.now();
    while (Date.now() - t0 < (ms || 600)) {
        var rec = findActRecord(a);
        if (rec && readRecFlag(rec, "stopped") === true) return true;
        sleep(20);
    }
    return false;
}

/* 搬一个界面进浮窗。同步部分只做只读判断（预检扫树），所有视图操作在 UI 线程做。 */
/* 等托管完成。host 和 launch 原本各写一遍「waitFor(hosted) → 超时后复核托管区内容」，
 * 只有时长和日志标签不同。
 *
 * ⚠ 时长不能太短：大树界面（实测 1600+ 节点）光 layout() 就要 1.4 秒，加上 doHost 里
 *   等宿主 stopped（最长 700ms）+ post 到 UI 队列，2 秒在低端机上必然超时 →
 *   返回假阴性（state 里其实 hosted=1）。
 * ⚠ 超时必须复核：doHost 的 post 可能刚跑完一半，标记还没置位但内容已进托管区。
 * 返回 true = 已托管（含复核补正）。 */
/* 核验单项目标是否真正挂载到本浮窗：v → 自己的 wrap → win.hostArea（及锚点）。
 * 绝不因为托管区里有其他页面（如 A 已托管）就判定 B 挂载成功。 */
/* 脚本线程可能恰好读到重建中的空 hostArea。交给 UI 队列复核，超时由 exec 回错，保留原托管状态。 */
function verifyStableMount(it, reqCtx) {
    var epoch = layoutEpoch;
    if (!layoutBusy) {
        var mounted = verifyItemMounted(it);
        if (!layoutBusy && epoch === layoutEpoch) return mounted;
    }
    return onUiSync(function () { return verifyItemMounted(it); }, 4000, reqCtx);
}
function verifyItemMounted(it) {
    if (!it || it.dead || it.restoring || it.live || !it.v || !it.wrap) return false;
    if (!win || !win.hostArea) return false;
    try {
        var vp = it.v.getParent ? it.v.getParent() : null;
        if (!vp || akey(vp) !== akey(it.wrap)) return false;
        var wp = it.wrap.getParent ? it.wrap.getParent() : null;
        if (!wp || akey(wp) !== akey(win.hostArea)) return false;
        if (it.cv && it.cv.getTag) {
            var held = it.cv.getTag(TAG_HELD);
            if (!held || akey(held) !== akey(it.v)) return false;
        }
        return true;
    } catch (e) { return false; }
}

function saveItemSnapshot(item, v) {
    if (!item || !v || item.origSnapshot) return;
    var parent = null, idx = -1;
    try { parent = v.getParent ? v.getParent() : null; } catch (e0) { }
    if (!parent) parent = item.cv || null;
    if (parent && parent.getChildCount) {
        try {
            var vid = akey(v);
            var cnt = parent.getChildCount();
            for (var i = 0; i < cnt; i++) {
                var ch = parent.getChildAt(i);
                if (ch && akey(ch) === vid) { idx = i; break; }
            }
        } catch (e1) { }
    }
    var lp = null, sx = 1, sy = 1, px = 0, py = 0, va = 1;
    try { lp = v.getLayoutParams ? v.getLayoutParams() : null; } catch (e2) { }
    try { if (v.getScaleX) sx = v.getScaleX(); } catch (e3) { }
    try { if (v.getScaleY) sy = v.getScaleY(); } catch (e4) { }
    try { if (v.getPivotX) px = v.getPivotX(); } catch (e5) { }
    try { if (v.getPivotY) py = v.getPivotY(); } catch (e6) { }
    try { if (v.getAlpha) va = v.getAlpha(); } catch (e7) { }
    item.savedLp = lp;
    item.origSnapshot = {
        parent: parent,
        index: idx >= 0 ? idx : 0,
        lp: lp,
        scaleX: sx, scaleY: sy,
        pivotX: px, pivotY: py,
        alpha: va
    };
}

function addViewAtSafe(parent, v, index, lp) {
    if (lp && v.setLayoutParams) {
        try { v.setLayoutParams(lp); } catch (eLp) { }
    }
    var cnt = 0;
    try { cnt = parent.getChildCount ? parent.getChildCount() : 0; } catch (eC) { }
    var targetIdx = (typeof index === "number" && index >= 0) ? Math.min(index, cnt) : cnt;
    try {
        if (parent.addView.length >= 2) parent.addView(v, targetIdx);
        else parent.addView(v);
        return true;
    } catch (e1) {
        try {
            if (v.setLayoutParams) v.setLayoutParams(new android.widget.FrameLayout.LayoutParams(-1, -1));
            parent.addView(v);
            return true;
        } catch (e2) { return false; }
    }
}

function rollbackItemHost(item, why) {
    if (!item) return;
    var doRb = function () {
        var snap = item.origSnapshot;
        var v = item.v;
        try { dropItemListeners(item); } catch (eL) { }
        if (v && snap && snap.parent) {
            try {
                var curP = v.getParent ? v.getParent() : null;
                if (curP && akey(curP) !== akey(snap.parent)) {
                    if (item.wrap && akey(curP) === akey(item.wrap)) {
                        curP.removeView(v);
                    }
                }
                if (!v.getParent || !v.getParent()) {
                    if (item.cv) cleanPlaceholders(item.cv);
                    if (v.setScaleX) v.setScaleX(snap.scaleX);
                    if (v.setScaleY) v.setScaleY(snap.scaleY);
                    if (v.setPivotX) v.setPivotX(snap.pivotX);
                    if (v.setPivotY) v.setPivotY(snap.pivotY);
                    if (v.setAlpha && snap.alpha !== undefined) v.setAlpha(snap.alpha);
                    if (addViewAtSafe(snap.parent, v, snap.index, snap.lp)) {
                        if (item.cv && item.cv.setTag) item.cv.setTag(TAG_HELD, null);
                        item.ph = null;
                        item.origSnapshot = null;
                    }
                } else if (akey(v.getParent()) === akey(snap.parent)) {
                    if (item.cv) { cleanPlaceholders(item.cv); item.cv.setTag(TAG_HELD, null); }
                    item.ph = null;
                    item.origSnapshot = null;
                }
            } catch (eV) { L("回滚视图失败 " + item.name + ": " + eV); }
        }
        if (item.wrap) {
            try {
                var wp = item.wrap.getParent ? item.wrap.getParent() : null;
                if (wp && win && win.hostArea && akey(wp) === akey(win.hostArea)) wp.removeView(item.wrap);
            } catch (eW) { }
        }
        if (item.kind === "act" && item.translucent && item.a && !item.dead) {
            try { unTransHost(item.a, item.savedBg); } catch (eT) { }
            item.translucent = false;
            item.savedBg = null;
        }
        if (item.kind === "act" && item.alphaModifiedBySelf && item.a && !item.dead) {
            try { setActAlpha(item.a, item.savedAlpha > 0 ? item.savedAlpha : 1); } catch (eA) { }
            item.alphaModifiedBySelf = false;
        }
        if (item.kind === "act" && item.movedBackBySelf && item.a && !item.dead) {
            try { bringToFront(item.a); } catch (eBf) { }
            item.movedBackBySelf = false;
        }
        if (item.kind === "win" && item.decor && item.hidden && item.hiddenBySelf) {
            var _rbw = null;
            try { _rbw = applyShowWin(item.winIdx, item.decor, false); } catch (eSw) { _rbw = { ok: false, err: String(eSw) }; }
            if (_rbw && _rbw.ok) { item.hidden = false; item.hiddenBySelf = false; }   // 失败则保留隐藏状态，供 restore 重试
        }
        item.hosted = false;
        item.hosting = false;
        item.restoring = false;
        item.wrapOwned = false;
        item.hostState = "failed";
        item.hostError = why || "托管失败";
        try { layout(false); } catch (eLay) { }
    };
    if (typeof runOnUi === "function") runOnUi(doRb, 2000);
    else doRb();
}

function awaitHosted(it, ms, tag, reqCtx) {
    if (!it) return false;
    var waitMs = ms || 5000;
    if (reqCtx) waitMs = Math.min(waitMs, Math.max(0, reqRemainingMs(reqCtx)));
    if (waitMs > 0) {
        waitFor(function () {
            if (reqCtx && isReqExpired(reqCtx)) return true;
            return !it.hosting && (it.hosted || it.hostState === "failed" || it.dead);
        }, waitMs, 20);
    }
    return !!(it.hosted && verifyStableMount(it, reqCtx));
}

function doHost(item, opts) {
    opts = opts || {};
    var reqCtx = opts.reqCtx || null;
    var forceOnce = (opts.force === true);
    if (!item || item.dead || item.hosted || item.hosting || item.restoring || item.live) return false;
    if (reqCtx && isReqExpired(reqCtx)) {
        item.hostState = "failed";
        item.hostError = "请求已过期或已取消";
        return false;
    }
    var v = item.v || (item.cv && item.cv.getChildCount && item.cv.getChildCount() > 0 ? item.cv.getChildAt(0) : null);
    if (!v) {
        L("没内容视图，放弃: " + item.name);
        item.hostState = "failed";
        item.hostError = "没有内容视图";
        return false;
    }
    item.v = v;
    var pc = precheck(v);
    if (!pc.ok && !forceOnce) {
        item.blocked = pc.advice;
        item.blockedFor = akey(v);
        item.hostState = "failed";
        item.hostError = pc.advice;
        L("拒绝搬 " + item.name + "：" + pc.advice);
        return false;
    }
    item.blocked = null;
    item.blockedFor = akey(v);
    var opGen = (item.opGen || 0) + 1;
    item.opGen = opGen;
    item.hosting = true;
    item.hostState = "hosting";
    item.hostError = null;

    if (item.kind === "act" && hideHost && item.a) {
        try {
            var _lpS = item.a.getWindow().getAttributes();
            item.savedAlpha = (_lpS.alpha === 0 ? 1 : _lpS.alpha);
        } catch (eS) { item.savedAlpha = 1; }
        var _wasFg = isActForeground(item.a);
        var th = null;
        if (transMode) { try { th = transHost(item.a); } catch (eTh) { th = null; } }
        if (th && th.ok) {
            item.translucent = true;
            item.savedBg = th.decorBg || th.winBg || null;
        } else {
            var _movedOk = false;
            try { var _mvOk = item.a.moveTaskToBack(true); if (_mvOk === false) throw new Error("moveTaskToBack 返回 false"); _movedOk = true; item.movedBackBySelf = true; } catch (eMv) { _movedOk = false; }
            if (!_movedOk) {
                /* T07：隐藏阶段失败（透明转换失败且压后台抛错）不得静默继续托管 —— 明确失败并回滚 */
                var _hideErr = "隐藏宿主失败（" + (transMode ? "透明转换与压后台" : "压后台") + "均失败）";
                L(_hideErr + ": " + item.name);
                rollbackItemHost(item, _hideErr);
                return false;
            }
            if (_wasFg) waitActStopped(item.a, 700);
        }
    }

    post(function () {
        try {
            if (item.dead || item.restoring || item.opGen !== opGen || (reqCtx && isReqExpired(reqCtx))) {
                rollbackItemHost(item, "托管取消或已过期");
                return;
            }
            if (item.kind === "win") {
                if (item.manualWindow && !item.hiddenBySelf) {
                    var hidden = applyShowWin(item.winIdx, item.decor, true);
                    if (hidden.skipped) throw new Error("待托管窗口已关闭或缺少参数");
                    item.hidden = item.hiddenBySelf = true;
                    if (!hidden.ok) throw new Error("隐藏弹窗失败: " + hidden.err);
                }
                var m = measureWin(item.decor);
                if (m) { item.vw = m.w; item.vh = m.h; }
            } else {
                var cw = 0, ch = 0;
                try { cw = item.cv.getWidth(); ch = item.cv.getHeight(); } catch (e) { }
                if (cw > 0 && ch > 0) { item.vw = cw; item.vh = ch; }
            }
            if (!(item.vw > 0) || !(item.vh > 0)) {
                var w0 = 0, h0 = 0;
                try { w0 = v.getWidth(); h0 = v.getHeight(); } catch (e) { }
                var _ds = screenSize();
                item.vw = w0 > 0 ? w0 : _ds.w;
                item.vh = h0 > 0 ? h0 : Math.round(_ds.h * 0.9);
            }

            /* 在第一次修改任何视图/属性前保存完整快照 */
            saveItemSnapshot(item, v);

            /* 摘视图并搬进承载框 */
            var p0 = v.getParent ? v.getParent() : null;
            if (p0 && item.wrap && akey(p0) !== akey(item.wrap)) {
                p0.removeView(v);
            } else if (p0 && !item.wrap) {
                p0.removeView(v);
            }
            if (!item.wrap) {
                item.wrap = new android.widget.FrameLayout(context);
                if (item.wrap.setClipChildren) item.wrap.setClipChildren(false);
            } else {
                item.wrap.removeAllViews();
            }
            if (pc.owners) { injectOwners(item.wrap, item.a); injectOwners(v, item.a); }
            item.wrap.addView(v, new android.widget.FrameLayout.LayoutParams(item.vw, item.vh));

            setWinFocus(false);
            watchFocus(item);
            watchTouch(item);

            if (item.cv) {
                item.cv.setTag(TAG_HELD, v);
                cleanPlaceholders(item.cv);
                if (!item.ph) item.ph = makePlaceholder();
                if (!item.ph.getParent || !item.ph.getParent()) {
                    item.cv.addView(item.ph, new android.widget.FrameLayout.LayoutParams(-1, -1));
                }
            }

            if (folded) {
                folded = false;
                try { win.panel.setVisibility(0); } catch (eF) { }
            }
            /* 用临时挂载项参与 layout，只有 layout + verifyItemMounted 都成功才提交 hosted=true */
            var layOk = layout(false, item);
            if (!layOk || !verifyItemMounted(item)) {
                rollbackItemHost(item, "布局或挂载校验未通过");
                return;
            }
            item.hosted = true;
            item.hosting = false;
            item.hostState = "hosted";
            item.everHosted = true;
            item.wrapOwned = true;
            try { restoreOneAlpha(item); } catch (eA) { L("托管后复原 alpha 失败: " + eA); }
            silentUntil = 0;
            silentTargetFk = "";
            var idx = reg.indexOf(item);
            if (idx >= 0) cur = idx;
            L("已托管 " + item.name + "  " + item.vw + "×" + item.vh);
        } catch (e) {
            L("搬运失败 " + item.name + ": " + e);
            rollbackItemHost(item, String(e));
        }
    });
    return true;
}

function doUnhost(item, reqCtx) {
    if (!item || !item.hosted) return { ok: false, err: "目标未托管" };
    if (item.live) return { ok: false, err: "live 直连窗口不能 unhost" };
    item._restoredFront = false;
    if (reqCtx && isReqExpired(reqCtx)) return { ok: false, err: "请求已过期或已取消（未执行还原）" };
    item.restoring = true;
    item.hostState = "restoring";
    var res = runOnUi(function () {
        try {
            if (reqCtx && isReqExpired(reqCtx)) {
                item.restoring = false;
                item.hostState = "failed";
                return { ok: false, err: "请求已过期或已取消（未执行还原）" };
            }
            var snap = item.origSnapshot;
            var targetParent = (snap && snap.parent) ? snap.parent : item.cv;
            var targetIndex = (snap && typeof snap.index === "number") ? snap.index : 0;
            var targetLp = (snap && snap.lp !== undefined) ? snap.lp : item.savedLp;

            /* T07：窗口还原（x/alpha/flags）必须先确认成功；失败保留 hiddenBySelf 可重试，别清状态假报成功 */
            if (item.kind === "win" && item.decor && item.hidden && item.hiddenBySelf) {
                var _wRes = null;
                try { _wRes = applyShowWin(item.winIdx, item.decor, false); } catch (eWr) { _wRes = { ok: false, err: String(eWr) }; }
                if (!_wRes || !_wRes.ok) {
                    item.restoring = false;
                    item.hostState = "failed";
                    item.hostError = "恢复窗口参数失败";
                    return { ok: false, err: "恢复窗口参数失败（" + ((_wRes && _wRes.err) || "未知") + "），已保留隐藏状态可重试" };
                }
            }

            /* 防止覆盖原父级已经装入的新内容 */
            if (targetParent && targetParent.getChildCount && item.v) {
                var heldNow = null;
                try { heldNow = targetParent.getTag ? targetParent.getTag(TAG_HELD) : null; } catch (eT) { }
                var hasForeign = false;
                var cnt0 = targetParent.getChildCount();
                for (var ci = 0; ci < cnt0; ci++) {
                    var ch = targetParent.getChildAt(ci);
                    if (!ch) continue;
                    var isPh = false;
                    try { isPh = (ch.getTag && ch.getTag(TAG_PH) != null); } catch (ePh) { }
                    if (!isPh && akey(ch) !== akey(item.v)) { hasForeign = true; break; }
                }
                if (hasForeign && (!heldNow || akey(heldNow) !== akey(item.v))) {
                    item.restoring = false;
                    item.hostState = "failed";
                    return { ok: false, err: "原父容器已有新内容且锚点不匹配，拒绝覆盖" };
                }
            }

            tryLog("还原时复位缩放", function () {
                if (item.v.setScaleX) item.v.setScaleX(snap ? snap.scaleX : 1);
                if (item.v.setScaleY) item.v.setScaleY(snap ? snap.scaleY : 1);
                if (item.v.setPivotX) item.v.setPivotX(snap ? snap.pivotX : 0);
                if (item.v.setPivotY) item.v.setPivotY(snap ? snap.pivotY : 0);
                if (snap && snap.alpha !== undefined && item.v.setAlpha) item.v.setAlpha(snap.alpha);
            });
            dropItemListeners(item);

            if (item.v && item.v.getParent) {
                var p = item.v.getParent();
                if (p && (!targetParent || akey(p) !== akey(targetParent))) {
                    if (!item.wrap || akey(p) === akey(item.wrap)) {
                        p.removeView(item.v);
                    }
                }
            }
            if (item.wrap && item.wrap.removeAllViews) {
                try { item.wrap.removeAllViews(); } catch (eW) { }
            }

            if (targetParent) {
                /* 先记录占位牌列表（放回成功后再清除，失败时必须保留锚点和占位牌以便重试） */
                var phList = [];
                if (targetParent.getChildCount) {
                    for (var pi = targetParent.getChildCount() - 1; pi >= 0; pi--) {
                        var pc = targetParent.getChildAt(pi);
                        try { if (pc && pc.getTag && pc.getTag(TAG_PH) != null) phList.push(pc); } catch (eP) { }
                    }
                    for (var pr = 0; pr < phList.length; pr++) {
                        try { targetParent.removeView(phList[pr]); } catch (eR) { }
                    }
                }
                var added = true;
                var curVParent = item.v.getParent ? item.v.getParent() : null;
                if (!curVParent || akey(curVParent) !== akey(targetParent)) {
                    added = addViewAtSafe(targetParent, item.v, targetIndex, targetLp);
                }
                var verifiedBack = added && (!item.v.getParent || akey(item.v.getParent()) === akey(targetParent));
                if (!verifiedBack) {
                    /* addView 失败：恢复占位牌、保留 TAG_HELD / origSnapshot / savedLp，并保住 item.v 引用不丢失 */
                    for (var pb = 0; pb < phList.length; pb++) {
                        try { targetParent.addView(phList[pb]); } catch (ePb) { }
                    }
                    if (item.wrap && (!item.v.getParent || !item.v.getParent())) {
                        try {
                            item.wrap.addView(item.v, new android.widget.FrameLayout.LayoutParams(item.vw || -1, item.vh || -1));
                        } catch (eRew) { }
                    }
                    item.hosted = !!(item.wrap && item.v.getParent && akey(item.v.getParent()) === akey(item.wrap));
                    item.restoring = false;
                    item.hostState = "failed";
                    item.hostError = "放回原窗口 addView 失败";
                    return { ok: false, err: "放回原窗口失败（已保留锚点与引用，可重试）" };
                }
                item.ph = null;
                try { if (targetParent.setTag) targetParent.setTag(TAG_HELD, null); } catch (eTag) { }
                item.origSnapshot = null;
                item.savedLp = null;
            }

            if (item.wrap && item.wrap.getParent) {
                try {
                    var wp = item.wrap.getParent();
                    if (wp && win && win.hostArea && akey(wp) === akey(win.hostArea)) wp.removeView(item.wrap);
                } catch (eWp) { }
            }
            try { if (win && win.disableFocus) win.disableFocus(); } catch (e) { }
            winFocused = false;
            if (item.kind === "act" && item.translucent && item.a && !item.dead) {
                tryLog("还原转回不透明", function () { unTransHost(item.a, item.savedBg); });
                item.translucent = false;
                item.savedBg = null;
            }
            if (item.kind === "win" && item.decor && item.hidden && item.hiddenBySelf) {
                /* 窗口参数已在 UI 任务开头确认还原成功，这里只清标记 */
                item.hidden = false;
                item.hiddenBySelf = false;
            }
            item.hosted = false;
            item.restoring = false;
            item.wrapOwned = false;
            item.hostState = "idle";
            item.hostError = null;
            /* P1-2：还原成功后恢复本服务改过的宿主 alpha/前台，并清标记（不重复拉无关界面） */
            if (item.kind === "act" && item.a && !item.dead) {
                if (item.alphaModifiedBySelf) {
                    try { setActAlpha(item.a, item.savedAlpha > 0 ? item.savedAlpha : 1); } catch (eUa) { }
                    item.alphaModifiedBySelf = false;
                }
                if (item.movedBackBySelf) {
                    try { bringToFront(item.a); item._restoredFront = true; } catch (eUb) { }
                    item.movedBackBySelf = false;
                }
            }
            layout(false);
            return { ok: true };
        } catch (e) {
            L("还原失败: " + e);
            item.restoring = false;
            item.hostState = "failed";
            item.hostError = String(e);
            try { if (item.v && item.wrap && item.v.getParent && akey(item.v.getParent()) === akey(item.wrap)) item.hosted = true; } catch (eRb) { }
            return { ok: false, err: String(e) };
        }
    }, 3000, reqCtx);
    if (!res || res.ok !== true) {
        item.restoring = false;
        return res || { ok: false, err: "UI 线程还原超时或失败" };
    }
    return res;
}

/* showHost：还原后是否把本服务实际改过的宿主拉回前台。
 * ⚠ 绝不处理从未被本服务托管/隐藏/改透明的无关界面 B。 */
function restoreAll(showHost, reqCtx) {
    silentUntil = 0;
    silentTargetFk = "";
    var restored = 0, failed = 0, errs = [];
    var touchedActs = [];
    for (var i = 0; i < reg.length; i++) {
        var _r = reg[i];
        if (!_r || _r.dead) continue;
        var touched = !!(_r.hosted || _r.translucent || _r.hiddenBySelf || _r.alphaModifiedBySelf || _r.movedBackBySelf);
        if (!touched) continue;
        if (reqCtx && isReqExpired(reqCtx)) { failed++; errs.push(_r.name + ": 请求已过期或已取消，还原中止"); break; }
        try { renewLease(true, Date.now() + 8000, "restore"); } catch (eRs) { }
        if (_r.hosted && !_r.live) {
            var uRes = doUnhost(_r, reqCtx);
            if (uRes && uRes.ok) {
                restored++;
                if (_r.kind === "act" && _r.a) touchedActs.push(_r);
            } else {
                failed++;
                errs.push(_r.name + ": " + (uRes && uRes.err ? uRes.err : "失败"));
            }
            continue;
        }
        if (_r.kind === "win" && _r.decor && _r.hidden && _r.hiddenBySelf) {
            if (reqCtx && isReqExpired(reqCtx)) { failed++; errs.push(_r.name + ": 请求已过期或已取消，未恢复窗口"); break; }
            /* 未托管、仅被本实例隐藏过的窗口：恢复显示。走 showWin（可被测试/宿主注入观测）；
             * 失败时 applyShowWin 会留日志，但这里没有同步返回值，按已请求恢复处理。 */
            showWin(_r.winIdx, _r.decor, false);
            _r.hidden = false;
            _r.hiddenBySelf = false;
            restored++;
        }
        if (_r.kind === "act" && _r.translucent && _r.a) {
            tryLog("还原转回不透明", function () { unTransHost(_r.a, _r.savedBg); });
            _r.translucent = false;
            _r.savedBg = null;
            restored++;
        }
        if (_r.kind === "act" && _r.a && (_r.alphaModifiedBySelf || _r.movedBackBySelf)) {
            touchedActs.push(_r);
        }
    }
    /* P2-1：已隐藏但始终未登记（如 launch 隐藏后未绑定）的 Activity 兜底恢复 alpha，避免停在透明壳 */
    try {
        for (var _hk in _selfAlphaHidden) {
            if (!Object.prototype.hasOwnProperty.call(_selfAlphaHidden, _hk)) continue;
            var _ent = _selfAlphaHidden[_hk];
            if (!_ent || !_ent.a) continue;
            var _inReg = false;
            for (var _rq = 0; _rq < reg.length; _rq++) { if (reg[_rq] && reg[_rq].akey === _hk && !reg[_rq].dead) { _inReg = true; break; } }
            if (_inReg) continue;
            (function (a0, al0) {
                post(function () { if (!setActAlpha(a0, al0)) L("兜底复原未登记宿主 alpha 失败"); });
            })(_ent.a, _ent.savedAlpha > 0 ? _ent.savedAlpha : 1);
            delete _selfAlphaHidden[_hk];
            restored++;
        }
    } catch (eHf) { }
    cur = -1;
    for (var j = 0; j < touchedActs.length; j++) {
        restoreOneAlpha(touchedActs[j]);
    }
    drainUi(1200);
    if (showHost) {
        for (var k = 0; k < touchedActs.length; k++) {
            var actIt = touchedActs[k];
            if (actIt._restoredFront) { actIt._restoredFront = false; continue; }   // doUnhost 已拉回，避免重复 bringToFront
            if (actIt.translucent || !actIt.a) continue;
            var hasContent = false;
            try {
                var cv = actIt.a.findViewById(android.R.id.content);
                hasContent = !!(cv && cv.getChildCount() > 0);
            } catch (e) { }
            if (hasContent) bringToFront(actIt.a);
        }
    }
    return { ok: failed === 0, restored: restored, failed: failed, errors: errs };
}

/* 取所有「活着的 Activity 项」（kind=act、有 a、未 dead）。
 * 三处（restoreHostAlpha / bringHostsBack / CMD.wake）原来各写一遍同样的三条件筛选，
 * 抽出来既省代码也保证口径一致。 */
function actItems() {
    var a = [];
    for (var i = 0; i < reg.length; i++) {
        var it = reg[i];
        if (it.kind === "act" && it.a && !it.dead) a.push(it);
    }
    return a;
}

/* 只复原一个 Activity 项的窗口 alpha（不动别的项）。
 * 与 restoreHostAlpha 的区别：那个是「收尾时全量复原」，这个是「托管成功那一刻就复原」，
 * 否则托管状态下把宿主切回前台会看到整屏黑（见 doHost 里的调用点）。 */
/* 把 Activity 的 task 拉到前台。
 * 5 处调用原来各自 getSystemService(ACTIVITY_SERVICE) + getTaskId + moveTaskToFront，
 * 而且 getSystemService 反复取（binder 代理，不贵但没必要）。
 * 返回 true = 成功。 */
var _amSvc = null;
function bringToFront(a) {
    if (!a) return false;
    try {
        if (!_amSvc) _amSvc = context.getSystemService(android.content.Context.ACTIVITY_SERVICE);
        var tid = a.getTaskId();     // 必须当场取：漏了会传 undefined → moveTaskToFront 抛异常
        _amSvc.moveTaskToFront(tid, 0);
        return true;
    } catch (e) { return false; }
}

/* 设 Activity 窗口的 alpha。抹透明（hideNewActivity）和复原（restoreOneAlpha）都用它，
 * 原来这段 getWindow/getAttributes/setAttributes 抄了三遍。 */
function setActAlpha(a, alpha) {
    try {
        var w = a.getWindow();
        if (!w) return false;
        var lp = w.getAttributes();
        if (lp && lp.alpha !== alpha) { lp.alpha = alpha; w.setAttributes(lp); }
        return true;
    } catch (e) { return false; }
}

function restoreOneAlpha(it) {
    if (!it || it.kind !== "act" || !it.a || it.dead) return;
    /* 只有本实例真的改过 alpha 才写回；未改动项不得被写成 1（C02/C03/C33） */
    if (!it.alphaModifiedBySelf) return;
    var a = it.a, alpha = (it.savedAlpha > 0 ? it.savedAlpha : 1);
    /* ⚠ 失败必须留日志：alpha 复原不了 = 宿主停在全透明 = 切回去黑屏，
     *   而这条路径平时不会触发，没日志就完全查不到。 */
    post(function () { if (!setActAlpha(a, alpha)) L("复原单项 alpha 失败: " + it.name); });
}

/* 复原被 headless 脚本抹成 0 的宿主窗口 alpha。不拉前台，只让它「看得见」。
 * ✕ 退出、⟲ 还原都要调它 —— 否则宿主在后台留个全透明的壳，切回去就黑屏。 */
function restoreHostAlpha() {
    /* ⚠ setAttributes 必须回主线程：Activity 的窗口视图是主线程创建的，
     *   在脚本线程直接改会抛 CalledFromWrongThreadException（被 try 吞掉 → alpha 永远复原不了 → 黑屏）。
     *   这是「点还原后还是黑屏」的真正根因。 */
    var its = actItems();
    for (var i = 0; i < its.length; i++) restoreOneAlpha(its[i]);   // 逐项调用：闭包共享 var 会让多界面全复原成「最后一个」的 alpha
}

/* 把宿主拉回前台。只在「主动点 ⟲ / 发 restore 指令」时调用 —— 意图是回看宿主，
 * 所以无条件拉（复用路径不走 doHost，状态标记可能没设）。
 * 退出收尾不调它（那边 showHost=false）。moveTaskToFront 是 binder 调用，脚本线程也能打。 */
function bringHostsBack() {
    var n = 0;
    var its = actItems();
    for (var i = 0; i < its.length; i++) {
        var it = its[i];
        /* 透明托管的宿主一直在前台，转回不透明即可，不必再 moveTaskToFront */
        if (it.translucent) {
            tryLog("拉回：转回不透明", function () { unTransHost(it.a); });
            it.translucent = false;
            continue;
        }
        var a = it.a;
        // 只拉有内容的：content 有子视图才算真界面（脚本退出后是空壳，拉上来就是白屏）
        var hasContent = false;
        try {
            var cv = a.findViewById(android.R.id.content);
            hasContent = !!(cv && cv.getChildCount() > 0);
        } catch (e) { }
        if (!hasContent) {
            L("拉回跳过（" + it.name + " 已无内容，脚本可能已退出）");
            continue;
        }
        /* 不再用 startActivity 兜底：那会新建空实例，前台变白屏。只记日志。 */
        if (bringToFront(a)) { L("宿主拉回前台（" + it.name + "）"); n++; }
        else { L("拉回宿主失败（" + it.name + "）"); }
    }
    return n;
}

/* ================= 5. 宿主不唤起：新界面第一帧之前就藏起来 =================
/* 托管是「界面已起来 → 再搬走」，中间 50~300ms 用户看得到，即「托管时闪一下宿主」。
 * 扫 ActivityThread 发现时已经晚了，所以注册 ActivityLifecycleCallbacks：在
 * onActivityPreCreated（addView 之前）就 alpha=0 + 压 task 后台，首次合成即全透明。
 * 只在 launch 静默窗内生效（见 shouldHideNew）。接口 21 个方法必须全部实现。 */
var silentUntil = 0;          // launch 时设成 now+30s：这段时间新建的界面一律「创建即藏」
var silentTargetFk = "";      // 限定静默窗只作用于本次启动目标脚本
var _selfAlphaHidden = {};    // akey -> { a, savedAlpha } 记录本实例实际抹过透明的 Activity
var TRANS_KEY = "viewhost.transMode";
var transMode = (function () {
    try { return java.lang.System.getProperty(TRANS_KEY) === "1"; } catch (e) { return false; }
})();
var _appRef = null, _lifecycleCb = null, _setAside = [];

function shouldHideNew(a) {
    try {
        if (!a || !hideHost) return false;
        if (Date.now() >= silentUntil) return false;
        /* T07/C06：静默隐藏必须绑定本次 launch 的目标脚本。无目标/无归属/归属不符一律不隐藏，
         * 不能只看全局时间窗（否则会把别的脚本/用户手动打开的新界面也抹透明）。 */
        if (!silentTargetFk) return false;
        var af = "";
        try { af = actScriptFile(a); } catch (eAf) { af = ""; }
        if (!af || normPath(af) !== silentTargetFk) return false;
        return true;
    } catch (e) { return false; }
}
/* alphaOnly=true：只抹 alpha，不动 task（PreCreated~PreResumed 阶段必须这样，否则崩 AppCompat）。
 * alphaOnly=false：alpha + moveTaskToBack（只有 Resumed 之后才安全）。 */
function hideNewActivity(a, alphaOnly) {
    if (!shouldHideNew(a)) return;
    var ka = akey(a);
    if (ka && !_selfAlphaHidden[ka]) {
        var origA = 1;
        try { var lp0 = a.getWindow().getAttributes(); if (lp0 && lp0.alpha > 0) origA = lp0.alpha; } catch (e0) { }
        _selfAlphaHidden[ka] = { a: a, savedAlpha: origA };
    }
    for (var ri = 0; ri < reg.length; ri++) {
        if (reg[ri] && reg[ri].akey === ka) {
            reg[ri].alphaModifiedBySelf = true;
            if (reg[ri].savedAlpha === undefined) reg[ri].savedAlpha = (_selfAlphaHidden[ka] ? _selfAlphaHidden[ka].savedAlpha : 1);
            break;
        }
    }
    if (transMode) {
        setActAlpha(a, 0);
        L("透明托管: 新界面只抹 alpha 不压后台: " + String(a.getClass().getSimpleName()));
        return;
    }
    setActAlpha(a, 0);
    if (alphaOnly) return;
    try {
        for (var i = 0; i < _setAside.length; i++) if (_setAside[i] === ka) return;
        _setAside.push(ka);
        if (_setAside.length > 60) _setAside.shift();
        tryLog("新界面创建即压后台", function () { a.moveTaskToBack(true); });
        for (var rj = 0; rj < reg.length; rj++) {
            if (reg[rj] && reg[rj].akey === ka) { reg[rj].movedBackBySelf = true; break; }
        }
        L("新界面创建即自隐（第一帧前）: " + String(a.getClass().getSimpleName()));
    } catch (e) { }
}
function registerAutoHide() {
    try {
        _appRef = context.getApplicationContext();
        _lifecycleCb = new android.app.Application.ActivityLifecycleCallbacks({
            /* ⚠ 只在 PreCreated 阶段抹 alpha（安全，只改窗口参数），**不压后台**。
             *   压后台会打断 AppCompat 的 ensureSubDecor（在 onPostCreate 里跑），
             *   导致 ContentFrameLayout.setDecorPadding 空指针崩溃（实测栈见 hideNewActivity 注释）。 */
            onActivityPreCreated: function (a, b) { hideNewActivity(a, true); },
            onActivityCreated: function (a, b) { hideNewActivity(a, true); },
            onActivityPostCreated: function (a, b) { hideNewActivity(a, true); },
            onActivityPreStarted: function (a) { hideNewActivity(a, true); },
            onActivityStarted: function (a) { hideNewActivity(a, true); },
            onActivityPostStarted: function (a) { },
            onActivityPreResumed: function (a) { hideNewActivity(a, true); },
            /* Resumed 阶段 AppCompat 已经完全初始化 → 这时才允许压后台 */
            onActivityResumed: function (a) { hideNewActivity(a, false); },
            onActivityPostResumed: function (a) { },
            onActivityPrePaused: function (a) { },
            onActivityPaused: function (a) { },
            onActivityPostPaused: function (a) { },
            onActivityPreStopped: function (a) { },
            onActivityStopped: function (a) { },
            onActivityPostStopped: function (a) { },
            onActivityPreSaveInstanceState: function (a, b) { },
            onActivitySaveInstanceState: function (a, b) { },
            onActivityPostSaveInstanceState: function (a, b) { },
            onActivityPreDestroyed: function (a) { },
            onActivityDestroyed: function (a) { },
            onActivityPostDestroyed: function (a) { }
        });
        _appRef.registerActivityLifecycleCallbacks(_lifecycleCb);
        L("已挂「新界面第一帧前自隐」回调（这是托管不闪的关键）");
    } catch (e) { L("挂自隐回调失败: " + e); }
}
function unregisterAutoHide() {
    try { if (_appRef && _lifecycleCb) _appRef.unregisterActivityLifecycleCallbacks(_lifecycleCb); } catch (e) { }
    _lifecycleCb = null; _appRef = null;
}

/* ================= 6. 窗口隐藏/还原 ================= */
/* 弹窗：移出屏幕 + 不可触摸不可聚焦。不能缩成 1×1 —— PopupWindow 会因此自行 dismiss。
 * Activity 不藏窗口，直接 moveTaskToBack 就整屏看不见了。
 * 原值按"视图身份"记账，不按下标（下标会随窗口增删整体漂移，漂了就会改到别的窗口）。 */
var hiddenWins = {};
function winKey(decor, idx) {
    try { return "v" + java.lang.System.identityHashCode(decor); } catch (e) { return "i" + idx; }
}
function applyShowWin(idx, decor, hide) {
    try {
        var g = winTable();
        var i = decor ? indexOfView(g.views, decor) : idx;
        if (i < 0) { L("窗口已不在表里，跳过" + (hide ? "隐藏" : "还原")); return { ok: true, skipped: "not-in-table" }; }
        var v = g.views.get(i), p = g.params.get(i);
        if (!v || !p) { L("窗口视图/参数缺失，跳过" + (hide ? "隐藏" : "还原")); return { ok: true, skipped: "no-view-or-params" }; }
        var LP = android.view.WindowManager.LayoutParams, k = winKey(decor, i);
        if (hide) {
            var addedNotTouch = ((p.flags & LP.FLAG_NOT_TOUCHABLE) === 0);
            var addedNotFocus = ((p.flags & LP.FLAG_NOT_FOCUSABLE) === 0);
            hiddenWins[k] = {
                x: p.x, y: p.y, a: p.alpha, g: p.gravity,
                dim: ((p.flags & LP.FLAG_DIM_BEHIND) !== 0),
                addedNotTouch: addedNotTouch,
                addedNotFocus: addedNotFocus
            };
            /* gravity 必须先改 TOP|LEFT：CENTER 时 x/y 是相对偏移，x=-5000 仍会居中显示；
             * alpha 置 0 做双保险；必须立刻清 FLAG_DIM_BEHIND（否则盖住浮窗与整屏压暗）。 */
            p.gravity = (android.view.Gravity.TOP | android.view.Gravity.LEFT);
            p.x = -5000;
            p.y = 0;
            p.alpha = 0;
            p.flags = (p.flags | LP.FLAG_NOT_TOUCHABLE | LP.FLAG_NOT_FOCUSABLE) & ~LP.FLAG_DIM_BEHIND;
        } else {
            var s = hiddenWins[k];
            if (s) {
                p.x = s.x; p.y = s.y; p.alpha = s.a;
                if (s.g !== undefined) p.gravity = s.g;
                if (s.addedNotTouch) p.flags = p.flags & ~LP.FLAG_NOT_TOUCHABLE;
                if (s.addedNotFocus) p.flags = p.flags & ~LP.FLAG_NOT_FOCUSABLE;
                if (s.dim) p.flags = p.flags | LP.FLAG_DIM_BEHIND;
                hiddenWins[k] = null;
            } else {
                if (p.x === -5000) p.x = 0;
                if (p.alpha === 0) p.alpha = 1;
                p.flags = p.flags & ~LP.FLAG_NOT_TOUCHABLE & ~LP.FLAG_NOT_FOCUSABLE;
            }
        }
        var applied = applyWinParams(v, p);
        if (applied === false) return { ok: false, err: "applyWinParams 失败" };
        return { ok: true };
    } catch (e) { L("窗口参数失败: " + e); return { ok: false, err: String(e) }; }
}
function showWin(idx, decor, hide) {
    /* 用 postAtFrontOfQueue：清 FLAG_DIM_BEHIND 越早越好，避免背景闪一下。 */
    var _run = function () { try { applyShowWin(idx, decor, hide); } catch (e) { L("showWin 异常: " + e); } };
    try { MH.postAtFrontOfQueue(new java.lang.Runnable({ run: _run })); }
    catch (eQ) { post(_run); }
}

/* 承载框底色。内容视图自身通常透明（底色画在 decor/主题上），不铺底会透出面板暗色 → 整页发灰。
 * Activity 项：铺窗口底色（decor → windowBackground → 白）。不硬铺白是因为深色主题会看不清字。
 * 窗口项：借窗口自己的背景（PopupWindow 在 PopupBackgroundView 上、Dialog 在 decor 上），
 *   这样圆角/描边跟原生一致；拿不到就留透明，不要铺白直角矩形盖掉圆角。 */
function wrapBg(it) {
    try {
        /* ① 窗口项：decor → cv → decor 的第一个子视图，谁有背景用谁的 */
        if (it.kind === "win") {
            var cand = [];
            try { if (it.decor) cand.push(it.decor); } catch (e) { }
            try { if (it.cv) cand.push(it.cv); } catch (e) { }
            try { if (it.decor && it.decor.getChildCount() > 0) cand.push(it.decor.getChildAt(0)); } catch (e) { }
            for (var i = 0; i < cand.length; i++) {
                var bg = null;
                try { bg = cand[i].getBackground(); } catch (e) { }
                if (!bg) continue;
                /* ⚠ InsetDrawable 要拆掉再铺：AlertDialog 的 windowBackground 就是一个 InsetDrawable
                 *   （白色卡片 + 一圈内边距）。直接把整个 InsetDrawable 当承载框背景，那圈内边距是
                 *   透明的 → 露出浮窗面板底色，截图里表现为卡片下方多一条暗带。
                 *   取出里面那层真实背景（通常就是带圆角的白色 GradientDrawable），圆角也能保住。 */
                try {
                    if (bg instanceof android.graphics.drawable.InsetDrawable) {
                        var inner = bg.getDrawable();
                        if (inner) bg = inner;
                    }
                } catch (eIn) { }
                /* 同一个 Drawable 实例别塞给两个 View（callback 会被抢走）→ 先拷一份 */
                try { var cs = bg.getConstantState(); if (cs) return cs.newDrawable(); } catch (e) { }
                return bg;
            }
            /* 拿不到背景 → 铺白，不是透明。
             * 透明会让下面那层「浮窗面板底色」透上来（截图里是一条暗带）。
             * 绝大多数 Dialog/PopupWindow 都是浅色卡片，铺白最接近原生观感。 */
            return new android.graphics.drawable.ColorDrawable(i32(0xffffffff));
        }
        /* ② Activity 项：问它自己窗口/主题的底色 */
        var c = themeBg(it.a);
        if (c !== null) return new android.graphics.drawable.ColorDrawable(i32(c));
        return new android.graphics.drawable.ColorDrawable(i32(0xffffffff));
    } catch (e) { L("取承载框底色失败: " + e); return null; }
}

/* 窗口/主题的实色底：decor 背景 → 主题 windowBackground（非纯色就铺到 1×1 采个近似色）。
 * 取不到返回 null（交给调用方兜底）。 */
function themeBg(a) {
    if (!a) return null;
    var ta = null, b1 = null;
    try {
        var dec = a.getWindow() ? a.getWindow().getDecorView() : null;
        var wd = dec ? dec.getBackground() : null;
        if (wd instanceof android.graphics.drawable.ColorDrawable) return wd.getColor();
        var arr = java.lang.reflect.Array.newInstance(java.lang.Integer.TYPE, 1);
        arr[0] = android.R.attr.windowBackground;
        ta = a.getTheme().obtainStyledAttributes(arr);
        var td = ta.getDrawable(0);
        if (td instanceof android.graphics.drawable.ColorDrawable) return td.getColor();
        if (td != null) {
            /* 非纯色（渐变/贴图）：铺到 1×1 位图上采个近似色 */
            b1 = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888);
            td.setBounds(0, 0, 1, 1);
            td.draw(new android.graphics.Canvas(b1));
            var c1 = b1.getPixel(0, 0);
            if (((c1 >>> 24) & 0xff) !== 0) return c1;
        }
    } catch (e) {
    } finally {
        /* ⚠ 必须在 finally 回收：原实现三条 return 路径各写一遍 recycle()，
         *   中间任何一步（getDrawable / setBounds / draw）抛异常就全泄漏。
         *   TypedArray 泄漏会静默耗尽资源池，Bitmap 1×1 虽小但会累积。 */
        try { if (b1) b1.recycle(); } catch (eB) { }
        try { if (ta) ta.recycle(); } catch (eT) { }
    }
    return null;
}

/* ================= 7. 排布（唯一的缩放算法） ================= */
var W = dp(648);         // 窗口宽（屏幕像素）。唯一由用户改的尺寸。
var zoom = 1;            // 手动缩放因子 [0.15, 1]，1 = 刚好装下
var appliedScale = 1;    // 实际缩放比（对外报）
var lastSig = "";        // 托管项集合签名：变了才重建视图树
var layoutBusy = false, layoutEpoch = 0;

/* 主线程调用。允许传入正在提交的 pendingItem 参与排布，禁止从陌生父级强摘视图，布局成功后再提交 lastSig。 */
function layout(light, pendingItem) {
    if (uiClosed || !win) return false;
    var wasBusy = layoutBusy;
    layoutBusy = true;
    layoutEpoch++;
    try {
        var area = win.hostArea;
        try { area.setClipChildren(false); area.setClipToPadding(false); } catch (e) { }
        var hs = hostedItems();
        if (pendingItem && !pendingItem.dead && !pendingItem.restoring && !pendingItem.live && pendingItem.v && pendingItem.wrap) {
            if (hs.indexOf(pendingItem) < 0) hs.push(pendingItem);
        }

        if (!hs.length) {
            if (lastSig !== "") { area.removeAllViews(); lastSig = ""; }
            area.setVisibility(8);
            try { win.panel.setVisibility(8); } catch (e) { }
            syncSize(0);
            if (!light) { updateTitle(); positionCorner(); }
            return true;
        }

        var dim = hs.length > 1;
        var sig = (dim ? "d" : "-");
        for (var i = 0; i < hs.length; i++) sig += hs[i].seq + ",";

        if (sig !== lastSig) {
            area.removeAllViews();
            for (var k = 0; k < hs.length; k++) {
                var it = hs[k];
                if (dim && k === hs.length - 1) {
                    var dv = new android.view.View(context);
                    dv.setBackgroundColor(i32(0x99000000));
                    dv.setClickable(false);
                    area.addView(dv, new android.widget.FrameLayout.LayoutParams(-1, -1));
                }
                if (!it.wrap) {
                    throw new Error("布局拒绝为未建承载框的项强建 wrap: " + it.name);
                }
                try {
                    var _bk = akey(it.v);
                    if (!it.bgCache || it.bgCacheFor !== _bk) {
                        it.bgCache = wrapBg(it);
                        it.bgCacheFor = _bk;
                    }
                    var _bdc = it.bgCache;
                    if (_bdc) {
                        try {
                            var _cs2 = _bdc.getConstantState();
                            if (_cs2) _bdc = _cs2.newDrawable();
                        } catch (eCS) { }
                    }
                    if (it.wrap.setBackground) it.wrap.setBackground(_bdc);
                } catch (eBg) { }
                /* 禁止从陌生父级强摘视图：it.v 必须已经挂在自己的 it.wrap 下 */
                var pv = it.v.getParent ? it.v.getParent() : null;
                if (!pv || akey(pv) !== akey(it.wrap)) {
                    throw new Error("视图尚未安全移交到自己的承载框，拒绝强摘: " + it.name);
                }
                var lp = new android.widget.FrameLayout.LayoutParams(1, 1);
                lp.gravity = android.view.Gravity.CENTER;
                area.addView(it.wrap, lp);
            }
        }

        rescale(hs);
        area.setVisibility(0);
        try { win.panel.setVisibility(folded ? 8 : 0); } catch (e) { }
        lastSig = sig;
        if (!light) { updateTitle(); positionCorner(); }
        return true;
    } catch (e) {
        lastSig = "";
        L("布局失败: " + e);
        return false;
    } finally {
        layoutBusy = wasBusy;
    }
}
function relayout() { post(layout); }

/* 只改缩放和落位框，不碰视图树 —— 拖动/缩放时每帧走这条，不给正在按着的手势换父。 */
function rescale(hs) {
    var mw = 0, mh = 0;
    for (var i = 0; i < hs.length; i++) {
        if (hs[i].vw > mw) mw = hs[i].vw;
        if (hs[i].vh > mh) mh = hs[i].vh;
    }
    if (!(mw > 0) || !(mh > 0)) return;

    /* 可用高要把顶栏扣掉：窗口高 = 顶栏 + 托管区，只按屏高 82% 算托管区会顶出屏幕底边。 */
    var barH = 0;
    try { barH = win.bar.getHeight(); } catch (e) { }
    if (!(barH > 0)) barH = dp(56);
    var _sc = screenSize();
    var maxH = Math.max(dp(240), Math.round(_sc.h * 0.88) - barH);   // 用实时屏幕高（横屏时是 1080 不是 2310）
    var fit = Math.min(W / mw, maxH / mh);      // "刚好装下"—— 上限
    var s = fit * zoom;
    if (!(s > 0)) s = fit;
    if (s > fit) s = fit;
    appliedScale = Math.round(s * 1000) / 1000;

    for (var k = 0; k < hs.length; k++) {
        var it = hs[k];
        try {
            it.v.setPivotX(0); it.v.setPivotY(0);
            it.v.setScaleX(s); it.v.setScaleY(s);
            var bw = Math.round(it.vw * s), bh = Math.round(it.vh * s);
            var lp = it.wrap.getLayoutParams();
            if (lp.width !== bw || lp.height !== bh) {
                lp.width = bw; lp.height = bh;
                it.wrap.setLayoutParams(lp);
            }
        } catch (e) { L("缩放失败: " + e); }
    }
    syncSize(Math.round(mh * s));
}

/* 窗口尺寸：宽 = W，高 = 顶栏 + 托管区。托管区给确定高度 —— 遮罩层是 MATCH_PARENT 的，
 * 托管区若用 WRAP_CONTENT 会被它撑到整屏高（旧版"面板上下各留一条黑"就是这个）。 */
/* setSize 是一次 WindowManager 事务：值没变就一个字节都不发（拖动时每帧都会走到这儿）。 */
/* 只记上次真正发出去的宽 / 托管区高。
 * ⚠ 原来还有个 _lastH：它永远被赋成 -2（窗口高恒为 WRAP_CONTENT），
 *   `_lastH !== -2` 在第一次赋值后永远为 false，是纯死状态 —— 已去掉。 */
var _lastW = -1, _lastAreaH = -1;
function syncSize(areaH) {
    try {
        var want = areaH > 0 ? areaH : 1;
        var lp = win.root.getLayoutParams();
        if (lp.width !== W || lp.height !== -2) {
            lp.width = W; lp.height = -2;
            win.root.setLayoutParams(lp);
        }
        if (_lastAreaH !== want) {
            _lastAreaH = want;
            var lpa = win.hostArea.getLayoutParams();
            if (lpa.height !== want) { lpa.height = want; win.hostArea.setLayoutParams(lpa); }
        }
        /* setSize 是一次 WindowManager 事务：宽度没变就一个字节都不发（拖动时每帧都会走到这儿）。
         * 高度恒为 -2（WRAP_CONTENT），不需要比较。 */
        if (_lastW !== W) { _lastW = W; win.setSize(W, -2); }
    } catch (e) { L("改尺寸失败: " + e); }
}

function nudgeZoom(f) {
    var v = zoom * f;
    if (v > 1) v = 1;
    if (v < 0.15) v = 0.15;
    v = Math.round(v * 1000) / 1000;
    if (v === zoom) return false;
    zoom = v;
    layout();
    return true;
}

/* ================= 8. 单实例闸门（租约） ================= */
/* 单实例闸门。多实例会同时消费 viewhost.req.*，互相覆盖状态（托管/还原打架）。
 * 用进程内存租约：2.5s 内有续租 = 有活实例 → 本实例退出；
 * 存活实例每 2s 续租，退出时清租约。 */
var LEASE_KEY = "viewhost.lease";
var LEASE_GEN = 1;
function readLeaseOwnerObj() {
    try {
        var raw = String(java.lang.System.getProperty(LEASE_OWNER_KEY) || "");
        if (!raw) return null;
        return { raw: raw, obj: JSON.parse(raw) };
    } catch (e) { return null; }
}
function makeLeaseOwnerJson(tsMs, busyUntilMs, opName) {
    var engId = null;
    try { var me = engines.myEngine(); if (me) engId = me.id; } catch (e0) { }
    return JSON.stringify({
        serviceId: SERVICE_IDENTITY,
        servicePath: SERVICE_PATH ? normPath(SERVICE_PATH) : "",
        instanceId: INSTANCE_ID,
        gen: LEASE_GEN,
        engineId: engId,
        ts: tsMs,
        progressTs: tsMs,
        busyUntil: busyUntilMs || 0,
        op: opName || ""
    });
}
function isOwnerRecordAlive(own, nowMs) {
    if (!own) return false;
    var ts = Number(own.ts || 0), pts = Number(own.progressTs || 0), bu = Number(own.busyUntil || 0);
    if (ts > 0 && nowMs - ts < 2500) return true;
    if (pts > 0 && nowMs - pts < 2500) return true;
    if (bu > nowMs) return true;
    return false;
}
function tryAcquireLease(tsMs) {
    var props = null;
    try { props = java.lang.System.getProperties(); } catch (e0) { }
    var hasCas = !!(props && typeof props.putIfAbsent === "function" && typeof props.replace === "function");
    for (var attempt = 0; attempt < 4; attempt++) {
        var curRec = readLeaseOwnerObj();
        if (curRec && curRec.obj) {
            if (curRec.obj.instanceId === INSTANCE_ID) return true;
            if (isOwnerRecordAlive(curRec.obj, tsMs)) return false;
            LEASE_GEN = (Number(curRec.obj.gen) || 0) + 1;
            var nextJson = makeLeaseOwnerJson(tsMs, 0, "takeover");
            if (hasCas) {
                if (props.replace(LEASE_OWNER_KEY, curRec.raw, nextJson)) return true;
                continue;
            }
            java.lang.System.setProperty(LEASE_OWNER_KEY, nextJson);
            return true;
        }
        LEASE_GEN = 1;
        var initJson = makeLeaseOwnerJson(tsMs, 0, "startup");
        if (hasCas) {
            var prevAbsent = props.putIfAbsent(LEASE_OWNER_KEY, initJson);
            if (prevAbsent === null || prevAbsent === undefined) return true;
            continue;
        }
        java.lang.System.setProperty(LEASE_OWNER_KEY, initJson);
        return true;
    }
    return false;
}
(function () {
    var _t0 = Date.now(), prev = 0;
    try { prev = parseInt(java.lang.System.getProperty(LEASE_KEY)) || 0; } catch (e) { }
    var curRec = readLeaseOwnerObj();
    if (curRec && curRec.obj && isOwnerRecordAlive(curRec.obj, _t0)) {
        try { console.log("[vh] 已有活实例（owner=" + curRec.obj.instanceId + "），本实例退出"); } catch (e) { }
        exit();
    }
    if (!curRec && prev && _t0 - prev < 2500) {
        try { console.log("[vh] 已有活实例（租约 " + (_t0 - prev) + "ms 前刚续过），本实例退出"); } catch (e) { }
        exit();
    }
    if (!tryAcquireLease(_t0)) {
        try { console.log("[vh] 竞争租约失败（已有活跃所有者），本实例退出"); } catch (e) { }
        exit();
    }
    try { java.lang.System.setProperty(LEASE_KEY, String(_t0)); } catch (e) { }
    try { java.lang.System.setProperty(LEASE_KEY + ".ts", String(Date.now())); } catch (e) { }
})();
var lastLease = Date.now();
function renewLease(force, busyUntilMs, opName) {
    if (shuttingDown && !force) return;   // 收尾阶段允许带 busyUntil 的强制续租，普通心跳停止
    var t = Date.now();
    if (!force && t - lastLease < 2000) return;
    var curRec = readLeaseOwnerObj();
    if (curRec && curRec.obj && curRec.obj.instanceId && curRec.obj.instanceId !== INSTANCE_ID) {
        return;   // 租约已属于别的所有者，不得覆盖
    }
    lastLease = t;
    var keepBusy = 0;
    if (busyUntilMs === undefined || busyUntilMs === null) {
        if (curRec && curRec.obj) {
            var _prevBusy = Number(curRec.obj.busyUntil || 0);
            if (_prevBusy > t) keepBusy = _prevBusy;   // 普通心跳不得清掉长任务的忙期（长按/截图等）
        }
    }
    /* 显式传 0 = 清除忙期（任务结束后）；undefined/null = 保留现有忙期 */
    var _nextBusy = (busyUntilMs === undefined || busyUntilMs === null) ? keepBusy : busyUntilMs;
    var nextJson = makeLeaseOwnerJson(t, _nextBusy, opName || "");
    try {
        var props = java.lang.System.getProperties();
        if (curRec && props && typeof props.replace === "function") {
            if (!props.replace(LEASE_OWNER_KEY, curRec.raw, nextJson)) return;
        } else {
            java.lang.System.setProperty(LEASE_OWNER_KEY, nextJson);
        }
    } catch (e) { }
    try { java.lang.System.setProperty(LEASE_KEY, String(t)); } catch (e) { }
    try { java.lang.System.setProperty(LEASE_KEY + ".ts", String(Date.now())); } catch (e) { }
}
function dropLease() {
    var curRec = readLeaseOwnerObj();
    if (curRec && curRec.obj && curRec.obj.instanceId && curRec.obj.instanceId !== INSTANCE_ID) {
        return;   // 旧实例退出回调绝不能清掉新实例租约
    }
    try {
        var props = java.lang.System.getProperties();
        if (curRec && props && typeof props.remove === "function") {
            props.remove(LEASE_OWNER_KEY, curRec.raw);
        } else {
            java.lang.System.clearProperty(LEASE_OWNER_KEY);
        }
    } catch (e0) { }
    try { java.lang.System.clearProperty(LEASE_KEY); } catch (e) { }
    try { java.lang.System.clearProperty(LEASE_KEY + ".ts"); } catch (e) { }
}

/* ================= 9. 浮窗外壳 + 交互 ================= */
/* root 一开始 invisible：否则 XML 的默认尺寸 + 默认位置会先合成一帧，屏幕上"闪一下"才到位。
 * 尺寸/底色都排完之后才显形，第一眼就是终态。 */
var win = floaty.rawWindow(
    <frame id="root" w="340dp" h="auto" visibility="invisible">
        <vertical>
            <horizontal id="bar" gravity="center_vertical" padding="2 1 2 1" bg="#e60b0f14">
                <text id="bDrag" text="≡" textSize="13sp" textColor="#8fa6b8" gravity="center" w="30dp" h="30dp" />
                <text id="bTitle" text="托管" textSize="9sp" textColor="#dbe8f4" singleLine="true"
                    layout_weight="1" padding="4 0 4 0" />
                <text id="bZoomOut" text="−" textSize="14sp" textColor="#9fb3c8" gravity="center" w="30dp" h="30dp" />
                <text id="bZoomIn" text="+" textSize="14sp" textColor="#9fb3c8" gravity="center" w="30dp" h="30dp" />
                <text id="bRestore" text="⟲" textSize="13sp" textColor="#b9cbdb" gravity="center" w="30dp" h="30dp" />
                <text id="bExit" text="✕" textSize="13sp" textColor="#ff9a90" gravity="center" w="30dp" h="30dp" />
            </horizontal>
            <vertical id="panel">
                <frame id="hostArea" w="*" h="1" bg="#990b0f14" />
            </vertical>
        </vertical>
        <text id="bResize" text="◢" textSize="14sp" textColor="#7fb0d6" gravity="center"
            w="26dp" h="26dp" layout_gravity="bottom|right" />
    </frame>
);

var folded = false;
var exitFlag = false;
var restoreFlag = false;   // ⟲ 只插旗：还原要等 UI 队列，不能在 UI 线程上做（那是自己等自己）

function updateTitle() {
    try {
        var it = currentItem();
        var nm = it ? it.name : "无界面";
        var z = Math.round(appliedScale * 100) + "%" + (zoom < 1 ? "/" + Math.round(zoom * 100) : "");
        var avail = 0;
        try { avail = win.bTitle.getWidth(); } catch (e) { }
        if (!(avail > 0)) avail = W - dp(200);
        var per = 9 * dpr;                                  // 9sp ≈ 9*dpr px
        var budget = Math.floor((avail - z.length * per * 0.6 - per * 2) / per);
        if (budget < 2) budget = 2;
        if (nm.length > budget) nm = nm.substring(0, budget - 1) + "…";
        win.bTitle.setText((folded ? "▸ " : "▾ ") + nm + (it ? "  " + z : ""));
    } catch (e) { }
}
/* 把窗口位置夹回屏幕内。
 * ⚠ 必须有这个：resize 只改宽，而窗口初始是「右侧对齐」，宽一变大就往右溢出
 *   （实测 w=1026 时右边缘到 1446，超出屏宽 1080，✕ 按钮看不见 → 窗口关不掉）。
 * keepRight=true 时优先保持「贴右边缘」的观感（原来的布局习惯）。 */
function clampWinPos(keepRight) {
    try {
        var s = screenSize();
        var x = win.getX(), y = win.getY();
        var ww = W, wh = 0;
        try { wh = win.root.getHeight(); } catch (e) { }
        if (!(wh > 0)) wh = dp(120);
        var nx = x, ny = y;
        if (keepRight) nx = s.w - ww - dp(12);
        /* 左右夹紧：至少留一点边，别贴死屏幕边（贴死会挡住系统手势区） */
        var minX = dp(4), maxX = s.w - ww - dp(4);
        /* ⚠ 窗口宽度 >= 屏宽时（resize 上限正好是屏宽）没有任何左右移动空间：
         *   此时 maxX = s.w - ww - 4 会是负数，被抬到 minX 后 x=4，右边缘 = 4+1080 = 1084，
         *   仍然超出屏幕 4px（实测 resize{scale:1} 就是这样）。必须把 x 钉死在 0。 */
        if (ww >= s.w - dp(8)) {
            nx = 0;
            minX = 0; maxX = 0;
        } else {
            if (maxX < minX) maxX = minX;
            if (nx < minX) nx = minX;
            if (nx > maxX) nx = maxX;
        }
        /* 上下夹紧：别让顶栏跑到状态栏里、也别让底边掉出屏幕 */
        var minY = dp(4), maxY = s.h - Math.min(wh, dp(200)) - dp(4);
        if (maxY < minY) maxY = minY;
        if (ny < minY) ny = minY;
        if (ny > maxY) ny = maxY;
        if (Math.round(nx) !== Math.round(x) || Math.round(ny) !== Math.round(y)) {
            win.setPosition(Math.round(nx), Math.round(ny));
        }
    } catch (e) { L("夹紧窗口位置失败: " + e); }
}

function positionCorner() {
    try {
        win.bResize.setVisibility((hostedItems().length > 0 && !folded) ? 0 : 8);
    } catch (e) { }
}
function fold() {
    folded = !folded;
    try { win.panel.setVisibility(folded ? 8 : 0); } catch (e) { }
    updateTitle();
    positionCorner();
}

/* 拖动：拖顶栏移动窗口，轻点顶栏折叠/展开。移动超 24px 算拖、不算点。 */
function bindDrag() {
    var dx0 = 0, dy0 = 0, wx = 0, wy = 0, moved = false, t0 = 0;
    /* dragging：跟 bindResize 同款守卫。少了它，收到「没有 DOWN 的 MOVE」
     * （窗口重建 / 手势被系统重放 / 多指交叉）时会用残留的 dx0/dy0（初值 0）算位移，
     * 把窗口一帧 setPosition 到 (rawX, rawY) 附近 —— 表现为「浮窗突然飞到别处」。 */
    var dragging = false;
    win.bar.setOnTouchListener(function (v, e) {
        switch (e.getAction()) {
            case e.ACTION_DOWN:
                dragging = true;
                dx0 = e.getRawX(); dy0 = e.getRawY();
                wx = win.getX(); wy = win.getY();
                moved = false; t0 = Date.now();
                return true;
            case e.ACTION_MOVE:
                if (!dragging) return true;          // 没按下过就不理
                if (Math.abs(e.getRawX() - dx0) + Math.abs(e.getRawY() - dy0) > 24) moved = true;
                if (moved) {
                    /* 拖动中也要夹边界：不夹的话窗口能被拖到完全出屏（此时再拖 ◢ 会算出超屏宽的 W，
                     * 而且拖出去就抓不回来了）。留 60dp 可抓区域，别让它彻底消失。 */
                    var _ds = screenSize();
                    var _nx = wx + (e.getRawX() - dx0), _ny = wy + (e.getRawY() - dy0);
                    var _minX = dp(-W + 60), _maxX = _ds.w - dp(60);
                    if (_minX > _maxX) { _minX = 0; _maxX = _ds.w; }
                    if (_nx < _minX) _nx = _minX;
                    if (_nx > _maxX) _nx = _maxX;
                    if (_ny < 0) _ny = 0;
                    if (_ny > _ds.h - dp(56)) _ny = _ds.h - dp(56);
                    win.setPosition(Math.round(_nx), Math.round(_ny));
                }
                return true;
            case e.ACTION_UP:
                dragging = false;
                if (!moved && Date.now() - t0 < 400) fold();
                return true;
            case e.ACTION_CANCEL:
                /* 手势被系统取消（来电 / 切窗口）也要清：不清的话下一拍 MOVE 会用旧基准继续拖 */
                dragging = false;
                moved = false;
                return true;
        }
        return true;
    });
}

/* 拖右下角 ◢ 只改窗口宽 W —— 高度和缩放都是跟着算出来的，一个数就够。
 * 拖动期间只走 rescale（不重建视图树），所以不会给正在按着的手势换父。 */
/* 挂到下一个 vsync（Choreographer 动画回调）而不是普通消息队列。
 * 普通 post 有两个问题：① 可能在一个 vsync 内排两次（白算一遍）；
 * ② 可能落在帧中间，画面就会一卡一卡的。postOnAnimation 保证每帧最多一次、且贴着帧边界。 */
function onWinAnim(fn) {
    if (uiClosed) return;
    try {
        win.bar.postOnAnimation(new java.lang.Runnable({
            run: function () { try { fn(); } catch (e) { L("ui op fail: " + e); } }
        }));
    } catch (e) { post(fn); }        // 拿不到 postOnAnimation 就退回普通 post
}

/* 拖动中（light=true）：只做「改 scale + 改承载框 LP + 发窗口尺寸」，
 * 跳过 updateTitle / positionCorner —— 那两个会触发顶栏和角标重新布局，
 * 拖动时每帧都做一遍就是「不跟手」的主因（顶栏 setText 会走一整套 measure/layout）。 */
var _pendFrame = false, _lightMode = false;
function requestLayout(light) {
    if (light) _lightMode = true;
    if (_pendFrame) return;
    _pendFrame = true;
    onWinAnim(function () {
        _pendFrame = false;
        var lt = _lightMode;
        _lightMode = false;
        layout(lt);
    });
}
function bindResize() {
    var x0 = 0, y0 = 0, w0 = 0, moved = false, ratio = 1;
    /* dragging：只有收到 DOWN 之后才处理 MOVE。
     * ⚠ 少了这个守卫，收到「没有 DOWN 的 MOVE」（窗口重建、手势被系统重放、
     *   多个手指交叉等情况下会出现）时，会用上一轮残留的 x0/y0 算出巨大的 dx/dy，
     *   一路把窗口宽拖到最小值（W 从 802 一路缩到 420 才停）。 */
    var dragging = false;
    win.bResize.setOnTouchListener(function (v, e) {
        switch (e.getAction()) {
            case e.ACTION_DOWN:
                dragging = true;
                x0 = e.getRawX(); y0 = e.getRawY(); w0 = W; moved = false;
                /* 内容宽高比（高→宽的折算系数），按下时算一次就够，别每个 MOVE 都遍历 reg。 */
                ratio = 1;
                try {
                    var hs0 = hostedItems(), mw = 0, mh = 0;
                    for (var i2 = 0; i2 < hs0.length; i2++) {
                        if (hs0[i2].vw > mw) mw = hs0[i2].vw;
                        if (hs0[i2].vh > mh) mh = hs0[i2].vh;
                    }
                    if (mw > 0 && mh > 0) ratio = mw / mh;
                } catch (e0) { }
                return true;
            case e.ACTION_MOVE:
                if (!dragging) return true;          // 没按下过就不理
                var dx = e.getRawX() - x0, dy = e.getRawY() - y0;
                if (Math.abs(dx) > dp(4) || Math.abs(dy) > dp(4)) moved = true;
                if (!moved) return true;
                /* ⚠ 纵向拖动也必须参与定宽：窗口高度是「跟着宽度按内容比例算出来的」，
                 *   所以只取 dx 的话，往上/往下拖（dx≈0）算出的新宽 = 旧宽 → 直接 return，
                 *   表现为「拖了但无任何反馈」，而横向拖动正常。
                 * 做法：把 dy 按内容宽高比折算成等效宽度（高变 100px ≈ 宽变 100×w/h px），
                 *   再取两个方向里变化更明显的那个。 */
                var targetW = w0 + dx;
                if (Math.abs(dy) > Math.abs(dx)) targetW = w0 + dy * ratio;
                /* ⚠ 上界只能用屏宽本身，不能拿 win.getX() 去减：拖动路径（bindDrag 的 MOVE）
                 *   不夹边界，窗口能被拖到屏幕左边界外 → getX() < 0 → 屏宽-getX() > 屏宽
                 *   → W 被设成超屏宽，右边缘溢出、✕ 看不见关不掉（README 第 4 条那个 bug 的另一个入口）。 */
                var nw = Math.max(dp(420), Math.min(targetW, screenSize().w));
                if (Math.round(nw) === W) return true;
                W = Math.round(nw);
                requestLayout(true);          // 拖动中走轻量布局（跳过顶栏/角标重排）
                /* 拖动改宽后立刻夹回屏幕内：不夹的话往右拖会一路出屏（✕ 看不见、关不掉） */
                clampWinPos(false);           // false：尊重用户拖到的位置，只做边界夹紧
                return true;
            case e.ACTION_UP:
                dragging = false;                    // 松手必须清状态
                if (moved) { requestLayout(false); L("窗口宽 → " + W); }   // 完整布局一次，把标题/角标更新到终态
                return true;
            case e.ACTION_CANCEL:
                dragging = false;                    // 手势被系统取消（来电、切窗口等）也要清，否则一直以为在拖
                moved = false;
                return true;
        }
        return true;
    });
}

/* ================= 10. 焦点与输入法 =================
 * 浮窗默认没有窗口焦点，收不到键盘。做成：输入框获得焦点 → 抢窗口焦点 + showSoftInput；
 * 焦点离开 → 还回去。判据看焦点落在谁身上（不猜键盘可见性）。
 * 只在托管期间挂监听，还原时摘掉。 */
var winFocused = false;

/* 抢/还窗口焦点：只有「按需」一档（输入框拿到焦点才抢，失焦就还回去）。 */
/* 抢/还浮窗的窗口焦点。
 *
 * ⚠ 每次切换都会让 WMS 重新转移窗口焦点 → **整屏重新合成一次**（状态栏/导航栏跟着重绘），
 *   肉眼就是「闪一下」。所以：
 *   ① 状态没变就一个字节都不发（下面两个 if 已经在做）；
 *   ② 加防抖：短时间内的多次请求只执行最后一次，避免「切走→切回」连着闪两下。 */
var _focusTimer = null, _focusWant = null;
function setWinFocus(on) {
    try {
        on = !!on;
        if (on === winFocused && _focusWant === null) return;   // 状态已经是目标值，零开销
        _focusWant = on;
        if (_focusTimer) { try { MH.removeCallbacks(_focusTimer); } catch (eR) { } }
        _focusTimer = new java.lang.Runnable({
            run: function () {
                _focusTimer = null;
                var want = _focusWant;
                _focusWant = null;
                if (want === winFocused) return;
                try {
                    if (want) { win.requestFocus(); winFocused = true; }
                    else { win.disableFocus(); winFocused = false; }
                } catch (e) { L("setWinFocus 失败: " + e); }
            }
        });
        /* 16ms ≈ 一帧：同一帧内的多次请求合并，不会让用户感知到延迟 */
        MH.postDelayed(_focusTimer, 16);
    } catch (e) { L("setWinFocus 失败: " + e); }
}

/* 焦点变化 → 决定抢不抢键盘。挂在托管视图的 ViewTreeObserver 上（全局焦点变化都能收到）。 */
function watchFocus(it) {
    if (!it || !it.v || it.fo) return;
    try {
        /* ⚠ 必须记住「挂的时候那个 observer」：视图被摘下来（doUnhost）后再 getViewTreeObserver()
         *   返回的是**另一个** ViewTreeObserver（实测 sameObserver=false），
         *   remove 到新对象上不报错但什么也没摘 → 活 observer 上留一个永不释放的闭包（持有 item）。 */
        it.foObs = it.v.getViewTreeObserver();
        it.fo = new android.view.ViewTreeObserver.OnGlobalFocusChangeListener({
            onGlobalFocusChanged: function (oldF, newF) {
                try {
                    var need = false;
                    if (newF) { try { need = (newF instanceof android.widget.EditText); } catch (e) { } }
                    setWinFocus(need);
                    if (need) kickKeyboard(newF);
                } catch (e) { L("focus 回调失败: " + e); }
            }
        });
        it.foObs.addOnGlobalFocusChangeListener(it.fo);
    } catch (e) { L("挂焦点监听失败: " + e); }
}
function unwatchFocus(it) {
    if (!it || !it.fo) return;
    /* 从**当初挂的那个** observer 上摘；那个 observer 已经不活了才退回当前对象 */
    try { if (it.foObs) it.foObs.removeOnGlobalFocusChangeListener(it.fo); } catch (e) { }
    try { if (it.v) { var o = it.v.getViewTreeObserver(); if (o !== it.foObs) o.removeOnGlobalFocusChangeListener(it.fo); } } catch (e2) { }
    it.fo = null;
    it.foObs = null;
}

/* 让一个 EditText 拿到焦点并把键盘踢出来。
 *
 * tap（点到输入框后）和 setText（写完值之后）都要做这一套，原来各写一遍。
 * 三步缺一不可：requestFocus 让 EditText 拿到输入焦点；
 * setWinFocus(true) 让浮窗拿到窗口焦点（浮窗默认 FLAG_NOT_FOCUSABLE，没有它键盘弹不出来）；
 * kickKeyboard 负责重试 showSoftInput（窗口焦点是 WMS 往返，1~2 帧才真切到）。 */
function focusEditText(et) {
    if (!et) return;
    try {
        et.requestFocus();
        setWinFocus(true);
        kickKeyboard(et);
    } catch (e) { L("focusEditText 失败: " + e); }
}

/* 显式踢一下输入法：窗口焦点是 WMS 往返（1~2 帧）才真切到，立刻 showSoftInput 会返回 false，
 * 所以要重试几次。这是「点了输入框但键盘不弹」的常见原因。 */
function kickKeyboard(et) {
    var round = 0;
    function attempt() {
        try {
            if (!winFocused) {
                if (round < 5) { round++; MH.postDelayed(new java.lang.Runnable({ run: attempt }), 100); }
                return;
            }
            var imm = context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            var ok = imm.showSoftInput(et, 0);
            if (!ok && round < 3) { round++; MH.postDelayed(new java.lang.Runnable({ run: attempt }), 120); }
        } catch (e) { L("showSoftInput 失败: " + e); }
    }
    attempt();
}

/* 触摸观察：点到「非输入区」就把窗口焦点还回去，不干扰底下的 App。
 * 判据沿 getParent() 链看落点控件是不是 EditText，不依赖键盘可见性。
 * 监听器 return false 不消费事件，原有点击/滑动逻辑不受影响。
 * 挂载范围只到「根 + 可点/可聚焦的叶子」：纯容器不消费触摸，全树逐个挂白占约 30ms。 */
var TAG_TOUCH = 0x7f0f0f03;
var TAG_TOUCH_ORIG = 0x7f0f0f04;   // 我们覆盖之前，控件上原有的 OnTouchListener（还原时放回去）

/* 读/写控件当前的 OnTouchListener。
 * 为什么要反射：setOnTouchListener() 是**覆盖**语义，没有 getter —— 直接覆盖再置 null，
 * 应用自己挂的监听器（列表项点击、滑动删除、长按菜单）就永久消失了，还原回宿主后那些交互全废。
 * mListenerInfo / mOnTouchListener 是稳定的框架私有字段（实测 Android 10 可读可写）。 */
var _VCls = null, _mLiF = null, _mOtlF = null;
function touchListenerOf(v) {
    try {
        if (!_VCls) {
            _VCls = java.lang.Class.forName("android.view.View");
            _mLiF = _VCls.getDeclaredField("mListenerInfo"); _mLiF.setAccessible(true);
        }
        var li = _mLiF.get(v);
        if (!li) return null;
        if (!_mOtlF) { _mOtlF = li.getClass().getDeclaredField("mOnTouchListener"); _mOtlF.setAccessible(true); }
        return _mOtlF.get(li);
    } catch (e) { return undefined; }   // undefined = 读不到（字段改名/被裁），调用方据此退回旧行为
}
/* 已去掉空 watchTouch 对应用 OnTouchListener 的覆盖及旧值回写，保留应用自带监听器与后续更新。 */
function watchTouch(it) {
    return;
}

/* ================= 11. 自省与操作 ================= */
/* 算一个 View 在「内容视图坐标系」里的位置和可见性。
 *
 * walk 和 findByText 原本各写一遍完全相同的 7 行（实测一字不差），抽出来。
 * ⚠ 返回的是**复用的同一个对象**（不是新对象）：这两个函数都是每节点调用一次的热路径，
 *   每次 new 一个对象会显著增加 GC 压力。调用方必须立刻把字段读走，别存引用。 */
var _visRect = new android.graphics.Rect();   // nodePos / walk 复用，别每个节点都 new
var _pos = { w: 0, h: 0, x: 0, y: 0, vis: false };
/* 真实滚动量：滚动容器里内容可能远长于视口（scrollY=900、视口 200 是合法的），不能按「|scroll|<=自身宽高」一刀切；
 * 但也不该把搬运后的残值（如 MDRootLayout scrollY=524226）当真。用 canScroll* 验证（只在 scroll!=0 时才调用，热路径零开销）。
 * 没有 canScroll* 的替身/测试对象：退回看数值是否在合理范围（<= 1e6）。 */
function effScroll(v) {
    var sx = 0, sy = 0;
    try { sx = v.getScrollX ? Number(v.getScrollX()) || 0 : 0; } catch (e0) { sx = 0; }
    try { sy = v.getScrollY ? Number(v.getScrollY()) || 0 : 0; } catch (e1) { sy = 0; }
    if (sx !== 0) {
        var okx = false;
        if (typeof v.canScrollHorizontally === "function") {
            try { okx = !!(v.canScrollHorizontally(1) || v.canScrollHorizontally(-1)); } catch (e2) { okx = false; }
        } else { okx = Math.abs(sx) <= 1e6; }
        if (!okx) sx = 0;
    }
    if (sy !== 0) {
        var oky = false;
        if (typeof v.canScrollVertically === "function") {
            try { oky = !!(v.canScrollVertically(1) || v.canScrollVertically(-1)); } catch (e3) { oky = false; }
        } else { oky = Math.abs(sy) <= 1e6; }
        if (!oky) sy = 0;
    }
    return { x: sx, y: sy };
}
function nodePos(root, ox, oy, pv, sx, sy) {
    if (sx === undefined || sx === null) sx = 1;
    if (sy === undefined || sy === null) sy = 1;
    var w = root.getWidth(), h = root.getHeight();
    var vis = (pv === undefined || pv) && root.getVisibility() === 0;
    /* 再判「是不是真的在可视区内」：滚动容器里滚出去的控件，自己和祖先的 visibility 都是 VISIBLE，
     * 但用户根本看不见也点不到。getGlobalVisibleRect() 返回 false 就说明它整个在视口外。 */
    if (vis) { try { vis = root.getGlobalVisibleRect(_visRect); } catch (e) { } }
    _pos.w = w; _pos.h = h;
    /* 自身位置只由父级可见原点 + 自己的 left/top 决定；自己的 scroll 只影响子内容（下降时减）。
     * 这样 ScrollView 里 top=950、scrollY=900 的子控件报告 y=50（当前可见位置），与 tap 坐标一致。 */
    var _tx = 0, _ty = 0;
    try { _tx = root.getTranslationX ? (Number(root.getTranslationX()) || 0) : 0; } catch (eTx) { }
    try { _ty = root.getTranslationY ? (Number(root.getTranslationY()) || 0) : 0; } catch (eTy) { }
    _pos.x = ox + ((root.getLeft ? root.getLeft() : 0) + _tx) * sx;
    _pos.y = oy + ((root.getTop ? root.getTop() : 0) + _ty) * sy;
    _pos.vis = vis;
    return _pos;
}
/* 控件树：坐标沿父链自己累加 —— 不信框架的窗口映射，视图被搬到另一个窗口里之后那个映射是错的。 */
var WALK_MAX = 1500;                          // 控件树节点上限（超出置 walk.trunc 并停止遍历）
/* 递归深度上限。View 树理论上无环，但「RecyclerView 套 RecyclerView 套 ConstraintLayout」
 * 实测能到 30+ 层。没有上限时爆栈抛的是 StackOverflowError（Error 不是 Exception），
 * catch(e) 抓不住 → 整个 :script 进程直接死，连带本服务。 */
var WALK_MAX_DEPTH = 60;
var _idNameCache = {}, _idNameCacheSize = 0;  // 资源 id → 名字缓存（walk 每节点都要查，重复 id 很多）
function walk(root, depth, ox, oy, out, pv, maxNodes, withPrivate, sx, sy, classNames) {
    if (sx === undefined || sx === null) sx = 1;
    if (sy === undefined || sy === null) sy = 1;
    if (!root) return false;
    // Rhino 跨桥读取 Class.getSimpleName() 在重复控件上很贵。只在这一棵树内按
    // Java Class 身份复用名称，不跨查询持有 ClassLoader，也不缓存 View 或可变状态。
    if (classNames === undefined) classNames = new java.util.HashMap();
    /* 深度守卫必须在最前面：StackOverflowError 抓不住，进程会直接死。
     * 返回 true 表示「这一支被截断了」（深度或节点数超限）。 */
    if (depth > WALK_MAX_DEPTH) { try { walk.trunc = true; } catch (e) { } return true; }
    var _max = (maxNodes > 0) ? maxNodes : WALK_MAX;
    /* ⚠ 超限时**继续递归但不收集**，不能直接 return。
     *   原来直接 return 会砍掉整棵子树：实测 400 行 × 4 列的大树，目标在深度 10，
     *   但父链每层都 push 节点，1500 个名额在走到深度 10 之前就用完了 →
     *   findByText 即使把上限设成 1e9 也找不到（瓶颈是剪枝方式，不是 maxNodes）。
     *   现在：collected=false 时照旧往下走，只是不往 out 里塞。 */
    var _collect = out.length < _max;
    var _cut = !_collect;
    /* trunc 原来只挂在函数对象上（隐式全局状态）：调用方必须自己记得先复位再读，
     * 忘了就是「上一轮的 truncated 泄漏到这一轮」。现在同时维护函数属性（兼容老调用点）
     * 和返回值（新调用点用返回值，不再依赖全局状态）。 */
    if (_cut) { try { walk.trunc = true; } catch (e) { } }
    /* 截断时 truncated 必须为真：原来只在上界判断里置位，正好到 1500 个节点时
     * 后面没有更多子节点可走，trunc 保持 false → 回包谎报「完整」。 */
    /* ⚠ 只减**自己**的 scrollX/scrollY，不要再减父的：
     *   父的滚动量已经体现在子视图的 left/top 里了（scrollTo 不会改子视图的 left）。
     *   原来这里减的是「自己的 scroll」，看似没问题，但 walk 传给子节点的是算好的绝对坐标，
     *   子节点再减自己的 scroll —— 本身是对的。真正的问题是：
     *   视图被搬进浮窗后，某些容器（如 Dialog 的 MDRootLayout）scrollX 会残留一个巨大的值
     *   （实测 524226），而它的子视图 left 是正常值（509/693），减完就变成 -523717。
     *   这种「容器已不在原窗口、滚动量失效」的情况必须识别出来并忽略。 */
    /* scrollX/scrollY 只在「数值合理」时才采信。
     * ⚠ 不能用 computeHorizontalScrollRange() 之类判：实测每个调用 400-440μs，
     *   是普通 JNI 的 150 倍，每个节点 4 个调用就是 1.6ms —— 2000 节点要 3.2 秒，
     *   这正是「tap 按文本要 1 秒」的真正原因（不是树遍历慢，是这几个调用慢）。
     * ⚠ 也不能用 canScrollHorizontally()：它只看 scrollX>0，残值也会返回 true。
     *
     * 用「scrollX 的绝对值不超过自身宽度」判：真实滚动偏移不可能超过视图宽度，
     * 而残值（实测 MDButton scrollX=524226、宽 184）会被正确排除。开销 10.5μs。 */
    /* 坐标/可见性交给 nodePos（walk 和 findByText 共用同一套算法）。
     * ⚠ 它返回的是复用对象，必须立刻把字段读走。 */
    var _p = nodePos(root, ox, oy, pv, sx, sy);
    var w = _p.w, h = _p.h, x = _p.x, y = _p.y, vis = _p.vis;
    var isGroup = root instanceof android.view.ViewGroup;
    /* ⚠ 只在**要收集**时才做这些贵调用：
     *   getText() 走 JNI、getId()+getResourceEntryName() 走资源表、getClass() 也要建代理。
     *   不收集的节点（超过 max 之后的部分）算了也没人用 —— 原实现无条件算，白烧一遍。 */
    if (_collect) {
        var txt = "";
        try { if (root instanceof android.widget.TextView) txt = str(root.getText()); } catch (e) { }
        var id = "";
        try {
            var rid = root.getId();
            if (rid && rid !== -1) {
                /* id → 资源名要查资源表（实测 10μs），而列表项里同一个 id 会重复出现很多次。
                 * 缓存起来：命中就 0 开销，未命中才查。缓存上限 200，防止异常页面撑爆。 */
                id = _idNameCache[rid];
                if (id === undefined) {
                    try { id = str(context.getResources().getResourceEntryName(rid)); }
                    catch (eRid) { id = ""; }
                    if (_idNameCacheSize < 200) { _idNameCache[rid] = id; _idNameCacheSize++; }
                }
            }
        } catch (e) { }
        /* isClickable() 只调一次，复用给「要不要收集」和「节点字段」两处。 */
        var clickable = false;
        try { clickable = root.isClickable(); } catch (eCk) { }
        if (txt || clickable || id || !isGroup) {
            /* withPrivate=false 时（query）不塞 _v/_full —— 那样 query 拿到就能直接序列化，
             * 不用再做「遍历 1500 个节点、每个键 charAt 判断、新建 1500 个对象」的后处理。
             * withPrivate=true 时（findByText）才带上，用于命中后的触摸派发和全文匹配。 */
            var viewClass = root.getClass(), className = classNames.get(viewClass);
            if (className == null) {
                className = String(viewClass.getSimpleName());
                classNames.put(viewClass, className);
            }
            var nd = {
                d: depth, cls: String(className),
                x: x, y: y, w: w, h: h, cx: x + Math.round(w / 2), cy: y + Math.round(h / 2),
                vis: vis, click: clickable, en: root.isEnabled(), focus: root.isFocused(),
                text: txt.length > 40 ? txt.substring(0, 40) + "…" : txt, id: id
            };
            if (withPrivate) {
                nd._v = root;      // View 引用（不能进 JSON）
                nd._full = txt;    // 未截断原文（text 只留 40 字，按文本定位要用全文）
            }
            out.push(nd);
        }
    }
    if (isGroup) {
        var _scW = effScroll(root);   // 父级的滚动量体现在子内容上（只减一次，子节点不再重复减）
        var _sxOut = sx * (root.getScaleX ? (Number(root.getScaleX()) || 1) : 1);
        var _syOut = sy * (root.getScaleY ? (Number(root.getScaleY()) || 1) : 1);
        for (var i = 0; i < root.getChildCount(); i++) {
            /* 子树返回 true（被截断）就往上透传，别让它被父层的 false 盖掉。 */
            if (walk(root.getChildAt(i), depth + 1, x - _scW.x * _sxOut, y - _scW.y * _syOut, out, vis, maxNodes, withPrivate, _sxOut, _syOut, classNames)) _cut = true;
        }
    }
    return _cut;
}

/* tap/setText 共用：file 限定 → 空候选统一报错。
 * ⚠ 给了 file 却没匹配必须返回空数组（findItem 会兜底到当前项，那会张冠李戴）。 */
/* tap/setText 共用的空候选报错文案（必须在 pickCands 之前声明：var 不提升赋值，
 * 虽然调用时机上没问题，但提前声明避免读代码时的困惑）。 */
var _errNoHosted = "当前没有已托管的界面";

function isWrapInHostArea(it) {
    if (!it || !it.wrap) return true;   // 兼容未创建 wrap 的隔离单元测试对象
    if (!win || !win.hostArea) return true;
    try {
        var wp = it.wrap.getParent ? it.wrap.getParent() : null;
        if (!wp) return false;
        if (akey(wp) === akey(win.hostArea)) return true;
        var p = wp;
        for (var g = 0; g < 10 && p; g++) {
            if (akey(p) === akey(win.hostArea)) return true;
            p = p.getParent ? p.getParent() : null;
        }
        return false;
    } catch (e) { return true; }
}

function isItemOperable(it) {
    if (!it || it.dead || it.restoring || it.hosting) return false;
    if (!it.hosted || !it.v) return false;
    if (it.live) {
        return it.kind === "win" && !!it.decor;
    }
    return isWrapInHostArea(it);
}

/* 统一目标解析：支持 targetId / name / file（全部给出时 AND 匹配），禁止歧义时猜第 1 项。
 * opts: { requireOperable?: boolean, allowLive?: boolean, kind?: "act"|"win", requireSelector?: boolean } */
function resolveTarget(o, opts) {
    o = o || {};
    opts = opts || {};
    var nm = str(o.name), fl = str(o.file), tid = str(o.targetId);
    var hasSel = !!(nm || fl || tid);
    if (opts.requireSelector && !hasSel) {
        return { err: "需要指定 name、file 或 targetId" };
    }
    if (!hasSel) {
        var curIt = topItem();
        if (!curIt) return { err: _errNoHosted };
        if (opts.kind && curIt.kind !== opts.kind) return { err: "当前目标类型不匹配: " + curIt.kind };
        if (opts.allowLive === false && curIt.live) return { err: "live 直连窗口不支持此操作: " + curIt.name };
        if (opts.requireOperable && !isItemOperable(curIt)) return { err: _errNoHosted };
        return { item: curIt };
    }
    var cands = matchItems(nm, fl, tid, { kind: opts.kind });
    if (!cands.length) {
        var selParts = [];
        if (tid) selParts.push("targetId=" + tid);
        if (fl) selParts.push("file=" + fl);
        if (nm) selParts.push("name=" + nm);
        return { err: (opts.requireOperable ? _errNoHosted : "没找到目标界面") + "（" + selParts.join(", ") + "）" };
    }
    var picked = null;
    if (cands.length === 1 || tid) {
        picked = cands[0];
    } else if (nm && !fl) {
        var exactNm = [];
        for (var i = 0; i < cands.length; i++) {
            if (str(cands[i].name) === nm) exactNm.push(cands[i]);
        }
        if (exactNm.length === 1) picked = exactNm[0];
    }
    if (!picked) {
        var ids = [];
        for (var j = 0; j < cands.length; j++) {
            ids.push((cands[j].targetId || ("#" + j)) + ":" + cands[j].name + (cands[j].file ? "(" + cands[j].file + ")" : ""));
        }
        return { err: "匹配到多个目标界面（请传 targetId 消歧）: " + ids.join(", "), ambiguous: true };
    }
    if (opts.allowLive === false && picked.live) {
        return { err: "live 直连窗口不支持此操作: " + picked.name };
    }
    if (opts.requireOperable && !isItemOperable(picked)) {
        return { err: _errNoHosted + "（" + picked.name + " 当前未托管或不可用）" };
    }
    return { item: picked };
}

function targetItem(o) {
    if (!o || (!o.name && !o.file && !o.targetId)) return currentItem();
    return findItem(str(o.name), str(o.file), str(o.targetId));
}

function pickCands(o) {
    o = o || {};
    var cands;
    if (o.file || o.name || o.targetId) {
        var rt = resolveTarget(o, { requireOperable: true });
        if (rt.err) return { err: rt.err };
        cands = [rt.item];
    } else {
        cands = candidates();
    }
    if (!cands.length) {
        var _sel = o.targetId ? "targetId=" + o.targetId : (o.file ? "file=" + o.file : (o.name ? "name=" + o.name : ""));
        return { err: _errNoHosted + (_sel ? "（" + _sel + "）" : "") };
    }
    /* T12/T10（真机）：顶层有弹窗（Dialog/PopupWindow）时，未显式指定目标的文本/坐标操作
     * 默认只作用在弹窗上，不能穿过弹窗点到/写到背景页（底下的按钮仍可被直接派发触摸，
     * 真机上会点中弹窗后面的页面、叠出第二个弹窗）。确需操作背景页请显式传 targetId/file。 */
    var _topWin = false;
    if (!(o.file || o.name || o.targetId)) {
        var _wins = [];
        for (var _wi = 0; _wi < cands.length; _wi++) {
            var _wc = cands[_wi];
            if (_wc && !_wc.dead && _wc.kind === "win") _wins.push(_wc);
        }
        if (_wins.length) { cands = _wins; _topWin = true; }
    }
    return { cands: cands, topWin: _topWin };
}

/* 候选界面：最上面优先。叠着显示时看得见的按钮往往属于弹窗那项，而 current 还指着底下的页面。 */
function candidates() {
    var out = [];
    var c = topItem();
    if (c && isItemOperable(c)) out.push(c);
    for (var i = reg.length - 1; i >= 0; i--) {
        var x = reg[i];
        if (!isItemOperable(x)) continue;
        if (out.length && out[0] === x) continue;
        out.push(x);
    }
    return out;
}

/* 按文本找控件。三级优先：可见且有尺寸 → 有尺寸 → 随便一个（只用于报错信息）。
 * ⚠ 必须排除 w/h=0 的节点：滚动区/未展开容器里的控件 getWidth() 是 0，
 *   按它算出的中心点是 (0,0)，点击会落在空白处。
 *   这类节点只能证明"存在"，不能拿来点。 */
/* 按文本找控件。三级评分选最优：完全相等 +100、可点击 +50、可见 +20，同分按先序。
 *
 * ⚠ 流式实现（不建中间数组）：原写法 walk(it.v, ..., 1e9, true) 会为整棵树建节点对象，
 *   5000 节点 = 5000 个带 _v(View 代理) 和 _full(全文) 的对象，单次 tap 几秒 + 大量临时内存。
 *   瓶颈在建对象，不在遍历 —— 改成边遍历边比，只留最优的那一个。
 * ⚠ 必须排除 w/h=0 的节点：滚动区/未展开容器里的控件 getWidth() 是 0，
 *   按它算出的中心点是 (0,0)，点击会落在空白处。这类节点只能证明「存在」，不能拿来点。
 * ⚠ 用全文匹配（不是截到 40 字的 text）：长文本的末尾关键字只能靠全文找到。
 * ⚠ 不能只取先序第一个命中：页面标题含目标文字时会点错（实测标题改成「已提交」后，
 *   tap{text:"提交"} 命中标题而不是下面真正的按钮）。 */
function findByText(it, text, opts) {
    if (!it || !it.v || !text) return null;
    var allowHidden = !!(opts && opts.offscreen);
    var best = null, bestScore = -1e9, idx = 0;
    var hiddenBest = null, hiddenScore = -1e9, hiddenCount = 0;
    (function rec(root, depth, ox, oy, pv, sx, sy) {
        if (!root || depth > WALK_MAX_DEPTH) return;
        if (sx === undefined || sx === null) sx = 1;
        if (sy === undefined || sy === null) sy = 1;
        /* 坐标/可见性交给 nodePos（与 walk 同一套算法）。复用对象，立刻读走。 */
        var _p = nodePos(root, ox, oy, pv, sx, sy);
        var w = _p.w, h = _p.h, x = _p.x, y = _p.y, vis = _p.vis;
        var i = idx++;
        /* 只有「有尺寸」的节点才可能是可点击目标 —— 直接在这里过滤掉，省掉后面的 hasSize 判断。 */
        if (w > 0 && h > 0) {
            var txt = "";
            try { if (root instanceof android.widget.TextView) txt = str(root.getText()); } catch (e) { }
            if (txt && txt.indexOf(text) >= 0) {
                var ck = false;
                try { ck = root.isClickable(); } catch (eCk) { }
                var sc = 0;
                if (txt === text) sc += 100;          // 完全相等最强
                if (ck) sc += 50;                     // 可点击优先
                if (vis) sc += 20;                    // 可见优先
                sc -= i * 0.001;                      // 同分时先序优先（稳定）
                var cand = {
                    cls: String(root.getClass().getSimpleName()),
                    x: x, y: y, w: w, h: h,
                    cx: x + Math.round(w / 2), cy: y + Math.round(h / 2),
                    vis: vis, click: ck,
                    text: txt.length > 40 ? txt.substring(0, 40) + "…" : txt,
                    _v: root,          // View 引用（不能进 JSON）
                    _full: txt         // 未截断原文（text 只留 40 字）
                };
                if (!vis && !allowHidden) {
                    /* 默认只选可见目标：隐藏/离屏的精确同文项不得抢走可见可点子串（X11）；记下数量用于提示 */
                    hiddenCount++;
                    if (sc > hiddenScore) { hiddenScore = sc; hiddenBest = cand; }
                } else if (sc > bestScore) {
                    bestScore = sc;
                    best = cand;
                }
            }
        }
        if (root instanceof android.view.ViewGroup) {
            var _scF = effScroll(root);
            var _sxF = sx * (root.getScaleX ? (Number(root.getScaleX()) || 1) : 1);
            var _syF = sy * (root.getScaleY ? (Number(root.getScaleY()) || 1) : 1);
            for (var k = 0; k < root.getChildCount(); k++) rec(root.getChildAt(k), depth + 1, x - _scF.x * _sxF, y - _scF.y * _syF, vis, _sxF, _syF);
        }
    })(it.v, 0, 0, 0, undefined, 1, 1);
    if (best) return best;
    if (hiddenCount > 0) return { __hiddenOnly: true, count: hiddenCount, _v: hiddenBest ? hiddenBest._v : null, text: hiddenBest ? hiddenBest._full : text };
    return null;
}

/* 摘掉 watchTouch 挂上去的触摸监听器。
 * ⚠ 必须按 TAG_TOUCH 标记逐个摘，不能 `setOnTouchListener(null)` 一把撸 —— 那会把应用自己
 *   挂的监听器也清掉。也**不能只丢引用**（原来 doUnhost 里只写了 item.touch = null）：
 *   控件上的监听器还在、闭包还持有 item，还原回宿主后这些控件一直带着我们的钩子。 */
/* 摘掉这一项挂上去的所有监听器（焦点 + 触摸 + 弹窗 detach）。
 * prune（清死项）和 doUnhost（还原）都要做，且顺序要求一致：
 * ⚠ 必须在**摘视图之前**摘，视图一旦 detach，getViewTreeObserver() 会换成另一个对象，
 *   往新对象上 remove 不报错但什么也没摘（见 unwatchFocus 的说明）。 */
function dropItemListeners(it) {
    if (!it) return;
    if (it.winLsn && it.decor) {
        try { it.decor.removeOnAttachStateChangeListener(it.winLsn); } catch (e) { }
        it.winLsn = null;
    }
    try { unwatchFocus(it); } catch (e) { }
    try { unwatchTouch(it); } catch (e) { }
}

function unwatchTouch(it) {
    if (!it || !it.v) return;
    if (!it.touch) return;
    (function rec(v, d) {
        if (!v || d > 14) return;
        try {
            if (v.getTag && v.getTag(TAG_TOUCH) != null) {
                var curL = touchListenerOf(v);
                if (curL && curL === it.touch) {
                    var orig = null;
                    try { orig = v.getTag(TAG_TOUCH_ORIG); } catch (eO) { }
                    try { v.setOnTouchListener(orig || null); } catch (eS) { }
                }
                try { v.setTag(TAG_TOUCH, null); v.setTag(TAG_TOUCH_ORIG, null); } catch (eC) { }
            }
        } catch (e) { }
        if (v instanceof android.view.ViewGroup) {
            try { for (var i = 0; i < v.getChildCount(); i++) rec(v.getChildAt(i), d + 1); } catch (e2) { }
        }
    })(it.v, 0);
    it.touch = null;
}

/* 从命中节点往上找最近的「可点击且有尺寸」的祖先。
 * 为什么需要：findByText 命中的常常是**文本 TextView**，而真正的点击逻辑在父容器上
 *   （BottomNavigationItemView、RecyclerView 的 item、各种自定义行）。
 *   TextView 自己 isClickable()=false，直接给它派发触摸事件等于扔进黑洞 ——
 *   点「卡密管理」tab 返回成功，但 tab 根本没切过去。
 * 找到可点击祖先就把事件喂给它，坐标用它的中心点（整块热区都能点）。 */
function clickableAncestor(node, rootView) {
    /* 两种入参都吃：View 本身（流式 findByText 只回 View）或带 _v 的节点对象（老调用点）。 */
    var v = null;
    if (node) { try { v = (node._v !== undefined) ? node._v : node; } catch (e) { v = node; } }
    if (!v) return null;
    var guard = 0;
    while (v && guard++ < 20) {
        try {
            if (v.isClickable() && v.getWidth() > 0 && v.getHeight() > 0) return v;
        } catch (e) { }
        if (v === rootView) break;
        var up = null;
        try { up = v.getParent(); } catch (e) { }
        if (!(up instanceof android.view.View)) break;
        v = up;
    }
    return null;
}

/* 找出「包住这个坐标点」的 EditText（坐标 tap 后补焦点用）。
 * 坐标 tap 走的是 {x,y} 分支，那里没有命中节点信息，只能按坐标反查。 */
function editAt(rootView, x, y) {
    var found = null;
    /* 坐标与 walk/query 同一套：父级可见原点 + left/top，下降时减父级滚动（不再对自身 scroll 做「超过一屏就归零」）。 */
    (function rec(v, ox, oy, d, sx, sy) {
        if (!v || found || d > WALK_MAX_DEPTH) return;
        if (sx === undefined || sx === null) sx = 1;
        if (sy === undefined || sy === null) sy = 1;
        var txv = 0, tyv = 0;
        try { txv = v.getTranslationX ? (Number(v.getTranslationX()) || 0) : 0; } catch (eTxv) { }
        try { tyv = v.getTranslationY ? (Number(v.getTranslationY()) || 0) : 0; } catch (eTyv) { }
        var vx = ox + ((v.getLeft ? v.getLeft() : 0) + txv) * sx;
        var vy = oy + ((v.getTop ? v.getTop() : 0) + tyv) * sy;
        var vw = v.getWidth() * sx, vh = v.getHeight() * sy;
        var inside = (x >= vx && x < vx + vw && y >= vy && y < vy + vh);
        if (inside && (v instanceof android.widget.EditText)) { found = v; return; }
        if (v instanceof android.view.ViewGroup && vw > 0) {
            var sc = effScroll(v);
            var sxOut = sx * (v.getScaleX ? (Number(v.getScaleX()) || 1) : 1);
            var syOut = sy * (v.getScaleY ? (Number(v.getScaleY()) || 1) : 1);
            for (var i = 0; i < v.getChildCount(); i++) rec(v.getChildAt(i), vx - sc.x * sxOut, vy - sc.y * syOut, d + 1, sxOut, syOut);
        }
    })(rootView, 0, 0, 0, 1, 1);
    return found;
}

/* 派发触摸。
 * to     = 拖动终点 [x2,y2]（给了就发 MOVE 序列）
 * holdMs = 长按保持毫秒（>0 时 DOWN 与 UP 之间真的隔开这么久）。
 *
 * ⚠ 关于 eventTime：默认路径 DOWN/UP 用同一 eventTime（时间差 0），
 *   靠时间差判长按/双击的控件会失灵。这是刻意的 —— viewhost 的定位是「程序化操作界面」
 *   而不是「模拟真人手势」，重算整条事件时间序列风险高于收益。
 *   但「长按」是真实需求（长按删除、长按菜单），所以给一个**显式**开关 holdMs：
 *   只在调用方明确要长按时才把 DOWN/UP 的时间差拉开，默认行为一个字节都不变。
 *
 * ⚠ 长按**不能**在 UI 线程里 sleep 等：View 的长按检测是 DOWN 时 post 一个
 *   CheckForLongPress Runnable 到消息队列，靠 UI 线程空闲时执行它来判定。
 *   在 UI 线程里 sleep 会把那个 Runnable 一起堵住 → 长按永远不触发（实测长按计数恒为 0）。
 *   正确做法：DOWN 投递到 UI 线程 → 脚本线程 sleep → UP 再投递一次，
 *   中间 UI 线程是空闲的，CheckForLongPress 能正常跑。 */
/* 采样触摸目标的焦点/挂载状态（用于长按期间失焦/脱离时补 CANCEL，不补 UP/单击） */
function touchFocusState(v) {
    var out = { wf: null, foc: null, att: null };
    try { if (v && typeof v.hasWindowFocus === "function") out.wf = !!v.hasWindowFocus(); } catch (e1) { }
    try { if (v && typeof v.isFocused === "function") out.foc = !!v.isFocused(); } catch (e2) { }
    try { if (v && typeof v.isAttachedToWindow === "function") out.att = !!v.isAttachedToWindow(); } catch (e3) { }
    return out;
}
function sendTouch(v, x, y, to, holdMs, reqCtx) {
    if (reqCtx && isReqExpired(reqCtx)) throw new Error("请求已过期或取消，未派发触摸");
    var t = now();
    var _hold = (holdMs > 0) ? Math.round(holdMs) : 0;
    if (_hold > 0 && !to) {
        var _downTime = -1;
        var downSent = false;
        var focusSnap = null;
        var downConsumed = false, upConsumed = false;
        var sendCancel = function () {
            if (!downSent) return;
            try {
                onUiSync(function () {
                    var _dt = (_downTime > 0) ? _downTime : now();
                    var c0 = android.view.MotionEvent.obtain(_dt, now(), android.view.MotionEvent.ACTION_CANCEL, x, y, 0);
                    try { v.dispatchTouchEvent(c0); } finally { try { c0.recycle(); } catch (eC0) { } }
                }, 1500);
            } catch (eCan) { L("长按补发 ACTION_CANCEL 失败: " + eCan); }
        };
        onUiSync(function () {
            _downTime = now();
            var d0 = android.view.MotionEvent.obtain(_downTime, _downTime, android.view.MotionEvent.ACTION_DOWN, x, y, 0);
            try {
                downConsumed = !!v.dispatchTouchEvent(d0);
                downSent = true;
                focusSnap = touchFocusState(v);
            } finally {
                try { d0.recycle(); } catch (e0) { }
            }
        }, 3000, reqCtx);
        var heldEnd = monoNow() + _hold;
        while (monoNow() < heldEnd) {
            if (reqCtx && isReqExpired(reqCtx)) {
                sendCancel();
                throw new Error("长按期间请求过期或被取消，已发送 ACTION_CANCEL");
            }
            var slice = Math.min(500, heldEnd - monoNow());
            if (slice > 0) {
                try { sleep(slice); } catch (eS) {
                    sendCancel();
                    throw new Error("长按等待被打断: " + eS);
                }
            }
            /* T11 失焦：原本有焦点/挂载，长按中途丢了 → 补 CANCEL，绝不补 UP/单击 */
            if (focusSnap) {
                var curF = touchFocusState(v);
                var lostF = (focusSnap.wf === true && curF.wf === false)
                    || (focusSnap.foc === true && curF.foc === false)
                    || (focusSnap.att === true && curF.att === false);
                if (lostF) {
                    sendCancel();
                    downSent = false;
                    throw new Error("长按期间目标失焦或脱离窗口，已发送 ACTION_CANCEL");
                }
            }
            renewLease(true, Date.now() + Math.max(2500, (heldEnd - monoNow()) + 1500), "tap-hold");
        }
        try {
            onUiSync(function () {
                var _dt = (_downTime > 0) ? _downTime : now();
                var u0 = android.view.MotionEvent.obtain(_dt, now(), android.view.MotionEvent.ACTION_UP, x, y, 0);
                try { upConsumed = !!v.dispatchTouchEvent(u0); } finally { try { u0.recycle(); } catch (e1) { } }
            }, 3000, reqCtx);
        } catch (eUp) {
            sendCancel();
            throw eUp;
        }
        return { dispatched: true, consumed: !!(downConsumed || upConsumed) };
    }
    var d = android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, x, y, 0);
    var dConsumed = false, uConsumed = false;
    if (!to) {
        var u = null;
        try {
            dConsumed = !!v.dispatchTouchEvent(d);
            u = android.view.MotionEvent.obtain(t, t + 60, android.view.MotionEvent.ACTION_UP, x, y, 0);
            uConsumed = !!v.dispatchTouchEvent(u);
        } finally {
            try { d.recycle(); } catch (e1) { }
            try { if (u) u.recycle(); } catch (e2) { }
        }
        return { dispatched: true, consumed: !!(dConsumed || uConsumed) };
    }
    /* T11：滑动按帧执行 —— DOWN 投递到 UI 线程，脚本线程按真实时间 sleep 后逐帧投 MOVE，最后 UP。
     * 不再在一个 UI 任务里瞬发全部 MOVE；downTime 保持首帧时间；异常/取消/过期时补发 ACTION_CANCEL 并回收事件。 */
    var steps = 14, ms = 260, stepMs = Math.max(8, Math.round(ms / steps));
    var downTime = -1, downSent = false, dConsumed = false, uConsumed = false, frames = 0;
    var cancelSwipe = function () {
        if (!downSent) return;
        downSent = false;
        try {
            onUiSync(function () {
                var _dt = (downTime > 0) ? downTime : now();
                var c0 = android.view.MotionEvent.obtain(_dt, now(), android.view.MotionEvent.ACTION_CANCEL, x, y, 0);
                try { v.dispatchTouchEvent(c0); } finally { try { c0.recycle(); } catch (eC0) { } }
            }, 1500);
        } catch (eCan) { L("滑动补发 ACTION_CANCEL 失败: " + eCan); }
    };
    onUiSync(function () {
        downTime = now();
        var d0 = android.view.MotionEvent.obtain(downTime, downTime, android.view.MotionEvent.ACTION_DOWN, x, y, 0);
        try { dConsumed = !!v.dispatchTouchEvent(d0); downSent = true; } finally { try { d0.recycle(); } catch (e0) { } }
    }, 3000, reqCtx);
    var swipeStart = monoNow();
    try {
        for (var i = 1; i <= steps; i++) {
            if (reqCtx && isReqExpired(reqCtx)) { cancelSwipe(); throw new Error("滑动期间请求过期或被取消，已发送 ACTION_CANCEL"); }
            var targetAt = swipeStart + ms * i / steps;
            var waitSlice = targetAt - monoNow();
            if (waitSlice > 0) {
                try { sleep(waitSlice); } catch (eS) { cancelSwipe(); throw new Error("滑动等待被打断: " + eS); }
            }
            renewLease(true, Date.now() + 3000, "swipe");
            var px = Math.round(x + (to[0] - x) * i / steps);
            var py = Math.round(y + (to[1] - y) * i / steps);
            (function (mx, my) {
                onUiSync(function () {
                    var mv = android.view.MotionEvent.obtain(downTime > 0 ? downTime : now(), now(), android.view.MotionEvent.ACTION_MOVE, mx, my, 0);
                    try { v.dispatchTouchEvent(mv); } finally { try { mv.recycle(); } catch (eM) { } }
                }, 3000, reqCtx);
            })(px, py);
            frames++;
        }
        var upX = Math.round(to[0]), upY = Math.round(to[1]);
        try {
            onUiSync(function () {
                var u0 = android.view.MotionEvent.obtain(downTime > 0 ? downTime : now(), now(), android.view.MotionEvent.ACTION_UP, upX, upY, 0);
                try { uConsumed = !!v.dispatchTouchEvent(u0); } finally { try { u0.recycle(); } catch (eU) { } }
            }, 3000, reqCtx);
        } catch (eUp) { cancelSwipe(); throw eUp; }
        downSent = false;
        return { dispatched: true, consumed: !!(dConsumed || uConsumed), frames: frames, durationMs: Math.round(monoNow() - swipeStart) };
    } catch (eSw) {
        cancelSwipe();
        throw eSw;
    }
}

function editTexts(it, maxBoxes) {
    var out = [];
    var cap = maxBoxes || 500;
    var truncated = false;
    (function rec(v, d) {
        if (!v || d > WALK_MAX_DEPTH) return;
        if (out.length >= cap) { truncated = true; return; }
        try {
            if (v instanceof android.widget.EditText) {
                if (out.length >= cap) { truncated = true; return; }
                out.push(v);
            }
        } catch (e) { }
        if (v instanceof android.view.ViewGroup) {
            for (var i = 0; i < v.getChildCount(); i++) {
                rec(v.getChildAt(i), d + 1);
                if (truncated) return;
            }
        }
    })(it.v, 0);
    out.truncated = truncated;
    return out;
}
function firstText(v, d) {
    if (!v || d > 4) return "";
    try { if (v instanceof android.widget.TextView) { var t = str(v.getText()); if (t) return t; } } catch (e) { }
    if (v instanceof android.view.ViewGroup) {
        for (var i = 0; i < v.getChildCount(); i++) {
            var r = firstText(v.getChildAt(i), d + 1);
            if (r) return r;
        }
    }
    return "";
}
/* 输入框的"最近标签"：同层往前找最近的文本，没有再往后，还没有就上移一层。最多 4 层。
 * 不能写成"同级任一段文本算命中"：平铺布局 [用户名][框0][备注][框1] 皆为兄弟，
 * 那样"备注"会同时命中框 0，字就填到错误的框里了。 */
function nearLabel(et) {
    var v = et;
    for (var up = 0; up < 4; up++) {
        var p = null;
        try { p = v.getParent(); } catch (e) { }
        if (!p || !(p instanceof android.view.ViewGroup)) return "";
        var k = -1, n = 0;
        /* 用 identityHashCode 比：Rhino 每次 getChildAt 返回的可能是新代理，
         * === 判不稳（README 第 7 条）。这里判错会让「最近标签」永远找不到 → setText 按标签定位失效。 */
        try {
            var _vh = java.lang.System.identityHashCode(v);
            n = p.getChildCount();
            for (var i = 0; i < n; i++) {
                var _ch = p.getChildAt(i);
                if (_ch && java.lang.System.identityHashCode(_ch) === _vh) { k = i; break; }
            }
        } catch (e) { }
        if (k >= 0) {
            for (var b = k - 1; b >= 0; b--) { var tb = firstText(p.getChildAt(b), 0); if (tb) return tb; }
            for (var f = k + 1; f < n; f++) { var tf = firstText(p.getChildAt(f), 0); if (tf) return tf; }
        }
        v = p;
    }
    return "";
}

/* ================= 12. 搬之前的预检 ================= */
/* Compose 的树搬出去必崩进程（AbstractComposeView.onMeasure 找不到 ViewTreeLifecycleOwner），
 * AndroidX 控件补 owner 就能搬。判断口径跟旧版一致，只是把 150 行压到 40 行。 */
var OWNERS = ["androidx.lifecycle.ViewTreeLifecycleOwner",
              "androidx.lifecycle.ViewTreeViewModelStoreOwner",
              "androidx.savedstate.ViewTreeSavedStateRegistryOwner"];

function precheck(v) {
    var hits = [], compose = 0, visited = 0, truncated = false;
    try {
        (function rec(n, d) {
            if (!n || compose > 0) return;
            if (d > WALK_MAX_DEPTH || visited >= MAX_PRECHECK_NODES) { truncated = true; return; }
            visited++;
            var cn = "";
            try { cn = String(n.getClass().getName()); } catch (e) { }
            if (cn.indexOf("androidx.compose") >= 0 || cn.indexOf("ComposeView") >= 0) {
                if (hits.length < 8) hits.push(cn);
                compose++;
                return;
            }
            if (cn.indexOf("androidx.") >= 0 && hits.length < 8) hits.push(cn);
            if (n instanceof android.view.ViewGroup) {
                for (var i = 0; i < n.getChildCount(); i++) {
                    rec(n.getChildAt(i), d + 1);
                    if (compose > 0 || truncated) return;
                }
            }
        })(v, 0);
    } catch (e) { truncated = true; }
    if (compose > 0) {
        return { ok: false, reason: "compose", advice: "Compose 界面搬出去必崩进程（补 owner 也救不了）→ 用 {\"op\":\"start\"} 起真窗口" };
    }
    if (truncated) {
        return { ok: false, unknown: true, reason: "precheck_truncated", advice: "视图树超出预检预算（" + visited + " 节点 / 深度上限），无法确认是否含 Compose（可传 force:true 强制尝试）" };
    }
    if (!hits.length) return { ok: true, owners: false };
    return { ok: true, owners: true };
}

function injectOwners(view, act) {
    if (!view || !act) return 0;
    var n = 0, CL = context.getClassLoader();
    for (var i = 0; i < OWNERS.length; i++) {
        try {
            var k = CL.loadClass(OWNERS[i]);
            var ms = k.getDeclaredMethods(), m = null;
            for (var j = 0; j < ms.length; j++) {
                if (String(ms[j].getName()) === "set" && ms[j].getParameterTypes().length === 2) { m = ms[j]; break; }
            }
            if (!m) continue;
            m.setAccessible(true);
            m.invoke(null, view, act);
            n++;
        } catch (e) { }
    }
    return n;
}

/* ================= 13. UI 线程同步执行（带期限、取消重验，超时后不再补执行） ================= */
function onUiSync(fn, ms, reqCtx) {
    if (reqCtx && isReqExpired(reqCtx)) {
        throw new Error("请求已过期或被取消，未投递 UI 任务");
    }
    var effMs = ms || 4000;
    if (reqCtx) effMs = Math.min(effMs, Math.max(1, reqRemainingMs(reqCtx)));
    var done = false, out = null, err = null;
    var ctx = { cancelled: false, started: false, deadlineMono: monoNow() + effMs };
    post(function () {
        if (ctx.cancelled || monoNow() > ctx.deadlineMono || (reqCtx && isReqExpired(reqCtx))) {
            ctx.cancelled = true;
            done = true;
            return;
        }
        ctx.started = true;
        try { out = fn(ctx); } catch (e) { err = String(e); }
        done = true;
    });
    waitFor(function () {
        if (done) return true;
        if (reqCtx && isReqExpired(reqCtx)) return true;
        return false;
    }, effMs, 10);
    if (!done || !ctx.started) {
        ctx.cancelled = true;
        throw new Error((reqCtx && isReqExpired(reqCtx)) ? "请求已过期或被取消（UI 未执行）" : "UI 线程超时（浮窗没响应）");
    }
    if (err) throw new Error(err);
    return out;
}

/* ================= 14. 指令 ================= */
/* 每条指令一个函数：(o, r) → 往 r 里写 r.data 或 r.err。查表分派，加指令只需加一行。 */
var CMD = {};

CMD.state = function (o, r) {
    var curIt = currentItem();
    var hs = hostedItems();
    var items = [];
    var liveN = 0;
    for (var i = 0; i < reg.length; i++) {
        var x = reg[i];
        if (x.dead) continue;
        if (x.live) liveN++;
        var phase = x.hostState || (x.live ? "live" : x.restoring ? "restoring" : x.hosting ? "hosting" : x.hosted ? "hosted" : (x.blocked ? "failed" : "idle"));
        items.push({
            targetId: x.targetId || ("item-" + (x.seq || i)),
            name: x.name, kind: x.kind, file: x.file || null,
            engineId: (x.engineId !== undefined && x.engineId !== null) ? x.engineId : null,
            hosted: !!x.hosted, hosting: !!x.hosting, restoring: !!x.restoring,
            hostState: phase, hostError: x.hostError || null,
            live: !!x.live, current: (curIt === x),
            translucent: !!x.translucent, hidden: !!(x.hidden && x.hiddenBySelf),
            vw: x.vw || 0, vh: x.vh || 0, blocked: x.blocked || null
        });
    }
    var _busy = null;
    try {
        var _own = readLeaseOwnerObj();
        if (_own && _own.obj && Number(_own.obj.busyUntil || 0) > Date.now()) {
            _busy = { op: _own.obj.op || "", until: Number(_own.obj.busyUntil), remainingMs: Number(_own.obj.busyUntil) - Date.now() };
        }
    } catch (eB) { }
    r.data = {
        serviceId: SERVICE_IDENTITY,
        servicePath: SERVICE_PATH ? normPath(SERVICE_PATH) : null,
        instanceId: INSTANCE_ID,
        pid: android.os.Process.myPid(),
        hosted: hs.length,
        live: liveN, liveCount: liveN, directCount: liveN,
        current: (curIt || {}).name || null,
        currentTargetId: (curIt || {}).targetId || null,
        winW: W, zoom: zoom, scale: appliedScale, folded: folded,
        autoWin: autoWin, hideHost: hideHost, transMode: transMode, transparent: !!transMode,
        busy: _busy,
        rootH: (function () { try { return win.root.getHeight(); } catch (e) { return -1; } })(),
        areaH: (function () { try { return win.hostArea.getVisibility() === 0 ? win.hostArea.getHeight() : 0; } catch (e) { return -1; } })(),
        items: items
    };
};

CMD.host = function (o, r) {
    var it = null;
    if (o.name || o.file || o.targetId) {
        var rt = resolveTarget(o, { requireOperable: false });
        if (rt.err) { r.err = rt.err; return; }
        it = rt.item;
    } else {
        it = currentItem();
        if (!it) { r.err = "没找到界面（现有: " + listItems() + "）"; return; }
    }
    if (!it) { r.err = "没找到目标界面"; return; }
    if (it.live) { r.err = "live 直连窗口本来就在屏幕上，不能/不需要托管: " + it.name; return; }
    /* force 只接受本次显式布尔值，不写进项长期继承 */
    if (o.force !== undefined && o.force !== null && typeof o.force !== "boolean") {
        r.err = "host 的 force 参数必须是布尔值 true 或 false";
        return;
    }
    var forceOnce = (o.force === true);
    if (it.hosted) {
        if (verifyStableMount(it, o._reqCtx)) {
            var i0 = reg.indexOf(it);
            if (i0 >= 0) cur = i0;
            relayout();
            var drawn0 = false;
            try { drawn0 = !!(it.v && it.v.getWidth && it.v.getWidth() > 0 && it.v.getHeight() > 0); } catch (eD0) { }
            r.data = { hosted: it.name, targetId: it.targetId || null, reused: true, mounted: true, drawn: drawn0 };
            return;
        }
        /* 只登记未实际挂载：不得报 reused 成功；清掉假状态重新托管 */
        it.hosted = false;
        it.hostState = "failed";
        it.hostError = "登记为托管但未实际挂载";
    }
    if (!it.v) {
        try { sync(); } catch (e) { }
        if (o.name || o.file || o.targetId) {
            var rt2 = resolveTarget(o, { requireOperable: false });
            if (!rt2.err && rt2.item && !rt2.item.live) it = rt2.item;
        }
    }
    var _started = doHost(it, { force: forceOnce, reqCtx: o._reqCtx });
    if (_started === false && !it.hosting) {
        r.err = "托管没开始：" + (it.blocked ? it.blocked : (it.hostError || (it.v ? "看日志 host fail" : "没有内容视图")));
        return;
    }
    if (!awaitHosted(it, 5000, "host", o._reqCtx)) {
        r.err = "托管没成功（" + (it.blocked || it.hostError || "看日志 host fail") + "）";
        return;
    }
    var drawn = false;
    try { drawn = !!(it.v && it.v.getWidth && it.v.getWidth() > 0 && it.v.getHeight() > 0); } catch (eD) { }
    r.data = { hosted: it.name, targetId: it.targetId || null, reused: false, mounted: true, drawn: drawn };
};

CMD.unhost = function (o, r) {
    var nm = str(o.name), fl = str(o.file), tid = str(o.targetId);
    if (!nm && !fl && !tid) { r.err = "unhost 需要 name、file 或 targetId（全部还原用 restore）"; return; }
    var rt = resolveTarget(o, { requireOperable: true, allowLive: false });
    if (rt.err) { r.err = rt.err; return; }
    var it = rt.item;
    if (it.live) { r.err = "live 直连窗口不能执行 unhost: " + it.name; return; }
    var uRes = doUnhost(it, o._reqCtx);
    if (!uRes || !uRes.ok) {
        r.err = (uRes && uRes.err) ? uRes.err : "unhost 还原失败";
        return;
    }
    r.data = { unhosted: 1, name: it.name, file: it.file || null, targetId: it.targetId || null };
};

CMD.restore = function (o, r) {
    var rr = restoreAll(true, o._reqCtx);
    if (rr && !rr.ok) {
        r.err = "部分界面还原失败: " + (rr.errors ? rr.errors.join("; ") : "未知错误");
        return;
    }
    r.data = { ok: 1, restored: rr ? rr.restored : 0 };
};

CMD.query = function (o, r) {
    var rt = resolveTarget(o, { requireOperable: true });
    if (rt.err) { r.err = rt.err; return; }
    var it = rt.item;
    var out = [];
    var _qmax = WALK_MAX;
    if (o.max !== undefined && o.max !== null) {
        var _qm = Math.round(Number(o.max));
        if (isNaN(_qm) || _qm <= 0) {
            r.err = "query 的 max 无效: " + o.max + "（需正整数，上限 5000）";
            return;
        }
        _qmax = Math.min(_qm, 5000);
    }
    var _cut = walk(it.v, 0, 0, 0, out, undefined, _qmax, false);
    r.data = { name: it.name, targetId: it.targetId || null, nodes: out, truncated: !!_cut };
};

CMD.resize = function (o, r) {
    var w = parseFloat(o.w), sc = parseFloat(o.scale);
    var nw = 0;
    if (!isNaN(sc) && sc > 0) nw = dp(1080 * sc);        // scale: 0.5 = 屏幕的一半
    else if (!isNaN(w) && w > 0) nw = dp(w);             // w: 1080 基准 px
    if (!nw) { r.err = "resize 需要 scale 或 w（1080 基准 px）"; return; }
    var _oldW = W;
    W = Math.max(dp(420), Math.min(Math.round(nw), screenSize().w));
    /* ⚠ 必须同步等 layout 跑完再回话：relayout() 只是 post 到 UI 队列，
     *   sleep(120) 未必等到（UI 线程忙时更久），此时 appliedScale 还是**上一轮**的值 ——
     *   实测 resize{scale:0.9} 返回 scale:0.4（上一次请求留下的），调用方拿到假数据。 */
    try {
        onUiSync(function () {
            layout();
            /* 布局落地后把位置夹回屏幕内：宽变了但位置没变 → 右侧溢出，✕ 看不见 */
            clampWinPos(true);
        }, 3000, o._reqCtx);
    } catch (eR) {
        /* ⚠ 必须回滚 W：onUiSync 超时说明 layout() 没跑成，而 W 已经改了 ——
         *   此时 appliedScale 还是旧值，窗口宽和内容缩放不匹配。
         *   不回滚的话，后续任何 layout() 都会用新 W 配旧 scale，直到下次 resize 才恢复。 */
        W = _oldW;
        L("resize 同步布局失败，已回滚 W=" + _oldW + ": " + eR);
        r.err = "resize 失败（UI 线程无响应），已回滚";
        return;
    }
    r.data = { winW: W, scale: appliedScale, x: (function () { try { return win.getX(); } catch (e) { return -1; } })() };
};

CMD.fit = function (o, r) {
    /* 只有等比一种模式（拉伸会把内容拉变形，已砍掉）。
     * 原来的 uni 字段恒为 true、无信息量，已删。 */
    r.data = { fit: "scale", winW: W, scale: appliedScale };
};

CMD.zoom = function (o, r) {
    var z = parseFloat(o.zoom);
    if (isNaN(z)) { r.err = "zoom 需要 zoom（0.15~1）"; return; }
    var clamped = (z < 0.15 || z > 1);
    var _oldZoom = zoom;
    zoom = Math.max(0.15, Math.min(1, z));
    try {
        onUiSync(function () { layout(); }, 3000, o._reqCtx);
    } catch (eZ) {
        /* 同 resize：layout() 没跑成就回滚，否则 zoom 和 appliedScale 脱节。 */
        zoom = _oldZoom;
        L("zoom 同步布局失败，已回滚 zoom=" + _oldZoom + ": " + eZ);
        r.err = "zoom 失败（UI 线程无响应），已回滚";
        return;
    }
    r.data = { zoom: zoom, scale: appliedScale };
    if (clamped) r.data.note = "请求 " + z + " 超出 0.15~1，已夹到 " + zoom;   // 别让调用方以为真的设成了 99
};

CMD.bar = function (o, r) {
    if (o.fold !== undefined && o.fold !== null) {
        var _f = String(o.fold).toLowerCase();
        var want;
        if (_f === "toggle") want = !folded;
        else if (_f === "true" || _f === "1") want = true;
        else if (_f === "false" || _f === "0") want = false;
        else {
            /* ⚠ 非法值必须报错：原来 `!!(...)` 会把 "abc" 静默判成 false（= 展开），
             *   调用方以为折叠了，实际是展开的。 */
            r.err = "bar 的 fold 无效: " + o.fold + "（可用: true / false / 0 / 1 / toggle）";
            return;
        }
        if (want !== folded) onUiSync(function () { fold(); }, 2000, o._reqCtx);
    }
    r.data = { folded: folded };
};

CMD.tap = function (o, r) {
    /* 长按：longPress:true（默认 600ms，Android 的 ViewConfiguration 长按阈值）或 holdMs 指定毫秒。
     * 只在显式要求时才把 DOWN/UP 时间差拉开 —— 默认路径保持原来的「同一 eventTime」。 */
    var _hold = 0;
    if (o.holdMs !== undefined && o.holdMs !== null) {
        var _hm = Math.round(Number(o.holdMs));
        if (!isNaN(_hm) && _hm > 0) _hold = Math.min(_hm, 10000);
    } else if (o.longPress === true || String(o.longPress) === "true" || String(o.longPress) === "1") {
        _hold = 600;
    }
    var pc0 = pickCands(o);
    if (pc0.err) { r.err = pc0.err; return; }
    var cands = pc0.cands;
    /* 给了 file 就只在那个脚本的界面里找 —— 多个同名脚本（都叫 ScriptExecuteActivity）同时托管时，
     * 不限定的话会按「当前项优先」随机点到一个，点到谁全看运气。 */
    /* ⚠ 空字符串必须拦掉："abc".indexOf("") 恒等于 0，会让每个有文字的节点都「命中」，
     *   最终点到树里第一个有文本的控件（通常是页面标题），看起来成功实际乱点。 */
    if (o.text !== undefined && o.text !== null && str(o.text) === "") {
        r.err = "tap 的 text 不能是空字符串（要按坐标点请用 x/y）";
        return;
    }
    var _allowOff = (o.offscreen === true || o.allowOffscreen === true || o.includeHidden === true);
    if (o.text) {
        var hit = null, used = null, tried = [], hiddenOnly = null;
        for (var i = 0; i < cands.length && !hit; i++) {
            tried.push(cands[i].name);
            var t = findByText(cands[i], str(o.text), { offscreen: _allowOff });
            if (t && t.__hiddenOnly) { if (!hiddenOnly) hiddenOnly = t; continue; }
            if (t) { hit = t; used = cands[i]; }
        }
        if (!hit) {
            var _modalHint = pc0.topWin ? "；当前顶层为弹窗，默认不穿透弹窗操作背景页（确需操作背景页请显式传 targetId/file）" : "";
            if (hiddenOnly) { r.err = "找到 " + hiddenOnly.count + " 个隐藏/离屏控件匹配 \"" + o.text + "\"（默认只操作可见控件；确需离屏操作请传 offscreen:true）" + _modalHint; return; }
            r.err = "没找到文本: " + o.text + "（找过: " + tried.join(", ") + "）" + _modalHint; return;
        }
        var hx = hit.cx, hy = hit.cy, hitView = hit._v;
        /* 直接向**目标控件**派发触摸，坐标用控件自己的坐标系（宽高一半 = 正中间）。
         * 为什么不派发到根视图：滚动容器里视口外的控件，坐标是「内容坐标」（可能 y=5000+），
         * 派发到根视图时那个点落在 ScrollView 的可视区外 → 事件根本到不了控件；
         * 而且 ScrollView 的 scrollY 随时在变，同一控件两次 walk 的坐标可能相差很大。
         * 直接喂给控件本身就跟滚动位置、遮挡、父容器都无关了。 */
        /* ⚠ 长按分支不能包在 onUiSync 里：sendTouch 的长按实现内部要投递两次 UI 任务
         *   （DOWN → 脚本线程 sleep → UP），套在 onUiSync 里就变成「UI 线程等自己」，必死锁。
         *   所以长按时先在 UI 线程解析出目标控件，再在**脚本线程**上调 sendTouch。 */
        if (_hold > 0) {
            var _tgt = null;
            onUiSync(function () {
                _tgt = clickableAncestor(hit, used.v);
                if (!_tgt && hitView && hitView.getWidth() > 0 && hitView.getHeight() > 0) _tgt = hitView;
                if (!_tgt) _tgt = used.v;
            }, 2000, o._reqCtx);
            if (!_tgt) { r.err = "长按目标定位失败"; return; }
            var _tw = _tgt.getWidth(), _th = _tgt.getHeight();
            var trH = sendTouch(_tgt, _tw > 0 ? Math.round(_tw / 2) : hx, _th > 0 ? Math.round(_th / 2) : hy, null, _hold, o._reqCtx);
            r.data = {
                hit: hit.text, x: hx, y: hy, cls: hit.cls, item: used.name, file: used.file || null,
                offscreen: !hit.vis, allowOffscreen: _allowOff, holdMs: _hold,
                dispatched: !!(trH && trH.dispatched), consumed: !!(trH && trH.consumed)
            };
            return;
        }
        var trTap = onUiSync(function () {
            var ok = false;
            var target = null;
            var res = null;
            try { target = clickableAncestor(hit, used.v); } catch (eC0) { }
            if (target) {
                var tw = target.getWidth(), th = target.getHeight();
                if (tw > 0 && th > 0) {
                    res = sendTouch(target, Math.round(tw / 2), Math.round(th / 2), null, _hold, o._reqCtx);
                    ok = true;
                }
            }
            if (!ok && hitView) {
                var vw = hitView.getWidth(), vh = hitView.getHeight();
                if (vw > 0 && vh > 0) {
                    res = sendTouch(hitView, Math.round(vw / 2), Math.round(vh / 2), null, _hold, o._reqCtx);
                    ok = true;
                }
            }
            if (!ok) res = sendTouch(used.v, hx, hy, null, _hold, o._reqCtx);
            if (/Edit/.test(hit.cls)) {
                try {
                    var ev = hitView;
                    if (ev && (ev instanceof android.widget.EditText)) focusEditText(ev);
                } catch (eE) { L("点输入框后给焦点失败: " + eE); }
            }
            return res;
        }, 2000, o._reqCtx);
        r.data = {
            hit: hit.text, x: hx, y: hy, cls: hit.cls, item: used.name, file: used.file || null,
            offscreen: !hit.vis, allowOffscreen: _allowOff,
            dispatched: !!(trTap && trTap.dispatched), consumed: !!(trTap && trTap.consumed)
        };
        if (_hold) r.data.holdMs = _hold;
    } else if (o.x !== undefined && o.y !== undefined) {
        var tx = Math.round(Number(o.x)), ty = Math.round(Number(o.y));
        if (isNaN(tx) || isNaN(ty)) { r.err = "tap 坐标无效: " + o.x + "," + o.y; return; }
        /* ⚠ 越界必须报错：实测 x=-100 / y=99999 都「成功」返回，实际 sendTouch 打到视图外，
         *   什么都不发生 —— 调用方以为点到了，后面所有判断都错。
         *   坐标是「内容视图原始坐标系」（与 query 报的 x/y 同一套），所以用 v 的宽高做界。 */
        var _cw = 0, _ch = 0;
        try { _cw = cands[0].v.getWidth(); _ch = cands[0].v.getHeight(); } catch (eCs) { }
        if (!_allowOff && _cw > 0 && _ch > 0 && (tx < 0 || ty < 0 || tx >= _cw || ty >= _ch)) {
            r.err = "tap 坐标越界: (" + tx + "," + ty + ") 不在 0.." + (_cw - 1) + " × 0.." + (_ch - 1) + " 内（显式离屏操作请传 offscreen:true）";
            return;
        }
        /* 坐标是相对内容视图的原始坐标系（与 query 报的 x/y 同一套），不用换算缩放 */
        var e0 = cands[0];
        /* 反查落点：找有没有「有尺寸且可见」的控件覆盖这个坐标。
         * 没有的话多半打空（实测零尺寸按钮的位置 tap 返回成功但什么都不发生）。 */
        var _hit = null;
        try {
            var _nodes = [];
            /* ⚠ 不能用 WALK_MAX 上限：深树（>1500 节点）时落点可能不在前 1500 个里，
             *   导致 _hit=null → 回包误报「该坐标没有可见控件覆盖」，但实际点到了。
             *   这里只做落点反查、不返回树，不受回包体积约束（同 findByText 用 1e9）。 */
            walk(e0.v, 0, 0, 0, _nodes, undefined, 1e9, false);
            var _hitHidden = null;
            for (var _i = 0; _i < _nodes.length; _i++) {
                var _n = _nodes[_i];
                if (!(_n.w > 0) || !(_n.h > 0)) continue;
                if (!_n.vis && !_allowOff) continue;
                if (tx >= _n.x && tx < _n.x + _n.w && ty >= _n.y && ty < _n.y + _n.h) {
                    if (!_n.vis) { if (!_hitHidden || _n.d >= _hitHidden.d) _hitHidden = _n; continue; }
                    /* 取最深的那个（DOM 语义：越深越具体）；可见优先于隐藏 */
                    if (!_hit || _n.d >= _hit.d) _hit = _n;
                }
            }
            if (!_hit && _allowOff) _hit = _hitHidden;
        } catch (eH) { }
        if (_hold > 0) {
            var trCH = sendTouch(e0.v, tx, ty, null, _hold, o._reqCtx);
            r.data = {
                x: tx, y: ty, item: e0.name, file: e0.file || null,
                hit: _hit ? _hit.cls : null, hitText: _hit ? (_hit.text || "") : null, holdMs: _hold,
                dispatched: !!(trCH && trCH.dispatched), consumed: !!(trCH && trCH.consumed)
            };
            return;
        }
        var trC = onUiSync(function () {
            var resC = sendTouch(e0.v, tx, ty, null, _hold, o._reqCtx);
            try {
                var et0 = editAt(e0.v, tx, ty);
                if (et0) focusEditText(et0);
            } catch (eE2) { L("坐标点输入框后给焦点失败: " + eE2); }
            return resC;
        }, 2000, o._reqCtx);
        r.data = {
            x: tx, y: ty, item: e0.name, file: e0.file || null,
            hit: _hit ? _hit.cls : null, hitText: _hit ? (_hit.text || "") : null,
            dispatched: !!(trC && trC.dispatched), consumed: !!(trC && trC.consumed)
        };
        if (_hit && !_hit.vis) r.data.offscreen = true;
        /* 没命中任何可见控件 → 明确告诉调用方这一下大概率打空了（但不阻断，见上） */
        if (!_hit) r.data.note = "该坐标没有任何可见控件覆盖，可能打空";
    } else r.err = "tap 需要 text 或 x/y";
};

CMD.swipe = function (o, r) {
    var rt = resolveTarget(o, { requireOperable: true });
    if (rt.err) { r.err = rt.err; return; }
    var e1 = rt.item;
    var a = Math.round(Number(o.x1)), b = Math.round(Number(o.y1));
    var c = Math.round(Number(o.x2)), d = Math.round(Number(o.y2));
    if (!isFinite(a) || !isFinite(b) || !isFinite(c) || !isFinite(d)) { r.err = "swipe 坐标无效"; return; }
    /* ⚠ 越界必须报错：和 tap 一样，传超范围坐标时 dispatchTouchEvent 打在视图外什么都不发生，
     *   但回包是 {ok:1} —— 调用方以为滑动成功了，后面所有判断都错。 */
    var _sw = 0, _sh = 0;
    try { _sw = e1.v.getWidth(); _sh = e1.v.getHeight(); } catch (eSw) { }
    if (_sw > 0 && _sh > 0) {
        var _bad = [];
        if (a < 0 || a >= _sw || b < 0 || b >= _sh) _bad.push("起点(" + a + "," + b + ")");
        if (c < 0 || c >= _sw || d < 0 || d >= _sh) _bad.push("终点(" + c + "," + d + ")");
        if (_bad.length) {
            r.err = "swipe 坐标越界: " + _bad.join(" / ") + " 不在 0.." + (_sw - 1) + " × 0.." + (_sh - 1) + " 内";
            return;
        }
    }
    /* sendTouch 内部逐帧投递（自己回 UI 线程），必须在脚本线程调用，不能包在 onUiSync 里（UI 等自己会死锁） */
    var swRes = sendTouch(e1.v, a, b, [c, d], 0, o._reqCtx);
    r.data = { ok: 1, item: e1.name, file: e1.file || null, dispatched: !!(swRes && swRes.dispatched), consumed: !!(swRes && swRes.consumed), frames: swRes ? swRes.frames : 0, durationMs: swRes ? swRes.durationMs : 0 };
};

CMD.setText = function (o, r) {
    if (o.value === undefined || o.value === null) {
        r.err = "setText 需要 value（要清空请显式传 value:\"\"）";
        return;
    }
    var kw = str(o.text);
    if (kw === "" && o.text !== undefined && o.text !== null) {
        r.err = "setText 的 text 不能是空字符串（要按序号填请用 index）";
        return;
    }
    var hasIdx = (o.index !== undefined && o.index !== null);
    var reqIdx = -1;
    if (hasIdx) {
        var rawIdx = o.index;
        var idxNum = (typeof rawIdx === "boolean" || rawIdx === "" || (typeof rawIdx === "string" && !/^\s*-?\d+\s*$/.test(rawIdx))) ? NaN : Number(rawIdx);
        if (!isFinite(idxNum) || Math.floor(idxNum) !== idxNum || idxNum < 0) {
            r.err = "setText 的 index 无效: " + rawIdx + "（必须是非负整数，禁止夹紧或回退）";
            return;
        }
        reqIdx = idxNum;
    }
    var pc1 = pickCands(o);
    if (pc1.err) { r.err = pc1.err; return; }
    var cands = pc1.cands;
    var _modalHintS = pc1.topWin ? "；当前顶层为弹窗，默认不穿透弹窗操作背景页（确需操作背景页请显式传 targetId/file）" : "";
    var best = null, fallback = null, ambigErr = null, truncErr = null;
    for (var i = 0; i < cands.length; i++) {
        var ets = editTexts(cands[i]);
        if (!ets.length) continue;
        var info = [];
        for (var j = 0; j < ets.length; j++) {
            var hint = "", txt = "";
            try { hint = str(ets[j].getHint()); } catch (e) { }
            try { txt = str(ets[j].getText()); } catch (e) { }
            info.push({ i: j, hint: hint, text: txt, label: nearLabel(ets[j]) });
        }
        var boxMatchesKw = function (b, q) {
            return (b.hint && b.hint.indexOf(q) >= 0) || (b.text && b.text.indexOf(q) >= 0) || (b.label && b.label.indexOf(q) >= 0);
        };
        var boxExactKw = function (b, q) {
            return (b.hint && b.hint === q) || (b.text && b.text === q) || (b.label && b.label === q);
        };
        if (hasIdx) {
            if (reqIdx >= ets.length) {
                if (ets.truncated) {
                    truncErr = "输入框数量超过扫描上限且遍历截断，无法确认 index=" + reqIdx;
                } else {
                    r.err = "setText 的 index 越界: " + reqIdx + "（共 " + ets.length + " 个输入框，有效范围 0.." + (ets.length - 1) + "）";
                    return;
                }
                continue;
            }
            if (kw && !boxMatchesKw(info[reqIdx], kw)) {
                r.err = "setText 参数冲突: index=" + reqIdx + " 与 text=\"" + kw + "\" 不匹配";
                return;
            }
            best = { item: cands[i], ets: ets, info: info, idx: reqIdx, how: "index" };
            break;
        }
        if (kw) {
            var exactHits = [], subHits = [];
            for (var q = 0; q < info.length; q++) {
                if (boxExactKw(info[q], kw)) exactHits.push(info[q]);
                else if (boxMatchesKw(info[q], kw)) subHits.push(info[q]);
            }
            var chosenHits = exactHits.length ? exactHits : subHits;
            if (chosenHits.length === 1 && !ets.truncated) {
                var h0 = chosenHits[0];
                var hHow = (h0.hint && h0.hint.indexOf(kw) >= 0) ? "hint" : ((h0.text && h0.text.indexOf(kw) >= 0) ? "内容" : "标签");
                best = { item: cands[i], ets: ets, info: info, idx: h0.i, how: hHow };
                break;
            }
            if (chosenHits.length > 1) {
                var hIds = [];
                for (var hi = 0; hi < chosenHits.length && hi < 8; hi++) hIds.push("#" + chosenHits[hi].i);
                ambigErr = "存在多个输入框匹配 \"" + kw + "\"（请用 index 指定: " + hIds.join(", ") + "）";
                break;
            }
            if (ets.truncated) {
                truncErr = "输入框数量超过扫描上限且遍历截断，无法唯一确定 \"" + kw + "\"";
                continue;
            }
            if (!fallback) fallback = { item: cands[i], ets: ets, info: info };
            continue;
        }
        if (ets.truncated) {
            truncErr = "输入框数量超过扫描上限且遍历截断，请用 index 指定";
            continue;
        }
        if (ets.length === 1) {
            best = { item: cands[i], ets: ets, info: info, idx: 0, how: "唯一输入框" };
            break;
        }
        ambigErr = "界面共有 " + ets.length + " 个输入框，请传 text 或 index 指定目标";
        break;
    }
    if (ambigErr) { r.err = ambigErr + _modalHintS; return; }
    if (truncErr && !best) { r.err = truncErr + _modalHintS; return; }
    if (kw && !best) {
        var _hints = [];
        if (fallback) for (var _i = 0; _i < fallback.info.length && _i < 20; _i++) _hints.push(fallback.info[_i].hint || fallback.info[_i].label || ("#" + _i));
        r.err = "没有输入框匹配 \"" + kw + "\"（该界面可用: " + (_hints.join(", ") || "无") + "）" + _modalHintS;
        return;
    }
    var use = best;
    if (!use) { var _noEtErr = "界面里没有输入框"; r.err = _noEtErr + _modalHintS; return; }
    var tgt = use.idx, how2 = use.how;
    var pe = use.ets[tgt], val = str(o.value);
    var _after = null;
    onUiSync(function () {
        /* 写前核对目标控件仍属于同一视图树 */
        if (pe.getParent && use.item && use.item.v) {
            var rootId = akey(use.item.v);
            var curN = pe, underRoot = (akey(pe) === rootId);
            for (var up = 0; !underRoot && curN && up < WALK_MAX_DEPTH; up++) {
                curN = curN.getParent ? curN.getParent() : null;
                if (curN && akey(curN) === rootId) underRoot = true;
            }
            if (!underRoot) throw new Error("目标输入框已脱离当前界面视图树，拒绝写入");
        }
        pe.setText(val);
        try { pe.setSelection(pe.getText().length()); } catch (e) { }
        focusEditText(pe);
        try { _after = str(pe.getText()); } catch (eAf) { }
    }, 2000, o._reqCtx);
    if (_after === null) { try { _after = str(pe.getText()); } catch (eAf2) { } }
    var summaryBoxes = use.info.slice(0, 20);
    r.data = {
        value: val, after: _after, item: use.item.name, file: use.item.file || null,
        targetId: use.item.targetId || null,
        target: tgt, by: how2, count: use.ets.length,
        boxes: summaryBoxes, boxesTruncated: use.info.length > summaryBoxes.length
    };
};

/* ---- snap 用：找最近一层的实色底 ---- */
/* 往上找最近的一层实色底：页面自己没设背景色很常见，底色其实挂在更外层的容器或窗口/主题上。
 * 不往上找的话截出来卡片之外就是透明像素（贴到白底聊天窗里就露馅）。 */
function bgColorOf(v) {
    var n = v;
    /* 浮窗自身的两个视图的 identityHashCode：循环里每层都要比，先算一次。 */
    var _hArea = 0, _hRoot = 0;
    try { _hArea = java.lang.System.identityHashCode(win.hostArea); } catch (eHA) { }
    try { _hRoot = java.lang.System.identityHashCode(win.root); } catch (eHR) { }
    /* 起点就是浮窗视图本身（snap whole 模式）→ 直接用它的背景，别进循环。
     * 进了循环会第一轮就 break（下面那条「遇到 hostArea/root 就停」），返回白色 —— 自相矛盾。 */
    try {
        var _vh0 = java.lang.System.identityHashCode(n);
        if (_vh0 === _hRoot || _vh0 === _hArea) {
            var _bd0 = n.getBackground();
            if (_bd0 instanceof android.graphics.drawable.ColorDrawable) return _bd0.getColor();
            return i32(0xff0b0f14);      // 浮窗面板底色，与 XML 里 #e60b0f14 同系
        }
    } catch (e0b) { }
    for (var i = 0; i < 40 && n != null; i++) {
        /* ⚠ 遇到浮窗的 hostArea 就必须停：那是**面板底色**（#990b0f14 那种暗色），
         *   不是内容自己的底色。不停的话，Dialog 内容视图底部透明的那一段会被填成暗色，
         *   截图里看着像卡片下面拖了一条黑带（）。 */
        try {
            /* ⚠ 用 identityHashCode 比，不用 ===：n 是沿 getParent() 链取的，
             *   win.hostArea 是字段访问 —— 两条不同来源的代理。当前版本实测 === 成立，
             *   但换 Rhino/AutoJS 版本可能失效，且失效表现是**静默不 break**
             *   （截图上多一条暗带），排查成本高。跟本文件其他 4 处保持一致。 */
            var _nh = java.lang.System.identityHashCode(n);
            if (_nh === _hArea || _nh === _hRoot) break;
        } catch (e) { }
        try {
            var d = n.getBackground();
            if (d instanceof android.graphics.drawable.ColorDrawable) return d.getColor();
        } catch (e) { }
        var up = null;
        try { up = n.getParent(); } catch (e) { }
        if (up == null) break;
        try { if (!(up instanceof android.view.View)) break; } catch (e) { break; }
        n = up;
    }
    return i32(0xffffffff);      // 兜底用白：深色兜底遇上浅色页面就是一张黑图
}

/* snap：把托管视图本身画进 PNG。零权限 —— 画的是搬进浮窗的那个 View 对象，
 * 所以只有页面那块、没有背景，也不受浮窗缩放影响（输出页面原始尺寸）。 */
CMD.snap = function (o, r) {
    var rt = resolveTarget(o, { requireOperable: true });
    if (rt.err) { r.err = rt.err; return; }
    var it = rt.item;
    var reqCtx = o._reqCtx || null;
    /* T09：内存预算与像素上限可配（参数优先，其次系统属性，默认 24M 像素 / 96MB） */
    var maxPx = SNAP_DEFAULT_MAX_PIXELS, memMb = SNAP_DEFAULT_MEM_MB;
    try { var _mp = Number(java.lang.System.getProperty("viewhost.snap.maxPixels") || 0); if (isFinite(_mp) && _mp > 0) maxPx = Math.min(maxPx, Math.floor(_mp)); } catch (eMp) { }
    try { var _mm = Number(java.lang.System.getProperty("viewhost.snap.memMb") || 0); if (isFinite(_mm) && _mm > 0) memMb = Math.min(memMb, _mm); } catch (eMm) { }
    if (o.maxPixels !== undefined && o.maxPixels !== null) { var _op = Number(o.maxPixels); if (!isFinite(_op) || _op <= 0) { r.err = "snap 的 maxPixels 必须是正数"; return; } maxPx = Math.min(maxPx, Math.floor(_op)); }
    if (o.memBudgetMb !== undefined && o.memBudgetMb !== null) { var _om = Number(o.memBudgetMb); if (!isFinite(_om) || _om <= 0) { r.err = "snap 的 memBudgetMb 必须是正数"; return; } memMb = Math.min(memMb, _om); }
    var budgetBytes = Math.floor(memMb * 1024 * 1024);
    var _pixelLimit = Math.max(1, Math.min(maxPx, Math.floor(budgetBytes / 4)));
    /* poll 已按本次请求预算设置有限忙期，截图不能将其缩短或延长为固定值。 */
    var d = null;
    try {
        d = onUiSync(function (ctx) {
            var v = o.whole ? win.root : it.v;
            var ow = 0, oh = 0;
            try { ow = v.getWidth(); oh = v.getHeight(); } catch (eSz) { throw new Error("截图尺寸读取失败: " + eSz); }
            if (!(ow > 0) || !(oh > 0)) throw new Error("截图尺寸读取失败: 视图还没布局: " + ow + "x" + oh);
            /* 先按尺寸估算字节数，再决定降采样；不先分配全尺寸位图（原图保存/缩图分离） */
            var _px = ow * oh, _ds = 0;
            if (_px > _pixelLimit || _px * 4 > budgetBytes) {
                _ds = Math.sqrt(_pixelLimit / _px);
                L("snap 视图 " + ow + "x" + oh + "（" + Math.round(_px / 1e6) + "M 像素）超预算 → 降采样 ×" + (_ds.toFixed(3)));
            }
            var bw = _ds ? Math.max(1, Math.floor(ow * _ds)) : ow;
            var bh = _ds ? Math.max(1, Math.floor(oh * _ds)) : oh;
            if (bw * bh * 4 > budgetBytes) throw new Error("截图位图分配失败: 预计 " + Math.round(bw * bh * 4 / 1048576) + "MB 超过内存预算 " + memMb + "MB");
            var bmp = null;
            try { bmp = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888); }
            catch (eAlloc) { throw new Error("截图位图分配失败: " + eAlloc); }
            if (!bmp) throw new Error("截图位图分配失败: createBitmap 返回 null");
            try {
                var cvs = new android.graphics.Canvas(bmp);
                if (_ds) { try { cvs.scale(_ds, _ds); } catch (eSc) { } }
                var bg = o.whole ? bgColorOf(win.root) : bgColorOf(it.v);
                var pt = new android.graphics.Paint();
                pt.setARGB((bg >>> 24) & 0xff, (bg >>> 16) & 0xff, (bg >>> 8) & 0xff, bg & 0xff);
                cvs.drawRect(0, 0, ow, oh, pt);
                v.draw(cvs);
            } catch (eDraw) { try { bmp.recycle(); } catch (eR0) { } throw new Error("截图绘制失败: " + eDraw); }
            if ((ctx && ctx.cancelled) || isReqExpired(reqCtx)) { try { bmp.recycle(); } catch (eR) { } throw new Error("截图已取消或请求已过期"); }
            return { bmp: bmp, w: bw, h: bh, ow: ow, oh: oh, ds: _ds };
        }, 6000, reqCtx);
    } catch (eUI) {
        r.err = (String(eUI).indexOf("截图") === 0) ? String(eUI) : ("截图失败: " + eUI);
        return;
    }
    /* 格式：显式 format 优先，否则按 path 后缀推断；每请求独立临时文件，成功后发布（不共用文件名） */
    var _fe = String(o.path || "").toLowerCase();
    var _fmtRaw = String(o.format || "").toLowerCase();
    if (_fmtRaw && _fmtRaw !== "jpeg" && _fmtRaw !== "jpg" && _fmtRaw !== "png") { try { d.bmp.recycle(); } catch (eFmtR) { } r.err = "snap 的 format 只能是 png/jpeg"; return; }
    /* T09/T13：默认 JPEG；只有显式 format:"png" 或 .png 路径才走无损 PNG */
    var fmtJpg = (_fmtRaw === "jpeg" || _fmtRaw === "jpg") || (!_fmtRaw && !/\.png$/.test(_fe));
    var _ext = fmtJpg ? "jpg" : "png";
    var _tag = (o.reqId ? String(o.reqId).replace(/[^A-Za-z0-9_.-]/g, "_") : (o.seq !== undefined ? "s" + o.seq : "r")) + "_" + Date.now() + "_" + Math.floor(Math.random() * 1e6);
    var path = "";
    try {
        if (o.path !== undefined && o.path !== null && str(o.path) !== "") {
            path = str(o.path);
            if (path.charAt(0) !== "/") path = OUT_DIR + path;
            var _pf = new java.io.File(path);
            if (_pf.isDirectory()) path = path.replace(/\/+$/, "") + "/hosted_" + _tag + "." + _ext;
            else if (fmtJpg) { if (!/\.jpe?g$/i.test(path)) path = path.replace(/\.(png|jpe?g)$/i, "") + ".jpg"; }
            else if (!/\.png$/i.test(path)) path = path.replace(/\.(png|jpe?g)$/i, "") + ".png";
        } else {
            path = OUT_DIR + "hosted_" + _tag + "." + _ext;
        }
    } catch (ePath) { try { d.bmp.recycle(); } catch (eR1) { } r.err = "写文件失败: 解析路径失败 " + ePath; return; }
    var tempPath = path + ".tmp-" + Math.floor(Math.random() * 1e6);
    var fos = null, published = false;
    try {
        var f = new java.io.File(path);
        try { if (f.getParentFile() && !f.getParentFile().isDirectory()) f.getParentFile().mkdirs(); } catch (eMk) { }
        try { fos = new java.io.FileOutputStream(tempPath); }
        catch (eOpen) { try { d.bmp.recycle(); } catch (eR2) { } r.err = "写文件失败: 无法创建临时文件 " + eOpen; return; }
        var cok = false;
        try {
            cok = d.bmp.compress(fmtJpg ? android.graphics.Bitmap.CompressFormat.JPEG : android.graphics.Bitmap.CompressFormat.PNG, fmtJpg ? 85 : 100, fos);
            fos.flush();
        } catch (eCmp) {
            try { if (fos) fos.close(); } catch (eC0) { } fos = null;
            try { new java.io.File(tempPath).delete(); } catch (eDel0) { }
            try { d.bmp.recycle(); } catch (eR3) { }
            r.err = "截图压缩失败: " + eCmp;
            return;
        } finally { try { if (fos) fos.close(); } catch (eF2) { } }
        if (cok === false) { try { new java.io.File(tempPath).delete(); } catch (eD1) { } try { d.bmp.recycle(); } catch (eR4) { } r.err = "截图压缩失败: Bitmap.compress 返回 false"; return; }
        var tf = new java.io.File(tempPath);
        if (isReqExpired(reqCtx)) {
            try { tf.delete(); } catch (eExpiredFile) { }
            try { d.bmp.recycle(); } catch (eExpiredBmp) { }
            r.err = "截图压缩后请求已过期或已取消，未发布文件";
            return;
        }
        published = tf.renameTo(f);
        if (!published) {
            try {
                var inS = new java.io.FileInputStream(tempPath), outS = new java.io.FileOutputStream(path);
                var _b = java.lang.reflect.Array.newInstance(java.lang.Byte.TYPE, 65536);
                var _n = 0;
                while ((_n = inS.read(_b)) > 0) outS.write(_b, 0, _n);
                outS.flush();
                try { outS.close(); } catch (eOc1) { }
                try { inS.close(); } catch (eOc2) { }
                try { tf.delete(); } catch (eDl) { }
                published = true;
            } catch (ePub) { published = false; }
        }
        if (!published) { try { new java.io.File(tempPath).delete(); } catch (eD2) { } try { d.bmp.recycle(); } catch (eR5) { } r.err = "写文件失败: 发布截图失败 " + path; return; }
    } catch (eW) {
        try { if (fos) fos.close(); } catch (eC1) { }
        try { new java.io.File(tempPath).delete(); } catch (eD3) { }
        try { d.bmp.recycle(); } catch (eR6) { }
        r.err = "写文件失败: " + eW;
        return;
    }
    var px = [];
    try {
        var _i10w = Math.max(0, Math.min(10, d.w - 1)), _i10h = Math.max(0, Math.min(10, d.h - 1));
        var pts = [
            [Math.round(d.w / 2), Math.round(d.h / 2)],
            [_i10w, _i10h],
            [Math.max(0, d.w - 1 - _i10w), _i10h],
            [_i10w, Math.max(0, d.h - 1 - _i10h)],
            [Math.max(0, d.w - 1 - _i10w), Math.max(0, d.h - 1 - _i10h)]
        ];
        for (var i = 0; i < pts.length; i++) {
            try { px.push("#" + java.lang.Integer.toHexString(d.bmp.getPixel(pts[i][0], pts[i][1]))); } catch (ePx) { }
        }
    } catch (eSm) { }
    var fileLen = 0;
    try { fileLen = new java.io.File(path).length(); } catch (eLen) { }
    try { d.bmp.recycle(); } catch (eR8) { }
    if (!(fileLen > 0)) { r.err = "读取失败: 已保存截图文件为空或不存在 " + path; return; }
    r.data = { item: it.name, path: path, w: d.w, h: d.h, bytes: fileLen, format: fmtJpg ? "jpeg" : "png", px: px.join(" "), tempPublished: true };
    if (d.ds) { r.data.downscaled = Math.round(d.ds * 1000) / 1000; r.data.origW = d.ow; r.data.origH = d.oh; }
    r.data.budgetMb = memMb; r.data.maxPixels = maxPx;
};

function snapshotEngineIds() {
    var map = {};
    try {
        var es = engines.all();
        if (es) {
            for (var i = 0; i < es.length; i++) {
                try { if (es[i] && es[i].id !== undefined && es[i].id !== null) map[String(es[i].id)] = true; } catch (e0) { }
            }
        }
    } catch (e) { }
    return map;
}

function resolveExecutionEngine(execObj, beforeIds, targetFk) {
    var eng = null, engId = null;
    if (execObj) {
        try {
            if (typeof execObj.getEngine === "function") {
                eng = execObj.getEngine();
                if (eng && eng.id !== undefined && eng.id !== null) engId = eng.id;
            }
        } catch (e0) { }
    }
    if (!eng && beforeIds) {
        try {
            var es = engines.all();
            var newMatches = [];
            if (es) {
                for (var i = 0; i < es.length; i++) {
                    var x = es[i];
                    if (!x) continue;
                    var xid = (x.id !== undefined && x.id !== null) ? String(x.id) : "";
                    if (xid && beforeIds[xid]) continue;
                    var xsrc = "";
                    try { xsrc = normPath(String(x.getSource() || "")); } catch (e1) { }
                    if (!targetFk || xsrc === targetFk) newMatches.push(x);
                }
            }
            if (newMatches.length === 1) {
                eng = newMatches[0];
                if (eng.id !== undefined && eng.id !== null) engId = eng.id;
            }
        } catch (e2) { }
    }
    return { exec: execObj, engine: eng, engineId: engId };
}

function isEngineAliveById(engId, engObj) {
    if (engId === null || engId === undefined) return false;
    try {
        var es = engines.all();
        if (!es) return false;
        for (var i = 0; i < es.length; i++) {
            try {
                if (es[i] && es[i].id !== undefined && String(es[i].id) === String(engId)) return true;
            } catch (e0) { }
        }
        return false;
    } catch (e) { return false; }
}

function stopSingleEngineAndWait(engObj, engId, expectedFk, waitMs) {
    var stopped = false;
    var targetEng = engObj;
    if (!targetEng && engId !== null && engId !== undefined) {
        try {
            var es = engines.all();
            if (es) {
                for (var i = 0; i < es.length; i++) {
                    if (es[i] && es[i].id !== undefined && String(es[i].id) === String(engId)) {
                        targetEng = es[i];
                        break;
                    }
                }
            }
        } catch (e0) { }
    }
    if (!targetEng) return { stopped: false, exited: !isEngineAliveById(engId, null) };
    try {
        if (expectedFk) {
            var src = normPath(String(targetEng.getSource() || ""));
            if (src && src !== expectedFk) return { stopped: false, exited: false };
        }
        targetEng.forceStop();
        stopped = true;
    } catch (e1) { }
    if (!stopped) return { stopped: false, exited: false };
    var exited = true;
    if (engId !== null && engId !== undefined) {
        exited = !!waitFor(function () { return !isEngineAliveById(engId, targetEng); }, waitMs || 1500, 30);
    }
    return { stopped: true, exited: exited };
}

/* 在 reg 里找与本次启动严格关联的「新面孔」Activity。
 * 绝不认领 kind!=="act"（如弹窗）、绝不认领 file 冲突的项、绝不覆盖已有真实 file。 */
function findFreshItem(before, nameKey, targetFk, ownedEngineId) {
    var matches = [];
    for (var i = 0; i < reg.length; i++) {
        var rq = reg[i];
        if (!rq || rq.dead || rq.kind !== "act" || before.indexOf(rq) >= 0) continue;
        if (nameKey && str(rq.name).indexOf(nameKey) < 0) continue;
        var rqFile = rq.file ? normPath(rq.file) : "";
        if (targetFk && rqFile && rqFile !== targetFk) continue;   // 绝不认领属于其他脚本的 Activity
        if (ownedEngineId !== null && ownedEngineId !== undefined &&
            rq.engineId !== null && rq.engineId !== undefined &&
            String(rq.engineId) !== String(ownedEngineId)) continue;
        var proven = false;
        if (targetFk && rqFile === targetFk) proven = true;
        else if (ownedEngineId !== null && ownedEngineId !== undefined &&
                 rq.engineId !== null && rq.engineId !== undefined &&
                 String(rq.engineId) === String(ownedEngineId)) proven = true;
        else if (!targetFk && !rqFile) proven = true;
        if (!proven) continue;
        matches.push(rq);
    }
    if (matches.length === 1) return matches[0];
    if (matches.length > 1) return { __ambiguous: true, items: matches };
    return null;
}

/* 起脚本：保存 ScriptExecution，再结合运行中引擎集合核实实际 ScriptEngine，不把 ScriptExecution 直接当 engineId。 */
function execTargetScript(file, exitOnDb, launchToken) {
    var targetFk = normPath(file);
    var beforeIds = snapshotEngineIds();
    /* ⚠ 不传 viewhost_headless：dev-1777 起该标记会把脚本路由到 production ViewHost 的
     *   LocalActivityManager 子 Activity（不在 WindowManager、不参与 layout、mScriptSource 在父类），
     *   独立脚本版需要普通 ScriptExecuteActivity（真实窗口/正常测量/可被 mActivities 扫描）。 */
    var execObj = engines.execScriptFile(file, {
        path: files.dirname(file),
        arguments: {
            viewhost_exit_on_double_back: String(exitOnDb || "0"),
            viewhost_launch_token: String(launchToken || "")
        }
    });
    return resolveExecutionEngine(execObj, beforeIds, targetFk);
}

/* launch：起脚本 → 严格绑定本次执行与目标 Activity → 托管。 */
CMD.launch = function (o, r) {
    var f2 = str(o.file);
    if (!f2 || !files.exists(f2)) { r.err = "找不到脚本: " + f2; return; }
    var targetFk = normPath(f2);
    var nameKey = o.name ? str(o.name) : null;
    var targetId = str(o.targetId);

    /* T05：wait 默认 30s、有限正数、上限 120；显式请求期限（reqCtx）不得被延长 */
    var maxWaitSec = (typeof MAX_WAIT_SEC === "number" && MAX_WAIT_SEC > 0) ? MAX_WAIT_SEC : 120;
    var waitSec;
    if (o.wait === undefined || o.wait === null || o.wait === "") {
        waitSec = DEFAULT_WAIT_SEC;
    } else {
        var wNum = (typeof o.wait === "boolean") ? NaN : Number(o.wait);
        if (!isFinite(wNum) || wNum <= 0) { r.err = "launch 的 wait 必须是有限正数（秒，默认 " + DEFAULT_WAIT_SEC + "，上限 " + maxWaitSec + "）"; return; }
        waitSec = Math.min(wNum, maxWaitSec);
    }
    if (o.force !== undefined && o.force !== null && typeof o.force !== "boolean") { r.err = "launch 的 force 参数必须是布尔值 true 或 false"; return; }
    var forceOnce = (o.force === true);
    var reqCtx = o._reqCtx || null;
    /* 总预算覆盖：首次等待 + 可执行的重试等待 + 收尾；再与调用方期限取最小值 */
    var opDeadlineMono = monoNow() + Math.round(waitSec * 1000) * 2 + 5000;
    if (reqCtx && reqCtx.deadlineMono !== null && reqCtx.deadlineMono !== undefined && reqCtx.deadlineMono < opDeadlineMono) opDeadlineMono = reqCtx.deadlineMono;

    var existList = matchItems(nameKey, targetFk, targetId, { kind: "act" });
    if (existList.length > 1 && !targetId) {
        var dupIds = [];
        for (var di = 0; di < existList.length; di++) dupIds.push((existList[di].targetId || ("#" + di)) + ":" + existList[di].name);
        r.err = "同路径已有多个运行实例（请传 targetId 消歧）: " + dupIds.join(", ");
        return;
    }
    var exist = existList.length === 1 ? existList[0] : null;
    if (exist && o.reload === true) {
        if (exist.engineId !== null && exist.engineId !== undefined) {
            var sr = stopSingleEngineAndWait(null, exist.engineId, targetFk, 1500);
            if (sr.stopped && !sr.exited) {
                r.err = "reload 停止旧实例超时（引擎未退出，取消启动防双开）";
                return;
            }
        } else {
            var sameFileEngs = [];
            try {
                var allE = engines.all();
                if (allE) {
                    for (var ei = 0; ei < allE.length; ei++) {
                        try {
                            if (normPath(String(allE[ei].getSource() || "")) === targetFk) sameFileEngs.push(allE[ei]);
                        } catch (eS) { }
                    }
                }
            } catch (eA) { }
            if (sameFileEngs.length > 1) {
                r.err = "reload 无法唯一确定要停止的旧实例（同路径存在 " + sameFileEngs.length + " 个引擎）";
                return;
            }
            if (sameFileEngs.length === 1) {
                var sr2 = stopSingleEngineAndWait(sameFileEngs[0], sameFileEngs[0].id, targetFk, 1500);
                if (sr2.stopped && !sr2.exited) {
                    r.err = "reload 停止旧实例超时（引擎未退出）";
                    return;
                }
            }
        }
        sync();
        exist = null;
    }
    if (exist) {
        var mountedReuse = !!(exist.hosted && verifyStableMount(exist, reqCtx));
        if (exist.hosted && !mountedReuse) {
            exist.hosted = false;
            exist.hostState = "failed";
            exist.hostError = "登记为托管但未实际挂载";
        }
        if (!mountedReuse && o.host !== false) {
            if (exist.live) { r.err = "live 直连窗口不能托管: " + exist.name; return; }
            var _rs = doHost(exist, { force: forceOnce, reqCtx: reqCtx });
            if (_rs !== false && exist.hosting) {
                awaitHosted(exist, Math.min(4000, Math.max(0, opDeadlineMono - monoNow())), "launch-reuse", reqCtx);
            }
            mountedReuse = !!(exist.hosted && verifyStableMount(exist, reqCtx));
        }
        var drawnR = false;
        try { drawnR = !!(exist.v && exist.v.getWidth && exist.v.getWidth() > 0 && exist.v.getHeight() > 0); } catch (eDR) { }
        if (o.host !== false && !mountedReuse && !exist.hosting) {
            /* 复用但真实挂载失败：不得报成功 */
            r.err = "复用界面未挂载：" + (exist.blocked || exist.hostError || "托管失败");
            return;
        }
        r.data = { ui: exist.name, targetId: exist.targetId || null, hosted: mountedReuse, mounted: mountedReuse, drawn: drawnR, reused: true };
        if (!mountedReuse && o.host !== false) {
            r.data.pending = !!exist.hosting;
            r.data.why = exist.blocked || exist.hostError || "托管尚未完成";
        } else if (o.host === false && !mountedReuse) {
            r.data.why = (exist.blocked || exist.hostError || "当前未托管（host:false 不搬运）");
        }
        return;
    }

    var before = reg.slice();
    var launchToken = "lt-" + Date.now() + "-" + (++seqN);
    setExitOn(f2, o.exit_on_double_back === true || String(o.exit_on_double_back) === "1");
    silentUntil = Date.now() + 30000;
    silentTargetFk = targetFk;
    var launched = null;
    try { launched = execTargetScript(f2, o.exit_on_double_back, launchToken); }
    catch (e) { r.err = "起脚本失败: " + e; silentUntil = 0; silentTargetFk = ""; return; }
    var ownedEng = launched ? launched.engine : null;
    var ownedEngId = launched ? launched.engineId : null;

    var firstDeadline = Math.min(monoNow() + waitSec * 1000, opDeadlineMono);
    var fresh = null, ambig = false;
    while (monoNow() < firstDeadline && !fresh) {
        if (reqCtx && isReqExpired(reqCtx)) break;
        renewLease(true, Date.now() + 3000, "launch-wait");
        sleep(50);
        sync();        if (!ownedEng && launched && launched.exec) {
            var reResolved = resolveExecutionEngine(launched.exec, null, targetFk);
            if (reResolved.engine) { ownedEng = reResolved.engine; ownedEngId = reResolved.engineId; }
        }
        var foundFresh = findFreshItem(before, nameKey, targetFk, ownedEngId);
        if (foundFresh && foundFresh.__ambiguous) { ambig = true; break; }
        if (foundFresh) { fresh = foundFresh; break; }
        var raw = scanActivities();
        if (raw.ok) {
            for (var q2 = 0; q2 < raw.list.length; q2++) {
                var ent = raw.list[q2];
                var nm = String(ent.a.getClass().getSimpleName());
                if (nameKey && nm.indexOf(nameKey) < 0) continue;
                var oldOne = false;
                var _ek = akey(ent.a);
                for (var q3 = 0; q3 < before.length; q3++) if (before[q3].akey === _ek) { oldOne = true; break; }
                if (oldOne) continue;
                var rawFile = actScriptFile(ent.a);
                if (rawFile && normPath(rawFile) !== targetFk) continue;
                if (!rawFile && (ownedEngId === null || ownedEngId === undefined)) continue;
                waitFor(function () { return ent.cv.getChildCount() > 0; }, Math.max(50, Math.min(3000, firstDeadline - monoNow())), 25);
                sync();
                var afterRaw = findFreshItem(before, nameKey, targetFk, ownedEngId);
                if (afterRaw && afterRaw.__ambiguous) { ambig = true; break; }
                if (afterRaw) { fresh = afterRaw; break; }
            }
            if (ambig) break;
        }
    }
    if (ambig) {
        silentUntil = 0;
        silentTargetFk = "";
        r.err = "启动时出现多个匹配的界面，无法唯一绑定";
        return;
    }
    if (!fresh) {
        /* 重试只允许处理本次启动拥有的实例（禁止按文件停掉用户手动实例）；确认退出且剩余预算足够才重起 */
        var canRetry = false;
        if (ownedEng || (ownedEngId !== null && ownedEngId !== undefined)) {
            if (isEngineAliveById(ownedEngId, ownedEng)) {
                var stopRes = stopSingleEngineAndWait(ownedEng, ownedEngId, targetFk, 1500);
                canRetry = stopRes.exited;
            } else {
                canRetry = true;   // 本次启动的实例已自行退出
            }
        }
        var remainMs = opDeadlineMono - monoNow();
        if (reqCtx && isReqExpired(reqCtx)) remainMs = 0;
        if (canRetry && remainMs > 1000) {
            L("launch 未等到界面且本次实例已退出 → 仅针对本次启动重试一次（剩余 " + Math.round(remainMs) + "ms）");
            silentUntil = Date.now() + Math.min(30000, Math.max(1000, remainMs));
            silentTargetFk = targetFk;
            var launched2 = null;
            try { launched2 = execTargetScript(f2, o.exit_on_double_back, launchToken + "-r"); }
            catch (e2R) { r.err = "起脚本失败(重试): " + e2R; silentUntil = 0; silentTargetFk = ""; return; }
            ownedEng = launched2 ? launched2.engine : null;
            ownedEngId = launched2 ? launched2.engineId : null;
            var dl2 = Math.min(monoNow() + waitSec * 1000, opDeadlineMono);
            while (monoNow() < dl2 && !fresh) {
                if (reqCtx && isReqExpired(reqCtx)) break;
                renewLease(true, Date.now() + 3000, "launch-retry");
                sleep(50);
                sync();
                var f2Item = findFreshItem(before, nameKey, targetFk, ownedEngId);
                if (f2Item && f2Item.__ambiguous) { ambig = true; break; }
                if (f2Item) { fresh = f2Item; break; }
            }
        }
        if (ambig) { silentUntil = 0; silentTargetFk = ""; r.err = "重试时出现多个匹配的界面，无法唯一绑定"; return; }
        if (!fresh) { r.err = "等了 " + waitSec + " 秒没等到绑定本次启动的新界面"; silentUntil = 0; silentTargetFk = ""; return; }
    }
    if (!fresh.file) fresh.file = f2;
    fresh.launchToken = launchToken;
    if (ownedEngId !== null && ownedEngId !== undefined) fresh.engineId = ownedEngId;
    if (o.host !== false) {
        var _wV = Math.max(50, Math.min(3000, opDeadlineMono - monoNow()));
        waitFor(function () { return fresh.v || (fresh.cv && fresh.cv.getChildCount() > 0); }, _wV, 25);
        var _startedH = doHost(fresh, { force: forceOnce, reqCtx: reqCtx });
        if (_startedH !== false) awaitHosted(fresh, Math.min(4000, Math.max(0, opDeadlineMono - monoNow())), "launch", reqCtx);
    }
    silentUntil = 0;
    silentTargetFk = "";
    if (!fresh.hosted) {
        /* C02/C03：只恢复本次实际改过的状态；未改动项不写 alpha、不无故拉前台 */
        if (fresh.alphaModifiedBySelf) { try { restoreOneAlpha(fresh); } catch (eA2) { } }
        if (fresh.a && fresh.kind === "act" && (fresh.movedBackBySelf || fresh.alphaModifiedBySelf)) {
            if (!bringToFront(fresh.a)) L("launch 未托管 → 拉回前台失败");
        }
    }
    var _mounted = !!(fresh.hosted && verifyStableMount(fresh, reqCtx));
    r.data = { ui: fresh.name, targetId: fresh.targetId || null, hosted: !!fresh.hosted, mounted: _mounted, reused: false };
    if (!fresh.hosted && fresh.blocked) { r.data.why = fresh.blocked; r.data.blocked = true; }
    else if (!fresh.hosted && fresh.hostError) { r.data.why = fresh.hostError; }
    if (!fresh.hosted && fresh.hosting) r.data.pending = true;
};

/* 窗口下标会漂移，复用须认当前 decor。 */
function findWinItemByDecor(decor, idx) {
    for (var i = 0; i < reg.length; i++) {
        var it = reg[i];
        if (it.kind === "win" && !it.dead && it.decor && it.decor.equals(decor)) {
            it.winIdx = idx;
            return it;
        }
    }
    return null;
}

CMD.hostWindow = function (o, r) {
    /* 两个参数都不给时必须显式报错：原来 idx 保持 -1 一路走到「没找到匹配的窗口」，
     * 调用方会以为窗口真的不存在，实际是没传参数。 */
    if ((o.index === undefined || o.index === null) && !o.cls) {
        r.err = "hostWindow 需要 index 或 cls";
        return;
    }
    var byIndex = o.index !== undefined && o.index !== null;
    var idx = byIndex ? Number(o.index) : -1;
    if (byIndex && (!isFinite(idx) || idx < 0 || idx !== Math.floor(idx))) {
        r.err = "hostWindow 的 index 无效: " + o.index; return;
    }
    var waitMs = 0;
    if (o.wait !== undefined && o.wait !== null && o.wait !== "") {
        waitMs = Number(o.wait) * 1000;
        if (typeof o.wait === "boolean" || !isFinite(waitMs) || waitMs <= 0 || waitMs > 120000) {
            r.err = "hostWindow 的 wait 必须是有限正数（秒，上限 120）"; return;
        }
    }
    /* force 只接受本次显式布尔值，不写进项长期继承 */
    if (o.force !== undefined && o.force !== null && typeof o.force !== "boolean") {
        r.err = "hostWindow 的 force 参数必须是布尔值 true 或 false";
        return;
    }
    var forceWin = (o.force === true);
    var _hw = null, decor = null, end = monoNow() + waitMs;
    do {
        if (isReqExpired(o._reqCtx)) { r.err = "hostWindow 请求已过期或已取消"; return; }
        var g = winTable(), count = g.views.size();
        if (decor) {
            idx = indexOfView(g.views, decor);
            if (idx < 0) { r.err = "待托管窗口已关闭"; return; }
        } else if (byIndex) {
            if (idx < count) decor = g.views.get(idx);
        } else {
            for (var i = 0; i < count; i++) {
                var v = g.views.get(i);
                if (!v || String(v.getClass().getName()).indexOf(str(o.cls)) < 0) continue;
                if ((win && v.equals(win.root)) || isActivityDecor(v)) continue;
                idx = i; decor = v; break;
            }
        }
        if (decor) _hw = findWinItemByDecor(decor, idx) || syncWindows(decor);
        var remaining = Math.min(end - monoNow(), reqRemainingMs(o._reqCtx));
        if (_hw || remaining <= 0) break;
        sleep(Math.min(25, Math.ceil(remaining)));
    } while (true);
    if (!decor) { r.err = byIndex ? ("hostWindow 的 index 越界: " + idx + "（共 " + count + " 个窗口）") : "没找到匹配的窗口"; return; }
    if (_hw) {
        if (_hw.live) { r.err = "live 直连窗口不能托管: " + _hw.name; return; }
        if (_hw.hosted && verifyStableMount(_hw, o._reqCtx)) {
            cur = reg.indexOf(_hw);
            relayout();
            r.data = { name: _hw.name, targetId: _hw.targetId || null, reused: true, hosted: true, mounted: true };
            return;
        }
        if (_hw.hosted) {
            _hw.hosted = false;
            _hw.hostState = "failed";
            _hw.hostError = "登记为托管但未实际挂载";
        }
        var _startedW = doHost(_hw, { force: forceWin, reqCtx: o._reqCtx });
        if (_startedW === false && !_hw.hosting) {
            r.err = "窗口托管没开始：" + (_hw.blocked ? _hw.blocked : (_hw.hostError || "看日志 host fail"));
            return;
        }
        if (!awaitHosted(_hw, 4000, "hostWindow", o._reqCtx)) {
            r.err = "窗口托管没成功（" + (_hw.blocked || _hw.hostError || "看日志 host fail") + "）";
            return;
        }
        r.data = { name: _hw.name, targetId: _hw.targetId || null, reused: false, hosted: true, mounted: true };
        return;
    }
    /* 扫完还是没有就如实报错。
     * 实测 hostWindow{index:0} 打到 AutoJS 悬浮球（type=2038 但不是 DecorView/Popup），
     * 永远登记不了，原来却返回「已触发扫描」的假成功。 */
    var _desc = "?";
    try {
        var _g2 = winTable();
        if (idx >= 0 && idx < _g2.views.size()) {
            var _vv = _g2.views.get(idx), _pp = _g2.params.get(idx);
            _desc = String(_vv.getClass().getSimpleName()) + " (type=" + (_pp ? _pp.type : "?") + ")";
        }
    } catch (eD) { }
    r.err = "窗口 " + idx + " 不可托管：" + _desc
        + "（只支持 DecorView / PopupDecorView，且 content 里要有真内容；"
        + "AutoJS 自己的悬浮球/控制台不在此列）";
};

CMD.finish = function (o, r) {
    /* T02/T07：finish 必须指向已提交托管或有效 live 项，且还原失败时不得继续结束界面 */
    var rt = resolveTarget(o, { kind: "act", requireOperable: true });
    if (rt.err) { r.err = rt.err; return; }
    var it = rt.item;
    if (!it || !it.a) { r.err = "没有可结束的 Activity 界面"; return; }
    if (it.hosted) {
        var _uRes = doUnhost(it, o._reqCtx);
        if (!_uRes || !_uRes.ok) {
            r.err = "finish 前还原失败，已中止（未结束界面，仍可重试）: " + ((_uRes && _uRes.err) || "未知");
            return;
        }
    }
    var a = it.a;
    var ok = onUiSync(function () {
        a.finish();
        return true;
    }, 2000, o._reqCtx);
    r.data = { finishing: it.name, targetId: it.targetId || null, ok: !!ok };
};

/* 双击返回真退出：先解析合法键名或正整数键码（冲突或非法均报错且零副作用），再按最终键码判断是否 back。 */
var KEY = { home: 3, back: 4, enter: 66, del: 67, tab: 61, up: 19, down: 20, left: 21, right: 22, esc: 111 };
CMD.key = function (o, r) {
    o = o || {};
    var hasVal = (o.value !== undefined && o.value !== null && str(o.value) !== "");
    var hasCode = (o.code !== undefined && o.code !== null && str(o.code) !== "");
    if (!hasVal && !hasCode) {
        r.err = "key 需要提供 value 键名或 code 键码";
        return;
    }
    var kv = hasVal ? str(o.value).trim().toLowerCase() : "";
    var valCode = undefined;
    if (hasVal) {
        if (!Object.prototype.hasOwnProperty.call(KEY, kv)) {
            var avail = [];
            for (var kk in KEY) avail.push(kk);
            r.err = "未知键名: " + kv + "（可用: " + avail.join("/") + "，或直接给 code 键码）";
            return;
        }
        valCode = KEY[kv];
    }
    var numCode = undefined;
    if (hasCode) {
        var rawC = o.code;
        var cc = (typeof rawC === "boolean" || (typeof rawC === "string" && !/^\s*\d+\s*$/.test(rawC))) ? NaN : Number(rawC);
        if (!isFinite(cc) || Math.floor(cc) !== cc || cc <= 0) {
            r.err = "key 的 code 无效: " + rawC + "（必须是正整数键码）";
            return;
        }
        numCode = cc;
    }
    if (hasVal && hasCode && valCode !== numCode) {
        r.err = "key 参数冲突: value=" + kv + "(" + valCode + ") 与 code=" + numCode + " 不一致";
        return;
    }
    var code = hasCode ? numCode : valCode;
    var keyLabel = hasVal ? kv : null;
    if (!keyLabel) {
        for (var kName in KEY) {
            if (Object.prototype.hasOwnProperty.call(KEY, kName) && KEY[kName] === code) { keyLabel = kName; break; }
        }
        if (!keyLabel) keyLabel = String(code);
    }

    var rt = resolveTarget(o, { requireOperable: true });
    if (rt.err) { r.err = rt.err; return; }
    var it = rt.item;

    var exitEnabled = (code === KEY.back && it.kind === "act" && it.a && it.file && exitOn(it.file));
    if (exitEnabled) {
        var t = Date.now();
        if (t - (it.lastBack || 0) < 600) {
            it.lastBack = 0;
            var killed = 0;
            if (it.engineId !== null && it.engineId !== undefined) {
                var sr = stopSingleEngineAndWait(null, it.engineId, normPath(it.file), 1500);
                if (sr.stopped) killed = 1;
            } else {
                killed = stopEnginesByFile(it.file);
            }
            L("双击返回 → 真退出（forceStop ×" + killed + "）");
            r.data = { key: "back", code: code, via: "double-back-forcestop", killed: killed, targetId: it.targetId || null };
            return;
        }
        it.lastBack = t;
    }
    /* 双返回只作用于已明确开启 exit_on_double_back 的目标实例；普通键按当前焦点与实际托管树路由，不一律改发原 Activity */
    var focusV = null;
    try { if (it.v && it.v.findFocus) focusV = it.v.findFocus(); } catch (eF) { }
    var target = exitEnabled ? it.a : (focusV || it.v);
    if (!target || typeof target.dispatchKeyEvent !== "function") {
        r.err = "目标控件或 Activity 不支持按键派发";
        return;
    }
    var dispatchRes = onUiSync(function () {
        var dn = new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code);
        var up = new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code);
        var dConsumed = false, uConsumed = false;
        try {
            dConsumed = !!target.dispatchKeyEvent(dn);
            uConsumed = !!target.dispatchKeyEvent(up);
        } finally {
            try { dn.recycle(); } catch (eD1) { }
            try { up.recycle(); } catch (eD2) { }
        }
        return { downConsumed: dConsumed, upConsumed: uConsumed };
    }, 2000, o._reqCtx);
    r.data = {
        key: keyLabel, code: code, targetId: it.targetId || null,
        dispatched: true,
        consumed: !!(dispatchRes && (dispatchRes.downConsumed || dispatchRes.upConsumed)),
        downConsumed: !!(dispatchRes && dispatchRes.downConsumed),
        upConsumed: !!(dispatchRes && dispatchRes.upConsumed)
    };
};

/* start：以真窗口拉起界面 —— 补浮窗缺的窗口身份（新 Activity 天生带 IME/返回/Dialog） */
CMD.start = function (o, r) {
    var ii = null;
    if (o.cls) {
        try {
            var cn = str(o.cls);
            /* 三种写法都要认：".MainActivity"（清单里的相对名）/ "MainActivity" / "com.foo.MainActivity"。
             * 原来写 `if (cn.indexOf(".") <= 0)`：".MainActivity" 的 indexOf(".") 是 0，也满足 <= 0，
             * 于是拼成 "com.foo..MainActivity" → loadClass 必失败（报「类名找不到」）。 */
            if (cn.charAt(0) === ".") cn = context.getPackageName() + cn;
            else if (cn.indexOf(".") < 0) cn = context.getPackageName() + "." + cn;
            var klass = null;
            try { klass = context.getClassLoader().loadClass(cn); }
            catch (e1) { klass = java.lang.Class.forName(cn); }
            ii = new android.content.Intent(context, klass);
        } catch (e) { r.err = "类名找不到: " + o.cls; return; }
    } else {
        ii = new android.content.Intent(str(o.action || "android.intent.action.MAIN"));
        if (o.uri) ii.setData(android.net.Uri.parse(str(o.uri)));
    }
    ii.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
    try {
        var it = currentItem();
        if (it && it.a) it.a.startActivity(ii); else context.startActivity(ii);
        r.data = { started: o.cls || o.action || "MAIN" };
    } catch (e) { r.err = String(e).substring(0, 200); }
};

CMD.banwake = function (o, r) {
    o = o || {};
    var nextHide = hideHost;
    var nextTrans = transMode;
    if (o.on !== undefined && o.on !== null) {
        var rawOn = o.on;
        var sOn = String(rawOn).toLowerCase();
        if (rawOn === true || rawOn === 1 || sOn === "true" || sOn === "1") nextHide = true;
        else if (rawOn === false || rawOn === 0 || sOn === "false" || sOn === "0") nextHide = false;
        else {
            r.err = "banwake 的 on 无效: " + rawOn + "（可用: true / false）";
            return;
        }
    }
    if (o.mode !== undefined && o.mode !== null) {
        var m = String(o.mode);
        if (m === "opaque") nextTrans = false;
        else if (m === "translucent") nextTrans = true;
        else {
            r.err = "banwake 的 mode 无效: " + m + "（可用: opaque / translucent）";
            return;
        }
    }
    hideHost = nextHide;
    transMode = nextTrans;
    try { java.lang.System.setProperty(TRANS_KEY, transMode ? "1" : "0"); } catch (eTP) { }
    r.data = { hideHost: hideHost, transMode: transMode };
};
CMD.wake = function (o, r) {
    var n = 0;
    var its = actItems();
    for (var i = 0; i < its.length; i++) { if (bringToFront(its[i].a)) n++; }
    r.data = { front: n };
};
CMD.kill = function (o, r) {
    var me = null;
    try { me = engines.myEngine().id; } catch (e0) { }
    var myNorm = SERVICE_PATH ? normPath(SERVICE_PATH) : "";
    var n = stopEngines(function (src, eng) {
        if (!eng || (me !== null && eng.id === me)) return false;
        var sNorm = normPath(src);
        if (myNorm && sNorm && sNorm.indexOf("/") >= 0) return sNorm === myNorm;
        return false;
    });
    r.data = { stopOthers: n };
};

/* ================= 15. 通道与主循环 ================= */
function normPath(p) {
    return str(p).replace(/^\/storage\/emulated\/0\//, "/sdcard/")
        .replace(/^\/storage\/self\/primary\//, "/sdcard/")
        .replace(/^\/sdcard\/sdcard\//, "/sdcard/");
}
function stopEngines(match) {
    var n = 0;
    try {
        var all = engines.all();
        for (var i = 0; i < all.length; i++) {
            try { if (match(String(all[i].getSource()), all[i])) { all[i].forceStop(); n++; } } catch (e) { }
        }
    } catch (e) { }
    return n;
}
/* 按脚本文件路径停实例（reload / 双击退出共用） */
function stopEnginesByFile(file) {
    return stopEngines(function (src) { return normPath(src) === normPath(file); });
}
function exitOn(file) {
    if (!file) return false;
    try { return java.lang.System.getProperty("vh_exit_" + normPath(file)) === "1"; } catch (e) { return false; }
}
function setExitOn(file, on) {
    if (!file) return;
    try { java.lang.System.setProperty("vh_exit_" + normPath(file), on ? "1" : "0"); } catch (e) { }
}

/* 清上一任服务/已退出脚本留下的僵尸弹窗窗口。
 * ⚠ 判据必须是「content 里只有占位牌」：
 *   - 正常托管中的弹窗，内容已经搬进浮窗，原窗口 content 里也是只有占位牌，
 *     但那种情况本任服务的 reg 里有对应项，不该在这里清（所以只在启动时跑一次，
 *     此时 reg 还是空的 —— 上一任的托管已经随进程状态失效了）。
 *   - AutoJS 自己的悬浮球/控制台窗口类名不是 DecorView，天然排除。 */
function cleanZombieWins() {
    var n = 0;
    try {
        eachPopupWin(function (v, cv) {
            var _c = countPlaceholders(cv);
            if (!_c) return;
            /* 必须「有内容但全是占位牌」—— 空的（cnt=0）是别的窗口，不动 */
            if (_c.cnt === 0 || _c.phs !== _c.cnt) return;
            if (dropPlaceholderWin(v, cv, "僵尸")) { n++; L("清掉僵尸弹窗窗口（上一任残留）"); }
        });
    } catch (e) { L("扫僵尸窗口失败: " + e); }
    return n;
}

/* 清掉属性表里所有 vh_exit_* 残留。
 * 不清的话：脚本删了、或者服务重启过很多次，属性表里会堆一串指向已不存在文件的标记
 * 。它们无害，但会让人误判当前状态。 */
function cleanExitFlags() {
    var n = 0;
    try {
        var keys = java.lang.System.getProperties().stringPropertyNames().toArray();
        for (var i = 0; i < keys.length; i++) {
            var k = String(keys[i]);
            if (k.indexOf("vh_exit_") !== 0) continue;
            /* "0"=已关闭，清；"1" 复核文件是否存在——脚本已删的死残留会让 exitOn() 误判，也清 */
            try {
                var v = String(java.lang.System.getProperty(k));
                if (v === "0") { java.lang.System.clearProperty(k); n++; }
                if (v === "1") {
                    /* 键 = "vh_exit_" + normPath(file)（/sdcard/...），截掉前缀即完整路径——原写法多截了 "/sdcard"，拼出 /sdcard//x 错路径 */
                    var f = k.substring("vh_exit_".length);
                    if (!files.exists(f)) { java.lang.System.clearProperty(k); n++; }
                }
            } catch (e) { }
        }
    } catch (e) { }
    return n;
}

/* 这个窗口是不是「有人管」—— 用于 sweepOrphanWins 判孤儿。
 *
 * ⚠ 光「reg 里有项引用这个 decor」不够，还要看这项**是否真的还在托管**。
 *   实测踩过的死循环：弹窗 dismiss 后项标 dead、prune 摘掉 wrap，
 *   但 syncWindows 又把同一窗口重新登记成新项（hosted=true 但 wrap 早已脱离），
 *   于是 owned 恒为 true、sweepOrphanWins 永远跳过它，幽灵项永久残留。
 * 判据：hosted 且 wrap 确实挂在浮窗 hostArea 下才算「有人管」。
 * ⚠ 用 identityHashCode 比，不用 equals：Dialog 的 DecorView 跨两次 get 得到的代理
 *   equals 可能不稳，会把正在用的弹窗误判成孤儿清掉。 */
function isWinOwned(v) {
    var epoch = layoutEpoch;
    if (layoutBusy) return true;
    var vih = 0;
    try { vih = java.lang.System.identityHashCode(v); } catch (e) { return true; }
    var hArea = 0;
    try { hArea = (win && win.hostArea) ? java.lang.System.identityHashCode(win.hostArea) : 0; } catch (e) { }
    for (var r = 0; r < reg.length; r++) {
        var it = reg[r];
        if (!it || it.dead || !it.decor) continue;
        var dih = 0;
        try { dih = java.lang.System.identityHashCode(it.decor); } catch (e2) { continue; }
        if (dih === 0 || dih !== vih) continue;
        if (it.live || it.hosting || it.restoring) return true;
        if (!it.hosted) continue;
        try {
            var wp = it.wrap && it.wrap.getParent ? it.wrap.getParent() : null;
            var g = 0;
            while (wp && (wp instanceof android.view.View) && g++ < 20) {
                if (hArea && java.lang.System.identityHashCode(wp) === hArea) return true;
                wp = wp.getParent ? wp.getParent() : null;
            }
        } catch (e3) { return true; }
    }
    return layoutBusy || epoch !== layoutEpoch;  // 覆盖一次父链检查期间已经完成的重建
}

function sweepOrphanWins() {
    var n = 0;
    try {
        eachPopupWin(function (v, cv) {
            /* ③ reg 里有人管就不动 */
            if (isWinOwned(v)) return;
            var _c = countPlaceholders(cv);
            if (!_c) return;
            /* ⚠ 判据必须极保守：只能清「content 里全是占位牌、而且 reg 里没人认领」的窗口。
             *   绝不能加「宿主 Activity 已销毁」这类判据 —— 弹窗窗口的 context 是
             *   ContextThemeWrapper，不是 Activity，拿不到 isDestroyed；
             *   也不能只看「content 全是占位牌」就清 —— 正常托管中的弹窗，内容已经搬进浮窗，
             *   原窗口 content 里**同样只剩占位牌**（实测误杀了正在用的 Dialog）。 */
            if (_c.cnt === 0 || _c.phs !== _c.cnt) return;
            if (dropPlaceholderWin(v, cv, "孤儿")) { n++; L("清理孤儿空壳窗口（content 只剩占位牌且无人认领）"); }
        });
    } catch (e) { }
    return n;
}

function reply(seq, op, data, err, flags) {
    var o = { seq: seq, op: op, ok: !err, ts: Date.now() };
    if (err) o.err = String(err); else o.data = data;
    if (flags && flags.expired) o.expired = true;
    if (flags && flags.cancelled) o.cancelled = true;
    if (flags && flags.pending) o.pending = true;
    try { java.lang.System.setProperty(RES + seq, JSON.stringify(o)); } catch (e) { L("回包失败: " + e); }
    sweepReplies();
}

/* 清掉「没人读」的旧回包。
 * 客户端超时放弃后不会再读 res 键，服务端写入的那条会永久留在属性表里 —— 常见
 * 残留的 viewhost.res.436283615，久了会越堆越多（属性表是全进程共享的，一直不释放）。
 * ⚠ 不能按 seq 大小清：每个客户端的 seq 是各自 nanoTime%1e9 起的头，B 的 seq 可能
 * 比 A 小得多 —— A 触发清扫会把 B 刚写好还没读走的新鲜回包清掉，B 表现为「执行了但超时」。
 * 做法：回包带毫秒时间戳 ts，清「写下来超过 60 秒」的 —— 多客户端安全、跨回绕安全。 */
var _lastSweep = 0;
function sweepReplies() {
    /* ⚠ 别叫 now：全局有个 now() = SystemClock.uptimeMillis()（sendTouch 的 eventTime 用它）。
     * 这里遮蔽掉之后，将来谁在本函数里写 var t = now() 拿到的是毫秒时间戳，和 uptime 混用。 */
    var _t = Date.now();
    if (_t - _lastSweep < 10000) return;           // 10 秒最多扫一次，别每包都扫
    _lastSweep = _t;
    try {
        var keys = java.lang.System.getProperties().stringPropertyNames().toArray();
        for (var i = 0; i < keys.length; i++) {
            var k = String(keys[i]);
            if (k.indexOf(RES) !== 0) continue;
            try {
                var o = JSON.parse(String(java.lang.System.getProperty(k) || ""));
                if (!o || !o.ts || _t - o.ts > 60000) java.lang.System.clearProperty(k);
            } catch (e2) { try { java.lang.System.clearProperty(k); } catch (e3) { } }
        }
    } catch (e) { }
}

function exec(o) {
    o = o || {};
    var op = str(o.op);
    if (shuttingDown) return { err: "服务正在退出，指令已取消" };
    /* ⚠ 必须 hasOwnProperty 查表：CMD 是普通对象，op="toString"/"constructor" 会命中原型链上的函数，
     *   调用后 r 仍是 {data:null, err:null} → 客户端收到 ok=true 的「假成功」。 */
    if (!Object.prototype.hasOwnProperty.call(CMD, op)) return { err: "未知指令: " + op };
    var fn = CMD[op];
    if (typeof fn !== "function") return { err: "未知指令: " + op };
    /* T05：出队即建请求上下文（期限/取消/reqId）。即使直接调用 exec（测试/进程内）也生效。 */
    if (!o._reqCtx) o._reqCtx = buildReqCtx(o);
    var reqId = o.reqId ? String(o.reqId) : "";
    if (reqId) {
        var seen = _seenReqs[reqId];
        if (seen) {
            if (seen.state === "done") return { data: seen.data, err: seen.err };
            return { err: "重复请求仍在处理中: " + reqId };
        }
        _seenReqs[reqId] = { state: "running", ts: Date.now() };
        _seenReqOrder.push(reqId);
        while (_seenReqOrder.length > 200) { var _oldId = _seenReqOrder.shift(); delete _seenReqs[_oldId]; }
    }
    /* 过期/取消/退出中的请求不得产生副作用；给出明确错误并回包 */
    if (isReqExpired(o._reqCtx)) {
        var _wasCancelled = isReqCancelled(o._reqCtx);
        var _expErr = _wasCancelled ? "请求已取消或服务退出中" : "请求已过期（预算用尽）";
        if (reqId) _seenReqs[reqId] = { state: "done", data: null, err: _expErr, ts: Date.now() };
        return { err: _expErr, expired: !_wasCancelled, cancelled: _wasCancelled };
    }
    var r = { data: null, err: null };
    try { fn(o, r); } catch (e) { r.err = String(e); }
    if (r.err && !r.expired && !r.cancelled) {
        try {
            if (/过期|预算用尽|已取消|退出中/.test(r.err)) {
                r.cancelled = /取消|退出/.test(r.err);
                r.expired = !r.cancelled;
            }
        } catch (eFl) { }
    }
    /* 指令中途抛异常时兜底收静默窗：只有 launch 会设 silentUntil，异常路径漏了它就会
     * 残留 30 秒 —— 这段时间内用户手动打开的任何界面都被 hideNewActivity 抹 alpha 压后台（黑屏）。 */
    if (r.err) { try { silentUntil = 0; silentTargetFk = ""; } catch (eS) { } }
    if (reqId && _seenReqs[reqId]) _seenReqs[reqId] = { state: "done", data: r.data, err: r.err, ts: Date.now() };
    return r;
}

/* 通道：进程内内存属性。不落盘、不开端口、不要权限。
 * 客户端写 viewhost.req.<seq>，再写 viewhost.wake=<唯一值> 当哨兵；服务端每拍只读哨兵这一个键
 * （1 次 getProperty），值变了才去列 req.* —— 空闲时零开销。
 * ⚠ 哨兵值必须是"每次都不同"的（客户端用 nanoTime+seq 拼）：多个客户端各有各的 seq，
 *   如果拿 seq 当哨兵值，A 发过 seq=1 之后 B 再发 seq=1 服务端就看不见了。 */
var seenWake = "";
function poll() {
    var w = "";
    try { w = String(java.lang.System.getProperty(WAKE) || ""); } catch (e) { return false; }
    if (!w || w === seenWake) return false;
    seenWake = w;
    /* 先摘后统一执行：exit 不能只丢给下一拍，必须在同一批里处理并阻断后续副作用。 */
    var batch = [];
    var keys = null;
    try { keys = java.lang.System.getProperties().stringPropertyNames().toArray(); } catch (e) { return false; }
    for (var i = 0; i < keys.length; i++) {
        var k = String(keys[i]);
        if (k.indexOf(REQ) !== 0) continue;
        var raw = "";
        try { raw = String(java.lang.System.getProperty(k) || ""); } catch (eR1) { continue; }
        try { java.lang.System.clearProperty(k); } catch (eR2) { }     // 先摘下来，避免下一轮重放
        if (!raw) continue;
        var o = null;
        try { o = JSON.parse(raw); } catch (eR3) { continue; }
        batch.push(o);
    }
    /* T08：exit 一旦出现在本批，立即进入退出态；其余（含排在 exit 前后的）一律取消并回包，绝不执行。
     * 旧实现把 exit 放最后执行、先回 bye 再继续跑后面的 tap —— 同批 tap 仍会落地（C30）。 */
    var hasExit = false, exitReq = null;
    for (var e0 = 0; e0 < batch.length; e0++) {
        if (batch[e0] && batch[e0].op === "exit") { hasExit = true; exitReq = batch[e0]; break; }
    }
    if (hasExit) {
        shuttingDown = true;
        shutdownInProgress = true;
        reply(exitReq.seq, "exit", { bye: 1, accepted: true, completed: false, note: "已收到退出请求，收尾完成前不算结束（completed:false）" });
        for (var c0 = 0; c0 < batch.length; c0++) {
            var q0 = batch[c0];
            if (!q0 || q0 === exitReq) continue;
            reply(q0.seq, q0.op, null, "服务正在退出，请求已取消");
        }
        cancelPendingRequests("服务正在退出，请求已取消", true);
        return true;
    }
    /* 普通批：逐条执行；每条前强制续租（长任务可能跨过 2.5s 判活线，不能只在批间续租）。 */
    for (var j = 0; j < batch.length; j++) {
        var o2 = batch[j];
        if (!o2) continue;
        /* 死客户端残留的过期指令直接丢（键已摘除），但必须回包告知，不能无声丢弃 */
        if (o2.ts && Date.now() - o2.ts > MAX_REQ_AGE_MS) {
            L("丢弃过期指令 seq=" + o2.seq + " op=" + o2.op);
            reply(o2.seq, o2.op, null, "指令已过期（超过 " + MAX_REQ_AGE_MS + "ms）");
            continue;
        }
        /* T08/C29：慢命令期间用有限忙期覆盖该请求预算（封顶 60s），避免 2.5s 判活线误判死；结束后清零忙期 */
        var _budMs = Number(o2.budgetMs) > 0 ? Number(o2.budgetMs) : 30000;
        var _busyUntil = Date.now() + Math.max(4000, Math.min(60000, _budMs));
        var _opNm = str(o2.op);
        var _mb = (_opNm === "state") ? 0 : _busyUntil;   // state 要如实反映当前长任务，不能把自己显示成忙
        renewLease(true, _mb, "batch:" + _opNm);
        var r = exec(o2);
        renewLease(true, 0, "batch-done");
        reply(o2.seq, o2.op, r.data, r.err, r);
    }
    return false;
}

/* 退出收尾（顺序不可调换）：
 * ① 先还原所有宿主（此时 post() 还通）→ ② 等 UI 队列跑完 → ③ 关窗 → ④ 置 uiClosed。
 * 若先关窗再还原，还原指令全被丢掉，宿主会停在占位牌/黑屏状态。 */
function cancelPendingRequests(msg, guardOwner) {
    if (guardOwner) {
        try {
            var _ownC = readLeaseOwnerObj();
            if (_ownC && _ownC.obj && _ownC.obj.instanceId && _ownC.obj.instanceId !== INSTANCE_ID) {
                L("租约已转移给新实例 " + _ownC.obj.instanceId + "，跳过取消其请求");
                return;
            }
        } catch (eOwnC) { }
    }
    try {
        var keys = java.lang.System.getProperties().stringPropertyNames().toArray();
        for (var i = 0; i < keys.length; i++) {
            var k = String(keys[i]);
            if (k.indexOf(REQ) !== 0) continue;
            var raw = "";
            try { raw = String(java.lang.System.getProperty(k) || ""); } catch (e0) { continue; }
            try { java.lang.System.clearProperty(k); } catch (e1) { }
            try { var o = JSON.parse(raw); if (o && o.seq !== undefined) reply(o.seq, o.op, null, msg); } catch (e2) { }
        }
    } catch (e) { }
}

/* 幂等收尾：注销生命周期回调 → 还原 → 等 UI → 关窗 → 取消排队请求 → 最后按所有者释放租约。
 * 租约必须在还原/关窗确认后才释放，否则新实例会在旧实例还在还原时启动抢窗口；
 * 收尾期间用有限忙期保住租约（不无限续），完成后按实例身份释放，旧回调不能清新租约。 */
var _cleanupRunning = false;
function cleanupOnExit() {
    if (shutdownCompleted || _cleanupRunning) return;
    _cleanupRunning = true;
    shutdownInProgress = true;
    /* 忙期覆盖还原耗时：至少 5s，或按托管项数估算（每项最多 3s+余量），避免清理中被新实例误判死 */
    try {
        var _hostedN = hostedItems().length;
        var _cleanBusy = Date.now() + Math.min(60000, Math.max(5000, _hostedN * 3500 + 3000));
        renewLease(true, _cleanBusy, "shutdown");
    } catch (eR0) { }
    try { unregisterAutoHide(); } catch (eU) { }
    try { restoreAll(false); } catch (e) { L("收尾还原失败: " + e); }
    drainUi(1500);
    uiClosed = true;
    try { win.close(); } catch (e) { L("关窗失败: " + e); }
    cancelPendingRequests("服务已退出，请求已取消", true);
    dropLease();
    shutdownCompleted = true;
}
function shutdown() {
    if (shutdownCompleted) { try { exit(); } catch (e0) { } return; }
    shuttingDown = true;
    shutdownInProgress = true;
    cleanupOnExit();
    L("已退出");
    try { exit(); } catch (e) { }
}

/* ================= 16. 启动 ================= */
post(function () {
    try { var _ps = screenSize(); win.setPosition(Math.max(0, _ps.w - W - dp(12)), dp(160)); } catch (e) { }
    /* 初始定位后再夹一次：屏幕变窄（分屏/横屏）时上面那个算式可能算出负值或出界 */
    try { clampWinPos(false); } catch (eCP) { }
    try { registerAutoHide(); } catch (eA) { L("注册自隐回调失败: " + eA); }
    try { var _cn = cleanExitFlags(); if (_cn) L("清掉 " + _cn + " 个已关闭的退出标记残留"); } catch (eC) { }
    bindDrag();
    bindResize();
    win.bZoomOut.setOnClickListener(function () {
        if (!hostedItems().length) { try { toast("还没托管界面"); } catch (e) { } return; }
        post(function () { if (!nudgeZoom(1 / 1.15)) { try { toast("已最小"); } catch (e) { } } });
    });
    win.bZoomIn.setOnClickListener(function () {
        if (!hostedItems().length) { try { toast("还没托管界面"); } catch (e) { } return; }
        post(function () { if (!nudgeZoom(1.15)) { try { toast("已最大（刚好装下）"); } catch (e) { } } });
    });
    /* ⚠ 只插旗，不要在 UI 线程上调 restoreAll：它里面的 drainUi() 要等 UI 队列跑空，
     *   而按钮回调本身就跑在 UI 线程上 —— 等于自己等自己，必然卡到超时，表现为「点了没反应」。
     *   （✕ 退出同理，见 exitFlag。） */
    win.bRestore.setOnClickListener(function () {
        if (!hostedItems().length) { try { toast("没有可还原的界面"); } catch (e) { } return; }
        restoreFlag = true;
    });
    /* ✕ 只插旗：收尾要等 UI 队列抽干，不能在 UI 线程上做（那是自己等自己） */
    win.bExit.setOnClickListener(function () { exitFlag = true; });
    layout();
    /* 首帧显形：尺寸/底色都排完了才露，第一眼就是终态。
     * 入场用 160ms 淡入 + 轻微放大 —— 即使前一帧还不够完美，过渡也会把它盖掉。 */
    try {
        win.root.setAlpha(0);
        win.root.setScaleX(0.96); win.root.setScaleY(0.96);
        win.root.setPivotX(win.root.getWidth() / 2);
        win.root.setPivotY(win.root.getHeight() / 2);
        win.root.setVisibility(0);
        win.root.animate().alpha(1).scaleX(1).scaleY(1).setDuration(160).start();
    } catch (e) { L("显形失败: " + e); }
});

events.on("exit", function () {
    /* 引擎被强停（forceStop / 系统回收）走这条；与 shutdown() 共用幂等收尾（这里不能再调 exit）。 */
    if (shutdownCompleted) return;
    shuttingDown = true;
    cleanupOnExit();
});

/* 主循环：每拍只做两件便宜事（取指令 + 扫弹窗，都只碰 mViews），
 * 扫 Activity 是贵活（反射遍历 mActivities，约 90ms）→ 降到 1 秒一次，指令不再排队。 */
var lastFull = 0, lastSweepWin = 0, lastSweepEmpty = 0;
var _lastWinFp = "";      // syncWindows 的窗口表指纹（无变化时跳过整轮扫描）
var _lastWinN = -1;       // 上次看到的窗口条目数（先比它，省掉算 hash）
/* ⚠ 僵尸窗口清理必须在主循环之前同步跑：
 *   它依赖「reg 里无人认领」这个判据，而主循环第一拍的 syncWindows 会立刻登记窗口，
 *   等 post() 里的异步任务执行时判据已经失效（实测：僵尸窗口永远清不掉）。 */
try { var _zn2 = cleanZombieWins(); if (_zn2) L("清掉 " + _zn2 + " 个僵尸弹窗窗口"); } catch (eZ2) { L("启动清僵尸失败: " + eZ2); }
L("启动 pid=" + android.os.Process.myPid() + " 通道 内存:<" + REQ + "*>");
while (!exitFlag) {
    try {
        if (poll()) { shutdown(); break; }
        renewLease();                                  // 续租（每 2 秒一次）
        if (restoreFlag) { restoreFlag = false; restoreAll(true); }   // ⟲：在脚本线程还原（UI 线程会死锁）
        syncWindows();          // 便宜：抓新弹窗，每拍跑
        prune();                // 便宜：摘死项。没死项时第一行就 return，几乎零开销。
                                // ⚠ 别挪进下面「1 秒一次」的分支：弹窗一关就要等最多 1 秒才摘承载框，
                                //   表现为「点了取消，浮窗里还留个空白框慢慢消失」（）。
        var t = Date.now();
        if (t - lastFull >= 1000) {                     // 贵：扫 Activity
            lastFull = t;
            /* 僵尸回收按 reg 里项的状态判（见 sweepZombieActivities），不依赖扫描顺序。
             * 放在 syncActivities 前面只是为了少等一拍。 */
            if (t - lastSweepEmpty >= 5000) { lastSweepEmpty = t; try { sweepZombieActivities(); } catch (eSe) { L("回收僵尸失败: " + eSe); } }
            syncActivities();
            /* 孤儿空壳窗口清理：宿主脚本被杀时 Dialog 窗口可能停在 showWin 中间，
             * 留下 content 全是占位牌、又没人认领的窗口（x 会还原成 0，看得见一块空白）。 */
            if (t - lastSweepWin >= 2000) { lastSweepWin = t; try { sweepOrphanWins(); } catch (eSw) { } }
        }
    } catch (e) {
        /* sleep() 在退出时会被 ScriptInterruptedException 打断，那是正常解栈，不记 */
        if (String(e).indexOf("ScriptInterrupted") < 0) L("loop: " + e);
    }
    try { sleep(25); } catch (e2) { break; }
}
if (exitFlag) shutdown();
