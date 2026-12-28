'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {test} = require('node:test');
const vm = require('node:vm');

const lib = path.resolve(__dirname, '../../../apps/app/src/main/assets/mcp/viewhost/lib');
const source = fs.readFileSync(path.join(lib, 'runtime.js'), 'utf8');
const end = source.indexOf('function shutdown(');
assert.ok(end > 0, 'cannot isolate the controller teardown from the Android event loop');
const teardown = new vm.Script(source.slice(0, end), {filename: 'runtime.js'});

function setup() {
    const events = [];
    const stops = [];
    const ctx = vm.createContext({
        reg: [], vhNodeItems: [], wakeHost: false, _winClosed: false,
        verify: true, drain: true, nodeFailure: false,
        flushLog() {}, unregisterAutoHide() {}, logAlways() {}, logVerbose() {},
        vhUi: fn => {
            assert.equal(stops.length, 0, 'no UI callback after stopping a hosted Rhino script');
            return fn();
        },
        win: {close() { events.push('close-window'); }, bar: {post(callback) {
            events.push('drain');
            if (ctx.drain) callback();
        }}},
        sleep() {},
        vhNodeRestoreAll() {
            events.push('restore-node');
            if (ctx.nodeFailure) throw new Error('Node window unavailable');
            for (const item of ctx.vhNodeItems) item.hosted = false;
            // Shared Node surfaces can disappear from the local tab list on restore.
            ctx.vhNodeItems.length = 0;
        },
        restoreAll() {
            events.push('restore-local');
            for (const item of ctx.reg) item.hosted = false;
        },
        vhVerifyRestored(all) {
            events.push('verify');
            assert.equal(all, true);
            return ctx.verify;
        }
    });
    teardown.runInContext(ctx);
    function add(items, id, hosted = true, stop = () => true) {
        const item = {name: 'same.js', background: true, hosted};
        if (id) ctx.vhOwnedLaunches[id] = item.ownedLaunch = {
            isReleased() { return false; },
            requestStop() {
                events.push('stop');
                stops.push(id);
                return stop();
            }
        };
        items.push(item);
        return item;
    }
    return {ctx, add, stops, events, close: () => ctx.teardownAndWait(100)};
}

test('close stops session launches including restored pages after both kinds of views are restored', () => {
    const {ctx, add, stops, events, close} = setup();
    add(ctx.reg, 'rhino');
    add(ctx.reg, 'quickjs');
    const node = add(ctx.vhNodeItems, 'node');
    // A shared Node tab and the Node target can refer to the same launch handle.
    ctx.reg.push({...node});
    add(ctx.reg, 'already-restored-local', false);
    add(ctx.vhNodeItems, 'already-restored-node', false);
    add(ctx.reg, null); // Same name, but hosted from targets instead of launched here.
    add(ctx.vhNodeItems, null);
    assert.equal(close(), true);
    assert.deepEqual(stops.slice().sort(), ['already-restored-local','already-restored-node','node','quickjs','rhino']);
    assert.deepEqual(events.slice(0, events.indexOf('stop')),
        ['restore-node', 'restore-local', 'drain', 'verify', 'close-window']);
    assert.equal(ctx.vhStopRequests, 5);
    assert.equal(ctx.vhClosingLaunches.length, 0);
    assert.equal(close(), true);
    assert.equal(stops.length, 5);
    assert.equal(ctx.vhStopRequests, 5);
});

test('MCP close returns its receipt without reentering a stopped Rhino UI context', () => {
    const {ctx, add, stops, events} = setup();
    const integration = fs.readFileSync(path.join(lib, 'integration.js'), 'utf8');
    const command = integration.slice(integration.indexOf('function vhCommand('));
    vm.runInContext(command, ctx);
    ctx.VH_CONFIG = {sessionId: 'owned'};
    ctx.vhClosing = false;
    ctx.vhNodeReconcile = () => {};
    add(ctx.reg, 'rhino');
    add(ctx.vhNodeItems, 'node');
    const receipt = ctx.vhCommand({action: 'close', sessionId: 'owned', deadline: Date.now()+2000});
    assert.equal(receipt.closed, true);
    assert.equal(receipt.restored, true);
    assert.equal(receipt.stopRequestedCount, 2);
    assert.equal(receipt.unknownOutcome, false);
    assert.equal(stops.length, 2);
    assert.equal(events.filter(e=>e==='close-window').length, 1);
});

test('cleanup failure can be retried without touching detached UI, repeating stops or claiming termination', () => {
    const {ctx, add, stops, events} = setup();
    const integration = fs.readFileSync(path.join(lib, 'integration.js'), 'utf8');
    vm.runInContext(integration.slice(integration.indexOf('function vhCommand(')), ctx);
    ctx.VH_CONFIG = {sessionId: 'owned', generation: 'first'};
    ctx.vhClosing = false;
    ctx.vhError = code => {throw new Error(code);};
    const command = action => ctx.vhCommand({action, sessionId:'owned', generation:'first', deadline:Date.now()+1000});
    let failed = false;
    const item = add(ctx.reg,'quickjs',true,()=>{if(!failed){failed=true;throw Error('stop failed');}return true;});
    item.ownedLaunch.isReleased = () => false;
    add(ctx.reg,'rhino').ownedLaunch.isReleased = () => stops.includes('rhino');
    assert.equal(command('close').lifecycle,'CLEANUP_FAILED');
    const state = command('state');
    assert.equal(state.closed,false);
    assert.equal(state.restored,true);
    assert.equal(state.pendingStopCount,1);
    assert.throws(()=>command('tap'),/SERVICE_CLOSING/);
    const retry = command('close');
    assert.equal(retry.lifecycle,'CLOSED');
    assert.equal(retry.stopRequestedCount,2);
    assert.equal(retry.stopConfirmedCount,1);
    assert.equal(retry.pendingStopCount,0);
    assert.equal(events.filter(event=>event==='close-window').length,1);
    assert.deepEqual(stops,['rhino','quickjs','quickjs']);
});

test('a failing window close never interrupts the hosted script before the retry', () => {
    const {ctx, add, stops, close} = setup();
    add(ctx.reg, 'rhino');
    const succeed = ctx.win.close;
    ctx.win.close = () => { throw new Error('not detached'); };
    assert.throws(close, /not detached/);
    assert.equal(ctx._exiting, false);
    assert.equal(ctx.vhClosedAfterRestore, false);
    assert.deepEqual(stops, []);
    ctx.win.close = succeed;
    assert.equal(close(), true);
    assert.deepEqual(stops, ['rhino']);
});

test('restored launches remain owned after removal from both lists, but released or external pages do not stop', () => {
    const {ctx, add, stops, close} = setup();
    add(ctx.reg, 'restored', false);
    add(ctx.vhNodeItems, 'restored-node', false);
    ctx.reg.length = ctx.vhNodeItems.length = 0;
    add(ctx.reg, 'gone', false).ownedLaunch.isReleased = () => true;
    add(ctx.reg, null);
    add(ctx.vhNodeItems, null);
    assert.equal(close(), true);
    assert.deepEqual(stops.sort(), ['restored','restored-node']);
    assert.equal(ctx.vhStopRequests, 2);
    assert.equal(ctx.vhClosingLaunches.length, 0);
});

for (const [field, bad] of [['verify', false], ['drain', false], ['nodeFailure', true]]) {
    test('failed ' + field + ' leaves both stop handles available for the next close', () => {
        const {ctx, add, stops, close} = setup();
        add(ctx.reg, 'local');
        add(ctx.vhNodeItems, 'node');
        ctx[field] = bad;
        assert.equal(close(), false);
        assert.deepEqual(stops, []);
        assert.equal(ctx.vhStopRequests, 0);
        ctx[field] = !bad;
        assert.equal(close(), true);
        assert.deepEqual(stops.slice().sort(), ['local', 'node']);
        assert.equal(ctx.vhStopRequests, 2);
        assert.equal(ctx.vhClosingLaunches.length, 0);
    });
}

test('unavailable launches are terminal and failed stop requests alone are retried', () => {
    const {ctx, add, stops, close} = setup();
    let failing = true;
    add(ctx.reg, 'handled');
    add(ctx.reg, 'retry', true, () => {
        if (failing) throw new Error('stop dispatch unavailable');
        return true;
    });
    add(ctx.vhNodeItems, 'gone', true, () => false).ownedLaunch.isReleased = () => true;
    assert.equal(close(), false);
    assert.deepEqual(stops.slice().sort(), ['handled', 'retry']);
    assert.equal(ctx.vhClosingLaunches.length, 1);
    assert.equal(ctx.vhStopRequests, 1);
    assert.equal(ctx._tornDown, false);
    failing = false;
    assert.equal(close(), true);
    assert.equal(close(), true);
    assert.deepEqual(stops.slice().sort(), ['handled', 'retry', 'retry']);
    assert.equal(ctx.vhStopRequests, 2);
    assert.equal(ctx.vhClosingLaunches.length, 0);
});

test('a rejected stop on the last still registered launch retains its exact handle', () => {
    const {ctx, add, close, stops} = setup();
    const item = add(ctx.reg, 'waiting', true, () => false);
    item.ownedLaunch.isReleased = () => false;
    assert.equal(close(), false);
    assert.equal(ctx.vhClosingLaunches[0], item.ownedLaunch);
    item.ownedLaunch.isReleased = () => true;
    assert.equal(close(), true);
    assert.deepEqual(stops, ['waiting']);
    assert.equal(ctx.vhStopRequests, 0);
});
