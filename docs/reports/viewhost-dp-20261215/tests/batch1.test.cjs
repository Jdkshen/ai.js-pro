'use strict';
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');

const VH_DIR = path.resolve(__dirname, '../viewhost');
const svcRaw = fs.readFileSync(path.join(VH_DIR, 'service.js'), 'utf8');
const apiRaw = fs.readFileSync(path.join(VH_DIR, 'api.js'), 'utf8');

function extractServiceForNode(src) {
    // Strip the startup IIFE (lease check calling exit()), the E4X rawWindow block, and the startup/main-loop tail
    const leaseStart = src.indexOf('(function () {\n    var _t0 = Date.now()');
    const leaseStartCrlf = src.indexOf('(function () {\r\n    var _t0 = Date.now()');
    const lStart = leaseStart >= 0 ? leaseStart : leaseStartCrlf;
    const leaseEnd = src.indexOf('var lastLease = Date.now();');
    const winStart = src.indexOf('var win = floaty.rawWindow(');
    const winEnd = src.indexOf('var folded = false;');
    const bootStart = src.indexOf('/* ================= 16. 启动 ================= */');
    assert(lStart > 0 && leaseEnd > lStart, 'lease block markers missing');
    assert(winStart > 0 && winEnd > winStart, 'rawWindow block markers missing');
    assert(bootStart > 0, 'boot block marker missing');
    return (
        src.slice(0, lStart) +
        '\nvar lastLease = Date.now();\n' +
        src.slice(leaseEnd + 'var lastLease = Date.now();'.length, winStart) +
        '\nvar win = { hostArea: { getChildCount: () => 0, getVisibility: () => 0, getHeight: () => 100 }, root: { getHeight: () => 200 } };\n' +
        src.slice(winEnd, bootStart) +
        '\nvar _lastWinFp = "", _lastWinN = -1;\n'
    );
}

const svcScript = new vm.Script(extractServiceForNode(svcRaw), { filename: 'service-extracted.js' });
const apiScript = new vm.Script(apiRaw, { filename: 'api.js' });

class View {
    constructor(name = 'View') {
        this.name = name;
        this.parent = null;
        this.tags = new Map();
        this.w = 100;
        this.h = 50;
        this.vis = 0;
        this.attached = true;
    }
    getParent() { return this.parent; }
    getTag(k) { return this.tags.has(k) ? this.tags.get(k) : null; }
    setTag(k, v) { if (v === null || v === undefined) this.tags.delete(k); else this.tags.set(k, v); }
    getWidth() { return this.w; }
    getHeight() { return this.h; }
    getVisibility() { return this.vis; }
    isAttachedToWindow() { return this.attached; }
    getScrollX() { return 0; }
    getScrollY() { return 0; }
    getLeft() { return 0; }
    getTop() { return 0; }
    isClickable() { return false; }
    getId() { return -1; }
    setLayoutParams() {}
    getGlobalVisibleRect(r) { if (r) { r.left = 0; r.top = 0; r.right = this.w; r.bottom = this.h; } return this.vis === 0; }
    getClass() { return { getName: () => this.name, getSimpleName: () => this.name }; }
    equals(other) { return this === other; }
}
class Group extends View {
    constructor(name = 'FrameLayout', children = []) {
        super(name);
        this.children = [];
        for (const c of children) this.addView(c);
    }
    getChildCount() { return this.children.length; }
    getChildAt(i) { return this.children[i]; }
    addView(v) {
        if (v.parent && v.parent !== this) throw new Error('already has parent');
        v.parent = this;
        this.children.push(v);
    }
    removeView(v) {
        const idx = this.children.indexOf(v);
        if (idx >= 0) {
            this.children.splice(idx, 1);
            v.parent = null;
        }
    }
}
class Edit extends View {
    constructor(hint = '', text = '') {
        super('android.widget.EditText');
        this._hint = hint;
        this._text = text;
    }
    getHint() { return this._hint; }
    getText() { return this._text; }
    setText(v) { this._text = String(v); }
    setSelection() {}
}
class KeyEvent {
    constructor(action, code) { this.action = action; this.code = code; this.recycled = false; }
    recycle() { this.recycled = true; }
}
KeyEvent.ACTION_DOWN = 0;
KeyEvent.ACTION_UP = 1;

function createEnv(isApi = false, opts = {}) {
    let clock = 100000;
    let nextObjId = 1;
    const idMap = new WeakMap();
    const objId = (v) => {
        if (!v || (typeof v !== 'object' && typeof v !== 'function')) return 0;
        if (v.id && typeof v.id === 'number') return v.id;
        if (!idMap.has(v)) idMap.set(v, ++nextObjId);
        return idMap.get(v);
    };
    const props = new Map();
    const logs = [];
    const stopped = [];
    const launched = [];
    const System = {
        identityHashCode: objId,
        getProperty: k => props.has(k) ? props.get(k) : null,
        setProperty: (k, v) => props.set(k, String(v)),
        clearProperty: k => props.delete(k),
        nanoTime: () => clock * 1e6,
        getProperties: () => ({ stringPropertyNames: () => ({ toArray: () => Array.from(props.keys()) }) })
    };
    const context = {
        Date: { now: () => clock },
        sleep: n => { clock += n; },
        props, logs, stopped, launched,
        console: { log: s => logs.push(String(s)) },
        module: { uri: '/views/viewhost/api.js', id: '/views/viewhost/service.js' },
        files: {
            exists: p => true,
            cwd: () => '/views/viewhost',
            dirname: x => path.posix.dirname(x)
        },
        device: { width: 1080, height: 2200 },
        android: {
            os: {
                Process: { myPid: () => 1234 },
                SystemClock: { uptimeMillis: () => clock },
                Looper: { getMainLooper: () => 'MAIN', myLooper: () => 'MAIN' },
                Handler: class { constructor(looper) { this.looper = looper; } post(r) { r.run(); } postAtFrontOfQueue(r) { r.run(); } }
            },
            content: { Context: { WINDOW_SERVICE: 'window' } },
            graphics: { Rect: class {}, Point: class { constructor() { this.x = 1080; this.y = 2200; } } },
            view: { View, ViewGroup: Group, KeyEvent, MotionEvent: { obtain: () => ({ recycle() {} }) } },
            widget: { EditText: Edit, FrameLayout: { LayoutParams: class {} } }
        },
        context: {
            getSystemService: () => ({ getDefaultDisplay: () => ({ getSize: pt => { pt.x = 1080; pt.y = 2200; } }) })
        },
        java: { lang: { System }, util: { HashMap: class extends Map { put(k, v) { this.set(k, v); } } },
            io: { File: class { constructor(p) { this.p = p; } exists() { return false; } getCanonicalPath() { return this.p; } } } },
        engines: {
            all: () => [],
            myEngine: () => ({ id: 10, getSource: () => isApi ? '/mock/main.js' : '/views/viewhost/service.js' }),
            execScriptFile: (f, cfg) => { launched.push({ file: f, cfg }); return { getEngine: () => ({ id: 55, getSource: () => f }) }; }
        },
        ...opts
    };
    vm.createContext(context);
    (isApi ? apiScript : svcScript).runInContext(context, { timeout: 2000 });
    if (!isApi) {
        Object.assign(context, {
            post: f => f(),
            sync: () => {},
            layout: () => {},
            scanActivities: () => ({ ok: true, list: [] }),
            dropItemListeners: () => {},
            focusEditText: () => {}
        });
    }
    return {
        c: context,
        advance: ms => { clock += ms; },
        now: () => clock
    };
}

const mkEngine = (envC, id, file) => ({
    id,
    getSource: () => file,
    forceStop: () => envC.stopped.push(id)
});

const mkActItem = (file, id = 1, extra = {}) => ({
    a: { id },
    kind: 'act',
    name: 'ScriptExecuteActivity',
    file,
    akey: id,
    seq: id,
    targetId: 'act-' + id,
    hosted: false,
    hosting: false,
    restoring: false,
    dead: false,
    v: new Group('LinearLayout'),
    ...extra
});

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

// ---- T01 Tests ----
test('T01 C19: unrelated service.js or path containing service.js does not hijack HOST_FILE', () => {
    const { c } = createEnv(true, {
        engines: {
            all: () => [
                { id: 99, getSource: () => '/unrelated/service.js' },
                { id: 88, getSource: () => '/other/service.js/helper.js' }
            ],
            myEngine: () => ({ id: 10, getSource: () => '/mock/main.js' }),
            execScriptFile: () => ({})
        }
    });
    assert.equal(c.HOST_FILE, '/views/viewhost/service.js');
});

test('T01 C20: ensure() only recognizes & stops own service instances, never unrelated service.js', () => {
    const { c } = createEnv(true);
    c.engines.all = () => [
        mkEngine(c, 99, '/unrelated/service.js'),
        mkEngine(c, 88, '/other/service.js/helper.js'),
        mkEngine(c, 5, '/views/viewhost/service.js')
    ];
    c.ask = () => ({ __err: 'timeout' });
    c.ensure();
    assert.deepEqual(Array.from(c.stopped), [5]);
});

test('T01 C21: ensure() re-checks heartbeat/lease after state probe timeout and avoids stopping recovered instance', () => {
    const { c, now } = createEnv(true);
    c.engines.all = () => [mkEngine(c, 5, '/views/viewhost/service.js')];
    c.ask = () => {
        c.sleep(5000);
        c.props.set('viewhost.lease.ts', String(now()));
        c.props.set('viewhost.lease.owner', JSON.stringify({
            serviceId: 'aijs.viewhost.service.v1',
            servicePath: '/views/viewhost/service.js',
            engineId: 5,
            ts: now()
        }));
        return { __err: 'timeout' };
    };
    const ok = c.ensure();
    assert.equal(ok, true);
    assert.deepEqual(Array.from(c.stopped), []);
    assert.equal(c.launched.length, 0);
});

test('T01 CMD.kill: never stops unrelated service.js or paths containing service.js', () => {
    const { c } = createEnv(false);
    c.engines.all = () => [
        mkEngine(c, 10, '/views/viewhost/service.js'),
        mkEngine(c, 11, '/views/viewhost/service.js'),
        mkEngine(c, 99, '/unrelated/service.js'),
        mkEngine(c, 88, '/dir/service.js/worker.js')
    ];
    const r = c.exec({ op: 'kill' });
    assert.equal(r.err, null);
    assert.equal(r.data.stopOthers, 1);
    assert.deepEqual(Array.from(c.stopped), [11]);
});

// ---- T02 Tests ----
test('T02 C04/C05: launch does not claim B or Dialog arriving first and never overwrites file', () => {
    const { c } = createEnv(false);
    const bItem = mkActItem('/B.js', 2);
    const winItem = { kind: 'win', name: 'W·DecorView', akey: 3, seq: 3, targetId: 'win-3', hosted: true, v: new Group('Decor') };
    let tick = 0;
    c.sync = () => {
        tick++;
        if (tick === 1) c.reg.push(winItem, bItem);
    };
    const r = c.exec({ op: 'launch', file: '/A.js', wait: 0.2, host: false });
    assert.ok(r.err);
    assert.equal(bItem.file, '/B.js');
    assert.equal(winItem.file, undefined);
});

test('T02 C14: launch timeout retry only stops its own launched engine and confirms exit, leaves manual instance #7 alone', () => {
    const { c } = createEnv(false);
    let engList = [
        mkEngine(c, 7, '/A.js'),
        mkEngine(c, 23, '/B.js')
    ];
    let execCount = 0;
    c.engines.all = () => engList;
    c.engines.execScriptFile = (f, cfg) => {
        c.launched.push({ f, cfg });
        execCount++;
        const id = execCount === 1 ? 55 : 56;
        const e = {
            id,
            getSource: () => f,
            forceStop: () => {
                c.stopped.push(id);
                engList = engList.filter(x => x.id !== id);
            }
        };
        engList.push(e);
        return { getEngine: () => e };
    };
    const r = c.exec({ op: 'launch', file: '/A.js', wait: 0.15 });
    assert.ok(r.err);
    assert.deepEqual(Array.from(c.stopped), [55]);
    assert.equal(execCount, 2);
});

test('T02 C24 & X10: unhosted explicit target rejected across all ops; live rejected by unhost regardless of selector', () => {
    const { c } = createEnv(false);
    const unhosted = mkActItem('/A.js', 1, { hosted: false });
    unhosted.v.dispatchKeyEvent = () => { throw new Error('must not dispatch'); };
    c.reg.push(unhosted);
    for (const op of [
        { op: 'query', file: '/A.js' },
        { op: 'snap', file: '/A.js' },
        { op: 'tap', file: '/A.js', x: 5, y: 5 },
        { op: 'swipe', file: '/A.js', x1: 1, y1: 1, x2: 10, y2: 10 },
        { op: 'key', file: '/A.js', value: 'enter' },
        { op: 'setText', file: '/A.js', index: 0, value: 'x' }
    ]) {
        const res = c.exec(op);
        assert.ok(res.err, `${op.op} should fail for unhosted target`);
    }
    // X10: live win with file
    const liveWin = {
        kind: 'win', name: 'W·DecorView', file: '/A.js', akey: 9, seq: 9, targetId: 'win-9',
        live: true, hosted: true, decor: new Group('Decor'), v: new Group('Content')
    };
    c.reg = [liveWin];
    assert.ok(c.exec({ op: 'unhost', name: liveWin.name }).err);
    assert.ok(c.exec({ op: 'unhost', file: liveWin.file }).err);
    assert.ok(c.exec({ op: 'unhost', targetId: liveWin.targetId }).err);
});

test('T02 X02: duplicate file items require targetId; conflicting name+file fails', () => {
    const { c } = createEnv(false);
    const a1 = mkActItem('/A.js', 1, { hosted: true });
    const a2 = mkActItem('/A.js', 2, { hosted: true });
    c.reg = [a1, a2];
    c.cur = 1;
    assert.equal(c.findItem('', '/A.js'), null);
    assert.equal(c.findItem('OtherName', '/A.js'), null);
    assert.equal(c.findItem('', '/A.js', 'act-2'), a2);
    const qAmbig = c.exec({ op: 'query', file: '/A.js' });
    assert.ok(qAmbig.err);
    const qConflict = c.exec({ op: 'query', name: 'OtherName', file: '/A.js' });
    assert.ok(qConflict.err);
    const qExact = c.exec({ op: 'query', file: '/A.js', targetId: 'act-2' });
    assert.equal(qExact.err, null);
    assert.equal(qExact.data.targetId, 'act-2');
});

test('T02 syncActivities: rebuild does not steal dead item file by class name alone', () => {
    const { c } = createEnv(false);
    const deadA = mkActItem('/A.js', 1, { dead: true, hosted: true });
    c.reg = [deadA];
    let hostCalled = 0;
    c.doHost = () => { hostCalled++; };
    const newAct = { getClass: () => ({ getSimpleName: () => 'ScriptExecuteActivity' }) };
    const newCv = new Group('Content', [new View('Child')]);
    c.scanActivities = () => ({ ok: true, list: [{ a: newAct, cv: newCv }] });
    c.syncActivities();
    assert.equal(hostCalled, 0);
    const added = c.reg.find(x => !x.dead);
    assert.equal(added.file, null);
});

// ---- T03 Tests ----
test('T03 C09-C13: unknown state never auto-finishes; dead attributed script does finish', () => {
    const stoppedRec = { getClass: () => ({ getDeclaredField: () => ({ setAccessible() {}, get: () => true }) }) };
    const runSweep = (file, rec, allFn, extraItem = {}) => {
        const { c, advance } = createEnv(false);
        let finishes = 0;
        const it = mkActItem(file, 1, extraItem);
        it.a.finish = () => finishes++;
        c.reg = [it];
        c.findActRecord = () => rec;
        c.engines.all = () => allFn(c);
        c.sweepZombieActivities();
        advance(5000);
        c.sweepZombieActivities();
        advance(5000);
        c.sweepZombieActivities();
        return finishes;
    };
    assert.equal(runSweep(null, {}, () => []), 0, 'C09');
    assert.equal(runSweep('/A.js', {}, c => [mkEngine(c, 1, '/A.js')]), 0, 'C10');
    assert.equal(runSweep(null, null, () => []), 0, 'C11');
    assert.equal(runSweep('/A.js', stoppedRec, () => { throw new Error('busy'); }), 0, 'C12');
    assert.equal(runSweep(null, stoppedRec, () => []), 0, 'C13 unattributed');
    assert.equal(runSweep('/dead.js', stoppedRec, () => []), 1, 'C13 attributed dead');
});

test('T03 C12 recovery: enumeration failure resets timer so recovery must wait full 6s', () => {
    const stoppedRec = { getClass: () => ({ getDeclaredField: () => ({ setAccessible() {}, get: () => true }) }) };
    const { c, advance } = createEnv(false);
    let finishes = 0, failEnum = false;
    const it = mkActItem('/dead.js', 1);
    it.a.finish = () => finishes++;
    c.reg = [it];
    c.findActRecord = () => stoppedRec;
    c.engines.all = () => { if (failEnum) throw new Error('enum fail'); return []; };
    c.sweepZombieActivities(); // t=0
    advance(4000);
    failEnum = true;
    c.sweepZombieActivities(); // failure resets timer
    failEnum = false;
    advance(3000);
    c.sweepZombieActivities(); // t=0 for fresh observation
    assert.equal(finishes, 0);
    advance(6100);
    c.sweepZombieActivities();
    assert.equal(finishes, 1);
});

test('T03 prune: never detaches live, never-hosted, or already-restored views from original parents', () => {
    const { c } = createEnv(false);
    const origLiveParent = new Group('DialogContent');
    const liveView = new View('LiveChild');
    origLiveParent.addView(liveView);
    const liveDead = { kind: 'win', name: 'W·Live', dead: true, live: true, hosted: true, v: liveView, decor: new Group('D') };

    const origUnhostedParent = new Group('ActContent');
    const unhostedView = new View('UnhostedChild');
    origUnhostedParent.addView(unhostedView);
    const neverHostedDead = mkActItem('/U.js', 2, { dead: true, hosted: false, v: unhostedView });

    const origRestoredParent = new Group('RestoredContent');
    const restoredView = new View('RestoredChild');
    origRestoredParent.addView(restoredView);
    const oldWrap = new Group('OldWrap');
    const restoredDead = mkActItem('/R.js', 3, { dead: true, hosted: false, wrap: oldWrap, v: restoredView });

    const hostedWrap = new Group('HostedWrap');
    const hostedView = new View('HostedChild');
    hostedWrap.addView(hostedView);
    c.win.hostArea = new Group('HostArea', [hostedWrap]);
    const hostedDead = mkActItem('/H.js', 4, { dead: true, hosted: true, wrap: hostedWrap, v: hostedView });

    c.reg = [liveDead, neverHostedDead, restoredDead, hostedDead];
    c.prune();

    assert.equal(origLiveParent.getChildCount(), 1, 'live view untouched');
    assert.equal(origUnhostedParent.getChildCount(), 1, 'never-hosted view untouched');
    assert.equal(origRestoredParent.getChildCount(), 1, 'restored view untouched');
    assert.equal(hostedWrap.getChildCount(), 0, 'hosted view detached from own wrap');
    assert.equal(c.win.hostArea.getChildCount(), 0, 'hosted wrap detached from hostArea');
});

// ---- T04 Tests ----
test('T04 C22/C23: code:66 & value:enter dispatch 66 without triggering back or double-back exit', () => {
    const { c } = createEnv(false);
    const dispatched = [];
    const it = mkActItem('/A.js', 1, { hosted: true });
    it.a.dispatchKeyEvent = e => { dispatched.push('a:' + e.code); return false; };
    it.v.dispatchKeyEvent = e => { dispatched.push('v:' + e.code); return false; };
    c.reg = [it];
    c.cur = 0;
    c.engines.all = () => [mkEngine(c, 7, '/A.js')];
    c.setExitOn('/A.js', true);

    const r1 = c.exec({ op: 'key', code: 66 });
    const r2 = c.exec({ op: 'key', value: 'enter' });
    assert.equal(r1.err, null);
    assert.equal(r2.err, null);
    assert.equal(r1.data.code, 66);
    assert.equal(r1.data.consumed, false);
    assert.deepEqual(dispatched, ['v:66', 'v:66', 'v:66', 'v:66']);
    assert.deepEqual(Array.from(c.stopped), []);

    // Conflicting value and code rejected with zero side effects
    const rBad = c.exec({ op: 'key', value: 'back', code: 66 });
    assert.ok(rBad.err);
    assert.equal(dispatched.length, 4);
});

test('T04 X05/X06/X07: 24 EditTexts full search, exact index 23, reject invalid/conflicting/duplicate', () => {
    const { c } = createEnv(false);
    const it = mkActItem('/A.js', 1, { hosted: true });
    const boxes = Array.from({ length: 24 }, (_, j) => new Edit('box_' + j + '!', ''));
    it.v = new Group('Root', boxes);
    c.reg = [it];
    c.cur = 0;

    // X05: box 9 (index 8) found
    const r9 = c.exec({ op: 'setText', text: 'box_8!', value: 'find' });
    assert.equal(r9.err, null);
    assert.equal(r9.data.target, 8);
    assert.equal(r9.data.after, 'find');
    assert.equal(boxes[8].getText(), 'find');

    // X06: index 23 writes box 24, box 21 untouched
    const r23 = c.exec({ op: 'setText', index: 23, value: 'mark' });
    assert.equal(r23.err, null);
    assert.equal(r23.data.target, 23);
    assert.equal(boxes[23].getText(), 'mark');
    assert.equal(boxes[20].getText(), '');

    // X07: negative, out-of-range, float, non-numeric, conflict all rejected with zero writes
    for (const badIdx of ['NaN', -1, 24, 1.5, true, '']) {
        const rb = c.exec({ op: 'setText', index: badIdx, value: 'bad' });
        assert.ok(rb.err, `index=${badIdx} should fail`);
    }
    const rConf = c.exec({ op: 'setText', index: 2, text: 'box_5!', value: 'bad' });
    assert.ok(rConf.err);
    assert.equal(boxes[0].getText(), '');
    assert.equal(boxes[2].getText(), '');

    // Duplicate match rejected
    boxes.push(new Edit('dup_hint', ''), new Edit('dup_hint', ''));
    const rDup = c.exec({ op: 'setText', text: 'dup_hint', value: 'bad' });
    assert.ok(rDup.err);
    assert.equal(boxes[24].getText(), '');
    assert.equal(boxes[25].getText(), '');
});

test('T04 X09: banwake validates all arguments before mutating state', () => {
    const { c } = createEnv(false);
    c.hideHost = true;
    c.transMode = false;
    const r = c.exec({ op: 'banwake', on: false, mode: 'invalid' });
    assert.ok(r.err);
    assert.equal(c.hideHost, true);
    assert.equal(c.transMode, false);
});

test('T03 X08-pre: pickView orphan addView failures keep TAG_HELD and placeholders intact', () => {
    const { c } = createEnv(false);
    const held = new View('Orphan');
    held.attached = false;
    const oldWrap = new Group('OldWrap', [held]);
    const ph = new View('PH');
    ph.setTag(c.TAG_PH, true);
    const cv = new Group('Content', [ph]);
    cv.setTag(c.TAG_HELD, held);
    let attempts = 0;
    cv.addView = () => { attempts++; throw new Error('addView failed'); };
    const res = c.pickView(cv);
    assert.equal(res, null);
    assert.equal(attempts, 2);
    assert.equal(cv.getTag(c.TAG_HELD), held);
    assert.equal(cv.getChildCount(), 1);
});

let passed = 0;
for (const t of tests) {
    try {
        t.fn();
        passed++;
        console.log('PASS:', t.name);
    } catch (e) {
        console.error('FAIL:', t.name, '\n', e);
        process.exitCode = 1;
    }
}
console.log(`Batch 1 Summary: ${passed}/${tests.length} passed`);
