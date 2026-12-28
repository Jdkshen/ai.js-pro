'use strict';

// Execute the packaged scripts with an isolated display. No screen, file or device operations.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const asset = name => fs.readFileSync(path.resolve(__dirname, '../../apps/app/src/main/assets/sample', name + '.js'), 'utf8');

const screen = { displayId: 42, width: 480, height: 800, dpi: 240 };
function sandbox(target = screen) {
    const plugins = { getDisplayInfo: () => target };
    const modules = { plugins };
    const messages = [];
    const ctx = {
        $plugins: plugins, device: target, console: { log: text => messages.push(text), error: assert.fail },
        log: text => messages.push(text), toastLog: text => messages.push(text), sleep() {},
        require(name) { assert.ok(Object.hasOwn(modules, name), name); return modules[name]; }
    };
    return { ctx, modules, messages };
}
const run = (name, ctx) => vm.runInNewContext(asset(name), ctx, { filename: name, timeout: 3000 });

for (const engine of ['Rhino', 'QuickJS', 'Node']) {
    const name = engine + ' 引擎/三引擎统一示例/虚拟屏截图与尺寸';
    test(engine + ' skips main-screen recording and reads exactly one virtual frame', async () => {
        for (const target of [null, screen]) {
            const { ctx, modules, messages } = sandbox(target);
            let captures = 0, recycled = 0, stopped = 0;
            function capture() {
                captures++;
                return { width: screen.width, height: screen.height, recycle() { recycled++; } };
            }
            if (engine === 'Node') {
                delete ctx.$plugins;
                modules.media_projection = {
                    requestScreenCapture: async () => ({ latestImage: capture, stop() { stopped++; } })
                };
            } else {
                ctx.requestScreenCapture = () => { assert.ok(target); return true; };
                ctx.images = { captureScreen: capture, stopScreenCapture() { stopped++; } };
            }
            run(name, ctx);
            await new Promise(resolve => setImmediate(resolve));
            assert.deepEqual([captures, recycled, stopped], target ? [1, 1, 1] : [0, 0, 0]);
            assert.match(messages[0], target ? /42 .*480 × 800/ : /普通运行/);
        }
    });
}

test('Rhino async screenshot schedules three bounded synchronous reads on virtual display', () => {
    const { ctx } = sandbox();
    const pending = new Map();
    let captures = 0, recycled = 0, stopped = 0;
    ctx.setTimeout = (cb, delay) => { pending.set(delay, cb); return delay; };
    ctx.clearTimeout = delay => pending.delete(delay);
    ctx.requestScreenCapture = opts => { assert.equal(opts.async, false); return true; };
    ctx.images = {
        captureScreen() { captures++; return { recycle() { recycled++; } }; },
        findColor() { return null; },
        stopScreenCapture() { stopped++; }
    };
    run('Rhino 引擎/图片与图色处理/找图/异步截图', ctx);
    for (let i = 0; i < 2; i++) {
        const cb = pending.get(250);
        pending.delete(250);
        cb();
    }
    assert.deepEqual([captures, recycled, stopped, pending.size], [3, 3, 1, 0]);
});

test('Rhino uses scaled virtual gestures without input device or home', () => {
    for (const [file, fingers] of Object.entries({
        RootAutomator2: 2, RootAutomator双指捏合: 2, 三指下滑: 3, 双指捏合: 2, 三指捏合: 3
    })) {
        const { ctx } = sandbox();
        let metrics, count = 0;
        ctx.setScreenMetrics = (w, h) => { metrics = [w, h]; };
        ctx.click = ctx.swipe = ctx.press = () => true;
        ctx.gestures = (...strokes) => {
            assert.deepEqual(metrics, [1080, 1920]);
            count = strokes.length;
            for (const s of strokes) for (const [x, y] of s.slice(1)) {
                assert.ok(x >= 0 && x < metrics[0] && y >= 0 && y < metrics[1]);
            }
        };
        run('Rhino 引擎/安卓7.0+点按和手势/' + file, ctx);
        assert.equal(count, fingers);
    }
});

test('Node gestures stay inside the bound display, including landscape', async () => {
    for (const target of [screen, { width: 800, height: 360 }]) {
        for (const file of ['root-automator2', '无障碍/坐标点击与滑动']) {
            const { ctx, modules } = sandbox(target);
            const pointers = [];
            function check(x, y) {
                assert.ok(Number.isInteger(x) && x >= 0 && x < target.width);
                assert.ok(Number.isInteger(y) && y >= 0 && y < target.height);
            }
            function stroke(points) { for (const p of points) check(p.x, p.y); }
            modules.device = { device: {} };
            modules.root_automator = {};
            modules.lang = { delay: async () => {} };
            modules.accessibility = {
                click: check, longClick: check, press: check,
                swipe(x, y, x2, y2) { check(x, y); check(x2, y2); },
                StrokeDescription: class { constructor(points) { stroke(points); } },
                performGesture: stroke,
                performGestures(strokes) { pointers.push(strokes.length); }
            };
            await run('Node 引擎/Node.js/' + file, ctx);
            assert.deepEqual(pointers, [file === 'root-automator2' ? 2 : 3]);
        }
    }
});

test('QuickJS touches and shell controls do not open phone permissions or direct input devices', () => {
    for (const file of ['触控/Shizuku 单指触控', '触控/Root 多点触控',
        '系统与设备/QuickJS Shizuku Shell 点击', '系统与设备/QuickJS Shizuku Shell 自动滑动']) {
        const { ctx } = sandbox();
        let points = 0;
        function check(x, y) {
            assert.ok(x >= 0 && x < screen.width && y >= 0 && y < screen.height);
            points++;
        }
        ctx.dialogs = { confirm: () => true };
        ctx.gestures = (...strokes) => {
            for (const s of strokes) for (const p of s.slice(2)) check(...p);
            return true;
        };
        ctx.swipe = (x, y, toX, toY) => { check(x, y); check(toX, toY); return true; };
        ctx.performance = performance;
        ctx.shizuku = { shell(command) {
            assert.match(command, /^input (tap|swipe) /);
            const args = command.split(' ').slice(2).map(Number);
            check(...args);
            if (args.length > 2) check(...args.slice(2));
            return { code: 0 };
        } };
        run('QuickJS 引擎/' + file, ctx);
        assert.ok(points > 0);
    }
});

test('Node skips phone-global actions and still delivers back and home to virtual screen', async () => {
    const { ctx, modules } = sandbox();
    const calls = [];
    modules.accessibility = { back: () => calls.push('back'), home: () => calls.push('home') };
    modules.device = { OS: {} };
    modules.lang = modules.toast = modules.notification = modules.clip_manager = {};
    modules.power_manager = { isIgnoringBatteryOptimizations: () => true, isScreenOn: () => true };
    for (const name of ['无障碍/模拟按键与其他动作', '电量优化与设备唤醒', '剪贴板', '通知与Toast监听']) {
        await run('Node 引擎/Node.js/' + name, { ...ctx });
    }
    assert.deepEqual(calls, ['back', 'home']);
});

test('QuickJS uses a per-screen source in each child and rejects a missing inherited target', () => {
    const name = 'QuickJS 引擎/图色处理/引擎共享截图';
    for (const childTarget of [screen, null]) {
        let workers = 0, frames = 0, released = 0;
        const { ctx } = sandbox();
        ctx.images = { requestScreenCapture: () => true, stopScreenCapture: () => {} };
        ctx.engines = { execScript(label, script) {
            workers++;
            const child = sandbox(childTarget).ctx;
            child.images = {
                requestScreenCapture() { assert.ok(childTarget); return true; },
                captureScreen() { frames++; return { ...screen, recycle() { released++; } }; },
                stopScreenCapture() {}
            };
            vm.runInNewContext(script, child);
            return { isDestroyed: () => true };
        } };
        if (childTarget) {
            run(name, ctx);
            assert.deepEqual([workers, frames, released], [2, 8, 8]);
        } else {
            assert.throws(() => run(name, ctx), /未继承|没有继承/);
            assert.equal(frames, 0);
        }
    }
});

test('QuickJS floating menu stays within the virtual screen, including narrow and landscape targets', () => {
    for (const target of [screen, { width: 288, height: 640 }, { width: 640, height: 288 }]) {
        for (const [file, count] of [['QuickJS 圆形触摸穿透', 8], ['无闪现悬浮球与开合菜单', 2]]) {
            const { ctx } = sandbox(target);
            const closed = new Set();
            let windows = 0;
            ctx.runOnMainThread = work => work();
            ctx.exit = () => {};
            ctx.floaty = {
                touchRegionInfo: () => ({ supported: true }),
                window(xml, { x, y }) {
                    const [, w, h] = xml.match(/w="(\d+)px" h="(\d+)px"/).map(Number);
                    assert.ok(w > 0 && x >= 0 && x + w <= target.width);
                    assert.ok(h > 0 && y >= 0 && y + h <= target.height);
                    for (const [, iw, ih, left, top] of xml.matchAll(/w="(\d+)px" h="(\d+)px" margin="(-?\d+)px (-?\d+)px/g)) {
                        assert.ok(+left >= 0 && +left + +iw <= w);
                        assert.ok(+top >= 0 && +top + +ih <= h);
                    }
                    windows++;
                    const noop = () => {};
                    const control = { click: noop, on: noop, onTouch: noop, setText: noop, setClipToOutline: noop };
                    const win = {
                        c: control, view: control, label: control,
                        getX: () => x, getY: () => y, getWidth: () => w, getHeight: () => h,
                        setAlpha: () => win, setScale: () => win, setTouchable: noop,
                        setOutlineShape: noop, setCornerRadius: noop, setShape: noop, getTouchRegion: () => ({}),
                        animate: noop, show: noop, hide: noop, isShown: () => false, setAdjustEnabled: noop,
                        close: () => closed.add(win)
                    };
                    for (let i = 0; i < 5; i++) win['item' + i] = control;
                    return win;
                }
            };
            run('QuickJS 引擎/悬浮窗/' + file, ctx);
            assert.deepEqual([windows, closed.size], [count, count]);
        }
    }
});
