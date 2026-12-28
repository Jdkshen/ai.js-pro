#!/usr/bin/env node
// tools/tests/flutter-bridge-contract.test.mjs
// P1-07 honesty + mutation coverage: the contract checker only checks names/channels/events.
import assert from 'node:assert/strict';
import { cpSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const HERE = dirname(fileURLToPath(import.meta.url));
const ROOT = resolve(HERE, '..', '..');
const DOC_REL = 'docs/guides/Flutter本地桥API.md';
const BT = String.fromCharCode(96);

function makeTree() {
  const dir = mkdtempSync(join(tmpdir(), 'aijs-bridge-contract-'));
  cpSync(join(ROOT, 'tools', 'flutter-bridge-contract.mjs'), join(dir, 'tools', 'flutter-bridge-contract.mjs'));
  cpSync(join(ROOT, DOC_REL), join(dir, DOC_REL));
  cpSync(join(ROOT, 'apps', 'app', 'src', 'flutterpoc', 'java', 'com', 'jdkshen', 'aijspro', 'flutterpoc'),
    join(dir, 'apps', 'app', 'src', 'flutterpoc', 'java', 'com', 'jdkshen', 'aijspro', 'flutterpoc'), { recursive: true });
  cpSync(join(ROOT, 'flutter-ui', 'lib'), join(dir, 'flutter-ui', 'lib'), { recursive: true });
  return dir;
}
function check(tree) {
  const r = spawnSync(process.execPath, [join(tree, 'tools', 'flutter-bridge-contract.mjs'), '--strict'], { encoding: 'utf8' });
  return { status: r.status, out: (r.stdout || '') + (r.stderr || '') };
}
let pass = 0;
function test(name, fn) { try { fn(); pass++; console.log('PASS ' + name); } catch (e) { console.error('FAIL ' + name + ': ' + e.message); process.exitCode = 1; } }
let tree;
try {
  tree = makeTree();
  const baseline = check(tree);
  test('baseline copy passes --strict', () => assert.equal(baseline.status, 0, baseline.out.slice(-500)));

  const docPath = join(tree, DOC_REL);
  const original = readFileSync(docPath, 'utf8');
  writeFileSync(docPath, original.replace('| ' + BT + 'bootstrap' + BT + ' |', '| ' + BT + 'bootstrapMutationProbe' + BT + ' |'));
  const methodMut = check(tree);
  test('method-name mutation fails the checker', () => assert.notEqual(methodMut.status, 0, 'expected non-zero exit'));
  test('method-name mutation reports a missing method', () => assert.match(methodMut.out, /bootstrapMutationProbe|bootstrap/));

  writeFileSync(docPath, original.replace('| 任务与运行 | ' + BT + 'tasks' + BT,
      '| 任务与运行 | ' + BT + 'tasksV2Wrong' + BT));
  const capabilityMut = check(tree);
  test('v2 capability table detects drift', () => {
    assert.notEqual(capabilityMut.status, 0);
    assert.match(capabilityMut.out, /v2 文档缺方法: tasks/);
    assert.match(capabilityMut.out, /v2 未声明的方法: tasksV2Wrong/);
  });

  // restore doc, then change only an args cell: current checker does NOT validate args.
  writeFileSync(docPath, original.replace('| ' + BT + 'bootstrap' + BT + ' | — |', '| ' + BT + 'bootstrap' + BT + ' | fakeArgNotInJava |'));
  const argsMut = check(tree);
  test('args-only mutation is currently NOT detected (documented limitation)', () => assert.equal(argsMut.status, 0, argsMut.out.slice(-500)));
  test('documentation states args/return are not script-validated', () => {
    const doc = readFileSync(docPath, 'utf8');
    assert.match(doc, /不校验 args/);
    assert.match(doc, /只校验方法名|只比对方法名/);
    assert.doesNotMatch(doc, /args \/ 返回列由脚本从源码抽取/);
  });
} finally {
  if (tree) rmSync(tree, { recursive: true, force: true });
}
console.log(pass + ' checks passed');
