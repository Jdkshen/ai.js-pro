"nodejs";
// Run twice with MCP run_test. Its private cwd is cleaned after the JNI
// session closes the file. A reused PID also exercises category isolation.
(() => {
  const assert = require('node:assert/strict');
  const fs = require('node:fs');
  const path = require('node:path');
  const trace = require('node:trace_events');
  assert.equal(trace, require('trace_events'));
  assert.equal(trace, process.getBuiltinModule('node:trace_events'));
  assert.equal(trace.getEnabledCategories(), undefined);
  assert.throws(() => trace.createTracing({categories: []}),
    {code: 'ERR_TRACE_EVENTS_CATEGORY_REQUIRED'});
  const filename = 'node_trace.1.log';
  assert.match(path.basename(process.cwd()), /^mcp-test-/, 'Use run_test to isolate trace output');
  assert.equal(fs.lstatSync(filename, {throwIfNoEntry: false}), undefined);
  const category = 'node.fs.sync';
  const session = trace.createTracing({categories: [category]});
  assert.equal(session.enabled, false);
  assert.equal(session.categories, category);
  session.enable();
  try {
    assert.equal(session.enabled, true);
    assert.equal(trace.getEnabledCategories(), category);
    fs.statSync('.');
  } finally {
    session.disable();
  }
  assert.equal(session.enabled, false);
  assert.equal(trace.getEnabledCategories(), undefined);
  // disable() flushes the records. Only shutdown writes the closing JSON
  // delimiters, so inspect the complete event objects already on disk.
  const data = fs.readFileSync(filename, 'utf8');
  const events = JSON.parse(data.endsWith(']}') ? data : data + ']}').traceEvents;
  const calls = events.filter(e => e.pid === process.pid && e.name === 'fs.sync.stat'
    && e.cat.split(',').includes(category));
  assert.deepEqual(calls.map(e => e.ph), ['B', 'E']);
  assert(calls[0].ts > 0 && calls[1].ts >= calls[0].ts);
  // Leave a different category active to test implicit cleanup on pool reuse.
  trace.createTracing({categories: ['node.perf.usertiming']}).enable();
  console.log('NODE_TRACE_RESULT ' + JSON.stringify({pid: process.pid, file: filename,
    bytes: Buffer.byteLength(data), category, event: calls[0].name,
    phases: calls.map(e => e.ph), enabledAtExit: trace.getEnabledCategories()}));
})();
