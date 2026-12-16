'use strict';
/*
 * Batch 2 (T05-T08) regression tests for ViewHost-DP fix.
 * Node built-ins only. service.js contains E4X, so it is sliced by markers (never by line numbers)
 * and executed as isolated logic in a vm context - same approach as batch1.test.cjs.
 * All assertions encode the POST-FIX expectations from ViewHost-DP修复任务单.md / 验收对照.csv.
 */
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');

const VH_DIR = path.resolve(__dirname, '../viewhost');
const SVC_FILE = path.join(VH_DIR, 'service.js');
const API_FILE = path.join(VH_DIR, 'api.js');
const svcRaw = fs.readFileSync(SVC_FILE, 'utf8');
const apiRaw = fs.readFileSync(API_FILE, 'utf8');
const svcMtime = fs.statSync(SVC_FILE).mtime.toISOString();
const apiMtime = fs.statSync(API_FILE).mtime.toISOString();

function extractServiceForNode(src) {
    const m = /\(function \(\) \{\r?\n\s*var _t0 = Date\.now\(\)/.exec(src);
    assert.ok(m, 'lease startup block marker missing (expected "(function () { var _t0 = Date.now()")');
    const lStart = m.index;
    const leaseMarker = 'var lastLease = Date.now();';
    const leaseEnd = src.indexOf(leaseMarker, lStart + 10);
    const winStart = src.indexOf('var win = floaty.rawWindow(');
    const winEnd = src.indexOf('var folded = false;');
    const bootStart = src.indexOf('/* ================= 16. 启动 ================= */');
    assert.ok(leaseEnd > lStart, 'lease end marker missing');
    assert.ok(winStart > 0 && winEnd > winStart, 'rawWindow block markers missing');
    assert.ok(bootStart > 0, 'boot block marker missing');
    const winStub =
        '\nvar win = (function () {\n' +
        '  var ha = new android.view.ViewGroup("HostArea"); ha.w = 1080; ha.h = 100;\n' +
        '  var root = new android.view.View("Root"); root.w = 1080; root.h = 200;\n' +
        '  var panel = { setVisibility: function (v) { this.vis = v; }, getVisibility: function () { return 0; } };\n' +
        '  var bar = { getHeight: function () { return 0; }, setOnTouchListener: function () {} };\n' +
        '  var bTitle = { setText: function () {}, getWidth: function () { return 0; } };\n' +
        '  var bResize = { setVisibility: function () {} };\n' +
        '  var noop = { setOnClickListener: function () {} };\n' +
        '  var w = {\n' +
        '    hostArea: ha, root: root, panel: panel, bar: bar, bTitle: bTitle, bResize: bResize,\n' +
        '    bZoomIn: noop, bZoomOut: noop, bRestore: noop, bExit: noop,\n' +
        '    _x: 0, _y: 0, closed: false,\n' +
        '    getX: function () { return this._x; }, getY: function () { return this._y; },\n' +
        '    setPosition: function (x, y) { this._x = x; this._y = y; },\n' +
        '    setSize: function () {}, requestFocus: function () {}, disableFocus: function () {},\n' +
        '    close: function () { this.closed = true; }\n' +
        '  };\n' +
        '  return w;\n' +
        '})();\n';
    return (
        src.slice(0, lStart) +
        '\nvar lastLease = Date.now();\n' +
        src.slice(leaseEnd + leaseMarker.length, winStart) +
        winStub +
        src.slice(winEnd, bootStart) +
        '\nvar _lastWinFp = "", _lastWinN = -1;\n'
    );
}

const svcScript = new vm.Script(extractServiceForNode(svcRaw), { filename: 'service-extracted.js' });
const apiScript = new vm.Script(apiRaw, { filename: 'api.js' });

/* ------------------------------ Android/engine mocks ------------------------------ */

const observer = {
    addOnGlobalFocusChangeListener: function () {},
    removeOnGlobalFocusChangeListener: function () {}
};

class View {
    constructor(name) {
        this.name = name || 'View';
        this.parent = null;
        this.tags = new Map();
        this.w = 100;
        this.h = 50;
        this.vis = 0;
        this.attached = true;
        this.lp = { width: 100, height: 50 };
        this.scaleX = 1;
        this.scaleY = 1;
        this.pivotX = 0;
        this.pivotY = 0;
        this.alpha = 1;
        this.clickable = false;
        this.enabled = true;
        this.focused = false;
        this.scrollX = 0;
        this.scrollY = 0;
        this.left = 0;
        this.top = 0;
        this.touchListener = null;
        this.background = null;
        this.context = null;
    }
    getParent() { return this.parent; }
    getTag(k) { return this.tags.has(k) ? this.tags.get(k) : null; }
    setTag(k, v) { if (v === null || v === undefined) this.tags.delete(k); else this.tags.set(k, v); }
    getWidth() { return this.w; }
    getHeight() { return this.h; }
    getVisibility() { return this.vis; }
    setVisibility(v) { this.vis = v; }
    isAttachedToWindow() { return this.attached; }
    getScrollX() { return this.scrollX; }
    getScrollY() { return this.scrollY; }
    getLeft() { return this.left; }
    getTop() { return this.top; }
    isClickable() { return this.clickable; }
    setClickable(v) { this.clickable = !!v; }
    isEnabled() { return this.enabled; }
    isFocused() { return this.focused; }
    getId() { return -1; }
    getText() { return ''; }
    getHint() { return ''; }
    getLayoutParams() { return this.lp; }
    setLayoutParams(lp) { this.lp = lp; }
    getScaleX() { return this.scaleX; }
    setScaleX(v) { this.scaleX = v; }
    getScaleY() { return this.scaleY; }
    setScaleY(v) { this.scaleY = v; }
    getPivotX() { return this.pivotX; }
    setPivotX(v) { this.pivotX = v; }
    getPivotY() { return this.pivotY; }
    setPivotY(v) { this.pivotY = v; }
    getAlpha() { return this.alpha; }
    setAlpha(v) { this.alpha = v; }
    getBackground() { return this.background; }
    setBackground(b) { this.background = b; }
    setBackgroundColor(c) { this.bgColor = c; }
    setClipChildren() {}
    setClipToPadding() {}
    setOnTouchListener(l) { this.touchListener = l; }
    getOnTouchListener() { return this.touchListener; }
    getViewTreeObserver() { return observer; }
    getContext() { return this.context; }
    getGlobalVisibleRect(r) {
        if (r) { r.left = 0; r.top = 0; r.right = this.w; r.bottom = this.h; }
        return this.vis === 0 && this.w > 0 && this.h > 0;
    }
    getClass() {
        return {
            getName: () => this.name,
            getSimpleName: () => this.name.split('.').pop(),
            getDeclaredField: () => ({ setAccessible() {}, get: () => null })
        };
    }
    equals(o) { return this === o; }
    dispatchTouchEvent() { return false; }
    dispatchKeyEvent() { return false; }
    requestFocus() { this.focused = true; }
    setGravity() {}
    setText() {}
    setTextSize() {}
    setTextColor() {}
    setSelection() {}
    animate() { return { alpha() { return this; }, scaleX() { return this; }, scaleY() { return this; }, setDuration() { return this; }, start() {} }; }
    addView() {}
    removeView() { return false; }
    removeAllViews() {}
    getChildCount() { return 0; }
    getChildAt() { return null; }
}
View.OnAttachStateChangeListener = class { constructor(o) { Object.assign(this, o); } };

class Group extends View {
    constructor(name, children) {
        super(name || 'FrameLayout');
        this.children = [];
        this.addViewFails = null;
        this.removeViewFails = null;
        if (children) for (const ch of children) this.addView(ch);
    }
    getChildCount() { return this.children.length; }
    getChildAt(i) { return this.children[i] || null; }
    addView(v, arg) {
        if (this.addViewFails && this.addViewFails(v, arg)) throw new Error('inject addView failure');
        if (v.parent) throw new Error('already has parent');
        let idx = null;
        if (typeof arg === 'number') idx = arg;
        else if (arg && typeof arg === 'object' && v.setLayoutParams) v.setLayoutParams(arg);
        v.parent = this;
        if (idx === null || idx >= this.children.length) this.children.push(v);
        else this.children.splice(idx, 0, v);
        return true;
    }
    removeView(v) {
        if (this.removeViewFails && this.removeViewFails(v)) throw new Error('inject removeView failure');
        const i = this.children.indexOf(v);
        if (i < 0) return false;
        this.children.splice(i, 1);
        v.parent = null;
        return true;
    }
    removeAllViews() { for (const c of this.children) c.parent = null; this.children = []; }
    indexOfChild(v) { return this.children.indexOf(v); }
}

class TextView extends View {
    constructor(ctx) { super('android.widget.TextView'); this.context = ctx || null; }
}
class EditText extends View {
    constructor(hint, text) { super('android.widget.EditText'); this._hint = hint || ''; this._text = text || ''; }
}

class MotionEvent {
    constructor(downTime, eventTime, action, x, y, meta) {
        this.downTime = downTime;
        this.eventTime = eventTime;
        this.action = action;
        this.x = x;
        this.y = y;
        this.meta = meta;
        this.recycled = false;
    }
    recycle() { this.recycled = true; }
}
MotionEvent.ACTION_DOWN = 0;
MotionEvent.ACTION_UP = 1;
MotionEvent.ACTION_MOVE = 2;
MotionEvent.ACTION_CANCEL = 3;

function findBlockStart(src, re, label) {
    const m = re.exec(src);
    assert.ok(m, label);
    return m.index;
}

/* ------------------------------ environment factory ------------------------------ */

function createEnv(isApi, opts) {
    opts = opts || {};
    const shared = opts.shared || null;
    let clock = opts.clock !== undefined ? opts.clock : 100000;
    const props = shared ? shared.props : new Map();
    const setLog = shared ? shared.setLog : [];
    const stopped = shared ? shared.stopped : [];
    const launched = shared ? shared.launched : [];
    const engineList = shared ? shared.engines : [];
    const ui = opts.ui || { auto: true, jobs: [], front: [], delayMs: 0, pumpOnSleep: false };
    const motion = { events: [], recycled: [] };
    const logs = [];
    const idMap = new Map();
    let nextId = 1;
    const idOf = (o) => {
        if (o === null || o === undefined) return 0;
        if (typeof o !== 'object' && typeof o !== 'function') return 0;
        if (o.__objId) return o.__objId;
        if (!idMap.has(o)) idMap.set(o, nextId++);
        return idMap.get(o);
    };
    const RealDate = Date;
    function FakeDate() {
        if (arguments.length) return new RealDate(arguments[0], arguments[1] === undefined ? 1 : arguments[1], arguments[2] === undefined ? 1 : arguments[2]);
        return new RealDate(clock);
    }
    FakeDate.now = () => clock;
    FakeDate.parse = RealDate.parse;
    FakeDate.UTC = RealDate.UTC;
    FakeDate.prototype = RealDate.prototype;

    let pumpingUi = false;
    const pumpDue = () => {
        /* single UI thread: a job that calls sleep() must not re-enter the queue mid-job */
        if (pumpingUi) return;
        pumpingUi = true;
        try {
            for (;;) {
                let best = null;
                let bestArr = null;
                for (const arr of [ui.front, ui.jobs]) {
                    for (let i = 0; i < arr.length; i++) {
                        if (arr[i].due <= clock && (!best || arr[i].due < best.due)) { best = arr[i]; bestArr = arr; }
                    }
                }
                if (!best) break;
                bestArr.splice(bestArr.indexOf(best), 1);
                best.run();
            }
        } finally { pumpingUi = false; }
    };
    const pumpUi = () => {
        const all = ui.front.splice(0).concat(ui.jobs.splice(0));
        all.sort((a, b) => a.due - b.due);
        for (const j of all) j.run();
    };
    const sleep = (n) => {
        clock += Number(n) || 0;
        if (ui.pumpOnSleep) pumpDue();
    };
    const advance = (n) => { clock += Number(n) || 0; };
    const setClock = (v) => { clock = Number(v); };

    const uiHandler = {
        post(r) {
            if (ui.auto) { r.run(); return; }
            ui.jobs.push({ run: function () { r.run(); }, due: clock + (ui.delayMs || 0) });
        },
        postAtFrontOfQueue(r) {
            if (ui.auto) { r.run(); return; }
            ui.front.push({ run: function () { r.run(); }, due: clock + (ui.frontDelayMs || 0) });
        },
        postDelayed(r, ms) {
            if (ui.auto) { r.run(); return; }
            ui.jobs.push({ run: function () { r.run(); }, due: clock + (ms || 0) + (ui.delayMs || 0) });
        },
        removeCallbacks() {}
    };

    const propWatchers = [];
    const notifyProp = (k, v, t) => {
        for (const w of propWatchers) {
            if (w.k === k) { try { w.fn(String(v), t); } catch (e) {} }
        }
    };
    const sysProps = {
        stringPropertyNames: () => ({ toArray: () => Array.from(props.keys()) }),
        putIfAbsent: (k, v) => {
            if (props.has(k)) return props.get(k);
            props.set(k, String(v));
            notifyProp(k, String(v), clock);
            return null;
        },
        replace: (k, oldV, newV) => {
            if (props.has(k) && props.get(k) === oldV) {
                props.set(k, String(newV));
                notifyProp(k, String(newV), clock);
                return true;
            }
            return false;
        },
        remove: (k, oldV) => { if (props.has(k) && (oldV === undefined || props.get(k) === oldV)) { props.delete(k); return true; } return false; }
    };
    const System = {
        identityHashCode: idOf,
        getProperty: (k) => (props.has(k) ? props.get(k) : undefined),
        setProperty: (k, v) => { const s = String(v); props.set(k, s); setLog.push({ t: clock, k: String(k), v: s }); notifyProp(String(k), s, clock); },
        clearProperty: (k) => { props.delete(k); },
        nanoTime: () => clock * 1e6,
        getProperties: () => sysProps
    };

    class Runnable {
        constructor(o) { this._o = o; }
        run() { return this._o.run(); }
    }

    class FrameLayout extends Group {
        constructor(ctx) { super('FrameLayout'); this.context = ctx || null; }
    }
    FrameLayout.LayoutParams = class { constructor(w, h) { this.width = w; this.height = h; } };

    const java = {
        util: { HashMap: class extends Map { put(k, v) { this.set(k, v); } } },
        lang: { System, Runnable, Boolean: { TRUE: true } },
        io: {
            File: class {
                constructor(p) { this.p = p; }
                exists() { return false; }
                getCanonicalPath() { return this.p; }
                length() { return 0; }
            }
        }
    };

    const systemService = {
        getDefaultDisplay: () => ({ getSize: (pt) => { pt.x = 1080; pt.y = 2200; } }),
        updateViewLayout: () => {},
        removeViewImmediate: () => {},
        moveTaskToFront: () => {}
    };
    const contextObj = {
        getSystemService: () => systemService,
        getApplicationContext: () => ({ registerActivityLifecycleCallbacks() {}, unregisterActivityLifecycleCallbacks() {} }),
        getClassLoader: () => ({ loadClass: (n) => { throw new Error('no class ' + n); } }),
        getPackageName: () => 'com.example',
        getResources: () => ({ getResourceEntryName: () => '' }),
        startActivity: () => {}
    };

    const android = {
        R: { id: { content: 1001 } },
        content: { Context: { WINDOW_SERVICE: 'window', ACTIVITY_SERVICE: 'activity' }, Intent: class { addFlags() {} setData() {} } },
        os: {
            Process: { myPid: () => 1234 },
            SystemClock: { uptimeMillis: () => clock },
            Looper: { getMainLooper: () => 'MAIN', myLooper: () => 'SCRIPT' },
            Handler: class {
                constructor(looper) { this.looper = looper; }
                post(r) { uiHandler.post(r); }
                postAtFrontOfQueue(r) { uiHandler.postAtFrontOfQueue(r); }
                postDelayed(r, ms) { uiHandler.postDelayed(r, ms); }
                removeCallbacks() {}
            }
        },
        graphics: {
            Rect: class { constructor() { this.left = 0; this.top = 0; this.right = 0; this.bottom = 0; } },
            Point: class { constructor() { this.x = 1080; this.y = 2200; } },
            drawable: {
                ColorDrawable: class {
                    constructor(c) { this.c = c; }
                    getConstantState() { const c = this.c; return { newDrawable: () => new android.graphics.drawable.ColorDrawable(c) }; }
                }
            }
        },
        util: { TypedValue: { COMPLEX_UNIT_SP: 2 } },
        view: {
            View,
            ViewGroup: Group,
            ViewTreeObserver: { OnGlobalFocusChangeListener: class { constructor(o) { Object.assign(this, o); } } },
            KeyEvent: class { constructor(action, code) { this.action = action; this.code = code; this.recycled = false; } recycle() { this.recycled = true; } },
            MotionEvent: Object.assign(function () {}, {
                ACTION_DOWN: 0, ACTION_UP: 1, ACTION_MOVE: 2, ACTION_CANCEL: 3,
                obtain: (dt, et, action, x, y, meta) => { const e = new MotionEvent(dt, et, action, x, y, meta); motion.events.push(e); return e; }
            }),
            Gravity: { TOP: 48, LEFT: 3, CENTER: 17 },
            WindowManager: {
                LayoutParams: {
                    FLAG_NOT_TOUCHABLE: 16,
                    FLAG_NOT_FOCUSABLE: 8,
                    FLAG_DIM_BEHIND: 2
                }
            }
        },
        widget: { EditText, FrameLayout, TextView },
        app: { Application: { ActivityLifecycleCallbacks: class { constructor(o) { Object.assign(this, o); } } }, ActivityOptions: class {} }
    };
    const wrappedMotion = Object.assign(function () {}, android.view.MotionEvent, {
        obtain: (dt, et, action, x, y, meta) => { const e = new MotionEvent(dt, et, action, x, y, meta); motion.events.push(e); return e; }
    });
    // recycle() must report to motion.recycled
    const origRecycle = MotionEvent.prototype.recycle;
    MotionEvent.prototype.recycle = function () { if (!this.recycled) motion.recycled.push(this); return origRecycle.call(this); };
    android.view.MotionEvent = wrappedMotion;

    const files = {
        exists: () => true,
        cwd: () => '/views/viewhost',
        dirname: (x) => path.posix.dirname(x),
        remove: () => true,
        write: () => true
    };
    const device = { width: 1080, height: 2200 };
    const engines = opts.engines || {
        all: () => engineList,
        myEngine: () => ({ id: 10, getSource: () => (isApi ? '/mock/main.js' : '/views/viewhost/service.js') }),
        execScriptFile: (f, cfg) => {
            launched.push({ file: f, cfg });
            const e = { id: 55, getSource: () => f, forceStop: () => {} };
            return { getEngine: () => e };
        }
    };

    const sandbox = {
        Date: FakeDate,
        sleep,
        console: { log: (s) => logs.push(String(s)) },
        module: { uri: isApi ? '/views/viewhost/api.js' : '/views/viewhost/service.js', id: isApi ? '/views/viewhost/api.js' : '/views/viewhost/service.js' },
        files,
        device,
        android,
        context: contextObj,
        java,
        engines,
        props,
        logs,
        stopped,
        launched,
        setLog,
        exit: function () { sandbox.__exited = (sandbox.__exited || 0) + 1; },
        toast: function () {}
    };
    if (opts.require) sandbox.require = opts.require;
    vm.createContext(sandbox);
    (isApi ? apiScript : svcScript).runInContext(sandbox, { timeout: 5000 });
    return {
        c: sandbox,
        now: () => clock,
        advance,
        setClock,
        ui,
        motion,
        logs,
        props,
        stopped,
        launched,
        setLog,
        idOf,
        onPropSet: (k, fn) => { propWatchers.push({ k, fn }); },
        pumpUi
    };
}

/* ------------------------------ fixtures ------------------------------ */

function mkActivity(c, o) {
    o = o || {};
    const id = o.id || 1;
    const cv = o.cv || null;
    const scriptFile = o.scriptFile || '';
    const attrs = { alpha: o.alpha !== undefined ? o.alpha : 1, flags: 0, x: 0, y: 0, gravity: 0 };
    const win = {
        _attrs: attrs,
        setCount: 0,
        getAttributes: () => attrs,
        setAttributes: (lp) => { win.setCount++; attrs.alpha = lp.alpha; attrs.flags = lp.flags; },
        getDecorView: () => null,
        setBackgroundDrawable: () => {}
    };
    const cls = o.cls || 'ScriptExecuteActivity';
    const a = {
        __kind: 'activity',
        id,
        cv,
        attrs,
        win,
        _moveBack: 0,
        _finish: 0,
        getClass: () => ({
            getName: () => 'com.example.' + cls,
            getSimpleName: () => cls,
            getDeclaredField: (n) => ({ setAccessible() {}, get: () => (n === 'mScriptSource' ? scriptFile : null) })
        }),
        getWindow: () => win,
        moveTaskToBack: () => { a._moveBack++; return true; },
        getTaskId: () => id,
        findViewById: (rid) => (rid === 1001 ? cv : null),
        isDestroyed: () => false,
        isFinishing: () => false,
        dispatchKeyEvent: () => false,
        finish: () => { a._finish++; },
        toString: () => 'Activity#' + id
    };
    return a;
}

function mkActItem(c, file, id, extra) {
    extra = extra || {};
    const cv = extra.cv || new Group('Content');
    cv.w = cv.w || 1080;
    cv.h = cv.h || 1800;
    let v = extra.v || new Group('Page', [new View('Child')]);
    v.w = v.w || 320;
    v.h = v.h || 480;
    if (!v.parent && !extra.noAttach) cv.addView(v);
    const a = extra.a || mkActivity(c, { id: id || 1, cv, scriptFile: file });
    const it = {
        kind: 'act',
        a,
        cv,
        v,
        ph: null,
        name: extra.name || 'ScriptExecuteActivity',
        file,
        akey: c.java.lang.System.identityHashCode(a),
        targetId: extra.targetId || ('act-' + (id || 1)),
        seq: id || 1,
        gen: 1,
        engineId: extra.engineId !== undefined ? extra.engineId : null,
        hosted: false,
        hosting: false,
        restoring: false,
        dead: false,
        wrapOwned: false,
        hiddenBySelf: false
    };
    for (const k in extra) {
        if (k === 'cv' || k === 'v' || k === 'a') continue;
        it[k] = extra[k];
    }
    if (extra.a) it.akey = c.java.lang.System.identityHashCode(a);
    return it;
}

function setupAct(c, opts) {
    opts = opts || {};
    const cv = opts.cv || new Group('Content');
    cv.w = opts.cvw || 1080;
    cv.h = opts.cvh || 1800;
    const v = opts.v || new Group('Page', [new View('Child')]);
    v.w = opts.vw || 320;
    v.h = opts.vh || 480;
    if (!v.parent) cv.addView(v);
    const a = opts.a || mkActivity(c, { id: opts.id || 1, cv, scriptFile: opts.file || '/A.js', cls: opts.cls || 'ScriptExecuteActivity' });
    const it = mkActItem(c, opts.file || '/A.js', opts.id || 1, { a, cv, v, targetId: opts.targetId || ('act-' + (opts.id || 1)), name: opts.name || 'ScriptExecuteActivity' });
    c.reg.push(it);
    if (opts.host === false) return { it, a, cv, v };
    const res = c.exec({ op: 'host', file: it.file, targetId: it.targetId });
    return { it, a, cv, v, res };
}

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

/* ================================================================================
 * T05 - unified request deadline, no execution after timeout
 * ============================================================================== */

test('T05 C15: MCP/call/直接 ask 共用期限语义；launch 默认预算覆盖两轮等待+收尾；显式短期限不被延长', () => {
    // A) MCP handle -> call -> ask default launch budget
    const mcpEnv = createEnv(true);
    const asked = [];
    mcpEnv.c.ensure = () => true;
    mcpEnv.c.ask = (op, fields, ms) => { asked.push({ op, fields, ms }); return { ok: 1, data: {} }; };
    const hres = mcpEnv.c.handle('dev_vh', { op: 'launch', file: '/A.js' });
    assert.ok(hres && typeof hres.text === 'string', 'dev_vh handle should return text');
    assert.equal(asked.length, 1, 'MCP launch must reach ask once');
    const mcpBudget = asked[0].ms;
    assert.ok(mcpBudget >= 62000, 'MCP launch default budget must cover 2x30s waits + finish (old 52s/current 38s is too short), got ' + mcpBudget);
    assert.ok(mcpBudget <= 180000, 'MCP launch budget must respect unified max, got ' + mcpBudget);

    // B) direct ask('launch') default budget must use the same unified semantics
    const directEnv = createEnv(true);
    const t0 = directEnv.now();
    const rDirect = directEnv.c.ask('launch', { file: '/A.js' });
    const elapsed = directEnv.now() - t0;
    assert.ok(rDirect && rDirect.__err, 'direct ask without server should time out');
    const reqLog = directEnv.setLog.filter(e => e.k.indexOf('viewhost.req.') === 0).pop();
    assert.ok(reqLog, 'direct ask must publish a request');
    const reqObj = JSON.parse(reqLog.v);
    assert.ok(reqObj.budgetMs >= 62000, 'direct ask launch default budget must cover default wait + retry + finish, got ' + reqObj.budgetMs);
    assert.equal(reqObj.budgetMs, mcpBudget, 'MCP and direct ask must share the same default launch budget');
    assert.ok(reqObj.deadline - reqObj.ts === reqObj.budgetMs, 'deadline must equal ts + budget');
    assert.ok(elapsed >= reqObj.budgetMs - 300 && elapsed <= reqObj.budgetMs + 300, 'ask must stop at its deadline, elapsed=' + elapsed + ' budget=' + reqObj.budgetMs);

    // C) MCP non-launch default ask budget
    asked.length = 0;
    mcpEnv.c.handle('dev_vh', { op: 'state' });
    assert.equal(asked.length, 1);
    assert.ok(asked[0].ms >= 30000, 'default non-launch ask budget should be unified >= 30s, got ' + asked[0].ms);

    // D) explicit short timeout must not be extended (MCP + direct)
    asked.length = 0;
    mcpEnv.c.handle('dev_vh', { op: 'launch', file: '/A.js', timeoutMs: 5000 });
    assert.equal(asked[0].ms, 5000, 'MCP explicit timeoutMs must be honored, got ' + asked[0].ms);
    const shortEnv = createEnv(true);
    const ts0 = shortEnv.now();
    const rShort = shortEnv.c.ask('launch', { file: '/A.js', wait: 30 }, 5000);
    const shortElapsed = shortEnv.now() - ts0;
    assert.ok(rShort && rShort.__err);
    const shortReqLog = shortEnv.setLog.filter(e => e.k.indexOf('viewhost.req.') === 0).pop();
    const shortReq = JSON.parse(shortReqLog.v);
    assert.equal(shortReq.budgetMs, 5000, 'explicit 5s budget must not be raised to the 30s launch wait, got ' + shortReq.budgetMs);
    assert.equal(shortReq.deadline - shortReq.ts, 5000, 'explicit deadline must stay at 5s');
    assert.ok(shortElapsed >= 4900 && shortElapsed <= 5400, 'direct ask must respect explicit 5s deadline, elapsed=' + shortElapsed);
    assert.ok(shortEnv.props.has('viewhost.cancel.' + shortReq.reqId), 'client timeout must publish a cancel marker for the request id');
});

test('T05 C15: 默认预算覆盖默认等待+可执行重试+收尾（两轮 30s 重试仍在 MCP 预算内）', () => {
    // service side: default wait 30s, owned engine exits on its own -> one executable retry -> second full 30s wait
    const env = createEnv(false);
    const c = env.c;
    const enginesList = [];
    let seq = 0;
    c.engines.all = () => enginesList.slice();
    c.engines.execScriptFile = (f) => {
        c.launched.push(f);
        const id = 55 + (++seq);
        const eng = {
            id,
            getSource: () => f,
            forceStop: () => {
                const i = enginesList.findIndex(x => x.id === id);
                if (i >= 0) enginesList.splice(i, 1);
                c.stopped.push(id);
            }
        };
        enginesList.push(eng);
        return { getEngine: () => eng };
    };
    const t0 = env.now();
    const r = c.exec({ op: 'launch', file: '/A.js' });
    const elapsed = env.now() - t0;
    assert.ok(r.err, 'launch with no UI should fail');
    assert.equal(c.launched.length, 2, 'default launch should retry once after its own instance exits');
    assert.ok(elapsed >= 59000 && elapsed <= 64000, 'two full 30s waits + stop confirmation, elapsed=' + elapsed);
    // MCP default launch budget must cover the measured worst-case flow plus finish margin
    const mEnv = createEnv(true);
    let mcpBudget = 0;
    mEnv.c.ensure = () => true;
    mEnv.c.ask = (op, fields, ms) => { mcpBudget = ms; return { ok: 1, data: {} }; };
    mEnv.c.handle('dev_vh', { op: 'launch', file: '/A.js' });
    assert.ok(mcpBudget > elapsed + 1000, 'default launch budget (' + mcpBudget + 'ms) must cover measured 2-round retry flow (' + elapsed + 'ms) + finish margin');
});

test('T05: 排队 launch 的显式短预算不被延长（poll 端到端在预算内失败回包）', () => {
    const env = createEnv(false);
    const c = env.c;
    c.engines.execScriptFile = (f) => { c.launched.push(f); return null; };
    const t0 = env.now();
    c.props.set('viewhost.req.1', JSON.stringify({ seq: 1, op: 'launch', file: '/A.js', wait: 30, ts: t0, reqId: 'r-launch-short', budgetMs: 3000, deadlineMono: t0 + 3000, deadline: t0 + 3000, sentMono: t0 }));
    c.props.set('viewhost.wake', 'w-launch-short');
    c.poll();
    const elapsed = env.now() - t0;
    assert.ok(elapsed <= 4200, 'launch must honor explicit 3s request deadline (not wait 30s/60s), elapsed=' + elapsed);
    assert.ok(elapsed >= 2800, 'launch should work until its deadline, elapsed=' + elapsed);
    const resRaw = c.props.get('viewhost.res.1');
    assert.ok(resRaw, 'launch request must receive a reply');
    const res = JSON.parse(resRaw);
    assert.ok(res.ok === false || res.expired || res.cancelled || (res.data && res.data.hosted === false), 'launch past deadline must not claim hosted success: ' + resRaw);
    assert.equal(c.launched.length, 1, 'must not retry after the caller deadline');
    assert.equal(c.silentUntil, 0, 'silent window must be cleared after deadline failure');
});

test('T05/T06: launch wait 默认 30s、上限 120s、非法 wait 拒绝且零启动；正的小数 wait 生效', () => {
    // invalid wait values rejected with zero side effects
    for (const badWait of [0, -1, -30, 'abc', NaN, true, -Infinity, {}]) {
        const env = createEnv(false);
        const c = env.c;
        c.engines.execScriptFile = (f) => { c.launched.push(f); return null; };
        const t0 = env.now();
        const r = c.exec({ op: 'launch', file: '/A.js', wait: badWait });
        const elapsed = env.now() - t0;
        const label = 'wait=' + String(badWait);
        assert.ok(r.err, label + ': invalid wait must be rejected, got ' + JSON.stringify(r));
        assert.equal(c.launched.length, 0, label + ': invalid wait must not launch the script');
        assert.ok(elapsed <= 100, label + ': invalid wait must fail fast, elapsed=' + elapsed);
    }
    // default wait = 30s (no fresh item ever appears; no owned engine -> no retry)
    {
        const env = createEnv(false);
        const c = env.c;
        c.engines.execScriptFile = (f) => { c.launched.push(f); return null; };
        const t0 = env.now();
        const r = c.exec({ op: 'launch', file: '/A.js' });
        const elapsed = env.now() - t0;
        assert.ok(r.err, 'launch with no UI should fail');
        assert.equal(c.launched.length, 1);
        assert.ok(elapsed >= 29500 && elapsed <= 32000, 'default launch wait should be 30s, elapsed=' + elapsed);
    }
    // positive fractional wait accepted
    {
        const env = createEnv(false);
        const c = env.c;
        c.engines.execScriptFile = (f) => { c.launched.push(f); return null; };
        const t0 = env.now();
        const r = c.exec({ op: 'launch', file: '/A.js', wait: 0.2 });
        const elapsed = env.now() - t0;
        assert.ok(r.err);
        assert.equal(c.launched.length, 1);
        assert.ok(elapsed >= 150 && elapsed <= 500, 'wait:0.2 should wait ~200ms, elapsed=' + elapsed);
    }
    // wait above 120s: either rejected or clamped to 120s, never 300s
    {
        const env = createEnv(false);
        const c = env.c;
        const eng = { id: 55, getSource: () => '/A.js', forceStop: () => { c.stopped.push(55); } };
        c.engines.all = () => [eng];
        c.engines.execScriptFile = (f) => { c.launched.push(f); return { getEngine: () => eng }; };
        const t0 = env.now();
        const r = c.exec({ op: 'launch', file: '/A.js', wait: 300 });
        const elapsed = env.now() - t0;
        assert.ok(r.err, 'launch that never binds should fail');
        if (c.launched.length === 0) {
            assert.ok(elapsed <= 200, 'wait>120 rejected -> must fail fast, elapsed=' + elapsed);
        } else {
            assert.ok(elapsed >= 100000, 'clamped wait should actually wait up to 120s, elapsed=' + elapsed);
            assert.ok(elapsed <= 123000, 'wait must be capped at 120s (not 300s), elapsed=' + elapsed);
        }
    }
});

test('T05/T14 C18: 冷启无回包受可配置总预算约束、失败有说明、不误停异项目实例', () => {
    const cfg = { VH_ENSURE_BUDGET_MS: 6000, VH_DEFAULT_ASK_MS: 4000 };
    const env = createEnv(true, { require: (p) => { if (/core\/config\.js$/.test(p)) return cfg; throw new Error('no module ' + p); } });
    const c = env.c;
    const foreign = { id: 99, getSource: () => '/unrelated/service.js', forceStop: () => c.stopped.push(99) };
    c.engines.all = () => [foreign];
    c.engines.execScriptFile = (f) => { c.launched.push(f); return {}; };
    const t0 = env.now();
    const ok = c.ensure();
    const elapsed = env.now() - t0;
    assert.equal(ok, false, 'cold start with no reply must fail');
    assert.ok(elapsed <= 9000, 'ensure must respect configured VH_ENSURE_BUDGET_MS=6000, elapsed=' + elapsed);
    assert.ok(elapsed >= 5000, 'ensure should actually probe until its budget, elapsed=' + elapsed);
    assert.equal(c.launched.length, 1, 'ensure launches once');
    assert.deepEqual(Array.from(c.stopped), [], 'must never stop unrelated service.js');
    // failure surfaced explicitly to MCP caller
    c.engines.execScriptFile = () => { c.launched.push('again'); return {}; };
    const out = c.handle('dev_vh', { op: 'state' });
    assert.ok(out && /❌/.test(out.text), 'MCP failure must be explicit: ' + (out && out.text));
    assert.ok(out.text.length > 8, 'failure should carry a reason: ' + out.text);
    // default budget is bounded too (old cold-start failure was ~69.87s)
    const dEnv = createEnv(true);
    dEnv.c.engines.all = () => [];
    dEnv.c.engines.execScriptFile = () => {};
    const td = dEnv.now();
    assert.equal(dEnv.c.ensure(), false);
    const dElapsed = dEnv.now() - td;
    assert.ok(dElapsed <= 45000, 'default ensure budget should be bounded (not old ~69.87s), elapsed=' + dElapsed);
    assert.ok(dElapsed >= 10000, 'default ensure should still probe, elapsed=' + dElapsed);
});

test('T05 C29/C25: 队列前堵 17s 后 2s 预算的 tap 零派发并回过期；UI 超时后放开队列不补执行', () => {
    // A) poll queue: slow 17s, then a 2s-budget tap
    {
        const env = createEnv(false);
        const c = env.c;
        const tapCalls = [];
        c.CMD.slow = function (o, r) { env.advance(17000); r.data = { slept: 17000 }; };
        c.CMD.tap = function (o, r) { tapCalls.push(env.now()); r.data = { hit: 'x' }; };
        const t0 = env.now();
        c.props.set('viewhost.req.1', JSON.stringify({ seq: 1, op: 'slow', ts: t0, reqId: 'r-slow', budgetMs: 20000, deadlineMono: t0 + 20000, deadline: t0 + 20000, sentMono: t0 }));
        c.props.set('viewhost.req.2', JSON.stringify({ seq: 2, op: 'tap', ts: t0, reqId: 'r-tap', budgetMs: 2000, deadlineMono: t0 + 2000, deadline: t0 + 2000, sentMono: t0, x: 5, y: 5 }));
        c.props.set('viewhost.wake', 'w-q1');
        c.poll();
        assert.equal(tapCalls.length, 0, 'expired queued tap must not dispatch (queued behind 17s blocker)');
        const res2Raw = c.props.get('viewhost.res.2');
        assert.ok(res2Raw, 'expired tap must receive a reply (expired/cancelled)');
        const res2 = JSON.parse(res2Raw);
        assert.ok(res2.ok === false || res2.expired || res2.cancelled || (res2.data && (res2.data.expired || res2.data.cancelled || res2.data.ok === false)), 'expired tap reply must not be success: ' + res2Raw);
        const res1Raw = c.props.get('viewhost.res.1');
        assert.ok(res1Raw, 'slow request should complete and reply');
        assert.equal(JSON.parse(res1Raw).ok, true, 'slow request within its budget should succeed');
    }
    // B) frozen UI queue: onUiSync times out; releasing queue later must not execute the side effect
    {
        const env = createEnv(false);
        const h = setupAct(env.c, {});
        assert.ok(h.it.hosted, 'fixture should be hosted');
        let dispatched = 0;
        h.v.dispatchTouchEvent = () => { dispatched++; return true; };
        env.ui.auto = false;
        const r = env.c.exec({ op: 'tap', x: 10, y: 15 });
        assert.ok(r.err, 'UI timeout must be surfaced as an error, got ' + JSON.stringify(r));
        assert.equal(dispatched, 0, 'nothing dispatched before UI timeout');
        assert.ok(env.ui.jobs.length + env.ui.front.length >= 1, 'UI task was queued');
        env.pumpUi();
        assert.equal(dispatched, 0, 'queued tap must not execute after timeout when UI queue is released');
    }
});

test('T05/T08: 同 reqId 重复请求只执行一次且每个调用方都收到回包', () => {
    const env = createEnv(false);
    const c = env.c;
    let count = 0;
    c.CMD.count = function (o, r) { count++; r.data = { n: count }; };
    const t0 = env.now();
    const req = (seq, reqId) => ({ seq, op: 'count', ts: t0, reqId, budgetMs: 5000, deadlineMono: t0 + 5000, deadline: t0 + 5000, sentMono: t0 });
    c.props.set('viewhost.req.10', JSON.stringify(req(10, 'dup-1')));
    c.props.set('viewhost.req.11', JSON.stringify(req(11, 'dup-1')));
    c.props.set('viewhost.wake', 'w-dup-1');
    c.poll();
    assert.equal(count, 1, 'same reqId in one batch must execute once');
    assert.ok(c.props.get('viewhost.res.10'), 'first request must reply');
    assert.ok(c.props.get('viewhost.res.11'), 'duplicate request must also reply (cached result or explicit duplicate)');
    c.props.set('viewhost.req.12', JSON.stringify(req(12, 'dup-1')));
    c.props.set('viewhost.wake', 'w-dup-2');
    c.poll();
    assert.equal(count, 1, 'same reqId retried in a later wake must not execute again');
    assert.ok(c.props.get('viewhost.res.12'), 'retried duplicate must also reply');
});

test('T05 X04: 长按派发抛错返回失败而非命中成功；DOWN 后异常补发 CANCEL 并回收事件', () => {
    // A) DOWN throws
    {
        const env = createEnv(false);
        const h = setupAct(env.c, {});
        env.motion.events.length = 0;
        env.motion.recycled.length = 0;
        h.v.dispatchTouchEvent = (e) => { if (e.action === 0) throw new Error('mock down failure'); return true; };
        const r = env.c.exec({ op: 'tap', x: 10, y: 15, holdMs: 100 });
        assert.ok(r.err, 'DOWN throw must return error, got ' + JSON.stringify(r));
        assert.ok(!r.data || r.data.dispatched !== true, 'must not report dispatched success');
        const acts = env.motion.events.map(e => e.action);
        assert.deepEqual(acts, [0], 'only DOWN should have been attempted before throwing');
        assert.ok(env.motion.events.every(e => e.recycled), 'all obtained events must be recycled');
    }
    // B) UP throws after DOWN: safe CANCEL, recycle, no fake success, no extra click
    {
        const env = createEnv(false);
        const h = setupAct(env.c, {});
        env.motion.events.length = 0;
        env.motion.recycled.length = 0;
        h.v.dispatchTouchEvent = (e) => { if (e.action === 1) throw new Error('mock up failure'); return true; };
        const r = env.c.exec({ op: 'tap', x: 10, y: 15, holdMs: 100 });
        assert.ok(r.err, 'UP throw must return error, got ' + JSON.stringify(r));
        assert.ok(!r.data || r.data.dispatched !== true, 'must not report dispatched success');
        const acts = env.motion.events.map(e => e.action);
        assert.deepEqual(acts, [0, 1, 3], 'expected DOWN, failed UP, ACTION_CANCEL; got ' + JSON.stringify(acts));
        assert.ok(env.motion.events.every(e => e.recycled), 'all events must be recycled');
        assert.equal(env.motion.events.filter(e => e.action === 0).length, 1, 'must not send a second tap DOWN');
    }
});

/* ================================================================================
 * T06 - host success only when actually mounted
 * ============================================================================== */

test('T06 C01/C07: A 已托管时 B 预检拒绝不误报托管、A 不受影响，blockedFor 绑定且换树重新预检', () => {
    const env = createEnv(false);
    const c = env.c;
    // real host of A
    const cvA = new Group('Content');
    const vA = new Group('PageA', [new View('A')]);
    cvA.w = 1080; cvA.h = 1800; vA.w = 320; vA.h = 480; cvA.addView(vA);
    const aA = mkActivity(c, { id: 1, cv: cvA, scriptFile: '/A.js' });
    const itA = mkActItem(c, '/A.js', 1, { a: aA, cv: cvA, v: vA, targetId: 'act-1' });
    c.reg.push(itA);
    const hA = c.exec({ op: 'host', file: '/A.js' });
    assert.equal(hA.err, null, 'host A failed: ' + JSON.stringify(hA));
    assert.equal(itA.hosted, true);
    const wrapA = itA.wrap;
    assert.ok(wrapA && wrapA.parent === c.win.hostArea, 'A mounted into hostArea');
    const aASnapshot = { moveBack: aA._moveBack, setCount: aA.win.setCount };

    // B: Compose tree in its own original parent
    const cvB = new Group('ContentB');
    const vB = new Group('ComposeView');
    cvB.w = 1080; cvB.h = 1800; vB.w = 320; vB.h = 480; cvB.addView(vB);
    const aB = mkActivity(c, { id: 2, cv: cvB, scriptFile: '/B.js' });
    const itB = mkActItem(c, '/B.js', 2, { a: aB, cv: cvB, v: vB, targetId: 'act-2' });
    itB.engineId = 55;
    c.sync = () => { if (c.reg.indexOf(itB) < 0) c.reg.push(itB); };

    const rLaunch = c.exec({ op: 'launch', file: '/B.js', wait: 2 });
    assert.equal(itB.hosted, false, 'B precheck-rejected must stay unhosted');
    assert.ok(rLaunch.err || (rLaunch.data && rLaunch.data.hosted === false), 'launch must report unhosted for B: ' + JSON.stringify(rLaunch));
    assert.ok(!(rLaunch.data && rLaunch.data.hosted === true), 'launch must never report hosted for a rejected B');
    assert.ok(itB.blocked, 'B should carry blocked advice');
    assert.equal(itB.blockedFor, c.java.lang.System.identityHashCode(vB), 'blockedFor binds to the current view tree');
    assert.equal(vB.parent, cvB, 'B view stays in original parent');
    assert.equal(aB._moveBack, 0, 'B must not be hidden/moved back after precheck reject');
    assert.equal(aB.win._attrs.alpha, 1, 'B alpha untouched');
    assert.equal(c.silentUntil, 0, 'launch must clear silent window on rejection');
    // A unaffected by B's rejection/reflow
    assert.equal(itA.hosted, true);
    assert.equal(vA.parent, wrapA);
    assert.equal(wrapA.parent, c.win.hostArea);
    assert.equal(c.win.hostArea.getChildCount(), 1, 'A wrap remains the only hostArea child');
    assert.equal(itA.blocked || null, null);
    assert.equal(aA._moveBack, aASnapshot.moveBack, 'A activity not re-hidden by B rejection');
    assert.equal(aA.win.setCount, aASnapshot.setCount, 'A window attrs not touched by B rejection');

    // C07: same tree retry still rejected with same binding; precheck counter
    let pcCalls = 0;
    const origPrecheck = c.precheck;
    c.precheck = function (v) { pcCalls++; return origPrecheck(v); };
    const rSame = c.exec({ op: 'host', file: '/B.js' });
    assert.ok(rSame.err, 'same-tree retry must still be rejected');
    assert.equal(itB.hosted, false);
    assert.equal(itB.blockedFor, c.java.lang.System.identityHashCode(vB), 'same-tree retry keeps blockedFor binding');
    // swap to a new Compose tree -> old rejection must expire and a fresh precheck must run
    const vB2 = new Group('ComposeView');
    vB2.w = 320; vB2.h = 480;
    cvB.removeView(vB);
    cvB.addView(vB2);
    itB.v = vB2;
    const pcBeforeSwap = pcCalls;
    const rSwap = c.exec({ op: 'host', file: '/B.js' });
    assert.ok(rSwap.err, 'new Compose tree must be rejected');
    assert.equal(itB.hosted, false);
    assert.ok(pcCalls > pcBeforeSwap, 'changed tree must trigger a fresh precheck');
    assert.equal(itB.blockedFor, c.java.lang.System.identityHashCode(vB2), 'blockedFor must rebind to the new tree');
    assert.equal(vB2.parent, cvB);
    // swap to plain tree -> precheck passes, host succeeds, A untouched
    const vB3 = new Group('FrameLayout', [new View('Button')]);
    vB3.w = 320; vB3.h = 480;
    cvB.removeView(vB2);
    cvB.addView(vB3);
    itB.v = vB3;
    const rOk = c.exec({ op: 'host', file: '/B.js' });
    assert.equal(rOk.err, null, 'plain tree after swap should host: ' + JSON.stringify(rOk));
    assert.equal(itB.hosted, true);
    assert.equal(vB3.parent, itB.wrap);
    assert.ok(itB.wrap.parent === c.win.hostArea, 'B wrap mounted in hostArea');
    assert.equal(itB.blocked || null, null, 'blocked cleared after successful host');
    assert.equal(itA.hosted, true, 'A still hosted after B succeeds');
    assert.equal(vA.parent, wrapA, 'A view still in its wrap');
    assert.ok(wrapA.parent === c.win.hostArea, 'A wrap still in hostArea after B joins');
});

test('T06 C02: 空托管区预检拒绝仍保留原父级/可见性且不写锚点', () => {
    const env = createEnv(false);
    const c = env.c;
    const cvB = new Group('ContentB');
    const vB = new Group('ComposeView');
    cvB.w = 1080; cvB.h = 1800; vB.w = 320; vB.h = 480; cvB.addView(vB);
    const aB = mkActivity(c, { id: 2, cv: cvB, scriptFile: '/B.js', alpha: 0.5 });
    const itB = mkActItem(c, '/B.js', 2, { a: aB, cv: cvB, v: vB, targetId: 'act-2' });
    itB.engineId = 55;
    c.sync = () => { if (c.reg.indexOf(itB) < 0) c.reg.push(itB); };
    const r = c.exec({ op: 'launch', file: '/B.js', wait: 2 });
    assert.ok(!(r.data && r.data.hosted === true), 'must not report hosted');
    assert.equal(itB.hosted, false);
    assert.ok(itB.blocked);
    assert.equal(itB.blockedFor, c.java.lang.System.identityHashCode(vB));
    assert.equal(vB.parent, cvB, 'original parent relation preserved');
    assert.equal(cvB.getChildCount(), 1);
    assert.equal(aB.win._attrs.alpha, 0.5, 'original alpha preserved (precheck runs before hiding)');
    assert.equal(cvB.getTag(c.TAG_HELD), null, 'no anchor written on rejection');
    assert.equal(c.win.hostArea.getChildCount(), 0, 'nothing moved into hostArea');
    // explicit host retry still rejected, no side effects
    const r2 = c.exec({ op: 'host', file: '/B.js' });
    assert.ok(r2.err);
    assert.equal(vB.parent, cvB);
    assert.equal(cvB.getTag(c.TAG_HELD), null);
    assert.equal(aB._moveBack, 0);
});

test('T06 C03/X03: launch host:false 不搬运不空等；复用未托管项不等待，复用已托管项不解绑', () => {
    // C03: new launch with host:false
    {
        const env = createEnv(false);
        const c = env.c;
        const cv = new Group('Content');
        const v = new Group('PageB');
        cv.w = 1080; cv.h = 1800; v.w = 320; v.h = 480; cv.addView(v);
        const a = mkActivity(c, { id: 2, cv, scriptFile: '/B.js' });
        const it = mkActItem(c, '/B.js', 2, { a, cv, v, targetId: 'act-2' });
        it.engineId = 55;
        c.sync = () => { if (c.reg.indexOf(it) < 0) c.reg.push(it); };
        let doHostCalls = 0, awaitCalls = 0;
        const origDoHost = c.doHost, origAwait = c.awaitHosted;
        c.doHost = function () { doHostCalls++; return origDoHost.apply(this, arguments); };
        c.awaitHosted = function () { awaitCalls++; return origAwait.apply(this, arguments); };
        const t0 = env.now();
        const r = c.exec({ op: 'launch', file: '/B.js', wait: 2, host: false });
        const elapsed = env.now() - t0;
        assert.equal(doHostCalls, 0, 'host:false must not start moving the view');
        assert.equal(awaitCalls, 0, 'host:false must not wait for mounted');
        assert.equal(it.hosted, false);
        assert.equal(v.parent, cv);
        assert.equal(r.data && r.data.hosted, false);
        assert.equal(a._moveBack, 0);
        assert.ok(elapsed <= 2000, 'host:false should not spend a mount wait, elapsed=' + elapsed);
    }
    // X03a: reuse an unhosted item with host:false -> no wait, no move, report reused unhosted
    {
        const env = createEnv(false);
        const c = env.c;
        const cv = new Group('Content');
        const v = new Group('PageA');
        cv.w = 1080; cv.h = 1800; v.w = 320; v.h = 480; cv.addView(v);
        const a = mkActivity(c, { id: 1, cv, scriptFile: '/A.js' });
        const it = mkActItem(c, '/A.js', 1, { a, cv, v, targetId: 'act-1' });
        c.reg.push(it);
        let doHostCalls = 0, awaitCalls = 0;
        c.doHost = function () { doHostCalls++; };
        c.awaitHosted = function () { awaitCalls++; return true; };
        const t0 = env.now();
        const r = c.exec({ op: 'launch', file: '/A.js', host: false });
        const elapsed = env.now() - t0;
        assert.equal(r.err, null, 'reuse should succeed: ' + JSON.stringify(r));
        assert.equal(r.data && r.data.reused, true);
        assert.equal(r.data && r.data.hosted, false, 'reused unhosted stays unhosted with host:false');
        assert.equal(doHostCalls, 0, 'host:false must not force-move a reused item');
        assert.equal(awaitCalls, 0, 'host:false must not wait for mounted');
        assert.equal(it.hosted, false);
        assert.equal(v.parent, cv);
        assert.ok(elapsed <= 2000, 'reuse host:false must not wait, elapsed=' + elapsed);
    }
    // X03b: reuse an already-hosted item with host:false -> stays hosted, no unbind
    {
        const env = createEnv(false);
        const c = env.c;
        const h = setupAct(c, {});
        let doHostCalls = 0, doUnhostCalls = 0;
        c.doHost = function () { doHostCalls++; };
        c.doUnhost = function () { doUnhostCalls++; return { ok: true }; };
        const r = c.exec({ op: 'launch', file: h.it.file, host: false });
        assert.equal(r.err, null);
        assert.equal(r.data && r.data.reused, true);
        assert.equal(r.data && r.data.hosted, true);
        assert.equal(doHostCalls, 0);
        assert.equal(doUnhostCalls, 0, 'reuse must not unbind already hosted item');
        assert.equal(h.it.hosted, true);
        assert.equal(h.v.parent, h.it.wrap);
        assert.ok(h.it.wrap.parent === c.win.hostArea);
    }
});

test('T06 C08: Compose 识别（浅层/深度19/9 AndroidX 后）、超预算报未知、默认不搬运、force 仅本次显式布尔', () => {
    const env = createEnv(false);
    const c = env.c;
    assert.equal(c.precheck(new Group('ComposeView')).ok, false, 'shallow Compose rejected');
    assert.equal(c.precheck(new Group('ComposeView')).reason, 'compose');
    let z = new Group('ComposeView');
    for (let i = 0; i < 19; i++) z = new Group('FrameLayout', [z]);
    assert.equal(c.precheck(z).ok, false, 'Compose at depth 19 must be detected');
    const sibs = [];
    for (let i = 0; i < 9; i++) sibs.push(new Group('androidx.recyclerview.widget.RecyclerView'));
    const wide = c.precheck(new Group('FrameLayout', sibs.concat([new Group('androidx.compose.ui.platform.ComposeView')])));
    assert.equal(wide.ok, false, 'Compose after 9 AndroidX nodes must be detected');
    const axOnly = c.precheck(new Group('FrameLayout', [new Group('androidx.appcompat.widget.AppCompatTextView')]));
    assert.equal(axOnly.ok, true, 'AndroidX-only tree is hostable');
    assert.equal(axOnly.owners, true, 'AndroidX-only tree needs owner injection');
    assert.equal(c.precheck(new Group('FrameLayout', [new View('Button')])).ok, true, 'plain tree is hostable');
    // over budget: depth
    let d = new View('Leaf');
    for (let i = 0; i < 80; i++) d = new Group('FrameLayout', [d]);
    const overDeep = c.precheck(d);
    assert.equal(overDeep.ok, false);
    assert.equal(overDeep.unknown, true, 'over-budget precheck must be reported as unknown');
    // over budget: node count
    const many = [];
    for (let i = 0; i < 4100; i++) many.push(new View('Node'));
    const overNodes = c.precheck(new Group('FrameLayout', many));
    assert.equal(overNodes.ok, false);
    assert.equal(overNodes.unknown, true, 'node-budget exhaustion must be reported as unknown');

    // default: over-budget must NOT be treated as hostable / moved
    const cv = new Group('Content');
    const vOver = new Group('FrameLayout');
    cv.w = 1080; cv.h = 1800; vOver.w = 320; vOver.h = 480;
    for (let i = 0; i < 4100; i++) vOver.addView(new View('Node'));
    cv.addView(vOver);
    const a = mkActivity(c, { id: 3, cv, scriptFile: '/D.js' });
    const it = mkActItem(c, '/D.js', 3, { a, cv, v: vOver, targetId: 'act-3' });
    c.reg.push(it);
    const rDefault = c.exec({ op: 'host', file: '/D.js' });
    assert.ok(rDefault.err, 'over-budget precheck must reject by default: ' + JSON.stringify(rDefault));
    assert.equal(it.hosted, false);
    assert.equal(vOver.parent, cv, 'view not moved on default rejection');
    assert.ok(it.blocked, 'blocked advice recorded');
    assert.equal(it.blockedFor, c.java.lang.System.identityHashCode(vOver));
    assert.equal(a._moveBack, 0, 'no hide before precheck reject');
    // force must be an explicit boolean only
    for (const badForce of ['true', 1, 'yes', {}]) {
        const rb = c.exec({ op: 'host', file: '/D.js', force: badForce });
        assert.ok(rb.err, 'non-boolean force must be rejected: ' + JSON.stringify(badForce));
        assert.equal(it.hosted, false);
        assert.equal(vOver.parent, cv);
    }
    // explicit force:true for this request only
    const rForce = c.exec({ op: 'host', file: '/D.js', force: true });
    assert.equal(rForce.err, null, 'force:true should allow over-budget host: ' + JSON.stringify(rForce));
    assert.equal(it.hosted, true);
    assert.equal(vOver.parent, it.wrap);
    assert.ok(it.wrap.parent === c.win.hostArea);
    assert.equal(it.blocked || null, null);
    // unhost then retry without force -> must re-precheck and reject (no long-term inheritance)
    const u = c.exec({ op: 'unhost', file: '/D.js' });
    assert.equal(u.err, null, 'unhost failed: ' + JSON.stringify(u));
    assert.equal(it.hosted, false);
    assert.equal(vOver.parent, cv);
    const rAgain = c.exec({ op: 'host', file: '/D.js' });
    assert.ok(rAgain.err, 'force must not be inherited by later requests: ' + JSON.stringify(rAgain));
    assert.equal(it.hosted, false);
    assert.equal(vOver.parent, cv);
    assert.ok(it.blocked);
});

test('T06/X01: hostWindow 预检拒绝/未实际挂载不得报 reused:true 成功；真实复用分支才报 reused', () => {
    // A) precheck-rejected popup
    {
        const env = createEnv(false);
        const c = env.c;
        const cv = new Group('Content');
        const v = new Group('ComposeView');
        cv.w = 1080; cv.h = 1800; v.w = 320; v.h = 480; cv.addView(v);
        const decor = new Group('DecorView');
        const item = { kind: 'win', a: null, decor, cv, v, winIdx: 0, name: 'W·DecorView', targetId: 'win-1', hosted: false, hosting: false, restoring: false, dead: false, seq: 1 };
        c.reg = [item];
        const params = { type: 2038, x: 0, y: 0, alpha: 1, gravity: 0, flags: 0, width: 400, height: 300 };
        c.winTable = () => ({ views: { size: () => 1, get: (i) => (i === 0 ? decor : null) }, params: { get: (i) => (i === 0 ? params : null) } });
        const r = c.exec({ op: 'hostWindow', index: 0 });
        assert.ok(r.err, 'precheck-rejected hostWindow must return an error: ' + JSON.stringify(r));
        assert.ok(!(r.data && r.data.reused === true), 'must not report reused:true for a rejected popup');
        assert.equal(item.hosted, false);
        assert.equal(v.parent, cv, 'rejected popup content stays in original parent');
        assert.ok(item.blocked);
        assert.equal(item.blockedFor, c.java.lang.System.identityHashCode(v));
    }
    // B) registered but not mounted yet (UI task queued) -> no reused:true success; after drain real reuse works
    {
        const env = createEnv(false);
        const c = env.c;
        const cv = new Group('Content');
        const v = new Group('Page');
        cv.w = 1080; cv.h = 1800; v.w = 320; v.h = 480; cv.addView(v);
        const decor = new Group('DecorView');
        const item = { kind: 'win', a: null, decor, cv, v, winIdx: 0, name: 'W·DecorView', targetId: 'win-2', hosted: false, hosting: false, restoring: false, dead: false, seq: 1 };
        c.reg = [item];
        const params = { type: 2038, x: 0, y: 0, alpha: 1, gravity: 0, flags: 0, width: 400, height: 300 };
        c.winTable = () => ({ views: { size: () => 1, get: (i) => (i === 0 ? decor : null) }, params: { get: (i) => (i === 0 ? params : null) } });
        env.ui.auto = false;
        const rPending = c.exec({ op: 'hostWindow', index: 0 });
        assert.ok(!(rPending.data && rPending.data.reused === true), 'must not report reused:true before the popup is actually mounted: ' + JSON.stringify(rPending));
        assert.ok(rPending.err || (rPending.data && rPending.data.reused !== true && rPending.data.hosted !== true), 'pending hostWindow must not claim hosted success: ' + JSON.stringify(rPending));
        assert.equal(item.hosted, false);
        env.pumpUi();
        assert.equal(item.hosted, true, 'UI task should mount the popup after queue drains');
        assert.ok(c.verifyItemMounted(item), 'popup really mounted');
        env.ui.auto = true;
        const rReuse = c.exec({ op: 'hostWindow', index: 0 });
        assert.equal(rReuse.err, null, 'real reuse should succeed: ' + JSON.stringify(rReuse));
        assert.equal(rReuse.data && rReuse.data.reused, true);
        assert.equal(rReuse.data && rReuse.data.name, item.name);
        assert.ok(c.verifyItemMounted(item), 'reused popup still mounted');
        assert.ok(item.wrap.parent === c.win.hostArea);
    }
});

test('T06/T07 C32: 自动弹窗预检拒绝保留原显示并绑定 blockedFor；已隐藏未托管项可被 restoreAll 恢复', () => {
    const env = createEnv(false);
    const c = env.c;
    const decor = new Group('DecorView');
    const cv = new Group('Content');
    const v = new Group('ComposeView');
    cv.w = 400; cv.h = 300; v.w = 200; v.h = 100; cv.addView(v);
    c.reg = [];
    const params = { type: 2038, x: 10, y: 20, alpha: 1, gravity: 0, flags: 0, width: 400, height: 300 };
    c.winTable = () => ({ views: { size: () => 1, get: (i) => (i === 0 ? decor : null) }, params: { get: (i) => (i === 0 ? params : null) } });
    c.attachWinListener = () => {};
    c.contentOf = () => ({ cv, v });
    c.isActivityDecor = () => false;
    c.syncWindows();
    const item = c.reg[0];
    assert.ok(item && item.kind === 'win', 'popup should be registered by syncWindows');
    assert.equal(item.hidden || false, false, 'precheck rejection must not hide the popup window');
    assert.equal(item.hiddenBySelf || false, false, 'precheck rejection must not claim self-hide');
    assert.equal(params.x, 10, 'precheck rejection must not move the popup window');
    assert.equal(params.alpha, 1, 'precheck rejection must not zero the popup alpha');
    assert.equal(params.flags, 0, 'precheck rejection must not make the popup untouchable');
    assert.equal(item.hosted, false);
    assert.equal(v.parent, cv, 'popup content stays in original parent');
    assert.ok(item.blocked, 'blocked advice recorded');
    assert.equal(item.blockedFor, c.java.lang.System.identityHashCode(v), 'blockedFor bound to popup content');
    // if this instance had hidden an unhosted popup before a rejection, restoreAll must restore display + touch
    const LP = c.android.view.WindowManager.LayoutParams;
    item.hidden = true;
    item.hiddenBySelf = true;
    params.x = -5000; params.y = 0; params.alpha = 0;
    params.flags = LP.FLAG_NOT_TOUCHABLE | LP.FLAG_NOT_FOCUSABLE;
    const applied = [];
    c.applyWinParams = (vv, pp) => { applied.push({ x: pp.x, y: pp.y, alpha: pp.alpha, flags: pp.flags }); return true; };
    const rr = c.restoreAll(false);
    assert.equal(applied.length, 1, 'restoreAll must push restored window params for hidden unhosted popup');
    assert.equal(applied[0].x, 0, 'popup window x restored');
    assert.equal(applied[0].alpha, 1, 'popup window alpha restored');
    assert.equal(applied[0].flags & LP.FLAG_NOT_TOUCHABLE, 0, 'popup touch restored');
    assert.equal(applied[0].flags & LP.FLAG_NOT_FOCUSABLE, 0, 'popup focus restored');
    assert.equal(item.hidden, false);
    assert.equal(item.hiddenBySelf, false);
    assert.equal(item.hosted, false);
    assert.ok(rr.ok, 'restoreAll should report ok: ' + JSON.stringify(rr));
    assert.ok(rr.restored >= 1, 'restoreAll should count restored popup: ' + JSON.stringify(rr));
});

test('T06: live 直连弹窗不伪装成已搬入浮窗，也不报 reused 托管成功', () => {
    const env = createEnv(false);
    const c = env.c;
    c.transMode = true;
    const decor = new Group('DecorView');
    const cv = new Group('Content');
    const v = new Group('Page');
    cv.w = 400; cv.h = 300; v.w = 200; v.h = 100; cv.addView(v);
    c.winTable = () => ({ views: { size: () => 1, get: (i) => (i === 0 ? decor : null) }, params: { get: (i) => (i === 0 ? { type: 2038, x: 0, y: 0, alpha: 1, gravity: 0, flags: 0 } : null) } });
    c.attachWinListener = () => {};
    c.contentOf = () => ({ cv, v });
    c.isActivityDecor = () => false;
    c.syncWindows();
    const item = c.reg[0];
    assert.ok(item, 'live popup registered');
    assert.equal(item.live, true);
    assert.equal(item.kind, 'win');
    assert.equal(v.parent, cv, 'live content stays in its own window tree');
    assert.equal(c.hostedItems().length, 0, 'live must not count as moved into floating hostArea');
    assert.equal(c.verifyItemMounted(item), false, 'live is not mounted in hostArea');
    const st = c.exec({ op: 'state' });
    assert.equal(st.err, null);
    assert.equal(st.data.hosted, 0, 'state hosted summary must exclude live');
    const liveRow = (st.data.items || []).find(x => x.kind === 'win');
    assert.ok(liveRow && liveRow.live === true, 'state item exposes live:true');
    const hw = c.exec({ op: 'hostWindow', index: 0 });
    assert.ok(!(hw.data && hw.data.reused === true), 'hostWindow on live must not report reused hosted success: ' + JSON.stringify(hw));
    assert.ok(hw.err || (hw.data && hw.data.live === true), 'hostWindow should report live/refuse: ' + JSON.stringify(hw));
    const h = c.exec({ op: 'host', targetId: item.targetId });
    assert.ok(!(h.data && h.data.reused === true), 'host on live must not report reused hosted success: ' + JSON.stringify(h));
    assert.ok(h.err || (h.data && h.data.live === true), 'host should report live/refuse: ' + JSON.stringify(h));
});

test('T07/T06 C06: 静默期只作用于本次目标；hideHost=false 不隐藏任何 Activity', () => {
    const env = createEnv(false);
    const c = env.c;
    const cvA = new Group('Content');
    const cvB = new Group('Content');
    const aA = mkActivity(c, { id: 1, cv: cvA, scriptFile: '/A.js' });
    const aB = mkActivity(c, { id: 2, cv: cvB, scriptFile: '/B.js' });
    c.silentUntil = env.now() + 30000;
    c.silentTargetFk = '/A.js';
    c.hideHost = true;
    assert.equal(c.shouldHideNew(aB), false, 'non-target Activity must not be hidden in silent window');
    c.hideNewActivity(aB, false);
    c.hideNewActivity(aB, true);
    assert.equal(aB.win._attrs.alpha, 1, 'non-target alpha zero changes');
    assert.equal(aB.win.setCount, 0, 'non-target window attrs zero writes');
    assert.equal(aB._moveBack, 0, 'non-target no moveTaskToBack');
    assert.equal(c.shouldHideNew(aA), true, 'target Activity still hidden in silent window');
    // hideHost=false: silent logic must not hide anything
    c.hideHost = false;
    assert.equal(c.shouldHideNew(aA), false, 'hideHost=false must disable silent hiding');
    assert.equal(c.shouldHideNew(aB), false);
    c.hideNewActivity(aA, false);
    c.hideNewActivity(aA, true);
    assert.equal(aA.win._attrs.alpha, 1, 'hideHost=false: target alpha untouched');
    assert.equal(aA.win.setCount, 0, 'hideHost=false: target attrs untouched');
    assert.equal(aA._moveBack, 0, 'hideHost=false: target not moved to back');
    // expired silent window
    c.hideHost = true;
    c.silentUntil = env.now() - 1;
    assert.equal(c.shouldHideNew(aA), false, 'expired silent window must not hide');
});

/* ================================================================================
 * T07 - failure rollback and faithful restore
 * ============================================================================== */

test('T07 C27/R: 还原回原索引、scaleX、pivotY、LP、alpha；应用新设 OnTouchListener 保留；重复还原不丢视图', () => {
    const env = createEnv(false);
    const c = env.c;
    const cv = new Group('Content');
    cv.w = 1080; cv.h = 1800;
    const v = new Group('Page', [new View('Child')]);
    v.w = 320; v.h = 480;
    const origLp = { width: 300, height: 460, marker: 'orig-lp' };
    v.lp = origLp;
    v.scaleX = 0.7; v.scaleY = 0.8; v.pivotX = 5; v.pivotY = 17; v.alpha = 0.9;
    const listenerA = { tag: 'A' };
    const listenerB = { tag: 'B' };
    v.setOnTouchListener(listenerA);
    const sibling = new View('Sibling');
    cv.addView(v);
    cv.addView(sibling);
    const a = mkActivity(c, { id: 1, cv, scriptFile: '/A.js' });
    const it = mkActItem(c, '/A.js', 1, { a, cv, v, targetId: 'act-1' });
    c.reg.push(it);
    const h = c.exec({ op: 'host', file: '/A.js' });
    assert.equal(h.err, null, 'host failed: ' + JSON.stringify(h));
    assert.equal(it.hosted, true);
    assert.equal(v.parent, it.wrap);
    assert.ok(it.wrap.parent === c.win.hostArea);
    assert.equal(cv.getTag(c.TAG_HELD), v, 'anchor written');
    assert.equal(cv.indexOfChild(v), -1, 'view detached from original parent');
    assert.equal(cv.getChildCount(), 2, 'original parent keeps pre-existing sibling + placeholder');
    assert.ok(it.origSnapshot, 'snapshot recorded');
    assert.equal(it.origSnapshot.index, 0);
    assert.equal(it.origSnapshot.scaleX, 0.7);
    assert.equal(it.origSnapshot.pivotY, 17);
    assert.ok(v.getScaleX() !== 0.7 || v.getPivotY() !== 17, 'host layout rescales/repivots view');
    // app replaces OnTouchListener while hosted
    v.setOnTouchListener(listenerB);
    const u = c.exec({ op: 'unhost', file: '/A.js' });
    assert.equal(u.err, null, 'unhost failed: ' + JSON.stringify(u));
    assert.equal(u.data && u.data.unhosted, 1);
    assert.equal(v.parent, cv);
    assert.equal(cv.getChildAt(0), v, 'restored at original index 0');
    assert.equal(cv.getChildAt(1), sibling, 'pre-existing sibling preserved');
    assert.equal(v.getScaleX(), 0.7, 'scaleX restored');
    assert.equal(v.getPivotY(), 17, 'pivotY restored');
    assert.equal(v.getLayoutParams(), origLp, 'layout params restored');
    assert.equal(v.getAlpha(), 0.9, 'alpha restored');
    assert.equal(v.touchListener, listenerB, 'app-updated OnTouchListener must be preserved');
    assert.equal(cv.getTag(c.TAG_HELD), null, 'anchor cleared after successful restore');
    assert.equal(it.origSnapshot, null);
    assert.equal(it.wrap.parent, null, 'wrap removed from hostArea');
    assert.equal(c.win.hostArea.getChildCount(), 0);
    // duplicate unhost / restore must not lose the view
    const u2 = c.exec({ op: 'unhost', file: '/A.js' });
    assert.ok(u2.err, 'second unhost should report not hosted');
    const rr = c.exec({ op: 'restore' });
    assert.equal(rr.err, null, 'restore after unhost should succeed');
    assert.equal(v.parent, cv, 'repeated restore must not detach view');
    assert.equal(cv.getChildAt(0), v);
    assert.equal(cv.getChildCount(), 2);
    assert.equal(v.touchListener, listenerB);
});

test('T07 C27/X08: 放回 addView 两次失败均报可恢复失败、保留锚点/引用/占位，解除后重试成功', () => {
    const env = createEnv(false);
    const c = env.c;
    const h = setupAct(c, {});
    const it = h.it, cv = h.cv, v = h.v;
    assert.equal(it.hosted, true);
    const origWrap = it.wrap;
    const countPh = () => {
        let n = 0;
        for (let i = 0; i < cv.getChildCount(); i++) if (cv.getChildAt(i).getTag(c.TAG_PH) != null) n++;
        return n;
    };
    assert.equal(countPh(), 1, 'placeholder present while hosted');
    cv.addViewFails = (child) => child === v;
    const r1 = c.exec({ op: 'unhost', file: '/A.js' });
    assert.ok(r1.err, 'first addView failure must return error: ' + JSON.stringify(r1));
    assert.ok(!(r1.data && r1.data.unhosted), 'must not report unhosted on failure');
    assert.equal(cv.getTag(c.TAG_HELD), v, 'anchor retained after failure');
    assert.equal(v.parent, origWrap, 'view retained in wrap (reference not lost)');
    assert.equal(it.v, v);
    assert.ok(it.origSnapshot != null, 'snapshot kept for retry');
    assert.equal(it.hosted, true, 'still recoverable hosted state');
    assert.equal(countPh(), 1, 'placeholder kept for retry');
    const r2 = c.exec({ op: 'unhost', file: '/A.js' });
    assert.ok(r2.err, 'second addView failure must also return error: ' + JSON.stringify(r2));
    assert.ok(!(r2.data && r2.data.unhosted), 'two failures must not be recorded as success');
    assert.equal(cv.getTag(c.TAG_HELD), v);
    assert.equal(v.parent, origWrap);
    assert.ok(it.origSnapshot != null);
    assert.equal(it.v, v);
    // clear fault -> retry succeeds and cleans anchor/placeholder/snapshot
    cv.addViewFails = null;
    const r3 = c.exec({ op: 'unhost', file: '/A.js' });
    assert.equal(r3.err, null, 'retry after fault cleared should succeed: ' + JSON.stringify(r3));
    assert.equal(r3.data && r3.data.unhosted, 1);
    assert.equal(v.parent, cv);
    assert.equal(cv.getTag(c.TAG_HELD), null);
    assert.equal(it.origSnapshot, null);
    assert.equal(it.hosted, false);
    assert.equal(origWrap.parent, null);
    assert.equal(countPh(), 0, 'placeholder cleaned after success');
});

test('T07 X08: 孤儿回填连续两次 addView 失败不记成功、保留锚点，解除后重试成功', () => {
    const env = createEnv(false);
    const c = env.c;
    const held = new View('Orphan');
    held.attached = false;
    const oldParent = new Group('OldWrap');
    let removed = 0;
    oldParent.removeView = function (x) { removed++; return Group.prototype.removeView.call(this, x); };
    oldParent.addView(held);
    const ph = new View('PH');
    ph.setTag(c.TAG_PH, true);
    const cv = new Group('Content', [ph]);
    cv.setTag(c.TAG_HELD, held);
    let attempts = 0;
    cv.addView = function () { attempts++; throw new Error('inject addView failure'); };
    const res = c.pickView(cv);
    assert.equal(res, null);
    assert.equal(attempts, 2, 'pickView must attempt addView twice (indexed + fallback)');
    assert.equal(removed, 1);
    assert.equal(cv.getTag(c.TAG_HELD), held, 'anchor kept after two failures');
    assert.equal(cv.getChildCount(), 1, 'placeholder kept after two failures');
    assert.ok(env.logs.some(l => l.indexOf('放回失败') >= 0), 'failure must be logged');
    assert.ok(!env.logs.some(l => l.indexOf('已放回原处') >= 0), 'must not log success after failures');
    // release fault and retry
    let attempts2 = 0;
    cv.addView = function (v2, arg) { attempts2++; return Group.prototype.addView.call(this, v2, arg); };
    const res2 = c.pickView(cv);
    assert.equal(res2, null);
    assert.ok(attempts2 >= 1, 'retry attempted addView');
    assert.equal(cv.getTag(c.TAG_HELD), null, 'anchor cleared only after successful reattach');
    assert.equal(held.parent, cv, 'orphan reattached to content');
    assert.ok(env.logs.some(l => l.indexOf('已放回原处') >= 0), 'success logged');
    assert.equal(cv.getChildCount(), 1);
    assert.equal(cv.getChildAt(0), held, 'placeholder removed after reattach');
    assert.equal(ph.parent, null);
});

test('T07: 原父级已有新内容且锚点不匹配时拒绝覆盖；恢复锚点后可重试', () => {
    const env = createEnv(false);
    const c = env.c;
    const h = setupAct(c, {});
    const it = h.it, cv = h.cv, v = h.v;
    assert.equal(it.hosted, true);
    const newContent = new Group('NewContent', [new View('NewChild')]);
    cv.addView(newContent);
    cv.setTag(c.TAG_HELD, null);
    const u = c.exec({ op: 'unhost', file: '/A.js' });
    assert.ok(u.err, 'must refuse to overwrite new content: ' + JSON.stringify(u));
    assert.ok(/原父容器|新内容|锚点/.test(u.err), 'error should explain parent changed: ' + u.err);
    assert.equal(v.parent, it.wrap, 'view not inserted next to new content');
    assert.equal(newContent.parent, cv, 'new content untouched');
    assert.ok(it.origSnapshot != null, 'retry record kept');
    assert.equal(it.hosted, true, 'still recoverable');
    cv.removeView(newContent);
    cv.setTag(c.TAG_HELD, v);
    const u2 = c.exec({ op: 'unhost', file: '/A.js' });
    assert.equal(u2.err, null, 'retry after parent normalized should succeed: ' + JSON.stringify(u2));
    assert.equal(v.parent, cv);
    assert.equal(cv.getTag(c.TAG_HELD), null);
});

test('T07 C26: unhost/restore 仅在 UI 任务实际完成并核验后才报成功；冻结队列不补执行；延迟队列等插队任务', () => {
    // A) frozen UI queue -> timeout error, no late restore
    {
        const env = createEnv(false);
        const c = env.c;
        const h = setupAct(c, {});
        env.ui.auto = false;
        const r = c.exec({ op: 'unhost', file: '/A.js' });
        assert.ok(r.err, 'unhost must not report success while UI task is queued/timed out: ' + JSON.stringify(r));
        assert.ok(!(r.data && r.data.unhosted), 'must not report unhosted while UI task did not run');
        assert.equal(h.it.hosted, true, 'item still hosted after timeout');
        assert.equal(h.v.parent, h.it.wrap, 'view not moved before UI task');
        assert.equal(h.cv.getTag(c.TAG_HELD), h.v, 'anchor still present');
        assert.ok(env.ui.jobs.length + env.ui.front.length >= 1, 'UI task was queued');
        env.pumpUi();
        assert.equal(h.it.hosted, true, 'expired UI task must not execute after queue release');
        assert.equal(h.v.parent, h.it.wrap);
        assert.equal(h.cv.getTag(c.TAG_HELD), h.v);
        // restore command: explicit failure, no late side effect
        const rr = c.exec({ op: 'restore' });
        assert.ok(rr.err, 'restore must fail while UI cannot complete: ' + JSON.stringify(rr));
        env.pumpUi();
        assert.equal(h.it.hosted, true);
        assert.equal(h.v.parent, h.it.wrap);
    }
    // B) delayed UI + interleaved job ahead: unhost succeeds only after tasks actually ran
    {
        const env = createEnv(false);
        const c = env.c;
        const h = setupAct(c, {});
        const timeline = [];
        env.ui.auto = false;
        env.ui.pumpOnSleep = true;
        env.ui.delayMs = 400;
        c.post(function () { timeline.push('blocker-start'); c.sleep(300); timeline.push('blocker-end'); });
        const t0 = env.now();
        const r = c.exec({ op: 'unhost', file: '/A.js' });
        const elapsed = env.now() - t0;
        timeline.push('after-exec');
        assert.equal(r.err, null, 'unhost should succeed after delayed UI executes: ' + JSON.stringify(r));
        assert.equal(r.data && r.data.unhosted, 1);
        assert.equal(h.v.parent, h.cv, 'view actually restored before success reply');
        assert.equal(h.cv.getTag(c.TAG_HELD), null);
        assert.equal(h.it.hosted, false);
        assert.ok(timeline.indexOf('blocker-end') >= 0, 'interleaved job ahead must have run');
        assert.ok(timeline.indexOf('blocker-end') < timeline.indexOf('after-exec'));
        assert.ok(elapsed >= 650, 'unhost must wait for queued UI work, elapsed=' + elapsed);
    }
});

test('T07 C33: restoreAll 只处理本实例实际改动过的项，从未托管的 B 零变更', () => {
    const env = createEnv(false);
    const c = env.c;
    const hA = setupAct(c, { file: '/A.js', id: 1 });
    const cvB = new Group('ContentB');
    const vB = new Group('PageB');
    cvB.w = 1080; cvB.h = 1800; vB.w = 320; vB.h = 480; cvB.addView(vB);
    const aB = mkActivity(c, { id: 2, cv: cvB, scriptFile: '/B.js' });
    const itB = mkActItem(c, '/B.js', 2, { a: aB, cv: cvB, v: vB, targetId: 'act-2' });
    itB.akey = c.java.lang.System.identityHashCode(aB);
    c.reg.push(itB);
    const alphas = [];
    const fronts = [];
    c.restoreOneAlpha = (it) => { alphas.push(it.file); };
    c.bringToFront = (a) => { fronts.push(a.id); return true; };
    const bBefore = { attrSets: aB.win.setCount, moveBack: aB._moveBack, alpha: aB.win._attrs.alpha };
    let bFind = 0;
    const bFindOrig = aB.findViewById;
    aB.findViewById = (rid) => { bFind++; return bFindOrig(rid); };
    const r = c.exec({ op: 'restore' });
    assert.equal(r.err, null, 'restore failed: ' + JSON.stringify(r));
    assert.ok(r.data && r.data.restored >= 1);
    assert.deepEqual(alphas, ['/A.js'], 'only A alpha restored');
    assert.deepEqual(fronts, [1], 'only A brought to front');
    assert.equal(hA.it.hosted, false);
    assert.equal(hA.v.parent, hA.cv);
    assert.equal(itB.hosted, false);
    assert.equal(vB.parent, cvB);
    assert.equal(aB.win.setCount, bBefore.attrSets, 'B window attrs untouched');
    assert.equal(aB._moveBack, bBefore.moveBack, 'B not moved to back');
    assert.equal(aB.win._attrs.alpha, bBefore.alpha, 'B alpha untouched');
    assert.equal(bFind, 0, 'B activity not even queried');
});

test('T07: 摘下/加入 wrap/布局注入失败均可回滚，布局失败不缓存 lastSig，解除后可重试', () => {
    // A) detach (original parent.removeView) failure
    {
        const env = createEnv(false);
        const c = env.c;
        const cv = new Group('Content');
        const v = new Group('Page');
        cv.w = 1080; cv.h = 1800; v.w = 320; v.h = 480; cv.addView(v);
        const a = mkActivity(c, { id: 1, cv, scriptFile: '/A.js' });
        const it = mkActItem(c, '/A.js', 1, { a, cv, v, targetId: 'act-1' });
        c.reg.push(it);
        let failRemove = true;
        cv.removeViewFails = () => failRemove;
        const r = c.exec({ op: 'host', file: '/A.js' });
        assert.ok(r.err, 'detach failure should fail host: ' + JSON.stringify(r));
        assert.equal(it.hosted, false);
        assert.equal(v.parent, cv, 'view kept in original parent on detach failure');
        assert.equal(cv.getChildCount(), 1);
        assert.equal(cv.getTag(c.TAG_HELD), null, 'no anchor after rollback');
        assert.equal(c.win.hostArea.getChildCount(), 0, 'no wrap left in hostArea');
        failRemove = false;
        const r2 = c.exec({ op: 'host', file: '/A.js' });
        assert.equal(r2.err, null, 'retry after detach fault cleared should host: ' + JSON.stringify(r2));
        assert.equal(it.hosted, true);
        assert.ok(it.wrap && it.wrap.parent === c.win.hostArea);
    }
    // B) wrap.addView failure
    {
        const env = createEnv(false);
        const c = env.c;
        const cv = new Group('Content');
        const v = new Group('Page');
        cv.w = 1080; cv.h = 1800; v.w = 320; v.h = 480; cv.addView(v);
        const a = mkActivity(c, { id: 1, cv, scriptFile: '/A.js' });
        const it = mkActItem(c, '/A.js', 1, { a, cv, v, targetId: 'act-1' });
        c.reg.push(it);
        let failWrapAdd = true;
        const OrigFL = c.android.widget.FrameLayout;
        class FailingFL extends Group {
            constructor(ctx) { super('FrameLayout'); this.context = ctx || null; }
            addView(v2, arg) {
                if (failWrapAdd && v2 === v) throw new Error('inject wrap addView failure');
                return Group.prototype.addView.call(this, v2, arg);
            }
        }
        FailingFL.LayoutParams = OrigFL.LayoutParams;
        c.android.widget.FrameLayout = FailingFL;
        const r = c.exec({ op: 'host', file: '/A.js' });
        failWrapAdd = false;
        c.android.widget.FrameLayout = OrigFL;
        assert.ok(r.err, 'wrap addView failure should fail host: ' + JSON.stringify(r));
        assert.equal(it.hosted, false);
        assert.equal(v.parent, cv, 'view rolled back to original parent');
        assert.equal(cv.getChildCount(), 1);
        assert.equal(cv.getTag(c.TAG_HELD), null);
        assert.equal(c.win.hostArea.getChildCount(), 0, 'no wrap left in hostArea');
        const r2 = c.exec({ op: 'host', file: '/A.js' });
        assert.equal(r2.err, null, 'retry after wrap add fault cleared should host: ' + JSON.stringify(r2));
        assert.equal(it.hosted, true);
    }
    // C) layout failure: hostArea.addView throws -> rollback, lastSig NOT cached
    {
        const env = createEnv(false);
        const c = env.c;
        const cv = new Group('Content');
        const v = new Group('Page');
        cv.w = 1080; cv.h = 1800; v.w = 320; v.h = 480; cv.addView(v);
        const a = mkActivity(c, { id: 1, cv, scriptFile: '/A.js' });
        const it = mkActItem(c, '/A.js', 1, { a, cv, v, targetId: 'act-1' });
        c.reg.push(it);
        let failLayout = true;
        c.win.hostArea.addViewFails = (child) => failLayout && child === it.wrap;
        const r = c.exec({ op: 'host', file: '/A.js' });
        assert.ok(r.err, 'layout failure should fail host: ' + JSON.stringify(r));
        assert.equal(it.hosted, false);
        assert.equal(c.lastSig, '', 'layout failure must not cache a new lastSig');
        assert.equal(v.parent, cv, 'view rolled back after layout failure');
        assert.equal(cv.getTag(c.TAG_HELD), null);
        assert.equal(c.win.hostArea.getChildCount(), 0);
        failLayout = false;
        const r2 = c.exec({ op: 'host', file: '/A.js' });
        assert.equal(r2.err, null, 'retry after layout fault cleared should host: ' + JSON.stringify(r2));
        assert.equal(it.hosted, true);
        assert.ok(c.lastSig !== '', 'successful layout updates lastSig');
        assert.ok(it.wrap.parent === c.win.hostArea);
    }
});

test('T07: 隐藏阶段失败（透明转换失败且压后台抛错）不得静默报托管成功/须回滚或显式失败', () => {
    const env = createEnv(false);
    const c = env.c;
    c.transMode = true; // force transHost attempt; java.lang.Class missing -> transHost returns false
    const cv = new Group('Content');
    const v = new Group('Page');
    cv.w = 1080; cv.h = 1800; v.w = 320; v.h = 480; cv.addView(v);
    const a = mkActivity(c, { id: 1, cv, scriptFile: '/A.js' });
    a.moveTaskToBack = () => { a._moveBack++; throw new Error('inject moveTaskToBack failure'); };
    const it = mkActItem(c, '/A.js', 1, { a, cv, v, targetId: 'act-1' });
    c.reg.push(it);
    const r = c.exec({ op: 'host', file: '/A.js' });
    const hiddenSomehow = (a.win._attrs.alpha === 0) || !!it.translucent;
    const failedExplicitly = !!r.err || it.hosted === false;
    assert.ok(failedExplicitly || hiddenSomehow, 'host must not silently succeed when both hiding paths failed: res=' + JSON.stringify(r) + ' hosted=' + it.hosted);
    if (failedExplicitly) {
        assert.equal(v.parent, cv, 'rollback must put view back in original parent');
        assert.equal(cv.getTag(c.TAG_HELD), null, 'no anchor left on failed host');
        assert.equal(c.win.hostArea.getChildCount(), 0);
    }
});

test('T07: 恢复窗口参数失败时 unhost 明确报可恢复失败并保留隐藏状态，恢复后可重试', () => {
    const env = createEnv(false);
    const c = env.c;
    const origParent = new Group('DialogContent');
    origParent.w = 400; origParent.h = 300;
    const v = new Group('DialogView');
    v.w = 400; v.h = 300;
    const ph = c.makePlaceholder();
    origParent.addView(ph);
    origParent.setTag(c.TAG_HELD, v);
    const decor = new Group('DecorView');
    decor.w = 400; decor.h = 300;
    const wrap = new c.android.widget.FrameLayout(c.context);
    wrap.addView(v, new c.android.widget.FrameLayout.LayoutParams(400, 300));
    c.win.hostArea.addView(wrap);
    const LP = c.android.view.WindowManager.LayoutParams;
    const params = { type: 2038, x: -5000, y: 0, alpha: 0, gravity: 0, flags: (LP.FLAG_NOT_TOUCHABLE | LP.FLAG_NOT_FOCUSABLE) };
    const item = {
        kind: 'win', a: null, decor, cv: origParent, v, wrap, winIdx: 0, name: 'W·DecorView', targetId: 'win-1',
        hosted: true, hosting: false, restoring: false, dead: false, hidden: true, hiddenBySelf: true, seq: 1,
        origSnapshot: { parent: origParent, index: 0, lp: null, scaleX: 1, scaleY: 1, pivotX: 0, pivotY: 0, alpha: 1 },
        savedLp: null
    };
    c.reg = [item];
    c.cur = 0;
    c.winTable = () => { throw new Error('inject win param failure'); };
    const r = c.exec({ op: 'unhost', targetId: 'win-1' });
    assert.ok(r.err, 'unhost must report recoverable failure when window params cannot be restored: ' + JSON.stringify(r));
    assert.ok(!(r.data && r.data.unhosted), 'must not claim success');
    assert.equal(item.hiddenBySelf, true, 'retry state (hiddenBySelf) must be kept');
    assert.equal(item.hidden, true, 'hidden state kept until window params restored');
    assert.equal(params.x, -5000, 'window params remained unrestored');
    // retry after window table recovers
    const views = { size: () => 1, get: (i) => (i === 0 ? decor : null) };
    const paramsTable = { get: (i) => (i === 0 ? params : null) };
    c.winTable = () => ({ views, params: paramsTable });
    c.applyWinParams = (vv, pp) => { params.appliedX = pp.x; params.appliedAlpha = pp.alpha; return true; };
    const r2 = c.exec({ op: 'restore' });
    assert.equal(r2.err, null, 'retry restore should succeed: ' + JSON.stringify(r2));
    assert.equal(params.x, 0, 'window position restored');
    assert.equal(params.alpha, 1, 'window alpha restored');
    assert.equal(item.hiddenBySelf, false);
    assert.equal(item.hidden, false);
    assert.equal(origParent.getChildAt(0), v, 'view parent restored');
});

/* ================================================================================
 * T08 - single-instance lease, long tasks and mutually exclusive exit
 * ============================================================================== */

test('T08 C28: 10 秒长按期间租约/忙状态持续有效、不被误判死亡，结束后恢复空闲', () => {
    const env = createEnv(false);
    const c = env.c;
    const h = setupAct(c, {});
    const events = [];
    h.v.dispatchTouchEvent = (e) => { events.push({ action: e.action, t: env.now(), eventTime: e.eventTime }); return e.action === 0; };
    const history = [];
    env.onPropSet('viewhost.lease.owner', (raw, t) => { try { history.push({ t, owner: JSON.parse(raw) }); } catch (e) {} });
    const t0 = env.now();
    const r = c.exec({ op: 'tap', x: 10, y: 15, holdMs: 10000 });
    const elapsed = env.now() - t0;
    assert.equal(r.err, null, '10s long press should succeed: ' + JSON.stringify(r));
    assert.equal(r.data && r.data.holdMs, 10000);
    assert.ok(elapsed >= 9990 && elapsed <= 10400, '10s hold duration, elapsed=' + elapsed);
    assert.deepEqual(events.map(e => e.action), [0, 1], 'DOWN then UP, no CANCEL/MOVE');
    assert.ok(history.length >= 2, 'lease must be renewed during 10s hold, updates=' + history.length);
    for (let i = 0; i < history.length; i++) {
        const o = history[i].owner;
        assert.equal(o.instanceId, c.INSTANCE_ID, 'lease owner stays this instance');
        assert.ok(o.busyUntil > history[i].t, 'busyUntil must be in the future at update #' + i + ': ' + JSON.stringify(o));
        assert.equal(o.serviceId, 'aijs.viewhost.service.v1');
    }
    for (let i = 1; i < history.length; i++) {
        const gap = history[i].t - history[i - 1].t;
        assert.ok(gap <= 2500, 'lease renewal gap too large during long press: ' + gap + 'ms');
    }
    const last = history[history.length - 1];
    assert.ok(elapsed - last.t <= 2500, 'lease must still be fresh at end of hold');
    // after task ends, normal idle renew clears busy state
    env.advance(2600);
    c.renewLease(true, 0, '');
    const after = JSON.parse(c.props.get('viewhost.lease.owner'));
    assert.equal(after.busyUntil || 0, 0, 'busy cleared after task');
    assert.equal(after.op || '', '', 'op cleared after task');
});

test('T08 C29: 同一批多条慢命令执行期间租约持续续期并暴露可识别忙状态', () => {
    const env = createEnv(false);
    const c = env.c;
    const history = [];
    env.onPropSet('viewhost.lease.owner', (raw, t) => { try { history.push({ t, owner: JSON.parse(raw) }); } catch (e) {} });
    c.renewLease(true, 0, 'startup');
    history.length = 0;
    const t0 = env.now();
    c.CMD.slow = function (o, r) { env.advance(3000); r.data = { done: 1 }; };
    for (let i = 1; i <= 3; i++) {
        c.props.set('viewhost.req.' + i, JSON.stringify({ seq: i, op: 'slow', ts: t0, reqId: 'r-s' + i, budgetMs: 20000, deadlineMono: t0 + 20000, deadline: t0 + 20000, sentMono: t0 }));
    }
    c.props.set('viewhost.wake', 'w-slow-batch');
    c.poll();
    const end = env.now();
    assert.equal(end - t0, 9000, 'three 3s commands should take 9s');
    assert.ok(c.props.get('viewhost.res.1') && c.props.get('viewhost.res.2') && c.props.get('viewhost.res.3'), 'all slow commands reply');
    assert.ok(history.length >= 2, 'lease must be renewed while executing a batch, updates=' + history.length);
    /* Liveness: between two lease writes (and up to batch end), the owner record must stay alive either by
     * a recent ts/progressTs (< 2500ms) or by a forward busyUntil covering the running slow command. */
    const deadWindows = [];
    for (let i = 0; i < history.length; i++) {
        const o = history[i].owner;
        const nextT = (i + 1 < history.length) ? history[i + 1].t : end;
        const ts = Number(o.ts || 0);
        const pts = Number(o.progressTs || 0);
        const bu = Number(o.busyUntil || 0);
        if (!(nextT - ts < 2500 || nextT - pts < 2500 || bu > nextT - 1)) {
            deadWindows.push({ from: history[i].t, to: nextT, owner: o });
        }
    }
    assert.equal(deadWindows.length, 0, 'lease owner record would look dead while a slow command is still running (renew/busyUntil must cover the whole batch): ' + JSON.stringify(deadWindows));
    const finalOwner = JSON.parse(c.props.get('viewhost.lease.owner'));
    const last = history[history.length - 1];
    assert.ok((end - last.t) <= 2500 || finalOwner.busyUntil > end, 'lease still fresh after batch');
    assert.ok(history.some(x => (x.owner.op && x.owner.op !== 'startup') || x.owner.busyUntil > x.t), 'batch must expose identifiable busy state');
});

test('T08 C19/C20/C28: 两客户端 ensure 只保留一个实例；启动中租约互斥；退出后重启单实例；旧 dropLease 不清新租约', () => {
    const shared = { props: new Map(), setLog: [], stopped: [], launched: [], engines: [] };
    let instCounter = 0;
    const makeClient = (clock) => {
        const env = createEnv(true, { shared, clock });
        const c = env.c;
        c.engines.all = () => shared.engines.slice();
        c.engines.execScriptFile = (f) => {
            shared.launched.push(f);
            const inst = { seq: ++instCounter, id: 50 + instCounter };
            shared.engines.push({ id: inst.id, getSource: () => '/views/viewhost/service.js', forceStop: () => { shared.stopped.push(inst.id); } });
            const nowMs = env.now();
            const owner = { serviceId: 'aijs.viewhost.service.v1', servicePath: '/views/viewhost/service.js', instanceId: 'vh-inst-' + inst.seq, engineId: inst.id, gen: inst.seq, ts: nowMs, progressTs: nowMs, busyUntil: 0, op: 'startup' };
            shared.props.set('viewhost.lease.owner', JSON.stringify(owner));
            shared.props.set('viewhost.lease.ts', String(nowMs));
            shared.props.set('viewhost.lease', String(nowMs));
            shared.ready = true;
            return { getEngine: () => ({ id: inst.id }) };
        };
        c.ask = (op) => {
            if (op === 'state' && shared.ready) return { serviceId: 'aijs.viewhost.service.v1', servicePath: '/views/viewhost/service.js', hosted: 0, items: [] };
            return { __err: 'timeout' };
        };
        return { env, c };
    };
    // 1) first client cold-starts exactly once; second client reuses healthy instance
    const a = makeClient(100000);
    const b = makeClient(100000);
    assert.equal(a.c.ensure(), true, 'client A ensure');
    assert.equal(shared.launched.length, 1, 'A should launch exactly one service instance');
    assert.equal(shared.engines.length, 1);
    const beforeB = shared.launched.length;
    assert.equal(b.c.ensure(), true, 'client B ensure');
    assert.equal(shared.launched.length, beforeB, 'B must not launch a second instance when one is healthy');
    assert.equal(shared.engines.length, 1);

    // 2) while an instance is starting (fresh lease, engine not listed yet): neither client double-opens
    shared.engines.length = 0; shared.ready = false; shared.launched.length = 0;
    const nowMs = 110000;
    shared.props.set('viewhost.lease.owner', JSON.stringify({ serviceId: 'aijs.viewhost.service.v1', servicePath: '/views/viewhost/service.js', instanceId: 'vh-starting', engineId: 99, gen: 1, ts: nowMs, progressTs: nowMs, busyUntil: nowMs + 3000, op: 'startup' }));
    shared.props.set('viewhost.lease.ts', String(nowMs));
    shared.props.set('viewhost.lease', String(nowMs));
    const c1 = makeClient(nowMs);
    const c2 = makeClient(nowMs);
    assert.equal(c1.c.ensure(), true, 'fresh lease -> assume an instance is starting');
    assert.equal(c2.c.ensure(), true, 'fresh lease -> second client also waits on it');
    assert.equal(shared.launched.length, 0, 'neither client may launch while lease is fresh');

    // 3) old instance exited (engines gone, lease released) -> ensure restarts exactly once
    shared.engines.length = 0; shared.ready = false; shared.launched.length = 0;
    shared.props.delete('viewhost.lease.owner');
    shared.props.delete('viewhost.lease.ts');
    shared.props.delete('viewhost.lease');
    const tRestart = 115000;
    const c3 = makeClient(tRestart);
    assert.equal(c3.c.ensure(), true, 'restart ensure');
    const owner3 = JSON.parse(shared.props.get('viewhost.lease.owner'));
    assert.equal(shared.launched.length, 1, 'restart launches exactly one instance');
    assert.equal(shared.engines.length, 1);
    // 4) stale exit callback from an old instance must not clear/replace the new lease
    const oldService = createEnv(false, { shared });
    oldService.c.dropLease();
    const ownerAfter = JSON.parse(shared.props.get('viewhost.lease.owner'));
    assert.equal(ownerAfter.instanceId, owner3.instanceId, 'old dropLease must not clear the new lease');
    assert.equal(shared.props.get('viewhost.lease'), String(tRestart), 'old dropLease must not clear lease ts');
    // another client joining after restart sees the single instance
    const beforeJoin = shared.launched.length;
    const c4 = makeClient(tRestart);
    assert.equal(c4.c.ensure(), true);
    assert.equal(shared.launched.length, beforeJoin, 'post-restart join must not double-open');
});

test('T08 C30: 同批 exit 后的 tap 不执行且回包取消；exit 回包仅表示已接收(bye)，不冒充完成；后续批次也拒绝副作用', () => {
    const env = createEnv(false);
    const c = env.c;
    const t0 = env.now();
    const replies = [];
    c.reply = (seq, op, data, err) => { replies.push({ seq, op, data, err }); };
    let tapCalls = 0;
    c.CMD.tap = function () { tapCalls++; };
    let shutdownCalls = 0;
    c.shutdown = function () { shutdownCalls++; };
    c.props.set('viewhost.req.1', JSON.stringify({ seq: 1, op: 'exit', ts: t0 }));
    c.props.set('viewhost.req.2', JSON.stringify({ seq: 2, op: 'tap', ts: t0, x: 5, y: 5, reqId: 'r-tap', budgetMs: 3000, deadlineMono: t0 + 3000, deadline: t0 + 3000, sentMono: t0 }));
    c.props.set('viewhost.wake', 'w-exit-1');
    const shouldExit = c.poll();
    assert.equal(shouldExit, true, 'poll must signal shutdown after processing exit');
    assert.equal(tapCalls, 0, 'tap queued after exit in the same batch must not execute');
    const ex = replies.find(x => x.op === 'exit');
    const tp = replies.find(x => x.op === 'tap');
    assert.ok(ex, 'exit must get a reply');
    assert.ok(tp, 'cancelled tap must still get a reply (caller must not hang)');
    assert.equal(ex.data && ex.data.bye, 1, 'exit reply uses bye semantics: ' + JSON.stringify(ex));
    assert.notEqual(ex.data && ex.data.completed, true, 'exit reply must not claim completion');
    assert.notEqual(ex.data && ex.data.done, true, 'exit reply must not claim done');
    assert.notEqual(ex.data && ex.data.stopped, true, 'exit reply must not claim stopped');
    assert.ok(tp.err || (tp.data && (tp.data.cancelled || tp.data.cancelled === 1 || tp.data.expired || tp.data.skipped || tp.data.ok === false)), 'tap reply must be cancellation/expiry, not success: ' + JSON.stringify(tp));
    assert.equal(shutdownCalls, 0, 'poll only signals; actual shutdown happens separately');
    assert.equal(c.uiClosed, false, 'service not closed inside poll');
    // further requests after exit started must not produce side effects either
    c.props.set('viewhost.req.3', JSON.stringify({ seq: 3, op: 'tap', ts: env.now(), x: 5, y: 5, reqId: 'r-tap2', budgetMs: 3000, deadlineMono: env.now() + 3000, deadline: env.now() + 3000, sentMono: env.now() }));
    c.props.set('viewhost.wake', 'w-exit-2');
    c.poll();
    assert.equal(tapCalls, 0, 'tap after exit started must not execute');
    const tp2 = replies.find(x => x.seq === 3);
    assert.ok(tp2, 'post-exit tap must still receive a cancellation reply');
    assert.ok(tp2.err || (tp2.data && (tp2.data.cancelled || tp2.data.expired || tp2.data.skipped || tp2.data.ok === false)), 'post-exit tap reply must be cancellation, not success: ' + JSON.stringify(tp2));
});

test('T08: 退出收尾顺序先还原/关窗、后释放租约；旧实例 renew/drop 不覆盖新租约', () => {
    const env = createEnv(false);
    const c = env.c;
    const order = [];
    c.dropLease = () => { order.push('dropLease'); };
    c.unregisterAutoHide = () => { order.push('unregisterAutoHide'); };
    c.restoreAll = (showHost) => { order.push('restoreAll:' + showHost); return { ok: true, restored: 0, failed: 0, errors: [] }; };
    c.drainUi = () => { order.push('drainUi'); };
    c.win.close = () => { order.push('win.close'); };
    c.exit = () => { order.push('exit'); };
    c.shutdown();
    const idx = (s) => order.indexOf(s);
    assert.ok(idx('restoreAll:false') >= 0, 'shutdown must restore hosts: ' + order.join(','));
    assert.ok(idx('win.close') >= 0, 'shutdown must close window');
    assert.ok(idx('dropLease') >= 0, 'shutdown must release lease');
    assert.ok(idx('exit') >= 0, 'shutdown must exit engine');
    assert.ok(idx('unregisterAutoHide') >= 0, 'shutdown must unregister lifecycle callback: ' + order.join(','));
    assert.ok(idx('restoreAll:false') < idx('win.close'), 'restore before closing window: ' + order.join(','));
    assert.ok(idx('win.close') < idx('dropLease'), 'close window before releasing lease: ' + order.join(','));
    assert.ok(idx('dropLease') < idx('exit'), 'release lease before engine exit: ' + order.join(','));
    assert.ok(idx('unregisterAutoHide') < idx('exit'), 'unregister callback before engine exit: ' + order.join(','));
    assert.equal(c.uiClosed, true, 'uiClosed set after shutdown');

    // stale exit callback must not clear a new owner's lease
    const env2 = createEnv(false);
    const c2 = env2.c;
    const newOwner = { serviceId: 'aijs.viewhost.service.v1', servicePath: '/views/viewhost/service.js', instanceId: 'vh-new-owner', engineId: 77, gen: 2, ts: env2.now(), progressTs: env2.now(), busyUntil: env2.now() + 5000, op: 'startup' };
    c2.props.set('viewhost.lease.owner', JSON.stringify(newOwner));
    c2.props.set('viewhost.lease', String(env2.now()));
    c2.props.set('viewhost.lease.ts', String(env2.now()));
    c2.renewLease(true, 0, 'stale');
    c2.dropLease();
    const after = JSON.parse(c2.props.get('viewhost.lease.owner'));
    assert.equal(after.instanceId, 'vh-new-owner', 'stale renew/drop must not overwrite or clear new lease');
    assert.equal(after.engineId, 77);
    assert.equal(c2.props.get('viewhost.lease.ts'), String(env2.now()), 'lease heartbeat unchanged by stale instance');
});

/* ------------------------------ runner ------------------------------ */

console.log('ViewHost Batch2 (T05-T08) regression');
console.log('source mtime: service.js=' + svcMtime + ' api.js=' + apiMtime);
let passed = 0;
for (const t of tests) {
    try {
        t.fn();
        passed++;
        console.log('PASS:', t.name);
    } catch (e) {
        console.error('FAIL:', t.name);
        console.error('  ' + String(e && e.stack ? e.stack : e).split('\n').join('\n  '));
        process.exitCode = 1;
    }
}
const endSvcMtime = fs.statSync(SVC_FILE).mtime.toISOString();
const endApiMtime = fs.statSync(API_FILE).mtime.toISOString();
console.log('Batch 2 Summary: ' + passed + '/' + tests.length + ' passed');
console.log('source mtime at end: service.js=' + endSvcMtime + ' api.js=' + endApiMtime);
