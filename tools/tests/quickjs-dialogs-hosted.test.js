// node tools/tests/quickjs-dialogs-hosted.test.js
// Exercise the actual QuickJS adapter against an isolated native event queue
// per dialog. Window attachment itself is covered by the device checks.
'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { test } = require('node:test');
const adapter = fs.readFileSync(path.resolve(__dirname, '../../modules/engine/src/main/assets/modules/qjs-dialogs-compat.js'), 'utf8');
const self = {__dialog:true};

function fixture(main = false) {
    let seq = 0;
    const states = new Map(), timers = new Set();
    const env = {
        global:{},
        setInterval(fn) { timers.add(fn); return fn; },
        clearInterval(fn) { timers.delete(fn); },
        sleep() { throw new Error('unexpected blocking wait'); },
        __aiNativeIsMainThread: () => main,
        __aiNativeDialogBuild(raw) {
            const id = ++seq;
            states.set(id, {props:JSON.parse(raw), events:[], visible:false});
            return JSON.stringify({id});
        },
        __aiNativeDialogCall(raw) {
            const {id, method} = JSON.parse(raw);
            const state = states.get(id);
            assert.ok(state, 'no calls after release');
            switch (method) {
                case 'show':
                    if (state.props.title === 'fail') return JSON.stringify({error:'cannot attach'});
                    state.visible = true;
                    emit(id, 'show', self);
                    if (state.props.title === 'sync') emit(id, 'input', 'test', self);
                    return 'true';
                case 'dismiss': state.visible = false; emit(id, 'dismiss', self); return 'null';
                case 'poll': return JSON.stringify(state.events.splice(0));
                case 'close': states.delete(id); return 'null';
                default: throw new Error(method);
            }
        }
    };
    function emit(id, event, ...args) { states.get(id).events.push({event, args}); }
    vm.runInNewContext(adapter, env);
    return {dialogs:env.global.dialogs, timers, states, emit, tick() { [...timers].forEach(fn => fn()); }};
}

test('same-title sessions isolate callback targets, actions precede reentrant dismiss', () => {
    const {dialogs, timers, states, emit, tick} = fixture();
    const a = dialogs.build({title:'same'}), b = dialogs.build({title:'same'});
    const seen = [];
    a.on('positive', d => { assert.equal(d, a); seen.push('+'); d.dismiss(); })
        .on('any', (name, d) => { assert.equal(d, a); seen.push('any.' + name); })
        .on('action', (name, d) => { assert.equal(d, a); seen.push('action.' + name); })
        .on('dismiss', () => seen.push('dismiss')).show();
    b.on('positive', () => assert.fail('wrong dialog')).show();
    emit(a.id, 'positive', self);
    emit(a.id, 'any', 'positive', self);
    emit(a.id, 'action', 'positive', self);
    tick(); tick();
    assert.deepEqual(seen, ['+', 'any.positive', 'action.positive', 'dismiss']);
    assert.equal(timers.size, 1);
    b.close().close(); a.close();
    assert.equal(states.size + timers.size, 0);
});

test('only primitive view handles cross the bridge, XML events are plain data', () => {
    const {dialogs, states, emit, tick} = fixture();
    const view = {__javaHandle: 7, toJSON() { throw new Error('proxy was serialized'); }};
    const handle = dialogs.build(Object.freeze({customView:view}));
    assert.deepEqual(states.get(handle.id).props.customView, {__javaHandle:7});
    assert.throws(() => dialogs.build({customView:{}}), /customView/);
    const xml = '<button id="inside" text="Hello"/>';
    const d = dialogs.build({customView:xml});
    assert.equal(states.get(d.id).props.customView, xml);
    const seen = [];
    d.on('custom_view_click', id => seen.push(id))
        .on('custom_view_event', (id, data, dialog) => {
            assert.equal(dialog, d); seen.push([id, data.text]);
        }).show();
    emit(d.id, 'custom_view_click', 'inside', {text:'Hello'}, self);
    emit(d.id, 'custom_view_text', 'field', {text:'"\n闭合'}, self);
    tick();
    assert.deepEqual(seen, ['inside', ['inside','Hello'], ['field','"\n闭合']]);
    assert.equal(states.get(d.id).visible, true);
    d.close(); handle.close();
});

test('shortcuts close native handles and timers on callback, cancel, sync completion and failure', () => {
    const {dialogs, states, timers, emit, tick} = fixture();
    const seen = [];
    dialogs.multiChoice('A', ['A', 'B'], [], indices => seen.push([...indices]));
    dialogs.confirm('B', value => seen.push(value));
    assert.deepEqual(seen, []);
    emit(1, 'multi_choice', [1], ['B'], self);
    emit(1, 'positive', self);
    emit(1, 'dismiss', self);
    emit(2, 'cancel', self);
    emit(2, 'dismiss', self);
    tick();
    assert.deepEqual(seen, [[1], false]);
    assert.equal(dialogs.rawInput('sync'), 'test');
    assert.throws(() => dialogs.alert('fail'), /cannot attach/);
    assert.equal(states.size + timers.size, 0);
});

test('main-thread shortcut returns a promise without blocking the UI', async () => {
    const {dialogs, states, timers, emit, tick} = fixture(true);
    const result = dialogs.confirm('B');
    assert.equal(typeof result.then, 'function');
    emit(1, 'positive', self); tick();
    assert.equal(await result, true);
    assert.equal(states.size + timers.size, 0);
});

test('successive confirm and prompt keep the submitted values when dismissal is queued', () => {
    const {dialogs, timers, states, emit, tick} = fixture();
    const seen = [];
    dialogs.confirm('Continue', accepted => {
        seen.push(accepted);
        if (accepted) dialogs.prompt('Name', '', value => seen.push(value));
    });
    emit(1, 'positive', self);
    emit(1, 'dismiss', self);
    tick();
    assert.equal(states.size, 1);
    assert.equal(states.get(2).visible, true);
    emit(2, 'input', 'QuickJS', self);
    emit(2, 'positive', self);
    emit(2, 'dismiss', self);
    tick();
    assert.deepEqual(seen, [true, 'QuickJS']);
    assert.equal(states.size + timers.size, 0);
});
