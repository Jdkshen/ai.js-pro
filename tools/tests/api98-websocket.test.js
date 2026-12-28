'use strict';

// Run the same QuickJS bootstrap as the APK, with deterministic native events.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const test = require('node:test');
const cpp = fs.readFileSync(path.resolve(__dirname, '../../modules/engine/src/main/cpp/quickjs_jni.cpp'), 'utf8');
const bootstrap = cpp.match(/const char kBootstrapScript\[\] = R"JS\(([\s\S]*?)\)JS";/)[1];

function harness() {
    let next = 0;
    const g = {}, timers = new Map(), queue = [];
    for (const name of bootstrap.match(/__aiNative\w+/g)) g[name] = () => 0;
    g.__aiNativeJavaContextHandle = () => 1;
    g.__aiNativeEnginesMyEngineId = () => '{"handle":0,"id":98}';
    g.__aiNativeDeviceInfo = key => key === 'sdkInt' ? '34' : '';
    g.__aiNativeModernModulesScript = () => '';
    g.__aiNativeWebSocketNew = () => ++next;
    g.__aiNativeWebSocketClose = () => true;
    g.__aiNativeEventsObserve = () => true;
    g.__aiNativeEventsPoll = () => queue.shift() || '';
    g.__aiNativeSetInterval = (fn, delay) => {
        assert.equal(delay, 40);
        timers.set(++next, fn);
        return next;
    };
    g.__aiNativeClearTimer = id => timers.delete(id);
    vm.runInNewContext(bootstrap, g, {timeout: 3000});
    function poll(payload) {
        assert.equal(timers.size, 1);
        queue.push(JSON.stringify(payload));
        const [dispatch] = timers.values();
        dispatch();
    }
    return {
        g, timers, poll,
        open: () => g.web.newWebSocket('ws://127.0.0.1/'),
        emit: (ws, event, ...args) => poll({type: 'websocket', id: ws.__id, event, args})
    };
}

test('send terminal events once, append the original socket, preserve payloads', () => {
    const {open, emit, timers} = harness();
    const socket = open(), seen = [];
    for (const name of ['open', 'text', 'binary', 'closing', 'closed']) {
        socket.on(name, (...args) => {
            assert.equal(args.pop(), socket);
            if (name === 'binary') args[0] = args[0].hex();
            seen.push([name, ...args]);
        });
    }
    emit(socket, 'open', 'ready');
    emit(socket, 'text', '回复');
    emit(socket, 'binary', 'AAH/');
    assert.equal(socket.close(1000, 'done'), true);
    emit(socket, 'closing', 1000, 'done');
    assert.equal(timers.size, 1);
    emit(socket, 'closed', 1000, 'done');
    assert.equal(timers.size, 0);
    assert.deepEqual(seen, [['open', 'ready'], ['text', '回复'], ['binary', '0001ff'],
        ['closing', 1000, 'done'], ['closed', 1000, 'done']]);
});

test('keep the shared poller while a second socket or another observer is active', () => {
    const {open, emit, timers, g, poll} = harness();
    let count = 0;
    const a = open(), b = open();
    a.on('closed', () => assert.fail('removed listener')).removeAllListeners();
    emit(a, 'closed', 1000, '');
    b.once('text', () => count++);
    emit(b, 'text', 'a');
    emit(b, 'text', 'b');
    assert.equal(count, 1);
    const clip = () => count++;
    g.events.on('clip_changed', clip);
    emit(b, 'failure', 'offline');
    poll({type: 'clip', text: 'test'});
    assert.equal(count, 2);
    g.events.removeListener('clip_changed', clip);
    assert.equal(timers.size, 0);
});

test('a failure callback can reopen a socket without losing its timer', () => {
    const {open, emit, timers} = harness();
    let replacement;
    const ws = open();
    ws.once('failure', (reason, peer) => {
        assert.equal(reason, 'offline');
        assert.equal(peer, ws);
        replacement = open();
    });
    ws.cancel();
    emit(ws, 'failure', 'offline');
    assert.equal(timers.size, 1);
    emit(ws, 'closed', 1000, '');
    emit(replacement, 'closed', 1000, '');
    assert.equal(timers.size, 0);
});

test('a throwing terminal listener cannot keep the script alive', () => {
    const {open, emit, timers} = harness();
    const ws = open().on('closed', () => { throw Error('listener'); });
    assert.throws(() => emit(ws, 'closed', 1000, ''), /listener/);
    assert.equal(timers.size, 0);
});
