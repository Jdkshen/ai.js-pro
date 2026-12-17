// Run from the repository root:
//   node tools/tests/yolo-rhino-loader.test.mjs
//
// Pure-Node stub test for the Rhino YOLO module (assets/modules/__yolo__.js).
// No Android / OpenCV: javaYolo is a recording double and java.lang.Runtime is stubbed.
//
// Contract (aligned with Node24 prelude.js yolo.load):
//   - when options.inputWidth or options.inputHeight is provided, both are required
//     integers in 16..4096 and the model is loaded as a rectangle;
//   - when neither is provided, the legacy inputSize (default 640) square is kept.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const modulePath = path.resolve(here, '../../modules/engine/src/main/assets/modules/__yolo__.js');
const source = fs.readFileSync(modulePath, 'utf8');

function createHarness() {
  const calls = [];
  const nativeStub = () => ({ close() {}, isClosed() { return false; } });
  const javaYolo = {
    isAvailable: (backend) => backend === 'opencv',
    getUnavailableReason: () => '',
    getVersion: () => '5.0.0',
    createOpenCv: function () {
      calls.push({ kind: 'file', args: Array.prototype.slice.call(arguments) });
      return nativeStub();
    },
    createOpenCvFromAssets: function () {
      calls.push({ kind: 'asset', args: Array.prototype.slice.call(arguments) });
      return nativeStub();
    },
  };
  const runtime = {
    getYolo: () => javaYolo,
    files: { path: (value) => 'abs:' + value },
  };
  const env = {
    module: { exports: {} },
    exports: {},
    runtime,
    scope: {},
    java: { lang: { Runtime: { getRuntime: () => ({ availableProcessors: () => 8 }) } } },
  };
  vm.runInNewContext(source, env, { filename: modulePath });
  assert.equal(typeof env.module.exports, 'function', '__yolo__.js should export a factory');
  return { yolo: env.module.exports(runtime, {}), calls };
}

function loadOptions(options) {
  const harness = createHarness();
  harness.yolo.load(Object.assign({ model: 'models/yolo.onnx', threads: 4 }, options));
  assert.equal(harness.calls.length, 1, 'yolo.load should create exactly one detector');
  return harness.calls[0];
}

function captureLoadError(options) {
  const harness = createHarness();
  let thrown = null;
  try {
    harness.yolo.load(Object.assign({ model: 'models/yolo.onnx', threads: 4 }, options));
  } catch (error) {
    thrown = error;
  }
  assert.ok(thrown, 'yolo.load should throw for ' + JSON.stringify(options));
  assert.equal(harness.calls.length, 0, 'invalid options must not reach native createOpenCv');
  assert.equal(typeof thrown.message, 'string', 'thrown error should carry a readable message');
  return thrown;
}

test('rhinoInputWidthForwardsRectangularSize', () => {
  // Before the fix this records the legacy 3-arg call (abs:models/chess.onnx, 640, 4),
  // which Yolo.createOpenCv(String,int,int) expands to a 640x640 square: inputWidth/inputHeight were dropped.
  const call = loadOptions({ model: 'models/chess.onnx', inputWidth: 160, inputHeight: 320, inputSize: 640 });
  assert.equal(call.kind, 'file');
  assert.deepEqual(call.args, ['abs:models/chess.onnx', 160, 320, 4]);
});

test('rhinoInputWidthForwardsRectangularSizeForAssetModels', () => {
  const call = loadOptions({ model: 'asset://models/chess.onnx', inputWidth: 160, inputHeight: 320 });
  assert.equal(call.kind, 'asset');
  assert.deepEqual(call.args, ['models/chess.onnx', 160, 320, 4]);
});

test('rhinoInputSizeStillSelectsSquareInput', () => {
  const call = loadOptions({ inputSize: 160 });
  assert.deepEqual(call.args, ['abs:models/yolo.onnx', 160, 160, 4]);
});

test('rhinoDefaultInputSizeIsStill640Square', () => {
  const call = loadOptions({});
  assert.deepEqual(call.args, ['abs:models/yolo.onnx', 640, 640, 4]);
});

test('rhinoInputDimensionsAcceptRangeBoundaries', () => {
  let call = loadOptions({ inputWidth: 16, inputHeight: 4096 });
  assert.deepEqual(call.args, ['abs:models/yolo.onnx', 16, 4096, 4]);
  call = loadOptions({ inputWidth: 4096, inputHeight: 16 });
  assert.deepEqual(call.args, ['abs:models/yolo.onnx', 4096, 16, 4]);
});

test('rhinoInputDimensionsRequireBothWidthAndHeight', () => {
  for (const options of [
    { inputWidth: 160 },
    { inputHeight: 320 },
    { inputSize: 160, inputWidth: 160 },
    { inputSize: 160, inputHeight: 320 },
    { inputWidth: null, inputHeight: 320 },
    { inputWidth: 160, inputHeight: null },
  ]) {
    const error = captureLoadError(options);
    assert.match(error.message, /inputWidth/, JSON.stringify(options) + ' should mention inputWidth');
    assert.match(error.message, /inputHeight/, JSON.stringify(options) + ' should mention inputHeight');
  }
  // undefined/null on both sides mean "not provided": legacy inputSize still applies.
  const call = loadOptions({ inputWidth: null, inputHeight: undefined, inputSize: 160 });
  assert.deepEqual(call.args, ['abs:models/yolo.onnx', 160, 160, 4]);
});

test('rhinoInputDimensionsRejectNonIntegerAndOutOfRangeValues', () => {
  const invalidValues = [0, -1, 15, 4097, 160.5, NaN, Infinity, -Infinity, '160', true];
  for (const field of ['inputWidth', 'inputHeight']) {
    for (const value of invalidValues) {
      const options = { inputWidth: 160, inputHeight: 160 };
      options[field] = value;
      const error = captureLoadError(options);
      assert.match(error.message, /16~4096/, field + '=' + String(value) + ' should state the 16..4096 range');
    }
  }
});
