'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const assets = path.join(__dirname, '../modules/engine/src/main/assets');
const js = fs.readFileSync(path.join(assets, 'node24/prelude.js'), 'utf8');
const body = js.slice(js.indexOf('  var threadsModule = (function ()'), js.indexOf('// <<< task-154 threads end'));
const threads = Function('require', 'hostError', body + '\nreturn threadsModule;')(require, Error);
function finish(t) {
  t.join(12000);
  assert.equal(t.isAlive(), false);
  assert.equal(t.error, null, t.error);
  return t.result;
}
try {
  const count = threads.atomic();
  const workers = Array.from({length:4}, () => threads.start(function(shared, options) {
    for (let i=0; i<options.n; i++) shared.incrementAndGet();
    return options.n;
  }, count, {n:500}));
  for (const worker of workers) assert.equal(finish(worker), 500);
  assert.equal(count.get(), 2000);
  assert.ok(count.compareAndSet(2000, -4));
  assert.equal(count.getAndIncrement(), -4);
  assert.equal(count.decrementAndGet(), -4);
  assert.equal(count.getAndSet(6), -4);
  assert.equal(count.addAndGet(3), 9);
  assert.equal(count.getAndAdd(-2), 9);
  assert.equal(count.getAndDecrement(), 7);
  assert.equal(count.get(), 6);
  assert.throws(() => count.set(1.25), RangeError);
  count.set(Number.MAX_SAFE_INTEGER);
  assert.throws(() => count.incrementAndGet(), RangeError);
  assert.equal(count.get(), Number.MAX_SAFE_INTEGER);
  const named = threads.exec('price', '__args.a + __args.b', {a:2,b:5});
  assert.equal(named.name, 'price');
  assert.equal(finish(named), 7);
  assert.equal(finish(threads.start(v => v.x, {x:17})), 17);
  const bad = threads.exec('failure', 'throw new Error("expected failure")');
  bad.join(5000);
  assert.match(bad.error, /expected failure/);
} finally {
  threads.shutDownAll();
}
const scope = {};
const io = require(path.join(assets,'modules/__io__.js'))({files:{open:(...a)=>a}}, scope);
assert.equal(io.open, scope.open);
assert.equal(io.files, scope.files);
assert.deepEqual(io.open('text','r'), ['text','r']);
console.log('PASS Node worker sharing, named jobs, serialization, exceptions and Rhino io');
