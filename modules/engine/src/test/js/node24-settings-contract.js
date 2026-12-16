'use strict';
const assert = require('assert');
const path = require('path');
const values = Object.create(null);
let failure;
const requests = [];
globalThis.__autojsHostRaw = raw => {
  const request = JSON.parse(raw);
  requests.push(request);
  if (failure) return JSON.stringify({ok: false, error: failure});
  assert.strictEqual(request.kind, 'ui');
  assert.strictEqual(request.op, 'settings');
  assert.strictEqual(request.domain, 'settings');
  assert(['get', 'set'].includes(request.action));
  assert.strictEqual(typeof request.name, 'string');
  if (request.action === 'set') values[request.name] = request.value;
  return JSON.stringify({ok: true, value: values[request.name] === true});
};
require(path.resolve(__dirname, '../../main/assets/node24/prelude.js'));
const settings = $autojs.settings;
assert.strictEqual(require('settings'), settings);
assert.strictEqual($settings, settings);
const names = ['stableMode', 'enableAccessibilityServiceByRoot', 'stopAllOnVolumeUp', 'noConsoleOnLaunch', 'foregroundService'];
assert.deepStrictEqual(Object.keys(settings), names);
for (const name of names) {
  assert.strictEqual(settings[name].value, false);
  settings[name].value = true;
  assert.strictEqual($settings.isEnabled(name), true);
  settings.setEnabled(name, false);
  assert.strictEqual(settings[name].value, false);
  settings[name].value = true;
  assert.strictEqual(settings[name].value, true);
  settings[name].value = false;
  assert.strictEqual(settings[name].value, false);
  assert.throws(() => {settings[name].value = 1;}, /boolean/);
}
for (const key of ['stayAwake', 'stay_awake', 'test.custom', '__proto__']) {
  assert.strictEqual($settings.isEnabled(key), false);
  assert.strictEqual(require('settings').setEnabled(key, true), undefined);
  assert.strictEqual(settings.isEnabled(key), true);
  assert.strictEqual(requests.at(-1).name, key);
  $settings.setEnabled(key, false);
  assert.strictEqual(settings.isEnabled(key), false);
}
assert.strictEqual(settings.stayAwake, undefined);
assert.deepStrictEqual(Object.keys(settings), names);
const beforeInvalid = requests.length;
for (const key of [undefined, null, false, 42, {}, [], '', ' \t\n']) {
  assert.throws(() => settings.isEnabled(key), TypeError);
  assert.throws(() => settings.setEnabled(key, true), TypeError);
}
for (const value of [undefined, null, 1, 0, 'false', 'true', {}, []]) {
  assert.throws(() => settings.setEnabled('stayAwake', value), /boolean/);
}
assert.strictEqual(requests.length, beforeInvalid);
failure = 'main process rejected setting';
assert.throws(() => settings.isEnabled('stayAwake'), /main process rejected/);
assert.throws(() => settings.setEnabled('stayAwake', true), /main process rejected/);
assert.throws(() => settings.stableMode.value, /main process rejected/);
assert.throws(() => {settings.stableMode.value = true;}, /main process rejected/);
assert.strictEqual(settings.unknownSetting, undefined);
assert(!requests.some(request => request.kind === 'storage'));
console.log('PASS settings: five built-ins, shared non-enumerable accessors, custom keys, strict types and propagated host errors');
