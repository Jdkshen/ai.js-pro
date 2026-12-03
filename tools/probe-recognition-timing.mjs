#!/usr/bin/env node
// 识别链路分段耗时探针（architecture-overview.md §3 建议 ③ 的落地）。
//
// 为什么需要它
//   architecture-overview.md §3 建议 ③ 要求「同一台设备、同一 Release 包、同一固定场景」分别测
//   取帧 / 图像转换或复制 / 原生识别 / 结果回到脚本四段，并同时比较准确率是否被改坏。
//   现有脚本只能测端到端（如 board-scan-cost-probe.js），拆不出「原生识别占多少、跨边界拷贝占多少」。
//   本探针通过 MCP run_script 在设备上执行一段测量脚本，四段各自计时，输出 p50 / p95 / mean /
//   冷启动首轮值，以及每轮识别到的文字条数（准确率对照）。
//
// 用法示例
//   node tools/probe-recognition-timing.mjs --help
//   node tools/probe-recognition-timing.mjs                                  # 默认设备 cccc62c7 + quickjs + 5 轮
//   node tools/probe-recognition-timing.mjs --device cccc62c7 --engine quickjs --iterations 5
//   node tools/probe-recognition-timing.mjs --engine rhino --json            # 机器可读输出
//
// 前置（缺一不可，脚本会在设备侧报明确错误）
//   1. 设备已连接，且 PC 侧已执行 adb -s <serial> forward tcp:18768 tcp:8765；
//   2. 设备上 AI.js Pro 的 MCP 服务正在监听 8765（默认）；
//   3. 截图授权已给（无障碍截图通道或投影通道）；
//   4. OCR 组件已安装（$ocr.create 可用；Node24 走 require('ocr')）。
//
// 输出字段（--json 的顶层键）
//   device    设备序列号与 adb 连接态
//   mcp       MCP 服务端 serverInfo（name/version/build/versionCode）
//   config    本次参数：engine / iterations / ocrBackend / ocrMax / captureTimeoutMs
//   clock     设备侧时间源（performance.now / java nanoTime / Date.now）与分辨率
//   env       设备侧实况：captureMode（accessibility/projection）、ocrProvider、屏幕尺寸、机型
//   coldStart 冷启动一次性开销（不计入 A~D）：截图授权、授权后首帧预热、OCR 会话创建
//   segments  A/B/C/D 四段统计：{ key, name, n, first, min, max, mean, p50, p95, values }
//   endToEnd  一轮 A→D 的整体耗时（同样含 name/n/first/min/max/mean/p50/p95/values），用于对照四段之和
//   overhead  端到端 − 四段之和（中位/均值/最大，以及占端到端比例）
//   accuracy  textCounts / charCounts / textHashes / meanTextCount / meanCharCount / sampleTexts
//   warnings  警告；notes 方法学说明；deviceReport 设备侧原始报告（可追溯每轮原始数值）
//
// 为什么「四段之和 ≠ 端到端」
//   A~D 只覆盖：取帧、裁剪/复制成可识别格式、原生识别、JSON 序列化+文字提取。
//   以下开销**没有**进任何一段：截图授权、授权后首帧预热、OCR 会话创建、引擎边界与 JS 调度、
//   日志、GC、MCP 传输与宿主解析。endToEnd 是设备侧一轮 A→D 的真实总耗时，overhead 即差额；
//   换设备/换组件后它也会变，所以**不要**把四段之和当成端到端指标，也不要用它和别的构建的端到端对比。
//
// 退出码
//   0 = 成功；
//   2 = 设备未连接 / MCP 不可达 / 设备侧探针失败（不会静默成功）；
//   1 = 探针自身未预期异常。
import process from 'node:process';
import { execFileSync } from 'node:child_process';
import http from 'node:http';

const MCP_HOST = '127.0.0.1';
const MCP_PORT = 18768;
const MCP_PATH = '/mcp';
const MCP_URL = 'http://' + MCP_HOST + ':' + MCP_PORT + MCP_PATH;
const DEFAULT_DEVICE = 'cccc62c7';
const DEFAULT_ENGINE = 'quickjs';
const DEFAULT_ITERATIONS = 5;
const ENGINES = ['rhino', 'quickjs', 'nodejs'];
const MAX_ITERATIONS = 20;
const OCR_BACKEND = 'ppocr';
const OCR_MAX = 1000;
const CAPTURE_TIMEOUT_MS = 5000;
const MARK_OK = 'AIJS_RECOG_TIMING_OK ';
const MARK_ERR = 'AIJS_RECOG_TIMING_ERR ';

class ProbeError extends Error {
  constructor(message, code = 'PROBE_FAILED', details = null) {
    super(message);
    this.name = 'ProbeError';
    this.code = code;
    this.details = details || [];
  }
}

const HELP_TEXT = [
  '识别链路分段耗时探针（architecture-overview.md §3 建议 ③）',
  '',
  '用途：通过 MCP run_script 在设备上跑一段测量脚本，把一次识别拆成四段分别计时：',
  '  A 取帧             captureScreen / images.captureScreen',
  '  B 图像转换/复制    images.clip（把帧裁/复制成可识别格式）',
  '  C 原生识别         $ocr.create(...).detect（QuickJS/Rhino）或 require("ocr").createOCR(...).detect（Node24）',
  '  D 结果回传/解析    JSON.stringify + 提取文字条数/字符数/文本哈希',
  '每段重复 N 轮（默认 5）；输出每段 p50 / p95 / mean / 冷启动首轮值，以及文字条数（准确率对照）。',
  '',
  '用法：',
  '  node tools/probe-recognition-timing.mjs [选项]',
  '',
  '选项：',
  '  --device <serial>    adb 设备序列号（默认 ' + DEFAULT_DEVICE + '）',
  '  --engine <name>      rhino | quickjs | nodejs（默认 ' + DEFAULT_ENGINE + '）',
  '  --iterations <N>     每段重复轮数（默认 ' + DEFAULT_ITERATIONS + '，范围 1..' + MAX_ITERATIONS + '）',
  '  --json               输出机器可读 JSON（字段见文件头注释）',
  '  -h, --help           显示本帮助',
  '',
  '前置：',
  '  · 设备已连接；PC 侧已执行 adb -s <serial> forward tcp:18768 tcp:8765；',
  '  · 设备上 AI.js Pro 的 MCP 服务在监听 8765；',
  '  · 截图授权已给（QuickJS/Rhino 优先走无障碍截图通道，退回投影通道；Node24 走投影通道，首次需在设备上点允许）；',
  '  · OCR 组件已安装（组件页下载/修复；$ocr 或 require("ocr") 可用）。',
  '',
  '固定输入场景建议：',
  '  让设备停在同一个有文字的页面（例如设置页/文档页），不要在跑的过程中切屏；',
  '  两次对比（改前/改后）用同一设备、同一 Release 包、同一页面、同一 --iterations。',
  '',
  '退出码：0=成功；2=设备未连接 / MCP 不可达 / 设备侧探针失败；1=探针自身异常。',
  '',
  '⚠ 提醒：四段之和 ≠ 端到端。授权、授权后首帧预热、OCR 会话创建、引擎调度、MCP 往返都没有计入',
  '  A~D；端到端请看 endToEnd（overhead 即两者差额）。',
].join('\n');

let currentOptions = null;

function parseArgs(argv) {
  const options = {
    device: DEFAULT_DEVICE,
    engine: DEFAULT_ENGINE,
    iterations: DEFAULT_ITERATIONS,
    json: false,
    help: false,
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = String(argv[i]);
    const eq = arg.indexOf('=');
    const name = eq > 0 ? arg.slice(0, eq) : arg;
    const inlineValue = eq > 0 ? arg.slice(eq + 1) : null;
    const takeValue = () => {
      if (inlineValue !== null) {
        if (inlineValue === '') throw new ProbeError(name + ' 需要一个值', 'ARGUMENT_ERROR');
        return inlineValue;
      }
      const next = argv[i + 1];
      if (next === undefined || String(next).startsWith('--')) {
        throw new ProbeError(name + ' 需要一个值', 'ARGUMENT_ERROR');
      }
      i += 1;
      return String(next);
    };
    switch (name) {
      case '-h':
      case '--help':
        options.help = true;
        break;
      case '--json':
        options.json = true;
        break;
      case '--device':
        options.device = takeValue();
        break;
      case '--engine':
        options.engine = takeValue().toLowerCase();
        break;
      case '--iterations':
        options.iterations = takeValue();
        break;
      default:
        throw new ProbeError('未知参数：' + arg + '（用 --help 看用法）', 'ARGUMENT_ERROR');
    }
  }
  if (options.help) return options;
  options.device = String(options.device).trim();
  if (!options.device) throw new ProbeError('--device 不能为空', 'ARGUMENT_ERROR');
  if (ENGINES.indexOf(options.engine) < 0) {
    throw new ProbeError('--engine 必须是 ' + ENGINES.join(' / ') + '（收到 ' + options.engine + '）', 'ARGUMENT_ERROR');
  }
  const iterations = Number(options.iterations);
  if (!Number.isInteger(iterations) || iterations < 1 || iterations > MAX_ITERATIONS) {
    throw new ProbeError('--iterations 必须是 1..' + MAX_ITERATIONS + ' 的整数（收到 ' + options.iterations + '）', 'ARGUMENT_ERROR');
  }
  options.iterations = iterations;
  return options;
}

/* ------------------------------------------------------------------ adb 预检 */

function checkAdbDevice(serial) {
  try {
    const out = execFileSync('adb', ['-s', serial, 'get-state'], {
      encoding: 'utf8', timeout: 15000, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'],
    });
    return { adbAvailable: true, state: String(out || '').trim() || 'unknown' };
  } catch (error) {
    if (error && error.code === 'ENOENT') {
      return { adbAvailable: false, state: 'adb-not-found' };
    }
    const parts = [];
    if (error && error.stdout) parts.push(String(error.stdout));
    if (error && error.stderr) parts.push(String(error.stderr));
    if (error && error.message) parts.push(String(error.message));
    const text = parts.join('\n').trim();
    const state = text.split(/\r?\n/).map((line) => line.trim()).filter(Boolean).pop() || 'unknown';
    return { adbAvailable: true, state, raw: text.slice(0, 400) };
  }
}

function listAdbDevices() {
  try {
    return String(execFileSync('adb', ['devices'], {
      encoding: 'utf8', timeout: 15000, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'],
    }) || '').trim();
  } catch (error) {
    return '';
  }
}

function forwardHint(serial) {
  return 'adb -s ' + serial + ' forward tcp:18768 tcp:8765';
}

/* ------------------------------------------------------------------ MCP 客户端（node:http 直连，与 check-engine-parity.mjs 同形） */

let nextRpcId = 1;

function rpcRequest(method, params, timeoutMs) {
  const payload = { jsonrpc: '2.0', id: nextRpcId++, method: method, params: params || {} };
  const body = Buffer.from(JSON.stringify(payload), 'utf8');
  return new Promise((resolve, reject) => {
    const request = http.request({
      host: MCP_HOST,
      port: MCP_PORT,
      path: MCP_PATH,
      method: 'POST',
      headers: {
        'content-type': 'application/json; charset=utf-8',
        accept: 'application/json, text/event-stream',
        'content-length': body.length,
      },
      timeout: timeoutMs,
    }, (response) => {
      let raw = '';
      response.setEncoding('utf8');
      response.on('data', (chunk) => { raw += chunk; });
      response.on('end', () => resolve({ httpStatus: response.statusCode || 0, raw: raw }));
    });
    request.on('timeout', () => {
      request.destroy(new Error('MCP 请求超时（' + Math.round(timeoutMs / 1000) + 's）'));
    });
    request.on('error', reject);
    request.write(body);
    request.end();
  });
}

function parseMcpBody(raw) {
  const text = String(raw || '').trim();
  if (!text) throw new Error('空响应');
  if (text.charAt(0) === '{') return JSON.parse(text);
  const dataLines = text.split(/\r?\n/)
    .filter((line) => line.indexOf('data:') === 0)
    .map((line) => line.slice(5).trim())
    .filter(Boolean);
  if (!dataLines.length) throw new Error('既不是 JSON 也不是 SSE data');
  return JSON.parse(dataLines[dataLines.length - 1]);
}

async function mcpCall(method, params, timeoutMs) {
  let response;
  try {
    response = await rpcRequest(method, params, timeoutMs);
  } catch (error) {
    throw error;
  }
  if (response.httpStatus < 200 || response.httpStatus >= 300) {
    throw new ProbeError('MCP 返回 HTTP ' + response.httpStatus + '：' + String(response.raw || '').slice(0, 300), 'MCP_UNAVAILABLE');
  }
  let parsed;
  try {
    parsed = parseMcpBody(response.raw);
  } catch (error) {
    throw new ProbeError('MCP 响应无法解析（' + error.message + '）：' + String(response.raw || '').slice(0, 300), 'MCP_UNAVAILABLE');
  }
  if (parsed.error) {
    throw new ProbeError('MCP JSON-RPC 错误 ' + (parsed.error.code || '?') + '：' + (parsed.error.message || '未知'), 'MCP_UNAVAILABLE');
  }
  return parsed.result;
}

function mcpUnavailableMessage(serial, error) {
  const detail = error && error.code
    ? error.code + ' ' + error.message
    : String((error && error.message) || error || '未知错误');
  return 'MCP 不可达：' + MCP_URL + '（' + detail + '）';
}

async function initializeMcp(serial) {
  try {
    return await mcpCall('initialize', {
      protocolVersion: '2025-06-18',
      capabilities: {},
      clientInfo: { name: 'probe-recognition-timing', version: '1' },
    }, 10000);
  } catch (error) {
    const details = [
      '请确认 ① 设备 ' + serial + ' 已连接；② 已执行 ' + forwardHint(serial) + '；③ 设备上 AI.js Pro 的 MCP 服务已启动（默认设备端口 8765）。',
    ];
    if (error instanceof ProbeError) {
      throw new ProbeError('MCP 探测失败：' + error.message, error.code, details);
    }
    throw new ProbeError(mcpUnavailableMessage(serial, error), 'MCP_UNAVAILABLE', details);
  }
}

async function callTool(name, args, timeoutMs) {
  const result = await mcpCall('tools/call', { name: name, arguments: args || {} }, timeoutMs);
  const content = Array.isArray(result && result.content) ? result.content : [];
  const text = content.length && content[0] ? String(content[0].text || '') : '';
  let body = null;
  try { body = JSON.parse(text); } catch (error) { body = null; }
  return { result: result, text: text, body: body, isError: !!(result && result.isError === true) };
}

function toolErrorText(toolCall) {
  const body = toolCall.body;
  if (body && body.error && typeof body.error === 'object' && body.error.message) return String(body.error.message);
  if (body && typeof body.error === 'string') return body.error;
  if (body && body.message) return String(body.message);
  return String(toolCall.text || '').slice(0, 600);
}

async function stopBestEffort(executionId) {
  if (!executionId) return false;
  try {
    await mcpCall('tools/call', { name: 'stop_script', arguments: { executionId: executionId } }, 15000);
    return true;
  } catch (error) {
    return false;
  }
}

/* ------------------------------------------------------------------ 设备侧测量脚本 */

// 注意：这段源码要同时能被 Rhino / QuickJS / Node24 解析并运行：
//   · 只用 ES5 语法（var / function / try-catch），不写 let/const/箭头函数/template literal；
//   · C 段 detect 可能同步返回数组（QuickJS/Rhino），也可能返回 Promise（Node24），
//     统一用「thenable 探测 + 回调续跑」的状态机，三种引擎共用同一份测量逻辑；
//   · 结果通过 console.log 打一行 JSON 标记回传（run_script 的 result 字段只保留 4096 字符，
//     日志条目单条上限 16KB，默认 5 轮的完整报告约 2KB，走日志更稳）。
const DEVICE_TEMPLATE = `(function () {
  'use strict';

  // 由 tools/probe-recognition-timing.mjs 生成；四段：A 取帧 / B 转换 / C 识别 / D 解析。
  var CONFIG = __CONFIG__;
  var MARK_OK = 'AIJS_RECOG_TIMING_OK ';
  var MARK_ERR = 'AIJS_RECOG_TIMING_ERR ';

  function makeClock() {
    // performance.now：QuickJS 原生挂载（quickjs_jni.cpp:5432）、Node24 自带；单位 ms，亚毫秒精度。
    try {
      if (typeof performance !== 'undefined' && performance && typeof performance.now === 'function') {
        return {
          source: 'performance.now', resolutionUs: 1,
          nowUs: function () { return Math.round(performance.now() * 1000); }
        };
      }
    } catch (ignorePerformance) {}
    // Rhino：java.lang.System.nanoTime()，纳秒。
    try {
      if (typeof java !== 'undefined' && java && java.lang && java.lang.System
          && typeof java.lang.System.nanoTime === 'function') {
        return {
          source: 'java.lang.System.nanoTime', resolutionUs: 1,
          nowUs: function () { return Math.round(Number(java.lang.System.nanoTime()) / 1000); }
        };
      }
    } catch (ignoreJava) {}
    try {
      if (typeof Packages !== 'undefined' && Packages && Packages.java && Packages.java.lang
          && Packages.java.lang.System) {
        return {
          source: 'Packages.java.lang.System.nanoTime', resolutionUs: 1,
          nowUs: function () { return Math.round(Number(Packages.java.lang.System.nanoTime()) / 1000); }
        };
      }
    } catch (ignorePackages) {}
    // 兜底：毫秒时钟（亚毫秒分段不可分辨，会在 warnings 里明说）。
    return { source: 'Date.now', resolutionUs: 1000, nowUs: function () { return Date.now() * 1000; } };
  }

  var clock = makeClock();
  var state = { session: null, lastTexts: [] };
  var report = {
    schema: 'aijs-recog-timing-device/1',
    ok: false,
    engine: CONFIG.engine,
    iterationsRequested: CONFIG.iterations,
    ocrBackend: CONFIG.ocrBackend,
    ocrMax: CONFIG.ocrMax,
    clock: { source: clock.source, resolutionUs: clock.resolutionUs },
    captureMode: null,
    ocrProvider: null,
    ocrBackendActual: null,
    device: {},
    screen: null,
    coldStart: {},
    iterations: [],
    textsSample: [],
    warnings: []
  };

  function round3(value) {
    return Math.round(value * 1000) / 1000;
  }

  function elapsedMs(startUs, endUs) {
    return round3((endUs - startUs) / 1000);
  }

  function isThenable(value) {
    return value != null
      && (typeof value === 'object' || typeof value === 'function')
      && typeof value.then === 'function';
  }

  function messageOf(error) {
    if (error == null) return '未知错误';
    if (typeof error === 'string') return error;
    var text = '';
    try { text = String(error.message || error); } catch (ignoreMessage) { text = String(error); }
    return text;
  }

  function hashText(text) {
    // djb2：只用于「同场景两次运行的文字内容是否一致」的快速对照，不用于安全用途。
    var hash = 5381;
    for (var i = 0; i < text.length; i++) {
      hash = ((hash << 5) + hash + text.charCodeAt(i)) | 0;
    }
    return (hash >>> 0).toString(16);
  }

  function reportError(stage, error, details) {
    var payload = { ok: false, stage: stage, message: messageOf(error) };
    if (details) payload.details = details;
    try {
      if (error && error.stack) payload.stack = String(error.stack).slice(0, 1200);
    } catch (ignoreStack) {}
    console.log(MARK_ERR + JSON.stringify(payload));
  }

  function imagesApi() {
    try {
      if (typeof images !== 'undefined' && images) return images;
    } catch (ignoreImages) {}
    return null;
  }

  function deviceSummary() {
    var out = {};
    try {
      if (typeof device !== 'undefined' && device) {
        if (device.model != null) out.model = String(device.model);
        if (device.brand != null) out.brand = String(device.brand);
        if (device.sdkInt != null) out.sdkInt = Number(device.sdkInt);
      }
    } catch (ignoreDevice) {}
    return out;
  }

  /* ---------------- 截图授权 / 取帧 / 尺寸 / 裁剪 / 回收 ---------------- */

  function requestCapture() {
    var api = imagesApi();
    if (CONFIG.engine === 'nodejs') {
      // Node24：images.requestScreenCapture 同步返回 boolean（prelude 投影通道，首次需在设备上允许）。
      if (!api || typeof api.requestScreenCapture !== 'function') {
        throw new Error('Node24 缺少 images.requestScreenCapture');
      }
      var grantedByProjection = api.requestScreenCapture({});
      if (grantedByProjection !== true) {
        throw new Error('屏幕截图授权被拒绝（Node24 投影通道需要在设备上点「允许」）');
      }
      return 'projection';
    }
    // QuickJS/Rhino：优先无障碍截图通道（不弹投影授权框），失败再退回投影通道。
    var accessibilityError = null;
    if (api && typeof api.requestScreenCapture === 'function') {
      try {
        if (api.requestScreenCapture({ mode: 'accessibility' }) === true) return 'accessibility';
      } catch (accessError) {
        accessibilityError = accessError;
      }
    }
    var grantedByProjection = false;
    try {
      if (typeof requestScreenCapture === 'function') grantedByProjection = requestScreenCapture('portrait');
    } catch (projectionError) {
      throw new Error('屏幕截图授权失败：无障碍通道=' + messageOf(accessibilityError)
        + '；投影通道=' + messageOf(projectionError));
    }
    if (grantedByProjection === true) return 'projection';
    throw new Error('屏幕截图授权失败（无障碍通道未授权，投影通道被拒绝）'
      + (accessibilityError ? '；无障碍错误=' + messageOf(accessibilityError) : ''));
  }

  function captureFrame() {
    var api = imagesApi();
    if (CONFIG.engine === 'nodejs') {
      if (!api || typeof api.captureScreen !== 'function') throw new Error('Node24 缺少 images.captureScreen');
      return api.captureScreen({ fresh: true, timeout: CONFIG.captureTimeoutMs });
    }
    if (CONFIG.engine === 'rhino') {
      if (!api || typeof api.captureScreen !== 'function') throw new Error('Rhino 缺少 images.captureScreen');
      try {
        // Images.captureScreen(boolean fresh, long timeoutMillis)：fresh 避免拿到宿主缓存的旧帧。
        return api.captureScreen(true, CONFIG.captureTimeoutMs);
      } catch (freshError) {
        return api.captureScreen();
      }
    }
    // QuickJS：全局 captureScreen(options)（quickjs_jni.cpp:5818），fresh=true 保证是真取帧。
    var options = { mode: 'full', fresh: true, timeout: CONFIG.captureTimeoutMs };
    if (typeof captureScreen === 'function') return captureScreen(options);
    if (api && typeof api.captureScreen === 'function') return api.captureScreen(options);
    throw new Error('缺少 captureScreen / images.captureScreen');
  }

  function sizeOf(image) {
    var api = imagesApi();
    if (api && typeof api.sizeOf === 'function') {
      var size = api.sizeOf(image);
      if (size && Number(size.width) > 0 && Number(size.height) > 0) {
        return { width: Number(size.width), height: Number(size.height) };
      }
    }
    if (image && typeof image.getWidth === 'function') {
      return { width: Number(image.getWidth()), height: Number(image.getHeight()) };
    }
    if (image && image.width != null && image.pixelWidth == null) {
      return { width: Number(image.width), height: Number(image.height) };
    }
    if (image && image.pixelWidth != null) {
      // QuickJS NativeFrame：逻辑尺寸在 width/height，像素尺寸在 pixelWidth/pixelHeight；
      // 用逻辑尺寸送 OCR（detect 内部按 region 语义处理）。
      return { width: Number(image.width), height: Number(image.height) };
    }
    throw new Error('无法获取截图尺寸（没有 images.sizeOf / getWidth / width）');
  }

  function clipFrame(image, size) {
    var api = imagesApi();
    if (!api || typeof api.clip !== 'function') throw new Error('缺少 images.clip');
    // B 段：整帧裁/复制成可识别格式（QuickJS native clip / Rhino Bitmap 拷贝 / Node24 宿主 clip）。
    // 这也是实际识别链路的「跨边界拷贝」成本；需要局部区域时可在此基础上改 region。
    return api.clip(image, 0, 0, size.width, size.height);
  }

  function releaseImage(image) {
    if (!image) return;
    try {
      if (typeof image.recycle === 'function') { image.recycle(); return; }
      var api = imagesApi();
      if (api && typeof api.recycle === 'function') api.recycle(image);
    } catch (ignoreRelease) {}
  }

  /* ---------------- OCR 会话（组件入口） ---------------- */

  function backendOf(session) {
    try {
      if (session && session.backend != null) return String(session.backend);
    } catch (ignoreBackend) {}
    return CONFIG.ocrBackend;
  }

  function createOcrSession() {
    // 1) $ocr：三引擎共用入口（QuickJS 原生为 quickjs_jni.cpp:6558，Rhino 为 modules/__ocr__.js:149）。
    try {
      if (typeof $ocr !== 'undefined' && $ocr && typeof $ocr.create === 'function') {
        var session = $ocr.create({ backend: CONFIG.ocrBackend });
        return { session: session, provider: '$ocr.create', backend: backendOf(session) };
      }
    } catch (ocrError) {
      throw new Error('$ocr.create 失败：' + messageOf(ocrError));
    }
    var diagnostics = [];
    // 2) plugins.load：文件形态组件 id 是 'ocr'（modules/__plugins__.js:107 / qjs-plugins.js:67），
    //    APK 插件包名是 'com.jdkshen.ocr.plugin'（plugins/ocr-plugin/.../Registry.java:43）。
    //    注意 APK 插件的 assets/scripts/index.js 里没有 create/detect，只有文件形态的 'ocr' 会返回
    //    {create/createOCR} 包装；所以这里按「谁真的给出 create 用谁」逐个试。
    if (CONFIG.engine !== 'nodejs') {
      var pluginsApi = null;
      try {
        if (typeof $plugins !== 'undefined' && $plugins && typeof $plugins.load === 'function') {
          pluginsApi = $plugins;
        } else if (typeof plugins !== 'undefined' && plugins && typeof plugins.load === 'function') {
          pluginsApi = plugins;
        }
      } catch (ignorePlugins) {
        pluginsApi = null;
      }
      if (pluginsApi) {
        var candidates = ['ocr', 'com.jdkshen.ocr.plugin', 'org.autojs.autojspro.plugin.ocr'];
        for (var i = 0; i < candidates.length; i++) {
          try {
            var loaded = pluginsApi.load(candidates[i]);
            if (isThenable(loaded) || loaded == null) {
              diagnostics.push('plugins.load("' + candidates[i] + '") 未给出同步入口');
              continue;
            }
            var pluginSession = null;
            if (typeof loaded.create === 'function') {
              pluginSession = loaded.create({ backend: CONFIG.ocrBackend });
            } else if (typeof loaded.createOCR === 'function') {
              pluginSession = loaded.createOCR({ backend: CONFIG.ocrBackend });
            }
            if (pluginSession != null) {
              return {
                session: pluginSession,
                provider: 'plugins.load("' + candidates[i] + '").create',
                backend: backendOf(pluginSession)
              };
            }
            diagnostics.push('plugins.load("' + candidates[i] + '") 没有 create/createOCR');
          } catch (pluginError) {
            diagnostics.push('plugins.load("' + candidates[i] + '") 失败：' + messageOf(pluginError));
          }
        }
      }
    }
    // 3) Node24：require('ocr')（assets/node24/modules/ocr.js:314 createOCR / :435 detect），
    //    plugins.js:228 对组件 id=ocr 的加载最终也是转到这里。
    if (typeof require === 'function') {
      try {
        var ocrModule = require('ocr');
        if (ocrModule && typeof ocrModule.createOCR === 'function') {
          return {
            session: ocrModule.createOCR({ backend: CONFIG.ocrBackend }),
            provider: 'require("ocr").createOCR',
            backend: CONFIG.ocrBackend
          };
        }
        diagnostics.push('require("ocr") 没有 createOCR');
      } catch (requireError) {
        diagnostics.push('require("ocr") 失败：' + messageOf(requireError));
      }
    }
    throw new Error('OCR 不可用：没有 $ocr.create，plugins.load 没有给出可用会话，require("ocr") 也不可用。'
      + '请先在组件页安装/修复 OCR 组件。诊断：' + (diagnostics.length ? diagnostics.join('；') : '无'));
  }

  /* ---------------- 四段计时主流程 ---------------- */

  function start() {
    var authStart = clock.nowUs();
    try {
      report.captureMode = requestCapture();
    } catch (authError) {
      reportError('capture-auth', authError, {
        hint: '先给 AI.js Pro 授权截图（无障碍截图通道或投影通道），并确认无障碍服务已开启'
      });
      return;
    }
    report.coldStart.captureAuthMs = elapsedMs(authStart, clock.nowUs());

    // 授权后的第一帧在部分设备上是整幅黑帧（samples/象棋自动走棋/src/runtime/aijs-adapter.js:331）。
    // 这一帧只做预热，不计入 A 段，其耗时单列在 coldStart.captureWarmupMs。
    var warmupStart = clock.nowUs();
    try {
      var warmupFrame = captureFrame();
      try { report.screen = sizeOf(warmupFrame); } catch (ignoreWarmupSize) {}
      releaseImage(warmupFrame);
    } catch (warmupError) {
      reportError('capture-warmup', warmupError, {
        hint: '授权后首帧预热失败：截图通道刚建立时可能还没出图；请确认设备亮屏且无障碍/投影通道可用'
      });
      return;
    }
    report.coldStart.captureWarmupMs = elapsedMs(warmupStart, clock.nowUs());
    report.device = deviceSummary();

    var createStart = clock.nowUs();
    var created;
    try {
      created = createOcrSession();
    } catch (createError) {
      reportError('ocr-create', createError, {
        hint: '确认组件页 OCR 组件已安装且版本可用；$ocr 不存在时 QuickJS/Rhino 会退回 plugins.load("ocr") / require("ocr")'
      });
      return;
    }
    if (isThenable(created.session)) {
      created.session.then(function (session) {
        created.session = session;
        onOcrReady(created, createStart);
      }, function (createError) {
        reportError('ocr-create', createError, { hint: 'OCR 会话创建失败（组件/模型未就绪）' });
      });
      return;
    }
    onOcrReady(created, createStart);
  }

  function onOcrReady(created, createStart) {
    state.session = created.session;
    report.ocrProvider = created.provider;
    report.ocrBackendActual = created.backend || CONFIG.ocrBackend;
    report.coldStart.ocrCreateMs = elapsedMs(createStart, clock.nowUs());
    nextIteration(0);
  }

  function nextIteration(index) {
    if (index >= CONFIG.iterations) { finish(); return; }
    var iterationStart = clock.nowUs();
    var record = { index: index };
    var frame = null;
    var roi = null;

    // A 取帧
    var captureStart = clock.nowUs();
    try {
      frame = captureFrame();
    } catch (captureError) {
      reportError('capture', captureError, { iteration: index });
      return;
    }
    record.captureMs = elapsedMs(captureStart, clock.nowUs());

    // B 图像转换/复制（裁剪成 OCR 可识别格式）
    var convertStart = clock.nowUs();
    try {
      var size = sizeOf(frame);
      if (!report.screen) report.screen = size;
      roi = clipFrame(frame, size);
    } catch (convertError) {
      releaseImage(frame);
      reportError('convert', convertError, { iteration: index });
      return;
    }
    record.convertMs = elapsedMs(convertStart, clock.nowUs());

    // C 原生识别（同步数组或 Promise 都走同一条续跑路径）
    var recognizeStart = clock.nowUs();
    var detected;
    try {
      detected = state.session.detect(roi, { max: CONFIG.ocrMax, detectRotation: false });
    } catch (detectError) {
      releaseImage(roi);
      releaseImage(frame);
      reportError('recognize', detectError, { iteration: index });
      return;
    }
    if (isThenable(detected)) {
      detected.then(function (results) {
        afterRecognize(index, iterationStart, record, frame, roi, recognizeStart, results);
      }, function (detectError) {
        releaseImage(roi);
        releaseImage(frame);
        reportError('recognize', detectError, { iteration: index });
      });
      return;
    }
    afterRecognize(index, iterationStart, record, frame, roi, recognizeStart, detected);
  }

  function afterRecognize(index, iterationStart, record, frame, roi, recognizeStart, results) {
    record.recognizeMs = elapsedMs(recognizeStart, clock.nowUs());

    // D 结果回传/解析：JSON 序列化 + 提取文字条数/字符数
    var parseStart = clock.nowUs();
    var texts = [];
    try {
      record.payloadChars = JSON.stringify(results).length;
      if (results != null && typeof results.length === 'number') {
        for (var i = 0; i < results.length; i++) {
          var item = results[i];
          texts.push(item != null && item.text != null ? String(item.text) : '');
        }
      }
      record.textCount = texts.length;
      record.charCount = texts.join('').length;
      record.textHash = hashText(texts.join(String.fromCharCode(1)));
    } catch (serializeError) {
      releaseImage(roi);
      releaseImage(frame);
      reportError('parse', serializeError, { iteration: index });
      return;
    }
    record.parseMs = elapsedMs(parseStart, clock.nowUs());
    record.totalMs = elapsedMs(iterationStart, clock.nowUs());
    report.iterations.push(record);
    state.lastTexts = texts;
    releaseImage(roi);
    releaseImage(frame);
    nextIteration(index + 1);
  }

  function finish() {
    try {
      if (state.session && typeof state.session.release === 'function') state.session.release();
    } catch (ignoreRelease) {}
    if (report.iterations.length !== CONFIG.iterations) {
      reportError('iterations', new Error('只完成 ' + report.iterations.length + '/' + CONFIG.iterations + ' 轮'),
        { hint: '中途失败时不会输出成功报告；请先解决上面的阶段错误' });
      return;
    }
    if (report.clock.source === 'Date.now') {
      report.warnings.push('设备端只有毫秒时钟（Date.now），亚毫秒分段不可分辨');
    }
    if (report.captureMode === 'projection') {
      report.warnings.push('截图走投影通道：首次可能弹授权框，授权耗时单列在 coldStart.captureAuthMs');
    }
    report.textsSample = state.lastTexts.slice(0, 8);
    report.ok = true;
    console.log(MARK_OK + JSON.stringify(report));
  }

  try {
    start();
  } catch (unexpected) {
    reportError('unexpected', unexpected, null);
  }
})();`;

function buildDeviceSource(iterations) {
  const config = {
    engine: currentOptions.engine,
    iterations: iterations,
    ocrBackend: OCR_BACKEND,
    ocrMax: OCR_MAX,
    captureTimeoutMs: CAPTURE_TIMEOUT_MS,
  };
  return DEVICE_TEMPLATE.replace('__CONFIG__', JSON.stringify(config));
}

/* ------------------------------------------------------------------ 结果解析与统计 */

function collectLogLines(body, fallbackText) {
  const lines = [];
  const seen = new Set();
  const pushLine = (line) => {
    const text = String(line);
    if (seen.has(text)) return;
    seen.add(text);
    lines.push(text);
  };
  const entries = body && Array.isArray(body.logs) ? body.logs : [];
  for (const entry of entries) {
    let content = '';
    if (typeof entry === 'string') content = entry;
    else if (entry && typeof entry.content === 'string') content = entry.content;
    else if (entry && typeof entry.text === 'string') content = entry.text;
    String(content).split(/\r?\n/).forEach(pushLine);
  }
  // runJson(wait=true) 同时给 logs[] 与 logsText；两份内容重复，按行去重避免错误日志重复打印。
  if (body && typeof body.logsText === 'string' && body.logsText) {
    body.logsText.split(/\r?\n/).forEach(pushLine);
  }
  if (!lines.length && fallbackText) {
    String(fallbackText).split(/\r?\n/).forEach(pushLine);
  }
  return lines;
}

function findJsonMarker(lines, marker) {
  for (let i = lines.length - 1; i >= 0; i--) {
    const line = lines[i];
    const at = line.indexOf(marker);
    if (at < 0) continue;
    const jsonText = line.slice(at + marker.length).trim();
    try { return JSON.parse(jsonText); } catch (error) { /* 不是完整标记行，继续往前找 */ }
  }
  return null;
}

function tryParseResultJson(result) {
  if (typeof result !== 'string' || !result) return null;
  const text = result.trim();
  if (text.charAt(0) !== '{') return null;
  try { return JSON.parse(text); } catch (error) { return null; }
}

function round3(value) {
  return typeof value === 'number' && Number.isFinite(value) ? Math.round(value * 1000) / 1000 : null;
}

// p50/p95 用最近秩（nearest-rank）：n 较小时 p95 就是最大值，这是有意的保守口径。
function percentile(sortedValues, percentileValue) {
  if (!sortedValues.length) return null;
  const rank = Math.ceil((percentileValue / 100) * sortedValues.length);
  const index = Math.min(sortedValues.length - 1, Math.max(0, rank - 1));
  return round3(sortedValues[index]);
}

function computeStats(values) {
  const clean = values.filter((value) => typeof value === 'number' && Number.isFinite(value));
  const sorted = clean.slice().sort((left, right) => left - right);
  const sum = clean.reduce((total, value) => total + value, 0);
  return {
    n: clean.length,
    first: clean.length ? round3(clean[0]) : null,
    min: clean.length ? round3(sorted[0]) : null,
    max: clean.length ? round3(sorted[sorted.length - 1]) : null,
    mean: clean.length ? round3(sum / clean.length) : null,
    p50: percentile(sorted, 50),
    p95: percentile(sorted, 95),
    values: clean,
  };
}

function meanOf(values) {
  const clean = values.filter((value) => typeof value === 'number' && Number.isFinite(value));
  if (!clean.length) return null;
  return round3(clean.reduce((total, value) => total + value, 0) / clean.length);
}

/* ------------------------------------------------------------------ 报告输出 */

function padRight(text, width) {
  const value = String(text);
  let actual = 0;
  for (const ch of value) actual += /[\u4e00-\u9fff]/.test(ch) ? 2 : 1;
  return value + ' '.repeat(Math.max(0, width - actual));
}

function formatMs(value) {
  return value == null ? '-' : value.toFixed(1);
}

function buildOutput(deviceReport) {
  const iterations = Array.isArray(deviceReport.iterations) ? deviceReport.iterations : [];
  const statsFor = (field) => computeStats(iterations.map((iteration) => iteration[field]));
  const sumPerIteration = iterations.map((iteration) =>
    (iteration.captureMs || 0) + (iteration.convertMs || 0) + (iteration.recognizeMs || 0) + (iteration.parseMs || 0));
  const overheadPerIteration = iterations.map((iteration, index) => iteration.totalMs - sumPerIteration[index]);
  const endToEndMean = meanOf(iterations.map((iteration) => iteration.totalMs));
  const overheadMean = meanOf(overheadPerIteration);
  const textCounts = iterations.map((iteration) => iteration.textCount);
  const charCounts = iterations.map((iteration) => iteration.charCount);
  const textHashes = iterations.map((iteration) => iteration.textHash);
  return {
    deviceReport: deviceReport,
    ends: {
      endToEndMean: endToEndMean,
      overheadMean: overheadMean,
    },
    stats: {
      A: Object.assign({ key: 'A', name: '取帧' }, statsFor('captureMs')),
      B: Object.assign({ key: 'B', name: '图像转换/复制' }, statsFor('convertMs')),
      C: Object.assign({ key: 'C', name: '原生识别' }, statsFor('recognizeMs')),
      D: Object.assign({ key: 'D', name: '结果回传/解析' }, statsFor('parseMs')),
      E2E: Object.assign({ key: 'E2E', name: '端到端（迭代内）' }, statsFor('totalMs')),
    },
    overhead: {
      meanMs: overheadMean,
      medianMs: computeStats(overheadPerIteration).p50,
      maxMs: computeStats(overheadPerIteration).max,
      ratioOfEndToEnd: endToEndMean && endToEndMean > 0 && overheadMean != null
        ? round3(overheadMean / endToEndMean) : null,
    },
    accuracy: {
      textCounts: textCounts,
      charCounts: charCounts,
      textHashes: textHashes,
      meanTextCount: meanOf(textCounts),
      meanCharCount: meanOf(charCounts),
      sampleTexts: Array.isArray(deviceReport.textsSample) ? deviceReport.textsSample : [],
    },
  };
}

function printHumanOutput(options, adbInfo, serverInfo, deviceReport) {
  const analysis = buildOutput(deviceReport);
  console.log('=== 识别链路分段耗时 ===');
  console.log('设备：' + options.device + '（adb ' + adbInfo.state + '）· 引擎 ' + options.engine
    + ' · 每段 ' + options.iterations + ' 轮');
  if (serverInfo) {
    console.log('MCP：' + (serverInfo.name || 'AI.js Pro MCP')
      + ' ' + (serverInfo.version || '?')
      + (serverInfo.build ? '（build ' + serverInfo.build + '）' : '')
      + (serverInfo.versionCode != null ? ' versionCode=' + serverInfo.versionCode : '')
      + ' @ ' + MCP_URL);
  } else {
    console.log('MCP：' + MCP_URL + '（未返回 serverInfo）');
  }
  const screen = deviceReport.screen || {};
  console.log('屏幕：' + (screen.width || '?') + 'x' + (screen.height || '?')
    + ' · 截图通道 ' + (deviceReport.captureMode || '?')
    + ' · OCR ' + (deviceReport.ocrProvider || '?')
    + '（backend=' + (deviceReport.ocrBackendActual || '?') + ', max=' + (deviceReport.ocrMax || OCR_MAX) + '）');
  if (deviceReport.device && (deviceReport.device.model || deviceReport.device.brand)) {
    console.log('机型：' + [deviceReport.device.brand, deviceReport.device.model].filter(Boolean).join(' ')
      + (deviceReport.device.sdkInt ? '（sdk ' + deviceReport.device.sdkInt + '）' : ''));
  }
  const clock = deviceReport.clock || {};
  console.log('时间源：' + (clock.source || '?') + '（分辨率 ' + (clock.resolutionUs || '?') + 'µs）');
  const coldStart = deviceReport.coldStart || {};
  console.log('冷启动（不计入分段）：授权 ' + formatMs(coldStart.captureAuthMs)
    + 'ms · 授权后首帧预热 ' + formatMs(coldStart.captureWarmupMs)
    + 'ms · OCR 会话创建 ' + formatMs(coldStart.ocrCreateMs) + 'ms');
  console.log('');

  const header = padRight('分段', 20) + padRight('p50', 10) + padRight('p95', 10)
    + padRight('mean', 10) + padRight('冷启动首轮', 12) + padRight('min', 10)
    + padRight('max', 10) + 'n';
  console.log(header);
  for (const key of ['A', 'B', 'C', 'D']) {
    const stats = analysis.stats[key];
    const label = stats.key + ' ' + stats.name;
    console.log(padRight(label, 20)
      + padRight(formatMs(stats.p50), 10)
      + padRight(formatMs(stats.p95), 10)
      + padRight(formatMs(stats.mean), 10)
      + padRight(formatMs(stats.first), 12)
      + padRight(formatMs(stats.min), 10)
      + padRight(formatMs(stats.max), 10)
      + stats.n);
  }
  const e2e = analysis.stats.E2E;
  console.log(padRight('E2E 端到端（迭代内）', 20)
    + padRight(formatMs(e2e.p50), 10)
    + padRight(formatMs(e2e.p95), 10)
    + padRight(formatMs(e2e.mean), 10)
    + padRight(formatMs(e2e.first), 12)
    + padRight(formatMs(e2e.min), 10)
    + padRight(formatMs(e2e.max), 10)
    + e2e.n);
  console.log('');
  console.log('四段之和（每轮均值）：' + formatMs(analysis.ends.endToEndMean != null
    ? round3((analysis.stats.A.mean || 0) + (analysis.stats.B.mean || 0)
      + (analysis.stats.C.mean || 0) + (analysis.stats.D.mean || 0)) : null) + 'ms');
  console.log('未归因（端到端 − 四段和）：中位 ' + formatMs(analysis.overhead.medianMs)
    + 'ms · 均值 ' + formatMs(analysis.overhead.meanMs)
    + 'ms · 最大 ' + formatMs(analysis.overhead.maxMs)
    + 'ms · 占端到端 ' + (analysis.overhead.ratioOfEndToEnd == null
      ? '-' : (analysis.overhead.ratioOfEndToEnd * 100).toFixed(1) + '%'));
  const accuracy = analysis.accuracy;
  console.log('准确率对照：文字条数 [' + accuracy.textCounts.join(', ') + ']'
    + '（均值 ' + formatMs(accuracy.meanTextCount) + '）'
    + ' · 字符数均值 ' + formatMs(accuracy.meanCharCount)
    + ' · 文本哈希 [' + accuracy.textHashes.join(', ') + ']');
  if (accuracy.sampleTexts.length) {
    console.log('样本文字：' + accuracy.sampleTexts.map((text) => String(text).slice(0, 30)).join(' / '));
  }
  for (const warning of deviceReport.warnings || []) console.log('⚠ ' + warning);
  console.log('');
  console.log('⚠ 四段之和 ≠ 端到端：A~D 只覆盖 取帧/转换复制/原生识别/JSON 解析；截图授权、授权后首帧预热、');
  console.log('  OCR 会话创建、引擎调度、MCP 往返都没有计入，差额见「未归因」。对比两次构建时请同时看 endToEnd 的 p95 与准确率。');
}

/* ------------------------------------------------------------------ 主流程 */

async function run(options) {
  // 1) 设备连接预检（adb 只是辅助证据；MCP 是否可达最终以 initialize 为准）
  const adbInfo = checkAdbDevice(options.device);
  if (adbInfo.adbAvailable && adbInfo.state !== 'device') {
    const details = [
      'adb -s ' + options.device + ' get-state 返回：' + adbInfo.state,
      '请先确认 USB/无线调试已连接；MCP 还需要 ' + forwardHint(options.device) + '。',
    ];
    const devices = listAdbDevices();
    if (devices) details.push('当前 adb devices：', ...devices.split(/\r?\n/).map((line) => '  ' + line));
    throw new ProbeError('设备 ' + options.device + ' 未连接', 'DEVICE_OFFLINE', details);
  }
  const warnings = [];
  if (!adbInfo.adbAvailable) {
    warnings.push('未找到 adb，无法校验 --device ' + options.device + ' 的连接状态；直接尝试 MCP（MCP 经 adb forward 映射）');
  }

  // 2) MCP initialize：既做连通性检查，又拿服务端 build（输出里可对照 Release 包）
  const initializeResult = await initializeMcp(options.device);
  const serverInfo = initializeResult && initializeResult.serverInfo ? initializeResult.serverInfo : null;

  // 3) 设备侧探针（run_script wait=true）
  const timeoutSeconds = Math.min(600, Math.max(60, 60 + options.iterations * 30));
  const source = buildDeviceSource(options.iterations);
  let toolCall;
  try {
    toolCall = await callTool('run_script', {
      engine: options.engine,
      source: source,
      wait: true,
      timeoutSeconds: timeoutSeconds,
    }, (timeoutSeconds + 20) * 1000);
  } catch (error) {
    if (error instanceof ProbeError) throw error;
    throw new ProbeError(mcpUnavailableMessage(options.device, error), 'MCP_UNAVAILABLE', [
      '请确认设备上 MCP 服务仍在监听，且 ' + forwardHint(options.device) + ' 未被别的设备占用。',
    ]);
  }

  const body = toolCall.body || {};
  const lines = collectLogLines(body, toolCall.text);
  const successMarker = findJsonMarker(lines, MARK_OK);
  const errorMarker = findJsonMarker(lines, MARK_ERR);
  const resultJson = tryParseResultJson(body.result);
  const deviceReport = successMarker || (resultJson && resultJson.ok === true ? resultJson : null);

  if (body.timedOut === true) {
    const stopped = await stopBestEffort(body.executionId);
    throw new ProbeError(
      '设备侧脚本等待超时（timeoutSeconds=' + timeoutSeconds + '，executionId=' + (body.executionId || '?') + '）',
      'DEVICE_PROBE_TIMEOUT',
      [
        '脚本可能还在设备上运行：' + (stopped ? '已请求 stop_script 停止' : 'stop_script 请求失败，请手动 stop_script'),
        '常见原因：截图授权弹窗没人点、OCR 会话创建卡住（检查组件/模型）、或 --iterations 太大导致整体超时。',
      ]
    );
  }

  if (body.status !== 'SUCCEEDED') {
    const errorDetails = [];
    if (errorMarker) {
      errorDetails.push('阶段：' + (errorMarker.stage || '?'));
      errorDetails.push('设备侧错误：' + (errorMarker.message || '?'));
      if (errorMarker.details) errorDetails.push('详情：' + JSON.stringify(errorMarker.details));
    }
    if (body.error && typeof body.error === 'object') {
      if (body.error.type) errorDetails.push('引擎错误类型：' + body.error.type);
      if (body.error.message) errorDetails.push('引擎错误信息：' + String(body.error.message).slice(0, 800));
    }
    if (toolCall.isError) errorDetails.push('工具返回：' + toolErrorText(toolCall));
    const tail = lines.filter(Boolean).slice(-8);
    if (tail.length) errorDetails.push('日志末尾：', ...tail.map((line) => '  ' + line.slice(0, 300)));
    throw new ProbeError('设备侧探针失败（status=' + (body.status || 'unknown') + '）', 'DEVICE_PROBE_FAILED', errorDetails);
  }

  if (!deviceReport) {
    const details = [];
    if (errorMarker) {
      details.push('阶段：' + (errorMarker.stage || '?'), '设备侧错误：' + (errorMarker.message || '?'));
      if (errorMarker.details) details.push('详情：' + JSON.stringify(errorMarker.details));
    }
    const tail = lines.filter(Boolean).slice(-8);
    if (tail.length) details.push('日志末尾：', ...tail.map((line) => '  ' + line.slice(0, 300)));
    throw new ProbeError('设备侧脚本没有返回可解析的结果标记（status=' + (body.status || 'unknown') + '）',
      'DEVICE_PROBE_INCOMPLETE', details);
  }

  if (deviceReport.ok !== true) {
    throw new ProbeError('设备侧探针报告失败：' + (deviceReport.message || deviceReport.stage || '未知'),
      'DEVICE_PROBE_FAILED', [JSON.stringify(deviceReport).slice(0, 800)]);
  }

  const iterations = Array.isArray(deviceReport.iterations) ? deviceReport.iterations : [];
  if (iterations.length !== options.iterations) {
    throw new ProbeError('设备侧只返回 ' + iterations.length + '/' + options.iterations + ' 轮结果',
      'DEVICE_PROBE_INCOMPLETE');
  }

  const analysis = buildOutput(deviceReport);
  const output = {
    schema: 'aijs-recog-timing/1',
    generatedAt: new Date().toISOString(),
    ok: true,
    device: {
      serial: options.device,
      adbAvailable: adbInfo.adbAvailable,
      adbState: adbInfo.state,
    },
    mcp: {
      url: MCP_URL,
      serverInfo: serverInfo,
      protocolVersion: initializeResult ? initializeResult.protocolVersion : null,
    },
    config: {
      engine: options.engine,
      iterations: options.iterations,
      ocrBackend: OCR_BACKEND,
      ocrMax: OCR_MAX,
      captureTimeoutMs: CAPTURE_TIMEOUT_MS,
    },
    clock: deviceReport.clock,
    env: {
      captureMode: deviceReport.captureMode,
      ocrProvider: deviceReport.ocrProvider,
      ocrBackendActual: deviceReport.ocrBackendActual,
      screen: deviceReport.screen,
      device: deviceReport.device,
    },
    coldStart: deviceReport.coldStart,
    segments: {
      A: analysis.stats.A,
      B: analysis.stats.B,
      C: analysis.stats.C,
      D: analysis.stats.D,
    },
    endToEnd: analysis.stats.E2E,
    overhead: analysis.overhead,
    accuracy: analysis.accuracy,
    warnings: warnings.concat(Array.isArray(deviceReport.warnings) ? deviceReport.warnings : []),
    notes: [
      '四段之和 ≠ 端到端：A~D 只覆盖 取帧/转换复制/原生识别/JSON 解析；截图授权、授权后首帧预热、OCR 会话创建、引擎调度、MCP 往返都没有计入，差额在 overhead。',
      'p50/p95 使用最近秩（nearest-rank）；n 较小时 p95 等于最大值，请用同一设备、同一 Release 包、同一场景前后对比。',
      'first 是第 1 轮实测值（冷启动参考）；一次性冷启动开销另见 coldStart。',
      '准确率对照看 accuracy.textCounts / textHashes：条数或哈希变了说明识别结果被改坏（同场景才可比）。',
    ],
    deviceReport: deviceReport,
  };

  if (options.json) {
    console.log(JSON.stringify(output, null, 2));
  } else {
    printHumanOutput(options, adbInfo, serverInfo, deviceReport);
  }
  return 0;
}

async function main() {
  currentOptions = parseArgs(process.argv.slice(2));
  if (currentOptions.help) {
    console.log(HELP_TEXT);
    return 0;
  }
  return await run(currentOptions);
}

main().then((code) => {
  process.exit(code || 0);
}).catch((error) => {
  const probeError = error instanceof ProbeError
    ? error
    : new ProbeError('探针自身异常：' + (error && error.stack ? error.stack : String(error)), 'INTERNAL_ERROR');
  const lines = ['✗ [' + probeError.code + '] ' + probeError.message];
  for (const detail of probeError.details || []) lines.push('  ' + detail);
  if (currentOptions && currentOptions.json) {
    console.log(JSON.stringify({
      ok: false,
      code: probeError.code,
      error: probeError.message,
      details: probeError.details || [],
    }, null, 2));
    console.error(lines.join('\n'));
  } else {
    console.error(lines.join('\n'));
  }
  process.exit(probeError.code === 'INTERNAL_ERROR' ? 1 : 2);
});
