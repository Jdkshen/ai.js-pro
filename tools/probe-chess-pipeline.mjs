#!/usr/bin/env node
// 象棋链路分段测速 + 准确率探针（architecture-overview.md §3 建议 ③ 的象棋版）。
//
// 四段：A 取帧 → B 裁剪/转换 → C 棋盘识别 → D 生成局面；搜索另测（Pikafish 固定局面/预算）。
// 2026-11-22 实测：xiangqi 1.3.1 组件已移除棋盘识别（plugins/xiangqi-plugin/src/main/assets/scripts/index.js:5
// REMOVED；capabilities.boardAvailable=false），识别实现在 samples/象棋自动走棋（recognize-board.js +
// assets/models/chessai_160x320_v5r.onnx 9.2 MB）。因此 C/D 段需「识别工程已部署 + 标注集」，缺则 exit 3。
//
// 用法：
//   node tools/probe-chess-pipeline.mjs --device cccc62c7 --mode all
//   node tools/probe-chess-pipeline.mjs --mode search --search-movetime 1000 --threads 2 --iterations 3
//   node tools/probe-chess-pipeline.mjs --mode capture --capture-rect 0,400,1080,1080
//   node tools/probe-chess-pipeline.mjs --mode recognize --recognizer <设备识别工程目录> --frames <设备棋局图片目录> --labeled <本地真值 JSON>
// 标注集 JSON：{ "frame-01.png": "rnbakabnr/9/1c5c1/... w - - 0 1", ... }
// 退出码：0 成功；1 段失败；2 参数/设备问题；3 BLOCKED（缺识别工程或标注集）。

import fs from 'node:fs';
import path from 'node:path';
import http from 'node:http';
import { execFileSync } from 'node:child_process';

const ROOT = process.cwd();
const args = process.argv.slice(2);
function flag(name, fallback) { const i = args.indexOf(name); return i >= 0 && args[i + 1] ? args[i + 1] : fallback; }
const DEVICE = flag('--device', '');
const MODE = flag('--mode', 'all');
const ITER = Math.max(1, Math.min(10, parseInt(flag('--iterations', '3'), 10) || 3));
const MOVETIME = Math.max(100, parseInt(flag('--search-movetime', '1000'), 10) || 1000);
const THREADS = flag('--threads', '2');
const CAPTURE_RECT = flag('--capture-rect', '');
const RECOGNIZER = flag('--recognizer', '');
const FRAMES = flag('--frames', '');
const LABELED = flag('--labeled', '');
const JSON_OUT = args.includes('--json');

if (!DEVICE) { console.log('需要 --device <serial>'); process.exit(2); }
function adb(arr, timeoutMs) { return execFileSync("adb", ["-s", DEVICE].concat(arr), { encoding: "utf8", timeout: timeoutMs || 120000 }).trim(); }
try { if (adb(["get-state"]) !== "device") { console.log("设备未连接: " + DEVICE); process.exit(2); } }
catch (e) { console.log("设备未连接: " + DEVICE + " " + String(e.message || e).slice(0, 120)); process.exit(2); }

function mcp(name, argsObj, timeoutMs) {
  return new Promise(function (resolve) {
    const payload = { jsonrpc: "2.0", id: Math.floor(Math.random() * 100000), method: "tools/call", params: { name, arguments: argsObj || {} } };
    const body = Buffer.from(JSON.stringify(payload), "utf8");
    const req = http.request({ host: "127.0.0.1", port: 18768, path: "/mcp", method: "POST",
      headers: { "content-type": "application/json; charset=utf-8", accept: "application/json, text/event-stream", "content-length": body.length } },
      function (res) { let b = ""; res.on("data", function (c) { b += c; }); res.on("end", function () {
        try { const j = JSON.parse(b); const t = j.result && j.result.content && j.result.content[0] && j.result.content[0].text; const o = JSON.parse(t); resolve(o.data || o); }
        catch (e) { resolve({ error: "unparsed: " + String(b).slice(0, 200) }); }
      }); });
    req.setTimeout(timeoutMs || 180000, function () { req.destroy(new Error("MCP 超时")); });
    req.on("error", function (e) { resolve({ error: String(e.message || e) }); });
    req.write(body); req.end();
  });
}

function parsePayload(data, marker) {
  const text = JSON.stringify(data);
  const idx = text.indexOf(marker + ":");
  if (idx < 0) return null;
  let rest = text.slice(idx + marker.length + 1).split(String.fromCharCode(92) + String.fromCharCode(34)).join(String.fromCharCode(34));
  const end = rest.lastIndexOf(String.fromCharCode(125));
  if (end < 0) return null;
  try { return JSON.parse(rest.slice(0, end + 1)); } catch (e) { return null; }
}

// 从 MCP 回包对象里递归找 marker（Node24 的日志在 result.logs 字符串数组里）。
function extractMarkerPayload(data, marker) {
  const needle = marker + ":";
  const found = [];
  (function walk(v, d) {
    if (d > 8 || v == null) return;
    if (typeof v === "string") { if (v.indexOf(needle) >= 0) found.push(v); return; }
    if (typeof v !== "object") return;
    for (const k of Object.keys(v)) walk(v[k], d + 1);
  })(data, 0);
  for (const s of found) {
    const rest = s.slice(s.indexOf(needle) + needle.length);
    // 载荷后可能跟着转义尾巴（"]…），从后往前逐个 } 尝试解析（payload 很小，代价可忽略）。
    const candidates = [rest, rest.split(String.fromCharCode(92) + String.fromCharCode(34)).join(String.fromCharCode(34))];
    for (const cand of candidates) {
      for (let i = cand.length - 1; i > 0; i--) {
        if (cand[i] !== "}") continue;
        try { const o = JSON.parse(cand.slice(0, i + 1)); if (o && typeof o === "object") return o; } catch (e) { }
      }
    }
  }
  return null;
}

function pullDeviceJson(devicePath) {
  const local = path.join(ROOT, 'output', 'probe-chess-payload.json');
  fs.mkdirSync(path.dirname(local), { recursive: true });
  try { fs.rmSync(local, { force: true }); } catch (e) { }
  execFileSync('adb', ['-s', DEVICE, 'pull', devicePath, local], { encoding: 'utf8', timeout: 120000 });
  const parsed = JSON.parse(fs.readFileSync(local, 'utf8'));
  try { fs.unlinkSync(local); } catch (e) { }
  try { adb(['shell', 'rm', '-f', devicePath], 30000); } catch (e) { }
  return parsed;
}

function percentile(values, p) {
  if (!values.length) return null;
  const sorted = values.slice().sort(function (x, y) { return x - y; });
  return sorted[Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1))];
}
// ---------- A/B 段：取帧 + 裁剪 ----------
async function captureSegment() {
  const rect = CAPTURE_RECT ? CAPTURE_RECT.split(",").map(function (x) { return parseInt(x, 10) || 0; }) : null;
  const src = [
    "var out = { runs: [] };",
    "var ITER = " + ITER,
    "var RECT = " + (rect ? JSON.stringify(rect) : null),
    "var api = (typeof images !== \"undefined\") ? images : null;",
    "var perf = (typeof performance !== \"undefined\" && performance.now) ? function () { return performance.now(); } : function () { return Date.now(); };",
    "try { if (api && typeof api.requestScreenCapture === \"function\") { try { api.requestScreenCapture({ mode: \"accessibility\" }); } catch (e) {} } } catch (e) {}",
    "try { if (typeof requestScreenCapture === \"function\") { try { requestScreenCapture(); } catch (e) {} } } catch (e) {}",
    "for (var i = 0; i < ITER; i++) {",
    "  var t0 = perf(); var frame = null;",
    "  try { frame = (typeof captureScreen === \"function\") ? captureScreen({ mode: \"full\", fresh: true, timeout: 5000 }) : api.captureScreen({ fresh: true, timeout: 5000 }); } catch (e) { out.error = String(e); break; }",
    "  var t1 = perf();",
    "  var size = { width: 0, height: 0 };",
    "  try { if (api && api.sizeOf) { var s = api.sizeOf(frame); size = { width: s.width, height: s.height }; } else if (frame && frame.width) { size = { width: frame.width, height: frame.height }; } } catch (e) {}",
    "  var clip = null; var t2 = t1;",
    "  try { var r = RECT || [0, 0, size.width, size.height]; var tA = perf(); clip = (api && api.clip) ? api.clip(frame, r[0], r[1], r[2], r[3]) : null; t2 = perf(); } catch (e) { out.clipError = String(e); }",
    "  out.runs.push({ captureMs: t1 - t0, clipMs: t2 - t1, width: size.width, height: size.height });",
    "  try { if (clip && clip.recycle) clip.recycle(); } catch (e) {}",
    "  try { if (frame && frame.recycle) frame.recycle(); } catch (e) {}",
    "}",
    "try { files.write(\"/storage/emulated/0/脚本/chess-cap.json\", JSON.stringify(out)); console.log(\"CHESSCAP:/storage/emulated/0/脚本/chess-cap.json\"); } catch (e) { console.log(\"CHESSCAP:ERR \" + e); }",
  ].join("\n");
  const data = await mcp("run_script", { engine: "quickjs", source: src, wait: true, timeoutSeconds: 120 });
  let payload = null;
  try { payload = pullDeviceJson("/storage/emulated/0/脚本/chess-cap.json"); } catch (e) { return { ok: false, error: "拉取 CHESSCAP 载荷失败: " + String(e.message || e).slice(0, 160) }; }
  if (!payload || payload.error) return { ok: false, error: (payload && payload.error) || "无 CHESSCAP 载荷" };
  const caps = payload.runs.map(function (r) { return r.captureMs; });
  const clips = payload.runs.map(function (r) { return r.clipMs; });
  return { ok: true, n: payload.runs.length, captureP50: percentile(caps, 50), captureP95: percentile(caps, 95), clipP50: percentile(clips, 50), size: payload.runs[0] ? [payload.runs[0].width, payload.runs[0].height] : null, clipError: payload.clipError || "" };
}

// ---------- 搜索基准：固定局面 + 固定 movetime ----------
async function searchSegment() {
  const position = flag("--position", "position startpos");
  const src = [
    "var out = { runs: [] };",
    "var ITER = " + ITER,
    "var MOVETIME = " + MOVETIME,
    "var THREADS = \"" + THREADS + "\";",
    "var POSITION = " + JSON.stringify(position) + ";",
    "(async function () {",
    "  var plugins = require(\"plugins\");",
    "  var xq = await plugins.load(\"com.jdkshen.xiangqi.plugin\");",
    "  var engine = xq.engine.createUci({ threads: THREADS, hashMb: 64, style: \"balanced\", drawPolicy: \"avoid\" });",
    "  try {",
    "    var started = await engine.start();",
    "    if (!started || !started.ok) { out.error = \"start failed: \" + JSON.stringify(started); }",
    "    else {",
    "      for (var i = 0; i < ITER; i++) {",
    "        var t0 = Date.now();",
    "        var r = await engine.analyzePosition(POSITION, { movetime: MOVETIME, multiPv: 1 });",
    "        var ms = Date.now() - t0;",
    "        console.log(\"CHESSRUN:\" + ms + \",\" + ((r && r.ok) ? 1 : 0) + \",\" + ((r && r.move) || \"-\") + \",\" + ((r && r.depth) || 0));",
    "      }",
    "      out.threads = engine.status ? (engine.status().threads || null) : null;",
    "      out.thermalTier = engine.thermalThreads ? (engine.thermalThreads().tier || null) : null;",
    "    }",
    "  console.log(\"CHESSDONE:\" + ((out.threads == null) ? \"-\" : out.threads) + \",\" + ((out.thermalTier == null) ? \"-\" : out.thermalTier));",
    "  } finally { try { await engine.quit(); } catch (e) {} }",
    "console.log(\"CHESSRUN:\" + JSON.stringify(out));",
    "})().catch(function (e) { console.log(\"CHESSRUN:\" + JSON.stringify({ error: String(e && e.stack || e) })); });",
  ].join("\n");
  const data = await mcp("run_script", { engine: "nodejs", source: src, wait: true, timeoutSeconds: 300 });
  const flat = JSON.stringify(data).split(String.fromCharCode(92) + String.fromCharCode(34)).join(String.fromCharCode(34));
  const runs = [];
  const runRe = /CHESSRUN:(\d+),(\d),([a-z0-9-]+),(\d+)/g;
  let m;
  while ((m = runRe.exec(flat)) !== null) runs.push({ ms: Number(m[1]), ok: m[2] === "1", move: m[3], depth: Number(m[4]) });
  const doneMatch = /CHESSDONE:(-?\d*),(-?\w*)/.exec(flat);
  const errMatch = /CHESSERR:([^"\\\r\n]+)/.exec(flat);
  if (!runs.length) return { ok: false, error: "无 CHESSRUN 行", detail: flat.slice(-1600) };
  const payload = { runs, threads: doneMatch ? doneMatch[1] : null, thermalTier: doneMatch ? doneMatch[2] : null };
  const ms = payload.runs.map(function (r) { return r.ms; });
  return { ok: true, n: payload.runs.length, threads: payload.threads, thermalTier: payload.thermalTier, movetime: MOVETIME, p50: percentile(ms, 50), p95: percentile(ms, 95), runs: payload.runs };
}
// ---------- C/D 段：识别 + 生成局面（需识别工程 + 标注集） ----------
async function recognitionSegment() {
  if (!RECOGNIZER || !FRAMES) {
    return { ok: false, blocked: true, reason: "识别段需要 --recognizer（设备识别工程目录）与 --frames（设备棋局图片目录）；--labeled 可选（无标注只出计时）" };
  }
  const labeled = LABELED && fs.existsSync(LABELED) ? JSON.parse(fs.readFileSync(LABELED, "utf8")) : null;
  const modulePath = RECOGNIZER.replace(/\\/g, "/") + "/experiments/vision/recognize-board.js";
  const framesDir = FRAMES.replace(/\\/g, "/");
  const framesListing = execFileSync("adb", ["-s", DEVICE, "shell", "ls", framesDir], { encoding: "utf8", timeout: 60000 }).trim().split(/\r?\n/).filter(function (n) { return /\.(png|jpg|jpeg)$/i.test(n); });
  const names = labeled ? Object.keys(labeled) : framesListing;
  const src = [
    "var out = { runs: [] };",
    "var DIR = " + JSON.stringify(framesDir),
    "var MODULE = " + JSON.stringify(modulePath),
    "var NAMES = " + JSON.stringify(names),
    "try {",
    "  var board = require(MODULE);",
    "  for (var i = 0; i < NAMES.length; i++) {",
    "    var p = DIR + \"/\" + NAMES[i];",
    "    var t0 = Date.now();",
    "  var t0 = Date.now();",
    "  var r;",
    "  try { r = board.recognizeImage(p); } catch (e) { r = { ok: false, reason: String(e) }; }",
    "  var ms = Date.now() - t0;",
    "  var builtFen = null;",
    "  try {",
    "    if (r && r.ok && r.chars) {",
    "      var fenMod = require(MODULE.replace(\"/experiments/vision/recognize-board.js\", \"/src/chess/fen.js\"));",
    "      builtFen = fenMod.buildFen(r.chars, r.sideToMove || \"w\");",
    "    }",
    "  } catch (e) { out.fenError = String(e && e.message || e).slice(0, 200); }",
    "  out.runs.push({ name: NAMES[i], ms: ms, ok: !!(r && r.ok), fen: builtFen || (r && r.fen) || null, reason: r && r.reason, timing: r && r.timing });",
    "  }",
    "} catch (e) { out.error = String(e && e.stack || e); }",
    "try { files.write(\"/storage/emulated/0/脚本/chess-rec.json\", JSON.stringify(out)); console.log(\"CHESSREC:/storage/emulated/0/脚本/chess-rec.json\"); } catch (e) { console.log(\"CHESSREC:ERR \" + e); }",
  ].join("\n");
  const data = await mcp("run_script", { engine: "quickjs", source: src, wait: true, timeoutSeconds: 300 });
  let payload = null;
  try { payload = pullDeviceJson("/storage/emulated/0/脚本/chess-rec.json"); } catch (e) { return { ok: false, error: "拉取 CHESSREC 载荷失败: " + String(e.message || e).slice(0, 160) }; }
  if (!payload) return { ok: false, error: "无 CHESSREC 载荷" };
  if (payload.error) return { ok: false, error: payload.error };
  if (!labeled) {
    const wall = payload.runs.map(function (r) { return r.ms; });
    const det = payload.runs.map(function (r) { return r.timing && r.timing.detectMs; }).filter(function (v) { return typeof v === "number"; });
    const side = payload.runs.map(function (r) { return r.timing && r.timing.sideMs; }).filter(function (v) { return typeof v === "number"; });
    return { ok: true, n: payload.runs.length, labeled: false, wallP50: percentile(wall, 50), wallP95: percentile(wall, 95), detectP50: percentile(det, 50), sideP50: percentile(side, 50), okCount: payload.runs.filter(function (r) { return r.ok; }).length, runs: payload.runs };
  }
  let exact = 0; let pieceHits = 0; let pieceTotal = 0;
  for (const run of payload.runs) {
    const want = labeled[run.name];
    if (run.ok && run.fen && want) {
      if (String(run.fen).split(" ")[0] === String(want).split(" ")[0]) exact++;
      const a = String(run.fen).split(" ")[0].replace(/\//g, "");
      const b = String(want).split(" ")[0].replace(/\//g, "");
      for (let i = 0; i < Math.min(a.length, b.length); i++) { pieceTotal++; if (a[i] === b[i]) pieceHits++; }
    } else pieceTotal += String(want || "").split(" ")[0].replace(/\//g, "").length;
  }
  const ms = payload.runs.map(function (r) { return r.ms; });
  return { ok: true, n: payload.runs.length, p50: percentile(ms, 50), p95: percentile(ms, 95), exactRate: payload.runs.length ? exact / payload.runs.length : 0, cellRate: pieceTotal ? pieceHits / pieceTotal : 0, runs: payload.runs };
}

(async function main() {
  const report = { ok: true, device: DEVICE, mode: MODE, segments: {} };
  const failed = [];
  if (MODE === "all" || MODE === "capture") {
    report.segments.capture = await captureSegment();
    if (!report.segments.capture.ok) failed.push("capture");
  }
  if (MODE === "all" || MODE === "search") {
    report.segments.search = await searchSegment();
    if (!report.segments.search.ok) failed.push("search");
  }
  if (MODE === "all" || MODE === "recognize") {
    report.segments.recognize = await recognitionSegment();
    if (!report.segments.recognize.ok && !report.segments.recognize.blocked) failed.push("recognize");
  }
  const blocked = Object.keys(report.segments).filter(function (k) { return report.segments[k].blocked; });
  if (JSON_OUT) console.log(JSON.stringify(report, null, 2));
  else {
    console.log("=== 象棋链路分段（" + DEVICE + " / mode=" + MODE + "）===");
    const c = report.segments.capture;
    if (c && c.ok) console.log("A 取帧 p50=" + c.captureP50.toFixed(1) + "ms p95=" + c.captureP95.toFixed(1) + "ms  B 裁剪 p50=" + (c.clipP50 == null ? "-" : c.clipP50.toFixed(1)) + "ms  画面=" + (c.size ? c.size.join("x") : "?"));
    else if (c) console.log("A/B 段失败：" + (c.error || "?"));
    const s2 = report.segments.search;
    if (s2 && s2.ok) console.log("搜索 movetime=" + s2.movetime + "ms p50=" + s2.p50.toFixed(0) + "ms p95=" + s2.p95.toFixed(0) + "ms threads=" + s2.threads + " thermal=" + s2.thermalTier + "  样例=" + JSON.stringify(s2.runs[0] || {}).slice(0, 150));
    else if (s2) console.log("搜索段失败：" + (s2.error || "?"));
    const rc = report.segments.recognize;
    if (rc && rc.blocked) console.log("C/D 段 BLOCKED：" + rc.reason);
    else if (rc && rc.ok && rc.labeled === false) console.log("C/D 识别（计时 only，无标注）n=" + rc.n + " 成功=" + rc.okCount + " 墙钟 p50=" + rc.wallP50.toFixed(0) + "ms p95=" + rc.wallP95.toFixed(0) + "ms  内部 detect p50=" + (rc.detectP50 == null ? "-" : rc.detectP50.toFixed(0)) + "ms  side p50=" + (rc.sideP50 == null ? "-" : rc.sideP50.toFixed(0)) + "ms");
    else if (rc && rc.ok) console.log("C/D 识别 p50=" + rc.p50.toFixed(0) + "ms  整盘命中=" + (rc.exactRate * 100).toFixed(1) + "%  格子准确率=" + (rc.cellRate * 100).toFixed(1) + "%");
    else if (rc) console.log("C/D 段失败：" + (rc.error || "?"));
  }
  if (failed.length) process.exit(1);
  const onlyBlocked = blocked.length > 0;
  process.exit(onlyBlocked && MODE === "recognize" ? 3 : 0);
})().catch(function (e) { console.log("✗ [UNEXPECTED] " + String(e && e.stack || e)); process.exit(1); });