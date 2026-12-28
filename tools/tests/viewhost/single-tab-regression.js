'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {test} = require('node:test');
const vm = require('node:vm');

const lib = path.resolve(__dirname, '../../../apps/app/src/main/assets/mcp/viewhost/lib');
const asset = name => fs.readFileSync(path.join(lib, name), 'utf8');
const runtime = asset('runtime.js');
const host = asset('host.js');
const start = host.indexOf('function findHosted(');
const end = host.indexOf('function walk(', start);
const loop = runtime.indexOf('events.on("exit"');
assert.ok(start >= 0 && end > start && loop > runtime.indexOf('function shutdown('));
const scripts = [
    new vm.Script(host.slice(start, end), {filename: 'host.js'}),
    new vm.Script(asset('integration.js'), {filename: 'integration.js'}),
    new vm.Script(runtime.slice(0, loop), {filename: 'runtime.js'})
];

// Run the controller queue, Node restore/forget and last-page teardown from the
// shipped assets. Fake only the Android views, UI dispatch and execution handles.
function setup() {
    const events = [], stops = [], errors = [];
    const c = vm.createContext({
        reg: [], cur: -1, _winClosed: false, wakeHost: false, dirty: false, exitFlag: false,
        shuttingDown: false, VH_CONFIG: {sessionId: 'session', generation: 'gen'},
        android: {os: {Process: {myPid: () => 71}, Build: {VERSION: {SDK_INT: 36}}}},
        java: {lang: {Class: {forName() {}}}}, engines: {myEngine: () => ({id: 7})},
        logVerbose() {}, logAlways(message) { errors.push(String(message)); },
        Date: {now: () => c.now}, now: 1000,
        focusMode: 'auto', setWinFocus(value) { c.focus = value; },
        toastHint(message) { errors.push(String(message)); }, signalWake() {}, sleep() {}, flushLog() {}, relayoutPanel() {},
        win: {close() { events.push('close-window'); }, bar: {post: fn => fn()}},
        doUnhost(item) {
            events.push('restore:' + item.id);
            if (c.duringRestore) c.duringRestore(item);
            item.hosted = false;
        },
        restoreAll() {
            events.push('restore-all');
            for (const item of c.reg) if (item.hosted && !item.nodeTab) c.doUnhost(item);
        }
    });
    for (const s of scripts) s.runInContext(c);
    Object.assign(c, {
        vhCurrent: () => true,
        vhUi: fn => fn(), vhPublishReady() {},
        vhDrain() { events.push('drain'); return !c.timeout; },
        vhVerifyRestored(all, expected) {
            events.push(all ? 'verify-all' : 'verify:' + expected.map(i => i.id).join(','));
            if (c.badParent) return false;
            for (const item of expected || c.reg) item.restoreRecord = null;
            return true;
        },
        vhNodeApi: () => ({
            alive: () => true,
            call(ticket, body) {
                events.push(JSON.parse(body).action + ':' + ticket);
                return JSON.stringify({ok: true, data: {hosted: !!c.badSurface, restored: !c.badSurface}});
            }
        })
    });
    function add(id, {node = false, owned = true} = {}) {
        const item = {id, name: 'same.js', hosted: true, dead: false, vhTargetId: id, background: true};
        const owner = node ? {id, ticket: id, tab: item, hosted: true} : item;
        if (node) {
            item.nodeTab = true;
            item.vw = 360;
            item.vh = 640;
            item.surface = {
                naturalWidth: () => item.vw, naturalHeight: () => item.vh,
                dispose() { events.push('dispose:' + id); }
            };
            c.vhNodeItems.push(owner);
        } else {
            item.restoreRecord = {};
        }
        if (owned) {
            const handle = {
                requestStop() {
                    events.push('stop:' + id);
                    stops.push(id);
                    if (c.stopFailure) throw Error('cannot stop');
                    return true;
                },
                isReleased() { return false; }
            };
            c.Packages = {com:{stardust:{autojs:{execution:{ViewHostLaunch:{
                capture: ticket => ticket === 'ticket-'+id ? handle : null
            }}}}}};
            owner.ownedLaunch = c.vhCaptureLaunch('ticket-'+id, id);
        }
        c.reg.push(item);
        c.cur = c.reg.length - 1;
        return item;
    }
    function close(item) {
        c.now += 500;
        c.vhQueueTabClose(item);
        c.vhProcessTabClose();
    }
    return {c, events, stops, errors, add, close};
}

test('a queued close follows the original page after selection and index change', () => {
    const {c, add, stops, events} = setup();
    const first = add('a'), middle = add('b'), last = add('c');
    c.cur = 1;
    c.vhQueueTabClose(middle);
    assert.deepEqual(events, [], 'UI gesture must only queue work');
    c.reg = [last, first, middle];
    c.cur = 0;
    c.vhProcessTabClose();
    assert.equal(c.currentItem(), last);
    assert.ok(first.hosted && last.hosted);
    assert.deepEqual(stops, ['b']);
    assert.deepEqual(events, ['restore:b', 'drain', 'verify:b', 'stop:b']);
    assert.equal(c.closed, false);
});

test('closing a selected page leaves the other same-name page usable', () => {
    const {c, add, close, stops} = setup();
    const other = add('first');
    close(add('second'));
    assert.equal(c.currentItem(), other);
    assert.equal(other.hosted, true);
    assert.deepEqual(stops, ['second']);
});

test('Node restore takes ownership only from its exact tab and forgets only its own surface', () => {
    const {c, add, close, stops, events} = setup();
    const a = add('node1', {node: true});
    const b = add('node2', {node: true});
    const current = add('quickjs');
    c.vhNodeEditor = b;
    close(b);
    assert.deepEqual(events, ['restore:node2', 'dispose:node2', 'stop:node2']);
    assert.equal(c.vhNodeEditor, null);
    assert.equal(c.focus, false);
    assert.equal(c.currentItem(), current);
    assert.deepEqual(c.reg, [a, current]);
    assert.deepEqual(stops, ['node2']);
});

test('non-owned pages restore without terminating a script', () => {
    const {c, add, close, stops, events} = setup();
    const keeper = add('keeper');
    close(add('borrowed', {owned: false}));
    close(add('surface', {owned: false, node: true}));
    assert.ok(events.includes('verify:borrowed'));
    assert.ok(events.includes('dispose:surface'));
    assert.deepEqual(stops, []);
    assert.equal(c.currentItem(), keeper);
});

test('an expired queued page cannot close a replacement with the same name and id', () => {
    const {c, add, events} = setup();
    const old = add('same');
    c.vhQueueTabClose(old);
    c.reg.pop();
    old.ownedLaunch.isReleased = () => true;
    const replacement = add('same');
    c.vhProcessTabClose();
    assert.deepEqual(events, []);
    assert.equal(c.currentItem(), replacement);
    assert.equal(c.closed, false);
});

test('an ambiguous Node handle is rejected even for the only visible tab', () => {
    const {c, add, close, events, errors} = setup();
    const item = add('node', {node: true});
    c.vhNodeItems.push({...c.vhNodeItems[0], id: 'impostor'});
    close(item);
    assert.ok(errors.length);
    assert.deepEqual(events, []);
    assert.ok(item.hosted);
});

test('a second tap before, during or immediately after close does not stop the next page', () => {
    const {c, add, stops} = setup();
    const next = add('next'), target = add('target');
    c.vhQueueTabClose(target);
    c.vhQueueTabClose(next);
    c.duringRestore = () => c.vhQueueTabClose(next);
    c.vhProcessTabClose();
    c.vhQueueTabClose(next);
    c.vhProcessTabClose();
    assert.deepEqual(stops, ['target']);
    assert.equal(c.currentItem(), next);
    assert.equal(c.closed, false);
});

for (const node of [false, true]) {
    test('last ' + (node ? 'Node' : 'local') + ' page tears down the controller before interrupting the owner', () => {
        const {c, add, close, stops, events} = setup();
        close(add('last', {node}));
        assert.equal(c.closed, true);
        assert.deepEqual(stops, ['last']);
        assert.ok(events.includes('close-window'));
        assert.ok(events.indexOf('close-window') < events.indexOf('stop:last'));
        assert.equal(c.vhStopRequests, 1);
    });
}

for (const flag of ['timeout', 'badParent', 'badSurface']) {
    test(flag + ' cannot stop the target or affect another page', () => {
        const {c, add, close, stops, errors} = setup();
        const keeper = add('keeper');
        c[flag] = true;
        close(add('failing', {node: flag === 'badSurface'}));
        assert.deepEqual(stops, []);
        assert.ok(errors.length);
        assert.equal(c.closed, false);
        assert.ok(keeper.hosted);
    });
}

test('stop dispatch failure retains the original Node handle after the surface is disposed', () => {
    const {c, add, close, stops, errors} = setup();
    const keeper = add('keeper');
    const target = add('target', {node: true});
    const owner = c.vhNodeItems[0].ownedLaunch;
    c.stopFailure = true;
    close(target);
    assert.ok(errors.length);
    assert.equal(c.reg.includes(target), false);
    assert.equal(c.vhRetryStops[0], owner);
    assert.deepEqual(stops, ['target']);
    assert.equal(c.currentItem(), keeper);
    c.stopFailure = false;
    close(keeper);
    assert.equal(c.closed, true);
    assert.deepEqual(stops.slice().sort(), ['keeper', 'target', 'target']);
    assert.equal(c.vhCloseReceipt().pendingStopCount, 0);
});

test('a failed final stop retries the remaining handle without repeating window teardown', () => {
    const {c, add, close, stops, events} = setup();
    c.stopFailure = true;
    close(add('only'));
    assert.equal(c.closed, false);
    assert.equal(c.vhCloseReceipt().pendingStopCount, 1);
    assert.equal(c.vhLifecycle, 'CLEANUP_FAILED');
    c.stopFailure = false;
    c.now += 500;
    c.vhQueueTabClose(null);
    assert.equal(c.exitFlag, true, 'controller should wake for a cleanup retry');
    c.shutdown();
    assert.equal(c.closed, true);
    assert.equal(c.vhCloseReceipt().pendingStopCount, 0);
    assert.deepEqual(stops, ['only', 'only']);
    assert.equal(events.filter(e => e === 'close-window').length, 1);
});

test('empty panel may close the controller when no target is active', () => {
    const {c, close, stops, events} = setup();
    close(null);
    assert.equal(c.closed, true);
    assert.deepEqual(stops, []);
    assert.ok(events.includes('close-window'));
});

for (const state of ['already hosted', 'new page', 'hosting', 'Node before tab registration']) {
    test('empty panel click cannot shut down ' + state, () => {
        const {c, add, events, stops} = setup();
        if (state === 'already hosted') add('active');
        c.vhQueueTabClose(null);
        if (state === 'new page') add('new');
        if (state === 'hosting') Object.assign(add('pending'), {hosted: false, hosting: true});
        if (state === 'Node before tab registration') {
            add('node', {node: true});
            c.reg.pop();
            c.vhNodeItems[0].tab = null;
        }
        c.vhProcessTabClose();
        assert.deepEqual(events, []);
        assert.deepEqual(stops, []);
        assert.equal(c.closed, false);
        assert.equal(c.shuttingDown, false);
        assert.equal(c.vhTabRequest, null);
    });
}

for (const order of [['rhino', 'quickjs', 'node'], ['node', 'rhino', 'quickjs'], ['quickjs', 'node', 'rhino']]) {
    test('mixed session closes only the requested pages in order ' + order.join(' / '), () => {
        const {c, add, close, stops, events} = setup();
        const pages = {rhino: add('rhino'), quickjs: add('quickjs'), node: add('node', {node: true})};
        order.forEach((engine, index) => {
            close(pages[engine]);
            assert.deepEqual(stops, order.slice(0, index + 1));
            assert.equal(c.closed, index === order.length - 1);
            for (const active of order.slice(index + 1)) assert.ok(pages[active].hosted);
        });
        assert.equal(events.filter(e => e === 'close-window').length, 1);
    });
}

test('a hidden Node target awaiting restoration prevents a global close', () => {
    const {c, add, close, stops, events} = setup();
    const node = add('node', {node: true});
    c.reg.pop();
    Object.assign(c.vhNodeItems[0], {tab: null, hosted: false, restorePending: true});
    close(add('local'));
    assert.equal(c.closed, false);
    assert.ok(!events.includes('close-window'));
    assert.deepEqual(stops, ['local']);
    assert.equal(c.vhNodeItems[0].id, node.id);
});

function command(c, targetId, options = {}) {
    return c.vhCommand({
        sessionId: 'session', generation: 'gen', deadline: c.now + 2500,
        action: 'closeTarget', params: {targetId}, ...options
    });
}

for (const node of [false, true]) {
    const kind = node ? 'Node' : 'local';
    test('restore then closeTarget only stops the owned '+kind+' execution, once', () => {
        const {c,add,stops} = setup();
        const other = add('other');
        add('external', {owned:false});
        add('original', {node});
        for (const id of ['original','external']) {
            assert.ok(command(c,id,{action:'restore'}).result.restored);
        }
        assert.deepEqual(stops, []);
        assert.throws(() => command(c,'external'), {viewhostCode:'TARGET_NOT_HOSTED'});
        const receipt = command(c,'original');
        assert.ok(receipt.targetClosed && receipt.restored && !receipt.closed && receipt.ownedBySession);
        assert.equal(receipt.stopRequestedCount,1);
        assert.equal(receipt.stopConfirmedCount,0);
        assert.ok(other.hosted);
        assert.throws(() => command(c,'original'), {viewhostCode:'TARGET_NOT_HOSTED'});
        assert.ok(command(c,other.id).closed);
        assert.deepEqual(stops,['original','other']);
    });

    test('closing a visible page does not consume a restored '+kind+' execution', () => {
        const {c,add,stops} = setup();
        add('background', {node});
        add('visible');
        assert.ok(command(c,'background',{action:'restore'}).result.restored);
        assert.equal(command(c,'visible').closed,false);
        assert.deepEqual(stops,['visible']);
        const receipt = command(c,null,{action:'close',params:{}});
        assert.ok(receipt.closed && receipt.restored);
        assert.equal(receipt.stopRequestedCount,1);
        assert.deepEqual(stops,['visible','background']);
    });

    test('restore then session close stops both the restored '+kind+' execution and the visible one', () => {
        const {c,add,stops} = setup();
        add('original',{node});
        add('visible',{node:!node});
        add('borrowed',{owned:false});
        assert.ok(command(c,'original',{action:'restore'}).result.restored);
        const receipt = command(c,null,{action:'close',params:{}});
        assert.ok(receipt.closed && receipt.restored);
        assert.equal(receipt.stopRequestedCount,2);
        assert.deepEqual(stops.sort(),['original','visible']);
    });

    test('failed stop of a restored '+kind+' page retries its exact execution once', () => {
        const {c,add,stops} = setup();
        add('original',{node});
        add('visible');
        assert.ok(command(c,'original',{action:'restore'}).result.restored);
        c.stopFailure = true;
        assert.throws(() => command(c,'original'),{viewhostCode:'STOP_FAILED'});
        c.stopFailure = false;
        const receipt = command(c,null,{action:'close',params:{}});
        assert.ok(receipt.closed && receipt.restored);
        assert.equal(receipt.stopRequestedCount,2);
        assert.deepEqual(stops.sort(),['original','original','visible']);
    });
}

test('a restored target cannot acquire a foreign or stale launch handle', () => {
    const {c,add,stops} = setup();
    const first = add('first');
    assert.throws(() => c.vhCaptureLaunch('wrong-ticket','other'),{viewhostCode:'VIEWHOST_SCRIPT_ENDED'});
    assert.throws(() => c.vhCaptureLaunch('ticket-first','first'),{viewhostCode:'TARGET_AMBIGUOUS'});
    assert.ok(command(c,'first',{action:'restore'}).result.restored);
    first.ownedLaunch.isReleased = () => true;
    assert.throws(() => command(c,'first'),{viewhostCode:'TARGET_GONE'});
    c.reg.pop();
    add('first',{owned:false});
    assert.throws(() => command(c,'first'),{viewhostCode:'TARGET_GONE'});
    assert.deepEqual(stops,[]);
});

test('legacy close(targetId) fails closed, while closeTarget closes only QuickJS in a mixed session', () => {
    const {c, add, events, stops} = setup();
    const first = add('rhino'), hidden = add('quickjs'), current = add('node', {node:true});
    for (const [id, arg, err] of [
        ['quickjs', {action:'close'}, 'INVALID_ARGUMENT'],
        ['quickjs', {sessionId:'foreign'}, 'SESSION_MISMATCH'],
        ['quickjs', {generation:'stale'}, 'GENERATION_MISMATCH'],
        ['quickjs', {deadline:c.now}, 'REQUEST_EXPIRED'],
        ['bogus', {}, 'TARGET_NOT_FOUND'], ['', {}, 'TARGET_REQUIRED']
    ]) assert.throws(() => command(c, id, arg), {viewhostCode:err});
    assert.deepEqual(events, []);
    const r = command(c, hidden.id);
    assert.ok(r.targetClosed && r.restored && r.applied && r.ownedBySession);
    assert.equal(r.targetId, hidden.id);
    assert.equal(r.closed, false);
    assert.equal(r.stopRequestedCount, 1);
    assert.equal(r.stopConfirmedCount, 0);
    assert.equal(c.vhAcceptedRevision, c.vhAppliedRevision);
    assert.equal(c.currentItem(), current);
    assert.throws(() => command(c, hidden.id), {viewhostCode:'TARGET_NOT_HOSTED'});
    assert.ok(current.hosted && first.hosted);
    assert.deepEqual(stops, ['quickjs']);
});

for (const node of [false, true]) {
    test('targeted close of ' + (node ? 'Node' : 'local') + ' confirms only a released execution', () => {
        const {c, add, events, stops} = setup();
        const keeper = add('keeper');
        const target = add('victim', {node});
        const launch = (node ? c.vhNodeItems[0] : target).ownedLaunch;
        launch.isReleased = () => stops.includes('victim');
        const r = command(c, target.id);
        assert.equal(r.stopRequestedCount, 1);
        assert.equal(r.stopConfirmedCount, 1);
        assert.equal(r.pendingStopCount, 0);
        assert.ok(r.targetClosed && !r.closed);
        assert.equal(c.currentItem(), keeper);
        assert.ok(events.indexOf((node ? 'dispose:' : 'verify:')+'victim') < events.indexOf('stop:victim'));
        assert.deepEqual(stops, ['victim']);
    });

    test('targeted last borrowed ' + (node ? 'Node' : 'local') + ' only restores and shuts the window', () => {
        const {c, add, events, stops} = setup();
        add('borrowed', {node,owned:false});
        const r = command(c, 'borrowed');
        assert.ok(!r.ownedBySession && r.restored && r.targetClosed && r.closed && r.applied);
        assert.equal(r.stopRequestedCount, 0);
        assert.equal(r.stopConfirmedCount, 0);
        assert.deepEqual(stops, []);
        assert.ok(events.includes('close-window'));
    });

    test('targeted last ' + (node ? 'Node' : 'local') + ' only accepts retry for the original id', () => {
        const {c, add, events, stops} = setup();
        add('target', {node});
        c.stopFailure = true;
        const failure = command(c,'target');
        assert.ok(!failure.closed && !failure.applied && failure.unknownOutcome);
        assert.equal(failure.pendingStopCount, 1);
        assert.throws(() => command(c,'other'), {viewhostCode:'SERVICE_CLOSING'});
        assert.deepEqual(stops, ['target']);
        c.stopFailure = false;
        const success = command(c,'target');
        assert.ok(success.closed && success.targetClosed && success.restored);
        assert.equal(success.stopRequestedCount, 1);
        assert.equal(success.stopConfirmedCount, 0);
        assert.deepEqual(stops, ['target','target']);
        assert.equal(events.filter(x => x === 'close-window').length, 1);
    });

    test('failed targeted ' + (node ? 'Node' : 'local') + ' stop retries without touching the keeper', () => {
        const {c, add, events, stops} = setup();
        const keeper = add('keeper');
        add('target', {node});
        c.stopFailure = true;
        assert.throws(() => command(c,'target'), {viewhostCode:'STOP_FAILED'});
        c.stopFailure = false;
        assert.equal(command(c,'target').stopRequestedCount, 1);
        assert.deepEqual(stops, ['target','target']);
        assert.equal(events.filter(x => x === 'restore:target').length, 1);
        assert.ok(keeper.hosted && !c.closed);
        assert.equal(c.vhRetryStops.length, 0);
        assert.ok(command(c,keeper.id).closed);
        assert.deepEqual(stops, ['target','target','keeper']);
    });
}

test('a targeted last page does not cascade to a previously failed stop', () => {
    const {c, add, stops} = setup();
    add('last');
    add('first');
    c.stopFailure = true;
    assert.throws(() => command(c,'first'), {viewhostCode:'STOP_FAILED'});
    c.stopFailure = false;
    const r = command(c,'last');
    assert.ok(r.targetClosed && !r.closed);
    assert.equal(r.stopRequestedCount, 1);
    assert.deepEqual(stops, ['first','last']);
    assert.ok(command(c,'first').targetClosed);
    assert.deepEqual(stops, ['first','last','first']);
});

test('targeted Node close refuses mismatched or expired surface ownership', () => {
    const {c, add, events} = setup();
    const original = add('node', {node:true});
    const unrelated = add('local');
    c.vhNodeItems[0].tab = unrelated;
    assert.throws(() => command(c,'node'), {viewhostCode:'TARGET_GONE'});
    c.vhNodeItems[0].tab = original;
    c.vhNodeApi = () => ({alive:() => false});
    assert.throws(() => command(c,'node'), {viewhostCode:'TARGET_GONE'});
    assert.deepEqual(events, []);
});

for (const node of [true,false]) {
    test('targeted '+(node?'Node':'local')+' close tolerates a late UI drain without stopping the keeper', () => {
        const {c,add,stops} = setup();
        const keeper = add('keeper');
        add('target',{node});
        c.timeout = true;
        assert.throws(() => command(c,'target'),{viewhostCode:'RESTORE_FAILED'});
        assert.deepEqual(stops,[]);
        c.timeout = false;
        assert.ok(command(c,'target').targetClosed);
        assert.ok(keeper.hosted && !c.closed);
        assert.deepEqual(stops,['target']);
        assert.ok(command(c,'keeper').closed);
        assert.deepEqual(stops,['target','keeper']);
    });
}

test('retry after a failed stop never closes a replacement sharing the old target id', () => {
    const {c,add,stops} = setup();
    add('keeper');
    add('victim');
    c.stopFailure = true;
    assert.throws(() => command(c,'victim'),{viewhostCode:'STOP_FAILED'});
    c.stopFailure = false;
    c.reg.pop();
    const replacement = add('victim', {owned:false});
    assert.throws(() => command(c,'victim'),{viewhostCode:'TARGET_GONE'});
    assert.ok(replacement.hosted);
    assert.deepEqual(stops,['victim']);
});

for (const owned of [true, false]) {
    test('a state read after late Node layout retains only an owned target stop, owned=' + owned, () => {
        const {c,add,stops,events} = setup();
        const keeper = add('keeper');
        add('node',{node:true,owned});
        c.timeout = true;
        assert.throws(() => command(c,'node'),{viewhostCode:'RESTORE_FAILED'});
        assert.deepEqual(stops,[]);
        c.timeout = false;
        const [state] = c.vhNodeTargets([], c.now + 1000);
        assert.ok(state.restored && !state.hosted && !state.restorePending);
        assert.equal(c.vhRetryStops.length,owned?1:0);
        if (owned) {
            assert.equal(command(c,'node').stopRequestedCount,1);
            assert.deepEqual(stops,['node']);
        } else {
            assert.throws(() => command(c,'node'),{viewhostCode:'TARGET_NOT_HOSTED'});
            assert.deepEqual(stops,[]);
        }
        assert.equal(c.vhRetryStops.length,0);
        assert.ok(keeper.hosted && !c.closed);
        assert.equal(events.filter(e=>e==='restore:node').length,1);
    });
}

test('legacy Node without a local tab still supports targeted stop after restore', () => {
    const {c, add, stops} = setup();
    c.android.os.Build.VERSION.SDK_INT = 29;
    add('legacy', {node:true});
    c.reg.pop();
    c.vhNodeItems[0].tab = null;
    let hosted = false;
    c.vhNodeApi = () => ({
        alive:() => true,
        call(ticket, body) {
            assert.equal(ticket,'legacy');
            if (JSON.parse(body).action === 'restore') hosted = false;
            return JSON.stringify({ok:true,data:{hosted,restored:!hosted}});
        }
    });
    const receipt = command(c,'legacy');
    assert.ok(receipt.targetClosed && receipt.restored && !receipt.closed);
    assert.equal(receipt.stopRequestedCount,1);
    assert.deepEqual(stops,['legacy']);
});

// Run the actual controller inbox including publication of its ready revision.
function inbox(action) {
    const {c} = setup();
    const key = 'test.running';
    const values = new Map();
    const request = {action, seq:'seq', requestId:'r', generation:'gen', sessionId:'session', deadline:c.now+3000};
    Object.assign(c,{REQ_PREFIX:'req.', RES_PREFIX:'res.', collapsed:false, context:{getPackageName:()=>'app'}});
    c.VH_CONFIG.namespace = 'test.';
    values.set('req.seq', JSON.stringify(request));
    values.set(c.VH_INDEX, JSON.stringify(c.VH_CONFIG));
    c.java.lang.System = {
        getProperty:k => values.get(k),
        setProperty(k,v) {
            if (k === 'test.heartbeat') assert.equal(JSON.parse(values.get(key)).action, action);
            values.set(k,v);
        },
        clearProperty:k => values.delete(k),
        getProperties:() => ({
            stringPropertyNames:()=>({toArray:()=>Array.from(values.keys())}),
            replace(k,prev,next) { return values.get(k) === prev && !!values.set(k,next); },
            remove(k,prev) { return values.get(k) === prev && values.delete(k); }
        })
    };
    new vm.Script(runtime.slice(runtime.indexOf('function pollRequests()'), runtime.indexOf('var lastSync = 0;'))).runInContext(c);
    const integration = asset('integration.js');
    new vm.Script(integration.slice(integration.indexOf('function vhPublishReady()'),integration.indexOf('function vhForget()'))).runInContext(c);
    return {c,values};
}

for (const action of ['scroll','setText']) {
    test('an unconfirmed '+action+' publishes a settled, unknown revision before releasing the running marker', () => {
        const {c,values} = inbox(action);
        c.vhCommand = () => {
            c.vhAcceptedRevision++;
            if (action === 'setText') throw Object.assign(Error('timeout'),{unknownOutcome:true});
            return {applied:false, unknownOutcome:true};
        };
        c.pollRequests();
        const reply = JSON.parse(values.get('res.seq'));
        const ready = JSON.parse(values.get(c.VH_INDEX));
        assert.equal((reply.data || reply).unknownOutcome, true);
        assert.equal(ready.failedRevision, 0);
        assert.equal(ready.unknownRevision, 1);
        assert.equal(ready.appliedRevision, 0);
        assert.equal(ready.applying, false);
        assert.equal(values.has('test.running'), false);
        assert.equal(values.get('test.heartbeat'), String(c.now));
    });
}

test('ambiguous tap preserves bounded candidates and total count in controller replies', () => {
    const {c,values} = inbox('tap');
    const candidates = [{id:'one'}, {id:'two'}];
    c.vhCommand = () => c.vhError('NODE_AMBIGUOUS','multiple',{candidates,candidateCount:15});
    c.pollRequests();
    const reply = JSON.parse(values.get('res.seq'));
    assert.equal(reply.ok,false);
    assert.equal(reply.error.code,'NODE_AMBIGUOUS');
    assert.deepEqual(reply.error.candidates,candidates);
    assert.equal(reply.error.candidateCount,15);
});

test('running marker is released if the reservation changes during publication', () => {
    const {c,values} = inbox('tap');
    c.vhCommand = () => {
        values.delete(c.VH_INDEX);
        return {};
    };
    assert.throws(()=>c.pollRequests(), {viewhostCode:'SESSION_LOST'});
    assert.equal(values.has('test.running'),false);
    assert.equal(values.has('res.seq'),false);
});
