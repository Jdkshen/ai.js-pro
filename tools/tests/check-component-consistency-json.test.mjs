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
//  C. 可移植（A-05）：--root/--catalog 指向无 .artifacts 的干净夹具、PATH 中没有 PowerShell，
//     纯 Node ZIP 读取仍能核对包内 component.json（deflate/store），并保留不一致的检出。
//
// 用法：node tools/tests/check-component-consistency-json.test.mjs   （exit 0 全过 / 1 有失败）
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import zlib from 'node:zlib';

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

function run(checker, args, env) {
  const result = spawnSync(process.execPath, [checker, ...args], {
    cwd: ROOT, encoding: 'utf8', maxBuffer: 32 * 1024 * 1024, ...(env ? { env } : {}),
  });
  if (result.error) throw result.error;
  return { code: result.status, stdout: result.stdout || '', stderr: result.stderr || '' };
}

// PATH 完全清空：在 Windows/Linux 上都不存在 powershell；旧实现 execFileSync('powershell') 会失败。
function envWithoutPowerShell() {
  const env = { ...process.env };
  for (const key of Object.keys(env)) if (key.toLowerCase() === 'path') delete env[key];
  env.PATH = '';
  return env;
}

function crc32(buffer) {
  let crc = 0xffffffff;
  for (let i = 0; i < buffer.length; i++) {
    crc ^= buffer[i];
    for (let j = 0; j < 8; j++) crc = (crc >>> 1) ^ (0xedb88320 & -(crc & 1));
  }
  return (crc ^ 0xffffffff) >>> 0;
}

// 本地最小 ZIP（store 或 deflate），只用于夹具：含 central directory，足以覆盖检查器的纯 Node 读取。
function buildZip(entries, deflate) {
  const chunks = [];
  const central = [];
  let offset = 0;
  for (const [name, content] of Object.entries(entries)) {
    const nameBytes = Buffer.from(name, 'utf8');
    const raw = Buffer.from(content, 'utf8');
    const method = deflate ? 8 : 0;
    const data = deflate ? zlib.deflateRawSync(raw) : raw;
    const crc = crc32(raw);
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0); local.writeUInt16LE(20, 4); local.writeUInt16LE(0x0800, 6);
    local.writeUInt16LE(method, 8); local.writeUInt16LE(0, 10); local.writeUInt16LE(0, 12);
    local.writeUInt32LE(crc, 14); local.writeUInt32LE(data.length, 18); local.writeUInt32LE(raw.length, 22);
    local.writeUInt16LE(nameBytes.length, 26); local.writeUInt16LE(0, 28);
    chunks.push(local, nameBytes, data);
    const cd = Buffer.alloc(46);
    cd.writeUInt32LE(0x02014b50, 0); cd.writeUInt16LE(20, 4); cd.writeUInt16LE(20, 6); cd.writeUInt16LE(0x0800, 8);
    cd.writeUInt16LE(method, 10); cd.writeUInt16LE(0, 12); cd.writeUInt16LE(0, 14);
    cd.writeUInt32LE(crc, 16); cd.writeUInt32LE(data.length, 20); cd.writeUInt32LE(raw.length, 24);
    cd.writeUInt16LE(nameBytes.length, 28); cd.writeUInt16LE(0, 30); cd.writeUInt16LE(0, 32);
    cd.writeUInt16LE(0, 34); cd.writeUInt16LE(0, 36); cd.writeUInt32LE(0, 38); cd.writeUInt32LE(offset, 42);
    central.push(cd, nameBytes);
    offset += local.length + nameBytes.length + data.length;
  }
  const cdBuffer = Buffer.concat(central);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(Object.keys(entries).length, 8); eocd.writeUInt16LE(Object.keys(entries).length, 10);
  eocd.writeUInt32LE(cdBuffer.length, 12); eocd.writeUInt32LE(offset, 16);
  return Buffer.concat([...chunks, cdBuffer, eocd]);
}

// 合法夹具：目录条目与 zip 内 component.json 的 id/version/versionCode/minAppVersion 完全一致。
function writeValidStaging(compDir, deflate) {
  const manifest = JSON.stringify({ schema: 1, id: 'ocr', version: '9.9.9', versionCode: 999, minAppVersion: 0 });
  const zip = buildZip({ 'component.json': manifest, 'dex/classes.dex': 'dex\n035\0fixture' }, deflate);
  const zipName = 'ocr-9.9.9.zip';
  writeFileSync(join(compDir, zipName), zip);
  const catalog = {
    generatedAt: '2026-01-01T00:00:00+00:00',
    components: [{ id: 'ocr', version: '9.9.9', versionCode: 999, minAppVersion: 0, abi: 'arm64-v8a',
      url: './' + zipName, sha256: createHash('sha256').update(zip).digest('hex'), sizeBytes: zip.length }],
  };
  const catalogPath = join(compDir, 'components.json');
  writeFileSync(catalogPath, JSON.stringify(catalog, null, 2));
  return { catalogPath, catalog };
}

function makePortableFixture(deflate = true) {
  const root = mkdtempSync(join(tmpdir(), 'stageb-cc-portable-'));
  const comp = join(root, 'staging', 'components'); // 刻意不是 .artifacts：干净 root
  mkdirSync(comp, { recursive: true });
  writeValidStaging(comp, deflate);
  return { root, comp, catalogPath: join(comp, 'components.json') };
}

function makeRootOnlyFixture() {
  const root = mkdtempSync(join(tmpdir(), 'stageb-cc-root-'));
  const comp = join(root, '.artifacts', 'updates', 'components');
  mkdirSync(comp, { recursive: true });
  writeValidStaging(comp, true);
  return { root, comp };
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

const portable = makePortableFixture(true);
try {
  check('可移植：干净 root（无 .artifacts）+ --catalog + PATH 无 PowerShell，deflate ZIP 仍 exit 0', () => {
    const result = run(CHECKER, ['--json', '--root', portable.root, '--catalog', portable.catalogPath], envWithoutPowerShell());
    assert.equal(result.code, 0, '应 exit 0；stdout=' + result.stdout.slice(0, 800) + ' stderr=' + result.stderr);
    const report = JSON.parse(result.stdout);
    assert.deepEqual(report.problems, []);
    assert.equal(report.rows.length, 1);
    assert.equal(report.rows[0].ok, true);
    assert.equal(report.rows[0].id, 'ocr');
    assert.deepEqual(report.orphans, []);
  });

  check('可移植：目录与包内 version 不一致时，纯 Node 读 ZIP 仍能点名（不是“读不到”）', () => {
    const broken = JSON.parse(readFileSync(portable.catalogPath, 'utf8'));
    broken.components[0].version = '9.9.8';
    writeFileSync(portable.catalogPath, JSON.stringify(broken, null, 2));
    const result = run(CHECKER, ['--json', '--root', portable.root, '--catalog', portable.catalogPath], envWithoutPowerShell());
    assert.equal(result.code, 1);
    const report = JSON.parse(result.stdout);
    assert.equal(report.problems.length, 1);
    assert.equal(report.problems[0].layer, 'catalog-vs-disk');
    assert.match(report.problems[0].detail, /包内 version=9\.9\.9/);
  });
} finally {
  rmSync(portable.root, { recursive: true, force: true });
}

const storedPortable = makePortableFixture(false);
try {
  check('可移植：store(未压缩) ZIP 也能纯 Node 读取并 exit 0', () => {
    const result = run(CHECKER, ['--json', '--root', storedPortable.root, '--catalog', storedPortable.catalogPath], envWithoutPowerShell());
    assert.equal(result.code, 0, 'stdout=' + result.stdout.slice(0, 800) + ' stderr=' + result.stderr);
    assert.deepEqual(JSON.parse(result.stdout).problems, []);
  });
} finally {
  rmSync(storedPortable.root, { recursive: true, force: true });
}

const rootOnly = makeRootOnlyFixture();
try {
  check('--root 单独使用：读 <root>/.artifacts/updates/components 的默认布局，不落回真实仓库', () => {
    const result = run(CHECKER, ['--json', '--root', rootOnly.root]);
    assert.equal(result.code, 0, 'stdout=' + result.stdout.slice(0, 800) + ' stderr=' + result.stderr);
    const report = JSON.parse(result.stdout);
    assert.deepEqual(report.problems, []);
    assert.equal(report.catalog.count, 1);
    assert.equal(report.rows[0].ok, true);
  });
  check('重复登记相同组件的同一版，即使校验值正确也必须拒绝', () => {
    const path = join(rootOnly.comp, 'components.json');
    const catalog = JSON.parse(readFileSync(path, 'utf8'));
    catalog.components.push(catalog.components[0]);
    writeFileSync(path, JSON.stringify(catalog));
    const result = run(CHECKER, ['--json', '--root', rootOnly.root]);
    assert.notEqual(result.code, 0);
    assert.ok(JSON.parse(result.stdout).problems.some(issue => issue.detail.includes('重复登记')));
  });
} finally {
  rmSync(rootOnly.root, { recursive: true, force: true });
}

console.log('\n' + pass + ' passed, ' + failures.length + ' failed');
if (failures.length) process.exitCode = 1;
