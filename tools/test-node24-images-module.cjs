/*
 * Node24 images 模块契约测试（task-139 / 报告 P0-3：Node 侧 images 最小集 + 与 QuickJS 逐点一致）
 *
 * 加载真实 prelude.js + 真实 node24/modules/images.js（按 Node24Prelude 的拼接顺序），
 * 用 mock 宿主只验证 JS 契约；真实像素/找色在 Java 侧
 * modules/engine/src/main/java/org/autojs/source/engine/android/Node24Images.java 执行。
 *
 * 断言的重点是「与 QuickJS 逐点一致」的**契约前提**（不是真实像素对比，那需要真机）：
 *   - 同步语义：findColor/findMultiColors/read/clip/pixel/captureScreen 同步返回，不是 Promise；
 *   - 默认容差 4（QuickJS nativeFindColor/nativeFindMultiColors 与 Rhino defaultColorThreshold 都是 4，
 *     而 Node24 宿主协议默认 0 —— 默认值不一致会直接让命中集合不同）；
 *   - similarity 换算 trunc(255*(1-s)) 与 QuickJS 同式；findMultiColors 不读 similarity；
 *   - threshold clamp 0..255（QuickJS colorThreshold 语义，300 不报错）；
 *   - 请求形状：action/id/color/offsetColors[{offsetX,offsetY,color}]/region/threshold 逐字段；
 *   - 返回值形状：{x,y} + 非枚举 toString()（QuickJS attachPointToString 形状），JSON.stringify 不变；
 *   - pixel 返回 uint32（QuickJS JS_NewUint32），不是 Rhino 的 Color 对象、也不是 Node24 宿主的 int32；
 *   - 截图走 kind:"projection"（request/capture/stop），不支持 QuickJS 的「快速尺寸」时明确报错而非静默忽略；
 *   - pixelBuffer / readPixels / findAllPointsForColor **不注册**（宿主 op 未落地）；
 *   - 宿主错误原样抛出，不伪造成 null。
 *
 * 运行：node tools/test-node24-images-module.cjs
 * 不构建、不装 APK、不连设备。
 */
'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const ROOT = path.resolve(__dirname, '..');
const PRELUDE = path.join(ROOT, 'modules', 'engine', 'src', 'main', 'assets', 'node24', 'prelude.js');
const MODULE = path.join(ROOT, 'modules', 'engine', 'src', 'main', 'assets', 'node24', 'modules', 'images.js');
const SCRIPT_FILE = path.join(ROOT, 'tmp-node24-images-contract', 'src', 'main.js');
const SCRIPT_DIR = path.dirname(SCRIPT_FILE);

const state = {
  calls: [],
  pixel: 0xff123456 | 0,          // 宿主 int32（有符号）；images.pixel 要 >>> 0
  findColor: {x: 1, y: 2},
  findMultiColors: {x: 3, y: 4},
  findMultiColorsAll: [3, 4, 7, 8],
  imageDescriptor: {id: 9001, width: 32, height: 20},
  // id -> 尺寸：sizeOf 请求只带 id，mock 要按 id 回真实尺寸（否则测的就不是转发而是常量）。
  frameDims: new Map([[101, {width: 640, height: 480}], [201, {width: 320, height: 240}],
    [601, {width: 100, height: 80}], [602, {width: 100, height: 80}], [9001, {width: 32, height: 20}]]),
  clipDescriptor: {id: 9002, width: 10, height: 8},
  captureDescriptor: {id: 9100, width: 720, height: 1280},
  granted: true,
  failMessage: null
};

function reply(value) {
  return JSON.stringify({ok: true, value: value === undefined ? null : value});
}
function failure(message) { return JSON.stringify({ok: false, error: message}); }

function mockHost(raw) {
  const request = JSON.parse(raw);
  state.calls.push(request);
  if (state.failMessage) { return failure(state.failMessage); }
  if (request.kind === 'poll') { return reply({events: []}); }
  if (request.kind === 'keepalive') { return reply(true); }
  if (request.kind === 'host') {
    return reply({bridge: 'mock-node24-images', version: 1, projectDir: path.dirname(SCRIPT_DIR)});
  }
  if (request.kind === 'image') {
    switch (request.action) {
      case 'read': return reply(state.imageDescriptor);
      case 'write': return reply(true);
      case 'pixel': return reply(state.pixel);
      case 'clip': return reply(state.clipDescriptor);
      case 'sizeOf': return reply(state.frameDims.get(request.id)
        || {width: state.imageDescriptor.width, height: state.imageDescriptor.height});
      case 'findColor': return reply(state.findColor);
      case 'findMultiColors': return reply(state.findMultiColors);
      case 'findMultiColorsAll': return reply(state.findMultiColorsAll);
      case 'recycle': return reply(true);
      default: return failure('unsupported image action: ' + request.action);
    }
  }
  if (request.kind === 'projection') {
    switch (request.action) {
      case 'request': return reply(state.granted);
      case 'capture': return reply(state.captureDescriptor);
      case 'stop': return reply(true);
      default: return failure('unsupported projection action: ' + request.action);
    }
  }
  return failure('unsupported kind: ' + request.kind);
}

fs.mkdirSync(SCRIPT_DIR, {recursive: true});
globalThis.__ajsProjectDir = path.dirname(SCRIPT_DIR);
globalThis.__ajsScriptFile = SCRIPT_FILE;
globalThis.__autojsHost = mockHost;

// Node24Prelude.wrap 的加载顺序：prelude → （ui.js）→ MODULE_ASSETS…（本模块在 media 之后）
new Function('require', fs.readFileSync(PRELUDE, 'utf8'))(require);
new Function('require', fs.readFileSync(MODULE, 'utf8'))(require);

const images = globalThis.images;
const imageModule = require('image');

function resetCalls() { state.calls.length = 0; }
function calls(kind, action) {
  return state.calls.filter((call) => call.kind === kind && (action == null || call.action === action));
}
function lastCall(kind, action) {
  const list = calls(kind, action);
  return list.length ? list[list.length - 1] : null;
}

function frame(width, height, id) {
  return new images.Image({id: id || 101, width: width || 640, height: height || 480});
}

const tests = [];
function test(name, fn) { tests.push({name, fn}); }

test('findColorEquals/region 允许省略区域或只给起点，沿用 Rhino 默认边界', () => {
  resetCalls();
  const img = frame(640, 480);
  images.findColorEquals(img, '#123456');
  assert.equal(lastCall('image', 'findColor').region, undefined);
  images.findColorEquals(img, '#123456', 10, 20);
  assert.deepEqual(lastCall('image', 'findColor').region, [10, 20, 630, 460]);
  images.findColorInRegion(img, '#123456', 10);
  assert.deepEqual(lastCall('image', 'findColor').region, [10, 0, 630, 480]);
});

test('all/packed 单次宿主调用，默认阈值/上限、负偏移、字符串颜色一致', () => {
  resetCalls();
  const img = frame(640, 480);
  const packed = images.findMultiColorsAllPacked(img, '#abc', [[-2, 3, '#123456']], {region: [4, 5, 20, 30], max: 2});
  assert.deepEqual(packed, [3, 4, 7, 8]);
  let call = lastCall('image', 'findMultiColorsAll');
  assert.equal(call.threshold, 4); assert.equal(call.max, 2);
  assert.deepEqual(call.region, [4, 5, 20, 30]);
  assert.equal(call.color >>> 0, 0xffaabbcc);
  assert.deepEqual(call.offsetColors, [{offsetX: -2, offsetY: 3, color: 0xff123456 | 0}]);
  assert.equal(calls('image', 'findMultiColorsAll').length, 1);
  const points = images.findMultiColorsAll(img, '#abc', []);
  assert.deepEqual(points, [{x: 3, y: 4}, {x: 7, y: 8}]);
  assert.equal(points[0].toString(), '{3.0, 4.0}');
  call = lastCall('image', 'findMultiColorsAll');
  assert.equal(call.max, 20000); assert.deepEqual(call.offsetColors, []);
  for (const max of [0, -1, 1.5, 1000001, NaN]) {
    assert.throws(() => images.findMultiColorsAll(img, '#abc', [], {max}), /max/);
  }
});

// ---------------------------------------------------------------------------
// 1. 注册与入口
// ---------------------------------------------------------------------------
test('注册：globalThis.images / require(images) / $autojs.images 是同一个对象', () => {
  assert.equal(typeof images, 'object', 'globalThis.images 必须是对象');
  assert.equal(require('images'), images, 'require("images") 必须返回同一对象');
  assert.equal(globalThis.$autojs.images, images, '$autojs.images 必须同一对象');
  // 与 Node24 原生异步面（image 模块）并存，互不覆盖
  assert.equal(typeof imageModule.findColorSync, 'function', 'image 模块（宿主协议面）必须仍在');
  assert.notEqual(images.findColor, imageModule.findColor, 'images.findColor 是同步面，不是 image.findColor(Promise)');
});

test('最小集成员都是函数（P0-3 验收：typeof images.findMultiColors === "function"）', () => {
  const required = ['read', 'captureScreen', 'clip', 'pixel', 'findColor', 'findMultiColors'];
  for (const name of required) {
    assert.equal(typeof images[name], 'function', 'images.' + name + ' 必须是函数');
  }
  // 配套入口（截图授权 / 写图 / 尺寸 / 回收）
  for (const name of ['requestScreenCapture', 'stopScreenCapture', 'readImage', 'write', 'save',
    'sizeOf', 'recycle', 'findColorInRegion', 'findColorEquals', 'Image']) {
    assert.equal(typeof images[name], 'function', 'images.' + name + ' 必须是函数');
  }
});

test('Rhino/QuickJS 的全局快捷函数也在（captureScreen/findColor/findMultiColors/...）', () => {
  assert.equal(globalThis.captureScreen, images.captureScreen);
  assert.equal(globalThis.requestScreenCapture, images.requestScreenCapture);
  assert.equal(globalThis.findColor, images.findColor);
  assert.equal(globalThis.findMultiColors, images.findMultiColors);
  assert.equal(globalThis.findColorInRegion, images.findColorInRegion);
  assert.equal(globalThis.findColorEquals, images.findColorEquals);
});

// ---------------------------------------------------------------------------
// 2. findMultiColors
// ---------------------------------------------------------------------------
test('findMultiColors 默认 threshold=4、同步返回、请求形状逐字段正确', () => {
  resetCalls();
  const image = frame();
  const result = images.findMultiColors(image, '#123456', [[2, 0, '#123457'], [0, 2, '#123458']]);
  assert.equal(result instanceof Promise, false, 'findMultiColors 必须同步返回（Auto.js/QuickJS 语义）');
  assert.deepEqual({x: result.x, y: result.y}, {x: 3, y: 4});

  const request = lastCall('image', 'findMultiColors');
  assert.ok(request, '必须发出 image/findMultiColors 请求');
  assert.equal(request.id, 101);
  assert.equal(request.threshold, 4, '默认容差必须是 4（与 QuickJS/Rhino 一致，不是 Node24 宿主的 0）');
  // prelude 的 colorToInt 给的是 int32（Java parseColor 同样接受 signed int32，位相同）；
  // 与 QuickJS parseColor 的 uint32 只是表示形式不同，按位比较即可。
  assert.equal(request.color >>> 0, 0xFF123456, '#RRGGBB 必须解析成不透明 ARGB（位一致）');
  assert.deepEqual(request.offsetColors.map((item) => (
    {offsetX: item.offsetX, offsetY: item.offsetY, color: item.color >>> 0}
  )), [
    {offsetX: 2, offsetY: 0, color: 0xFF123457},
    {offsetX: 0, offsetY: 2, color: 0xFF123458}
  ]);
  assert.equal(Object.prototype.hasOwnProperty.call(request, 'region'), false,
    '未给 region 时不能凭空发 region（宿主按整图搜索，与 QuickJS 默认全帧一致）');
});

test('findMultiColors：显式 threshold/region、{offsetX,offsetY,color} 形状、负偏移', () => {
  resetCalls();
  const image = frame(200, 100);
  images.findMultiColors(image, 0xff000000, [{offsetX: -3, offsetY: -4, color: 0x11223344}],
    {threshold: 12, region: [10, 20, 30, 40]});
  const request = lastCall('image', 'findMultiColors');
  assert.equal(request.threshold, 12);
  assert.deepEqual(request.region, [10, 20, 30, 40]);
  assert.deepEqual(request.offsetColors.map((item) => (
    {offsetX: item.offsetX, offsetY: item.offsetY, color: item.color >>> 0}
  )), [{offsetX: -3, offsetY: -4, color: 0x11223344}]);
});

test('findMultiColors 不读 similarity（Rhino/QuickJS 的 findMultiColors 都不读）', () => {
  resetCalls();
  images.findMultiColors(frame(), '#000000', [[1, 1, '#010101']], {similarity: 0.9});
  assert.equal(lastCall('image', 'findMultiColors').threshold, 4,
    'findMultiColors 的 similarity 必须被忽略，容差仍是默认 4');
});

test('findMultiColors 空 paths 退化成「只比首色」（QuickJS 允许空偏移表）', () => {
  resetCalls();
  const result = images.findMultiColors(frame(), '#123456', []);
  assert.deepEqual({x: result.x, y: result.y}, {x: 1, y: 2});
  assert.equal(calls('image', 'findMultiColors').length, 0, '空偏移表不能发给宿主（宿主会拒绝）');
  const request = lastCall('image', 'findColor');
  assert.ok(request, '空偏移表应改发 findColor');
  assert.equal(request.threshold, 4);
  assert.equal(request.color >>> 0, 0xFF123456);
});

test('findMultiColors 未命中返回 null（不是 undefined、不是伪造坐标）', () => {
  state.findMultiColors = null;
  try {
    assert.equal(images.findMultiColors(frame(), '#123456', [[1, 1, '#123457']]), null);
  } finally {
    state.findMultiColors = {x: 3, y: 4};
  }
});

// ---------------------------------------------------------------------------
// 3. findColor
// ---------------------------------------------------------------------------
test('findColor 默认 threshold=4、同步、返回 {x,y}', () => {
  resetCalls();
  const result = images.findColor(frame(320, 240, 201), '#009688');
  assert.equal(result instanceof Promise, false, 'findColor 必须同步返回');
  assert.deepEqual({x: result.x, y: result.y}, {x: 1, y: 2});
  const request = lastCall('image', 'findColor');
  assert.equal(request.id, 201);
  assert.equal(request.threshold, 4);
  assert.equal(request.color >>> 0, 0xFF009688);
  assert.equal(Object.prototype.hasOwnProperty.call(request, 'region'), false);
});

test('findColor similarity 换算 trunc(255*(1-s))：0.9 -> 25、0.5 -> 127', () => {
  resetCalls();
  images.findColor(frame(), '#000000', {similarity: 0.9});
  assert.equal(lastCall('image', 'findColor').threshold, 25);
  resetCalls();
  images.findColor(frame(), '#000000', {similarity: 0.5});
  assert.equal(lastCall('image', 'findColor').threshold, 127);
  resetCalls();
  images.findColor(frame(), '#000000', {similarity: 1});
  assert.equal(lastCall('image', 'findColor').threshold, 0);
});

test('threshold clamp 0..255（QuickJS colorThreshold 语义），数字第三参按 threshold', () => {
  resetCalls();
  images.findColor(frame(), '#000000', {threshold: 300});
  assert.equal(lastCall('image', 'findColor').threshold, 255);
  resetCalls();
  images.findColor(frame(), '#000000', {threshold: -5});
  assert.equal(lastCall('image', 'findColor').threshold, 0);
  resetCalls();
  images.findColor(frame(), '#000000', 7);
  assert.equal(lastCall('image', 'findColor').threshold, 7);
});

test('findColor region 原样下发；越界 region 在 JS 侧抛 RangeError 且不发宿主', () => {
  resetCalls();
  images.findColor(frame(100, 80, 601), '#000000', {region: [10, 20, 30, 40]});
  assert.deepEqual(lastCall('image', 'findColor').region, [10, 20, 30, 40]);

  resetCalls();
  assert.throws(() => images.findColor(frame(100, 80, 602), '#000000', {region: [90, 10, 20, 20]}),
    RangeError);
  assert.equal(calls('image', 'findColor').length, 0, '本地校验失败时不能发宿主');
});

test('findColorEquals / findColorInRegion 与 Rhino/QuickJS 同义', () => {
  resetCalls();
  images.findColorEquals(frame(), '#000000', 1, 2, 3, 4);
  let request = lastCall('image', 'findColor');
  assert.equal(request.threshold, 0, 'findColorEquals 是容差 0');
  assert.deepEqual(request.region, [1, 2, 3, 4]);

  resetCalls();
  images.findColorInRegion(frame(), '#000000', 5, 6, 7, 8);
  request = lastCall('image', 'findColor');
  assert.equal(request.threshold, 4, 'findColorInRegion 未给 threshold 时用默认 4');
  assert.deepEqual(request.region, [5, 6, 7, 8]);

  resetCalls();
  images.findColorInRegion(frame(), '#000000', 5, 6, 7, 8, 3);
  assert.equal(lastCall('image', 'findColor').threshold, 3);
});

test('颜色入参接受 Color 对象与 3/4 位简写（Auto.js 习惯写法）', () => {
  const Color = globalThis.__ajsBuiltinModules.color.Color;
  resetCalls();
  images.findColor(frame(), new Color(0xFF009688));
  assert.equal(lastCall('image', 'findColor').color >>> 0, 0xFF009688);

  resetCalls();
  images.findColor(frame(), '#123');
  assert.equal(lastCall('image', 'findColor').color >>> 0, 0xFF112233, '#RGB 简写按 #RRGGBB 展开');

  resetCalls();
  images.findMultiColors(frame(), new Color(0x11223344), [[1, 0, '#abc']]);
  const request = lastCall('image', 'findMultiColors');
  assert.equal(request.color >>> 0, 0x11223344);
  assert.equal(request.offsetColors[0].color >>> 0, 0xFFAABBCC);
});

test('命中点 toString 是 QuickJS 形状（非枚举，Object.keys/JSON 不受影响）', () => {
  const point = images.findColor(frame(), '#000000');
  assert.equal(String(point), '{1.0, 2.0}', 'toString 对齐 QuickJS attachPointToString/OpenCV Point');
  assert.deepEqual(Object.keys(point), ['x', 'y'], 'toString 必须非枚举');
  assert.equal(JSON.stringify(point), '{"x":1,"y":2}');
});

// ---------------------------------------------------------------------------
// 4. pixel / read / clip / sizeOf
// ---------------------------------------------------------------------------
test('pixel 返回 uint32（QuickJS JS_NewUint32 形状）', () => {
  resetCalls();
  const value = images.pixel(frame(), 3, 5);
  assert.equal(typeof value, 'number');
  assert.equal(value, 0xFF123456, '宿主 int32 必须转成 uint32');
  assert.equal(value, state.pixel >>> 0);
  const request = lastCall('image', 'pixel');
  assert.deepEqual({id: request.id, x: request.x, y: request.y}, {id: 101, x: 3, y: 5});

  // 0xFFFFFFFF：宿主给 -1，这里必须是 4294967295（与 QuickJS 逐位一致）
  const saved = state.pixel;
  state.pixel = -1;
  try {
    assert.equal(images.pixel(frame(), 0, 0), 4294967295);
  } finally {
    state.pixel = saved;
  }
});

test('read 同步返回 Image；相对路径按脚本目录解析', () => {
  resetCalls();
  const image = images.read('./shot.png');
  assert.equal(image instanceof Promise, false, 'read 必须同步');
  assert.equal(image.width, 32);
  assert.equal(image.height, 20);
  assert.equal(typeof image.recycle, 'function');
  const request = lastCall('image', 'read');
  assert.equal(request.path, path.join(SCRIPT_DIR, 'shot.png'), '相对路径必须按脚本所在目录解析');

  resetCalls();
  const absolute = path.join(SCRIPT_DIR, 'abs.png');   // 跨平台绝对路径（Windows 上 '/x' 会被 path.resolve 加盘符）
  images.readImage(absolute);
  assert.equal(lastCall('image', 'read').path, absolute, '绝对路径原样转发');
});

test('clip 同步返回新 Image，region 归一化正确', () => {
  resetCalls();
  const clipped = images.clip(frame(), 1, 2, 3, 4);
  assert.equal(clipped instanceof Promise, false);
  assert.equal(clipped.width, 10);
  const request = lastCall('image', 'clip');
  assert.equal(request.id, 101);
  assert.deepEqual(request.region, [1, 2, 3, 4]);

  resetCalls();
  images.clip(frame(), [5, 6, 7, 8]);
  assert.deepEqual(lastCall('image', 'clip').region, [5, 6, 7, 8], 'clip(img, region) 也要支持');
});

test('sizeOf/write/recycle 转发到宿主', () => {
  resetCalls();
  assert.deepEqual(images.sizeOf(frame()), {width: 640, height: 480});
  const image = images.read(path.join(SCRIPT_DIR, 'x.png'));
  resetCalls();
  const output = path.join(SCRIPT_DIR, 'y.png');
  assert.equal(images.write(image, output, 'png', 80), true);
  const write = lastCall('image', 'write');
  assert.equal(write.path, output);
  assert.equal(write.format, 'png');
  assert.equal(write.quality, 80);

  resetCalls();
  assert.equal(images.recycle(image), true);
  assert.equal(lastCall('image', 'recycle').id, image.id);
});

// ---------------------------------------------------------------------------
// 5. 截图（kind:"projection"）
// ---------------------------------------------------------------------------
test('captureScreen 同步返回最新可用 Image，默认不等新帧', () => {
  resetCalls();
  const captured = images.captureScreen();
  assert.equal(captured instanceof Promise, false, 'captureScreen 必须同步（Auto.js 语义）');
  assert.equal(captured.width, 720);
  assert.equal(captured.height, 1280);
  assert.equal(typeof captured.recycle, 'function');
  const request = lastCall('projection', 'capture');
  assert.equal(request.fresh, false);
  assert.equal(request.timeoutMillis, 5000);
});

test('captureScreen 显式等待新帧并拒绝错误的 fresh 类型', () => {
  resetCalls();
  assert.throws(() => images.captureScreen({fresh: 'false'}), /fresh/);
  assert.equal(calls('projection').length, 0);
  images.captureScreen({fresh: true, timeoutMillis: 120});
  const request = lastCall('projection', 'capture');
  assert.equal(request.fresh, true);
  assert.equal(request.timeoutMillis, 120);
});

test('captureScreen options：{fresh:false, timeout:2000} 原样下发', () => {
  resetCalls();
  images.captureScreen({fresh: false, timeout: 2000});
  const request = lastCall('projection', 'capture');
  assert.equal(request.fresh, false);
  assert.equal(request.timeoutMillis, 2000);
});

test('captureScreen 明确拒绝 QuickJS 的快速尺寸参数（不静默忽略）', () => {
  resetCalls();
  assert.throws(() => images.captureScreen(720), /快速尺寸/);
  assert.throws(() => images.captureScreen('fast'), /快速尺寸/);
  assert.throws(() => images.captureScreen({mode: 'fast', size: 720}), /只支持 mode=full/);
  assert.equal(calls('projection').length, 0, '不支持的形状不能发宿主');
});

test('requestScreenCapture 同步返回 boolean，options 透传给宿主', () => {
  resetCalls();
  assert.equal(images.requestScreenCapture(), true);
  let request = lastCall('projection', 'request');
  assert.equal(Object.prototype.hasOwnProperty.call(request, 'options'), false,
    '无参数时不发空 options');

  resetCalls();
  assert.equal(images.requestScreenCapture({orientation: 'portrait', width: 360, height: 640}), true);
  request = lastCall('projection', 'request');
  assert.deepEqual(request.options, {orientation: 'portrait', width: 360, height: 640});

  resetCalls();
  assert.equal(images.requestScreenCapture(1), true, '数字参数按方向编号');
  assert.deepEqual(lastCall('projection', 'request').options, {orientation: 1});
});

test('requestScreenCapture 用户拒绝返回 false（不是抛错、不伪造 true）', () => {
  state.granted = false;
  try {
    resetCalls();
    assert.equal(images.requestScreenCapture(), false);
  } finally {
    state.granted = true;
  }
});

test('requestScreenCapture 明确拒绝 async 流与非 projection 通道', () => {
  resetCalls();
  assert.throws(() => images.requestScreenCapture({async: true}), /async 截图流/);
  assert.throws(() => images.requestScreenCapture({mode: 'accessibility'}), /mode=projection/);
  assert.equal(calls('projection').length, 0);
});

test('stopScreenCapture 转发 stop', () => {
  resetCalls();
  assert.equal(images.stopScreenCapture(), true);
  assert.ok(lastCall('projection', 'stop'));
});

// ---------------------------------------------------------------------------
// 6. 边界：未注册项 / 宿主错误
// ---------------------------------------------------------------------------
test('pixelBuffer / readPixels / findAllPointsForColor 不注册（宿主 op 未落地）', () => {
  for (const name of ['pixelBuffer', 'readPixels', 'findAllPointsForColor']) {
    assert.equal(typeof images[name], 'undefined', 'images.' + name + ' 必须未定义（TODO 在模块注释里）');
    assert.equal(Object.prototype.hasOwnProperty.call(images, name), false,
      'images.' + name + ' 不能定义成 undefined 键（否则 "in"/Object.keys 侧的能力探针会误判）');
  }
  const source = fs.readFileSync(MODULE, 'utf8');
  assert.ok(source.indexOf('TODO(P0-1)') >= 0, '模块里必须留 pixelBuffer/readPixels 的 TODO(P0-1) 注释');
});

test('宿主错误原样抛出，不伪造成 null / 默认值', () => {
  state.failMessage = '图片句柄已回收：id=1';
  try {
    assert.throws(() => images.findMultiColors(frame(), '#000000', [[1, 1, '#010101']]),
      /图片句柄已回收/);
    assert.throws(() => images.captureScreen(), /图片句柄已回收/);
  } finally {
    state.failMessage = null;
  }
});

test('非法参数在 JS 侧拒绝，不静默降级', () => {
  assert.throws(() => images.findColor(frame(), '#000000', {similarity: 1.5}), RangeError);
  assert.throws(() => images.findColor(frame(), '#000000', {threshold: NaN}), TypeError);
  assert.throws(() => images.findMultiColors(frame(), '#000000', [[1, 1]]), TypeError);
  assert.throws(() => images.captureScreen({timeout: 0}), RangeError);
});

test('重复注册幂等：模块表里只有一个 images，第二次 require 仍是同一对象', () => {
  assert.equal(require('images'), require('images'));
  assert.equal(typeof globalThis.__ajsListModules, 'function');
  assert.ok(globalThis.__ajsListModules().filter((name) => name === 'images').length === 1);
});

// ---------------------------------------------------------------------------
(async function main() {
  let passed = 0;
  let failed = 0;
  for (const item of tests) {
    try {
      await item.fn();
      passed++;
      console.log('ok ' + item.name);
    } catch (error) {
      failed++;
      console.error('FAIL ' + item.name);
      console.error(error && error.stack ? error.stack : error);
    }
  }
  console.log('\n' + passed + ' passed, ' + failed + ' failed');
  if (failed > 0) { process.exitCode = 1; }
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
