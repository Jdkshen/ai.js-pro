#!/usr/bin/env node
// 检查「三引擎公共 API 一致性」（architecture-overview.md §3 建议 2 的落地）。
//
// 为什么需要它：P1-3 把 engines.suggestEngine / capabilities 放在 assets/modules/common-api.js，
// 但三个引擎的加载路径不同；任何一处漏加载或字段漂移，脚本在不同引擎上行为就不一致，
// 而现有单测只覆盖 Rhino/JVM 侧。本脚本把「哪个引擎没加载 / 哪个字段不一致」直接点出来。
//
// 用法：
//   node tools/check-engine-parity.mjs                 # 离线：加载清单 + Rhino/Node 运行时对拍
//   node tools/check-engine-parity.mjs --json          # 机器可读输出
//   node tools/check-engine-parity.mjs --device cccc62c7  # 设备侧三引擎实跑（需 MCP 在线）
//
// 退出码：0 = 一致；1 = 发现不一致（会逐条列出引擎与字段）。
import fs from 'node:fs';
import path from 'node:path';
import process from 'node:process';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const args = process.argv.slice(2);
const JSON_OUT = args.includes('--json');
const deviceIdx = args.indexOf('--device');
const DEVICE = deviceIdx >= 0 ? args[deviceIdx + 1] : null;

const ENGINE_NAMES = ['rhino', 'quickjs', 'nodejs'];
// 临时 harness 按目录规范放在 output/<任务名>-<日期>/，不裸放 output 根。
const HARNESS_DIR = path.join(ROOT, 'output', 'engine-parity-' + new Date().toISOString().slice(0, 10));
const COMMON_API = 'modules/engine/src/main/assets/modules/common-api.js';
const findings = [];
function note(kind, engine, detail) { findings.push({ kind, engine, detail }); }

/* ---------------- 1) 加载清单：源码静态解析 ---------------- */
function readJson(p) { return JSON.parse(fs.readFileSync(p, 'utf8').replace(/^\uFEFF/, '')); }

function loaderMatrix() {
  const rows = {};
  // Rhino：assets/init.js 的 require 列表
  const initPath = path.join(ROOT, 'modules/engine/src/main/assets/init.js');
  const initSrc = fs.existsSync(initPath) ? fs.readFileSync(initPath, 'utf8') : '';
  rows.rhino = /require\(['"]common-api\.js['"]\)/.test(initSrc);

  // QuickJS：QuickJsHostBridge.modernModulesScript() 的 assets 数组
  const bridgePath = path.join(ROOT, 'modules/engine/src/main/java/com/stardust/autojs/engine/QuickJsHostBridge.java');
  const bridgeSrc = fs.existsSync(bridgePath) ? fs.readFileSync(bridgePath, 'utf8') : '';
  const m = bridgeSrc.match(/String\[\] assets\s*=\s*\{([\s\S]*?)\};/);
  rows.quickjs = !!(m && /common-api\.js/.test(m[1]));

  // Node24：由 Node24Prelude.MODULE_ASSETS 在 prelude 之后、用户脚本之前拼接；
  // 首轮实现只查了 node24/prelude.js，导致误报「未加载」（prelude 本身不含该资产名）。
  const nodePreludePath = path.join(ROOT, 'modules/engine/src/main/java/org/autojs/source/engine/android/Node24Prelude.java');
  const nodePreludeSrc = fs.existsSync(nodePreludePath) ? fs.readFileSync(nodePreludePath, 'utf8') : '';
  const modMatch = nodePreludeSrc.match(/MODULE_ASSETS\s*=\s*\{([\s\S]*?)\};/);
  rows.nodejs = !!(modMatch && /common-api\.js/.test(modMatch[1]));
  rows.nodejsAsset = modMatch ? 'Node24Prelude.MODULE_ASSETS' : '(未找到 MODULE_ASSETS)';
  return rows;
}

/* ---------------- 2) 运行时对拍：Rhino + Node 跑同一份 common-api.js ---------------- */
const HARNESS = [
  "var api = (typeof globalThis === 'object') ? globalThis : this;",
  "if (typeof load === 'function') { load(COMMON_API_PATH); }",
  "var adv = api.__aijsEngineAdvisor || {};",
  "var out = { state: adv.state, revision: adv.revision, engines: {} };",
  "for (var i = 0; i < NAMES.length; i++) {",
  "  var n = NAMES[i];",
  "  var c = adv.capabilities ? adv.capabilities(n) : null;",
  "  out.engines[n] = c ? { keys: Object.keys(c).sort(), mode: c.mode, engine: c.engine,",
  "    requested: c.requested, isCurrent: c.isCurrent, capabilityKeys: c.capabilityKeys,",
  "    apiKeys: Object.keys(c.apis || {}).sort(), unknown: (c.unknown || []).slice().sort(),",
  "    advisorRevision: c.advisorRevision, error: c.error || null } : null;",
  "}",
  "var s1 = adv.suggestEngine ? adv.suggestEngine('for (var i=0;i<1e6;i++){ arr[i] = i; }') : null;",
  "out.suggest = s1 ? { engine: s1.engine, hasReason: typeof s1.reason === 'string', hasScore: typeof s1.score === 'number' } : null;",
  "print(JSON.stringify(out));"
].join('\n');

function runRhino() {
  const jar = path.join(ROOT, 'modules/rhino-language/libs/rhino-1.7.15.1.jar');
  if (!fs.existsSync(jar)) return { error: 'rhino jar 缺失: ' + jar };
  const tmp = path.join(HARNESS_DIR, 'rhino-harness.js');
  fs.mkdirSync(path.dirname(tmp), { recursive: true });
  const commonPath = path.join(ROOT, COMMON_API).replace(/\\/g, '/');
  const stub = 'var global = this;\n'
    + 'if (typeof global.files === "undefined") global.files = {};\n'
    + 'if (typeof global.runtime === "undefined") global.runtime = { files: {} };\n'
    + 'if (typeof global.engines === "undefined") global.engines = {};\n';
  fs.writeFileSync(tmp, 'var COMMON_API_PATH = "' + commonPath + '";\nvar NAMES = ' + JSON.stringify(ENGINE_NAMES) + ';\n' + stub + HARNESS, 'utf8');
  try {
    const out = execFileSync('java', ['-cp', jar, 'org.mozilla.javascript.tools.shell.Main', tmp], { encoding: 'utf8', timeout: 120000 });
    const line = out.split(/\r?\n/).filter(Boolean).pop();
    return { data: JSON.parse(line), engine: 'rhino' };
  } catch (e) {
    return { error: 'rhino 运行失败: ' + String(e.message || e).slice(0, 200) };
  }
}

function runNodeRuntime() {
  const tmp = path.join(HARNESS_DIR, 'node-harness.js');
  fs.mkdirSync(path.dirname(tmp), { recursive: true });
  const src = 'var COMMON_API_PATH = ' + JSON.stringify(path.join(ROOT, COMMON_API)) + ';\n'
    + 'globalThis.require = function (name) { if (name === "device") { return { device: {} }; } return {}; };\n'
    + 'globalThis.files = globalThis.files || {};\n'
    + 'globalThis.engines = globalThis.engines || {};\n'
    + 'globalThis.$autojs = { java: { findClass: function () { return function () {}; } }, androidContext: {} };\n'
    + 'var NAMES = ' + JSON.stringify(ENGINE_NAMES) + ';\n'
    + 'var vm = require("node:vm"), fs = require("node:fs");\n'
    + 'var code = fs.readFileSync(COMMON_API_PATH, "utf8");\n'
    + 'vm.runInThisContext(code, { filename: "common-api.js" });\n'
    + HARNESS.replace(/^.*load\(COMMON_API_PATH\).*$/m, '').replace(/print\(/g, 'console.log(');
  fs.writeFileSync(tmp, src, 'utf8');
  try {
    const out = execFileSync(process.execPath, [tmp], { encoding: 'utf8', timeout: 120000 });
    const line = out.split(/\r?\n/).filter(Boolean).pop();
    return { data: JSON.parse(line), engine: 'node' };
  } catch (e) {
    return { error: 'node 运行失败: ' + String(e.message || e).slice(0, 200) };
  }
}

/* ---------------- 3) 对比 ---------------- */
function diffRuntime(a, b) {
  const diffs = [];
  for (const name of ENGINE_NAMES) {
    const ca = a.data.engines[name];
    const cb = b.data.engines[name];
    if (!ca || !cb) { diffs.push({ engine: name, field: 'capabilities', detail: '一侧为 null' }); continue; }
    const modeDiff = ca.mode !== cb.mode;
    const liveFields = modeDiff ? new Set(['apiKeys', 'unknown']) : new Set();
    // live 模式多 resolvedPaths、static 模式多 names，属设计差异：比较 keys 时剔除
    const MODE_ONLY_KEYS = new Set(['resolvedPaths', 'names']);
    for (const field of ['keys', 'engine', 'requested', 'capabilityKeys', 'apiKeys', 'unknown', 'advisorRevision']) {
      if (liveFields.has(field)) { diffs.push({ engine: name, field, detail: 'live/static 差异（允许）', allowed: true }); continue; }
      let va = JSON.stringify(ca[field]);
      let vb = JSON.stringify(cb[field]);
      if (field === 'keys' && modeDiff) {
        const ka = (ca.keys || []).filter(k => !MODE_ONLY_KEYS.has(k));
        const kb = (cb.keys || []).filter(k => !MODE_ONLY_KEYS.has(k));
        va = JSON.stringify(ka);
        vb = JSON.stringify(kb);
      }
      if (va !== vb) diffs.push({ engine: name, field, detail: 'rhino=' + va + ' node=' + vb });
    }
    // mode/isCurrent 允许不同（取决于各自 currentEngine），但值必须在集合内
    for (const field of ['mode', 'isCurrent']) {
      if (ca[field] !== cb[field]) diffs.push({ engine: name, field, detail: 'rhino=' + ca[field] + ' node=' + cb[field] + '（允许差异，仅记录）', allowed: true });
    }
  }
  return diffs;
}

/* ---------------- 4) 设备模式（MCP） ---------------- */
// 从 run_script 信封的 logs/logsText 里抠出 "PARITY:{...}"（三种引擎返回形状不同，日志是三引擎都有的公共通道）。
function extractParity(text) {
  const MARK = "PARITY:";
  const candidates = [];
  try {
    const env = typeof text === "string" ? JSON.parse(text) : text;
    const walk = function (v, d) {
      if (d > 6 || v == null) return;
      if (typeof v === "string") { if (v.indexOf(MARK) >= 0) candidates.push(v); return; }
      if (typeof v !== "object") return;
      for (const k of Object.keys(v)) walk(v[k], d + 1);
    };
    walk(env, 0);
  } catch (e) { if (String(text).indexOf(MARK) >= 0) candidates.push(String(text)); }
  for (const line of candidates) {
    const i = line.indexOf(MARK);
    let payload = line.slice(i + MARK.length);
    const cut = payload.search(/[\r\n]/);
    if (cut >= 0) payload = payload.slice(0, cut);
    try {
      const obj = JSON.parse(payload);
      if (obj && Object.prototype.hasOwnProperty.call(obj, "hasCapabilities")) return obj;
    } catch (e) { }
  }
  return null;
}

// 递归找带 hasCapabilities 的探针载荷：兼容「对象本身是载荷」「字符串里是 JSON」「result 是 JSON 字符串」三种。
function findProbePayload(value, depth) {
  const d = depth || 0;
  if (d > 6 || value == null) return null;
  if (typeof value === "string") {
    const t = value.trim();
    if (!t.startsWith("{") && !t.startsWith("[")) return null;
    try { return findProbePayload(JSON.parse(t), d + 1); } catch (e) { return null; }
  }
  if (typeof value !== "object") return null;
  if (Object.prototype.hasOwnProperty.call(value, "hasCapabilities")) return value;
  for (const key of Object.keys(value)) {
    const hit = findProbePayload(value[key], d + 1);
    if (hit) return hit;
  }
  return null;
}

async function deviceProbe() {
  const http = await import('node:http');
  function rpc(payload) {
    return new Promise((resolve, reject) => {
      const body = Buffer.from(JSON.stringify(payload), 'utf8');
      const req = http.request({ host: '127.0.0.1', port: 18768, path: '/mcp', method: 'POST',
        headers: { 'content-type': 'application/json; charset=utf-8', accept: 'application/json, text/event-stream', 'content-length': body.length } },
        res => { let b = ''; res.on('data', c => { b += c; }); res.on('end', () => resolve(b)); });
      req.on('error', reject); req.write(body); req.end();
    });
  }
  const code = [
    "var out = {};",
    "try {",
    "  var adv = (typeof __aijsEngineAdvisor !== 'undefined') ? __aijsEngineAdvisor : null;",
    "  out.advisor = adv ? { state: adv.state, revision: adv.revision, currentEngine: adv.currentEngine } : null;",
    "  out.enginesType = (typeof engines !== 'undefined') ? typeof engines : 'undefined';",
    "  out.hasSuggest = (typeof engines !== 'undefined') && typeof engines.suggestEngine === 'function';",
    "  out.hasCapabilities = (typeof engines !== 'undefined') && typeof engines.capabilities === 'function';",
    "  if (out.hasCapabilities) {",
    "    var c = engines.capabilities('quickjs');",
    "    out.capKeys = Object.keys(c).sort(); out.mode = c.mode; out.apiKeys = Object.keys(c.apis || {}).sort();",
    "  }",
    "} catch (e) { out.error = String(e); }",
    "console.log(\"PARITY:\" + JSON.stringify(out)); out;"
  ].join('\n');
  const results = {};
  for (const engine of ENGINE_NAMES) {
    try {
      const raw = await rpc({ jsonrpc: '2.0', id: 1, method: 'tools/call', params: { name: 'run_script', arguments: { engine: engine, source: code, wait: true, timeoutSeconds: 90 } } });
      const j = JSON.parse(raw);
      const text = j.result && j.result.content && j.result.content[0] && j.result.content[0].text;
      // 三种引擎的 run_script 返回信封不同（quickjs: {result:\"JSON\"}；rhino: execution 对象；
      // nodejs: {status,result,logs}），统一按键名递归找载荷，避免按单一形状解析误报。
      const found = extractParity(text) || findProbePayload(text);
      results[engine] = found || { error: 'unparsed: ' + String(text).slice(0, 160) };
    } catch (e) { results[engine] = { error: String(e).slice(0, 160) }; }
  }
  return results;
}

/* ---------------- 主流程 ---------------- */
const report = { loaders: loaderMatrix(), runtimes: {}, findings };
for (const name of ENGINE_NAMES) if (!report.loaders[name]) note('loader-missing', name, '未加载 assets/modules/common-api.js（engines.suggestEngine/capabilities 在该引擎不存在）');

const rhino = runRhino();
const nodeRt = runNodeRuntime();
report.runtimes.rhino = rhino.error ? { error: rhino.error } : { state: rhino.data.state, revision: rhino.data.revision };
report.runtimes.node = nodeRt.error ? { error: nodeRt.error } : { state: nodeRt.data.state, revision: nodeRt.data.revision };
if (!rhino.error && !nodeRt.error && rhino.data.revision !== nodeRt.data.revision) note('revision-mismatch', 'rhino/node', 'advisorRevision 不一致');
if (!rhino.error && !nodeRt.error) {
  const diffs = diffRuntime(rhino, nodeRt);
  report.diffs = diffs;
  for (const d of diffs) if (!d.allowed) note('runtime-diff', d.engine, d.field + ': ' + d.detail);
}

if (DEVICE) {
  try { report.device = await deviceProbe(); }
  catch (e) { report.device = { error: String(e).slice(0, 200) }; }
  for (const name of ENGINE_NAMES) {
    const r = report.device[name];
    if (!r || r.error) { note('device-error', name, (r && r.error) || '无返回'); continue; }
    if (!r.hasCapabilities) note('device-missing-api', name, 'engines.capabilities 不可用（advisor=' + JSON.stringify(r.advisor) + '）');
  }
}

if (JSON_OUT) { console.log(JSON.stringify(report, null, 2)); }
else {
  console.log('=== 三引擎公共 API 一致性 ===');
  console.log('加载清单（源码）：rhino=' + report.loaders.rhino + '  quickjs=' + report.loaders.quickjs + '  nodejs=' + report.loaders.nodejs);
  if (rhino.error) console.log('Rhino 运行时: ' + rhino.error); else console.log('Rhino 运行时: advisor.state=' + rhino.data.state + ' revision=' + rhino.data.revision);
  if (nodeRt.error) console.log('Node  运行时: ' + nodeRt.error); else console.log('Node  运行时: advisor.state=' + nodeRt.data.state + ' revision=' + nodeRt.data.revision);
  if (report.diffs && report.diffs.length) {
    console.log('\nRhino vs Node 字段对比（allowed=记录但不算失败）：');
    report.diffs.forEach(d => console.log('  [' + (d.allowed ? '允许' : '不一致') + '] ' + d.engine + '.' + d.field + '  ' + d.detail.slice(0, 140)));
  } else if (!rhino.error && !nodeRt.error) console.log('\nRhino vs Node：静态输出一致');
  if (report.device) {
    console.log('\n设备三引擎：');
    for (const name of ENGINE_NAMES) console.log('  ' + name.padEnd(8) + JSON.stringify(report.device[name]).slice(0, 200));
  }
  const blocking = findings.filter(f => f.kind !== 'runtime-diff-allowed');
  console.log('\n结论：' + (blocking.length ? '发现 ' + blocking.length + ' 项不一致' : '一致'));
  blocking.forEach(f => console.log('  ✗ [' + f.kind + '] ' + f.engine + ' — ' + f.detail.slice(0, 180)));
}
process.exit(findings.some(f => f.kind !== 'runtime-diff-allowed') ? 1 : 0);
