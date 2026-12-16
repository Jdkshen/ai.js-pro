'use strict';
// Pure Node regression. Never connects to an Android device or makes a network request.
const assert = require('node:assert/strict');
const path = require('node:path');
const calls = [], events = [];
let seq = 0;
globalThis.__autojsHost = raw => {
  const req = JSON.parse(raw);
  calls.push(req);
  let value = true;
  if (req.kind === 'poll') value = {$events: events.splice(0)};
  if (req.action === 'currentActivity') value = 'probe.Activity';
  if (req.action === 'performGlobalAction') value = false;
  if (req.action === 'player' && req.op === 'create') value = ++seq;
  if (req.op === 'dialog' && req.windowType === 'overlay' && req.title === 'denied')
    return JSON.stringify({ok: false, error: 'permission denied'});
  return JSON.stringify({ok: true, value});
};
for (const script of ['prelude', 'ui', 'modules/accessibility_extra', 'modules/media', 'modules/floating_window']) {
  require(path.resolve(__dirname, '../../main/assets/node24', script + '.js'));
}
const last = () => calls[calls.length - 1];
async function test() {
  const acc = require('accessibility');
  assert.equal(acc.currentActivity(), 'probe.Activity');
  for (const [method, id] of Object.entries({openQuickSettings:5, togglePowerDialog:6, toggleSplitScreen:7,
    sendKeyCodeHeadsethook:10, triggerAccessibilityButton:11, triggerAccessibilityShortcut:13, showLauncherAllApps:14})) {
    assert.equal(acc[method](), false);
    assert.equal(last().actionId, id);
  }
  assert.equal(acc.performGlobalAction('GLOBAL_ACTION_HOME'), false);
  assert.equal(last().actionId, 2);
  assert.throws(() => acc.performGlobalAction('unknown'), TypeError);
  assert.throws(() => acc.performGlobalAction(5.25), TypeError);
  const dialogs = require('dialogs');
  assert.equal(dialogs.defaultDialogType, 'app');
  dialogs.setDefaultDialogType('overlay');
  await assert.rejects(dialogs.alert('denied'), /permission denied/);
  await dialogs.confirm({title: 'override', type: 'app'});
  assert.equal(last().windowType, 'app');
  await dialogs.prompt('hello');
  assert.equal(last().windowType, 'overlay');
  assert.throws(() => dialogs.setDefaultDialogType('bad'), TypeError);
  const {LazyUiObject} = require('lazy_ui_object');
  const node = new LazyUiObject({getChildCount:()=>1, getChild:()=>({
    getText:()=> 'child', performAction:id=>id===16, getViewIdResourceName:()=> 'p:id/demo'
  })});
  const child = node.children[0];
  assert.equal(child.parent, node);
  assert.equal(child.text, 'child');
  assert.equal(child.id, 'demo');
  assert.equal(child.click(), true);
  const {MediaPlayer} = require('media');
  const a = new MediaPlayer(), b = new MediaPlayer();
  function emit(id, payload) {
    events.push({type: 'media_player_' + id, payload});
    $autojs.pollEvents();
  }
  try {
    let first = a.prepare(), second = b.prepare();
    emit(2, 'prepared');
    await second;
    a.reset();
    await assert.rejects(first, /已释放/);
    const fresh = a.prepare();
    emit(1, 'error:1:0');
    emit(3, 'prepared');
    await fresh;
    a.start();
    const completion = a.awaitForCompletion();
    emit(3, 'complete');
    await completion;
    const seek = b.seekTo(350);
    emit(2, 'error:1:2');
    await assert.rejects(seek, /error:1:2/);
    assert.equal($autojs.keepRunningCount(), 0);
  } finally { a.release(); b.release(); }
  const floating = require('floating_window');
  assert.equal(floating.create, floating.createWindow);
  const axios = require('axios');
  const client = axios.create({baseURL:'https://example.test/v1/', headers:{a:'b'}, params:{lang:'zh'}});
  assert.equal(client.getUri({url:'/items', params:{q:'a b'}}), 'https://example.test/v1/items?lang=zh&q=a+b');
  assert.equal(client.defaults.headers.a, 'b');
  assert.equal(axios.defaults.headers.a, undefined);
  assert.equal(typeof require('ui/layout').defaultThemeContext, 'function');
}
test().then(() => process.stdout.write('PASS Node24 follow-up contract\n'))
  .catch(e => { process.stderr.write(e.stack + '\n'); process.exitCode = 1; });
