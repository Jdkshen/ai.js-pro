'use strict';

// Run with node. Exercise the production JS adapters and the component factory.
// Only the Android plugin lookup and Java SDK are simulated. No codec is loaded.
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const assert = require('node:assert/strict');
const entry = require('../../../../../tools/components/ffmpeg/assets/scripts/index.js');
const pkg = 'org.autojs.plugin.ffmpeg';

function runModule(asset, context) {
    const file = path.resolve(__dirname, '../../main/assets', asset);
    vm.runInNewContext(fs.readFileSync(file, 'utf8'), context, { filename: file });
}

function setup() {
    const state = { kind: 'missing', commands: [] };
    const sdk = {
        getVersion: () => 'test',
        execJson(raw) {
            state.commands.push(JSON.parse(raw));
            return JSON.stringify({ code: 0 });
        }
    };
    const handle = {
        unwrap: () => sdk,
        mainScriptPath: '/plugin/index.js',
        getMainScriptPath: () => '/plugin/index.js',
        getPluginMethodNames: () => ['getVersion', 'execJson']
    };
    function isInstalled(name) {
        assert.equal(name, pkg);
        return state.kind !== 'missing';
    }
    function load(name) {
        if (!isInstalled(name)) throw new Error('COMPONENT_NOT_INSTALLED');
        return handle;
    }
    function requireEntry(file) {
        assert.equal(file, handle.mainScriptPath);
        return state.kind === 'apk'
            ? () => ({ inProcess: { exec: () => 'old plugin' } })
            : entry;
    }

    const rhino = { module: { exports: {} }, require: requireEntry };
    runModule('modules/__plugins__.js', rhino);
    const rhinoPlugins = rhino.module.exports({ plugins: { load, isInstalled } }, {});

    const quick = {
        engines: { myEngine: () => ({ id: 3 }) },
        __aiModernModules: {},
        Java: { type(name) {
            assert.equal(name, 'com.stardust.autojs.engine.QuickJsApiExtensions');
            return { forEngine(id) {
                assert.equal(id, 3);
                return { loadPlugin: load, isPluginInstalled: isInstalled };
            } };
        } },
        require: requireEntry
    };
    runModule('modules/qjs-plugins.js', quick);
    assert.equal(quick.$plugins, quick.__aiModernModules.plugins);

    let nodePlugins;
    runModule('node24/modules/plugins.js', {
        require: requireEntry,
        __ajsRegisterModule(name, factory) {
            assert.equal(name, 'plugins');
            nodePlugins = factory({ wrapJavaValue: () => sdk });
        },
        __autojsHostRaw(raw) {
            const request = JSON.parse(raw);
            assert.equal(request.kind, 'plugins');
            const present = isInstalled(request.packageName);
            if (request.action === 'isInstalled') return JSON.stringify({ ok: true, value: present });
            assert.equal(request.action, 'load');
            if (!present) return JSON.stringify({ ok: false, error: 'COMPONENT_NOT_INSTALLED' });
            return JSON.stringify({ ok: true, value: { javaObject: 1, mainScriptPath: handle.mainScriptPath } });
        }
    });
    return { state, plugins: { Rhino: rhinoPlugins, QuickJS: quick.$plugins, Node: nodePlugins } };
}

async function check() {
    const { state, plugins } = setup();
    for (const [engine, api] of Object.entries(plugins)) {
        state.kind = 'missing';
        assert.equal(api.isInstalled(pkg), false);
        assert.throws(() => api.isInstalled(' '));
        await assert.rejects(async () => api.load(pkg), /COMPONENT_NOT_INSTALLED/);

        state.kind = 'apk';
        assert.equal(api.isInstalled(pkg), true);
        const legacy = await api.load(pkg);
        assert.equal(legacy.inProcess.exec('-version'), 'old plugin');

        state.kind = 'component';
        assert.equal(api.isInstalled(pkg), true);
        const ffmpeg = await api.load(pkg);
        const command = ['-i', '测试 音频.ogg', '-vn', 'a.mp3'];
        for (const args of ['-version', command]) {
            assert.equal((await ffmpeg.inProcess.exec(args)).code, 0);
            assert.deepEqual(state.commands.pop(), args);
        }
        assert.throws(() => ffmpeg.inProcess.exec([null]));
        assert.equal(state.commands.length, 0);
        console.log('PASS', engine, 'FFmpeg adapter');
    }
}

check().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
