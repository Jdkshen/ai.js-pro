/* ============================================================================
 * api.js —— viewhost 模块 API（客户端 + MCP 工具层）
 *
 * 模块结构（自上而下四个节，依赖单向）：
 *   1 定位与配置     HERE 自定位、_CFG 兜底落盘目录
 *   2 协议层         ask() —— 内存属性通道 viewhost.req 和 res 加 wake
 *   3 进程管理       ensure() 冷启动、租约健康判定
 *   4 MCP 工具层     DEFS/isTool/handle（dev_vh / dev_snap；snap 默认 format:"jpeg"，
 *                     调用方显式传 png 或给 .png 后缀才走无损）
 *
 * 用法：
 *   脚本内:   var vh = require(".../viewhost/api.js"); vh.ensure(); vh.ask("state");
 *   MCP 对接: var VH = require(APP_DIR + "/server/viewhost/api.js");
 *             // VH.DEFS / VH.isTool / VH.handle（dev_vh / dev_snap）
 *
 * ⚠ 跨文件契约：服务本体在同目录 service.js（独立引擎 dev_script 启动），
 *   协议键名 viewhost.req.* / viewhost.res.* / viewhost.wake / viewhost.lease(.ts)
 *   与 vh_exit_* 由两文件共用 —— 改键名两边一起改。
 * ============================================================================ */

/* ============ 1 定位与配置 ============ */

var REQ = "viewhost.req.", RES = "viewhost.res.", CANCEL = "viewhost.cancel.";
var DEFAULT_WAIT_SEC = 30;
var MAX_WAIT_SEC = 120;
var DEFAULT_ASK_MS = 30000;
var MAX_BUDGET_MS = 180000;
var ENSURE_BUDGET_MS = 25000;
var LAUNCH_OVERHEAD_MS = 8000;

function monoNow() {
    try {
        if (typeof android !== "undefined" && android.os && android.os.SystemClock) {
            return Number(android.os.SystemClock.uptimeMillis());
        }
    } catch (e) { }
    return Date.now();
}

var _CLIENT_ID = (function () {
    var p = 0, nt = 0;
    try { p = android.os.Process.myPid(); } catch (e0) { }
    try { nt = java.lang.System.nanoTime(); } catch (e1) { nt = Date.now(); }
    return p + "-" + String(nt).slice(-6);
})();
/* ⚠ seq 不能用 0 起：每个新脚本引擎都是新进程，seq 会从 1 重开，而属性表是全进程共享的 ——
 * 上一个客户端留下的 viewhost.res.1 还在，新客户端问 seq=1 就会立刻读到那条旧回包（表现为 0ms 假成功）。
 * 用 nanoTime 做起点，跨进程不会撞。 */
var seq = (function () {
    try { return Math.abs(java.lang.System.nanoTime() % 1000000000); } catch (e) { return Math.round(Date.now() % 1e9); }
})();

function canonPath(p) {
    var s = String(p === null || p === undefined ? "" : p).trim().replace(/\\/g, "/");
    if (!s) return "";
    try {
        if (typeof java !== "undefined" && java.io && java.io.File && s.charAt(0) === "/") {
            var jf = new java.io.File(s);
            if (jf.exists()) s = String(jf.getCanonicalPath()).replace(/\\/g, "/");
        }
    } catch (eC) { }
    s = s.replace(/\/+/g, "/")
        .replace(/^\/storage\/emulated\/0(?=\/|$)/, "/sdcard")
        .replace(/^\/storage\/self\/primary(?=\/|$)/, "/sdcard")
        .replace(/^\/sdcard\/sdcard(?=\/|$)/, "/sdcard");
    if (s.length > 1) s = s.replace(/\/+$/, "");
    return s;
}

/* 自定位：往上最多找 4 层，找"含 service.js 的那一层"。
 * 调用方可能在这个目录的子目录里（demo/run.js），所以不能只取自己所在那层。
 * ⚠ 禁止扫描 engines.all() 按 "/service.js" 子串认领：会把异项目的同名 service.js 当成本服务。 */
function findRoot(start) {
    var dir = String(start || "").replace(/\\/g, "/");
    if (!dir) return "";
    if (/\/[^\/]*\.js$/.test(dir)) dir = dir.substring(0, dir.lastIndexOf("/"));
    for (var i = 0; i < 4 && dir && dir !== "/"; i++) {
        try { if (files.exists(dir + "/service.js")) return dir; } catch (e) { }
        var slash = dir.lastIndexOf("/");
        if (slash <= 0) break;
        dir = dir.substring(0, slash);
    }
    return "";
}
var SERVICE_IDENTITY = "aijs.viewhost.service.v1";
var LEASE_OWNER_KEY = "viewhost.lease.owner";
var _EXPLICIT_CFG = (function () {
    try {
        if (typeof global !== "undefined") {
            if (global.__VH_SERVICE_FILE) return String(global.__VH_SERVICE_FILE);
            if (global.__VH_DIR) return String(global.__VH_DIR) + "/service.js";
        }
    } catch (e0) { }
    return "";
})();
var DIR = (function () {
    /* ① 明确配置优先（不从未知运行中引擎猜测） */
    if (_EXPLICIT_CFG) {
        var r0 = findRoot(_EXPLICIT_CFG);
        if (r0) return r0;
    }
    /* ② 模块自身路径（jvm-npm 的 module.uri） */
    try {
        if (typeof module !== "undefined" && module.uri) {
            var r2 = findRoot(String(module.uri));
            if (r2) return r2;
        }
    } catch (e1) { }
    /* ③ 调用方引擎路径（可能在其子目录里，逐级上溯） */
    try {
        var r3 = findRoot(String(engines.myEngine().getSource()));
        if (r3) return r3;
    } catch (e2) { }
    /* ④ 候选目录兜底：按已知项目结构定位，且必须存在 service.js */
    var cands = [
        (function () {
            try {
                if (typeof global !== "undefined" && global.__MCP_DIR) return global.__MCP_DIR + "/server/viewhost";
            } catch (e0) { }
            try {
                var d = files.cwd();
                while (d && d.length > 1) {
                    if (files.exists(d + "/autojs-mcp.js")) return d + "/server/viewhost";
                    var u = d.substring(0, d.lastIndexOf("/"));
                    if (u === d) break;
                    d = u;
                }
            } catch (e1) { }
            return "";
        })(),
        (files.cwd() || "") + "/server/viewhost",
        (files.cwd() || "") + "/viewhost",
        (files.cwd() || "")
    ];
    for (var c = 0; c < cands.length; c++) {
        if (!cands[c]) continue;
        try { if (files.exists(cands[c] + "/service.js")) return cands[c]; } catch (e3) { }
    }
    return "";
})();
var HOST_FILE = DIR ? (DIR + "/service.js") : "";
var HOST_CANON = HOST_FILE ? canonPath(HOST_FILE) : "";

/* ============ 2 协议层 ============ */

function computeRequestBudgetMs(op, fields, explicitMs) {
    var maxMs = Number(_CFG && _CFG.VH_MAX_BUDGET_MS) > 0 ? Number(_CFG.VH_MAX_BUDGET_MS) : MAX_BUDGET_MS;
    var maxWaitSec = Number(_CFG && _CFG.VH_MAX_WAIT_SEC) > 0 ? Number(_CFG.VH_MAX_WAIT_SEC) : MAX_WAIT_SEC;
    if (explicitMs !== undefined && explicitMs !== null) {
        var exp = Number(explicitMs);
        if (isFinite(exp) && exp > 0) return Math.min(Math.round(exp), maxMs);
    }
    var defAsk = Number(_CFG && _CFG.VH_DEFAULT_ASK_MS) > 0 ? Number(_CFG.VH_DEFAULT_ASK_MS) : DEFAULT_ASK_MS;
    if (op === "launch") {
        var rawW = (fields && fields.wait !== undefined && fields.wait !== null && fields.wait !== "") ? fields.wait : DEFAULT_WAIT_SEC;
        var w = (typeof rawW === "boolean") ? NaN : Number(rawW);
        if (!isFinite(w) || w <= 0) w = DEFAULT_WAIT_SEC;
        w = Math.min(w, maxWaitSec);
        /* T05：默认预算覆盖首次等待 + 可执行的一次重试等待 + 收尾；显式更短期限（explicitMs）直接生效，不在此延长 */
        return Math.min(Math.round(w * 2000) + LAUNCH_OVERHEAD_MS, maxMs);
    }
    if (op === "hostWindow" && fields && Number(fields.wait) > 0) {
        return Math.min(Math.max(defAsk, Math.ceil(Math.min(Number(fields.wait), maxWaitSec) * 1000) + 5000), maxMs);
    }
    if (op === "tap" && fields && fields.holdMs !== undefined && fields.holdMs !== null) {
        var hm = Number(fields.holdMs);
        if (isFinite(hm) && hm > 0) return Math.min(Math.max(defAsk, Math.round(hm) + 8000), maxMs);
    }
    return Math.min(defAsk, maxMs);
}

function ask(op, fields, ms) {
    var o = {};
    if (fields && typeof fields === "object") {
        for (var k in fields) {
            if (Object.prototype.hasOwnProperty.call(fields, k)) o[k] = fields[k];
        }
    }
    var budgetMs = computeRequestBudgetMs(op, o, ms);
    var tStartWall = Date.now();
    var tStartMono = monoNow();
    o.seq = ++seq;
    o.op = op;
    o.ts = tStartWall;
    o.sentMono = tStartMono;
    o.budgetMs = budgetMs;
    o.deadline = tStartWall + budgetMs;
    o.deadlineMono = tStartMono + budgetMs;
    o.reqId = o.reqId || ("r-" + _CLIENT_ID + "-" + o.seq + "-" + tStartMono);
    var reqKey = REQ + o.seq, resKey = RES + o.seq;
    try { java.lang.System.clearProperty(resKey); } catch (e) { }
    try { java.lang.System.clearProperty(CANCEL + o.reqId); } catch (eCl) { }   // 同 reqId 重试时清掉旧 CANCEL，避免被误当已取消
    try { java.lang.System.setProperty(reqKey, JSON.stringify(o)); }
    catch (e) { return { __err: "写请求失败: " + e }; }
    try { java.lang.System.setProperty("viewhost.wake", java.lang.System.nanoTime() + "-" + o.seq); } catch (e) { }
    while (monoNow() < o.deadlineMono) {
        var raw = "";
        try { raw = String(java.lang.System.getProperty(resKey) || ""); } catch (e) { }
        if (raw) {
            try { java.lang.System.clearProperty(resKey); } catch (e) { }
            var r = null;
            try { r = JSON.parse(raw); } catch (e) { return { __err: "回包解析失败: " + raw.substring(0, 80) }; }
            return r.ok ? r.data : { __err: r.err, __stage: r.stage, __expired: r.expired, __cancelled: r.cancelled };
        }
        var rem = o.deadlineMono - monoNow();
        if (rem <= 0) break;
        sleep(Math.min(25, rem));
    }
    try { java.lang.System.clearProperty(reqKey); } catch (e) { }
    try { java.lang.System.setProperty(CANCEL + o.reqId, String(Date.now())); } catch (eC) { }
    return { __err: "timeout (" + budgetMs + "ms, viewhost not running or busy?)", __timeout: true, __reqId: o.reqId };
}

/* ============ 3 进程管理 ============ */

/* 冷启动：停旧实例 → 等真退出 → 起 → 等就绪（防新旧实例抢指令） */
/* 数一下现在有几个 vh 服务实例（按引擎 source 判断）。
 * ⚠ 多实例是灾难：它们同时抢 viewhost.req.*，一个托管一个还原，状态互踩。
 *   所以 ensure() 不能只看「有没有响应」，必须保证**只有 1 个**。 */
function readLeaseOwner() {
    try {
        var raw = String(java.lang.System.getProperty(LEASE_OWNER_KEY) || "");
        if (!raw) return null;
        var o = JSON.parse(raw);
        return (o && typeof o === "object") ? o : null;
    } catch (e) { return null; }
}

function leaseOwnerMatchesService(owner) {
    if (!owner) return false;
    if (owner.serviceId && owner.serviceId !== SERVICE_IDENTITY) return false;
    if (HOST_CANON && owner.servicePath) {
        if (canonPath(owner.servicePath) !== HOST_CANON) return false;
    }
    return true;
}

function isLeaseRecordHealthy(owner, tsFallback, nowMs) {
    var tNow = nowMs || Date.now();
    if (owner) {
        if (!leaseOwnerMatchesService(owner)) return false;
        if (owner.op === "shutdown") return false;   // 收尾中的旧实例不再作为可服务实例（T08/T05）
        var ts = Number(owner.ts || 0);
        var pts = Number(owner.progressTs || 0);
        var busyUntil = Number(owner.busyUntil || 0);
        /* 与服务端 isOwnerRecordAlive 的 2.5s 判活对齐：3s 内的心跳/进度/忙期才算健康 */
        if (ts > 0 && (tNow - ts) < 3000) return true;
        if (pts > 0 && (tNow - pts) < 3000) return true;
        if (busyUntil > tNow) return true;
        return false;
    }
    var t = Number(tsFallback || 0);
    return t > 0 && (tNow - t) < 3000;
}

function countInstances() {
    var n = 0;
    try {
        var es = engines.all();
        for (var i = 0; i < es.length; i++) {
            try { if (isVhEngine(es[i])) n++; } catch (e) { }
        }
    } catch (e) { }
    return n;
}

function leaseFresh() {
    try {
        var owner = readLeaseOwner();
        var t = Number(java.lang.System.getProperty("viewhost.lease.ts") || 0);
        return isLeaseRecordHealthy(owner, t, Date.now());
    } catch (e) { return false; }
}

/* 引擎身份校验：只认与本模块 HOST_FILE 规范路径一致的实例，或通过租约核实了身份的裸名引擎。
 * ⚠ 禁止按 "/service.js" 子串匹配：异项目的 service.js 或路径含 service.js 的脚本会被误停。 */
function isVhEngine(e) {
    if (!e) return false;
    var src = "";
    try { src = String(e.getSource() || ""); } catch (e0) { src = ""; }
    if (src && src.indexOf("/") >= 0) {
        if (!HOST_CANON) return false;
        return canonPath(src) === HOST_CANON;
    }
    /* 裸文件名（无路径分隔符）时，必须由有效服务身份租约证明其 engineId */
    try {
        var owner = readLeaseOwner();
        if (owner && leaseOwnerMatchesService(owner) && owner.engineId !== undefined && owner.engineId !== null) {
            if (e.id !== undefined && String(e.id) === String(owner.engineId)) return true;
        }
    } catch (e1) { }
    return false;
}

function hasAnyEngineById(ids) {
    if (!ids || !ids.length) return false;
    try {
        var es = engines.all();
        for (var i = 0; i < es.length; i++) {
            for (var j = 0; j < ids.length; j++) {
                try { if (es[i] && es[i].id === ids[j]) return true; } catch (e0) { }
            }
        }
    } catch (e) { }
    return false;
}

function ensure(deadlineMono) {
    if (!HOST_FILE || (typeof files !== "undefined" && files.exists && !files.exists(HOST_FILE))) {
        try { console.log("[vh] 未定位到本模块 service.js，拒绝启动（DIR=" + DIR + "）"); } catch (eL0) { }
        return false;
    }
    /* T14：悬浮窗权限预检（只检查，不自动弹授权、不替用户开权限）；缺权限立即给出可操作原因 */
    try {
        if (typeof floaty !== "undefined" && floaty && typeof floaty.checkPermission === "function") {
            if (!floaty.checkPermission()) {
                try { console.log("[vh] 缺少悬浮窗权限：请在系统设置/应用权限中允许「显示悬浮窗」后重试（本模块不会自动弹授权）"); } catch (eFp0) { }
                return false;
            }
        }
    } catch (eFp) { }
    /* 清理陈旧的一次性标记/回包（超过 10 分钟），避免全局属性表长期残留 */
    try {
        var _pks = java.lang.System.getProperties().stringPropertyNames().toArray();
        var _pnow = Date.now();
        for (var _pi = 0; _pi < _pks.length; _pi++) {
            var _pk = String(_pks[_pi]);
            if (_pk.indexOf("viewhost.cancel.") === 0) {
                var _pcv = Number(java.lang.System.getProperty(_pk) || 0);
                if (!(_pcv > 0) || _pnow - _pcv > 600000) { try { java.lang.System.clearProperty(_pk); } catch (ePc) { } }
            } else if (_pk.indexOf("viewhost.res.") === 0) {
                var _prt = 0;
                try { _prt = Number(JSON.parse(String(java.lang.System.getProperty(_pk) || "")).ts || 0); } catch (ePr) { }
                if (!_prt || _pnow - _prt > 600000) { try { java.lang.System.clearProperty(_pk); } catch (ePr2) { } }
            }
        }
    } catch (eSweep) { }
    var _ensureBudgetCfg = Number(_CFG && _CFG.VH_ENSURE_BUDGET_MS) > 0 ? Number(_CFG.VH_ENSURE_BUDGET_MS) : ENSURE_BUDGET_MS;
    var _dl = (deadlineMono && isFinite(deadlineMono)) ? deadlineMono : (monoNow() + _ensureBudgetCfg);
    if (_dl - monoNow() <= 0) return false;
    /* 旧实例正在收尾（owner.op=shutdown）：先等它释放租约（上限 8s 且不超过本请求期限），
     * 避免把正在还原的旧实例当成异常停掉，或与它清理时的 cancel 撞车（T08/C30）。 */
    try {
        var _shO = readLeaseOwner();
        if (_shO && _shO.op === "shutdown" && leaseOwnerMatchesService(_shO)
            && ((Date.now() - Number(_shO.ts || 0)) < 3000 || Number(_shO.busyUntil || 0) > Date.now())) {
            var _waitEnd = Math.min(_dl, monoNow() + 8000);
            while (monoNow() < _waitEnd) {
                sleep(120);
                var _sh2 = readLeaseOwner();
                if (!_sh2 || _sh2.op !== "shutdown" || !leaseOwnerMatchesService(_sh2)) break;
            }
            var _sh3 = readLeaseOwner();
            if (_sh3 && _sh3.op === "shutdown" && leaseOwnerMatchesService(_sh3)
                && ((Date.now() - Number(_sh3.ts || 0)) < 3000 || Number(_sh3.busyUntil || 0) > Date.now())) {
                try { console.log("[vh] 旧实例仍在收尾，稍后重试（未强停）"); } catch (eL3) { }
                return false;
            }
        }
    } catch (eShW) { }
    var alive = countInstances();
    if (alive === 1 && leaseFresh()) return true;     // 健康：一个实例 + 租约新鲜（不 ask，避免误杀忙实例）
    var up = false;
    if (alive === 1) {
        var _probeMs = Math.min(5000, Math.max(50, _dl - monoNow()));
        var s = ask("state", null, _probeMs);         // 租约不在才探测，给 5 秒余量（受总预算限制）
        up = !(s && s.__err);
        if (up) {
            if (s.serviceId && s.serviceId !== SERVICE_IDENTITY) up = false;
            else if (s.servicePath && HOST_CANON && canonPath(s.servicePath) !== HOST_CANON) up = false;
            else return true;
        }
        /* 探活超时后必须复核身份、心跳和工作进度：心跳在探测期间已恢复的实例不得停杀。 */
        var aliveAfter = countInstances();
        var ownerAfter = readLeaseOwner();
        var tsAfter = 0;
        try { tsAfter = Number(java.lang.System.getProperty("viewhost.lease.ts") || 0); } catch (eTs) { }
        if (aliveAfter === 1 && isLeaseRecordHealthy(ownerAfter, tsAfter, Date.now())) {
            try { console.log("[vh] state 超时但租约心跳/进度已恢复，保留现有实例"); } catch (eL1) { }
            return true;
        }
    }
    if (!up && alive === 0 && leaseFresh()) {
        var owner0 = readLeaseOwner();
        if (!owner0 || leaseOwnerMatchesService(owner0)) {
            return true;
        }
    }
    /* 服务没起，或者本服务的实例异常/多开 → 只停已核实归属本服务的实例，不动异项目脚本 */
    var stoppedIds = [];
    try {
        var es = engines.all();
        for (var i = 0; i < es.length; i++) {
            try {
                if (isVhEngine(es[i])) {
                    var _src = String(es[i].getSource());
                    try { console.log("[vh] 停本模块旧实例: " + _src + "（id=" + es[i].id + "）"); } catch (eL) { }
                    if (es[i].id !== undefined && es[i].id !== null) stoppedIds.push(es[i].id);
                    es[i].forceStop();
                }
            } catch (e) { }
        }
    } catch (e) { }
    for (var t = 0; t < 30; t++) {
        if (monoNow() >= _dl) break;
        var stillRunning = hasAnyEngineById(stoppedIds);
        var _lv = 0;
        try { _lv = Number(java.lang.System.getProperty("viewhost.lease.ts") || 0); } catch (eL) { }
        var _own = readLeaseOwner();
        var ownerStopped = !_own || (stoppedIds.length > 0 && stoppedIds.indexOf(_own.engineId) >= 0);
        if (!stillRunning && (!_lv || Date.now() - _lv > 2500 || ownerStopped)) break;
        sleep(120);
    }
    /* 只在租约确实属于已停止实例或已过期时清理，不无条件清掉其他健康实例的全局租约 */
    try {
        var _curOwn = readLeaseOwner();
        var _curTs = Number(java.lang.System.getProperty("viewhost.lease.ts") || 0);
        var _canClear = !_curOwn || (stoppedIds.indexOf(_curOwn.engineId) >= 0) || !isLeaseRecordHealthy(_curOwn, _curTs, Date.now());
        if (_canClear) {
            java.lang.System.clearProperty("viewhost.lease");
            java.lang.System.clearProperty("viewhost.lease.ts");
            java.lang.System.clearProperty(LEASE_OWNER_KEY);
        }
    } catch (e) { }
    try {
        engines.execScriptFile(HOST_FILE, {
            path: DIR,
            arguments: {
                viewhost_service_id: SERVICE_IDENTITY,
                viewhost_expected_path: HOST_CANON
            }
        });
    } catch (e) { return false; }
    var ensureDeadline = Math.min(monoNow() + _ensureBudgetCfg, _dl);
    var _gap = 150;
    while (monoNow() < ensureDeadline) {
        var rem = ensureDeadline - monoNow();
        if (rem <= 0) break;
        var st = ask("state", null, Math.min(1500, rem));
        if (!st.__err) {
            try { console.log("[vh] 已就绪，服务文件: " + HOST_FILE); } catch (eR) { }
            return true;
        }
        var rem2 = ensureDeadline - monoNow();
        if (rem2 <= 0) break;
        sleep(Math.min(_gap, rem2));
        _gap = Math.min(Math.round(_gap * 1.6), 1500);
    }
    return false;
}

/* ============ 4 MCP 工具层 ============ */

// 上下文兜底配置：文本返回超限自动落盘、只回摘要（与 registry / dev_js 同款，
// 防控件树/JSON 等大文本撑爆对话上下文，累计到客户端上限导致发送失败）。
var _CFG = (function () {
    try { return require(DIR + "/../../core/config.js"); } catch (e) { return {}; }
})();
var _VH_LIMIT = _CFG.MAX_CHUNK_SIZE || 131072;
var _VH_DIR = (_CFG.AUTO_DUMP_DIR && _CFG.AUTO_DUMP_DIR.length > 0) ? _CFG.AUTO_DUMP_DIR
    : ((_CFG.WRITE_DIR && _CFG.WRITE_DIR.length > 0) ? _CFG.WRITE_DIR
        : (function () { try { return String(android.os.Environment.getExternalStorageDirectory().getAbsolutePath()) + "/AjMcp/"; } catch (e) { return "/storage/emulated/0/AjMcp/"; } })());
if (_VH_DIR.charAt(_VH_DIR.length - 1) !== "/") _VH_DIR += "/";

function call(op, args, timeoutMs, deadlineMono) {
    op = String(op || "");
    var a = {};
    for (var k in (args || {})) {
        if (k === "op" || k === "timeoutMs" || args[k] === undefined || args[k] === null) continue;
        a[k] = args[k];
    }
    /* T05/C15/C18：冷启动探测/停旧/等就绪与指令共用同一总预算；显式更短期限直接生效 */
    var budget = computeRequestBudgetMs(op, a, timeoutMs);
    if (!deadlineMono) deadlineMono = monoNow() + budget;
    if (!ensure(deadlineMono)) {
        var _spent = budget - Math.max(0, deadlineMono - monoNow());
        return { op: op, err: "viewhost 起不来（启动未在预算内完成；请检查是否已授予悬浮窗权限、service.js 路径/日志）", __stage: "ensure", __elapsedMs: _spent };
    }
    var rem = deadlineMono - monoNow();
    if (rem <= 20) return { op: op, err: "请求预算在启动阶段用尽（viewhost 未就绪）", __timeout: true };
    var r = ask(op, a, Math.max(1, rem));
    return (r && r.__err) ? { op: op, err: r.__err, __timeout: r.__timeout, __expired: r.__expired, __cancelled: r.__cancelled } : { op: op, ok: true, data: r };
}

/* PNG → base64（按 maxWidth 等比缩放，降分辨率省 token；format: "jpeg" 走 JPEG 压缩省更多） */
/* 截图回传编码：分阶段报告错误（读取 / 解码 / 压缩 / 回传），任何失败都返回 {ok:false, stage, error}，由调用方决定不假报成功。 */
/* 截图回传编码（T09）：
 *  ① 未缩放且目标格式与原图一致 → 直接读原文件 base64（零解码、零重编码）；
 *  ② 需缩放 → 先 inJustDecodeBounds 探尺寸，再按 inSampleSize 采样解码，避免「全尺寸解码后再缩小」；
 *  ③ 分阶段报告错误（读取 / 解码 / 压缩 / 回传），失败返回 {ok:false, stage, error}，调用方不得假报成功。 */
function pngToBase64(path, maxWidth, format, allowReuse, deadlineMono) {
    function expired() { return deadlineMono && monoNow() >= deadlineMono; }
    var timeout = { ok: false, stage: "回传", error: "截图请求预算用尽" };
    if (expired()) return timeout;
    var src = String(path || "");
    if (!src) return { ok: false, stage: "读取", error: "缺少图片路径" };
    try { if (typeof files !== "undefined" && files.exists && !files.exists(src)) return { ok: false, stage: "读取", error: "文件不存在: " + src }; } catch (e0) { }
    var fmt = String(format || "").toLowerCase();
    var wantJpg = (fmt === "jpeg" || fmt === "jpg");
    var wantPng = (fmt === "png");
    var srcIsJpg = /\.jpe?g$/i.test(src);
    var srcIsPng = /\.png$/i.test(src);
    var mw = parseInt(maxWidth);
    if (isNaN(mw) || mw < 0) mw = 0;
    /* ① 原编码复用：不缩放，且（未指定 format 或指定格式与原图一致） */
    /* 仅当调用方显式指定与原图一致的 format 时才直接复用；缺省 format（仅补默认 JPEG）仍走解码路径，能如实报告解码失败 */
    var keepOriginal = (allowReuse === true) && (mw === 0) && ((wantJpg && srcIsJpg) || (wantPng && srcIsPng));
    if (keepOriginal) {
        try {
            var rawB64 = null;
            try { if (typeof files !== "undefined" && files.read) rawB64 = files.read(src, "base64"); } catch (eR0) { rawB64 = null; }
            if (expired()) return timeout;
            if (!rawB64) {
                var fis = new java.io.FileInputStream(src);
                try {
                    var bos = new java.io.ByteArrayOutputStream();
                    var bf = java.lang.reflect.Array.newInstance(java.lang.Byte.TYPE, 65536);
                    var bn = 0;
                    while ((bn = fis.read(bf)) > 0) {
                        if (expired()) return timeout;
                        bos.write(bf, 0, bn);
                    }
                } finally { try { fis.close(); } catch (eC1) { } }
                if (expired()) return timeout;
                rawB64 = android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP);
            }
            if (!rawB64) return { ok: false, stage: "读取", error: "读取原图编码失败: " + src };
            var flen = 0;
            try { flen = new java.io.File(src).length(); } catch (eLen) { flen = 0; }
            return { ok: true, b64: String(rawB64), dim: "?x?", src: "?x?", mime: srcIsJpg ? "image/jpeg" : "image/png", bytes: flen, reused: true };
        } catch (eFast) { return { ok: false, stage: "读取", error: String(eFast) }; }
    }
    /* ② bounds 探测 + 采样解码（避免全尺寸解码） */
    var bw = 0, bh = 0;
    try {
        var bo = new android.graphics.BitmapFactory.Options();
        bo.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeFile(src, bo);
        bw = Number(bo.outWidth) || 0;
        bh = Number(bo.outHeight) || 0;
    } catch (eB) { }
    var sample = 1;
    if (mw > 0 && bw > mw) {
        while (Math.ceil(bw / (sample * 2)) >= mw) sample *= 2;
    }
    var opts = new android.graphics.BitmapFactory.Options();
    if (sample > 1) opts.inSampleSize = sample;
    var bmp = null;
    if (expired()) return timeout;
    try { bmp = android.graphics.BitmapFactory.decodeFile(src, opts); }
    catch (eDec) { return { ok: false, stage: "解码", error: String(eDec) }; }
    if (bmp == null) return { ok: false, stage: "解码", error: "decodeFile 返回 null: " + src };
    var out = bmp, w0 = bmp.getWidth(), h0 = bmp.getHeight();
    if (!(w0 > 0) || !(h0 > 0)) { try { bmp.recycle(); } catch (eR1) { } return { ok: false, stage: "解码", error: "解码尺寸为空: " + w0 + "x" + h0 }; }
    try {
        if (expired()) return timeout;
        if (mw > 0 && w0 > mw) {
            out = android.graphics.Bitmap.createScaledBitmap(bmp, mw, Math.max(1, Math.round(h0 * mw / w0)), true);
            if (!out) return { ok: false, stage: "压缩", error: "createScaledBitmap 返回 null" };
        }
        if (expired()) return timeout;
        var isJpg = (fmt === "jpeg" || fmt === "jpg") || (!fmt && !srcIsPng);
        var baos = new java.io.ByteArrayOutputStream();
        var cok = out.compress(isJpg ? android.graphics.Bitmap.CompressFormat.JPEG : android.graphics.Bitmap.CompressFormat.PNG,
            isJpg ? 85 : 100, baos);
        if (cok === false) return { ok: false, stage: "压缩", error: "Bitmap.compress 返回 false" };
        if (expired()) return timeout;
        var bytes = baos.toByteArray();
        if (!bytes || bytes.length === 0) return { ok: false, stage: "压缩", error: "压缩结果为空" };
        var b64 = null;
        try { b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP); }
        catch (eB64) { return { ok: false, stage: "回传", error: String(eB64) }; }
        if (!b64) return { ok: false, stage: "回传", error: "base64 编码为空" };
        var dim = out.getWidth() + "x" + out.getHeight();
        return { ok: true, b64: b64, dim: dim, src: (bw > 0 ? bw : w0) + "x" + (bh > 0 ? bh : h0), mime: isJpg ? "image/jpeg" : "image/png", bytes: bytes.length, sampled: sample > 1 ? sample : undefined };
    } catch (eEnc) {
        return { ok: false, stage: "压缩", error: String(eEnc) };
    } finally {
        try { if (out !== bmp) out.recycle(); bmp.recycle(); } catch (eR) { }
    }
}

/* 回包 → 给模型看的文本 */
function fmt(op, r) {
    if (r && r.err) return "❌ " + op + " 失败: " + r.err;
    var d = r ? r.data : null;
    if (d === null || d === undefined) return "✅ " + op + " 完成";
    if (op === "query") {
        var ns = d.nodes || [];
        /* 截断必须明说：不提示的话调用方会以为拿到了完整树，据此判断「某控件不存在」。 */
        var lines = ["共 " + ns.length + " 个节点（当前托管：" + d.name + "）"
            + (d.truncated ? "  ⚠ 已截断（传 max 提上限，最大 5000）" : "")];
        for (var i = 0; i < ns.length; i++) {
            var n = ns[i];
            lines.push(n.cls + " @" + n.x + "," + n.y + " " + n.w + "x" + n.h
                + (n.id ? " id=" + n.id : "")
                + (n.click ? " [可点]" : "")
                + (n.vis ? "" : " [不可见]")
                + (n.text ? "  “" + n.text + "”" : ""));
        }
        return lines.join("\n");
    }
    if (op === "state") {
        var busyTxt = d.busy ? (" 忙=" + d.busy.op + "(" + d.busy.remainingMs + "ms)") : "";
        var liveN = (d.liveCount !== undefined ? d.liveCount : (d.live || 0));
        var lines2 = ["pid=" + d.pid + " 已托管=" + d.hosted + " 直连=" + liveN
            + " 当前=" + d.current + (d.currentTargetId ? "(" + d.currentTargetId + ")" : "")
            + " 窗宽=" + d.winW + " 缩放=" + d.zoom + "/" + d.scale
            + " 折叠=" + d.folded + " 自动搬弹窗=" + d.autoWin + " 宿主压后台=" + d.hideHost
            + " 实际透明=" + (d.transparent !== undefined ? d.transparent : d.transMode) + busyTxt];
        var its = d.items || [];
        for (var j = 0; j < its.length; j++) {
            var it = its[j];
            var _ph = it.hostState || (it.live ? "live" : it.hosted ? "hosted" : it.hosting ? "hosting" : it.restoring ? "restoring" : "idle");
            var _flags = [];
            if (it.live) _flags.push("live");
            if (it.translucent) _flags.push("transparent");
            if (it.hidden) _flags.push("hidden");
            lines2.push("  " + (it.current ? "▶ " : "  ") + it.name
                + " [" + it.kind + "/" + _ph + "]"
                + (it.targetId ? " id=" + it.targetId : "")
                + " hosted=" + it.hosted
                + (_flags.length ? " (" + _flags.join(",") + ")" : "")
                + (it.vw ? " " + it.vw + "x" + it.vh : "")
                + (it.hostError ? " err:" + it.hostError : (it.blocked ? " blocked:" + it.blocked : ""))
                + (it.file ? "  " + it.file : ""));
        }
        return lines2.join("\n");
    }
    return "✅ " + op + "\n" + JSON.stringify(d, null, 1);
}

var DEFS = [{
    name: "dev_vh",
    description: "视图托管服务(viewhost)的指令口: 把同进程里的脚本界面 / Dialog / PopupWindow 搬进悬浮窗, "
        + "之后读它的控件树、点它、给它填字、把它截成图片(默认 JPEG, 可显式 PNG)、派发按键 —— **全程不需要无障碍/root/截图授权**"
        + "(读的是同进程内的 View 对象)。"
        + "op=query 读控件树; op=tap 按 text 或 x,y 点(真实触摸事件派发, longPress:true/holdMs 可长按); op=setText 按 text(hint/最近标签)或 index 填字; "
        + "op=snap 把托管视图本身画成图片(零权限、原尺寸、不带屏幕背景; 默认 JPEG, 显式 png 无损); "
        + "op=resize 改浮窗宽(scale:0.5 = 屏幕的一半, 或 w = 1080 基准 px); op=zoom 改内容缩放(0.15~1, 1=刚好装下); "
        + "op=bar 折叠/展开控制条; op=launch 起脚本并托管(需要 file); op=host/unhost/restore 托管与还原; "
        + "op=key 派发 back/home 等; op=hostWindow 搬指定弹窗; op=state 看总览; op=exit 收服务。"
        + "⚠ 新出现的 Dialog/PopupWindow 会自动搬进来(不用手动 host)。服务没跑时自动冷启动(约 2-4s)。",
    inputSchema: {
        type: "object",
        properties: {
            targetId: { type: "string", description: "目标标识: 同文件多实例/精确指定时用; 与 name/file 同时给时须同时匹配" },
            force: { type: "boolean", description: "host/launch/hostWindow 用: 仅本次显式强制托管(绕过 Compose 预检), 不长期继承" },
            mode: { type: "string", description: "banwake 用: opaque(不透明) / translucent(透明托管)", enum: ["opaque", "translucent"] },
            maxWidth: { type: "number", description: "snap 用: 回图等比缩到该宽度(0/不传=原尺寸)", minimum: 0 },
            keep: { type: "boolean", description: "snap 用: 是否保留原图文件(默认 false; 给了 path 等于保留)" },
            offscreen: { type: "boolean", description: "显式允许隐藏/离屏控件参与匹配与操作(默认只选可见控件)" },
            maxPixels: { type: "number", description: "snap 用: 像素预算上限(默认 24M)", minimum: 1 },
            memBudgetMb: { type: "number", description: "snap 用: 截图内存预算 MB(默认 96)", minimum: 1 },
            op: {
                type: "string",
                description: "指令",
                enum: ["state", "host", "unhost", "restore", "query", "snap", "resize", "fit", "zoom", "bar",
                    "tap", "swipe", "setText", "launch", "banwake", "wake", "kill", "hostWindow",
                    "finish", "key", "start", "exit"]
            },
            text: { type: "string", description: "tap/setText 用: 目标控件的文本(子串匹配); setText 时也接受 hint 或旁边的标签" },
            /* setText 走 view.setText()，实测**会**触发 addTextChangedListener 注册的 TextWatcher
             * （连续写同一框计数 1→2→3 稳定累加），「输入即搜索」这类 UI 能正常联动。
             * 要模拟逐字输入（每次按键都触发）才用 op:key。 */
            longPress: { type: "boolean", description: "tap 用: true = 长按(默认 600ms)。默认路径 DOWN/UP 同一 eventTime(时间差 0)，靠时间差判长按的控件会失灵；这个开关才把时间差拉开" },
            holdMs: { type: "number", description: "tap 用: 长按保持毫秒(上限 10000)，与 longPress 二选一，优先级更高" },
            x: { type: "number", description: "tap 用: 按坐标点时给 x" },
            y: { type: "number", description: "tap 用: 坐标点的 y" },
            index: { type: "number", description: "setText/hostWindow 用: 第几个输入框 / 第几个窗口" },
            value: { type: "string", description: "setText 要填的内容; key 时是 back/home/enter 这类键名" },
            code: { type: "number", description: "key 用: 直接给 KeyEvent 键码(与 value 二选一)" },
            file: { type: "string", description: "launch 用: 要托管脚本的绝对路径" },
            name: { type: "string", description: "host/unhost/finish/snap 用: 界面名(unhost 优先精确匹配, 其余子串)" },
            path: { type: "string", description: "snap 用: 原图存哪(给了它就等于要留文件; 不回图只返回文本错误时也会保留)" },
            max: { type: "number", description: "query 用: 节点上限, 默认 1500, 最大 5000 (超长页面要看全树时提这个)" },
            whole: { type: "boolean", description: "snap 用: true = 连控制条一起画(整个浮窗), 默认只画页面内容" },
            format: { type: "string", description: "snap 用: jpeg(默认, 体积约为 png 的 1/3, 省带宽省 token) / png(无损); 也支持按 .png 路径推断", enum: ["png", "jpeg", "jpg"] },
            w: { type: "number", description: "resize 用: 浮窗宽(1080 基准 px)" },
            scale: { type: "number", description: "resize 用: 直接给比例, 0.5 = 屏幕的一半" },
            zoom: { type: "number", description: "zoom 用: 内容缩放 0.15~1, 1 = 刚好装下(默认)" },
            /* 不写 type：既接受 boolean（true 折叠 / false 展开），也接受字符串 "toggle"（切换）。
             * 写死 type:"boolean" 会让客户端的类型校验把 "toggle" 拒掉。 */
            fold: { description: "bar 用: true/1 = 折叠, false/0 = 展开, \"toggle\" = 切换" },
            cls: { type: "string", description: "hostWindow/start 用: 窗口或 Activity 的类名" },
            action: { type: "string", description: "start 用: Intent action" },
            uri: { type: "string", description: "start 用: Intent data uri" },
            on: { type: "boolean", description: "banwake 用: 托管后是否把宿主压到后台(默认 true)" },
            host: { type: "boolean", description: "launch 用: 起来后立刻托管, 默认 true" },
            wait: { type: "number", description: "等待界面或弹窗就绪的秒数，launch 默认 30，hostWindow 默认立即查找，上限 120，总时长受请求预算限制", minimum: 0.001, maximum: 120 },
            reload: { type: "boolean", description: "launch 用: 脚本已在跑时是否杀掉重载" },
            exit_on_double_back: { type: "boolean", description: "launch 用: 该脚本双击返回键是否真退出" },
            x1: { type: "number", description: "swipe 用: 起点 x" },
            y1: { type: "number", description: "swipe 用: 起点 y" },
            x2: { type: "number", description: "swipe 用: 终点 x" },
            y2: { type: "number", description: "swipe 用: 终点 y" }
        },
        required: ["op"]
    }
}, {
    name: "dev_snap",
    description: "截「托管在浮窗里的页面内容」并直接返回图片(默认 JPEG, 可指定 PNG) —— 和 dev_capture 一样回图, 但**不需要截图授权、"
        + "不需要无障碍、不需要 root**(画的是同进程里那个 View 对象本身, 只有页面那块、不带屏幕背景)。"
        + "前提: 有界面正在被托管(没有就用 dev_vh {op:\"launch\", file:\"...\"} 先挂一个)。"
        + "按 maxWidth 等比缩放后再回, 降分辨率能明显省 token。",
    inputSchema: {
        type: "object",
        properties: {
            maxWidth: { type: "number", description: "等比缩到该宽度再返回; 不传或 0 = 原尺寸(1080 宽约 150KB, 很占 token, 建议 540)", minimum: 0 },
            targetId: { type: "string", description: "截哪个托管项(目标标识), 与 name 二选一" },
            name: { type: "string", description: "截哪个托管项, 默认当前项" },
            whole: { type: "boolean", description: "true = 连控制条一起画(整个浮窗), 默认只画页面内容" },
            offscreen: { type: "boolean", description: "显式允许隐藏/离屏视图参与命中(默认只选可见)" },
            path: { type: "string", description: "原图存哪(给了它就等于要留文件)" },
            keep: { type: "boolean", description: "是否把原尺寸原图留在手机上, 默认 false = 不落盘(临时图自动清理)" },
            format: { type: "string", description: "jpeg(默认, 体积约为 png 的 1/3 省 token) / png(无损)", enum: ["png", "jpeg", "jpg"] }
        }
    }
}];

function isTool(name) { return name === "dev_vh" || name === "dev_snap"; }

/* T13：按 op 校验公开参数（MCP 客户端可能不执行 schema 校验，这里兜底；不合法时零副作用） */
var _VH_OPS = ["state", "host", "unhost", "restore", "query", "snap", "resize", "fit", "zoom", "bar", "tap", "swipe", "setText", "launch", "banwake", "wake", "kill", "hostWindow", "finish", "key", "start", "exit"];
function validateArgs(op, a) {
    if (!a || typeof a !== "object") return null;
    if (op && _VH_OPS.indexOf(String(op)) < 0) return "未知指令 op: " + op + "（可用: " + _VH_OPS.join("/") + "）";
    if (a.force !== undefined && a.force !== null && typeof a.force !== "boolean") return "force 必须是布尔值 true/false";
    if (a.mode !== undefined && a.mode !== null && a.mode !== "opaque" && a.mode !== "translucent") return "mode 只能是 opaque/translucent";
    if (a.keep !== undefined && a.keep !== null && typeof a.keep !== "boolean" && a.keep !== 0 && a.keep !== 1 && a.keep !== "0" && a.keep !== "1" && a.keep !== "true" && a.keep !== "false") return "keep 必须是布尔值";
    if (a.maxWidth !== undefined && a.maxWidth !== null) { var mw = Number(a.maxWidth); if (!isFinite(mw) || mw < 0) return "maxWidth 必须是非负数字"; }
    if (a.maxPixels !== undefined && a.maxPixels !== null) { var mp = Number(a.maxPixels); if (!isFinite(mp) || mp <= 0) return "maxPixels 必须是正数"; }
    if (a.memBudgetMb !== undefined && a.memBudgetMb !== null) { var mm = Number(a.memBudgetMb); if (!isFinite(mm) || mm <= 0) return "memBudgetMb 必须是正数"; }
    if (a.offscreen !== undefined && a.offscreen !== null && typeof a.offscreen !== "boolean") return "offscreen 必须是布尔值";
    if (a.targetId !== undefined && a.targetId !== null && typeof a.targetId !== "string") return "targetId 必须是字符串";
    if (a.format !== undefined && a.format !== null && ["png", "jpeg", "jpg"].indexOf(String(a.format).toLowerCase()) < 0) return "format 只能是 png/jpeg";
    if (a.wait !== undefined && a.wait !== null && a.wait !== "") {
        var _wv = (typeof a.wait === "boolean") ? NaN : Number(a.wait);
        if (!isFinite(_wv) || _wv <= 0) return "wait 必须是有限正数（秒）";
        if (_wv > 120) return "wait 上限 120 秒";
    }
    if (op === "banwake" && a.on !== undefined && a.on !== null) { var sOn = String(a.on).toLowerCase(); if (!(a.on === true || a.on === false || a.on === 0 || a.on === 1 || sOn === "true" || sOn === "false" || sOn === "0" || sOn === "1")) return "banwake 的 on 无效（可用 true/false）"; }
    return null;
}

function handle(name, args) {
    if (!isTool(name)) return { text: "❌ 不是本模块的工具: " + name };
    var a = args || {};
    var op = String(a.op || (name === "dev_snap" ? "snap" : ""));
    if (!op) return { text: "❌ dev_vh 需要 op（state/host/query/snap/tap/setText/launch/…）" };
    var _vErr = validateArgs(op, a);
    if (_vErr) return { text: "❌ " + name + " 参数无效: " + _vErr, isError: true };
    /* dev_snap 默认 JPEG：调用方没显式给 format 时补 jpeg（服务端后缀推断只在有 .jpg 后缀时生效）。
     * ⚠ 必须在 call() 之前设——放后面参数已经发出去了，等于没设。 */
    var _fmtExplicit = (a.format !== undefined && a.format !== null);
    if (op === "snap" && !_fmtExplicit && (a.path === undefined || !/\.png$/i.test(String(a.path)))) {
        a.format = "jpeg";   // 仅补默认输出格式；原编码复用需要调用方显式指定同格式
    }
    var budgetMs = computeRequestBudgetMs(op, a, a.timeoutMs);
    var snapDeadline = op === "snap" ? monoNow() + budgetMs : null;
    var r = call(op, a, budgetMs, snapDeadline);
    var text = fmt(op, r);
    if (op === "snap") {
        if (r.err) return { text: text, isError: true };
        if (!r.data || !r.data.path) return { text: "❌ snap 回传失败: 服务未返回截图文件", isError: true };
        var keepFlag = (a.keep === true || a.keep === 1 || a.keep === "1" || a.keep === "true" || a.path !== undefined);
        var enc = null;
        try { enc = pngToBase64(r.data.path, a.maxWidth, a.format, _fmtExplicit, snapDeadline); }
        catch (eEnc) { enc = { ok: false, stage: "回传", error: String(eEnc) }; }
        if (monoNow() >= snapDeadline) enc = { ok: false, stage: "回传", error: "截图请求预算用尽" };
        if (!enc || enc.ok !== true) {
            var _st = (enc && enc.stage) ? enc.stage : "回传";
            var _er = (enc && enc.error) ? enc.error : "未知错误";
            if (!keepFlag) { try { files.remove(r.data.path); } catch (eDel) { } }
            return {
                text: "❌ snap " + _st + "失败: " + _er + "\n（原图: " + r.data.path + (keepFlag ? " / 已按 path/keep 保留" : " / 未保留，已清理本次临时图") + "）",
                isError: true
            };
        }
        if (!keepFlag) { try { files.remove(r.data.path); } catch (eDel2) { } }
        var _svcDim = r.data.w + "x" + r.data.h;
        var _encSrc = (String(enc.src).indexOf("?") === 0) ? _svcDim : enc.src;
        var _encDim = (String(enc.dim).indexOf("?") === 0) ? _svcDim : enc.dim;
        return {
            image: enc.b64,
            mime: enc.mime,
            text: "✅ snap " + r.data.w + "x" + r.data.h + " " + r.data.format + "（" + Math.round((r.data.bytes || 0) / 1024) + "KB, 原图 " + _encSrc + " → 回图 " + _encDim + "）"
                + (keepFlag ? "\n原图已保留: " + r.data.path : "\n原图未落盘（要留原图传 keep:true 或 path）")
        };
    }    // 文本返回兜底：超限自动落盘、只回前 60 行摘要（snap 的 image 返回已在上面提前 return，不走这里）
    if (text.length > _VH_LIMIT) {
        var _vf = _VH_DIR + (name || "dev_vh") + "_" + Date.now() + "_" + Math.floor(Math.random()*100000) + ".txt";
        try {
            try { new java.io.File(_VH_DIR).mkdirs(); } catch (eMk) { }   // 目录没建就先建，否则落盘 FileNotFound
            files.write(_vf, text);
            var _vl = text.split("\n");
            var _vhead = _vl.slice(0, 60).join("\n");
            if (_vhead.length > _VH_LIMIT) { _vhead = _vhead.substring(0, _VH_LIMIT); var _vnl = _vhead.lastIndexOf("\n"); if (_vnl > 0) _vhead = _vhead.substring(0, _vnl); }
            text = _vhead +
                "\n\n（完整输出共 " + _vl.length + " 行 / " + text.length + " 字符，超过单次返回上限 " + _VH_LIMIT +
                "，已自动写入 " + _vf + "；用 dev_read 分段读它即可拿全）";
        } catch (e) {
            text = text.substring(0, _VH_LIMIT - 200) + "\n…(已截断; 原 " + text.length + " 字符, 落盘失败: " + e + ")";
        }
    }
    return { text: text, isError: /^❌/.test(text) };
}

/* ============ 导出 ============ */
module.exports = { ask: ask, ensure: ensure, DEFS: DEFS, isTool: isTool, handle: handle };   // call/fmt 仅内部用，不导出
