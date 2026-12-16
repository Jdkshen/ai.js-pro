// Runs the exported component template and the QuickJS dispatcher with native
// event sources replaced by deterministic JS doubles. No Android UI is loaded.
'use strict';
const fs = require('fs');
const vm = require('vm');
const path = require('path');
const assert = require('assert/strict');
const root = path.resolve(__dirname, '../../../../..');
const read = file => fs.readFileSync(path.join(root, file), 'utf8');
const template = read('apps/app/src/main/assets/editor/studio/component.js');
const bridge = read('modules/engine/src/main/assets/modules/qjs-studio-events.js');

function verify(engine) {
    const quick = engine === 'quickjs', queue = [], errors = [], targets = new Map();
    let next = 0, dispatch;
    function flush() { while (queue.length) queue.shift()(); }
    function send(view, kind, value) {
        if (quick) {
            const b = targets.get(view.token);
            if (!b || b.muted) return;
            if (kind === 'start') b.tracking = true;
            if (kind === 'stop') b.tracking = false;
            const snapshot = [view.token, b.version, kind, value, b.tracking];
            queue.push(() => dispatch(...snapshot));
            return;
        }
        if (kind === 'text') view.watcher?.afterTextChanged(value);
        if (kind === 'blur') view.focus?.onFocusChange(view, false);
        if (kind === 'ime' && view.editor) assert.equal(view.editor.onEditorAction(view, 6, null), false);
        if (kind === 'start') view.slider?.onStartTrackingTouch(view);
        if (kind === 'progress') view.slider?.onProgressChanged(view, value, true);
        if (kind === 'stop') view.slider?.onStopTrackingTouch(view);
    }
    class View {
        getText() { return this.text || ''; }
        setText(value) { this.text = value; send(this, 'text', value); }
        setHint() {}
        setProgress(n) { this.slider?.onProgressChanged(this, n, false); }
        setOnSeekBarChangeListener(listener) { this.slider = listener; }
        setOnEditorActionListener(listener) { this.editor = listener; }
        setOnFocusChangeListener(listener) { this.focus = listener; }
        addTextChangedListener(watcher) { this.watcher = watcher; }
        removeTextChangedListener(watcher) { assert.equal(this.watcher, watcher); this.watcher = null; }
        setOnClickListener(listener) { this.click = listener.onClick || listener; }
        on(name, fn) { assert.equal(name, 'click'); this.click = fn; }
    }
    const host = {
        bindStudioValue(view) {
            view.token = ++next;
            targets.set(next, {version: 0, muted: false, tracking: false});
            return next;
        },
        muteStudioValue(token, muted) {
            const b = targets.get(token);
            b.muted = muted;
            if (muted) ++b.version;
            return b.version;
        },
        unbindStudioValue(token) { targets.delete(token); }
    };
    const parent = {
        roots: new Set(), getWidth: () => 320, getPaddingLeft: () => 0, getPaddingRight: () => 0,
        getContext: () => ({getResources: () => ({getDisplayMetrics: () => ({density: 1})})}),
        addView(r) { this.roots.add(r); }, removeView(r) { this.roots.delete(r); }
    };
    const find = (r, name) => r.findView(name);
    const ui = {
        run: f => f(), post: f => queue.push(f), findByStringId: find,
        inflate() {
            const views = new Map();
            return {findView(id) {
                if (!views.has(id)) views.set(id, new View());
                return views.get(id);
            }, views};
        },
        findView(id) { return [...parent.roots].find(r => r.views.has(id)).findView(id); }
    };
    function Listener(o) { return o; }
    const context = {
        ui, require: () => ui, module: {}, console: {error: e => errors.push(e)},
        Java: {type: () => ({findViewByStringId: find, forEngine: () => host})},
        engines: {myEngine: () => ({id: 3})},
        __aiRegisterCallback(fn) { dispatch = fn; return 5; },
        $autojs: {java: {findClass: () => Listener}},
        android: {text: {TextWatcher: Listener}, widget: {SeekBar: {OnSeekBarChangeListener: Listener},
            TextView: {OnEditorActionListener: Listener}},
            view: {View: {OnFocusChangeListener: Listener, OnClickListener: Listener}}},
        studioPage: {engine, pageId: 'main', xml: '', width: 320, items: [
            {id: 's', type: 'slider'}, {id: 'i', type: 'input', value: 'initial'},
            {id: 'btn', type: 'button', text: 'ok'}
        ]}
    };
    context.global = context;
    vm.createContext(context);
    if (quick) vm.runInContext(bridge, context);
    vm.runInContext(template, context);
    const mount = context.module.exports.mount;
    for (const invalid of [{s: 4}, {bad() {}}, {btn() {}}, null, []]) {
        assert.throws(() => mount(parent, {onChange: invalid}));
        assert.equal(parent.roots.size, 0);
    }
    if (quick) {
        const original = ui.bindStudioInput;
        delete ui.bindStudioInput;
        assert.throws(() => mount(parent, {onChange: {s() {}, i() {}}}), /bindStudioInput/);
        assert.equal(parent.roots.size, 0);
        assert.equal(targets.size, 0);
        mount(parent, {}).dispose();
        ui.bindStudioInput = original;
    }
    const history = [], other = [];
    let clicks = 0;
    const capture = e => {
        assert.equal(e.view, first.get(e.id));
        assert.equal(e.fromUser, e.type === 'slider' ? true : null);
        history.push([e.phase, e.source, e.value]);
    };
    const callbacks = {s: capture, i: capture};
    const first = mount(parent, {data: {i: 'start', s: 32}, onChange: callbacks, onCommit: callbacks,
        on: {btn() { ++clicks; }}});
    const second = mount(parent, {onCommit: {s: e => other.push(e.value)}});
    const s = first.get('s'), i = first.get('i');
    first.get('btn').click();
    assert.equal(clicks, 1);
    first.update({i: 'setup', s: 20});
    s.setProgress(38);
    assert.throws(() => first.update({i: 'broken', s: 35.5}));
    assert.equal(i.getText(), 'setup');
    send(i, 'blur'); send(s, 'start'); send(s, 'stop'); flush();
    assert.deepEqual(history, []);
    send(s, 'start');
    for (const value of [41, 68, 88]) send(s, 'progress', value);
    flush();
    assert.deepEqual(history.splice(0), [41, 68, 88].map(v => ['change', 'touch', v]));
    send(s, 'stop'); send(s, 'stop'); send(s, 'progress', 93); send(s, 'progress', 47); flush();
    assert.deepEqual(history.splice(0), [['commit', 'touch', 88],
        ['change', 'discrete', 93], ['commit', 'discrete', 93],
        ['change', 'discrete', 47], ['commit', 'discrete', 47]]);
    send(second.get('s'), 'progress', 5); flush();
    assert.deepEqual(other, [5]);
    i.setText('测'); i.setText('测试'); i.setText('测试');
    send(i, 'ime'); send(i, 'ime'); send(i, 'blur');
    i.setText(''); send(i, 'blur'); flush();
    assert.deepEqual(history.splice(0), [['change', 'text', '测'], ['change', 'text', '测试'],
        ['commit', 'ime', '测试'], ['change', 'text', ''], ['commit', 'blur', '']]);
    i.setText('covered'); send(s, 'start'); send(s, 'progress', 60);
    first.update({i: 'new', s: 80}); send(i, 'blur'); send(s, 'stop'); flush();
    assert.deepEqual(history, []);
    i.setText('late'); send(i, 'ime'); send(s, 'progress', 65);
    first.dispose(); first.dispose();
    send(s, 'progress', 66); i.setText('later'); flush();
    assert.deepEqual(history, []);
    assert.deepEqual(errors, []);
    second.dispose();
    assert.equal(parent.roots.size, 0);
    assert.equal(targets.size, 0);
    console.log('PASS Studio component value events / JS doubles / ' + engine);
}
for (const engine of ['rhino', 'node', 'quickjs']) verify(engine);
