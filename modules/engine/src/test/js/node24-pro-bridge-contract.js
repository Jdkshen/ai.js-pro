'use strict';
// Standalone contract for JS/Android requests. The mock does not decode pixels or exercise a device.
const assert = require('node:assert/strict');
const path = require('node:path');
const os = require('node:os');
const fs = require('node:fs');
const root = fs.mkdtempSync(path.join(os.tmpdir(), 'node24-pro-'));
const assets = path.resolve(__dirname, '../../main/assets/node24');
const calls = [], events = [];
const bytes = Buffer.from([0, 255, 19, 128]);
let failure = '', nextHandle = 0;
globalThis.__ajsProjectDir = root;
globalThis.__ajsScriptFile = path.join(root, 'source', 'main.js');
const cwd = process.cwd();
globalThis.__autojsHost = raw => {
  const req = JSON.parse(raw);
  calls.push(req);
  if (req.action && req.action === failure) return JSON.stringify({ok: false, error: 'test rejection'});
  let value = true;
  if (req.kind === 'poll') value = {$events: events.splice(0)};
  if (req.action === 'isIgnoringBatteryOptimizations') value = false;
  if (req.action === 'registerBroadcastReceiver') value = 'test_token';
  if (req.kind === 'image' && req.action === 'read') {
    if (req.path.endsWith('buffer.bin')) assert.deepEqual(fs.readFileSync(req.path), bytes);
    value = {id: ++nextHandle, width: 20, height: 20};
  }
  if (req.kind === 'image' && req.action === 'write') fs.writeFileSync(req.path, bytes);
  return JSON.stringify({ok: true, value});
};
for (const mod of ['prelude','ui','modules/media','modules/images','modules/legacy-runtime']) {
  require(path.join(assets, mod + '.js'));
}
Object.defineProperty($autojs, 'androidContext', {
  value: { getCacheDir: () => ({ getAbsolutePath: () => root }) }
});
const last = () => calls[calls.length - 1];
async function test() {
  const power = require('power_manager');
  assert.equal(power.isScreenOn(), true);
  assert.equal(last().kind, 'device');
  assert.equal(last().action, 'isScreenOn');
  require('toast').showToast('virtual display');
  assert.equal(last().kind, 'app');
  assert.equal(last().action, 'toast');
  assert.deepEqual(last().args, ['virtual display']);
  assert.equal(power.isIgnoringBatteryOptimizations('pkg'), false);
  assert.deepEqual(last().args, ['pkg']);
  power.requestIgnoreBatteryOptimizations(true, 'pkg');
  assert.deepEqual(last().args, ['pkg', true]);
  failure = 'isIgnoringBatteryOptimizations';
  assert.throws(() => power.isIgnoringBatteryOptimizations(), /test rejection/);
  failure = '';
  const clip = require('clip_manager').clipboardManager;
  const app = require('app');
  let changes = 0, received;
  const listener = () => { changes++; };
  const holds = $autojs.keepRunningCount();
  clip.on('clip_changed', listener);
  const receiver = app.registerBroadcastReceiver(globalThis.__ajsRawValue({$obj: 42, $class: 'android.content.IntentFilter'}));
  receiver.on('receive', intent => { received = intent.__handle; });
  try {
    events.push({type: 'node_clip_changed'}, {type: 'test_token', payload: {$obj: 13, $class: 'android.content.Intent'}});
    $autojs.pollEvents();
    assert.equal(received, 13);
    assert.equal(changes, 1);
    assert.equal($autojs.keepRunningCount(), holds + 2);
  } finally {
    clip.off('clip_changed', listener);
    receiver.unregister();
  }
  assert.equal(receiver.unregister(), false);
  assert.equal($autojs.keepRunningCount(), holds);
  assert.deepEqual(calls.filter(v => v.action === 'observeClipboard').map(v => v.args[0]), [true, false]);
  events.push({type: 'node_clip_changed'}, {type: 'test_token', payload: {$obj: 99}});
  $autojs.pollEvents();
  assert.equal(received, 13);
  assert.equal(changes, 1);
  const media = require('media');
  const beforeBadVolume = calls.length;
  for (const value of [undefined, null, NaN, Infinity, ' ', 'bad', false, []]) {
    assert.throws(() => media.setVolume(value), /media.setVolume 需要有效音量/);
  }
  assert.equal(calls.length, beforeBadVolume);
  media.setVolume('4', 'ring');
  assert.equal(last().volume, 4);
  assert.equal(last().stream, 'ring');
  media.setVolume(0);
  assert.equal(last().volume, 0);
  assert.equal(last().stream, 'music');
  const player = media.playMusic('song.mp3');
  assert.equal(last().path, path.join(root, 'source', 'song.mp3'));
  player.setLooping(false);
  assert.equal(last().action, 'setLooping');
  assert.equal(last().enabled, false);
  player.setScreenOnWhilePlaying(true);
  assert.equal(last().action, 'setScreenOnWhilePlaying');
  failure = 'scanFile';
  assert.throws(() => media.scanFile('missing.mp3'), /test rejection/);
  failure = '';
  const image = require('image');
  for (const uri of ['asset://a.png', 'content://provider/b.png']) {
    image.readImageSync(uri);
    assert.equal(last().path, uri);
  }
  const frame = await image.decodeImage(bytes.toString('base64'));
  assert.deepEqual(await image.encodeImageToBuffer(frame, 'jpg', 86), bytes);
  assert.equal(last().format, 'jpeg');
  assert.equal(last().quality, 86);
  assert.equal(image.encodeImageSync(frame), bytes.toString('base64'));
  failure = 'write';
  await assert.rejects(image.encodeImageToBuffer(frame), /test rejection/);
  failure = 'read';
  assert.throws(() => image.decodeImageFromBufferSync(bytes), /test rejection/);
  assert.deepEqual(fs.readdirSync(root), []);
  failure = '';
  const work = require('work_manager');
  await work.addIntentTask({type: 'activity', path: 'script.js'});
  assert.equal(last().action, 'addActivityIntentTask');
  await work.addIntentTask({action: 'test.BROADCAST', path: 'script.js'});
  assert.equal(last().action, 'addBroadcastIntentTask');
  assert.equal(require('ui/layout').inflateXml, require('ui').inflateXml);
  assert.equal(require('ui/layout').MATCH_PARENT, -1);
  assert.equal(typeof require('handler_thread').HandlerThread, 'function');
  assert.equal(typeof require('shell').Tap, 'function');
}
test().then(() => process.stdout.write('PASS Node24 Pro bridge contract\n'))
  .catch(e => { process.stderr.write(e.stack + '\n'); process.exitCode = 1; })
  .finally(() => { process.chdir(cwd); fs.rmdirSync(root); });

