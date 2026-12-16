"use strict";
/*
 * ViewHost-DP 修复 · Batch 3 回归（T09–T13）
 * 覆盖：T09/C16 截图内存/并发/错误回传；T10/X11 滚动坐标与可见命中；
 *       T11 手势按帧执行与派发反馈；T12/C31–C32 弹窗发现/透明折叠/live/预检拒绝；
 *       T13/C17/X09 state 与 MCP 格式化、dev_vh/dev_snap schema、API 与 MCP 一致性。
 *
 * 运行：node tests/batch3.test.cjs
 * 约束：仅用 Node 内置模块；service.js 含 E4X，按动态标记切片后在 vm 中执行，
 *       不硬编码行号，兼容 Lead 并行修改 viewhost/*（按函数名/op 入口断言）。
 * 说明：模拟环境验证逻辑；真机 Rhino 离屏 / 端到端项在测试名与结尾清单标注「待离屏/端到端」。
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
const SVC_MTIME = fs.statSync(SVC_FILE).mtime.toISOString();
const API_MTIME = fs.statSync(API_FILE).mtime.toISOString();

/* ---------------- 动态切片：去掉租约 IIFE、E4X rawWindow 块、启动 IIFE 与主循环 ---------------- */
function extractServiceForNode(src) {
    const leaseMarker = '(function () {\n    var _t0 = Date.now()';
    let leaseStart = src.indexOf(leaseMarker);
    if (leaseStart < 0) leaseStart = src.indexOf('(function () {\r\n    var _t0 = Date.now()');
    const leaseKeep = 'var lastLease = Date.now();';
    const leaseEnd = src.indexOf(leaseKeep, leaseStart);
    assert(leaseStart > 0 && leaseEnd > leaseStart, 'lease block markers missing (service.js 结构变了？)');
    const winStart = src.indexOf('var win = floaty.rawWindow(');
    const winEndNeedle = 'var folded = false;';
    const winEnd = src.indexOf(winEndNeedle, winStart);
    assert(winStart > 0 && winEnd > winStart, 'rawWindow block markers missing (service.js 结构变了？)');
    const bootMatch = /\/\* =+ 16\. 启动 =+ \*\//.exec(src);
    assert(bootMatch, 'boot block marker missing (service.js 结构变了？)');
    const bootStart = bootMatch.index;
    const bootTail = src.slice(bootStart);
    const keptBody =
        src.slice(0, leaseStart) +
        '\nvar lastLease = Date.now();\n' +
        src.slice(leaseEnd + leaseKeep.length, winStart) +
        '\nvar win = { hostArea: { getChildCount: () => 0, getVisibility: () => 0, getHeight: () => 100, addView() {}, removeView() {} }, root: { getHeight: () => 200 }, getX: () => 0, getWidth: () => 300, getHeight: () => 200, setPosition() {}, close() {}, panel: { setVisibility() {} }, bTitle: { getWidth: () => 100, setText() {} } };\n' +
        '\nvar folded = false;\n' +
        src.slice(winEnd + winEndNeedle.length, bootStart);
    /* 启动区里可能有后续加入的顶层状态变量（如 _lastWinFp/_lastWinN）：保留声明，避免运行期 ReferenceError */
    const declared = new Set();
    const reVar = /^\s*var\s+([A-Za-z_$][\w$]*)\s*=/gm;
    let m;
    while ((m = reVar.exec(keptBody))) declared.add(m[1]);
    const extra = [];
    while ((m = reVar.exec(bootTail))) {
        const nm = m[1];
        if (declared.has(nm) || nm === '_lastWinFp' || nm === '_lastWinN') continue;
        declared.add(nm);
        extra.push('var ' + nm + ' = undefined;');
    }
    return keptBody + '\n' + extra.join('\n') + '\nvar _lastWinFp = "", _lastWinN = -1;\n';
}

let svcScript, apiScript;
try {
    svcScript = new vm.Script(extractServiceForNode(svcRaw), { filename: 'service-extracted.js' });
} catch (e) {
    console.error('FATAL: 无法从 service.js 提取可在 Node 运行的代码：' + e.message);
    console.error('  service.js mtime=' + SVC_MTIME + '（若正在编辑，请保存完整后再跑）');
    process.exit(1);
}
apiScript = new vm.Script(apiRaw, { filename: 'api.js' });

/* ============================ 模拟控件与媒体 ============================ */
const ACTIVE = { env: null };
function withActive(env, fn) {
    const prev = ACTIVE.env;
    ACTIVE.env = env;
    try { return fn(); } finally { ACTIVE.env = prev; }
}

class View {
    constructor(name = 'View') {
        this.name = name;
        this.parent = null;
        this.tags = new Map();
        this.w = 100; this.h = 50;
        this.vis = 0;
        this.attached = true;
        this.left = 0; this.top = 0;
        this.scrollX = 0; this.scrollY = 0;
        this.clickable = false;
        this.enabled = true;
        this.focused = false;
        this.scaleX = 1; this.scaleY = 1;
        this.pivotX = 0; this.pivotY = 0;
        this.translationX = 0; this.translationY = 0;
        this.alpha = 1;
        this.visibleRect = null; /* null=默认可见; false=不可见/被遮挡/被裁掉 */
        this.bg = null;
        this.touchLog = [];
        this.touchResult = true;
        this.attachListeners = [];
        this.resId = -1;
        this.lp = null;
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
    getTranslationX() { return this.translationX; }
    getTranslationY() { return this.translationY; }
    getScaleX() { return this.scaleX; }
    getScaleY() { return this.scaleY; }
    getPivotX() { return this.pivotX; }
    getPivotY() { return this.pivotY; }
    getAlpha() { return this.alpha; }
    setAlpha(v) { this.alpha = v; }
    setScaleX(v) { this.scaleX = v; }
    setScaleY(v) { this.scaleY = v; }
    setPivotX(v) { this.pivotX = v; }
    setPivotY(v) { this.pivotY = v; }
    isClickable() { return this.clickable; }
    isEnabled() { return this.enabled; }
    isFocused() { return this.focused; }
    hasWindowFocus() { return this.windowFocus !== false; }
    getId() { return this.resId; }
    setId(v) { this.resId = v; }
    setLayoutParams(lp) { this.lp = lp; }
    getLayoutParams() { return this.lp; }
    getBackground() { return this.bg; }
    setBackground(b) { this.bg = b; }
    getGlobalVisibleRect(r) {
        if (this.vis !== 0 || this.visibleRect === false || !this.attached) return false;
        if (r) {
            const vr = (this.visibleRect && typeof this.visibleRect === 'object') ? this.visibleRect : { left: 0, top: 0, right: this.w, bottom: this.h };
            r.left = vr.left; r.top = vr.top; r.right = vr.right; r.bottom = vr.bottom;
        }
        return true;
    }
    getClass() { return { getName: () => this.name, getSimpleName: () => this.name.split('.').pop() }; }
    equals(o) { return this === o; }
    setOnTouchListener(fn) { this.touchListener = fn; }
    getViewTreeObserver() {
        if (!this._vto) {
            const self = this;
            this._vto = {
                addOnGlobalLayoutListener(l) { (self._layoutLsns = self._layoutLsns || []).push(l); },
                removeOnGlobalLayoutListener(l) { self._layoutLsns = (self._layoutLsns || []).filter(x => x !== l); },
                addOnWindowFocusChangeListener(l) { (self._focusLsns = self._focusLsns || []).push(l); },
                removeOnWindowFocusChangeListener(l) { self._focusLsns = (self._focusLsns || []).filter(x => x !== l); }
            };
        }
        return this._vto;
    }
    addOnAttachStateChangeListener(l) { this.attachListeners.push(l); }
    removeOnAttachStateChangeListener(l) { this.attachListeners = this.attachListeners.filter(x => x !== l); }
    fireDetach() { const ls = this.attachListeners.slice(); this.attachListeners.length = 0; for (const l of ls) { try { l.onViewDetachedFromWindow(this); } catch (e) { } } }
    dispatchTouchEvent(e) {
        this.touchLog.push(e);
        if (e && e.getAction) {
            const a = e.getAction();
            if (a === 0) this.downCount = (this.downCount || 0) + 1;
            else if (a === 1) this.upCount = (this.upCount || 0) + 1;
            else if (a === 2) this.moveCount = (this.moveCount || 0) + 1;
            else if (a === 3) this.cancelCount = (this.cancelCount || 0) + 1;
        }
        return this.touchResult !== undefined ? this.touchResult : true;
    }
    draw(canvas) { this.drawn = true; }
    getContext() { return { getSystemService: () => ({ updateViewLayout() { }, removeViewImmediate() { } }) }; }
}

class Group extends View {
    constructor(name = 'FrameLayout', children = []) {
        super(name);
        this.children = [];
        for (const c of children) this.addView(c);
    }
    getChildCount() { return this.children.length; }
    getChildAt(i) { return this.children[i]; }
    indexOfChild(v) { return this.children.indexOf(v); }
    addView(v, index) {
        if (v == null) return;
        if (v.parent && v.parent !== this) {
            try { v.parent.removeView(v); } catch (e) { }
        }
        v.parent = this;
        if (typeof index === 'number' && index >= 0 && index <= this.children.length) this.children.splice(index, 0, v);
        else this.children.push(v);
    }
    removeView(v) {
        const idx = this.children.indexOf(v);
        if (idx >= 0) { this.children.splice(idx, 1); v.parent = null; }
    }
    removeViewAt(i) { const v = this.children[i]; if (v) { this.children.splice(i, 1); v.parent = null; } }
    removeAllViews() { for (const v of this.children) v.parent = null; this.children.length = 0; }
}

class TextView extends View {
    constructor(text = '', name = 'android.widget.TextView') { super(name); this._text = String(text); this.clickable = true; }
    getText() { return this._text; }
    setText(v) { this._text = String(v); }
}
class EditText extends TextView {
    constructor(hint = '', text = '') { super(text, 'android.widget.EditText'); this._hint = hint; this.clickable = true; }
    getHint() { return this._hint; }
    setText(v) { this._text = String(v); }
    setSelection() { }
    getSelectionStart() { return String(this._text).length; }
    getSelectionEnd() { return String(this._text).length; }
}
class ScrollView extends Group {
    constructor(name = 'android.widget.ScrollView', children = []) { super(name, children); }
    canScrollHorizontally(dir) { return this.scrollX !== 0; }
    canScrollVertically(dir) { return this.scrollY !== 0; }
}

function routeTouch(v, e) {
    v.touchLog.push(e);
    const a = e.getAction();
    if (a === 0) v.downCount = (v.downCount || 0) + 1;
    else if (a === 1) v.upCount = (v.upCount || 0) + 1;
    else if (a === 2) v.moveCount = (v.moveCount || 0) + 1;
    else if (a === 3) v.cancelCount = (v.cancelCount || 0) + 1;
    if (v.children && v.children.length) {
        const x = e.getX(), y = e.getY();
        for (let i = v.children.length - 1; i >= 0; i--) {
            const ch = v.children[i];
            if (ch.vis !== 0 || !ch.attached) continue;
            const tx = x + v.scrollX - ch.left;
            const ty = y + v.scrollY - ch.top;
            if (tx >= 0 && tx < ch.w && ty >= 0 && ty < ch.h) {
                const e2 = {
                    getAction: () => e.getAction(), getX: () => tx, getY: () => ty,
                    getDownTime: () => e.getDownTime(), getEventTime: () => e.getEventTime(),
                    _taskId: e._taskId, _clock: e._clock, _src: e, recycle() { }
                };
                return routeTouch(ch, e2);
            }
        }
    }
    return v.touchResult !== undefined ? v.touchResult : true;
}
function installRouter(v) { v.dispatchTouchEvent = function (e) { return routeTouch(this, e); }; return v; }

/* ============================ 虚拟媒体/文件系统 ============================ */
const IMG_MAGIC = 'VHIMG1:';
function createMedia() {
    const files = new Map();
    const dirs = new Set(['/sdcard', '/sdcard/AjMcp', '/views', '/views/viewhost', '/out', '/tmp', '/data']);
    const ctl = {
        compressMode: 'ok', writeFail: false, readFail: false, decodeFail: false, base64Fail: false,
        createBitmapFail: false,
        decodeLog: [], encodeLog: [], created: [], scaled: [], removed: [], live: new Set()
    };
    const media = { files, dirs, ctl };
    files.set('/views/viewhost/service.js', { bytes: Buffer.from('// service'), text: true });
    media.exists = p => files.has(String(p)) || dirs.has(String(p));
    media.removeFile = p => { p = String(p); const ok = files.has(p); if (ok) files.delete(p); ctl.removed.push(p); return ok; };
    media.putEntry = (p, entry) => { files.set(String(p), entry); };
    media.entry = p => files.get(String(p)) || null;
    media.encodeBitmap = (bmp, format) => Buffer.concat([Buffer.from(IMG_MAGIC), Buffer.from(JSON.stringify({ w: bmp.w, h: bmp.h, format, content: bmp._content || ('bmp:' + bmp.w + 'x' + bmp.h), px: bmp._px || null }), 'utf8')]);
    media.decodeEntry = buf => {
        if (!buf || buf.length < IMG_MAGIC.length) return null;
        if (Buffer.from(buf).slice(0, IMG_MAGIC.length).toString('utf8') !== IMG_MAGIC) return null;
        try { return JSON.parse(Buffer.from(buf).slice(IMG_MAGIC.length).toString('utf8')); } catch (e) { return null; }
    };
    media.readFile = (p, enc) => {
        p = String(p);
        if (ctl.readFail) throw new Error('read failed: injected EACCES ' + p);
        const f = files.get(p);
        if (!f) throw new Error('file not found: ' + p);
        if (enc === 'base64') return f.bytes.toString('base64');
        return Buffer.from(f.bytes);
    };
    media.writeFile = (p, data) => {
        p = String(p);
        if (ctl.writeFail) throw new Error('write failed: injected ' + p);
        let buf;
        if (Buffer.isBuffer(data) || data instanceof Uint8Array) buf = Buffer.from(data);
        else buf = Buffer.from(String(data), 'utf8');
        const dec = media.decodeEntry(buf);
        if (dec) files.set(p, Object.assign({ bytes: buf }, dec));
        else files.set(p, { bytes: buf, text: true });
        return true;
    };
    media.clearLogs = () => { ctl.decodeLog.length = 0; ctl.encodeLog.length = 0; ctl.created.length = 0; ctl.scaled.length = 0; ctl.removed.length = 0; };
    return media;
}

function createEnv(isApi, opts = {}) {
    const media = opts.media || createMedia();
    const uiMode = opts.uiMode || 'sync';
    const st = { clockVal: 100000, uiQ: [], taskSeq: 0, currentTask: 0, myLooper: 'SCRIPT', motionLog: [], uiTaskLog: [], dispatchLog: [] };
    const logs = [], stopped = [], launched = [], focusLog = [], props = new Map();
    const env = { isApi, media, logs, stopped, launched, focusLog, props, state: st, uiMode, requests: [] };
    st.clock = () => st.clockVal;
    const RealDate = Date;
    function FakeDate(...args) { return args.length ? new RealDate(...args) : new RealDate(st.clockVal); }
    FakeDate.now = () => st.clockVal;
    FakeDate.parse = RealDate.parse; FakeDate.UTC = RealDate.UTC;

    let nextObjId = 10000;
    const idMap = new WeakMap();
    const objId = v => {
        if (!v || (typeof v !== 'object' && typeof v !== 'function')) return 0;
        if (!idMap.has(v)) idMap.set(v, ++nextObjId);
        return idMap.get(v);
    };
    function runUiTaskBody(taskId, fn) {
        st.uiTaskLog.push({ id: taskId, at: st.clockVal });
        const prevLooper = st.myLooper, prevTask = st.currentTask;
        st.myLooper = 'MAIN'; st.currentTask = taskId;
        try { fn(); } finally { st.myLooper = prevLooper; st.currentTask = prevTask; }
    }
    function flushDue(until) {
        for (;;) {
            let best = -1, bestAt = Infinity;
            for (let i = 0; i < st.uiQ.length; i++) { const t = st.uiQ[i]; if (t.at <= until && t.at < bestAt) { best = i; bestAt = t.at; } }
            if (best < 0) break;
            const task = st.uiQ.splice(best, 1)[0];
            if (task.at > st.clockVal) st.clockVal = task.at;
            runUiTaskBody(task.id, task.fn);
        }
    }
    function sleep(ms) {
        ms = Math.max(0, Number(ms) || 0);
        const target = st.clockVal + ms;
        if (st.myLooper === 'MAIN') { st.clockVal = target; return; }
        flushDue(target);
        if (st.clockVal < target) st.clockVal = target;
    }
    function enqueue(fn, delay, front) {
        const task = { at: st.clockVal + (delay || 0), id: ++st.taskSeq, fn: null };
        task.fn = () => runUiTaskBody(task.id, fn);
        if (front) st.uiQ.unshift(task); else st.uiQ.push(task);
        return task;
    }
    function runRunnable(r) {
        if (typeof r === 'function') return r();
        if (r && typeof r.run === 'function') return r.run();
        if (r && typeof r.run === 'object') return r.run.run();
    }
    function scheduleHandler(r, delay, front) {
        if (uiMode === 'queue') { enqueue(() => runRunnable(r), delay, front); return; }
        const taskId = ++st.taskSeq;
        runUiTaskBody(taskId, () => runRunnable(r));
    }
    class Handler {
        constructor(looper) { this.looper = looper; }
        post(r) { scheduleHandler(r, 0, false); }
        postAtFrontOfQueue(r) { scheduleHandler(r, 0, true); }
        postDelayed(r, ms) { scheduleHandler(r, ms, false); }
        removeCallbacks(r) { st.uiQ = st.uiQ.filter(t => t._r !== r); }
    }
    class Runnable { constructor(impl) { if (typeof impl === 'function') this.run = impl; else if (impl && typeof impl.run === 'function') this.run = impl.run; } }

    /* --- 虚拟文件/位图 --- */
    const ctl = media.ctl;
    class JFile {
        constructor(p) { this.path = String(p); }
        getAbsolutePath() { return this.path; }
        getPath() { return this.path; }
        getCanonicalPath() { return this.path; }
        getName() { return path.posix.basename(this.path); }
        getParentFile() { return new JFile(path.posix.dirname(this.path)); }
        getParent() { return path.posix.dirname(this.path); }
        isDirectory() { return media.dirs.has(this.path); }
        isFile() { return media.files.has(this.path); }
        exists() { return media.exists(this.path); }
        length() { const f = media.files.get(this.path); return f ? f.bytes.length : 0; }
        delete() { return media.removeFile(this.path); }
        mkdirs() { media.dirs.add(this.path); return true; }
        createNewFile() { if (media.files.has(this.path)) return false; media.files.set(this.path, { bytes: Buffer.alloc(0), text: true }); return true; }
        renameTo(dest) {
            const to = String(dest && dest.path !== undefined ? dest.path : dest);
            const f = media.files.get(this.path);
            if (!f) return false;
            media.files.delete(this.path);
            media.files.set(to, f);
            this.path = to;
            return true;
        }
    }
    class JFileOutputStream {
        constructor(p) {
            this.path = String(p);
            if (ctl.writeFail) throw new Error('write failed: injected ' + this.path);
            this.chunks = []; this.closed = false;
        }
        write(data) { if (ctl.writeFail) throw new Error('write failed: injected'); this.chunks.push(Buffer.from(data)); }
        flush() { }
        close() {
            if (this.closed) return; this.closed = true;
            const buf = Buffer.concat(this.chunks);
            const dec = media.decodeEntry(buf);
            if (dec) media.files.set(this.path, Object.assign({ bytes: buf }, dec));
            else media.files.set(this.path, { bytes: buf, text: true });
        }
    }
    class JFileInputStream {
        constructor(p) {
            this.path = String(p);
            if (ctl.readFail) throw new Error('read failed: injected ' + this.path);
            const f = media.files.get(this.path);
            if (!f) throw new Error('file not found: ' + this.path);
            this.buf = Buffer.from(f.bytes); this.pos = 0; this.closed = false;
        }
        read(arr) {
            if (arr && typeof arr.length === 'number') {
                const n = Math.min(arr.length, this.buf.length - this.pos);
                for (let i = 0; i < n; i++) arr[i] = this.buf[this.pos + i];
                this.pos += n; return n;
            }
            if (this.pos >= this.buf.length) return -1;
            return this.buf[this.pos++];
        }
        available() { return this.buf.length - this.pos; }
        close() { this.closed = true; }
    }
    class JByteArrayOutputStream {
        constructor() { this.chunks = []; }
        write(data) { this.chunks.push(Buffer.from(data)); }
        toByteArray() { return Buffer.concat(this.chunks); }
        close() { }
    }
    class JByteArrayInputStream {
        constructor(buf) { this.buf = Buffer.from(buf); this.pos = 0; }
        read(arr) {
            if (arr && typeof arr.length === 'number') {
                const n = Math.min(arr.length, this.buf.length - this.pos);
                for (let i = 0; i < n; i++) arr[i] = this.buf[this.pos + i];
                this.pos += n; return n;
            }
            if (this.pos >= this.buf.length) return -1;
            return this.buf[this.pos++];
        }
        close() { }
    }
    class Bitmap {
        constructor(w, h, fmt, content, px) {
            this.w = w; this.h = h; this._fmt = fmt || 'png';
            this._content = content || ('bmp:' + w + 'x' + h + ':' + (++Bitmap._seq));
            this._px = px || null;
            this.recycled = false;
            ctl.live.add(this);
        }
        getWidth() { return this.w; }
        getHeight() { return this.h; }
        getConfig() { return 'ARGB_8888'; }
        compress(fmt, quality, stream) {
            if (ctl.compressMode === 'throw') throw new Error('compress failed (mock)');
            if (ctl.compressMode === 'false') return false;
            const isJpg = (fmt === Bitmap.CompressFormat.JPEG || fmt === 'JPEG');
            const format = isJpg ? 'jpeg' : 'png';
            ctl.encodeLog.push({ w: this.w, h: this.h, format, quality });
            const bytes = media.encodeBitmap(this, format);
            stream.write(bytes);
            return true;
        }
        getPixel(x, y) {
            if (this._px && this._px.length) return this._px[(Math.abs(x) + Math.abs(y)) % this._px.length];
            return 0xff336699;
        }
        recycle() { this.recycled = true; ctl.live.delete(this); }
        isRecycled() { return this.recycled; }
    }
    Bitmap._seq = 0;
    Bitmap.Config = { ARGB_8888: 'ARGB_8888', RGB_565: 'RGB_565' };
    Bitmap.CompressFormat = { JPEG: 'JPEG', PNG: 'PNG', WEBP: 'WEBP' };
    Bitmap.createBitmap = (w, h, cfg) => {
        if (ctl.createBitmapFail) throw new Error('OutOfMemoryError (mock createBitmap ' + w + 'x' + h + ')');
        ctl.created.push({ w, h });
        if (w * h > 24 * 1024 * 1024 * 4) throw new Error('OutOfMemoryError mock: bitmap too large ' + w + 'x' + h);
        return new Bitmap(w, h, 'png');
    };
    Bitmap.createScaledBitmap = (src, w, h, filter) => {
        ctl.scaled.push({ from: src.w + 'x' + src.h, to: w + 'x' + h });
        return new Bitmap(Math.max(1, Math.round(w)), Math.max(1, Math.round(h)), src._fmt, src._content, src._px);
    };
    class BitmapFactoryOptions { constructor() { this.inJustDecodeBounds = false; this.inSampleSize = 1; this.outWidth = 0; this.outHeight = 0; this.outMimeType = null; } }
    function decodeEntryCommon(entry, o, tag) {
        ctl.decodeLog.push({ path: tag, inJustDecodeBounds: !!(o && o.inJustDecodeBounds), inSampleSize: o ? o.inSampleSize : undefined, hasOpts: !!o });
        if (ctl.decodeFail) return null;
        if (!entry || !entry.format || !(entry.w > 0) || !(entry.h > 0)) return null;
        if (o && o.inJustDecodeBounds) { o.outWidth = entry.w || 0; o.outHeight = entry.h || 0; o.outMimeType = entry.format === 'jpeg' ? 'image/jpeg' : 'image/png'; return null; }
        let w = entry.w || 0, h = entry.h || 0;
        let sample = (o && o.inSampleSize && o.inSampleSize > 1) ? Math.floor(o.inSampleSize) : 1;
        if (sample > 1) { w = Math.ceil(w / sample); h = Math.ceil(h / sample); }
        return new Bitmap(w, h, entry.format || 'png', entry.content, entry.px);
    }
    const BitmapFactory = {
        Options: BitmapFactoryOptions,
        decodeFile(p, o) {
            if (ctl.readFail) throw new Error('read failed (injected): ' + p);
            const entry = media.files.get(String(p)) || null;
            return decodeEntryCommon(entry, o, String(p));
        },
        decodeByteArray(bytes, off, len, o) {
            const buf = Buffer.from(bytes); const dec = media.decodeEntry(buf);
            return decodeEntryCommon(dec, o, '<bytes>');
        },
        decodeStream(stream, pad, o) {
            if (ctl.readFail) throw new Error('read failed (injected stream)');
            let buf;
            if (stream && stream.buf) { buf = stream.buf; }
            else if (stream && typeof stream.read === 'function') { const arr = []; let b; while ((b = stream.read()) !== -1) arr.push(b); buf = Buffer.from(arr); }
            else throw new Error('decodeStream: bad stream');
            return decodeEntryCommon(media.decodeEntry(buf), o, '<stream>');
        }
    };
    class Rect { constructor() { this.left = 0; this.top = 0; this.right = 0; this.bottom = 0; } width() { return this.right - this.left; } height() { return this.bottom - this.top; } }
    class Point { constructor() { this.x = 0; this.y = 0; } }
    class Canvas { constructor(bmp) { this.bmp = bmp; this.scaleX = 1; this.scaleY = 1; } scale(sx, sy) { this.scaleX = sx; this.scaleY = sy; } drawRect() { } drawColor() { } save() { } restore() { } }
    class Paint { constructor() { this.argb = [0, 0, 0, 0]; } setARGB(a, r, g, b) { this.argb = [a, r, g, b]; } setColor() { } setStyle() { } setTextSize() { } setAntiAlias() { } }
    class ColorDrawable { constructor(c) { this.c = c; } getColor() { return this.c || 0xffffffff; } }
    class MotionEvent {
        constructor(downTime, eventTime, action, x, y, metaState) {
            this._downTime = downTime; this._eventTime = eventTime; this._action = action; this._x = x; this._y = y;
            this._meta = metaState; this.recycled = false;
            const env = ACTIVE.env;
            this._taskId = env ? env.state.currentTask : 0;
            this._clock = env ? env.state.clockVal : null;
            if (env) env.state.motionLog.push(this);
        }
        getAction() { return this._action; }
        getX() { return this._x; }
        getY() { return this._y; }
        getDownTime() { return this._downTime; }
        getEventTime() { return this._eventTime; }
        getMetaState() { return this._meta; }
        recycle() { this.recycled = true; }
        toString() { return 'ME(' + this._action + '@' + this._x + ',' + this._y + ',t=' + this._eventTime + ',task=' + this._taskId + ')'; }
    }
    MotionEvent.ACTION_DOWN = 0; MotionEvent.ACTION_UP = 1; MotionEvent.ACTION_MOVE = 2; MotionEvent.ACTION_CANCEL = 3;
    MotionEvent.obtain = function (dt, et, action, x, y, meta) { return new MotionEvent(dt, et, action, x, y, meta); };
    MotionEvent.ACTION_POINTER_DOWN = 5; MotionEvent.ACTION_POINTER_UP = 6;

    /* --- property / System --- */
    const propsObj = {
        stringPropertyNames: () => ({ toArray: () => Array.from(props.keys()) }),
        getProperty: k => props.has(k) ? props.get(k) : null,
        setProperty: (k, v) => { props.set(k, String(v)); return null; },
        clearProperty: k => { props.delete(k); },
        putIfAbsent: (k, v) => { if (props.has(k)) return props.get(k); props.set(k, String(v)); return null; },
        replace: (k, oldV, newV) => { if (props.has(k) && props.get(k) === oldV) { props.set(k, String(newV)); return true; } return false; },
        remove: (k, v) => { if (!props.has(k)) return false; if (v !== undefined && props.get(k) !== v) return false; props.delete(k); return true; }
    };
    const System = {
        identityHashCode: objId,
        getProperty: k => props.has(k) ? props.get(k) : null,
        setProperty: (k, v) => { props.set(k, String(v)); },
        clearProperty: k => { props.delete(k); },
        getProperties: () => propsObj,
        nanoTime: () => Math.round(st.clockVal * 1e6),
        currentTimeMillis: () => st.clockVal,
        exit() { }, gc() { }
    };
    class KeyEvent { constructor(action, code) { this.action = action; this.code = code; this.recycled = false; } recycle() { this.recycled = true; } }
    KeyEvent.ACTION_DOWN = 0; KeyEvent.ACTION_UP = 1;
    class ViewStub extends View { constructor() { super('android.view.ViewStub'); } }

    const ViewAndroid = View;
    ViewAndroid.ViewStub = ViewStub;
    ViewAndroid.OnAttachStateChangeListener = class { constructor(impl) { Object.assign(this, impl); } };
    ViewAndroid.OnClickListener = class { constructor(fn) { this.fn = fn; } onClick(v) { if (this.fn) this.fn(v); } };

    /* --- context --- */
    const winMock = {
        hostArea: new Group('hostArea'),
        root: new Group('root'),
        panel: { visible: 0, setVisibility(v) { this.visible = v; }, getVisibility() { return this.visible; } },
        bTitle: { getWidth: () => 100, setText() { } },
        bDrag: { setOnTouchListener() { } }, bResize: { setOnTouchListener() { } },
        getX: () => 0, getWidth: () => 300, getHeight: () => 200,
        setPosition() { }, close() { }, animate: () => ({ alpha() { return this; }, scaleX() { return this; }, scaleY() { return this; }, setDuration() { return this; }, start() { } })
    };
    winMock.root.w = 300; winMock.root.h = 600; winMock.hostArea.w = 300; winMock.hostArea.h = 500;
    const display = { getDefaultDisplay: () => ({ getSize: pt => { pt.x = 1080; pt.y = 2200; } }) };
    const appContext = {
        getSystemService: () => Object.assign({}, display, { updateViewLayout() { }, removeViewImmediate() { }, addView() { } }),
        getResources: () => ({ getResourceEntryName: id => 'res_' + id }),
        getPackageName: () => 'com.test.app',
        getApplicationContext: () => ({ registerActivityLifecycleCallbacks() { }, unregisterActivityLifecycleCallbacks() { } }),
        getClassLoader: () => ({ loadClass: () => { throw new Error('no classloader in mock'); } })
    };
    const engines = opts.engines || {
        all: () => [],
        myEngine: () => ({ id: 10, getSource: () => isApi ? '/mock/main.js' : '/views/viewhost/service.js' }),
        execScriptFile: (f, cfg) => { launched.push({ file: f, cfg }); const e = { id: 55, getSource: () => f, forceStop() { stopped.push(55); } }; return { getEngine: () => e }; }
    };

    const context = {
        Date: FakeDate,
        sleep,
        props, logs, stopped, launched,
        console: { log: s => logs.push(String(s)) },
        module: { uri: isApi ? '/views/viewhost/api.js' : '/views/viewhost/service.js', id: '/views/viewhost/service.js' },
        files: {
            exists: p => media.exists(p),
            cwd: () => '/views/viewhost',
            dirname: x => path.posix.dirname(String(x)),
            read: (p, enc) => media.readFile(p, enc),
            write: (p, data) => media.writeFile(p, data),
            remove: p => media.removeFile(p),
            create: p => { media.files.set(String(p), { bytes: Buffer.alloc(0), text: true }); return true; },
            getSdcardPath: () => '/sdcard'
        },
        device: { width: 1080, height: 2200 },
        android: {
            R: { id: { content: 12345 } },
            content: { Context: { WINDOW_SERVICE: 'window' }, Intent: class { constructor() { } addFlags() { } setData() { } } },
            os: {
                Process: { myPid: () => 1234, myTid: () => 5678 },
                SystemClock: { uptimeMillis: () => st.clockVal, elapsedRealtime: () => st.clockVal },
                Looper: { getMainLooper: () => 'MAIN', myLooper: () => st.myLooper },
                Handler: Handler,
                Environment: { getExternalStorageDirectory: () => new JFile('/sdcard') },
                Build: { VERSION: { SDK_INT: 33 } }
            },
            graphics: {
                Rect, Point, Bitmap, BitmapFactory, Canvas, Paint,
                drawable: { ColorDrawable },
                Color: { parseColor: c => c }
            },
            util: { Base64: { NO_WRAP: 2, encodeToString: (bytes, flags) => { if (ctl.base64Fail) throw new Error('base64 failed (mock)'); return Buffer.from(bytes).toString('base64'); }, decode: s => Buffer.from(String(s), 'base64') } },
            view: { View: ViewAndroid, ViewGroup: Group, ViewStub, KeyEvent, MotionEvent, Gravity: { TOP: 48, LEFT: 3, CENTER: 17 }, WindowManager: { LayoutParams: class { constructor() { this.x = 0; this.y = 0; this.alpha = 1; this.gravity = 0; this.flags = 0; this.type = 2; } } }, WindowManagerGlobal: null },
            widget: { EditText, TextView, FrameLayout: { LayoutParams: class { constructor() { this.width = 0; this.height = 0; this.weight = 0; } } }, ScrollView, LinearLayout: Group },
            text: { TextUtils: { isEmpty: s => !s || String(s).length === 0 } },
            app: { Application: { ActivityLifecycleCallbacks: class { } } }
        },
        context: appContext,
        java: {
            lang: {
                System,
                Integer: { toHexString: n => (Number(n) >>> 0).toString(16) },
                Runnable,
                Class: { forName: () => { throw new Error('reflection disabled in mock'); } },
                Thread: { sleep: ms => sleep(ms) },
                String: { valueOf: v => String(v) }
            },
            io: { File: JFile, FileOutputStream: JFileOutputStream, FileInputStream: JFileInputStream, ByteArrayOutputStream: JByteArrayOutputStream, ByteArrayInputStream: JByteArrayInputStream },
            util: { Arrays: { toString: a => String(a) }, HashMap: class extends Map { put(k, v) { this.set(k, v); } } }
        },
        engines,
        win: winMock,
        global: {}
    };
    vm.createContext(context);
    (isApi ? apiScript : svcScript).runInContext(context, { timeout: 5000 });

    /* --- UI 队列 post（覆盖脚本内 post；真实 post 会 catch 并维护 pend） --- */
    function makePost() {
        return function (fn) {
            if (context.uiClosed) return;
            context.pend = (context.pend || 0) + 1;
            const wrapped = () => {
                try { fn(); } catch (e) { logs.push('ui: ' + e); } finally { context.pend = Math.max(0, (context.pend || 1) - 1); }
            };
            if (uiMode === 'queue') { enqueue(wrapped, 0, false); }
            else { const id = ++st.taskSeq; runUiTaskBody(id, wrapped); }
        };
    }

    if (!isApi) {
        context.win = winMock;
        context.post = makePost();
        context.sync = () => { };
        context.layout = () => { };
        context.scanActivities = () => ({ ok: true, list: [] });
        context.dropItemListeners = () => { };
        context.focusEditText = et => { focusLog.push(et); if (et) et.focused = true; };
        context.toast = () => { };
        const rawExec = context.exec;
        context.exec = function (o) { return withActive(env, () => rawExec(o)); };
    } else {
        context.toast = () => { };
        const rawHandle = context.handle;
        context.handle = function (name, args) { return withActive(env, () => rawHandle(name, args)); };
        const rawAsk = context.ask;
        context.ask = function (op, fields, ms) { return withActive(env, () => rawAsk(op, fields, ms)); };
    }

    /* --- API ↔ Service 进程内传输（走真实 ask 轮询 + 属性表） --- */
    if (isApi && opts.serviceEnv) {
        const svc = opts.serviceEnv;
        context.ensure = () => true;
        const rawSleep = context.sleep;
        context.sleep = function (ms) {
            rawSleep(ms);
            const reqKeys = Array.from(props.keys()).filter(k => k.indexOf('viewhost.req.') === 0);
            for (const key of reqKeys) {
                let req = null;
                try { req = JSON.parse(String(props.get(key) || '')); } catch (e) { continue; }
                if (!req || !req.op) continue;
                props.delete(key);
                env.requests.push(req);
                const svcO = {};
                for (const k in req) {
                    if (k === 'seq' || k === 'ts' || k === 'budgetMs' || k === 'sentMono' || k === 'deadline' || k === 'deadlineMono' || k === 'reqId') continue;
                    svcO[k] = req[k];
                }
                let res;
                try { res = svc.c.exec(svcO); } catch (e) { res = { err: String(e) }; }
                const out = { seq: req.seq, op: req.op, ok: !(res && res.err), ts: st.clockVal };
                if (res && res.err) out.err = String(res.err); else out.data = res ? res.data : null;
                props.set('viewhost.res.' + req.seq, JSON.stringify(out));
            }
        };
    }

    env.c = context;
    env.run = fn => withActive(env, fn);
    env.advance = ms => { st.clockVal += ms; };
    env.now = () => st.clockVal;
    env.tick = ms => sleep(ms);
    env.at = (fn, delayMs = 0) => {
        const task = { at: st.clockVal + delayMs, id: ++st.taskSeq, fn: null };
        task.fn = () => runUiTaskBody(task.id, fn);
        st.uiQ.push(task);
        return task;
    };
    env.nextUiTaskId = () => ++st.taskSeq;
    env.runUiTask = (fn) => { const id = ++st.taskSeq; runUiTaskBody(id, fn); };
    env.flushUi = () => flushDue(Infinity);
    env.props = props;
    return env;
}

/* ============================ 测试辅助 ============================ */
function mkActItem(file, id, extra = {}) {
    const a = extra.a || { id };
    if (!a.getWindow) a.getWindow = () => ({ getDecorView: () => new Group('ActDecor'), getAttributes: () => ({ alpha: 1 }) });
    const item = {
        a, kind: 'act', name: 'ScriptExecuteActivity', file,
        akey: id, seq: id, targetId: 'act-' + id,
        hosted: false, hosting: false, restoring: false, dead: false,
        v: new Group('LinearLayout'),
        ...extra
    };
    if (extra.a) { item.a = extra.a; if (!item.a.getWindow) item.a.getWindow = a.getWindow; }
    return item;
}
function mkWinItem(decor, extra = {}) {
    return {
        kind: 'win', a: null, decor, cv: decor ? decor.content : null, v: decor ? decor.content.getChildAt(0) : new Group('C'),
        name: 'W·' + (decor ? decor.getClass().getSimpleName() : 'DecorView'),
        targetId: 'win-' + (extra.id || 9), seq: extra.id || 9,
        hosted: false, hosting: false, restoring: false, dead: false,
        wrapOwned: false, hiddenBySelf: false, ...extra
    };
}
function mkPopup(id, opts = {}) {
    const content = new Group('ContentFrame');
    const child = opts.child || new Group(opts.childName || 'ComposeView');
    if (opts.withChild !== false) content.addView(child);
    const decor = new Group(opts.name || 'com.android.internal.policy.DecorView');
    decor.w = opts.w || 300; decor.h = opts.h || 200;
    decor.content = content; decor.child = child;
    decor.findViewById = rid => (rid === 12345 ? content : null);
    decor.equals = o => o === decor;
    decor.resId = opts.id || 0;
    decor.type = opts.type || 2038;
    decor.isActivityDecor = false;
    return decor;
}
function mkWinTable(decorList, paramsList) {
    return {
        views: { size: () => decorList.length, get: i => decorList[i] },
        params: { get: i => (paramsList && paramsList[i]) || { type: (decorList[i] && decorList[i].type) || 2038, flags: 0, x: 0, y: 0, alpha: 1, gravity: 0 } }
    };
}
function mkLargeView(w, h, name = 'FrameLayout') { const v = new Group(name); v.w = w; v.h = h; v.draw = function (c) { this.drawn = true; }; return v; }
function mkHostedServiceItem(view, extra = {}) {
    const it = mkActItem('/A.js', 1, { hosted: true, hostState: 'hosted', v: view, vw: view.w, vh: view.h, ...extra });
    return it;
}
function expectErr(r, re, label) {
    assert.ok(r && r.err, (label || '') + ' 应返回错误，实际: ' + JSON.stringify(r));
    if (re) assert.match(String(r.err), re, (label || '') + ' 错误信息应匹配 ' + re + '，实际: ' + String(r.err));
}
function expectHandleError(res, re, label) {
    assert.ok(res, (label || '') + ' handle 应有返回');
    assert.equal(res.isError, true, (label || '') + ' isError 应为 true，实际 text=' + String(res.text).slice(0, 200));
    assert.match(String(res.text), /^❌/, (label || '') + ' 文本应以 ❌ 开头');
    if (re) assert.match(String(res.text), re, (label || '') + ' 文本应匹配 ' + re + '，实际: ' + String(res.text).slice(0, 300));
}
function snapData(c, args) {
    const r = c.exec(Object.assign({ op: 'snap' }, args || {}));
    return r;
}
function mkSnapEnv(media, view) {
    const env = createEnv(false, { media });
    const v = view || mkLargeView(320, 240);
    env.c.reg = [mkHostedServiceItem(v)];
    env.c.cur = 0;
    env.c.winTable = () => mkWinTable([]);
    return env;
}

const tests = [];
const test = (name, fn) => tests.push({ name, fn });
const notes = [];

/* ============================================================
 * 冒烟：提取 + 环境 + 现有 API 形状
 * ============================================================ */
test('SMOKE: service extraction + mock env boots (state via exec)', () => {
    const env = createEnv(false);
    const r = env.c.exec({ op: 'state' });
    assert.equal(r.err, null);
    assert.equal(r.data.pid, 1234);
    assert.equal(r.data.hosted, 0);
    assert.deepEqual(Array.from(r.data.items), []);
});
test('SMOKE: api env boots and DEFS exposed', () => {
    const env = createEnv(true);
    const defs = env.c.DEFS;
    assert.equal(defs.length, 2);
    assert.equal(env.c.isTool('dev_vh'), true);
    assert.equal(env.c.isTool('dev_snap'), true);
});


/* ============================================================
 * T09 / C16：截图 — 原图与回图分离、并发隔离、失败阶段、预算降采样
 * ============================================================ */
function wiredEnvWithItems(items, opts = {}) {
    const media = opts.media || createMedia();
    const svc = createEnv(false, { media, uiMode: opts.svcUiMode || 'sync' });
    svc.c.reg = items;
    svc.c.cur = 0;
    svc.c.winTable = () => mkWinTable([]);
    const api = createEnv(true, { media, serviceEnv: svc });
    return { media, svc, api };
}
function wiredSnapEnv(view, opts = {}) {
    const v = view || mkLargeView(320, 240);
    return wiredEnvWithItems([mkHostedServiceItem(v, opts.extraItems || {})], opts);
}
function nodeBy(data, pred) { return (data.nodes || []).find(pred) || null; }
function filesUnder(media, prefix) { return Array.from(media.files.keys()).filter(k => k.indexOf(prefix) === 0); }
function fakeSnapEntry(media, p, w, h, format) {
    const entry = { w: w, h: h, format: format, content: 'content-' + w + 'x' + h + '-' + format };
    entry.bytes = Buffer.from(IMG_MAGIC + JSON.stringify(entry), 'utf8');
    media.putEntry(p, entry);
    return entry;
}
function apiWithSnapCall(media, data) {
    const api = createEnv(true, { media: media });
    api.c.call = () => ({ op: 'snap', ok: true, data: data });
    return api;
}

test('T09/C16: snap default format jpeg, explicit png, path suffix inference; data fields complete', () => {
    const { media, svc } = wiredSnapEnv(mkLargeView(320, 240));
    const rDef = svc.c.exec({ op: 'snap' });
    assert.equal(rDef.err, null, 'default snap should succeed: ' + rDef.err);
    assert.equal(rDef.data.format, 'jpeg', '无 format 且 path 非 .png 默认 JPEG');
    assert.match(rDef.data.path, /\.jpg$/, '默认临时/输出文件应为 .jpg');
    assert.equal(rDef.data.w, 320);
    assert.equal(rDef.data.h, 240);
    assert.ok(rDef.data.bytes > 0);
    assert.equal(media.entry(rDef.data.path).format, 'jpeg');
    const rPng = svc.c.exec({ op: 'snap', format: 'png' });
    assert.equal(rPng.err, null);
    assert.equal(rPng.data.format, 'png');
    assert.match(rPng.data.path, /\.png$/);
    assert.equal(media.entry(rPng.data.path).format, 'png');
    const rPathPng = svc.c.exec({ op: 'snap', path: '/out/shot.png' });
    assert.equal(rPathPng.err, null);
    assert.equal(rPathPng.data.path, '/out/shot.png');
    assert.equal(rPathPng.data.format, 'png');
    assert.equal(media.entry('/out/shot.png').format, 'png');
    const rPathJpg = svc.c.exec({ op: 'snap', path: '/out/shot.jpg' });
    assert.equal(rPathJpg.err, null);
    assert.equal(rPathJpg.data.path, '/out/shot.jpg');
    assert.equal(rPathJpg.data.format, 'jpeg');
    const rPathJpeg = svc.c.exec({ op: 'snap', path: '/out/fmt.png', format: 'jpeg' });
    assert.equal(rPathJpeg.err, null);
    assert.equal(rPathJpeg.data.format, 'jpeg');
    assert.equal(rPathJpeg.data.path, '/out/fmt.jpg', '显式 format 应替代扩展名而不是生成 .png.jpg');
});

test('T09/C16: per-request temp files; two interleaved clients never overwrite/delete each other', () => {
    const media = createMedia();
    const vA = mkLargeView(320, 240), vB = mkLargeView(640, 480);
    const items = [
        mkActItem('/A.js', 1, { name: 'A界面', targetId: 'act-A', hosted: true, hostState: 'hosted', v: vA, vw: 320, vh: 240 }),
        mkActItem('/B.js', 2, { name: 'B界面', targetId: 'act-B', hosted: true, hostState: 'hosted', v: vB, vw: 640, vh: 480 })
    ];
    const { svc, api } = wiredEnvWithItems(items, { media });
    const api2 = createEnv(true, { media: media, serviceEnv: svc });
    /* 服务端：不带 path 的两次截图必须落到不同临时文件 */
    const sA = svc.c.exec({ op: 'snap', name: 'A界面' });
    const sB = svc.c.exec({ op: 'snap', name: 'B界面' });
    assert.equal(sA.err, null); assert.equal(sB.err, null);
    assert.notEqual(sA.data.path, sB.data.path, '每请求独立临时文件，不得共用 hosted.jpg');
    assert.equal(media.entry(sA.data.path).w, 320);
    assert.equal(media.entry(sB.data.path).w, 640);
    assert.ok(media.exists(sA.data.path) && media.exists(sB.data.path));
    /* 客户端 A 留图（keep:true），客户端 B 交错截另一项且不保留 */
    const rA = api.c.handle('dev_snap', { name: 'A界面', keep: true });
    assert.equal(rA.isError, undefined);
    assert.ok(rA.image, 'A 应回图');
    const mPath = /原图已保留: (\S+)/.exec(String(rA.text));
    assert.ok(mPath, 'A 文本应带保留路径: ' + String(rA.text).slice(0, 160));
    const pathA = mPath[1];
    assert.equal(media.entry(pathA).w, 320);
    assert.notEqual(pathA, sA.data.path, '新请求应生成新的独立临时文件');
    const rB = api2.c.handle('dev_snap', { name: 'B界面' });
    assert.equal(rB.isError, undefined);
    assert.ok(rB.image, 'B 应回图');
    assert.match(String(rB.text), /原图未落盘/);
    assert.ok(media.exists(pathA), 'B 的清理不得删掉 A 保留的原图');
    assert.equal(media.entry(pathA).w, 320, 'A 的文件内容不得被 B 覆盖');
    assert.equal(media.ctl.removed.indexOf(pathA), -1, 'B 只清理自己的临时图');
    const removedB = media.ctl.removed[media.ctl.removed.length - 1];
    assert.ok(removedB && removedB !== pathA && !media.exists(removedB));
    /* A 再截一次不应删除自己上一次保留的文件 */
    const rA2 = api.c.handle('dev_snap', { name: 'A界面', keep: true });
    assert.ok(rA2.image);
    assert.ok(media.exists(pathA), '后续请求不得删除此前保留文件');
    const mPath2 = /原图已保留: (\S+)/.exec(String(rA2.text));
    assert.ok(mPath2 && mPath2[1] !== pathA, '每次请求路径必须不同');
});

test('T09/C16: MCP keep/path semantics (default cleanup, keep:true, path keeps, explicit format)', () => {
    const { media, svc, api } = wiredSnapEnv(mkLargeView(320, 240));
    const r1 = api.c.handle('dev_snap', {});
    assert.ok(r1.image); assert.equal(r1.mime, 'image/jpeg');
    assert.match(String(r1.text), /未落盘/);
    assert.equal(media.ctl.removed.length, 1, '默认不保留原图，应清理本次临时图');
    assert.equal(filesUnder(media, '/sdcard/AjMcp/hosted_').length, 0);
    const r2 = api.c.handle('dev_snap', { keep: true });
    assert.ok(r2.image); assert.equal(r2.mime, 'image/jpeg');
    assert.match(String(r2.text), /原图已保留/);
    assert.equal(filesUnder(media, '/sdcard/AjMcp/hosted_').length, 1, 'keep:true 应保留原图');
    const r3 = api.c.handle('dev_snap', { path: '/out/keep.png' });
    assert.ok(r3.image); assert.equal(r3.mime, 'image/png');
    assert.match(String(r3.text), /原图已保留: \/out\/keep\.png/);
    assert.ok(media.exists('/out/keep.png'));
    assert.equal(media.entry('/out/keep.png').format, 'png');
    const r4 = api.c.handle('dev_snap', { format: 'png' });
    assert.ok(r4.image); assert.equal(r4.mime, 'image/png');
    assert.match(String(r4.text), /png/);
    const r5 = api.c.handle('dev_vh', { op: 'snap', path: '/out/vh.jpg', format: 'jpeg' });
    assert.ok(r5.image); assert.equal(r5.mime, 'image/jpeg');
    assert.match(String(r5.text), /原图已保留: \/out\/vh\.jpg/);
    assert.ok(media.exists('/out/vh.jpg'));
    /* 直接 API 显式 format 与 MCP 一致 */
    const direct = svc.c.exec({ op: 'snap', format: 'png' });
    assert.equal(direct.err, null);
    assert.equal(direct.data.format, 'png');
});

test('T09/C16: service failure stages — compress throw/false, write fail, bitmap alloc fail; temp cleaned & bitmap recycled', () => {
    const cases = [
        { name: 'compress throw', setup: m => { m.ctl.compressMode = 'throw'; }, re: /截图压缩失败/ },
        { name: 'compress false', setup: m => { m.ctl.compressMode = 'false'; }, re: /截图压缩失败/ },
        { name: 'write fail', setup: m => { m.ctl.writeFail = true; }, re: /写文件失败/ },
        { name: 'bitmap alloc fail', setup: m => { m.ctl.createBitmapFail = true; }, re: /截图位图分配失败|截图失败/ }
    ];
    for (const cs of cases) {
        const media = createMedia();
        cs.setup(media);
        const { svc } = wiredSnapEnv(mkLargeView(320, 240), { media: media });
        const r = svc.c.exec({ op: 'snap' });
        expectErr(r, cs.re, cs.name);
        assert.equal(r.data, null, cs.name + ' 失败时不得返回 data');
        assert.equal(filesUnder(media, '/sdcard/AjMcp/hosted_').length, 0, cs.name + ' 不得留下半成品/临时文件');
        assert.equal(media.ctl.live.size, 0, cs.name + ' 异常路径必须回收位图');
    }
});

test('T09/C16: MCP failure stages — decode, read, retransmit, and service error propagation; no fake success', () => {
    /* 解码失败（要求缩放必然解码；keep:false 清理自己的临时图，keep:true 保留） */
    {
        const media = createMedia();
        media.ctl.decodeFail = true;
        const { api } = wiredSnapEnv(mkLargeView(320, 240), { media: media });
        const r = api.c.handle('dev_snap', {});
        expectHandleError(r, /解码失败/, 'decode fail');
        assert.equal(r.image, undefined, '解码失败不得回图');
        assert.equal(media.ctl.removed.length, 1, 'keep:false 失败后也应只清理本次临时图');
        const rKeep = api.c.handle('dev_snap', { keep: true });
        expectHandleError(rKeep, /解码失败/, 'decode fail keep');
        assert.equal(filesUnder(media, '/sdcard/AjMcp/hosted_').length, 1, 'keep:true 失败时保留原图供排查');
    }
    /* 读取失败：服务返回了不存在的文件路径 */
    {
        const media = createMedia();
        const api = apiWithSnapCall(media, { path: '/out/ghost.jpg', w: 100, h: 100, format: 'jpeg', bytes: 10 });
        const r = api.c.handle('dev_snap', {});
        expectHandleError(r, /读取失败/, 'read fail');
        assert.equal(r.image, undefined);
    }
    /* 回传失败：base64 编码抛错 */
    {
        const media = createMedia();
        media.ctl.base64Fail = true;
        const { api } = wiredSnapEnv(mkLargeView(320, 240), { media: media });
        const r = api.c.handle('dev_snap', {});
        expectHandleError(r, /回传失败/, 'retransmit fail');
        assert.equal(r.image, undefined);
        assert.equal(media.ctl.removed.length, 1, '回传失败后应清理本次临时图');
    }
    /* 服务端失败经 MCP 传递：压缩失败 / 写文件失败 */
    {
        const media = createMedia();
        media.ctl.compressMode = 'throw';
        const { api } = wiredSnapEnv(mkLargeView(320, 240), { media: media });
        const r = api.c.handle('dev_vh', { op: 'snap' });
        expectHandleError(r, /截图压缩失败/, 'mcp compress fail');
        assert.equal(r.image, undefined);
        assert.equal(filesUnder(media, '/sdcard/AjMcp/hosted_').length, 0);
    }
    {
        const media = createMedia();
        media.ctl.writeFail = true;
        const { api } = wiredSnapEnv(mkLargeView(320, 240), { media: media });
        const r = api.c.handle('dev_snap', {});
        expectHandleError(r, /写文件失败/, 'mcp write fail');
        assert.equal(r.image, undefined);
    }
});

test('T09/C16: pending/no-image must never report success', () => {
    /* 服务端：未挂载 / hosting / 未布局 */
    {
        const media = createMedia();
        const svc = createEnv(false, { media: media });
        svc.c.winTable = () => mkWinTable([]);
        const hosting = mkActItem('/A.js', 1, { hosted: false, hosting: true, hostState: 'hosting', v: mkLargeView(100, 100) });
        svc.c.reg = [hosting]; svc.c.cur = 0;
        const r1 = svc.c.exec({ op: 'snap' });
        assert.ok(r1.err, 'hosting 项不得截图成功');
        assert.equal(r1.data, null);
        const zero = mkActItem('/B.js', 2, { hosted: true, hostState: 'hosted', v: mkLargeView(0, 0), vw: 0, vh: 0 });
        svc.c.reg = [zero]; svc.c.cur = 0;
        const r2 = svc.c.exec({ op: 'snap' });
        expectErr(r2, /截图尺寸读取失败|还没布局/, 'zero-size view');
    }
    /* MCP：服务回包 pending 或没有 path */
    {
        const media = createMedia();
        const api = apiWithSnapCall(media, { pending: true });
        const r = api.c.handle('dev_snap', {});
        expectHandleError(r, /未返回截图文件|回传失败/, 'pending no path');
        assert.equal(r.image, undefined);
    }
    {
        const media = createMedia();
        const api = apiWithSnapCall(media, { path: '/out/zero.jpg', w: 10, h: 10, format: 'jpeg', bytes: 0 });
        media.putEntry('/out/zero.jpg', { bytes: Buffer.alloc(0), text: true });
        const r = api.c.handle('dev_snap', {});
        expectHandleError(r, /解码失败|读取失败/, 'empty/corrupt file');
        assert.equal(r.image, undefined);
    }
});

test('T09: pixel/memory budget & downsampling (1080x20000 controlled sample, maxPixels/memMb overrides)', () => {
    /* 默认预算：24M 像素 / 96MB，不强制 OOM；只检查实际分配与预算一致 */
    {
        const media = createMedia();
        const { svc } = wiredSnapEnv(mkLargeView(1080, 20000), { media: media });
        const r = svc.c.exec({ op: 'snap' });
        assert.equal(r.err, null, '1080x20000 应能在默认预算下受控完成: ' + r.err);
        assert.equal(r.data.budgetMb, 96);
        assert.equal(r.data.maxPixels, 24000000);
        const made = media.ctl.created[media.ctl.created.length - 1];
        assert.ok(made, '应记录到位图分配');
        assert.ok(made.w * made.h <= 24000000, '分配像素不得超过像素预算: ' + made.w + 'x' + made.h);
        assert.ok(made.w * made.h * 4 <= 96 * 1024 * 1024, '分配字节不得超过内存预算');
        assert.equal(made.w, r.data.w); assert.equal(made.h, r.data.h);
        if (r.data.downscaled) {
            assert.equal(r.data.origW, 1080); assert.equal(r.data.origH, 20000);
        } else {
            assert.equal(r.data.w, 1080); assert.equal(r.data.h, 20000);
        }
        assert.equal(media.ctl.live.size, 0, '截图位图必须回收');
    }
    /* 参数覆盖：maxPixels=1M → 1080x20000 必须降采样 */
    {
        const media = createMedia();
        const { svc } = wiredSnapEnv(mkLargeView(1080, 20000), { media: media });
        const r = svc.c.exec({ op: 'snap', maxPixels: 1000000 });
        assert.equal(r.err, null);
        assert.ok(r.data.downscaled > 0, '超 maxPixels 必须降采样');
        assert.equal(r.data.origW, 1080); assert.equal(r.data.origH, 20000);
        const made = media.ctl.created[media.ctl.created.length - 1];
        assert.ok(made.w * made.h <= 1000000, '降采样后像素 <= maxPixels: ' + made.w + 'x' + made.h);
        assert.equal(r.data.w, made.w); assert.equal(r.data.h, made.h);
        assert.ok(media.exists(r.data.path));
        assert.equal(media.ctl.live.size, 0);
    }
    /* 系统属性覆盖：viewhost.snap.memMb=10 → 1080x20000 必须降采样到 <=10MB */
    {
        const media = createMedia();
        const { svc } = wiredSnapEnv(mkLargeView(1080, 20000), { media: media });
        svc.c.props.set('viewhost.snap.memMb', '10');
        const r = svc.c.exec({ op: 'snap' });
        assert.equal(r.err, null);
        assert.equal(r.data.budgetMb, 10);
        assert.ok(r.data.downscaled > 0, '超内存预算必须降采样');
        const made = media.ctl.created[media.ctl.created.length - 1];
        assert.ok(made.w * made.h * 4 <= 10 * 1024 * 1024, '降采样后字节 <= 10MB: ' + (made.w * made.h * 4));
    }
    /* 非法预算参数 */
    {
        const { svc } = wiredSnapEnv(mkLargeView(100, 100));
        expectErr(svc.c.exec({ op: 'snap', maxPixels: 0 }), /maxPixels/, 'maxPixels=0');
        expectErr(svc.c.exec({ op: 'snap', maxPixels: -5 }), /maxPixels/, 'maxPixels<0');
        expectErr(svc.c.exec({ op: 'snap', memBudgetMb: 0 }), /memBudgetMb/, 'memBudgetMb=0');
        expectErr(svc.c.exec({ op: 'snap', memBudgetMb: -1 }), /memBudgetMb/, 'memBudgetMb<0');
    }
});

test('T09: API avoids full-resolution decode when resizing (maxWidth) [避免全解码后缩小]', () => {
    const media = createMedia();
    fakeSnapEntry(media, '/out/huge.jpg', 1080, 20000, 'jpeg');
    const api = apiWithSnapCall(media, { path: '/out/huge.jpg', w: 1080, h: 20000, format: 'jpeg', bytes: 100 });
    const r = api.c.handle('dev_snap', { maxWidth: 540, keep: true });
    assert.equal(r.isError, undefined, '应成功回图: ' + String(r.text).slice(0, 200));
    assert.ok(r.image);
    assert.equal(r.mime, 'image/jpeg');
    assert.match(String(r.text), /回图 540x10000/);
    /* 不允许「全尺寸解码后再缩小」：每次解码必须要么 inJustDecodeBounds，要么 inSampleSize > 1 */
    const fullDecodes = media.ctl.decodeLog.filter(d => !d.inJustDecodeBounds && !(d.inSampleSize > 1));
    assert.equal(fullDecodes.length, 0, 'API 不得先全解码 1080x20000 再缩小（当前未用 bounds/inSampleSize）: ' + JSON.stringify(media.ctl.decodeLog));
    /* 若实现采用 bounds + 采样：应能看到 bounds 探测 */
    assert.ok(media.ctl.decodeLog.some(d => d.inJustDecodeBounds || (d.inSampleSize > 1)), '应使用 bounds/采样控制内存');
});

test('T09: API reuses original encoding when no resize/format conversion is needed [可复用原编码时不重复解码]', () => {
    const media = createMedia();
    const entry = fakeSnapEntry(media, '/out/small.jpg', 300, 200, 'jpeg');
    const api = apiWithSnapCall(media, { path: '/out/small.jpg', w: 300, h: 200, format: 'jpeg', bytes: entry.bytes.length });
    const r = api.c.handle('dev_snap', { format: 'jpeg', keep: true });
    assert.equal(r.isError, undefined, '应成功回图: ' + String(r.text).slice(0, 200));
    assert.ok(r.image);
    assert.equal(r.mime, 'image/jpeg');
    assert.equal(media.ctl.decodeLog.length, 0, 'JPEG 原图直接回传即可，不应重复解码: ' + JSON.stringify(media.ctl.decodeLog));
    assert.equal(r.image, entry.bytes.toString('base64'), '未缩放/未换格式时应直接复用原文件编码');
});

/* ============================================================
 * T10 / X11：滚动坐标、可见命中、离屏显式、缩放/遮挡
 * ============================================================ */
function mkScrollItem(root, extra = {}) {
    return mkActItem('/S.js', 1, Object.assign({ hosted: true, hostState: 'hosted', v: root, vw: root.w, vh: root.h }, extra));
}
function mkScrollTree(scrollY) {
    const root = new ScrollView('android.widget.ScrollView');
    root.w = 300; root.h = 200; root.scrollY = scrollY; root.vis = 0;
    const content = new Group('ContentFrame');
    content.left = 0; content.top = 0; content.w = 300; content.h = 2000; content.vis = 0;
    const edit = new EditText('search_box', '');
    edit.left = 40; edit.top = 950; edit.w = 200; edit.h = 100; edit.vis = 0;
    content.addView(edit);
    root.addView(content);
    root.edit = edit; root.content = content;
    return root;
}
function mkTapEnv(root) {
    const env = createEnv(false);
    env.c.reg = [mkScrollItem(root)];
    env.c.cur = 0;
    env.c.winTable = () => mkWinTable([]);
    installRouter(root);
    return env;
}

test('T10: viewport h=200, top=950, scrollY=900 reports y=50 and tap/editAt hit the same EditText', () => {
    const root = mkScrollTree(900);
    const env = mkTapEnv(root);
    const edit = root.edit;
    const q = env.c.exec({ op: 'query' });
    assert.equal(q.err, null);
    const node = nodeBy(q.data, n => n.cls === 'EditText');
    assert.ok(node, 'query 应包含 EditText');
    assert.equal(node.y, 50, 'scrollY=900 时内容坐标 950 应报告视口坐标 50');
    assert.equal(node.x, 40);
    assert.equal(node.cy, 100);
    assert.equal(node.vis, true);
    /* editAt 与 nodePos 同一套坐标：50..150 命中，950 不命中 */
    assert.equal(env.c.editAt(root, node.cx, node.cy), edit, 'editAt 在报告坐标处应命中同一输入框');
    assert.equal(env.c.editAt(root, node.cx, 950), null, '不能仍按未滚动坐标命中');
    /* 坐标 tap 用 query 报告的坐标，实际命中同一输入框并回读焦点 */
    const r = env.c.exec({ op: 'tap', x: node.cx, y: node.cy });
    assert.equal(r.err, null, '按报告坐标 tap 不应越界/失败: ' + r.err);
    assert.equal(edit.downCount, 1, 'EditText 应收到 DOWN');
    assert.equal(edit.upCount, 1, 'EditText 应收到 UP');
    assert.equal(edit.touchLog.length, 2);
    assert.ok(env.focusLog.indexOf(edit) >= 0, '点击后应回读焦点到该输入框');
    assert.equal(env.focusLog.length, 1);
    assert.equal(r.data.hit, 'EditText');
});

test('T10: scroll table 0/150/900 — node y and editAt agree at every offset', () => {
    for (const pair of [[0, 950], [150, 800], [900, 50]]) {
        const sy = pair[0], expectedY = pair[1];
        const root = mkScrollTree(sy);
        const env = mkTapEnv(root);
        const q = env.c.exec({ op: 'query' });
        const node = nodeBy(q.data, n => n.cls === 'EditText');
        assert.ok(node);
        assert.equal(node.y, expectedY, 'scrollY=' + sy + ' 应报告 y=' + expectedY);
        assert.equal(env.c.editAt(root, node.cx, node.cy), root.edit, 'editAt 在 y=' + node.cy + ' 应命中');
        assert.equal(env.c.editAt(root, node.cx, expectedY === 50 ? 950 : expectedY + 900), null, '错误偏移不得命中');
    }
});

test('T10: horizontal scroll coordinates (left=500, scrollX=400 → x=100) and tap hits', () => {
    const root = new ScrollView('android.widget.HorizontalScrollView');
    root.w = 200; root.h = 100; root.scrollX = 400; root.vis = 0;
    const content = new Group('ContentFrame'); content.w = 2000; content.h = 100; content.vis = 0;
    const btn = new TextView('横滚按钮');
    btn.left = 500; btn.top = 10; btn.w = 100; btn.h = 40; btn.vis = 0; btn.clickable = true;
    content.addView(btn); root.addView(content);
    const env = mkTapEnv(root);
    const q = env.c.exec({ op: 'query' });
    const node = nodeBy(q.data, n => n.text === '横滚按钮');
    assert.ok(node, 'query 应包含横滚按钮');
    assert.equal(node.x, 100, 'left=500 - scrollX=400 → x=100');
    assert.equal(node.y, 10);
    assert.equal(node.cx, 150);
    const r = env.c.exec({ op: 'tap', x: node.cx, y: 30 });
    assert.equal(r.err, null, '按报告坐标 tap 不应越界: ' + r.err);
    assert.equal(btn.downCount, 1, '应实际命中横滚按钮');
    assert.equal(btn.upCount, 1);
});

test('T10: nested vertical scroll reports inner y=200 and target y=250; tap hits target', () => {
    const outer = new ScrollView('android.widget.ScrollView');
    outer.w = 400; outer.h = 300; outer.scrollY = 500; outer.vis = 0;
    const contentA = new Group('OuterContent'); contentA.w = 400; contentA.h = 1500; contentA.vis = 0;
    const inner = new ScrollView('android.widget.ScrollView');
    inner.left = 0; inner.top = 700; inner.w = 300; inner.h = 150; inner.scrollY = 100; inner.vis = 0; inner.resId = 101;
    const contentB = new Group('InnerContent'); contentB.w = 300; contentB.h = 600; contentB.vis = 0;
    const target = new TextView('深层目标');
    target.left = 20; target.top = 150; target.w = 120; target.h = 40; target.vis = 0; target.clickable = true;
    contentB.addView(target); inner.addView(contentB); contentA.addView(inner); outer.addView(contentA);
    const env = mkTapEnv(outer);
    const q = env.c.exec({ op: 'query' });
    assert.equal(q.err, null);
    const innerNode = nodeBy(q.data, n => n.id === 'res_101');
    assert.ok(innerNode, 'query 应包含内层 ScrollView');
    assert.equal(innerNode.y, 200, '内层自身 y = 700 - 500(外层滚动) = 200，自身 scroll 只影响子内容');
    const tNode = nodeBy(q.data, n => n.text === '深层目标');
    assert.ok(tNode, 'query 应包含深层目标');
    assert.equal(tNode.x, 20);
    assert.equal(tNode.y, 250, '多级滚动：700 - 500 + 150 - 100 = 250');
    const r = env.c.exec({ op: 'tap', x: tNode.cx, y: tNode.cy });
    assert.equal(r.err, null, '按报告坐标 tap 不应越界: ' + r.err);
    assert.equal(target.downCount, 1, '应实际命中深层目标');
    assert.equal(target.upCount, 1);
});

test('T10/X11: hidden exact same-text must not steal click from visible clickable substring', () => {
    const root = new Group('Root'); root.w = 300; root.h = 200; root.vis = 0;
    const visibleSub = new TextView('提交订单'); visibleSub.left = 0; visibleSub.top = 60; visibleSub.w = 120; visibleSub.h = 40; visibleSub.vis = 0; visibleSub.clickable = true;
    const hiddenExact = new TextView('提交'); hiddenExact.left = 0; hiddenExact.top = 0; hiddenExact.w = 120; hiddenExact.h = 40; hiddenExact.vis = 8; hiddenExact.clickable = true;
    root.addView(visibleSub); root.addView(hiddenExact);
    const env = mkTapEnv(root);
    const r = env.c.exec({ op: 'tap', text: '提交' });
    assert.equal(r.err, null, '应点中可见目标: ' + r.err);
    assert.equal(visibleSub.downCount, 1, '可见可点击子串应被点中');
    assert.equal(hiddenExact.downCount || 0, 0, '隐藏的精确同文项不得抢点击');
    assert.equal(r.data.hit, '提交订单');
    assert.equal(r.data.offscreen, false);
});

test('T10/X11: hidden-only match rejected by default; explicit offscreen option targets it (aliases too)', () => {
    const root = new Group('Root'); root.w = 300; root.h = 200; root.vis = 0;
    const hidden = new TextView('仅隐藏按钮'); hidden.left = 0; hidden.top = 0; hidden.w = 120; hidden.h = 40; hidden.vis = 8; hidden.clickable = true;
    const other = new TextView('其他'); other.left = 0; other.top = 80; other.w = 120; other.h = 40; other.vis = 0; other.clickable = true;
    root.addView(hidden); root.addView(other);
    const env = mkTapEnv(root);
    const r0 = env.c.exec({ op: 'tap', text: '仅隐藏按钮' });
    expectErr(r0, /隐藏\/离屏|offscreen\s*:\s*true/, 'hidden only default');
    assert.equal(hidden.downCount || 0, 0, '默认不得点击隐藏项');
    assert.equal(other.downCount || 0, 0);
    for (const key of ['offscreen', 'allowOffscreen', 'includeHidden']) {
        hidden.downCount = 0; hidden.upCount = 0; hidden.touchLog.length = 0;
        const args = { op: 'tap', text: '仅隐藏按钮' };
        args[key] = true;
        const r = env.c.exec(args);
        assert.equal(r.err, null, key + ' 显式离屏应可点中: ' + r.err);
        assert.equal(hidden.downCount, 1, key + ' 应命中隐藏项');
        assert.equal(r.data.offscreen, true);
        assert.equal(r.data.allowOffscreen, true);
    }
});

test('T10: occluded (not actually visible) exact match does not steal click; clipping/offscreen explicit', () => {
    /* 遮挡：精确同文但 getGlobalVisibleRect=false，不得压过可见子串 */
    const root = new Group('Root'); root.w = 300; root.h = 200; root.vis = 0;
    const occluded = new TextView('保存'); occluded.left = 0; occluded.top = 0; occluded.w = 100; occluded.h = 40; occluded.vis = 0; occluded.clickable = true; occluded.visibleRect = false;
    const visibleSub = new TextView('保存草稿'); visibleSub.left = 0; visibleSub.top = 60; visibleSub.w = 120; visibleSub.h = 40; visibleSub.vis = 0; visibleSub.clickable = true;
    root.addView(occluded); root.addView(visibleSub);
    const env = mkTapEnv(root);
    const r = env.c.exec({ op: 'tap', text: '保存' });
    assert.equal(r.err, null);
    assert.equal(visibleSub.downCount, 1, '被遮挡/不可见的精确项不得抢点击');
    assert.equal(occluded.downCount || 0, 0);
    assert.equal(r.data.hit, '保存草稿');
    /* 离屏坐标需显式：越界坐标默认拒绝，offscreen:true 放行并实际派发 */
    const v = new Group('Root2'); v.w = 200; v.h = 100; v.vis = 0;
    const env2 = mkTapEnv(v);
    const rBad = env2.c.exec({ op: 'tap', x: 250, y: 50 });
    expectErr(rBad, /越界/, 'out-of-bounds default');
    assert.equal(v.downCount || 0, 0);
    const rOff = env2.c.exec({ op: 'tap', x: 250, y: 50, offscreen: true });
    assert.equal(rOff.err, null, '显式 offscreen 应放行离屏坐标: ' + rOff.err);
    assert.equal(v.downCount, 1, '离屏坐标应实际派发');
});

test('T10: ancestor scale transform coordinates [缩放]', () => {
    const root = new Group('Root'); root.w = 500; root.h = 500; root.vis = 0;
    const scaled = new Group('ScaledParent');
    scaled.left = 100; scaled.top = 100; scaled.w = 200; scaled.h = 200; scaled.vis = 0;
    scaled.scaleX = 0.5; scaled.scaleY = 0.5; scaled.pivotX = 0; scaled.pivotY = 0;
    const target = new TextView('缩放目标');
    target.left = 100; target.top = 40; target.w = 100; target.h = 40; target.vis = 0; target.clickable = true;
    scaled.addView(target); root.addView(scaled);
    const env = mkTapEnv(root);
    const q = env.c.exec({ op: 'query' });
    const node = nodeBy(q.data, n => n.text === '缩放目标');
    assert.ok(node, 'query 应包含缩放目标');
    assert.equal(node.x, 150, '父级 left=100 + 子 left=100*0.5 = 150');
    assert.equal(node.y, 120, '父级 top=100 + 子 top=40*0.5 = 120');
    notes.push('T10 缩放后的命中/点击：需 Rhino 离屏在真实 View 上核对 getGlobalVisibleRect 与坐标变换；本套件只校验报告坐标。');
});


/* ============================================================
 * T11：手势按帧执行、派发/消费反馈、取消与异常收尾
 * ============================================================ */
function mkTouchEnv(view, opts = {}) {
    const env = createEnv(false, { uiMode: opts.uiMode || 'queue', media: opts.media });
    env.c.reg = [mkActItem('/T.js', 1, { hosted: true, hostState: 'hosted', v: view, vw: view.w, vh: view.h })];
    env.c.cur = 0;
    env.c.winTable = () => mkWinTable([]);
    return env;
}
function mkSwipeView() {
    const view = new Group('ScrollView'); view.w = 300; view.h = 400; view.vis = 0;
    view.scrollSamples = [];
    view.dispatchTouchEvent = function (e) {
        this.touchLog.push(e);
        const a = e.getAction();
        if (a === 0) { this.downCount = (this.downCount || 0) + 1; this.downY = e.getY(); }
        else if (a === 2) {
            this.moveCount = (this.moveCount || 0) + 1;
            this.scrollY = Math.max(0, Math.round(this.downY - e.getY()));
            this.scrollSamples.push(this.scrollY);
        } else if (a === 1) { this.upCount = (this.upCount || 0) + 1; }
        else if (a === 3) { this.cancelCount = (this.cancelCount || 0) + 1; }
        return true;
    };
    return view;
}

test('T11: swipe dispatches per-frame over real time (not all MOVEs in one UI task), keeps downTime, updates scroll', () => {
    const view = mkSwipeView();
    const env = mkTouchEnv(view, { uiMode: 'queue' });
    let hbOn = true;
    const hbs = [];
    function beat() {
        if (!hbOn) return;
        hbs.push({ clock: env.now() });
        env.at(beat, 10);
    }
    env.at(beat, 5);
    const r = env.c.exec({ op: 'swipe', x1: 100, y1: 300, x2: 100, y2: 100 });
    hbOn = false;
    env.flushUi();
    assert.equal(r.err, null, 'swipe 应成功: ' + r.err);
    const evs = view.touchLog;
    const actions = evs.map(e => e.getAction());
    assert.equal(actions[0], 0, '首事件应为 ACTION_DOWN');
    assert.equal(actions[actions.length - 1], 1, '末事件应为 ACTION_UP');
    const moves = evs.slice(1, -1);
    assert.ok(moves.length >= 10, '应有足够中间帧，实际 ' + moves.length);
    assert.ok(moves.every(e => e.getAction() === 2), '中间帧必须全是 ACTION_MOVE');
    const down = evs[0], up = evs[evs.length - 1];
    /* downTime 全程保持首帧；eventTime 随真实时间推进 */
    assert.equal(down.getEventTime(), down.getDownTime());
    for (const e of evs) assert.equal(e.getDownTime(), down.getDownTime(), '所有事件必须保持同一 downTime');
    for (let i = 1; i < moves.length; i++) {
        assert.ok(moves[i].getEventTime() >= moves[i - 1].getEventTime(), 'eventTime 必须单调不减');
        assert.ok(moves[i].getY() < moves[i - 1].getY(), '垂直上滑 y 应逐步递减: ' + moves[i - 1].getY() + ' -> ' + moves[i].getY());
    }
    assert.ok(up.getEventTime() >= moves[moves.length - 1].getEventTime());
    /* 实际派发时间与 UI 任务分布：不能在一个 UI 任务里瞬发全部 MOVE */
    const moveTaskIds = new Set(moves.map(e => e._taskId));
    assert.ok(moveTaskIds.size >= 3, 'MOVE 必须跨多个 UI 任务按帧派发，实际任务数=' + moveTaskIds.size);
    assert.ok(moves[moves.length - 1]._clock - down._clock >= 150, '真实派发时间跨度应接近 260ms，实际 ' + (moves[moves.length - 1]._clock - down._clock) + 'ms');
    assert.ok(up._clock - down._clock >= 150, 'DOWN→UP 真实时间跨度不足: ' + (up._clock - down._clock) + 'ms');
    /* 不阻塞 UI：帧间心跳任务应能执行 */
    const between = hbs.filter(h => h.clock > down._clock + 5 && h.clock < up._clock - 5).length;
    assert.ok(between >= 2, 'UI 线程在帧间应能执行其他任务（不阻塞 UI），实际心跳 ' + between + ' 次');
    /* 最终滚动位置与中间帧 */
    assert.equal(view.scrollY, 200, '上滑 200px 后滚动位置应为 200');
    assert.equal(view.scrollSamples.length, moves.length, '每个 MOVE 应驱动滚动更新');
    assert.equal(view.scrollSamples[view.scrollSamples.length - 1], 200);
    assert.ok(new Set(view.scrollSamples).size >= 5, '中间滚动位置应逐步变化');
    /* 回包：区分 dispatched/consumed/frames/durationMs */
    assert.equal(r.data.ok, 1);
    assert.equal(r.data.dispatched, true);
    assert.equal(r.data.consumed, true);
    assert.ok(r.data.frames >= 10, '回包应报告实际帧数，实际 ' + r.data.frames);
    assert.ok(r.data.durationMs >= 150, '回包应报告真实耗时，实际 ' + r.data.durationMs);
    /* 事件回收 */
    assert.ok(evs.every(e => e.recycled === true), '所有派发事件必须 recycle');
});

test('T11: swipe dispatch exception/cancel cleans up with ACTION_CANCEL, recycles events, returns error', () => {
    function mkErrView(mode) {
        const view = new Group('V'); view.w = 300; view.h = 400; view.vis = 0;
        view.dispatchTouchEvent = function (e) {
            this.touchLog.push(e);
            const a = e.getAction();
            if (a === 0) this.downCount = (this.downCount || 0) + 1;
            if (a === 1) this.upCount = (this.upCount || 0) + 1;
            if (a === 2) this.moveCount = (this.moveCount || 0) + 1;
            if (a === 3) this.cancelCount = (this.cancelCount || 0) + 1;
            if (mode === 'down' && a === 0) throw new Error('down boom');
            if (mode === 'move' && a === 2 && !this._threw) { this._threw = true; throw new Error('move boom'); }
            if (mode === 'up' && a === 1) throw new Error('up boom');
            return true;
        };
        return view;
    }
    /* MOVE 抛错：已 DOWN → 补 CANCEL、无 UP、报错、全部回收 */
    {
        const view = mkErrView('move');
        const env = mkTouchEnv(view);
        const r = env.c.exec({ op: 'swipe', x1: 100, y1: 300, x2: 100, y2: 100 });
        assert.ok(r.err && /move boom/.test(r.err), '滑动手势异常必须返回错误: ' + r.err);
        assert.equal(r.data, null);
        const acts = view.touchLog.map(e => e.getAction());
        assert.equal(acts[0], 0);
        assert.ok((view.cancelCount || 0) >= 1, '已发 DOWN 后异常必须补 ACTION_CANCEL: ' + acts.join(','));
        assert.equal(view.upCount || 0, 0, '异常后不得补发正常 UP');
        assert.equal(acts[acts.length - 1], 3, '最后一个事件应为 ACTION_CANCEL');
        assert.ok(view.touchLog.every(e => e.recycled === true), '异常路径全部事件必须 recycle');
    }
    /* UP 抛错：DOWN/MOVE 后异常 → 补 CANCEL、报错、回收 */
    {
        const view = mkErrView('up');
        const env = mkTouchEnv(view);
        const r = env.c.exec({ op: 'swipe', x1: 100, y1: 300, x2: 100, y2: 100 });
        assert.ok(r.err && /up boom/.test(r.err), 'UP 派发异常必须返回错误: ' + r.err);
        assert.equal(r.data, null);
        assert.equal(view.upCount, 1, 'UP 已被派发（抛错发生在派发中）');
        assert.ok((view.cancelCount || 0) >= 1, 'UP 异常后必须补 ACTION_CANCEL');
        assert.equal(view.touchLog[view.touchLog.length - 1].getAction(), 3);
        assert.ok(view.touchLog.every(e => e.recycled === true));
    }
    /* DOWN 抛错：未成功发出 DOWN → 不补 CANCEL、不继续 MOVE/UP、报错、回收 */
    {
        const view = mkErrView('down');
        const env = mkTouchEnv(view);
        const r = env.c.exec({ op: 'swipe', x1: 100, y1: 300, x2: 100, y2: 100 });
        assert.ok(r.err && /down boom/.test(r.err), 'DOWN 派发异常必须返回错误: ' + r.err);
        assert.equal(r.data, null);
        assert.equal(view.touchLog.length, 1, 'DOWN 失败后不得继续派发 MOVE/UP');
        assert.equal(view.cancelCount || 0, 0);
        assert.ok(view.touchLog.every(e => e.recycled === true));
    }
});

test('T11: dispatch returns false — reports dispatched=true/consumed=false, no blind retry/duplicate click', () => {
    /* swipe 未消费 */
    const view = new Group('V'); view.w = 300; view.h = 400; view.vis = 0;
    view.touchResult = false;
    view.dispatchTouchEvent = function (e) {
        this.touchLog.push(e);
        const a = e.getAction();
        if (a === 0) this.downCount = (this.downCount || 0) + 1;
        if (a === 1) this.upCount = (this.upCount || 0) + 1;
        if (a === 2) this.moveCount = (this.moveCount || 0) + 1;
        return false;
    };
    const env = mkTouchEnv(view);
    const r = env.c.exec({ op: 'swipe', x1: 100, y1: 300, x2: 100, y2: 100 });
    assert.equal(r.err, null);
    assert.equal(r.data.dispatched, true, '应区分已派发');
    assert.equal(r.data.consumed, false, '未消费必须如实报告 consumed=false');
    assert.equal(view.downCount, 1, '不得因未消费重试/二次 DOWN');
    assert.equal(view.upCount, 1);
    assert.ok(view.moveCount >= 10);
    /* tap 文本未消费：仍只派发一次 DOWN/UP，不盲目二次点击 */
    const root = new Group('Root'); root.w = 200; root.h = 200; root.vis = 0;
    const btn = new TextView('删除'); btn.left = 10; btn.top = 10; btn.w = 80; btn.h = 40; btn.vis = 0; btn.clickable = true;
    btn.touchResult = false;
    btn.dispatchTouchEvent = function (e) {
        this.touchLog.push(e);
        const a = e.getAction();
        if (a === 0) this.downCount = (this.downCount || 0) + 1;
        if (a === 1) this.upCount = (this.upCount || 0) + 1;
        return false;
    };
    root.addView(btn);
    const env2 = createEnv(false);
    env2.c.reg = [mkActItem('/A.js', 1, { hosted: true, hostState: 'hosted', v: root, vw: 200, vh: 200 })];
    env2.c.cur = 0; env2.c.winTable = () => mkWinTable([]);
    const rt = env2.c.exec({ op: 'tap', text: '删除' });
    assert.equal(rt.err, null);
    assert.equal(rt.data.hit, '删除');
    assert.equal(rt.data.dispatched, true);
    assert.equal(rt.data.consumed, false);
    assert.equal(btn.downCount, 1, '未消费不得触发二次点击');
    assert.equal(btn.upCount, 1);
});

test('T11: long press — real-time hold, same downTime, no click fallback, no extra click', () => {
    const view = new Group('Btn'); view.w = 100; view.h = 50; view.vis = 0; view.clickable = true;
    view.dispatchTouchEvent = function (e) {
        this.touchLog.push(e);
        const a = e.getAction();
        if (a === 0) { this.downCount = (this.downCount || 0) + 1; this.downEvent = e; }
        else if (a === 1) {
            this.upCount = (this.upCount || 0) + 1;
            if (this.upCount > 1) this.extraClickCount = (this.extraClickCount || 0) + 1;
            const held = e.getEventTime() - e.getDownTime();
            if (held >= 450) this.longPressCount = (this.longPressCount || 0) + 1;
            else this.shortClickCount = (this.shortClickCount || 0) + 1;
        } else if (a === 3) { this.cancelCount = (this.cancelCount || 0) + 1; }
        return true;
    };
    const env = mkTouchEnv(view, { uiMode: 'sync' });
    const r = env.c.exec({ op: 'tap', x: 10, y: 10, holdMs: 600 });
    assert.equal(r.err, null, '长按应成功: ' + r.err);
    assert.equal(r.data.holdMs, 600);
    assert.equal(r.data.dispatched, true);
    assert.equal(r.data.consumed, true);
    const evs = view.touchLog;
    assert.deepEqual(evs.map(e => e.getAction()), [0, 1], '长按只应有 DOWN + UP，不得中途补单击');
    const down = evs[0], up = evs[1];
    assert.equal(down.getDownTime(), up.getDownTime(), 'UP 必须保持 DOWN 的 downTime');
    assert.ok(up.getEventTime() - down.getEventTime() >= 550, '长按 eventTime 差应 >= 550ms，实际 ' + (up.getEventTime() - down.getEventTime()));
    assert.ok(up._clock - down._clock >= 550, '长按真实等待应 >= 550ms，实际 ' + (up._clock - down._clock));
    assert.equal(view.longPressCount, 1, '应识别为一次长按');
    assert.equal(view.shortClickCount || 0, 0, '不得补发短按/单击');
    assert.equal(view.extraClickCount || 0, 0, '不得出现第二次点击');
    assert.equal(view.cancelCount || 0, 0);
    assert.ok(evs.every(e => e.recycled === true));
});

test('T11/X04: long press dispatch exception (DOWN/UP) returns error, cancels safely, recycles, never falls back to click', () => {
    /* DOWN 抛错：明确报错，不产生 UP/点击（X04） */
    {
        const view = new Group('Btn'); view.w = 100; view.h = 50; view.vis = 0; view.clickable = true;
        view.dispatchTouchEvent = function (e) {
            this.touchLog.push(e);
            if (e.getAction() === 0) { this.downCount = (this.downCount || 0) + 1; throw new Error('down boom'); }
            if (e.getAction() === 1) this.upCount = (this.upCount || 0) + 1;
            if (e.getAction() === 3) this.cancelCount = (this.cancelCount || 0) + 1;
            return true;
        };
        const env = mkTouchEnv(view, { uiMode: 'sync' });
        const r = env.c.exec({ op: 'tap', x: 10, y: 10, holdMs: 300 });
        assert.ok(r.err && /down boom/.test(r.err), '长按 DOWN 抛错必须返回错误，不能报命中成功: ' + JSON.stringify(r));
        assert.equal(r.data, null);
        assert.equal(view.upCount || 0, 0, 'DOWN 失败后不得补发 UP/单击');
        assert.equal(view.cancelCount || 0, 0, 'DOWN 未成功发出，无需 CANCEL');
        assert.ok(view.touchLog.every(e => e.recycled === true));
    }
    /* UP 抛错：已发 DOWN → 补 CANCEL、报错、不补单击 */
    {
        const view = new Group('Btn'); view.w = 100; view.h = 50; view.vis = 0; view.clickable = true;
        view.dispatchTouchEvent = function (e) {
            this.touchLog.push(e);
            const a = e.getAction();
            if (a === 0) { this.downCount = (this.downCount || 0) + 1; }
            if (a === 1) { this.upCount = (this.upCount || 0) + 1; throw new Error('up boom'); }
            if (a === 3) this.cancelCount = (this.cancelCount || 0) + 1;
            return true;
        };
        const env = mkTouchEnv(view, { uiMode: 'sync' });
        const r = env.c.exec({ op: 'tap', x: 10, y: 10, holdMs: 300 });
        assert.ok(r.err && /up boom/.test(r.err), '长按 UP 抛错必须返回错误: ' + r.err);
        assert.equal(r.data, null);
        assert.equal(view.downCount, 1);
        assert.ok((view.cancelCount || 0) >= 1, 'UP 异常后必须补 ACTION_CANCEL');
        assert.equal(view.touchLog[view.touchLog.length - 1].getAction(), 3);
        assert.equal(view.upCount, 1, '不得补发第二次 UP/单击');
        assert.ok(view.touchLog.every(e => e.recycled === true));
    }
});

test('T11: long press request expiry cancels safely with ACTION_CANCEL (no UP/click)', () => {
    const view = new Group('Btn'); view.w = 100; view.h = 50; view.vis = 0; view.clickable = true;
    view.dispatchTouchEvent = function (e) {
        this.touchLog.push(e);
        const a = e.getAction();
        if (a === 0) { this.downCount = (this.downCount || 0) + 1; this.downEvent = e; }
        if (a === 1) this.upCount = (this.upCount || 0) + 1;
        if (a === 3) this.cancelCount = (this.cancelCount || 0) + 1;
        return true;
    };
    const env = mkTouchEnv(view, { uiMode: 'sync' });
    const dl = env.now() + 150;
    const r = env.c.exec({ op: 'tap', x: 10, y: 10, holdMs: 1000, deadlineMono: dl, deadline: dl });
    assert.ok(r.err && /过期|取消/.test(r.err), '长按期间过期必须报错: ' + r.err);
    assert.equal(r.data, null);
    assert.equal(view.upCount || 0, 0, '过期后不得补发 UP/单击');
    assert.ok((view.cancelCount || 0) >= 1, '已发 DOWN 后过期必须补 ACTION_CANCEL');
    const evs = view.touchLog;
    assert.equal(evs[0].getAction(), 0);
    assert.equal(evs[evs.length - 1].getAction(), 3);
    assert.equal(evs[evs.length - 1].getDownTime(), evs[0].getDownTime(), 'CANCEL 必须保持原 downTime');
    assert.ok(evs.every(e => e.recycled === true));
    notes.push('T11 长按取消（真实 Looper/CheckForLongPress/焦点丢失）：需 Rhino 离屏验证；模拟已覆盖请求过期与派发异常。');
});

test('T11: long press aborts with CANCEL when target loses focus mid-hold [失焦]', () => {
    let envRef = null;
    const view = new Group('Btn'); view.w = 100; view.h = 50; view.vis = 0; view.clickable = true;
    view.dispatchTouchEvent = function (e) {
        this.touchLog.push(e);
        const a = e.getAction();
        if (a === 0) { this.downCount = (this.downCount || 0) + 1; this._downAt = envRef ? envRef.now() : 0; }
        else if (a === 1) { this.upCount = (this.upCount || 0) + 1; }
        else if (a === 3) { this.cancelCount = (this.cancelCount || 0) + 1; }
        return true;
    };
    view.hasWindowFocus = function () { return this._downAt === undefined || (envRef.now() - this._downAt) < 200; };
    view.isFocused = function () { return this._downAt === undefined || (envRef.now() - this._downAt) < 200; };
    const env = mkTouchEnv(view, { uiMode: 'sync' });
    envRef = env;
    const r = env.c.exec({ op: 'tap', x: 10, y: 10, holdMs: 900 });
    const acts = view.touchLog.map(e => e.getAction());
    const cancelled = (view.cancelCount || 0) >= 1 && (view.upCount || 0) === 0;
    assert.ok(cancelled, '长按期间失焦（hasWindowFocus/isFocused=false）应补 ACTION_CANCEL 而不是继续 UP；实际 events=' + acts.join(','));
    assert.ok(r.err || (r.data && r.data.cancelled), '失焦取消应如实报失败/取消状态');
    assert.equal(view.upCount || 0, 0, '失焦后不得补发 UP/单击');
    assert.equal(acts[acts.length - 1], 3);
    assert.ok(view.touchLog.every(e => e.recycled === true), '失焦取消也必须回收事件');
    notes.push('T11 失焦取消：真实 View 的 onWindowFocusChanged / 窗口切换需 Rhino 离屏核对，模拟用 hasWindowFocus/isFocused 翻转代表。');
});

/* ============================================================
 * T10 补充：搬运后 scroll 残值（canScroll*=false）不得当真
 * ============================================================ */
test('T10: residual scroll (524226) ignored when canScroll* reports false; legitimate scroll still honored', () => {
    const root = mkScrollTree(524226);
    root.scrollY = 524226;
    root.canScrollVertically = () => false;
    root.scrollX = 524226;
    root.canScrollHorizontally = () => false;
    const env = mkTapEnv(root);
    const q = env.c.exec({ op: 'query' });
    const node = nodeBy(q.data, n => n.cls === 'EditText');
    assert.ok(node);
    assert.equal(node.x, 40, '残值 scrollX 必须被忽略');
    assert.equal(node.y, 950, '残值 scrollY=524226 必须被忽略（否则 y 变成 -523276）');
    /* 对照：canScroll* 为真时同一 scroll 必须生效 */
    const root2 = mkScrollTree(900);
    const env2 = mkTapEnv(root2);
    const q2 = env2.c.exec({ op: 'query' });
    const node2 = nodeBy(q2.data, n => n.cls === 'EditText');
    assert.equal(node2.y, 50);
    notes.push('T10 残值判定（canScroll* / 真实 ScrollView 边界与裁切）：需 Rhino 离屏在真实 ScrollView 上复核；模拟覆盖 canScroll*=false 分支。');
});

/* ============================================================
 * T12 / C31–C32：弹窗发现、待复查、同数替换、多弹窗交错、透明/折叠/live/预检拒绝
 * ============================================================ */
function mkPopupEnv(opts = {}) {
    const env = createEnv(false, { media: opts.media });
    env.showWinLog = [];
    env.hostLog = [];
    env.c.showWinLog = env.showWinLog;
    env.c.hostLog = env.hostLog;
    env.c.showWin = function (idx, decor, hide) { env.showWinLog.push({ idx: idx, decor: decor, hide: hide }); };
    env.c.doHost = function (item) { env.hostLog.push(item); item.hostState = 'hosting'; return true; };
    env.c.precheck = opts.precheck || (function () { return { ok: true }; });
    env.c.attachWinListener = opts.attachWinListener || env.c.attachWinListener;
    return env;
}
function popupHideCount(env) { return env.showWinLog.filter(x => x.hide === true).length; }
function popupShowCount(env) { return env.showWinLog.filter(x => x.hide === false).length; }

test('T12/C31: empty content window is kept for recheck; filled on next tick gets discovered', () => {
    const env = mkPopupEnv();
    const decor = mkPopup(1, { withChild: false });
    env.c.winTable = () => mkWinTable([decor]);
    const origContentOf = env.c.contentOf;
    let seen = 0;
    env.c.contentOf = function (d) { seen++; return origContentOf(d); };
    env.c.syncWindows();
    assert.equal(env.c.reg.length, 0, '首次 content 为空不得登记');
    assert.equal(seen, 1);
    /* 窗口数量不变，内容填入 */
    decor.content.addView(decor.child);
    env.c.syncWindows();
    assert.equal(env.c.reg.length, 1, '空窗后填：下一拍必须复查并发现（不能只因窗口数量不变就跳过）');
    assert.equal(env.c.reg[0].decor, decor);
    assert.ok(seen >= 2, '空 content 后下一拍必须再次检查内容，实际 contentOf 调用 ' + seen + ' 次');
    assert.equal(popupHideCount(env), 1, '发现后应隐藏原弹窗窗口并搬入浮窗');
    assert.equal(env.hostLog.length, 1, '发现后应进入托管');
    /* 再扫一拍不重复登记 */
    env.c.syncWindows();
    assert.equal(env.c.reg.length, 1, '同一窗口不得重复登记');
});

test('T12/C31: same-count replacement detected (immediate and empty-then-filled), no duplicate registration', () => {
    /* 立即替换：数量 1 不变，B 替换 A */
    const env = mkPopupEnv();
    const A = mkPopup(11), B = mkPopup(12);
    let wins = [A];
    env.c.winTable = () => mkWinTable(wins);
    env.c.syncWindows();
    assert.equal(env.c.reg.length, 1);
    assert.equal(env.c.reg[0].decor, A);
    wins = [B];
    env.c.syncWindows();
    const itemB = env.c.reg.find(x => x.decor === B);
    assert.ok(itemB, '同数量替换窗口必须被发现');
    assert.equal(env.c.reg.find(x => x.decor === A).dead, true, '被替换的旧窗口应标死');
    env.c.prune();
    assert.equal(env.c.reg.length, 1, 'prune 后只保留新窗口项');
    assert.equal(env.c.reg[0].decor, B);
    env.c.syncWindows();
    assert.equal(env.c.reg.length, 1, '替换后不得重复登记');
    /* 替换成空 content，下一拍填入后再发现 */
    const C = mkPopup(13, { withChild: false });
    wins = [C];
    env.c.syncWindows();
    env.c.prune();
    assert.equal(env.c.reg.length, 0, '空 content 替换窗口暂不登记');
    C.content.addView(C.child);
    env.c.syncWindows();
    assert.equal(env.c.reg.length, 1, '同数量空窗填入后必须被发现');
    assert.equal(env.c.reg[0].decor, C);
    env.c.syncWindows();
    assert.equal(env.c.reg.length, 1);
});

test('T12: two live popups closing interleaved — fold restored only after last related popup closes; user fold preserved', () => {
    /* 顺序 A：先开 A 后开 B，先关 A 再关 B（关键交错） */
    {
        const env = mkPopupEnv();
        const A = mkPopup(1), B = mkPopup(2);
        env.c.winTable = () => mkWinTable([A, B]);
        env.c.exec({ op: 'banwake', on: true, mode: 'translucent' });
        env.c.folded = false;
        env.c.syncWindows();
        assert.equal(env.c.reg.length, 2, '两个弹窗都应登记');
        assert.ok(env.c.reg.every(x => x.live && x.hosted), '透明直连弹窗应标记 live+hosted');
        assert.equal(env.c.folded, true, 'live 弹窗出现后浮窗应收起');
        assert.equal(env.c.win.panel.visible, 8, '面板应收起（visibility=8）');
        assert.equal(env.c.showWinLog.length, 0, 'live 弹窗不得搬运/隐藏原窗口');
        assert.equal(env.c.hostLog.length, 0);
        assert.ok(env.c.reg.some(x => x.foldedByVh), '应记录因弹窗折叠（foldedByVh）');
        const itemA = env.c.reg.find(x => x.decor === A);
        const itemB = env.c.reg.find(x => x.decor === B);
        /* 先关 A：B 还开着，不得提前展开 */
        A.fireDetach();
        assert.equal(itemA.dead, true, 'A detach 应标死');
        env.c.prune();
        assert.equal(env.c.folded, true, 'B 仍开着时不得提前展开折叠');
        assert.equal(env.c.win.panel.visible, 8, 'B 仍开着时面板必须保持收起');
        assert.equal(env.c.reg.length, 1);
        assert.equal(env.c.reg[0].decor, B);
        /* 再关 B：最后一个相关弹窗关闭 → 恢复折叠 */
        B.fireDetach();
        env.c.prune();
        assert.equal(env.c.reg.length, 0);
        assert.equal(env.c.folded, false, '最后一个相关弹窗关闭后应恢复折叠（先关 A 再关 B）');
        assert.equal(env.c.win.panel.visible, 0, '最后一个相关弹窗关闭后面板应恢复显示');
    }
    /* 顺序 B（对照）：先关 B 再关 A */
    {
        const env = mkPopupEnv();
        const A = mkPopup(3), B = mkPopup(4);
        env.c.winTable = () => mkWinTable([A, B]);
        env.c.exec({ op: 'banwake', on: true, mode: 'translucent' });
        env.c.folded = false;
        env.c.syncWindows();
        B.fireDetach(); env.c.prune();
        assert.equal(env.c.folded, true, 'A 仍开着时不得展开');
        A.fireDetach(); env.c.prune();
        assert.equal(env.c.folded, false, '最后相关弹窗关闭后应恢复折叠（先关 B 再关 A）');
        assert.equal(env.c.win.panel.visible, 0);
    }
    /* 用户主动折叠（folded=true）不得被自动展开 */
    {
        const env = mkPopupEnv();
        const A = mkPopup(5);
        env.c.winTable = () => mkWinTable([A]);
        env.c.exec({ op: 'banwake', on: true, mode: 'translucent' });
        env.c.folded = true;
        env.c.win.panel.setVisibility(8);
        env.c.syncWindows();
        assert.equal(env.c.folded, true);
        assert.equal(env.c.reg[0].foldedByVh || false, false, '用户主动折叠时不得记 foldedByVh');
        A.fireDetach(); env.c.prune();
        assert.equal(env.c.folded, true, '用户主动折叠不得被弹窗关闭自动展开');
        assert.equal(env.c.win.panel.visible, 8);
    }
});

test('T12: host translucency forced opaque by live popup is restored only after last related popup closes', () => {
    /* 因弹窗被本服务改成不透明的宿主：最后一个相关弹窗关闭后应恢复透明 */
    {
        const env = mkPopupEnv();
        const unTrans = [], trans = [];
        env.c.unTransHost = function (a, bg) { unTrans.push({ a: a, bg: bg }); };
        env.c.transHost = function (a) { trans.push(a); return { ok: true, decorBg: 'bg0', winBg: 'bg0' }; };
        const fakeA = { id: 77, getWindow: () => ({ getDecorView: () => new Group('ActDecor'), getAttributes: () => ({ alpha: 1 }) }) };
        const host = mkActItem('/H.js', 1, { name: 'H页', hosted: true, hostState: 'hosted', translucent: true, savedBg: 'bg0', a: fakeA, v: new Group('Root'), wrap: new Group('Wrap'), wrapOwned: true });
        const P = mkPopup(20);
        env.c.reg = [host];
        env.c.winTable = () => mkWinTable([P]);
        env.c.exec({ op: 'banwake', on: true, mode: 'translucent' });
        env.c.syncWindows();
        assert.equal(unTrans.length, 1, '弹窗出现时宿主应转回不透明');
        assert.equal(host.translucent, false);
        P.fireDetach();
        env.c.prune();
        assert.ok(trans.length >= 1 || host.translucent === true, '最后一个相关弹窗关闭后应恢复因弹窗被改掉的宿主透明状态（重转透明）');
    }
    /* 对照：宿主本来就不透明 → 弹窗出现/关闭都不得改它 */
    {
        const env = mkPopupEnv();
        const trans = [];
        env.c.unTransHost = function () { throw new Error('不应调用 unTransHost'); };
        env.c.transHost = function (a) { trans.push(a); return { ok: true }; };
        const fakeA = { id: 78, getWindow: () => ({ getDecorView: () => new Group('ActDecor'), getAttributes: () => ({ alpha: 1 }) }) };
        const host = mkActItem('/H2.js', 2, { name: 'H2页', hosted: true, hostState: 'hosted', translucent: false, a: fakeA, v: new Group('Root') });
        const P = mkPopup(21);
        env.c.reg = [host];
        env.c.winTable = () => mkWinTable([P]);
        env.c.exec({ op: 'banwake', on: true, mode: 'translucent' });
        env.c.syncWindows();
        P.fireDetach();
        env.c.prune();
        assert.equal(trans.length, 0, '宿主未因弹窗改变透明状态时不得无故重转透明');
        assert.equal(host.translucent, false);
    }
    notes.push('T12 宿主透明/折叠恢复的窗口级效果（Dialog 焦点、FLAG_DIM_BEHIND、实际合成）：需 Rhino 离屏/端到端核对；模拟校验调用记录与标志位。');
});

test('T12: live popup never enters host/unhost/restore move path; unhost rejected; views stay in original parent', () => {
    const env = mkPopupEnv();
    const P = mkPopup(30);
    const child = P.child;
    env.c.winTable = () => mkWinTable([P]);
    env.c.exec({ op: 'banwake', on: true, mode: 'translucent' });
    env.c.folded = false;
    env.c.syncWindows();
    assert.equal(env.c.reg.length, 1);
    const it = env.c.reg[0];
    assert.equal(it.live, true);
    assert.equal(it.hosted, true);
    assert.equal(env.c.showWinLog.length, 0, 'live 弹窗不得走 showWin 搬运/隐藏');
    assert.equal(env.c.hostLog.length, 0, 'live 弹窗不得走 doHost 搬运');
    assert.equal(env.c.hostedItems().length, 0, 'live 不计入浮窗排布 hostedItems');
    assert.equal(child.parent, P.content, 'live 内容必须留在原窗口父级');
    /* unhost 拒绝 live（按 targetId 也一样） */
    const ru = env.c.exec({ op: 'unhost', targetId: it.targetId });
    assert.ok(ru.err, 'unhost 必须拒绝 live 项');
    assert.match(String(ru.err), /live|直连/);
    /* restoreAll 不得搬运/还原 live 内容 */
    const rr = env.c.restoreAll(true);
    assert.equal(rr.restored, 0, 'restoreAll 不应把 live 计入搬运还原');
    assert.equal(env.c.showWinLog.length, 0, 'restoreAll 不得对 live 调 showWin');
    assert.equal(it.live, true);
    assert.equal(it.hosted, true);
    assert.equal(child.parent, P.content, 'restoreAll 后 live 内容仍在原父级');
    /* 弹窗关闭：清理项但不摘原父子关系（live 从未搬出） */
    P.fireDetach();
    env.c.prune();
    assert.equal(env.c.reg.length, 0);
    assert.equal(child.parent, P.content, 'prune 不得摘掉 live 原窗口里的视图');
    assert.equal(env.c.folded, false, '最后一个 live 弹窗关闭后应恢复折叠');
    assert.equal(env.c.win.panel.visible, 0);
});

test('T12/C32: auto popup precheck reject keeps original display & touch (no hide/move); restoreAll does not touch it; already-hidden unhosted is restored', () => {
    /* 预检拒绝：不得先隐藏/搬运；保留原显示；记录失败原因 */
    {
        const env = mkPopupEnv({ precheck: function () { return { ok: false, advice: 'Compose 界面预检拒绝' }; } });
        const P = mkPopup(40);
        env.c.winTable = () => mkWinTable([P]);
        env.c.syncWindows();
        assert.equal(env.c.showWinLog.length, 0, '预检拒绝不得先隐藏/移动原弹窗窗口（C32）');
        assert.equal(env.c.hostLog.length, 0, '预检拒绝不得进入搬运');
        assert.equal(env.c.reg.length, 1, '应保留拒绝记录供 state/diagnose 查看');
        const it = env.c.reg[0];
        assert.equal(it.hosted, false, '不得标记为已托管');
        assert.ok(it.blocked && String(it.blocked).indexOf('Compose') >= 0, '应记录 blocked 原因');
        assert.equal(it.hostState, 'failed');
        assert.ok(it.hostError && String(it.hostError).indexOf('Compose') >= 0);
        assert.equal(it.hidden || false, false, '不得处于隐藏状态');
        assert.equal(P.child.parent, P.content, '原弹窗内容必须保持原显示/父级');
        assert.equal(P.child.vis, 0, '原内容保持可见');
        const before = env.showWinLog.length;
        const rr = env.c.restoreAll(false);
        assert.equal(env.showWinLog.length, before, '未改动显示的拒绝项，restoreAll 不应补发显示/搬运');
        assert.equal(P.child.parent, P.content);
    }
    /* 已隐藏但从未托管（如旧路径/异常）→ 必须恢复显示与触摸 */
    {
        const env = mkPopupEnv();
        const P = mkPopup(41);
        const it = {
            kind: 'win', a: null, decor: P, cv: P.content, v: P.child, name: 'W·P41', targetId: 'win-41', winIdx: 0,
            hosted: false, hosting: false, restoring: false, dead: false,
            hidden: true, hiddenBySelf: true, hostState: 'failed', blocked: 'Compose 预检拒绝', blockedFor: 1,
            wrapOwned: false, seq: 41
        };
        env.c.reg = [it];
        env.c.winTable = () => mkWinTable([P]);
        const rr = env.c.restoreAll(false);
        const restoreCalls = env.showWinLog.filter(x => x.decor === P && x.hide === false);
        assert.ok(restoreCalls.length >= 1, '已隐藏但从未托管的项必须恢复显示（showWin hide=false）');
        assert.equal(it.hidden, false);
        assert.equal(it.hiddenBySelf, false);
        assert.ok(rr.restored >= 1);
        assert.equal(P.child.parent, P.content);
    }
    /* 发现阶段已隐藏 + 预检拒绝：应立刻恢复显示（不能停在隐藏态） */
    {
        const env = mkPopupEnv({ precheck: function () { return { ok: false, advice: 'Compose' }; } });
        const P = mkPopup(42);
        env.c.winTable = () => mkWinTable([P]);
        /* 模拟该项已被提前隐藏（如旧代码先藏后检 / 恢复阶段注入） */
        const origPre = env.c.precheck;
        let itemRef = null;
        env.c.precheck = function (v) {
            itemRef = env.c.reg[env.c.reg.length - 1];
            itemRef.hidden = true; itemRef.hiddenBySelf = true;
            return origPre(v);
        };
        env.c.syncWindows();
        assert.ok(popupShowCount(env) >= 1, '预检拒绝时若已隐藏，必须恢复显示');
        assert.equal(itemRef.hidden, false);
        assert.equal(itemRef.hiddenBySelf, false);
        assert.equal(itemRef.hosted, false);
    }
});

test('T12: hideHost=false respected — silent window does not hide new Activity; popup discovery leaves host untouched', () => {
    const env = createEnv(false);
    const fakeA = { getWindow: () => ({ getDecorView: () => new Group('ActDecor'), getAttributes: () => ({ alpha: 1 }) }) };
    env.c.silentUntil = env.now() + 30000;
    env.c.silentTargetFk = '';
    env.c.actScriptFile = function () { return '/B.js'; };
    env.c.silentTargetFk = '/B.js';
    env.c.hideHost = false;
    assert.equal(env.c.shouldHideNew(fakeA), false, 'hideHost=false 时静默窗不得隐藏界面');
    env.c.hideHost = true;
    env.c.silentTargetFk = '';
    assert.equal(env.c.shouldHideNew(fakeA), false, '无本次目标归属时不得隐藏（C06）');
    env.c.silentTargetFk = '/B.js';
    env.c.actScriptFile = function () { return '/A.js'; };
    assert.equal(env.c.shouldHideNew(fakeA), false, '非本次目标脚本不得被静默隐藏（C06）');
    env.c.actScriptFile = function () { return '/B.js'; };
    assert.equal(env.c.shouldHideNew(fakeA), true, '对照：hideHost=true 且目标归属匹配时隐藏');
    /* 弹窗发现流程在 hideHost=false 时不得改宿主 alpha / 压后台 */
    const moved = [];
    const fakeHost = {
        id: 88,
        getWindow: () => ({ getDecorView: () => new Group('ActDecor'), getAttributes: () => ({ alpha: 1 }) }),
        moveTaskToBack: function () { moved.push(1); }
    };
    const host = mkActItem('/H.js', 1, { name: 'H页', hosted: true, hostState: 'hosted', a: fakeHost, v: new Group('Root') });
    const P = mkPopup(50);
    const env2 = mkPopupEnv();
    env2.c.reg = [host];
    env2.c.winTable = () => mkWinTable([P]);
    env2.c.hideHost = false;
    env2.c.syncWindows();
    assert.equal(moved.length, 0, 'hideHost=false 时不得把宿主压后台');
    assert.equal(fakeHost.getWindow().getAttributes().alpha, 1, '非目标界面 alpha 不得被改动');
    assert.equal(host.alphaModifiedBySelf || false, false);
});


/* ============================================================
 * T13 / C17 / X09：state 与 MCP 格式化、schema、API/MCP 一致性
 * ============================================================ */
function mkStateItems() {
    const liveDecor = mkPopup(2);
    const failDecor = mkPopup(3);
    const actV = new Group('Root'); actV.w = 500; actV.h = 800;
    const hostAct = mkActItem('/A.js', 1, {
        name: 'A页', targetId: 'act-1', hosted: true, hostState: 'hosted', engineId: 7,
        v: actV, vw: 500, vh: 800, translucent: true, savedBg: 'bg'
    });
    const liveWin = {
        kind: 'win', a: null, decor: liveDecor, cv: liveDecor.content, v: liveDecor.child,
        name: 'W·Live', targetId: 'win-2', hosted: true, live: true, hostState: 'live',
        winIdx: 0, seq: 2, dead: false
    };
    const failWin = {
        kind: 'win', a: null, decor: failDecor, cv: failDecor.content, v: failDecor.child,
        name: 'W·Fail', targetId: 'win-3', hosted: false, hostState: 'failed',
        hostError: 'Compose 预检拒绝', blocked: 'Compose 预检拒绝', blockedFor: 99,
        hidden: true, hiddenBySelf: true, winIdx: 1, seq: 3, dead: false
    };
    const pendingAct = mkActItem('/P.js', 4, {
        name: 'P页', targetId: 'act-4', hosted: false, hosting: true, hostState: 'hosting', v: new Group('PendingRoot')
    });
    return { items: [hostAct, liveWin, failWin, pendingAct], hostAct: hostAct, liveWin: liveWin, failWin: failWin, pendingAct: pendingAct };
}

test('T13: state exposes targetId/hostState/live/actual transparent+hidden/failure reason + liveCount, keeps old summary fields; MCP fmt renders them', () => {
    const media = createMedia();
    const st = mkStateItems();
    const { svc, api } = wiredEnvWithItems(st.items, { media: media });
    svc.c.exec({ op: 'banwake', on: true, mode: 'translucent' });
    svc.c.folded = true;
    const nowMs = svc.now();
    const busyUntil = nowMs + 5000;
    svc.c.props.set('viewhost.lease.owner', JSON.stringify({
        serviceId: 'aijs.viewhost.service.v1', servicePath: '/views/viewhost/service.js',
        instanceId: 'inst-test-1', engineId: 5, ts: nowMs, busyUntil: busyUntil, op: 'snap'
    }));
    svc.c.props.set('viewhost.lease.ts', String(nowMs));
    const r = svc.c.exec({ op: 'state' });
    assert.equal(r.err, null);
    const d = r.data;
    /* 旧汇总字段保留 */
    for (const k of ['pid', 'hosted', 'current', 'winW', 'zoom', 'scale', 'folded', 'autoWin', 'hideHost', 'transMode', 'rootH', 'areaH', 'items']) {
        assert.ok(Object.prototype.hasOwnProperty.call(d, k), 'state 缺少旧汇总字段 ' + k);
    }
    assert.equal(d.pid, 1234);
    assert.equal(d.hosted, 1, 'hosted 只计非 live 的已托管项');
    assert.equal(d.current, 'A页');
    assert.equal(d.currentTargetId, 'act-1');
    assert.equal(d.folded, true);
    assert.equal(d.hideHost, true);
    assert.equal(d.transMode, true);
    assert.equal(d.autoWin, true);
    assert.equal(d.rootH, 600);
    assert.equal(d.areaH, 500);
    /* 新增顶层字段 */
    assert.equal(d.transparent, true, '实际透明状态 transparent 应与 transMode 一致');
    assert.equal(d.liveCount, 1, '直连窗口计数');
    assert.equal(d.directCount, 1, 'directCount 为 liveCount 别名');
    assert.ok(d.busy && d.busy.op === 'snap', 'busy 应暴露当前长任务');
    assert.equal(d.busy.until, busyUntil);
    assert.ok(d.busy.remainingMs > 0);
    /* items 字段 */
    const byId = {};
    for (const it of d.items) byId[it.targetId] = it;
    assert.equal(d.items.length, 4);
    const a = byId['act-1'];
    assert.ok(a, 'items 应含 targetId=act-1');
    assert.equal(a.name, 'A页'); assert.equal(a.kind, 'act'); assert.equal(a.file, '/A.js');
    assert.equal(a.engineId, 7); assert.equal(a.live, false);
    assert.equal(a.hosted, true); assert.equal(a.hosting, false); assert.equal(a.restoring, false);
    assert.equal(a.hostState, 'hosted'); assert.equal(a.hostError, null); assert.equal(a.blocked, null);
    assert.equal(a.translucent, true, '实际透明状态应按项暴露');
    assert.equal(a.hidden, false);
    const live = byId['win-2'];
    assert.ok(live, 'items 应含 targetId=win-2');
    assert.equal(live.live, true); assert.equal(live.hosted, true);
    assert.ok(live.hostState === 'live' || live.hostState === 'hosted', 'live 项阶段: ' + live.hostState);
    const fail = byId['win-3'];
    assert.ok(fail, 'items 应含 targetId=win-3');
    assert.equal(fail.hostState, 'failed');
    assert.match(String(fail.hostError), /Compose 预检拒绝/, '应暴露失败原因');
    assert.match(String(fail.blocked), /Compose 预检拒绝/);
    assert.equal(fail.hidden, true, '实际隐藏状态应按项暴露');
    const pend = byId['act-4'];
    assert.ok(pend);
    assert.equal(pend.hostState, 'hosting'); assert.equal(pend.hosting, true); assert.equal(pend.hosted, false);
    /* busy 清空后为 null */
    svc.c.props.delete('viewhost.lease.owner');
    const d2 = svc.c.exec({ op: 'state' }).data;
    assert.equal(d2.busy, null, '无长任务时 busy 应为 null');
    /* MCP 文本格式化同步暴露旧字段 + 新信息 */
    svc.c.props.set('viewhost.lease.owner', JSON.stringify({
        serviceId: 'aijs.viewhost.service.v1', servicePath: '/views/viewhost/service.js',
        instanceId: 'inst-test-1', engineId: 5, ts: nowMs, busyUntil: busyUntil, op: 'snap'
    }));
    const mcp = api.c.handle('dev_vh', { op: 'state' });
    assert.notEqual(mcp.isError, true, 'state 文本应成功: ' + String(mcp.text).slice(0, 200));
    const text = String(mcp.text);
    /* 旧汇总文本 */
    assert.match(text, /pid=1234/);
    assert.match(text, /已托管=1/);
    assert.match(text, /当前=A页\(act-1\)/);
    assert.match(text, /窗宽=/);
    assert.match(text, /缩放=/);
    assert.match(text, /折叠=true/);
    assert.match(text, /自动搬弹窗=true/);
    assert.match(text, /宿主压后台=true/);
    /* 新增：直连计数、实际透明、忙、targetId、阶段、live、透明/隐藏、失败原因 */
    assert.match(text, /直连=1/, 'MCP state 应说明直连计数');
    assert.match(text, /实际透明=true/);
    assert.match(text, /忙=snap\(/);
    assert.match(text, /id=act-1/);
    assert.match(text, /id=win-2/);
    assert.match(text, /id=win-3/);
    assert.match(text, /id=act-4/);
    assert.match(text, /\[act\/hosted\]/);
    assert.match(text, /\[win\/live\]/);
    assert.match(text, /\[win\/failed\]/);
    assert.match(text, /\[act\/hosting\]/);
    assert.match(text, /\(live\)/);
    assert.match(text, /\(transparent\)/);
    assert.match(text, /\(hidden\)/);
    assert.match(text, /err:Compose 预检拒绝/);
});

test('T13/X09: banwake mixed/invalid args rejected with zero state change across MCP, direct ask and exec; valid args consistent', () => {
    const media = createMedia();
    const { svc, api } = wiredEnvWithItems([mkHostedServiceItem(mkLargeView(100, 100))], { media: media });
    const snap = () => {
        const d = svc.c.exec({ op: 'state' }).data;
        return { hideHost: d.hideHost, transMode: d.transMode, transparent: d.transparent, items: JSON.stringify(d.items) };
    };
    /* 初始：hideHost=true, transMode=false */
    svc.c.exec({ op: 'banwake', on: true, mode: 'opaque' });
    const before = snap();
    assert.equal(before.hideHost, true);
    assert.equal(before.transMode, false);
    /* MCP 非法 mode + on:false → 报错且 on 不生效 */
    const rMcp = api.c.handle('dev_vh', { op: 'banwake', on: false, mode: 'invalid' });
    assert.equal(rMcp.isError, true, 'MCP 非法 mode 应报错: ' + String(rMcp.text).slice(0, 160));
    assert.match(String(rMcp.text), /mode|参数无效/);
    let cur = snap();
    assert.equal(cur.hideHost, true, '非法 mode 时 on 不得生效（MCP）');
    assert.equal(cur.transMode, false);
    assert.deepEqual(cur.items, before.items);
    /* 直调 exec 同样零副作用 */
    const rExec = svc.c.exec({ op: 'banwake', on: false, mode: 'invalid' });
    assert.ok(rExec.err, '直调非法 mode 应报错');
    cur = snap();
    assert.equal(cur.hideHost, true, '非法 mode 时 on 不得生效（exec）');
    assert.equal(cur.transMode, false);
    /* 直调 ask 同样零副作用 */
    const rAsk = api.c.ask('banwake', { on: false, mode: 'invalid' }, 3000);
    assert.ok(rAsk.__err, '直调 ask 非法 mode 应返回错误: ' + JSON.stringify(rAsk));
    cur = snap();
    assert.equal(cur.hideHost, true, '非法 mode 时 on 不得生效（ask）');
    assert.equal(cur.transMode, false);
    /* 非法 on 也不得改 mode/state */
    const rAskOn = api.c.ask('banwake', { on: 'maybe', mode: 'translucent' }, 3000);
    assert.ok(rAskOn.__err, '非法 on 应报错');
    cur = snap();
    assert.equal(cur.transMode, false, '非法 on 时 mode 不得生效');
    assert.equal(cur.hideHost, true);
    /* 合法输入：MCP 与直调 ask 结果一致 */
    const rGoodMcp = api.c.handle('dev_vh', { op: 'banwake', on: false, mode: 'opaque' });
    assert.notEqual(rGoodMcp.isError, true, '合法 banwake 应成功: ' + String(rGoodMcp.text).slice(0, 160));
    cur = snap();
    assert.equal(cur.hideHost, false);
    assert.equal(cur.transMode, false);
    assert.equal(cur.transparent, false);
    const rGoodAsk = api.c.ask('banwake', { on: true, mode: 'translucent' }, 3000);
    assert.equal(rGoodAsk.__err, undefined);
    assert.deepEqual({ hideHost: rGoodAsk.hideHost, transMode: rGoodAsk.transMode }, { hideHost: true, transMode: true });
    cur = snap();
    assert.equal(cur.hideHost, true);
    assert.equal(cur.transMode, true);
    assert.equal(cur.transparent, true);
});

test('T13/C17: dev_vh / dev_snap schema declares force/mode/maxWidth/keep/targetId/offscreen and validates args per op with zero side effects', () => {
    const media = createMedia();
    const { svc, api } = wiredEnvWithItems([mkHostedServiceItem(mkLargeView(100, 100))], { media: media });
    const defs = api.c.DEFS;
    const vh = defs.find(d => d.name === 'dev_vh');
    const snapDef = defs.find(d => d.name === 'dev_snap');
    assert.ok(vh && snapDef, '应导出 dev_vh / dev_snap');
    const P = vh.inputSchema.properties;
    assert.equal(P.force && P.force.type, 'boolean', 'dev_vh.force 应为 boolean');
    assert.ok(P.mode && Array.isArray(P.mode.enum) && P.mode.enum.indexOf('opaque') >= 0 && P.mode.enum.indexOf('translucent') >= 0, 'dev_vh.mode enum 应含 opaque/translucent');
    assert.equal(P.maxWidth && P.maxWidth.type, 'number', 'dev_vh.maxWidth 应为 number');
    assert.equal(P.keep && P.keep.type, 'boolean', 'dev_vh.keep 应为 boolean');
    assert.equal(P.targetId && P.targetId.type, 'string', 'dev_vh.targetId 应为 string');
    assert.equal(P.offscreen && P.offscreen.type, 'boolean', 'dev_vh.offscreen 应为 boolean');
    assert.equal(P.maxPixels && P.maxPixels.type, 'number');
    assert.equal(P.memBudgetMb && P.memBudgetMb.type, 'number');
    assert.equal(P.name && P.name.type, 'string');
    assert.equal(P.file && P.file.type, 'string');
    assert.equal(P.path && P.path.type, 'string');
    assert.equal(P.whole && P.whole.type, 'boolean');
    assert.equal(P.wait && P.wait.type, 'number');
    assert.equal(P.holdMs && P.holdMs.type, 'number');
    assert.equal(P.longPress && P.longPress.type, 'boolean');
    assert.equal(P.reload && P.reload.type, 'boolean');
    assert.equal(P.exit_on_double_back && P.exit_on_double_back.type, 'boolean');
    assert.ok(P.format && P.format.enum && P.format.enum.indexOf('png') >= 0 && P.format.enum.indexOf('jpeg') >= 0, 'dev_vh.format enum 应含 png/jpeg');
    const ops = Array.from(P.op.enum || []);
    for (const op of ['state', 'host', 'unhost', 'restore', 'query', 'snap', 'resize', 'fit', 'zoom', 'bar', 'tap', 'swipe', 'setText', 'launch', 'banwake', 'wake', 'kill', 'hostWindow', 'finish', 'key', 'start', 'exit']) {
        assert.ok(ops.indexOf(op) >= 0, 'dev_vh.op enum 缺少 ' + op);
    }
    assert.deepEqual(Array.from(vh.inputSchema.required || []), ['op']);
    const SP = snapDef.inputSchema.properties;
    for (const k of ['targetId', 'name', 'maxWidth', 'keep', 'path', 'whole', 'format', 'offscreen']) {
        assert.ok(SP[k], 'dev_snap schema 缺少 ' + k);
    }
    assert.ok(SP.format.enum.indexOf('jpeg') >= 0 && SP.format.enum.indexOf('png') >= 0, 'dev_snap.format enum 应含 jpeg/png');
    /* 非法参数：按 op 校验、零副作用 */
    const st0 = svc.c.exec({ op: 'state' }).data;
    const items0 = JSON.stringify(st0.items);
    const bads = [
        [{ op: 'host', file: '/A.js', force: 'yes' }, /force|参数无效/],
        [{ op: 'host', file: '/A.js', force: 1 }, /force|参数无效/],
        [{ op: 'banwake', mode: 'bad' }, /mode|参数无效/],
        [{ op: 'banwake', on: 'maybe' }, /on|参数无效/],
        [{ op: 'snap', maxWidth: -1 }, /maxWidth|参数无效/],
        [{ op: 'snap', maxWidth: 'abc' }, /maxWidth|参数无效/],
        [{ op: 'snap', keep: 'maybe' }, /keep|参数无效/],
        [{ op: 'snap', format: 'gif' }, /format|参数无效/],
        [{ op: 'host', file: '/A.js', targetId: 123 }, /targetId|参数无效/],
        [{ op: 'tap', text: 'x', offscreen: 'yes' }, /offscreen|参数无效/],
        [{ op: 'snap', maxPixels: 0 }, /maxPixels|参数无效/],
        [{ op: 'snap', memBudgetMb: -1 }, /memBudgetMb|参数无效/]
    ];
    for (const b of bads) {
        const res = api.c.handle('dev_vh', b[0]);
        expectHandleError(res, b[1], 'schema validate ' + JSON.stringify(b[0]));
        const stNow = svc.c.exec({ op: 'state' }).data;
        assert.equal(JSON.stringify(stNow.items), items0, '非法参数不得产生副作用: ' + JSON.stringify(b[0]));
        assert.equal(stNow.hideHost, st0.hideHost);
        assert.equal(stNow.transMode, st0.transMode);
    }
    /* 未知 op 明确失败、零副作用 */
    const rUnknown = api.c.handle('dev_vh', { op: 'no_such_op' });
    expectHandleError(rUnknown, /未知指令|失败/, 'unknown op');
    assert.equal(JSON.stringify(svc.c.exec({ op: 'state' }).data.items), items0);
    /* 合法参数进入服务端并生效 */
    const rState = api.c.handle('dev_vh', { op: 'state' });
    assert.notEqual(rState.isError, true, '合法 state 应成功: ' + String(rState.text).slice(0, 120));
    const rSnap = api.c.handle('dev_vh', { op: 'snap', format: 'png', keep: true, maxWidth: 50, path: '/out/valid.png', targetId: 'act-1' });
    assert.notEqual(rSnap.isError, true, '合法 snap 参数应成功: ' + String(rSnap.text).slice(0, 160));
    assert.ok(rSnap.image);
    assert.equal(rSnap.mime, 'image/png');
    assert.ok(media.exists('/out/valid.png'));
    assert.equal(media.entry('/out/valid.png').w, 100, '原图按原尺寸保存（100x100），缩图只用于回传');
    assert.match(String(rSnap.text), /回图 50x50/, 'maxWidth=50 回图应等比缩到 50x50');
});

test('T13: schema/description format defaults match implementation (JPEG default, explicit PNG)', () => {
    const api = createEnv(true);
    const vh = api.c.DEFS.find(d => d.name === 'dev_vh');
    const snapDef = api.c.DEFS.find(d => d.name === 'dev_snap');
    const snapFmt = String(snapDef.inputSchema.properties.format.description || '');
    const snapKeep = String(snapDef.inputSchema.properties.keep.description || '');
    const vhFmt = String(vh.inputSchema.properties.format.description || '');
    const issues = [];
    if (!/jpeg[\s\S]*默认|默认[\s\S]*jpeg/.test(snapFmt)) issues.push('dev_snap.format 描述未说明默认 jpeg');
    if (!/JPEG|jpeg/.test(String(snapDef.description || ''))) issues.push('dev_snap.description 仍写“直接返回 PNG”，与默认 JPEG 不一致');
    if (!/jpeg[\s\S]*默认|默认[\s\S]*jpeg/.test(vhFmt)) issues.push('dev_vh.format 描述仍写“png(默认)”，但 MCP snap 默认 jpeg');
    if (/原尺寸 PNG/.test(snapKeep)) issues.push('dev_snap.keep 描述仍写“原尺寸 PNG”，与默认 JPEG 不一致');
    assert.deepEqual(issues, [], 'schema/描述与实现不一致：' + issues.join('；'));
});

test('T13: same input via direct API (ask) vs MCP (handle) — fields/format/keep/budget/error consistent; dev_snap and dev_vh snap agree', () => {
    const media = createMedia();
    const v = mkLargeView(320, 240);
    const items = [mkActItem('/A.js', 1, { name: 'A页', targetId: 'act-1', hosted: true, hostState: 'hosted', v: v, vw: 320, vh: 240 })];
    const { svc, api } = wiredEnvWithItems(items, { media: media });
    /* 1) 显式 png + path：直调 ask 与 MCP 字段一致 */
    const direct = api.c.ask('snap', { name: 'A页', format: 'png', path: '/out/direct.png' }, 5000);
    assert.equal(direct.__err, undefined, '直调 ask snap 应成功: ' + direct.__err);
    assert.equal(direct.path, '/out/direct.png');
    assert.equal(direct.format, 'png');
    assert.equal(direct.w, 320); assert.equal(direct.h, 240);
    assert.ok(media.exists('/out/direct.png'));
    const mcp = api.c.handle('dev_vh', { op: 'snap', name: 'A页', format: 'png', path: '/out/mcp.png' });
    assert.notEqual(mcp.isError, true, 'MCP snap 应成功: ' + String(mcp.text).slice(0, 160));
    assert.ok(mcp.image); assert.equal(mcp.mime, 'image/png');
    assert.match(String(mcp.text), /\/out\/mcp\.png/);
    assert.ok(media.exists('/out/mcp.png'));
    assert.equal(media.entry('/out/mcp.png').format, 'png');
    assert.equal(media.entry('/out/mcp.png').w, direct.w);
    assert.equal(media.entry('/out/mcp.png').h, direct.h);
    /* 2) 默认格式：同一输入直调 ask 与 MCP dev_snap 都应为 JPEG */
    const directDef = api.c.ask('snap', { name: 'A页' }, 5000);
    assert.equal(directDef.__err, undefined);
    assert.equal(directDef.format, 'jpeg', '直调默认格式应与 MCP 默认 JPEG 一致');
    const mcpDef = api.c.handle('dev_snap', { name: 'A页' });
    assert.notEqual(mcpDef.isError, true, 'MCP dev_snap 默认应成功: ' + String(mcpDef.text).slice(0, 160));
    assert.ok(mcpDef.image);
    assert.equal(mcpDef.mime, 'image/jpeg');
    assert.match(String(mcpDef.text), /jpeg/);
    /* 3) dev_snap 与 dev_vh{op:snap} 同输入一致 */
    const s1 = api.c.handle('dev_snap', { name: 'A页', format: 'png' });
    const s2 = api.c.handle('dev_vh', { op: 'snap', name: 'A页', format: 'png' });
    assert.ok(s1.image && s2.image);
    assert.equal(s1.mime, 'image/png'); assert.equal(s2.mime, 'image/png');
    assert.match(String(s1.text), /320x240 png/);
    assert.match(String(s2.text), /320x240 png/);
    /* 4) 等待/预算语义：同一显式 timeoutMs 与默认预算下，直调 ask 与 MCP 发出的请求预算一致 */
    api.requests.length = 0;
    api.c.ask('snap', { name: 'A页', format: 'png' }, 1500);
    const directReq = api.requests[api.requests.length - 1];
    api.requests.length = 0;
    api.c.handle('dev_vh', { op: 'snap', name: 'A页', format: 'png', timeoutMs: 1500, keep: false });
    const mcpReq = api.requests[api.requests.length - 1];
    assert.equal(directReq.budgetMs, 1500);
    assert.equal(mcpReq.budgetMs, directReq.budgetMs, '显式期限：直调 ask 与 MCP 请求预算应一致');
    api.requests.length = 0;
    api.c.ask('snap', { name: 'A页', format: 'png' }, undefined);
    const dDefReq = api.requests[api.requests.length - 1];
    api.requests.length = 0;
    api.c.handle('dev_vh', { op: 'snap', name: 'A页', format: 'png', keep: false });
    const mDefReq = api.requests[api.requests.length - 1];
    assert.equal(dDefReq.budgetMs, mDefReq.budgetMs, '默认等待/预算：直调 ask 与 MCP 应一致');
    /* 5) 错误语义一致：query 找不到目标 */
    const dErr = api.c.ask('query', { name: '不存在' }, 3000);
    assert.ok(dErr.__err, '直调应返回错误');
    const mErr = api.c.handle('dev_vh', { op: 'query', name: '不存在' });
    expectHandleError(mErr, /失败/, 'mcp query error');
    assert.ok(String(mErr.text).indexOf(String(dErr.__err)) >= 0, 'MCP 错误文本应包含同一服务端错误：' + mErr.text + ' vs ' + dErr.__err);
    /* 6) 错误语义一致：snap 压缩阶段失败 */
    media.ctl.compressMode = 'throw';
    const dErr2 = api.c.ask('snap', { name: 'A页', format: 'png' }, 3000);
    assert.ok(dErr2.__err && /截图压缩失败/.test(dErr2.__err), '直调应返回截图压缩失败: ' + JSON.stringify(dErr2));
    const mErr2 = api.c.handle('dev_vh', { op: 'snap', name: 'A页', format: 'png' });
    expectHandleError(mErr2, /截图压缩失败/, 'mcp snap compress error');
    assert.equal(mErr2.image, undefined);
    assert.ok(media.exists('/out/direct.png'), '其他请求失败不得删除此前保留的原图');
    /* 7) 留图语义：MCP keep:false 默认清理自己的临时图；path/keep 保留；直调显式 path 同样保留 */
    media.ctl.compressMode = 'ok';
    media.ctl.removed.length = 0;
    const mKeep = api.c.handle('dev_snap', { name: 'A页', keep: true });
    assert.notEqual(mKeep.isError, true, 'keep:true 应成功: ' + String(mKeep.text).slice(0, 160));
    assert.match(String(mKeep.text), /原图已保留/);
    assert.equal(media.ctl.removed.length, 0, 'keep:true 不得删除原图');
    const mDrop = api.c.handle('dev_snap', { name: 'A页' });
    assert.notEqual(mDrop.isError, true);
    assert.equal(media.ctl.removed.length, 1, 'MCP 默认不保留，应只清理本次临时图');
    assert.ok(media.exists('/out/direct.png'), '保留的显式 path 文件不受清理影响');
});

/* ============================================================
 * 待离屏/端到端清单（模拟无法替代的真机 Rhino 验证）
 * ============================================================ */
test('INFO: 真机 Rhino 离屏/端到端待验项清单（不做断言，仅输出建议）', () => {
    const todo = [
        'T09/C16 真实长图 1080x20000 内存峰值/降采样：在专用脚本里真实 createBitmap+compress，记录 PSS/bitmap 峰值、输出尺寸与回收；模拟只验证预算逻辑与分配尺寸。',
        'T09 回图侧全解码避免（bounds + inSampleSize / 原编码复用）：修复后需在真机对 1080x20000 JPEG 用 maxWidth=540 实测内存峰值，并核对回图字节与 mime。',
        'T10 缩放/平移/遮挡/嵌套滚动/横滚：在 Rhino 离屏真实 ScrollView/嵌套容器/scale 容器上回读 getGlobalVisibleRect、query 坐标，并用真实点击计数/焦点回读验证（模拟只验证坐标公式与路由）。',
        'T11 逐帧手势：在 Rhino 离屏真实 View 上记录每次 dispatchTouchEvent 的 SystemClock 时间/中间帧/最终 scrollY；验证长按不补单击、失焦/取消/返回 false/异常、浮窗拖拽与手柄实时跟手不被破坏。',
        'T12 弹窗：真实 Dialog/PopupWindow 的首次空 content→填入、同数量替换、两个弹窗交错关闭、主动折叠、透明转不透明失败、dismiss 后无空框/幽灵项；host 透明恢复与 FLAG_DIM_BEHIND/触摸性需真机核对。',
        'T13 state/MCP：真机 state 文本与 MCP 工具返回核对 targetId/阶段/live/实际透明隐藏/失败原因/直连计数；dev_vh、dev_snap schema 与 MCP 客户端实际 schema 校验对齐。',
        'T16 端到端回归：启动→托管→查询→点击/滚动/填字→截图→还原→退出→重启，含弹窗、多实例、失败注入。'
    ];
    for (const t of todo) notes.push(t);
    assert.ok(todo.length > 0);
});

/*__APPEND__*/

/* ============================ 运行器 ============================ */
let passed = 0;
const failed = [];
for (const t of tests) {
    try {
        t.fn();
        passed++;
        console.log('PASS: ' + t.name);
    } catch (e) {
        failed.push({ name: t.name, err: e });
        console.error('FAIL: ' + t.name);
        console.error(e);
        process.exitCode = 1;
    }
}
console.log('');
console.log('Batch 3 Summary: ' + passed + '/' + tests.length + ' passed, ' + failed.length + ' failed');
console.log('service.js mtime=' + SVC_MTIME + ' | api.js mtime=' + API_MTIME);
if (failed.length) {
    console.log('失败用例：');
    for (const f of failed) console.log('  - ' + f.name + ' :: ' + String(f.err && f.err.message ? f.err.message : f.err).split('\n')[0]);
}
if (notes.length) {
    console.log('');
    console.log('待离屏/端到端验证建议：');
    for (const n of notes) console.log('  - ' + n);
}
