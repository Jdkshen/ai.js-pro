/**
 * core.js —— 常量、日志、工具、浮窗外壳、宿主自隐回调、Activity 扫描；最先加载。
 * 服务说明见 viewhost.js。
 */
/* ---------------- 进程内 RPC 通道 ---------------- */

var TAG_KEY = 0x7f0f0f01;      // 挂在原 content 上的锚点（宿主被强停时自愈用）
var PH_KEY = 0x7f0f0f02;       // 占位牌标记
/* 通道键前缀。必须在文件顶部声明：启动日志也用它。 */
var REQ_PREFIX = VH_CONFIG.namespace + "req.", RES_PREFIX = VH_CONFIG.namespace + "res.";

var scale = Math.min(device.width, device.height || device.width) / 1080;
function px(n) { return Math.round(n * scale); }
function C(v) { return v | 0; }
/* ---------------- 日志 ----------------
 * logLevel：brief（默认）只打状态变化、错误、指令回执；full 连每帧排布/焦点/量尺寸都打。
 * 两档都做连续重复折叠：同一条连续 N 次只打一行（watchFocus 等回调每秒可触发十余次）。 */
var logLevel = "brief";
var _lastLog = null, _dupCount = 0;
function _flushDup() { if (_dupCount > 0) { var n = _dupCount + 1; _dupCount = 0; log("[viewhost] " + _lastLog + "  ×" + n); } }
function logAlways(s) {
    s = String(s);
    if (s === _lastLog) { _dupCount++; return; }
    _flushDup();
    _lastLog = s;
    log("[viewhost] " + s);
}
function logVerbose(s) { if (logLevel === "full") logAlways(s); }      // 例行输出：只在 full 档打
/* 补出折叠里最后一条的 ×N 计数（收尾时调用） */
function flushLog() { try { _flushDup(); _lastLog = null; } catch (e) { } }
function nowMs() { return android.os.SystemClock.uptimeMillis(); }

/* ================= 通用工具 ================= */

/* 构造一对 DOWN/UP KeyEvent */
function keyPair(code) {
    var t = nowMs();
    return [
        new android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, code),
        new android.view.KeyEvent(t, t + 60, android.view.KeyEvent.ACTION_UP, code)
    ];
}

/* 向 Activity 派发一对按键：走 dispatchKeyEvent，脚本层可拦截 */
function sendKeyToActivity(act, code) {
    var pair = keyPair(code);
    postToWin(function () {
        try { act.dispatchKeyEvent(pair[0]); act.dispatchKeyEvent(pair[1]); } catch (e) { logAlways("key 派发失败: " + e); }
        try { pair[0].recycle(); pair[1].recycle(); } catch (eR) { }   // 派发完就回收：原来每按一次留两个 KeyEvent 等 GC
    });
}

/* 按源码路径停掉引擎（kill 指令 / 双击退出共用）。matcher(src, engine) 返回 true 即停；返回停掉数量。 */
function stopEngines(matcher) {
    var n = 0;
    try {
        var all_ = engines.all();
        for (var z = 0; z < all_.length; z++) {
            try {
                var src = String(all_[z].getSource());
                if (matcher(src, all_[z])) { all_[z].forceStop(); n++; }
            } catch (e) { }
        }
    } catch (e) { }
    return n;
}


/* 轮询等待：每 stepMs 调一次 probe()，返回 truthy 即成功，超时返回 null。 */
function waitFor(probe, timeoutMs_, stepMs_) {
    var step = stepMs_ || 10;
    var t0 = Date.now();
    while (Date.now() - t0 < timeoutMs_) {
        var v = probe();
        if (v) return v;
        sleep(step);
    }
    return null;
}

function waitAreaNonEmpty(timeoutMs_) {
    return waitFor(function () {
        try {
            return win.hostArea.getChildCount() > 0 ? win.hostArea.getChildCount() : null;
        } catch (e) { return null; }
    }, timeoutMs_ || 800, 10);
}

/* ---------------- 行为开关（源码常量；标注 [运行时可改] 的可由指令修改） ---------------- */
var autoHost = false;          // false = 不自动托管界面，只由 host 指令手动托管
var autoName = "";             // 自动托管只认名字含该串的界面；空 = 不限
var autoWin = false;            // true = 新出现的 Dialog / PopupWindow 自动搬进浮窗（否则会被浮窗挡住）
var hideHost = true;           // true = 托管后把 Activity 窗口藏起来（alpha=0 + 不可触摸），屏幕上只剩浮窗
var autoBack = false;          // false = 按窗口是否透明自动判断；true = 一律退回后台
/* 需要退后台的原因：宿主窗口格式为 OPAQUE（实测 format=-1）时，它在前台会停掉后面的 Activity 并销毁其
 * surface；而此时窗口已被本服务置成 alpha=0，屏幕上没有任何图层在绘制 = 整屏黑。退后台可让后面的应用恢复。
 * 透明主题的包（windowIsTranslucent=true）无需退后台，也就没有这一瞬的黑。 */
var wakeHost = false;          // false = 退出时不把退回后台的宿主拉回前台（视图活在浮窗里，宿主 paused/stopped 仍可看可点）
                               // true = 退出时拉回前台。[运行时可改] {"op":"wake","on":true|false}；{"op":"wake"} = 手动拉回一次
var banWake = false;            // true = 宿主不唤起：新界面在第一帧之前 alpha=0，托管期间切回前台会被压回后台
                               // 实现：向本进程 Application 注册 ActivityLifecycleCallbacks，界面 Created 即抹透明；
                               // 仅在 :script 进程生效，退出时注销。[运行时可改] {"op":"banwake","on":true|false}
var banWakeMode = "smart";     // smart = 只在 launch 静默窗内或已有托管项时自隐（手动跑脚本照常露脸）
                               // always = 任何新界面都自隐。[运行时可改] {"op":"banwake","mode":"smart|always"}
var backOnCreate = true;       // true = 新界面在 onCreate（窗口 addView 之前）就把整个 task 压回后台，不会成为顶层窗口
                               // [运行时可改] {"op":"banwake","back":true|false}
var collapsed = false;
var reg = [];                  // [{a,cv,v,ph,name,hosted,dead,autoTried}]
var cur = -1;                  // 当前显示在托管区的界面索引
var dirty = true;

/* ---------------- 浮窗（UI 外壳） ---------------- */
vhCheckStartupDeadline();
var win = floaty.rawWindow(
    <frame id="root" bg="#ff0b0f14" w="340dp" visibility="invisible">
        <vertical bg="#ff0b0f14">
            <horizontal id="bar" gravity="center_vertical" paddingLeft="6" paddingRight="6" paddingTop="6" paddingBottom="6">
                <text id="bDrag" text="≡" textSize="12sp" textColor="#ff8fa6b8" gravity="center" />
                <text id="bTitle" w="0" gravity="center_vertical" text="▾ 托管" textSize="9sp" textColor="#ffdbe8f4" layout_weight="1" singleLine="true" padding="6 0 4 0" />
                <text id="bZoomOut" text="−" textSize="13sp" textColor="#ff9fb3c8" gravity="center" />
                <text id="bZoomIn" text="+" textSize="13sp" textColor="#ff9fb3c8" gravity="center" />
                <text id="bFit" text="⤢" textSize="11sp" textColor="#ff7fb0d6" gravity="center" />
                <text id="bRestore" text="⟲" textSize="11sp" textColor="#ff8fa6b8" gravity="center" />
                <text id="bExit" text="✕" textSize="11sp" textColor="#ffff9a90" gravity="center" />
            </horizontal>
            <frame id="barLine" h="1" bg="#ff1c2a37" />
            <vertical id="panel" visibility="gone">
                <horizontal id="tabRow" visibility="gone" bg="#ff111a22" />
                <frame id="hostArea" w="*" h="auto" bg="#ff0b0f14" />
            </vertical>
        </vertical>
        <text id="bResize" w="28dp" h="28dp" gravity="center" text="◢" textSize="14sp" textColor="#ff7fb0d6" />
    </frame>
);
postToWin(function () { win.setPosition(device.width - px(900), px(240)); });

/* 所有浮窗视图操作都 post 回创建它的线程 */
var shuttingDown = false;
var _exiting = false;        // 退出收尾那一趟：postToWin 放行（不然还原宿主的指令全被挡掉）
var _winClosed = false;      // 浮窗已 close：之后所有 post 一律丢（否则刷一屏 NPE 噪音）
function postToWin(fn) {
    if (shuttingDown && !_exiting) return;
    /* 窗口已经 close 掉时 win.bar 是 null（RawWindow 代理取 getContentView() 抛 NPE）——
     * 原来这异常被 catch 打成 "post fail: ..." 噪音，一次退出能刷十几条。关窗后一律静默丢弃。 */
    /* 窗口已经 close 掉时 win.bar 是 null（RawWindow 代理取 getContentView() 抛 NPE）——
     * 原来这异常被 catch 打成 "post fail: ..." 噪音，一次退出能刷二十几条。
     * 两道闸门都要：_winClosed 拦"主动关窗之后"，win.bar 探活拦"引擎被强停、窗口已经没了"。 */
    if (_winClosed) return;
    try { if (!win || !win.bar) return; } catch (eW) { return; }
    try {
        var originating = !_exiting && typeof vhInFlight !== "undefined" ? vhInFlight : null;
        win.bar.post(function () {                  // 回主线程执行
            if (originating && !vhRequestLive(originating)) return;
            try { fn(); } catch (e) { if (typeof vhLastUiError !== "undefined") vhLastUiError = String(e); logAlways("ui op fail: " + e); }   // ★ 一次视图异常不许打死整个服务
        });
    } catch (e) { logAlways("post fail: " + e); }
}

/* ---------------- 把宿主移回后台 ---------------- */
function backOff(activity) {
    try {
        if (!activity || activity.isFinishing() || activity.isDestroyed()) return;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(function () {
            try { activity.moveTaskToBack(true); } catch (e) { logAlways("back fail: " + e); }
        });
    } catch (e) { logAlways("back fail2: " + e); }
}

/* ---------------- 宿主不唤起：Application 生命周期回调（新界面第一帧前即透明） ----------------
 * 脚本界面是"先起来、再被藏"，中间 50~200ms 可见，即那一下闪；扫 ActivityThread 补不上——扫到已晚。
 * 解法：注册 Application.ActivityLifecycleCallbacks，在 Created（API 29+ 还有 PreCreated）时把 window
 * alpha 置 0，首次合成即为全透明。仅在 :script 进程生效，退出时注销（回调残留会在引擎死后被系统调用）。
 * ⚠ 接口方法必须全部实现（含 API 29 的 Pre/Post 系列），漏一个就会在 Activity 调度里抛异常。 */
var silentUntil = 0;        // launch 里前推到 now+30s：这段时间内新建的界面一律"创建即自隐"
var autoHiddenCount = 0;        // 计数（state 里能看）
var _lifecycleCb = null, _appRef = null;
function shouldAutoHide(a) {
    try {
        if (!banWake || !a) return false;
        if (banWakeMode === "always") return true;                // always 档：任何新界面都不露脸
        if (Date.now() > silentUntil && !findHosted()) return false;   // smart 档：手动跑脚本时不乱抹，别把用户自己的界面弄没
        return true;
    } catch (e) { return false; }
}
function autoHideActivity(a) {
    try {
        if (!shouldAutoHide(a)) return;
        var w = a.getWindow(); if (!w) return;
        var lp = w.getAttributes(); if (!lp) return;
        if (lp.alpha !== 0) {
            lp.alpha = 0; w.setAttributes(lp); autoHiddenCount++;
            logAlways("界面创建即自隐（第一帧前）: " + a.getClass().getSimpleName());
        }
        if (backOnCreate) backOffOnCreate(a);
    } catch (e) { logVerbose("自隐新界面失败: " + e); }
}
/* 默认后台：在 onCreate（WindowManager.addView 之前）把整个 task 压回后台 —— "不闪"的关键，
 * 原因见 autoBack 处的 OPAQUE 说明。 */
var _backedOff = [];
function wasBackedOff(a) { for (var i = 0; i < _backedOff.length; i++) if (_backedOff[i] === a) return true; return false; }
function backOffOnCreate(a) {
    try {
        if (wasBackedOff(a)) return;
        _backedOff.push(a); if (_backedOff.length > 20) _backedOff.shift();
        var tid = -1; try { tid = a.getTaskId(); } catch (e1) { }
        var ok = false, via = "无";
        try {
            if (tid > 0) {
                var am = context.getSystemService(android.content.Context.ACTIVITY_SERVICE);
                ok = am.moveTaskToBack(tid, true); via = "AM.moveTaskToBack(" + tid + ")";
            }
        } catch (e2) { logVerbose("AM 压后台失败: " + e2); }
        if (!ok) { try { ok = a.moveTaskToBack(true); via = "activity.moveTaskToBack()"; } catch (e3) { logVerbose("activity 压后台失败: " + e3); } }
        logAlways("界面创建即压后台" + (ok ? "（OK via " + via + "）" : "（失败，taskId=" + tid + "）") + ": " + a.getClass().getSimpleName());
    } catch (e) { logVerbose("创建即压后台异常: " + e); }
}
function registerAutoHide() {
    try {
        _appRef = context.getApplicationContext();
        _lifecycleCb = new android.app.Application.ActivityLifecycleCallbacks({
            onActivityPreCreated: function (a, b) { autoHideActivity(a); },
            onActivityCreated: function (a, b) { autoHideActivity(a); },
            onActivityPostCreated: function (a, b) { autoHideActivity(a); },
            onActivityPreStarted: function (a) { autoHideActivity(a); },
            onActivityStarted: function (a) { autoHideActivity(a); },
            onActivityPostStarted: function (a) { },
            onActivityPreResumed: function (a) { autoHideActivity(a); },
            onActivityResumed: function (a) { autoHideActivity(a); },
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
        logAlways("已挂「宿主不唤起」自隐回调（新界面第一帧前 alpha=0）");
    } catch (e) { logAlways("挂自隐回调失败: " + e); }
}
function unregisterAutoHide() {
    try {
        if (_appRef && _lifecycleCb) { _appRef.unregisterActivityLifecycleCallbacks(_lifecycleCb); logVerbose("已注销自隐回调"); }
    } catch (e) { logVerbose("注销自隐回调失败: " + e); }
    _lifecycleCb = null; _appRef = null;
}

/* ---------------- 扫描本进程 Activity ---------------- */
/* 反射句柄只解一次：本函数每 1200ms 由 sync 调用，重复解析的跨 JNI 开销会拖慢整个服务。 */
var _ATcls = null, _ATcurM = null, _ATactsF = null, _recF = {};
/* 解 ActivityThread.mActivities 句柄（scanActivities / activityForeground 共用） */
function getActivityRecords() {
    if (!_ATcls) {
        _ATcls = java.lang.Class.forName("android.app.ActivityThread");
        _ATcurM = _ATcls.getMethod("currentActivityThread");
        _ATactsF = _ATcls.getDeclaredField("mActivities"); _ATactsF.setAccessible(true);
    }
    return _ATactsF.get(_ATcurM.invoke(null));
}
/* 解 ActivityClientRecord.activity 字段（句柄按类名缓存） */
function getRecordActivity(rec) {
    var rcn = String(rec.getClass().getName());
    var rf = _recF[rcn];
    if (!rf) {
        rf = rec.getClass().getDeclaredField("activity"); rf.setAccessible(true);
        _recF[rcn] = rf;
    }
    return rf.get(rec);
}
function scanActivities() {
    var found = [];
    // Explicitly launched script UIs have their own registry. They may have
    // content before Android has attached their decor, or may never resume.
    var background = [];
    if (typeof VH_CONFIG !== "undefined") {
        background = Packages.com.stardust.autojs.execution.ViewHostScriptExecuteActivity.snapshot();
        for (var bi = 0; bi < background.length; bi++) {
            var bg = background[bi];
            if (!bg || bg.isDestroyed() || bg.isFinishing()) continue;
            var parent = bg.findViewById(android.R.id.content);
            if (parent) found.push({ a: bg, cv: parent, background: true });
        }
    }
    try {
        var m = getActivityRecords();
        var it = m.values().iterator();
        while (it.hasNext()) {
            var rec = it.next();
            if (!rec) continue;
            var a = null;
            try { a = getRecordActivity(rec); } catch (e) { continue; }
            if (!a || a.isDestroyed()) continue;
            var activityClass = String(a.getClass().getName());
            if (typeof VH_CONFIG !== "undefined" && activityClass === "com.stardust.autojs.execution.ViewHostScriptExecuteActivity") continue;
            if (activityClass.indexOf("ScriptExecuteActivity") < 0 && activityClass.indexOf("ScriptExecutionActivity") < 0) continue;
            var cv = null;
            try { cv = a.findViewById(android.R.id.content); } catch (e) { }
            if (!cv) continue;
            found.push({ a: a, cv: cv });
        }
    } catch (e) { logAlways("scan fail: " + e); }
    return found;
}
