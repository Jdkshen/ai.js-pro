// Exercise the actual asset scripts with the existing fake Android View harness.
'use strict';
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const lib = path.resolve(__dirname, '../../../apps/app/src/main/assets/mcp/viewhost/lib');
process.env.VIEWHOST_LIB_DIR = lib;
const {harness} = require('./zoom-regression');
const integration = fs.readFileSync(path.join(lib, 'integration.js'), 'utf8');

function setup() {
    const h = harness(), c = h.c, View = c.android.widget.FrameLayout;
    const restored = [];
    c.VH_CONFIG = {sessionId: 'test-session', ownerId: 'test-owner'};
    c.win.setTouchable = enabled => { c.win.touchable = enabled; };
    c.ui = {run: fn => fn()};
    c.engines = {myEngine: () => ({id: 27})};
    c.android.os = {Process: {myPid: () => 13}, Build: {VERSION: {SDK_INT: 36}}};
    c.java.lang.Class = {forName: () => function() {}};
    c.Packages = {com:{jdkshen:{aijspro:{viewhost:{ViewHostGeometry:{
        restoreTransforms: v => restored.push(v)
    }}}}}};
    c.Packages.com.jdkshen.aijspro.viewhost.ViewHostUi={runBefore:(deadline,work)=>{work();return true;}};
    vm.runInContext(integration, c);
    c.autoHost = c.autoWin = c.hideHost = false;
    c.relayoutPanel = () => {};
    c.winGlobal = () => ({views:{size: () => 0}});
    function activity({task = 1, ticket = 'ticket-a', token = 'binder-a', background = true} = {}) {
        const cv = new View();
        cv.addView(new View());
        const a = {
            isDestroyed() { return !!this.destroyed; },
            isFinishing() { return !!this.finishing; },
            getClass: () => ({getSimpleName: () => 'ScriptExecuteActivity'}),
            getTaskId: () => task,
            getIntent: () => ({getStringExtra: key => key === 'aijs_viewhost_ticket' ? ticket : null}),
            getWindow: () => ({getAttributes: () => ({
                token: token && {key:token, equals: other => other.key === token}
            })})
        };
        return {a, cv, background};
    }
    function scan(...found) {
        c.scanActivities = () => found;
        return c.vhScan();
    }
    function host(item) {
        item.wrap = new View();
        item.cv.removeView(item.v);
        item.wrap.addView(item.v);
        item.cv.setTag(c.TAG_KEY, item.v);
        item.ph = new View();
        item.cv.addView(item.ph);
        h.win.hostArea.addView(item.wrap);
        item.hosted = true;
        item.restoreRecord = {parent:item.cv};
    }
    return {h, c, activity, scan, host, restored};
}
const fails = (code, fn) => assert.throws(fn, e => e.viewhostCode === code);
const cases = [];
const test = (name, run) => cases.push([name, run]);

test('temporary scan gap and rotation keep the live hosted View and its restore record', () => {
    const {h,c,scan,activity,host} = setup();
    const a = activity(), {targetId} = scan(a)[0], item = c.reg[0];
    host(item);
    const original = item.restoreRecord;
    assert.equal(scan()[0].targetId, targetId);
    h.flushPosts();
    assert.strictEqual(item.v.getParent(), item.wrap);
    assert.strictEqual(item.restoreRecord, original);
    assert.strictEqual(c.vhTarget({targetId},true), item);
    assert.equal(scan(a)[0].targetId, targetId);
});
test('watchdog retires the ID and releases only dead content, not a same-name sibling', () => {
    const {h,c,scan,activity,host,restored} = setup();
    const a = activity(), b = activity({ticket:'ticket-b',task:2,token:'binder-b'});
    const [{targetId},other] = scan(a,b);
    const [item,sibling] = c.reg;
    host(item); host(sibling);
    item.dead = true;
    c.pruneDead();
    h.flushPosts();
    assert.strictEqual(item.v.getParent(), null);
    assert.strictEqual(item.wrap.getParent(), null);
    assert.strictEqual(item.ph.getParent(), null);
    assert.strictEqual(item.cv.getTag(c.TAG_KEY), null);
    assert.strictEqual(item.restoreRecord, null);
    assert.deepStrictEqual(restored, [item.v]);
    assert.strictEqual(c.vhTarget(other,true), sibling);
    assert.strictEqual(sibling.v.getParent(), sibling.wrap);
    assert.equal(c.win.root.getVisibility(), 0);
    fails('TARGET_GONE', () => c.vhTarget({targetId},true));
    fails('TARGET_NOT_FOUND', () => c.vhTarget({targetId:'13:1:another-session'},true));
});
test('first reveal remains usable without animation frames and can retry visibility', () => {
    const {c} = setup();
    const root = c.win.root;
    const show = root.setVisibility.bind(root);
    show(4);
    c._revealed = false;
    let alpha = 1, scale = 1, outline = 0, redraw = 0, layouts = 0;
    root.requestLayout = () => { assert.equal(root.getVisibility(), 0); layouts++; };
    root.invalidateOutline = () => { outline++; };
    root.postInvalidateOnAnimation = () => { redraw++; };
    root.setAlpha = value => { alpha = value; };
    root.setScaleX = value => { scale = value; };
    root.setVisibility = () => { throw new Error('window not attached yet'); };
    c.revealNow();
    assert.strictEqual(c._revealed, false);
    root.setVisibility = show;
    c.revealNow();
    assert.equal(root.getVisibility(), 0);
    assert.equal(alpha, 1);
    assert.equal(scale, 1);
    assert.equal(outline, 1);
    assert.equal(redraw, 1);
    c.revealNow();
    assert.equal(layouts, 1);
});
test('last hosted script death hides the idle toolbar until the next host', () => {
    const {h,c,scan,activity,host} = setup();
    const a = activity();
    scan(a);
    host(c.reg[0]);
    a.a.destroyed = true;
    scan();
    h.flushPosts();
    assert.strictEqual(c.win.touchable, false);
    assert.equal(c.win.root.getVisibility(), 4);
    c.revealNow();
    assert.equal(c.win.root.getVisibility(), 4);
    scan(activity({task:2,ticket:'second'}));
    host(c.reg[0]);
    c.vhResumeLocalHost();
    assert.strictEqual(c.win.touchable, true);
    c.revealNow();
    assert.equal(c.win.root.getVisibility(), 0);
});
test('recreation reuses the same logical target but never inherits stale hosting state', () => {
    for (const options of [{}, {background:false}, {token:null}]) {
        const {h,c,scan,activity,host} = setup();
        const a = activity(options), b = activity(options), {targetId} = scan(a)[0];
        host(c.reg[0]);
        a.a.destroyed = true;
        const replacement = scan(b);
        assert.equal(replacement.length, 1);
        assert.equal(replacement[0].targetId, targetId);
        assert.equal(replacement[0].hosted, false);
        fails('TARGET_NOT_HOSTED', () => c.vhTarget({targetId},true));
        assert.strictEqual(c.vhTarget({targetId},false).a, b.a);
        host(c.reg[0]);
        h.flushPosts();
        assert.strictEqual(c.vhTarget({targetId},true).v.getParent(), c.reg[0].wrap);
    }
});
test('different token, launch, task or missing identity cannot adopt a dead ID', () => {
    for (const options of [{task:2}, {ticket:'different'}, {token:'different'}, {token:null,ticket:''}]) {
        const {c,scan,activity} = setup();
        const a = activity(), {targetId} = scan(a)[0];
        a.a.finishing = true;
        const replacement = scan(a, activity(options));
        assert.equal(replacement.length, 1);
        assert.notEqual(replacement[0].targetId, targetId);
        fails('TARGET_GONE', () => c.vhTarget({targetId},false));
    }
});
test('two simultaneous candidates cannot steal a previous target', () => {
    const {c,scan,activity} = setup();
    const a = activity(), {targetId} = scan(a)[0];
    a.a.destroyed = true;
    const [one,two] = scan(activity(), activity());
    assert.equal(new Set([targetId,one.targetId,two.targetId]).size, 3);
    fails('TARGET_GONE', () => c.vhTarget({targetId},false));
});
test('late cleanup cannot detach a View that another owner has adopted', () => {
    const {h,c,scan,activity,host,restored} = setup();
    const a = activity();
    scan(a);
    const item = c.reg[0];
    host(item);
    a.a.destroyed = true;
    scan();
    const newParent = new c.android.widget.FrameLayout();
    item.wrap.removeView(item.v);
    newParent.addView(item.v);
    h.flushPosts();
    assert.strictEqual(item.v.getParent(), newParent);
    assert.equal(restored.length, 0);
});
test('query and snap of a background tab leave the selected tab visible', () => {
    const {c,scan,activity,host} = setup();
    const [target] = scan(activity(), activity({task:2, ticket:'second', token:'other'}));
    const [first, second] = c.reg;
    host(first); host(second); c.cur = 1;
    c.drainUiQueue = () => true;
    c.Packages.com.stardust = {autojs:{engine:{node24:{NodeHostedActions:{
        performLocal(view, action) {
            assert.strictEqual(view,first.v);
            assert.equal(action,'query');
            return '{"nodes":[]}';
        }
    }}}}};
    c.vhSaveSnapshot = data => data;
    c.cmdSnap = (opts, result, item) => {
        assert.strictEqual(item, first);
        result.data = {path:opts.path};
    };
    for (const action of ['query','snap']) {
        c.vhCommand({action,sessionId:'test-session',requestId:'test-'+action,
            deadline:Date.now()+3000,params:{targetId:target.targetId,path:'test.png'}});
        assert.strictEqual(c.currentItem(), second);
    }
});
test('stale explicit geometry request cannot fall back to another hosted Activity', () => {
    const {c,scan,activity,host} = setup();
    const a = activity(), b = activity({task:2});
    const [{targetId}] = scan(a,b);
    host(c.reg[1]);
    a.a.destroyed = true;
    scan(b);
    c.collapsed=true; c.barMode='dot';
    for (const action of ['fit','resize']) {
        fails('TARGET_GONE', () => c.vhCommand({action,sessionId:'test-session',
            requestId:'test-'+action,deadline:Date.now()+3000,params:{targetId,widthPx:480,mode:'scale'}}));
        assert(c.collapsed);assert.equal(c.barMode,'dot');
    }
});
test('queued resize cannot mutate a newly selected target', () => {
    const {h,c} = setup();
    const a = h.item('first', 480, 640);
    h.item('next', 480, 640);
    const width = c.setW;
    c.collapsed=true; c.barMode='dot';
    c.cmdResize({w:444,guardTarget:a,openPanel:true},{});
    c.cur = 1;
    h.flushPosts();
    assert.equal(c.setW, width);
    assert(c.collapsed);assert.equal(c.barMode,'dot');
    assert.match(c.vhLastUiError, /Resize target changed/);
});
test('retired IDs stay bounded and hold no Activity or View', () => {
    const {c,scan,activity} = setup();
    for (let i=0; i<100; i++) {
        const a = activity({task:i+1});
        scan(a);
        a.a.destroyed = true;
        scan();
    }
    assert.equal(c.vhRetiredTargets.length,64);
    for (const record of c.vhRetiredTargets) {
        assert.deepStrictEqual(Object.keys(record).sort(), ['id','identity']);
        assert.deepStrictEqual(Object.keys(record.identity).sort(), ['background','task','ticket','token']);
    }
});
for (const [name, run] of cases) { run(); console.log('PASS',name); }
console.log(cases.length + '/' + cases.length + ' passed');
