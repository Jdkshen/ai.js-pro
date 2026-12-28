// Adapter contract only. Android input delivery is covered by the device suite.
'use strict';
const assert = require('node:assert/strict');
const test = require('node:test');
const vm = require('node:vm');
const path = require('node:path');
const fs = require('node:fs');
const read = name => fs.readFileSync(path.resolve(__dirname, '../../main/assets', name + '.js'), 'utf8');

function nodeModule(uid = '2000', display = false) {
  const calls = [];
  let factory;
  const context = {};
  class Adapter {
    constructor(ctx, adb) {
      assert.equal(ctx, context);
      assert.equal(adb, true);
      let pointer;
      for (const name of ['touchDown', 'touchMove', 'touchUp', 'tap', 'press', 'close']) {
        this[name] = {invoke: async (receiver, args, thread) => {
          assert.equal(receiver, this);
          assert.equal(thread, 'io');
          if (name === 'touchDown') {
            if (pointer != null) throw new Error('busy');
            pointer = args[2];
          }
          if (name === 'touchUp') {
            assert.equal(pointer, args[0]);
            pointer = null;
          }
          calls.push([name, ...args]);
        }};
      }
    }
  }
  vm.runInNewContext(read('node24/modules/root_automator'), {
    __ajsDisplayShell: display,
    __ajsRegisterModule(name, init) { assert.equal(name, 'root_automator'); factory = init; },
    $autojs: {androidContext: context, java: {findClass(name) {
      assert.equal(name, 'com.stardust.autojs.core.inputevent.RootAutomator2');
      return Adapter;
    }}},
    require(name) {
      if (name === 'child_process') return {execSync(cmd) {
        calls.push(cmd);
        return 'uid=0(root)';
      }};
      assert.equal(name, 'shizuku');
      return {shell: async cmd => {
        calls.push(cmd);
        return {code: 0, result: uid + '\n'};
      }};
    }
  });
  return {api: factory(), calls};
}

test('Node factories require an authorized backend, with no silent fallback', async () => {
  assert.throws(() => nodeModule('2000', true), /VD_SHELL_UNSUPPORTED/);
  const {api, calls} = nodeModule('10042');
  for (const key of ['createRootAutomator', 'createRootAutomator2']) {
    await assert.rejects(api[key]({adb: true, root: true}), /不能同时启用/);
    await assert.rejects(api[key]({adb: true}), /未就绪/);
  }
  assert.deepEqual(calls, ['id -u', 'id -u']);
});

test('Node keeps su as default and serializes explicit adb gestures through close', async () => {
  const {api, calls} = nodeModule();
  const root = await api.createRootAutomator();
  assert.equal(root.isAdb(), false);
  await root.tap(3, 4);
  await root.exit();
  assert.deepEqual(calls.splice(0), ['su -c "id"', 'su -c "input tap 3 4"']);
  for (const key of ['createRootAutomator', 'createRootAutomator2']) {
    const ra = await api[key]({adb: true});
    assert.equal(ra.isAdb(), true);
    assert.ok(ra instanceof api.RootAutomator2);
    await assert.rejects(ra.touchDown([{}, {}]), /只支持单指/);
    await ra.touchDown({x: 1, y: 2, id: 4});
    await assert.rejects(ra.touchDown({x: 1, y: 2, id: 1}), /busy/);
    await Promise.all([ra.touchMove([{x: 2, y: 3, id: 4}]), ra.touchUp(),
      ra.tap(5, 6), ra.longClick(7, 8, 250), ra.exit(), ra.exit()]);
    await assert.rejects(ra.tap(5, 6), /exit/);
    assert.deepEqual(calls.splice(0), ['id -u', ['touchDown', 1, 2, 4], ['touchMove', 2, 3, 4],
      ['touchUp', 4], ['tap', 5, 6], ['press', 7, 8, 250], ['close']]);
  }
});

for (const engine of ['rhino', 'quickjs']) {
  test(engine + ' legacy constructors opt in to adb without changing device-path overloads', () => {
    const calls = [];
    const runtime = {getScriptDisplay: () => null};
    class Adapter {
      constructor(rt, ctx, adb) {
        assert.equal(rt, runtime);
        assert.equal(adb, true);
      }
      isAdb() { return true; }
      setScreenMetrics() {}
      touchDown(...args) { calls.push(['down', ...args]); }
      touchUp(...args) { calls.push(['up', ...args]); }
      exit() { calls.push(['exit']); }
    }
    function Legacy(...args) {
      calls.push(['legacy', ...args]);
      return new Proxy(this, {get: () => () => {}});
    }
    const context = {};
    const g = {context, runtime, module: {}, require: () => () => ({}), shell: () => ({}),
      com: {stardust: {autojs: {core: {inputevent: {RootAutomator: Legacy, RootAutomator2: Adapter}}}}},
      engines: {myEngine: () => ({id: 1})}, Java: {type(name) {
        if (name.endsWith('RootAutomator2')) return Adapter;
        return {forEngine: () => ({getRuntime: () => runtime})};
      }}, RootAutomator: Legacy};
    if (engine === 'rhino') {
      vm.runInNewContext(read('modules/__RootAutomator__'), g);
      g.RootAutomator = g.module.exports(runtime, g);
    } else {
      vm.runInNewContext(read('modules/qjs-pro-compat'), g);
      assert.equal(g.$RootAutomator, g.RootAutomator);
    }
    assert.throws(() => new g.RootAutomator({adb: true, root: true}), /不能同时启用/);
    assert.throws(() => new g.RootAutomator({adb: true}, true), /nonBlocking/);
    const ra = new g.RootAutomator({adb: true});
    assert.equal(ra.isAdb(), true);
    ra.touchDown(2, 3, 4);
    ra.touchUp(4);
    ra.exit();
    new g.RootAutomator('/dev/input/event1', true);
    assert.deepEqual(calls, [['down', 2, 3, 4], ['up', 4], ['exit'], engine === 'rhino'
      ? ['legacy', context, '/dev/input/event1', false] : ['legacy', '/dev/input/event1', true]]);
  });
}
