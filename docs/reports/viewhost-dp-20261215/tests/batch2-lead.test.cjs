"use strict";
/*
 * ViewHost-DP 修复 · Lead 补充自测（T05–T08/T13：托管/回滚/还原/关窗/慢批/pngToBase64）
 * 由 Lead 编写，复用 batch3 的模拟控件与抽取器（仅作补充证据；主验收见 batch2/batch3）。
 * 原 Batch 3 回归（T09–T13）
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
        '\nvar folded = false;\n' + src.slice(winEnd + winEndNeedle.length, bootStart);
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
    const env = { isApi, media, logs, stopped, launched, focusLog, props, state: st, uiMode };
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
        panel: { setVisibility() { }, getVisibility() { return 0; } },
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

function patchHostEnv(env) {
    const c = env.c;
    function FL(ctx) { return new Group('FrameLayout'); }
    FL.LayoutParams = class { constructor(w, h) { this.width = w; this.height = h; } };
    c.android.widget.FrameLayout = FL;
    c.android.util = c.android.util || {};
    c.android.util.TypedValue = { COMPLEX_UNIT_SP: 2 };
    c.java.lang.Boolean = { TRUE: true, FALSE: false };
    const TV = c.android.widget.TextView;
    for (const m of ['setGravity', 'setTextSize', 'setTextColor']) if (!TV.prototype[m]) TV.prototype[m] = function () {};
    c.hideHost = false;
    c.layout = function (light, pendingItem) {
        let hs = c.hostedItems();
        if (pendingItem && !pendingItem.dead && !pendingItem.restoring && !pendingItem.live && pendingItem.v && pendingItem.wrap) {
            if (hs.indexOf(pendingItem) < 0) hs.push(pendingItem);
        }
        for (const it of hs) {
            if (!it.wrap) return false;
            if (it.wrap.getParent && it.wrap.getParent() === c.win.hostArea) continue;
            c.win.hostArea.addView(it.wrap, {});
        }
        return true;
    };
    return c;
}
function mkPageItem(file, id, view, extra) {
    const v = view || new Group('LinearLayout', [new TextView('page')]);
    const cv = extra && extra.cv ? extra.cv : new Group('Content', [v]);
    return mkActItem(file, id, Object.assign({ v: v, cv: cv, vw: 100, vh: 50 }, extra || {}));
}

test('T05/C29: queued expired request is dropped with explicit reply and zero side effects', () => {
    const env = createEnv(false); const c = env.c;
    const it = mkActItem('/A.js', 1, { hosted: true });
    let touched = 0; c.sendTouch = () => { touched++; return { dispatched: true, consumed: true }; };
    c.reg = [it]; c.cur = 0;
    const now = env.now();
    c.props.set('viewhost.req.31', JSON.stringify({ seq: 31, op: 'tap', x: 5, y: 5, ts: now - 5000, sentMono: now - 5000, budgetMs: 2000, reqId: 'rq-exp' }));
    c.props.set('viewhost.wake', 'wake-q1');
    c.poll();
    assert.equal(touched, 0, 'expired tap must not dispatch');
    const res = JSON.parse(c.props.get('viewhost.res.31'));
    assert.ok(res.err && /过期/.test(res.err), 'should reply expired: ' + JSON.stringify(res));
});

test('T05/C25: UI timeout cancels queued write; releasing UI queue does not write', () => {
    const env = createEnv(false, { uiMode: 'queue' }); const c = env.c;
    const ed = new EditText('hint', 'orig');
    const it = mkActItem('/A.js', 1, { hosted: true, v: ed, cv: new Group('Content', [ed]) });
    c.reg = [it]; c.cur = 0;
    c.sleep = function (ms) { env.state.clockVal += Math.max(0, Number(ms) || 0); };
    const now = env.now();
    const r = c.exec({ op: 'setText', index: 0, value: 'SHOULD_NOT_WRITE', ts: now, sentMono: now, budgetMs: 50, reqId: 'rq-ui-to' });
    assert.ok(r.err, 'expect timeout error: ' + JSON.stringify(r));
    env.flushUi();
    assert.equal(ed.getText(), 'orig', 'queued write must not execute after timeout');
});

test('T05/X04: long-press dispatch error returns error (no hit success)', () => {
    const env = createEnv(false); const c = env.c;
    const btn = new TextView('长按我'); btn.w = 80; btn.h = 40; btn.clickable = true; btn.vis = 0;
    let ups = 0;
    btn.dispatchTouchEvent = function (e) { if (e.getAction() === 1) { ups++; throw new Error('up dispatch boom'); } return true; };
    const it = mkActItem('/A.js', 1, { hosted: true, v: new Group('Root', [btn]) });
    c.reg = [it]; c.cur = 0;
    const r = c.exec({ op: 'tap', text: '长按我', longPress: true });
    assert.ok(r.err, 'should error: ' + JSON.stringify(r));
    assert.match(String(r.err), /boom|失败|超时/);
    assert.equal(ups, 1, 'UP was attempted once');
    assert.equal(r.data, null, 'must not report hit success');
});

test('T05: duplicate reqId executes once and returns cached data', () => {
    const env = createEnv(false); const c = env.c;
    const ed = new EditText('hint', '');
    const it = mkActItem('/A.js', 1, { hosted: true, v: ed, cv: new Group('Content', [ed]) });
    c.reg = [it]; c.cur = 0;
    let writes = 0; const origSet = ed.setText.bind(ed); ed.setText = function (v) { writes++; return origSet(v); };
    const r1 = c.exec({ op: 'setText', index: 0, value: 'x', reqId: 'dup-lead' });
    const r2 = c.exec({ op: 'setText', index: 0, value: 'x', reqId: 'dup-lead' });
    assert.equal(r1.err, null); assert.equal(r2.err, null);
    assert.equal(writes, 1, 'duplicate reqId must not re-execute');
    assert.deepEqual(r2.data, r1.data);
});

test('T06/C01-C02: precheck reject with hosted A leaves A intact & B untouched; no false success', () => {
    const env = createEnv(false); const c = patchHostEnv(env);
    const aView = new Group('LinearLayout', [new TextView('A')]);
    const itA = mkPageItem('/A.js', 1, aView);
    const bView = new Group('ComposeView');
    const itB = mkActItem('/B.js', 2, { v: bView, cv: new Group('Content', [bView]), vw: 90, vh: 40 });
    c.reg = [itA, itB]; c.cur = 0;
    const ra = c.exec({ op: 'host', targetId: itA.targetId });
    assert.equal(ra.err, null, 'A host should succeed: ' + JSON.stringify(ra));
    assert.equal(ra.data.mounted, true);
    const wrapA = itA.wrap; const cvA = itA.cv;
    assert.equal(aView.getParent(), wrapA);
    assert.equal(wrapA.getParent(), c.win.hostArea);
    const rb = c.exec({ op: 'host', targetId: itB.targetId });
    assert.ok(rb.err && /Compose/.test(rb.err), 'B must be rejected: ' + JSON.stringify(rb));
    assert.equal(itB.hosted, false);
    assert.equal(itB.wrap, undefined, 'rejected B must not get a wrap');
    assert.equal(bView.getParent(), itB.cv, 'B stays in original parent');
    assert.equal(aView.getParent(), wrapA, 'A view still mounted in own wrap');
    assert.equal(wrapA.getParent(), c.win.hostArea, 'A wrap still in hostArea');
    assert.equal(cvA.getChildCount(), 1, 'A placeholder remains in cv');
});

test('T06/C07-C08: blockedFor bound, tree swap re-evaluated; Compose after depth/AndroidX; truncation unknown; force only once', () => {
    const env = createEnv(false); const c = patchHostEnv(env);
    const bView = new Group('ComposeView');
    const itB = mkActItem('/B.js', 2, { v: bView, cv: new Group('Content', [bView]) });
    c.reg = [itB]; c.cur = 0;
    const r1 = c.exec({ op: 'host', targetId: itB.targetId });
    assert.ok(r1.err);
    assert.equal(itB.blockedFor, c.akey(bView), 'first reject binds blockedFor to the tree');
    const newV = new Group('LinearLayout', [new TextView('ok')]);
    itB.v = newV; itB.cv = new Group('Content', [newV]);
    const r2 = c.exec({ op: 'host', targetId: itB.targetId });
    assert.equal(r2.err, null, 'tree swap must re-evaluate & succeed: ' + JSON.stringify(r2));
    assert.equal(itB.hosted, true);
    // Compose behind 9 AndroidX nodes at depth 19
    let root = new Group('Root'), cur = root;
    for (let i = 0; i < 9; i++) { const g = new Group('androidx.recyclerview.widget.RecyclerView'); cur.addView(g); cur = g; }
    for (let i = 0; i < 10; i++) { const g = new Group('android.widget.FrameLayout'); cur.addView(g); cur = g; }
    const cvw = cur.addView(new Group('ComposeView'));
    const pc = c.precheck(root);
    assert.equal(pc.ok, false); assert.equal(pc.reason, 'compose');
    // truncation => unknown, not movable by default
    c.MAX_PRECHECK_NODES = 8;
    const wide = new Group('Root'); for (let i = 0; i < 20; i++) wide.addView(new TextView('t' + i));
    const pct = c.precheck(wide);
    assert.equal(pct.ok, false); assert.equal(pct.unknown, true);
    const itT = mkActItem('/T.js', 3, { v: wide, cv: new Group('Content', [wide]) });
    c.reg.push(itT);
    const rNo = c.exec({ op: 'host', targetId: itT.targetId });
    assert.ok(rNo.err, 'over-budget precheck must not host by default');
    const rBadForce = c.exec({ op: 'host', targetId: itT.targetId, force: 'yes' });
    assert.ok(rBadForce.err && /force/.test(rBadForce.err));
    const rForce = c.exec({ op: 'host', targetId: itT.targetId, force: true });
    assert.equal(rForce.err, null, 'explicit force:true hosts once: ' + JSON.stringify(rForce));
    assert.equal(itT.force, undefined, 'force must not persist on item');
    c.MAX_PRECHECK_NODES = 4000;
});

test('T06/X01: hostWindow precheck reject errors (no reused); real reuse reports mounted', () => {
    const env = createEnv(false); const c = patchHostEnv(env);
    const content = new Group('ContentFrame', [new Group('ComposeView')]);
    const decor = new Group('com.android.internal.policy.DecorView'); decor.content = content; decor.child = content.getChildAt(0);
    decor.findViewById = rid => (rid === 12345 ? content : null); decor.equals = o => o === decor;
    const win = mkWinItem(decor, { id: 1 }); win.winIdx = 0;
    c.reg = [win];
    c.winTable = () => ({ views: { size: () => 1, get: () => decor }, params: { get: () => ({ type: 2038 }) } });
    const r1 = c.exec({ op: 'hostWindow', index: 0 });
    assert.ok(r1.err && /Compose|托管/.test(r1.err), 'reject must error: ' + JSON.stringify(r1));
    assert.notEqual(r1.data && r1.data.reused, true, 'must not report reused:true');
    // normal popup -> real host then reuse
    const content2 = new Group('ContentFrame', [new TextView('ok')]);
    const decor2 = new Group('com.android.internal.policy.DecorView'); decor2.content = content2; decor2.child = content2.getChildAt(0);
    decor2.findViewById = rid => (rid === 12345 ? content2 : null); decor2.equals = o => o === decor2;
    const win2 = mkWinItem(decor2, { id: 2 }); win2.winIdx = 0;
    c.reg = [win2];
    c.winTable = () => ({ views: { size: () => 1, get: () => decor2 }, params: { get: () => ({ type: 2038 }) } });
    const r2 = c.exec({ op: 'hostWindow', index: 0 });
    assert.equal(r2.err, null, 'hostWindow should mount: ' + JSON.stringify(r2));
    assert.equal(r2.data.mounted, true);
    const r3 = c.exec({ op: 'hostWindow', index: 0 });
    assert.equal(r3.err, null);
    assert.equal(r3.data.reused, true); assert.equal(r3.data.mounted, true);
});

test('T06/X03 + fake-hosted: launch reuse host:false does not host/wait; un-mounted hosted is not reused', () => {
    const env = createEnv(false); const c = patchHostEnv(env);
    env.media.putEntry('/A.js', { bytes: Buffer.from('//A'), text: true });
    const itA = mkActItem('/A.js', 1);
    c.reg = [itA];
    let hostCalls = 0; c.doHost = () => { hostCalls++; return true; };
    const t0 = env.now();
    const r = c.exec({ op: 'launch', file: '/A.js', host: false });
    assert.equal(r.err, null, JSON.stringify(r));
    assert.equal(r.data.reused, true); assert.equal(r.data.hosted, false);
    assert.equal(hostCalls, 0, 'host:false must not trigger doHost');
    assert.ok(env.now() - t0 < 500, 'host:false must not wait for hosted');
    // fake hosted (no wrap / not in hostArea) must not report reused:true
    const realLayout = c.layout;
    let rAny = c.exec({ op: 'host', targetId: itA.targetId });
    assert.notEqual(rAny.data && rAny.data.reused, true, 'unmounted fake-hosted must not reuse-success: ' + JSON.stringify(rAny));
});

test('T07/C27: unhost addView failure keeps refs/anchors; retry restores index/scale/pivot and keeps app listener B', () => {
    const env = createEnv(false); const c = patchHostEnv(env);
    const v = new Group('LinearLayout', [new TextView('A')]); v.scaleX = 0.7; v.pivotY = 17; v.setOnTouchListener('APP_B');
    const sib = new TextView('sib');
    const cv = new Group('Content', [sib, v]);
    const it = mkActItem('/A.js', 1, { v: v, cv: cv, vw: 100, vh: 50 });
    c.reg = [it]; c.cur = 0;
    const rh = c.exec({ op: 'host', targetId: it.targetId });
    assert.equal(rh.err, null, JSON.stringify(rh));
    let fails = 2; const origAdd = cv.addView.bind(cv);
    cv.addView = function (child, idx) { if (fails > 0) { fails--; throw new Error('addView fail'); } return origAdd(child, idx); };
    const ru = c.exec({ op: 'unhost', targetId: it.targetId });
    assert.ok(ru.err, 'unhost should report failure: ' + JSON.stringify(ru));
    assert.match(String(ru.err), /放回|失败|可重试/);
    assert.equal(v.getParent(), it.wrap, 'view kept in wrap');
    assert.equal(it.hosted, true, 'still hosted/recoverable');
    assert.ok(it.origSnapshot, 'snapshot kept for retry');
    assert.ok(cv.getTag(c.TAG_HELD), 'anchor kept');
    const ru2 = c.exec({ op: 'unhost', targetId: it.targetId });
    assert.equal(ru2.err, null, 'retry should succeed: ' + JSON.stringify(ru2));
    assert.equal(v.getParent(), cv);
    assert.equal(cv.getChildAt(0), sib); assert.equal(cv.getChildAt(1), v, 'index restored');
    assert.equal(v.scaleX, 0.7); assert.equal(v.pivotY, 17);
    assert.equal(v.touchListener, 'APP_B', 'app listener preserved');
    assert.equal(cv.getTag(c.TAG_HELD), null, 'anchor cleared after success');
    const ru3 = c.exec({ op: 'unhost', targetId: it.targetId });
    assert.ok(ru3.err, 'repeat unhost reports not hosted');
    assert.equal(v.getParent(), cv, 'repeat unhost does not lose view');
});

test('T07/C33: restoreAll only restores touched A; unrelated B gets zero alpha/foreground calls', () => {
    const env = createEnv(false); const c = patchHostEnv(env);
    const itA = mkPageItem('/A.js', 1);
    const itB = mkPageItem('/B.js', 2);
    c.reg = [itA, itB]; c.cur = 0;
    assert.equal(c.exec({ op: 'host', targetId: itA.targetId }).err, null);
    const alphaActors = [], frontActors = [];
    c.setActAlpha = (a) => { alphaActors.push(a); return true; };
    c.bringToFront = (a) => { frontActors.push(a); return true; };
    const r = c.exec({ op: 'restore' });
    assert.equal(r.err, null, JSON.stringify(r));
    assert.equal(itA.hosted, false);
    assert.equal(alphaActors.length, 0, 'no alpha writeback needed for untouched items');
    assert.equal(frontActors.length, 0, 'no foreground pull needed for untouched items');
    assert.equal(itB.hosted, false);
});

test('T07: layout failure rolls back view to original parent (no half-hosted state)', () => {
    const env = createEnv(false); const c = patchHostEnv(env);
    const v = new Group('LinearLayout', [new TextView('A')]); v.scaleX = 0.6;
    const cv = new Group('Content', [v]);
    const it = mkActItem('/A.js', 1, { v: v, cv: cv, vw: 100, vh: 50 });
    c.reg = [it]; c.cur = 0;
    c.layout = () => false;
    const r = c.exec({ op: 'host', targetId: it.targetId });
    assert.ok(r.err, 'host must fail: ' + JSON.stringify(r));
    assert.equal(it.hosted, false);
    assert.equal(v.getParent(), cv, 'view restored to original parent');
    assert.equal(cv.getChildAt(0), v);
    assert.equal(v.scaleX, 0.6, 'scale restored');
    assert.equal(cv.getTag(c.TAG_HELD), null, 'anchor cleared');
    assert.equal(c.win.hostArea.getChildCount(), 0, 'no wrap left in hostArea');
});

test('T07/C06: silent hide is target-only and respects hideHost=false', () => {
    const env = createEnv(false); const c = patchHostEnv(env);
    function mkAct(file) {
        const attrs = { alpha: 1 }; let moved = 0;
        return { id: file, getClass: () => ({ getSimpleName: () => 'ScriptExecuteActivity', getDeclaredField: () => ({ setAccessible() {}, get: () => file }) }),
            getWindow: () => ({ getAttributes: () => attrs, setAttributes: v => Object.assign(attrs, v), getDecorView: () => new Group('Decor') }),
            moveTaskToBack: () => { moved++; return true; }, _attrs: attrs, moved: () => moved };
    }
    c.hideHost = true; c.silentUntil = env.now() + 10000; c.silentTargetFk = '/A.js';
    const aA = mkAct('/A.js'), aB = mkAct('/B.js'), aU = mkAct(null);
    c.hideNewActivity(aB, true); c.hideNewActivity(aU, true);
    assert.equal(aB._attrs.alpha, 1, 'other script must not be hidden');
    assert.equal(aU._attrs.alpha, 1, 'unattributed activity must not be hidden');
    c.hideNewActivity(aA, true);
    assert.equal(aA._attrs.alpha, 0, 'target hidden');
    const aA2 = mkAct('/A.js'); c.hideHost = false;
    c.hideNewActivity(aA2, true);
    assert.equal(aA2._attrs.alpha, 1, 'hideHost=false respected');
    c.hideHost = true; c.silentTargetFk = '';
    const aA3 = mkAct('/A.js'); c.hideNewActivity(aA3, true);
    assert.equal(aA3._attrs.alpha, 1, 'no target => no hide');
});

test('T08: shutdown order is unregister -> restore -> close -> dropLease -> exit; lease released last', () => {
    const env = createEnv(false); const c = env.c;
    const order = [];
    c.unregisterAutoHide = () => order.push('unregister');
    c.restoreAll = () => { order.push('restore'); return { ok: true, restored: 0, failed: 0, errors: [] }; };
    c.win = { close: () => order.push('close') };
    c.dropLease = () => order.push('dropLease');
    c.exit = () => order.push('exit');
    c.shutdown();
    assert.deepEqual(order, ['unregister', 'restore', 'close', 'dropLease', 'exit']);
    assert.equal(c.shuttingDown, true);
    assert.equal(c.shutdownCompleted, true);
    const r = c.exec({ op: 'banwake', on: false });
    assert.ok(r.err, 'no new side effects after exit');
});

test('T13: state exposes hostState/liveCount/transparent/hostError; api fmt/DEFS/validateArgs/aligned', () => {
    const env = createEnv(false); const c = patchHostEnv(env);
    const itA = mkPageItem('/A.js', 1);
    const live = { kind: 'win', name: 'W·Live', targetId: 'win-live', seq: 99, live: true, hosted: true, hostState: 'live', decor: new Group('DecorView'), v: new Group('Content'), file: '/A.js', hiddenBySelf: false, translucent: false, dead: false };
    c.reg = [itA, live]; c.cur = 0;
    assert.equal(c.exec({ op: 'host', targetId: itA.targetId }).err, null);
    const st = c.exec({ op: 'state' });
    assert.equal(st.err, null, JSON.stringify(st));
    assert.equal(st.data.liveCount, 1); assert.equal(st.data.directCount, 1);
    assert.equal(st.data.transparent, false);
    const ia = st.data.items.find(x => x.targetId === itA.targetId);
    assert.ok(ia && ia.hostState === 'hosted' && ia.hostError === null && ia.live === false, JSON.stringify(ia));
    const il = st.data.items.find(x => x.targetId === 'win-live');
    assert.ok(il && il.hostState === 'live' && il.live === true, JSON.stringify(il));
    const api = createEnv(true); const ac = api.c;
    const props = ac.DEFS[0].inputSchema.properties;
    for (const k of ['force', 'mode', 'maxWidth', 'keep', 'targetId', 'offscreen', 'maxPixels', 'memBudgetMb']) assert.ok(props[k], 'dev_vh schema missing ' + k);
    assert.deepEqual(Array.from(props.mode.enum), ['opaque', 'translucent']);
    const e1 = ac.handle('dev_vh', { op: 'banwake', mode: 'bad', on: false });
    assert.equal(e1.isError, true); assert.match(String(e1.text), /mode/);
    const e2 = ac.handle('dev_snap', { maxWidth: -5 });
    assert.equal(e2.isError, true); assert.match(String(e2.text), /maxWidth/);
    const bad64 = ac.pngToBase64('/out/missing.png');
    assert.equal(bad64.ok, false); assert.equal(bad64.stage, '读取');
    const fmtText = ac.fmt('state', { data: { pid: 1, hosted: 1, liveCount: 1, current: 'A', currentTargetId: 'act-1', winW: 300, zoom: 1, scale: 1, folded: false, autoWin: true, hideHost: true, transparent: false, busy: null, items: [{ name: 'A', kind: 'act', hostState: 'hosted', targetId: 'act-1', hosted: true, hostError: 'boom', vw: 10, vh: 20, file: '/A.js', current: true }] } });
    assert.match(fmtText, /直连=1/); assert.match(fmtText, /\[act\/hosted\]/); assert.match(fmtText, /err:boom/);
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
console.log('Batch 2-lead Summary: ' + passed + '/' + tests.length + ' passed, ' + failed.length + ' failed');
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
