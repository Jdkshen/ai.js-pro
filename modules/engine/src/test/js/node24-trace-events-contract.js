// Run with node --test. Check the device probe with the production prelude and
// parse the real, closed JSON file after the child process has exited.
'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {execFileSync} = require('node:child_process');

test('trace_events emits synchronous fs records and a complete trace at shutdown', t => {
  const cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'mcp-test-'));
  const file = path.join(cwd, 'node_trace.1.log');
  const owner = fs.lstatSync(cwd);
  t.diagnostic(cwd);
  t.after(() => {
    const dir = fs.lstatSync(cwd);
    assert(dir.isDirectory() && dir.dev === owner.dev && dir.ino === owner.ino);
    const output = fs.lstatSync(file, {throwIfNoEntry: false});
    if (output) {
      assert(output.isFile());
      fs.unlinkSync(file);
    }
    fs.rmdirSync(cwd);
    assert.equal(fs.existsSync(cwd), false);
  });
  const probe = path.resolve(__dirname, '../../../../../tools/probes/node24-trace-events.js');
  const prelude = path.resolve(__dirname, '../../main/assets/node24/prelude.js');
  const stdout = execFileSync(process.execPath, ['--require', prelude, probe],
    {cwd, timeout: 15000, encoding: 'utf8'});
  const result = JSON.parse(stdout.match(/NODE_TRACE_RESULT (.+)/)[1]);
  assert.equal(result.enabledAtExit, 'node.perf.usertiming');
  const data = fs.readFileSync(file, 'utf8');
  const events = JSON.parse(data).traceEvents;
  assert(Buffer.byteLength(data) > result.bytes);
  assert(events.some(e => e.pid === result.pid && e.name === 'fs.sync.stat' && e.ph === 'E'));
});
