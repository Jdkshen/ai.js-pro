'use strict';
const assert = require('node:assert/strict');
const {EventEmitter} = require('node:events');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const script = fs.readFileSync(path.resolve(__dirname,
    '../apps/app/src/main/assets/editor/ace/pinch.js'), 'utf8');

function sandbox(isActive) {
    const win = new EventEmitter(), editor = new EventEmitter();
    const frames = new Map(), sizes = [], writes = [];
    let seq = 0, font = 16, left = 240, top = 560, changes = 0;
    function style() {
        return new Proxy({}, {set(obj, key, value) {
            writes.push(key);
            obj[key] = value;
            return true;
        }});
    }
    Object.assign(win, {
        window: win, scrollX: 0, scrollY: 0,
        addEventListener: win.on, removeEventListener: win.off,
        requestAnimationFrame(fn) { frames.set(++seq, fn); return seq; },
        cancelAnimationFrame(id) { frames.delete(id); },
        document: {body: {style: style()}},
        getComputedStyle: () => ({backgroundColor: '#222'})
    });
    const range = {clone: () => range};
    Object.assign(editor, {
        container: {style: style(), contains: target => target === editor.container,
            getBoundingClientRect: () => ({left: 0, top: 0, width: 320, height: 480})},
        getSelectionRange: () => range, selection: {setSelectionRange() {}},
        getFontSize: () => font, setFontSize(size) { sizes.push(size); font = size; },
        session: {
            getScrollTop: () => top, setScrollTop(value) { top = value; },
            getScrollLeft: () => left, setScrollLeft(value) { left = value; }
        },
        renderer: {
            get characterWidth() { return font / 2; }, get lineHeight() { return font; },
            screenToTextCoordinates(x, y) {
                return {row: Math.floor((top+y)/font), column: Math.floor((left+x)*2/font)};
            },
            textToScreenCoordinates(row, col) {
                return {pageX: col*font/2-left, pageY: row*font-top};
            }
        }
    });
    vm.runInNewContext(script, win, {filename: 'pinch.js'});
    const pinch = win.installEditorPinch(editor, () => changes++, isActive);
    function touch(type, ...xs) {
        const event = {type, target: editor.container,
            touches: xs.map((clientX, identifier) => ({clientX, clientY: 240, identifier})),
            preventDefault() { this.prevented = true; },
            stopImmediatePropagation() { this.stopped = true; }};
        win.emit(type, event);
        return event;
    }
    touch('touchstart', 110);
    touch('touchstart', 110, 210);
    return {editor, win, pinch, touch, frames, sizes, writes, changes: () => changes,
        move: span => touch('touchmove', 160-span/2, 160+span/2),
        tick() {
            const pending = [...frames.values()];
            frames.clear();
            for (const fn of pending) fn(16 * seq);
        }};
}

{
    const s = sandbox();
    s.move(90);
    s.move(65);
    assert.equal(s.frames.size, 1, 'coalesce moves within a display frame');
    s.tick();
    assert.deepEqual(s.writes, [], 'pinching must never scale the viewport or repaint the page background');
    assert.deepEqual(s.sizes, [10.5], 'reflow code during the gesture at half-pixel steps');
    assert.deepEqual(s.editor.renderer.textToScreenCoordinates(50, 50), {pageX: 160, pageY: 240});
    s.move(20);
    s.tick();
    assert.equal(s.editor.getFontSize(), 8);
    s.move(290);
    s.touch('touchend', 15);
    assert.equal(s.editor.getFontSize(), 40, 'commit on the first lift');
    const tail = s.touch('touchmove', 30);
    assert.ok(tail.prevented && tail.stopped, 'the remaining finger must not scroll the editor');
    s.touch('touchend');
    assert.equal(s.frames.size, 0);
    assert.deepEqual(s.sizes, [10.5, 8, 40], 'release flushes the final move without waiting for a frame');
    assert.ok(s.changes() > 0);
    assert.deepEqual(s.writes, []);
}
{
    const s = sandbox();
    s.move(150);
    s.tick();
    assert.equal(s.editor.getFontSize(), 24);
    s.move(125);
    s.touch('touchcancel');
    s.tick();
    assert.equal(s.editor.getFontSize(), 16);
    assert.equal(s.editor.session.getScrollLeft(), 240);
    assert.equal(s.editor.session.getScrollTop(), 560);
}
for (const end of ['touchend', 'touchcancel']) {
    const s = sandbox(), limits = [];
    Object.assign(s.editor.session, {
        getUseWrapMode: () => true, getLength: () => 20000,
        getWrapLimit: () => 80, getWrapLimitRange: () => ({min: 20, max: 100}),
        setWrapLimitRange(min, max) { limits.push([min, max]); }
    });
    s.move(120);
    s.tick();
    s.move(140);
    s.tick();
    assert.deepEqual(limits, [[80, 80]], 'freeze wrapping only once on large files');
    s.touch(end);
    assert.deepEqual(limits, [[80, 80], [20, 100]], end + ' restores custom wrap limits');
}
{
    const s = sandbox(), r = s.editor.renderer;
    const positions = [], setSize = s.editor.setFontSize;
    r.freeze = () => {r.$frozen = true;};
    r.unfreeze = () => {r.$frozen = false;};
    r.updateFull = () => {
        if (!r.$frozen) positions.push(r.textToScreenCoordinates(50,50).pageY);
    };
    s.editor.setFontSize = size => {setSize(size); r.updateFull(true);};
    s.move(80); s.tick();
    s.move(150); s.tick();
    s.touch('touchcancel');
    assert.deepEqual(positions, [240,240,240], 'no paint at the old offset after the size changes');
    assert.equal(r.$frozen, false);
    s.touch('touchstart', 110, 210);
    s.editor.setFontSize = () => {throw new Error('font unavailable');};
    s.move(150);
    assert.throws(() => s.tick(), /font unavailable/);
    assert.equal(r.$frozen, false, 'an error cannot leave Ace frozen');
}
for (const end of ['touchend', 'touchcancel', 'changeSession', 'hidden', 'destroy', 'idle', 'small']) {
    const s = sandbox(() => end !== 'hidden');
    s.touch('touchcancel');
    const calls = [];
    const tokenizer = {
        running: end !== 'idle',
        stop() { calls.push('pause'); this.running = false; },
        scheduleStart() { calls.push('resume'); this.running = true; }
    };
    Object.assign(s.editor.session, {getLength: () => end === 'small' ? 50 : 2000, bgTokenizer:tokenizer});
    s.touch('touchstart', 110);
    assert.deepEqual(calls, [], 'single-finger interaction leaves highlighting alone');
    s.touch('touchstart', 110, 210);
    if (end === 'changeSession') {
        s.editor.session = {};
        s.editor.emit(end);
    } else if (end === 'destroy') s.pinch.destroy();
    else s.touch(end === 'touchcancel' ? end : 'touchend');
    if (end === 'small' || end === 'idle') assert.deepEqual(calls, []);
    else if (end === 'touchend' || end === 'touchcancel') assert.deepEqual(calls, ['pause', 'resume']);
    else assert.deepEqual(calls, ['pause'], 'do not restart highlighting in inactive tabs');
}
for (const end of ['touchend', 'touchcancel', 'changeSession']) {
    const s = sandbox(), r = s.editor.renderer;
    const events = [], style = {display:'block'};
    r.scroller = {style:{}, offsetLeft:32};
    r.$gutter = {style:{}};
    r.layerConfig = {};
    r.$textLayer = {element:{style}};
    r.freeze = () => {r.$frozen = true;};
    r.unfreeze = () => {r.$frozen = false;};
    r.updateFull = () => events.push('paint');
    r.$gutterLayer = {$updateGutterWidth(config) {
        assert.equal(config, r.layerConfig);
        assert.ok(r.$frozen);
        events.push('gutter');
    }};
    Object.assign(s.editor.session, {
        getUseWrapMode: () => true, getLength: () => 2000,
        getWrapLimit: () => 40, getWrapLimitRange: () => ({min: 0, max: 100}),
        setWrapLimitRange(min, max) { events.push(min + ':' + max); }
    });
    s.move(150);
    s.tick();
    assert.deepEqual(events, [], 'a transform-only preview does not schedule a new layout');
    s.move(75);
    s.tick();
    assert.deepEqual(events, ['40:40', 'paint']);
    assert.equal(style.display, 'block', 'tokens visible before the frame is presented');
    if (end === 'changeSession') {
        s.editor.session = {};
        s.editor.emit(end);
        assert.deepEqual(events, ['40:40','paint','0:100'], 'never update the next tab with the old gutter');
    } else {
        s.touch(end);
        assert.deepEqual(events, ['40:40','paint','gutter','0:100','paint'], 'resolve the gutter before reflow');
    }
    assert.equal(style.display, 'block');
}
{
    const s = sandbox(), r = s.editor.renderer;
    const style = {display:''};
    r.$textLayer = {element:{style}};
    r.freeze = () => {r.$frozen = true;};
    r.unfreeze = () => {r.$frozen = false;};
    r.updateFull = () => {throw new Error('layout interrupted');};
    Object.assign(s.editor.session, {getLength: () => 1400, getUseWrapMode: () => false});
    s.move(70);
    assert.throws(() => s.tick(), /layout interrupted/);
    assert.equal(r.$frozen, false);
    assert.equal(style.display, '', 'restore the original token layer after a failed paint');
}
for (const jump of [false, true]) {
    const s = sandbox(), r = s.editor.renderer;
    s.touch('touchcancel');
    s.pinch.setFontSize(40);
    Object.assign(s.editor.session, {getLength: () => 1800, getUseWrapMode: () => false});
    r.scroller = {offsetLeft:32, style:{}};
    r.$gutter = {style:{}};
    s.touch('touchstart', 110, 210);
    for (const span of (jump ? [25, 20] : [95, 62, 40, 30, 20])) {
        s.move(span);
        s.tick();
        assert.ok(s.editor.getFontSize() <= s.pinch.fontSize(), 'preview must always cover the viewport');
    }
    s.touch('touchend');
    assert.deepEqual(s.sizes, jump ? [40,8] : [40,16,8],
        'large fonts use one intermediate fill only when it covers the requested size');
    assert.equal(s.editor.getFontSize(), 8);
}
for (const end of ['touchend', 'touchcancel', 'changeSession', 'destroy']) {
    const s = sandbox();
    const scroller = {offsetLeft: 32, style: {transform:'', transformOrigin:'', willChange:''}};
    const gutter = {style: {...scroller.style}};
    let probes = 0;
    const metrics = {
        $measureNode: {
            parentNode: {appendChild() {probes++;}},
            cloneNode() {return {style:{}, remove() {probes--;}};}
        },
        $measureSizes(node) {
            const size = parseFloat(node.style.fontSize);
            return {width:size/2, height:size===12 ? 13 : size};
        }
    };
    Object.assign(s.editor.renderer, {scroller, $gutter:gutter, $fontMetrics:metrics});
    Object.assign(s.editor.session, {getLength: () => 12000, getUseWrapMode: () => false});
    for (const span of [160, 90, 45, 60, 75]) {
        s.move(span);
        s.tick();
        const [, x, y, sx, sy] = scroller.style.transform
            .match(/^translate\(([-.\d]+)px,([-.\d]+)px\) scale\(([.\d]+),([.\d]+)\)$/).map(Number);
        assert.ok(sy >= 1 && y <= 0 && y + 480 * sy >= 480);
        assert.ok(x + 32 <= 32 * sx && x + 32 + 288 * sx >= 320);
        assert.equal(gutter.style.transform, 'translateY('+y+'px) scale('+sx+','+sy+')');
        if (span === 75) assert.equal(sy * 8, 13, 'preview must use actual measured line spacing');
    }
    assert.equal(probes, 1);
    assert.deepEqual(s.writes, []);
    assert.deepEqual(s.sizes, [8], 'one buffer fill across both directions');
    assert.equal(s.pinch.fontSize(), 12, 'session snapshot exposes the requested size');
    if (end === 'changeSession') {
        s.editor.session = {};
        s.editor.emit(end);
    } else if (end === 'destroy') s.pinch.destroy();
    else s.touch(end);
    assert.equal(probes, 0);
    for (const {style} of [scroller, gutter]) {
        assert.deepEqual(style, {transform:'', transformOrigin:'', willChange:''});
    }
    if (end === 'touchend') assert.equal(s.editor.getFontSize(), 12);
    if (end === 'touchcancel') assert.equal(s.editor.getFontSize(), 16);
}
{
    const s = sandbox();
    s.move(150);
    s.editor.session = {};
    s.editor.emit('changeSession');
    s.tick();
    s.touch('touchend');
    assert.deepEqual(s.sizes, [], 'old gesture must not update the new tab');
    assert.equal(s.changes(), 0);
}
{
    const s = sandbox();
    s.move(150);
    s.pinch.destroy();
    assert.equal(s.frames.size, 0);
    assert.deepEqual(s.win.eventNames(), []);
    assert.deepEqual(s.editor.eventNames(), []);
}
console.log('PASS: Ace pinch viewport, live font, anchor, cancellation, wrapping, tab isolation and cleanup');
