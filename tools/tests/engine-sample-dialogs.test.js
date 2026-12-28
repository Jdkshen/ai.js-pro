'use strict';
// Exercise only the reviewed dialog scripts and the QuickJS assertion helpers.
// Android calls, downloads and output files all use in-memory substitutes.
const assert = require('node:assert/strict');
const { EventEmitter } = require('node:events');
const fs = require('node:fs');
const path = require('node:path');
const stream = require('node:stream');
const test = require('node:test');
const vm = require('node:vm');

function sample(name) {
    return fs.readFileSync(path.resolve(__dirname, '../../apps/app/src/main/assets/sample', name), 'utf8');
}

async function nodeDialog(position, options = {}) {
    const events = [], errors = [], holds = new Set();
    const dialog = new EventEmitter();
    dialog.show = () => setImmediate(() => {
        if (options.cancel) dialog.emit('cancel');
        dialog.emit('multi_choice', options.cancel ? [] : [1], options.cancel ? [] : ['香蕉']);
        dialog.emit('dismiss', dialog);
    });
    dialog.dismiss = () => events.push('dismiss');
    dialog.setProgress = n => events.push(n);
    const modules = {
        dialogs: {
            showSelectDialog: async () => position,
            showSingleChoiceDialog: async () => options.cancel ? -1 : 1,
            showInputDialog: async () => options.cancel ? null : 'mock.jpg',
            showAlertDialog: async () => {
                await Promise.resolve();
                events.push('alert closed');
            },
            showMultiChoiceDialog: async () => events.push('multi'),
            buildDialog: async () => dialog,
            showDialog: async () => dialog
        },
        toast: { showToast: message => events.push(message) },
        app: { viewFile: () => events.push('view') },
        axios: {
            async get() {
                if (options.fail) throw new Error('offline');
                return {
                    headers: { 'content-length': options.length },
                    data: stream.Readable.from([Buffer.from('12'), Buffer.from('34')])
                };
            }
        },
        fs: { createWriteStream: () => new stream.Writable({ write(chunk, encoding, cb) { cb(); } }) },
        path,
        'node:stream': stream,
        'node:stream/promises': require('node:stream/promises')
    };
    await vm.runInNewContext(sample('Node 引擎/Node.js/对话框.js'), {
        __dirname: '/sample',
        require(name) {
            assert.ok(Object.hasOwn(modules, name), name);
            return modules[name];
        },
        console: { error: error => errors.push(error.message) },
        $autojs: {
            keepRunning() { events.push('hold'); holds.add(1); return 1; },
            cancelKeepRunning(id) { assert.ok(holds.delete(id)); events.push('release'); }
        }
    });
    assert.deepEqual(errors, options.fail ? ['offline'] : []);
    assert.equal(holds.size, 0);
    assert.equal(events.shift(), 'hold');
    assert.equal(events.pop(), 'release');
    return events;
}

test('Node dialog cancellation emits one result and releases its own keep-alive', async () => {
    assert.deepEqual(await nodeDialog(-1), []);
    assert.deepEqual(await nodeDialog(1, { cancel: true }), ['未选择']);
    assert.deepEqual(await nodeDialog(2, { cancel: true }), ['选择取消']);
    assert.match((await nodeDialog(2))[0], /香蕉/);
    assert.deepEqual(await nodeDialog(3, { cancel: true }), []);
    assert.deepEqual(await nodeDialog(4), ['alert closed', 'multi']);
});

test('Node progress stays finite and a failed download closes without opening a file', async () => {
    for (const length of [undefined, '0', '4']) {
        const events = await nodeDialog(3, { length });
        assert.deepEqual(events.filter(item => typeof item === 'number'), length === '4' ? [50, 100] : []);
        assert.equal(events[events.length - 1], 'view');
        assert.ok(events.indexOf('dismiss') >= 0);
    }
    const failed = await nodeDialog(3, { fail: true });
    assert.deepEqual(failed, ['下载失败: Error: offline', 'dismiss']);
});

async function calculator(uiMode, responses) {
    const alerts = [], exit = new Error('exit');
    const answer = () => {
        assert.ok(responses.length, 'unexpected extra prompt');
        const value = responses.shift();
        return uiMode ? Promise.resolve(value) : value;
    };
    let click;
    const context = {
        ui: { calc: { click(fn) { click = fn; } } },
        dialogs: { rawInput: answer, singleChoice: answer },
        alert: (title, text) => alerts.push(text ?? title),
        exit() { throw exit; }
    };
    if (uiMode) {
        const source = sample('Rhino 引擎/对话框/UI模式下使用对话框.js');
        // Skip Rhino's XML layout literal. Only register the calculator handler.
        vm.runInNewContext(source.slice(source.indexOf('function readNumber(')), context);
        click();
        await new Promise(resolve => setImmediate(resolve));
    } else {
        try {
            vm.runInNewContext(sample('Rhino 引擎/对话框/简单计算器.js'), context);
        } catch (error) {
            if (error !== exit) throw error;
        }
    }
    assert.equal(responses.length, 0);
    return alerts;
}

for (const uiMode of [false, true]) {
    test('Rhino calculator handles cancel, invalid input and zero in ' + (uiMode ? 'UI' : 'script') + ' mode', async () => {
        assert.deepEqual(await calculator(uiMode, [null]), []);
        assert.deepEqual(await calculator(uiMode, ['5', -1]), []);
        assert.deepEqual(await calculator(uiMode, ['1', 0, null]), []);
        assert.deepEqual(await calculator(uiMode, ['2.5', 1, '2.5']), ['0']);
        assert.deepEqual(await calculator(uiMode, ['1.5', 2, '3']), ['4.5']);
        assert.deepEqual(await calculator(uiMode, ['1', 3, '0']), ['除数不能为零']);
        assert.deepEqual(await calculator(uiMode, ['3abc']), ['请输入有效数字']);
    });
}

test('QuickJS frame assertions distinguish unavailable, failed and successful cases and release resources', () => {
    const source = sample('QuickJS 引擎/回归测试/QuickJS 全模块回归测试.js');
    const start = source.indexOf('var pass =');
    const end = source.indexOf("console.log('=== QuickJS", start);
    assert.ok(start >= 0 && end > start);
    let releases = 0, recycles = 0;
    const images = { captureScreen: () => null };
    const context = { images, console: { log() {}, warn() {}, error() {} } };
    vm.runInNewContext(source.slice(start, end), context);
    const check = context.assertWithScreenFrame;
    check('no source', () => assert.fail('missing frame'));
    images.opencv = {
        Mat: class { setTo() {} release() { releases++; } },
        CvType: { CV_8UC4: 4 },
        Scalar: class {}
    };
    images.matToImage = () => null;
    check('conversion failed', () => assert.fail('missing frame'));
    images.matToImage = () => ({ recycle() { recycles++; } });
    check('pass', () => true);
    assert.throws(() => check('test error', () => { throw new Error('test error'); }), /test error/);
    images.matToImage = () => { throw new Error('conversion error'); };
    assert.throws(() => check('conversion error', () => true), /conversion error/);
    assert.deepEqual([context.pass, context.fail, context.skipped], [1, 1, 1]);
    assert.deepEqual([releases, recycles], [4, 2]);
});
