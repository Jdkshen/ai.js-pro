'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const test = require('node:test');
const source = fs.readFileSync(path.resolve(__dirname,
    '../../modules/engine/src/main/assets/modules/qjs-canvas.js'), 'utf8');

function start() {
    let next = 0, deliver;
    const active = new Map(), results = [], errors = [];
    const native = { __className: 'com.stardust.autojs.core.console.GlobalConsoleView' };
    const scriptView = { __id: 'out' };
    const key = (view, id) => view === native ? '0:out' : view + ':' + id;
    const bridge = {
        getLogFilterToken(view, id) { return active.get(key(view, id)); },
        bindLogFilter(...args) {
            assert.equal(args.pop(), 7);
            const token = String(++next);
            active.set(key(...args), token);
            return token;
        },
        unbindLogFilter(token) {
            for (const [view, id] of active) if (id === token) active.delete(view);
        },
        pollLogFilter(token) {
            assert.ok(Array.from(active.values()).includes(token), 'stale filter polled');
            return JSON.stringify({batch:'19', items:[
                {level:'INFO',content:'通知',time:1}, {level:'WARN',content:'warning',time:2}]});
        },
        applyLogFilter(...result) { results.push(result); }
    };
    const g = {
        __aiRegisterCallback(fn) { assert.equal(deliver, undefined); deliver = fn; return 7; },
        engines: {myEngine() { return {id:5}; }},
        Java: {type() { return {forEngine() { return bridge; }}; }},
        console: {error(message) { errors.push(message); }},
        ui: {out:scriptView, findView:() => scriptView, inflate:() => native, layout() {}, close() {}},
        floaty: {window:() => ({id:4, out:{__floatyView:true},close() {}})}
    };
    vm.runInNewContext(source,g);
    return {g,results,errors,active,deliver:token => deliver(token)};
}

test('QuickJS console filters share native identity, ignore stale events and release on layout', () => {
    const {g, results, active, deliver} = start();
    const old = g.ui.out, fn = item => item.level === 'WARN';
    old.setLogFilter(fn);
    assert.equal(g.ui.findView('out').getLogFilter(), fn);
    const raw = g.ui.inflate();
    assert.equal(raw.getLogFilter(), fn);
    deliver('1');
    raw.setLogFilter(row => row.content === '通知');
    deliver('1');
    deliver('2');
    assert.deepEqual(results, [['1', '19', '01'], ['2', '19', '10']]);
    g.ui.out.setLogFilter(null);
    old.setLogFilter(fn);
    g.ui.layout();
    deliver('3');
    assert.equal(active.size, 0);
    assert.throws(() => old.setLogFilter(fn), /已关闭/);
});

test('QuickJS rejects invalid predicates and keeps floaty and UI subscriptions independent', () => {
    const {g, results, errors, active, deliver} = start();
    const w = g.floaty.window();
    assert.throws(() => w.out.setLogFilter(4), /函数/);
    w.out.setLogFilter(() => { throw Error('problem'); });
    g.ui.out.setLogFilter(() => true);
    deliver('1');
    assert.equal(errors.length, 1);
    w.close();
    deliver('1');
    deliver('2');
    assert.deepEqual(results, [['1', '19', '!'], ['2', '19', '11']]);
    g.ui.close();
    assert.equal(active.size, 0);
});
