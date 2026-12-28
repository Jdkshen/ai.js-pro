'use strict';

const assert = require('node:assert/strict');
const { EventEmitter } = require('node:events');
const fs = require('node:fs');
const path = require('node:path');
const { PassThrough } = require('node:stream');
const vm = require('node:vm');

const preludePath = path.resolve(__dirname, '../../main/assets/node24/prelude.js');
const inherited = { PATH: '/system/bin' };
const fakeProcess = Object.assign(new EventEmitter(), {
    platform: 'android',
    env: inherited,
    cwd: () => '/project'
});
const childEnvironments = [];
let registry = 'https://first.example/npm/';
let registryReads = 0;
let preparations = 0;

const sandbox = {
    process: fakeProcess,
    URLSearchParams,
    console,
    setInterval,
    clearInterval,
    setTimeout,
    clearTimeout,
    require(name) {
        if (name === 'fs') return { mkdirSync() {}, writeFileSync() {}, existsSync: () => false };
        if (name === 'module') return {};
        if (name === 'child_process') {
            return {
                spawn(file, args, { env }) {
                    childEnvironments.push(env);
                    const child = new EventEmitter();
                    child.stdout = new PassThrough();
                    child.stderr = new PassThrough();
                    queueMicrotask(() => child.emit('close', 0, null));
                    return child;
                }
            };
        }
        return require(name);
    },
    __autojsHost(raw) {
        const request = JSON.parse(raw);
        let value;
        if (request.kind === 'java' && request.op === 'class') {
            value = { $class: request.name };
        } else if (request.kind === 'java' && request.op === 'member') {
            value = { kind: 'method' };
        } else if (request.kind === 'java' && request.op === 'context') {
            value = { $obj: 1, $class: 'android.content.Context' };
        } else if (request.kind === 'java' && request.op === 'static' && request.method === 'prepare') {
            preparations++;
            value = JSON.stringify({
                root: '/tools', node: '/tools/node', npm: '/tools/npm/bin/npm-cli.js', cache: '/cache/npm'
            });
        } else if (request.kind === 'java' && request.op === 'static' && request.method === 'npmRegistry') {
            registryReads++;
            value = registry;
        } else {
            throw new Error('Unexpected request ' + JSON.stringify(request));
        }
        return JSON.stringify({ ok: true, value });
    }
};

vm.runInNewContext(fs.readFileSync(preludePath, 'utf8'), sandbox, { filename: preludePath });
const shell = sandbox.__ajsBuiltinModules.shell;

(async () => {
    await shell.exec('npm config get registry');
    assert.equal(childEnvironments[0].npm_config_registry, registry);
    assert.equal(childEnvironments[0].npm_config_cache, '/cache/npm');
    assert.equal(childEnvironments[0].npm_config_prefer_offline, undefined);
    assert.equal(inherited.npm_config_registry, undefined);
    assert.equal(inherited.npm_config_prefer_offline, undefined);

    registry = 'https://second.example/';
    await shell.exec('npm install');
    assert.equal(childEnvironments[1].npm_config_registry, registry);
    assert.equal(preparations, 1);

    inherited.npm_config_registry = 'https://inherited.example/';
    await shell.exec('npm install', {
        env: { NPM_CONFIG_REGISTRY: 'https://explicit.example/', NPM_CONFIG_PREFER_ONLINE: 'true' }
    });
    assert.equal(childEnvironments[2].NPM_CONFIG_REGISTRY, 'https://explicit.example/');
    assert.equal(childEnvironments[2].npm_config_registry, undefined);
    assert.equal(childEnvironments[2].NPM_CONFIG_PREFER_ONLINE, 'true');
    assert.equal(childEnvironments[2].npm_config_prefer_offline, undefined);
    assert.equal(inherited.npm_config_registry, 'https://inherited.example/');
    assert.equal(registryReads, 2);

    delete inherited.npm_config_registry;
    registry = '';
    await shell.exec('npm config get registry', { env: { npm_config_prefer_offline: 'false' } });
    assert.equal(childEnvironments[3].npm_config_registry, undefined);
    assert.equal(childEnvironments[3].npm_config_prefer_offline, 'false');
    assert.equal(registryReads, 3);
    console.log('PASS Node shell registry follows updates and preserves environment overrides');
})().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
