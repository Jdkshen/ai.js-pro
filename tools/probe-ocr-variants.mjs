#!/usr/bin/env node
// OCR 输入变体 + 后端同帧对照探针（architecture-overview.md §3 建议 ③ 的「根据实际占时选择改动」实验）。
//
// 做什么：每轮只取一帧，然后在**同一帧**上跑多个输入变体（全图/ROI/缩放）× 多个 OCR 后端（ppocr/mlkit），
// 分别计时并统计文字条数/字符数。同帧对比 ⇒ 画面变化、日志滚动都不影响结论。
//
// 用法：
//   node tools/probe-ocr-variants.mjs --device cccc62c7 --engine quickjs --iterations 4
//   node tools/probe-ocr-variants.mjs --backends ppocr,mlkit --iterations 4   # 同帧双后端
//   node tools/probe-ocr-variants.mjs --json
// 退出码：0 成功；2 设备/MCP/设备侧失败；1 脚本自身异常。
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import process from 'node:process';
import { execFileSync } from 'node:child_process';
const ROOT = process.cwd();
const args = process.argv.slice(2);
const JSON_OUT = args.includes('--json');
function flag(name, fallback) { const i = args.indexOf(name); return i >= 0 && args[i + 1] ? args[i + 1] : fallback; }
const DEVICE = flag('--device', 'cccc62c7');
const ENGINE = flag('--engine', 'quickjs');
const ITER = Math.max(1, Math.min(20, parseInt(flag('--iterations', '4'), 10) || 4));
const BACKENDS = String(flag('--backends', 'ppocr')).split(',').map(function (x) { return x.trim(); }).filter(Boolean);
const HOST_PORT = 18768;

function fail(code, message, extra) {
  console.log('\u2717 [' + code + '] ' + message + (extra ? '\n  ' + extra : ''));
  if (JSON_OUT) console.log(JSON.stringify({ ok: false, code, message, extra: extra || null }));
  process.exit(2);
}

function adb(arr) { return execFileSync("adb", ["-s", DEVICE].concat(arr), { encoding: "utf8", timeout: 60000 }).trim(); }
try { if (adb(['get-state']) !== 'device') fail('DEVICE_OFFLINE', '设备 ' + DEVICE + ' 状态异常'); }
catch (error) { fail('DEVICE_OFFLINE', '设备 ' + DEVICE + ' 未连接', String(error.message || error).slice(0, 200)); }

function rpc(payload, timeoutMs) {
  return new Promise(function (resolve, reject) {
    const body = Buffer.from(JSON.stringify(payload), 'utf8');
    const req = http.request({ host: '127.0.0.1', port: HOST_PORT, path: '/mcp', method: 'POST',
      headers: { 'content-type': 'application/json; charset=utf-8', accept: 'application/json, text/event-stream', 'content-length': body.length } },
      function (res) { let b = ''; res.on('data', function (c) { b += c; }); res.on('end', function () { resolve(b); }); });
    req.setTimeout(timeoutMs || 120000, function () { req.destroy(new Error('MCP 超时')); });
    req.on('error', reject); req.write(body); req.end();
  });
}

// 设备侧 ES5：每轮取一帧 → 变体 × 后端 全组合；先开所有会话，再逐轮跑。
const DEVICE_SOURCE = String.raw`
(function () {
  var ITER = __ITER__;
  var VARIANTS = __VARIANTS__;
  var BACKENDS = __BACKENDS__;
  var OCR_MAX = 1000;
  var now = (typeof performance !== "undefined" && performance && typeof performance.now === "function")
    ? function () { return Math.round(performance.now() * 1000); }
    : function () { return Date.now() * 1000; };
  var state = { images: null, sessions: {}, rows: [], frame: null };
  var IS_NODE = (typeof process !== "undefined" && process.versions && process.versions.node);
  var IS_QUICK = !IS_NODE && (typeof Java !== "undefined" && Java && typeof Java.type === "function");
  var ENGINE_NAME = IS_NODE ? "nodejs" : (IS_QUICK ? "quickjs" : "rhino");
  function msg(e) { return e == null ? "" : (e.message ? String(e.message) : String(e)); }
  function release(image) { try { if (image && typeof image.recycle === "function") image.recycle(); } catch (e) {} }
  function imageApi() {
    if (state.images) return state.images;
    if (typeof images !== "undefined" && images) { state.images = images; return images; }
    throw new Error("缺少 images 全局");
  }
  function openSession(backend) {
    if (typeof $ocr !== "undefined" && $ocr && typeof $ocr.create === "function") {
      return { session: $ocr.create({ backend: backend }), provider: "$ocr.create" };
    }
    if (typeof require === "function") {
      try { var mod = require("ocr"); if (mod && typeof mod.createOCR === "function") return { session: mod.createOCR({ backend: backend }), provider: "require(ocr)" }; } catch (e) {}
    }
    throw new Error("OCR 不可用（$ocr.create / require(ocr) 都拿不到）");
  }
  function ensureCapturePermission() {
    var api = imageApi();
    if (IS_NODE) {
      if (api && typeof api.requestScreenCapture === "function") {
        try { if (api.requestScreenCapture({ mode: "projection" }) === true) return "projection"; } catch (e) { return "projection-error:" + msg(e); }
      }
      return "unknown";
    }
    if (IS_QUICK) {
      if (api && typeof api.requestScreenCapture === "function") {
        try { if (api.requestScreenCapture({ mode: "accessibility" }) === true) return "accessibility"; } catch (e) { }
      }
      if (typeof requestScreenCapture === "function") {
        try { if (requestScreenCapture("portrait") === true) return "projection"; } catch (e) { }
      }
      return "unknown";
    }
    // Rhino：images.requestScreenCapture(landscape) + captureScreen(fresh, timeout)
    if (api && typeof api.requestScreenCapture === "function") {
      try { if (api.requestScreenCapture() === true) return "rhino-projection"; } catch (e) { return "rhino-error:" + msg(e); }
    }
    if (typeof requestScreenCapture === "function") {
      try { if (requestScreenCapture() === true) return "rhino-projection"; } catch (e) { }
    }
    return "unknown";
  }
  function capture() {
    var api = imageApi();
    if (IS_NODE) {
      if (api && typeof api.captureScreen === "function") return api.captureScreen({ fresh: true, timeout: 5000 });
      throw new Error("Node24 缺少 images.captureScreen");
    }
    if (IS_QUICK) {
      var options = { mode: "full", fresh: true, timeout: 5000 };
      if (typeof captureScreen === "function") return captureScreen(options);
      if (api && typeof api.captureScreen === "function") return api.captureScreen(options);
      throw new Error("QuickJS 缺少 captureScreen");
    }
    // Rhino：Images.captureScreen(boolean fresh, long timeoutMillis)
    if (api && typeof api.captureScreen === "function") {
      try { return api.captureScreen(true, 5000); } catch (e) { return api.captureScreen(); }
    }
    throw new Error("Rhino 缺少 images.captureScreen");
  }
  function sizeOf(image) {
    if (!image) return { width: 0, height: 0 };
    if (typeof image.width === "number" && typeof image.height === "number") return { width: image.width, height: image.height };
    var api = imageApi();
    if (typeof api.getWidth === "function") return { width: api.getWidth(image), height: api.getHeight(image) };
    throw new Error("无法取图像尺寸");
  }
  function makeVariant(frame, size, variant, api) {
    if (variant.kind === "clip") {
      var x = Math.round(size.width * variant.fx), y = Math.round(size.height * variant.fy);
      var w = Math.round(size.width * variant.fw), h = Math.round(size.height * variant.fh);
      return { image: api.clip(frame, x, y, w, h) };
    }
    if (variant.kind === "scale") {
      if (typeof api.scale === "function") return { image: api.scale(frame, variant.factor, variant.factor) };
      if (typeof api.resize === "function") return { image: api.resize(frame, Math.round(size.width * variant.factor), Math.round(size.height * variant.factor)) };
      return { unsupported: "images.scale / images.resize 都不可用" };
    }
    return { unsupported: "未知变体" };
  }
  function countTexts(results) {
    var texts = [];
    if (results != null && typeof results.length === "number") {
      for (var i = 0; i < results.length; i++) { var it = results[i]; texts.push(it != null && it.text != null ? String(it.text) : ""); }
    }
    return { texts: texts, count: texts.length, chars: texts.join("").length };
  }
  function hash(text) {
    var h = 5381;
    for (var i = 0; i < text.length; i++) h = ((h * 33) ^ text.charCodeAt(i)) >>> 0;
    return h.toString(16);
  }
  function runIteration(index) {
    if (index >= ITER) return finish();
    var api = imageApi();
    var frame;
    var t0 = now();
    try { frame = capture(); } catch (e) { return fail("capture", e, index); }
    var captureMs = (now() - t0) / 1000;
    var size = sizeOf(frame);
    state.frame = frame;
    var row = { iteration: index + 1, captureMs: captureMs, width: size.width, height: size.height, results: {} };
    state.rows.push(row);
    runVariant(row, size, frame, api, 0, index);
  }
  function runVariant(row, size, frame, api, vIndex, iterIndex) {
    if (vIndex >= VARIANTS.length) { release(frame); state.frame = null; return runIteration(iterIndex + 1); }
    var variant = VARIANTS[vIndex];
    row.results[variant.key] = {};
    var made;
    try { made = makeVariant(frame, size, variant, api); } catch (e) { return fail("variant", e, iterIndex); }
    if (!made || !made.image) {
      for (var b = 0; b < BACKENDS.length; b++) row.results[variant.key][BACKENDS[b]] = { unsupported: (made && made.unsupported) || "无法构造输入" };
      return runVariant(row, size, frame, api, vIndex + 1, iterIndex);
    }
    runBackend(row, variant, made.image, 0, function () {
      release(made.image);
      runVariant(row, size, frame, api, vIndex + 1, iterIndex);
    }, iterIndex);
  }
  function runBackend(row, variant, image, bIndex, done, iterIndex) {
    if (bIndex >= BACKENDS.length) return done();
    var backend = BACKENDS[bIndex];
    var session = state.sessions[backend];
    var start = now();
    var detected;
    try { detected = session.detect(image, { max: OCR_MAX, detectRotation: false }); }
    catch (e) { return fail("detect:" + backend, e, iterIndex); }
    if (detected && typeof detected.then === "function") {
      detected.then(function (results) { record(results); }, function (e) { fail("detect:" + backend, e, iterIndex); });
      return;
    }
    record(detected);
    function record(results) {
      var ms = (now() - start) / 1000;
      var counted = countTexts(results);
      row.results[variant.key][backend] = { ms: ms, count: counted.count, chars: counted.chars, hash: hash(counted.texts.join(String.fromCharCode(1))), sample: counted.texts.slice(0, 3), texts: variant.key === "full" ? counted.texts.slice(0, 40).map(function (t) { return String(t).slice(0, 100); }) : null };
      runBackend(row, variant, image, bIndex + 1, done, iterIndex);
    }
  }
  var OUT_PATH = "/storage/emulated/0/脚本/ocr-variants.json";
  function writeReport(json) {
    try {
      if (IS_NODE) {
        var fsNode = require("fs");
        fsNode.writeFileSync(OUT_PATH, json);
      } else {
        files.write(OUT_PATH, json);
      }
      return true;
    } catch (e) { return false; }
  }
  function finish() {
    var backends = {};
    for (var b = 0; b < BACKENDS.length; b++) {
      var key = BACKENDS[b];
      try { backends[key] = state.sessions[key] && typeof state.sessions[key].release === "function" ? (state.sessions[key].release(), "released") : "kept"; } catch (e) { backends[key] = "release-error"; }
    }
    var payload = JSON.stringify({ ok: true, rows: state.rows, backends: BACKENDS, sessions: Object.keys(state.sessions), detectedEngine: ENGINE_NAME, permission: state.permission || "" });
    if (writeReport(payload)) {
      console.log("VARIANTS-FILE:" + OUT_PATH);
    } else {
      console.log("VARIANTS:" + payload);
    }
  }
  function fail(stage, error, index) {
    try { if (state.frame) release(state.frame); } catch (e) {}
    console.log("VARIANTS:" + JSON.stringify({ ok: false, stage: stage, error: msg(error), iteration: index ? index + 1 : 1, detectedEngine: ENGINE_NAME }));
  }
  function beginIterations() { runIteration(0); }
  try {
    state.permission = ensureCapturePermission();
    var pending = 0;
    for (var i = 0; i < BACKENDS.length; i++) {
      var opened = openSession(BACKENDS[i]);
      state.provider = opened.provider;
      if (opened.session && typeof opened.session.then === "function") {
        pending++;
        (function (backend, promise) {
          promise.then(function (session) {
            state.sessions[backend] = session;
            pending--;
            if (pending === 0) beginIterations();
          }, function (e) { fail("ocr:" + backend, e, 0); });
        })(BACKENDS[i], opened.session);
      } else {
        state.sessions[BACKENDS[i]] = opened.session;
      }
    }
    if (pending === 0) beginIterations();
  } catch (e) { return fail("ocr", e, 0); }
})();
`;

const VARIANTS = [
  { key: 'full', kind: 'clip', fx: 0, fy: 0, fw: 1, fh: 1 },
  { key: 'roi66', kind: 'clip', fx: 0.17, fy: 0.17, fw: 0.66, fh: 0.66 },
  { key: 'roi50', kind: 'clip', fx: 0.25, fy: 0.25, fw: 0.5, fh: 0.5 },
  { key: 'scale50', kind: 'scale', factor: 0.5 },
];

const source = DEVICE_SOURCE
  .replace('__ITER__', String(ITER))
  .replace('__VARIANTS__', JSON.stringify(VARIANTS))
  .replace('__BACKENDS__', JSON.stringify(BACKENDS));

function percentile(values, p) {
  if (!values.length) return null;
  const sorted = values.slice().sort(function (x, y) { return x - y; });
  return sorted[Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1))];
}

async function main() {
  let raw;
  try {
    raw = await rpc({ jsonrpc: "2.0", id: 1, method: "tools/call",
      params: { name: "run_script", arguments: { engine: ENGINE, source: source, wait: true, timeoutSeconds: Math.min(600, 60 + 40 * ITER * VARIANTS.length * BACKENDS.length) } } },
      120000 + 40000 * ITER * VARIANTS.length * BACKENDS.length);
  } catch (error) { fail('MCP_UNREACHABLE', 'MCP 调用失败', String(error.message || error)); }
  let text = "";
  try { const j = JSON.parse(raw); text = j.result && j.result.content && j.result.content[0] ? String(j.result.content[0].text) : ''; }
  catch (error) { fail('MCP_BAD_RESPONSE', 'MCP 回包不可解析', String(raw).slice(0, 200)); }
  let payload = null;
  const fileMarker = text.indexOf('VARIANTS-FILE:');
  if (fileMarker >= 0) {
    let rest = text.slice(fileMarker + 'VARIANTS-FILE:'.length);
    // 路径在信封 JSON 的字符串里：截到第一个引号/空白/花括号。
    rest = rest.split(/["\s}]/)[0].trim();
    try {
      const local = path.join(ROOT, 'output', 'ocr-variants-payload.json');
      fs.mkdirSync(path.dirname(local), { recursive: true });
      execFileSync('adb', ['-s', DEVICE, 'pull', rest, local], { encoding: 'utf8', timeout: 120000 });
      payload = JSON.parse(fs.readFileSync(local, 'utf8'));
      try { fs.unlinkSync(local); } catch (ignoreUnlink) { }
      try { execFileSync('adb', ['-s', DEVICE, 'shell', 'rm', '-f', rest], { encoding: 'utf8', timeout: 30000 }); } catch (ignoreRm) { }
    } catch (pullError) {
      if (process.env.PROBE_DEBUG) console.error('DEBUG rest=[' + rest + '] pullError=' + String(pullError.message || pullError).slice(0, 300));
      payload = null;
    }
  }
  const pools = [];
  try { const env = JSON.parse(text); if (env && typeof env.logsText === "string") pools.push(env.logsText); if (env && Array.isArray(env.logs)) for (const item of env.logs) if (item && typeof item.content === "string") pools.push(item.content); }
  catch (ignoreEnv) { }
  pools.push(text);
  for (const pool of pools) {
    if (payload) break;
    const marker = pool.indexOf("VARIANTS:");
    if (marker < 0) continue;
    let rest = pool.slice(marker + 9);
    const cut = rest.search(/[\r\n]/);
    if (cut >= 0) rest = rest.slice(0, cut);
    for (const candidate of [rest, rest.replace(/\\"/g, '"')]) {
      try { const parsed = JSON.parse(candidate); if (parsed && typeof parsed === "object") { payload = parsed; break; } } catch (ignoreParse) { }
    }
    if (payload) break;
  }
  if (!payload) {
    if (process.env.PROBE_DEBUG) {
      console.error('DEBUG textLen=' + text.length + ' fileMarker=' + text.indexOf('VARIANTS-FILE:') + ' plainMarker=' + text.indexOf('VARIANTS:'));
      try { const env = JSON.parse(text); console.error('DEBUG envelope keys=' + Object.keys(env).join(',') + ' logs=' + (env.logs ? env.logs.map(function (l) { return (l.content || '').slice(0, 60); }).join(' || ') : 'none')); } catch (e) { console.error('DEBUG parse err ' + e.message); }
    }
    fail('DEVICE_NO_RESULT', '设备侧没有返回 VARIANTS 标记', text.slice(0, 300));
  }
  if (!payload.ok) fail('DEVICE_PROBE_FAILED', (payload.stage || 'unknown') + ': ' + payload.error);

  const agg = {};
  for (const backend of payload.backends) {
    agg[backend] = {};
    for (const variant of VARIANTS) agg[backend][variant.key] = { ms: [], counts: [], chars: [], hashByIteration: {}, textsByIteration: {} };
  }
  const capture = [];
  for (const row of payload.rows) {
    capture.push(row.captureMs);
    for (const variant of VARIANTS) {
      const cell = (row.results && row.results[variant.key]) || {};
      for (const backend of payload.backends) {
        const r = cell[backend];
        if (!r || r.unsupported) continue;
        agg[backend][variant.key].ms.push(r.ms);
        agg[backend][variant.key].counts.push(r.count);
        agg[backend][variant.key].chars.push(r.chars);
        agg[backend][variant.key].hashByIteration[row.iteration] = r.hash;
        agg[backend][variant.key].textsByIteration[row.iteration] = r.texts || [];
      }
    }
  }
  const summary = {};
  for (const backend of payload.backends) {
    summary[backend] = VARIANTS.map(function (v) {
      const cell = agg[backend][v.key];
      const n = cell.ms.length;
      const mean = n ? cell.ms.reduce(function (s, x) { return s + x; }, 0) / n : null;
      const full = agg[backend]["full"];
      // 准确率代理：同一次迭代（同一帧）里，该变体的文字 hash 与 full 是否一致。
      let same = 0, total = 0;
      for (const key of Object.keys(cell.hashByIteration)) {
        if (!full || full.hashByIteration[key] == null) continue;
        total++;
        if (full.hashByIteration[key] === cell.hashByIteration[key]) same++;
      }
      return {
        key: v.key, n,
        p50: percentile(cell.ms, 50), p95: percentile(cell.ms, 95), mean,
        countMean: n ? cell.counts.reduce(function (s, x) { return s + x; }, 0) / n : null,
        charsMean: n ? cell.chars.reduce(function (s, x) { return s + x; }, 0) / n : null,
        sameAsFullRate: total ? same / total : null,
        countRatio: full && full.counts.length && cell.counts.length ? (cell.counts.reduce(function (x, y) { return x + y; }, 0) / cell.counts.length) / (full.counts.reduce(function (x, y) { return x + y; }, 0) / full.counts.length) : null,
        charsRatio: full && full.chars.length && cell.chars.length ? (cell.chars.reduce(function (x, y) { return x + y; }, 0) / cell.chars.length) / (full.chars.reduce(function (x, y) { return x + y; }, 0) / full.chars.length) : null,
        timeRatio: full && full.ms.length && cell.ms.length ? percentile(cell.ms, 50) / percentile(full.ms, 50) : null,
      };
    });
  }
  // 跨后端一致率：同轮同变体，两个后端的文字行集合的 Jaccard（归一化后：去空白、去标点）。
  function normalizeLines(texts) {
    const out = new Set();
    for (const t of texts || []) {
      const v = String(t).replace(/\s+/g, "").replace(/[，。；：、！？,.;:!?\-—_/|()（）\[\]【】"'“”‘’]/g, "");
      if (v) out.add(v);
    }
    return out;
  }
  function jaccard(a, b) {
    if (!a.size && !b.size) return 1;
    let inter = 0;
    for (const x of a) if (b.has(x)) inter++;
    const union = a.size + b.size - inter;
    return union ? inter / union : 0;
  }
  const crossBackend = [];
  if (payload.backends.length >= 2) {
    const b0 = payload.backends[0];
    for (let bi = 1; bi < payload.backends.length; bi++) {
      const b1 = payload.backends[bi];
      for (const variant of VARIANTS) {
        const cell0 = agg[b0][variant.key];
        const cell1 = agg[b1][variant.key];
        let sum = 0, n = 0;
        for (const key of Object.keys(cell0.textsByIteration)) {
          const t0 = cell0.textsByIteration[key]; const t1 = cell1.textsByIteration[key];
          if (!t0 || !t1) continue;
          sum += jaccard(normalizeLines(t0), normalizeLines(t1)); n++;
        }
        crossBackend.push({ pair: b0 + " vs " + b1, variant: variant.key, n, jaccard: n ? sum / n : null });
      }
    }
  }
  const report = { ok: true, device: DEVICE, engine: ENGINE, iterations: ITER, backends: payload.backends, captureP50: percentile(capture, 50), variants: summary, crossBackend };
  if (JSON_OUT) { console.log(JSON.stringify(report, null, 2)); return; }
  console.log('=== OCR 变体 × 后端同帧对照（' + DEVICE + ' / ' + ENGINE + ' / ' + ITER + ' 轮 / 取帧 p50 ' + (report.captureP50 == null ? '?' : report.captureP50.toFixed(1)) + ' ms）===');
  for (const backend of payload.backends) {
    console.log('');
    console.log('后端 ' + backend + '：');
    console.log('  变体        n    p50        p95        mean       文字数   字符数   耗时比  条数比  字符比');
    for (const s of summary[backend]) {
      if (!s.n) { console.log('  ' + (s.key + '          ').slice(0, 12) + ' —'); continue; }
      console.log('  ' + (s.key + '          ').slice(0, 12) + String(s.n).padStart(2) + '  ' + s.p50.toFixed(1).padStart(9) + '  ' + s.p95.toFixed(1).padStart(9) + '  ' + s.mean.toFixed(1).padStart(9) + '  ' + s.countMean.toFixed(1).padStart(6) + '  ' + s.charsMean.toFixed(0).padStart(6) + '  ' + (s.timeRatio == null ? '—' : s.timeRatio.toFixed(2) + 'x').padStart(7) + '  ' + (s.countRatio == null ? '—' : (s.countRatio * 100).toFixed(0) + '%').padStart(6) + '  ' + (s.charsRatio == null ? '—' : (s.charsRatio * 100).toFixed(0) + '%').padStart(7));
    }
  }
  console.log('');
  if (crossBackend.length) {
    console.log('');
    console.log('跨后端文字一致率（同轮同变体的行集合 Jaccard，1.0 = 完全一致）：');
    for (const c of crossBackend) {
      if (c.jaccard == null) continue;
      console.log('  ' + c.pair + ' · ' + c.variant + '  n=' + c.n + '  Jaccard=' + (c.jaccard * 100).toFixed(1) + '%');
    }
  }
  console.log('');
  console.log('注：同帧对比（每轮只取一次帧，所有后端/变体共用）；文字数跨后端不可直接比（行/块粒度可能不同），看同后端内的变体相对值与跨后端一致率。');
}

main().catch(function (error) { fail('UNEXPECTED', String(error.message || error)); });