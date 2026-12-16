#!/usr/bin/env node
// tools/tests/check-component-consistency-json.test.mjs
// T08 R1：check-component-consistency.mjs 的 --json 必须带 problems，且不改变文本输出/退出码/写文件行为。
//
// 覆盖：
//  A. 临时夹具（复制脚本到小仓库，不动真实 .artifacts）：
//     --json 有 problems（1 catalog-vs-disk + 13 tool-manifest + 1 tool-index = 15 条），exit 1；
//     文本模式仍是 15 条问题 + 同一退出码；--json 前后文件 size/mtime/sha256 不变；
//     无问题时 problems=[] 且 exit 0。
//  B. 真实仓库只读复核：--json 的 problems 条数与文本模式一致、退出码一致，读前后不写文件。
//     （条数不写死：.artifacts 若补了制品，23 条会自然下降，测试仍应通过。）
//
// 用法：node tools/tests/check-component-consistency-json.test.mjs   （exit 0 全过 / 1 有失败）
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const ROOT = resolve(HERE, '..', '..');
const CHECKER = join(ROOT, 'tools', 'check-component-consistency.mjs');
const REAL_COMPONENTS = join(ROOT, '.artifacts', 'updates', 'components');

let pass = 0;
const failures = [];
function check(name, fn) {
  try { fn(); pass++; console.log('PASS ' + name); }
  catch (error) { failures.push(name + ': ' + error.message); console.error('FAIL ' + name + ': ' + error.message); }
}

function run(checker, args) {
  const result = spawnSync(process.execPath, [checker, ...args], {
    cwd: ROOT, encoding: 'utf8', maxBuffer: 32 * 1024 * 1024,
  });
  if (result.error) throw result.error;
  return { code: result.status, stdout: result.stdout || '', stderr: result.stderr || '' };
}

// 目录快照：文件名 → 字节数、mtime、sha256。--json 只读运行后必须原样。
function snapshotDir(dir) {
  if (!existsSync(dir)) return null;
  const out = {};
  for (const name of readdirSync(dir).sort()) {
    const full = join(dir, name);
    const st = statSync(full);
    const entry = { size: st.size, mtimeMs: st.mtimeMs };
    if (st.isFile()) entry.sha256 = createHash('sha256').update(readFileSync(full)).digest('hex');
    out[name] = entry;
  }
  return out;
}

function problemLines(text) {
  return (text.match(/^  ✗ \[/gm) || []).length;
}

function makeFixture(componentsFile, withStaleToolIndex) {
  const root = mkdtempSync(join(tmpdir(), 't08-consistency-'));
  mkdirSync(join(root, 'tools'), { recursive: true });
  const checker = join(root, 'tools', 'check-component-consistency.mjs');
  copyFileSync(CHECKER, checker);
  const comp = join(root, '.artifacts', 'updates', 'components');
  mkdirSync(comp, { recursive: true });
  writeFileSync(join(comp, 'components.json'), JSON.stringify(componentsFile, null, 2));
  if (withStaleToolIndex) {
    writeFileSync(join(comp, 'toolkit-components.json'),
      JSON.stringify({ schemaVersion: 1, components: [{ id: 'stale-demo' }] }));
  }
  return { root, checker, comp };
}

const brokenCatalog = {
  generatedAt: '2026-01-01T00:00:00+00:00',
  components: [{ id: 'missing-demo', version: '1.0.0', versionCode: 1,
    url: './missing-demo-1.0.0.zip', sha256: 'a'.repeat(64), sizeBytes: 12345 }],
};

const fixture = makeFixture(brokenCatalog, true);
try {
  check('夹具 --json：problems 存在且 15 条 = 1 catalog-vs-disk + 13 tool-manifest + 1 tool-index', () => {
    const result = run(fixture.checker, ['--json']);
    assert.equal(result.code, 1, '有 15 项不一致时应 exit 1；stderr=' + result.stderr);
    const report = JSON.parse(result.stdout);
    assert.ok(Array.isArray(report.problems), 'report.problems 必须是数组');
    assert.equal(report.problems.length, 15);
    const byLayer = {};
    for (const problem of report.problems) {
      assert.equal(typeof problem.layer, 'string');
      assert.equal(typeof problem.detail, 'string');
      assert.ok(problem.detail.length > 0);
      byLayer[problem.layer] = (byLayer[problem.layer] || 0) + 1;
    }
    assert.deepEqual(byLayer, { 'catalog-vs-disk': 1, 'tool-manifest': 13, 'tool-index': 1 });
    const row = report.problems.find(p => p.layer === 'catalog-vs-disk');
    assert.equal(row.id, 'missing-demo');
    assert.equal(row.version, '1.0.0');
    assert.match(row.detail, /目录里的文件不存在/);
    assert.equal(report.catalog.count, 1);
    assert.equal(report.rows.length, 1);
    assert.ok(Array.isArray(report.orphans) && report.orphans.length === 0);
    assert.ok(Array.isArray(report.tools) && report.tools.length === 0);
    assert.equal(report.device, null);
  });

  check('夹具 --json 不写文件：快照 size/mtime/sha256 前后一致', () => {
    const before = snapshotDir(fixture.comp);
    const result = run(fixture.checker, ['--json']);
    assert.equal(result.code, 1);
    assert.deepEqual(snapshotDir(fixture.comp), before);
  });

  check('夹具 文本模式未变：仍 15 条 + exit 1，与 --json problems 对得上', () => {
    const json = JSON.parse(run(fixture.checker, ['--json']).stdout);
    const text = run(fixture.checker, []);
    assert.equal(text.code, 1);
    assert.match(text.stdout, /结论：发现 15 项不一致/);
    assert.equal(problemLines(text.stdout), 15);
    assert.equal(problemLines(text.stdout), json.problems.length);
    for (const problem of json.problems) {
      assert.ok(text.stdout.includes('[' + problem.layer + ']'), '文本应含层 ' + problem.layer);
    }
  });
} finally {
  rmSync(fixture.root, { recursive: true, force: true });
}

const emptyFixture = makeFixture({ generatedAt: '2026-01-01T00:00:00+00:00', components: [] }, false);
try {
  check('夹具 无问题时 --json：problems=[] 且 exit 0', () => {
    const result = run(emptyFixture.checker, ['--json']);
    assert.equal(result.code, 0, '无问题应 exit 0；stderr=' + result.stderr);
    const report = JSON.parse(result.stdout);
    assert.ok(Array.isArray(report.problems));
    assert.deepEqual(report.problems, []);
    assert.deepEqual(report.orphans, []);
  });
} finally {
  rmSync(emptyFixture.root, { recursive: true, force: true });
}

check('真实仓库 --json：problems 数组存在，条数/退出码与文本一致，且 --json 前后文件不变', () => {
  const before = snapshotDir(REAL_COMPONENTS);
  const jsonRun = run(CHECKER, ['--json']);
  const after = snapshotDir(REAL_COMPONENTS);
  assert.deepEqual(after, before, '--json 不得改动 .artifacts/updates/components');
  let report;
  try { report = JSON.parse(jsonRun.stdout); }
  catch (error) { assert.fail('--json stdout 不是合法 JSON：' + error.message); }
  assert.ok(Array.isArray(report.problems), '--json 顶层必须有 problems 数组');
  const textRun = run(CHECKER, []);
  assert.equal(problemLines(textRun.stdout), report.problems.length,
    '文本与 JSON 的问题条数必须一致');
  assert.equal(jsonRun.code, textRun.code, '两种模式的退出码必须一致');
  assert.equal(jsonRun.code, report.problems.length ? 1 : 0);
  console.log('INFO 当前基线 problems=' + report.problems.length + ' exit=' + jsonRun.code);
});

console.log('\n' + pass + ' passed, ' + failures.length + ' failed');
if (failures.length) process.exitCode = 1;
