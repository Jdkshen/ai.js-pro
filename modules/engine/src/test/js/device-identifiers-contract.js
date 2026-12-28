'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');

for (const engine of ['rhino', 'quickjs', 'nodejs']) {
    test(engine + ' device identifiers follow Android availability in v1 and v2', () => {
        const state = {};
        class Device {
            getIMEI() { return state.imei; }
            getMacAddress() { return state.mac; }
        }
        const type = name => {
            assert.equal(name, 'com.stardust.autojs.runtime.api.Device');
            return Device;
        };
        const g = {
            files: {}, device: new Device(), context: {},
            Packages: {com: {stardust: {autojs: {runtime: {api: {Device}}}}}}
        };
        if (engine === 'quickjs') {
            g.Java = {type};
            g.__aiModernModules = {};
            // Native string calls turn Java null into an empty JS string.
            g.device = Object.freeze({getIMEI: () => state.imei || ''});
        }
        if (engine === 'nodejs') {
            const modules = {device: {device: {}}, files: g.files, storages: {}, 'node:events': require('node:events')};
            Object.assign(g, {
                process: {versions: {node: '24'}, on() {}}, require: name => modules[name],
                $autojs: {androidContext: g.context, java: {findClass: type}},
                __ajsBuiltinModules: modules, __ajsRegisterModule() {}
            });
        }
        vm.createContext(g);
        for (const name of ['common-api', 'common-device']) {
            const filename = path.join(__dirname, '../../main/assets/modules', name + '.js');
            vm.runInContext(fs.readFileSync(filename, 'utf8'), g, {filename});
        }
        const modern = (g.__ajsBuiltinModules || g.__aiModernModules).device.device;
        for (const [imei, mac] of [[null, null], ['012345678901234', '02:ab:cd:12:34:56'], [null, null]]) {
            Object.assign(state, {imei, mac});
            assert.equal(g.device.getIMEI(), imei);
            assert.equal(g.$device.getMacAddress(), mac);
            assert.equal(modern.imei, imei);
            assert.equal(modern.macAddress, mac);
        }
    });
}
