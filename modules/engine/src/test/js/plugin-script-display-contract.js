'use strict';
// Use real script entry wrappers in isolated VMs. Android routing is exercised
// separately with tools/probes/vd-plugin-display.js on a physical device.
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const assert = require('node:assert/strict');

function moduleFor(engine, display, calls) {
  const sdk = {value: 23, add(x) { return this.value + x; }};
  const handle = {mainScriptPath: '/plugin/index.js', getMainScriptPath() { return this.mainScriptPath; },
    getPluginMethodNames: () => ['add'], unwrap: () => sdk};
  const scope = {
    require(file) {
      assert.equal(file, handle.mainScriptPath);
      return plugin => ({origin: plugin.unwrap(), info: plugin.getScriptDisplayInfo,
        plus: x => plugin.add(x)});
    }
  };
  const serialized = () => JSON.stringify(display);
  function launch(pkg) {
    if (pkg === 'no.launcher') throw new Error('no launcher');
    calls.push([pkg, display && display.displayId]);
    return true;
  }
  function run(asset) {
    const file = path.resolve(__dirname, '../../main/assets', asset);
    vm.runInNewContext(fs.readFileSync(file, 'utf8'), scope, {filename: file});
  }
  if (engine === 'rhino') {
    scope.module = {};
    run('modules/__plugins__.js');
    return scope.module.exports({plugins: {load: () => handle, displayInfoJson: serialized, launch}}, {});
  }
  if (engine === 'quickjs') {
    scope.engines = {myEngine: () => ({id: 5})};
    scope.Java = {type: () => ({forEngine(id) {
      assert.equal(id, 5);
      return {loadPlugin: () => handle, pluginDisplayInfoJson: serialized, launchPlugin: launch};
    }})};
    run('modules/qjs-plugins.js');
    return scope.$plugins;
  }
  let api;
  scope.__ajsRegisterModule = (name, factory) => {
    api = factory({wrapJavaValue: () => sdk});
  };
  scope.__autojsHostRaw = raw => {
    const request = JSON.parse(raw);
    assert.equal(request.kind, 'plugins');
    assert.equal(request.displayId, undefined);
    let value;
    switch (request.action) {
      case 'load': value = {mainScriptPath: handle.mainScriptPath, javaObject: 'fixture'}; break;
      case 'displayInfo': value = display; break;
      case 'launch': value = launch(request.packageName); break;
      default: throw new Error('unexpected ' + request.action);
    }
    return JSON.stringify({ok: true, value});
  };
  run('node24/modules/plugins.js');
  return api;
}

(async () => {
  for (const engine of ['rhino', 'quickjs', 'node']) {
    const calls = [];
    const target = {displayId: 18, width: 720, height: 1591, dpi: 320};
    const ordinary = moduleFor(engine, null, calls);
    const virtual = moduleFor(engine, target, calls);
    const [local, scoped] = await Promise.all([ordinary.load('fixture'), virtual.load('fixture')]);
    assert.equal(local.info(), null);
    assert.equal(ordinary.getDisplayInfo(), null);
    assert.notEqual(local.origin, scoped.origin);
    assert.equal(scoped.plus(7), 30);
    assert.equal(JSON.stringify(scoped.info()), JSON.stringify(target));
    assert.equal(JSON.stringify(virtual.getDisplayInfo()), JSON.stringify(target));
    scoped.info().displayId = 0;
    assert.equal(scoped.info().displayId, 18);
    assert.equal(local.info(), null);
    assert.throws(() => virtual.open('no.launcher'), /no launcher/);
    assert.throws(() => virtual.launch('  '), /packageName/);
    assert.equal(virtual.launch('fixture'), true);
    assert.equal(ordinary.open('fixture'), true);
    assert.deepEqual(calls, [['fixture', 18], ['fixture', null]]);
    console.log('PASS', engine, 'plugin launch, scoped entry, ordinary job isolation');
  }
})().catch(error => { console.error(error); process.exitCode = 1; });
