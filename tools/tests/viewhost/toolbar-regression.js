'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {test} = require('node:test');
const vm = require('node:vm');

const file = path.resolve(__dirname, '../../../apps/app/src/main/assets/mcp/viewhost/lib/ui.js');
const ui = new vm.Script(fs.readFileSync(file, 'utf8'), {filename: file});
const DOWN = 0, UP = 1, MOVE = 2, CANCEL = 3, POINTER_DOWN = 5;

function toolbar({title = false, mode = 'full', width = 1080} = {}) {
    const actions = [], positions = [];
    const device = {width, height: 2400};
    const px = n => Math.round(n * device.width / 1080);
    let x = 120, y = 240, now = 1000;
    const win = {
        getX: () => x, getY: () => y,
        setPosition(left, top) {
            x = left;
            y = top;
            positions.push([x, y]);
        }
    };
    const view = {performClick() { actions.push('click'); return true; }};
    const ctx = vm.createContext({
        device, px, win, barMode: mode, barPress: null, setW: px(648), barDotPx: 72,
        Date: {now: () => now},
        postToWin() {} // Skip Android widget setup. Exercise the production gesture handler directly.
    });
    ui.runInContext(ctx);
    ctx.toggleBar = () => actions.push('toggle');

    function touch(action, dx = 0, dy = 0, elapsed = 16) {
        now += elapsed;
        const event = {
            getActionMasked: () => action,
            getAction: () => action === POINTER_DOWN ? (1 << 8) | action : action,
            getRawX: () => 150 + dx, getRawY: () => 270 + dy
        };
        return ctx.barDragTap(view, event, title);
    }
    return {touch, actions, positions, device, ctx, win};
}

test('a tap clicks the title and toggles the handle in either window mode', () => {
    for (const options of [{title: true}, {}, {mode: 'dot'}]) {
        const {touch, actions, positions} = toolbar(options);
        assert.equal(touch(DOWN), true);
        touch(UP);
        assert.deepEqual(actions, [options.title ? 'click' : 'toggle']);
        assert.deepEqual(positions, []);
    }
});

test('finger jitter below the scaled threshold never moves the window', () => {
    const {touch, actions, positions} = toolbar({title: true, width: 1440});
    touch(DOWN);
    touch(MOVE, 22);
    touch(MOVE, -8, 5);
    touch(UP, -8, 5);
    assert.deepEqual(positions, []);
    assert.deepEqual(actions, ['click']);
});

test('holding a title never folds it and the minimized handle accepts a slower tap', () => {
    const title = toolbar({title: true}), dot = toolbar({mode: 'dot'});
    for (const {touch} of [title, dot]) {
        touch(DOWN);
        touch(UP, 0, 0, 600);
    }
    assert.deepEqual(title.actions, []);
    assert.deepEqual(dot.actions, ['toggle']);
});

test('dragging the title or handle uses raw deltas and stays a drag after returning', () => {
    for (const title of [true, false]) {
        const {touch, actions, positions} = toolbar({title});
        touch(DOWN);
        touch(MOVE, 20);
        touch(MOVE, 50, -30);
        assert.deepEqual(positions, [[140, 240], [170, 210]]);
        touch(MOVE);
        touch(UP);
        assert.deepEqual(actions, []);
    }
});

test('the final pointer position commits a drag even when no MOVE arrived', () => {
    const {touch, actions, positions} = toolbar({title: true});
    touch(DOWN);
    touch(UP, 16, 16);
    assert.deepEqual(positions, [[136, 256]]);
    assert.deepEqual(actions, []);
});

test('cancellation and a second pointer suppress the old tap and allow a fresh one', () => {
    for (const action of [CANCEL, POINTER_DOWN]) {
        const {touch, actions, positions} = toolbar();
        touch(DOWN);
        touch(action);
        touch(MOVE, 75);
        touch(UP);
        assert.deepEqual(actions, []);
        assert.deepEqual(positions, []);
        touch(DOWN);
        touch(UP);
        assert.deepEqual(actions, ['toggle']);
    }
});

test('dragging past the screen edges keeps the controls reachable', () => {
    for (const mode of ['full', 'dot']) {
        const {touch, actions, positions, device} = toolbar({mode});
        touch(DOWN);
        touch(MOVE, -3000, -3000);
        touch(MOVE, 3000, 3000);
        touch(UP, 3000, 3000);
        assert.deepEqual(positions[0], [0, 0]);
        const [left, top] = positions.at(-1);
        assert.equal(left, device.width - (mode === 'dot' ? 72 : 648));
        assert.ok(top > 240 && top + 72 <= device.height);
        assert.deepEqual(actions, []);
    }
});

test('title drag keeps the entire measured panel and lower grip inside system insets', () => {
    const {touch, positions, ctx, win} = toolbar({title: true});
    ctx.panelFrame = {left: 96, top: 80, right: 1070, bottom: 2200};
    ctx.java = {lang:{Integer:{TYPE:1},reflect:{Array:{newInstance:()=>[0,0]}}}};
    win.root = {getWidth:()=>700, getHeight:()=>1340, getLocationOnScreen(pos) {
        pos[0]=win.getX()+96;pos[1]=win.getY()+80;
    }};
    touch(DOWN);touch(MOVE,9999,9999);touch(UP,-9999,-9999);
    assert.deepEqual(positions, [[274,780],[0,0]]);
});

test('Node surface keeps both borders and a uniform scale without compounding', () => {
    const ctx = vm.createContext({px: n => n, postToWin() {}});
    ui.runInContext(ctx);
    let x = 1, y = 1, writes = 0;
    const wrapper = {
        getScaleX: () => x, getScaleY: () => y,
        setScaleX(v) { x = v; writes++; }, setScaleY(v) { y = v; writes++; }
    };
    for (const width of [648, 493, 864, 648]) {
        ctx.insetNodeSurface(wrapper, width);
        assert.equal(x, y);
        assert.ok(Math.abs(x * width - (width - 4)) < 1e-6);
        const before = writes;
        ctx.insetNodeSurface(wrapper, width);
        assert.equal(writes, before);
    }
    ctx.insetNodeSurface(wrapper, 0);
    assert.equal(x, 1);
    assert.equal(y, 1);
});
