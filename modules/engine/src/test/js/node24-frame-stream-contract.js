// SPDX-License-Identifier: MIT
// Run with node modules/engine/src/test/js/node24-frame-stream-contract.js
'use strict';
const assert = require('node:assert/strict');
const path = require('node:path');
const events = [], reads = [], takes = [], recycled = [];
let opened = 0, closed = 0, polls = 0, displayAvailable = true;

globalThis.__autojsHost = text => {
  const req = JSON.parse(text);
  let value;
  if (req.kind === 'poll') {
    polls++;
    value = { $events: events.splice(0) };
  } else if (req.kind === 'frameStream') {
    if (req.action === 'open') {
      if (req.displayId !== 7 && req.displayId !== 0)
        return JSON.stringify({ok: false, error: 'VD_INVALID_DISPLAY'});
      value = ++opened;
    } else if (req.action === 'stats') value = { requests: reads.length };
    else if (req.action === 'close') { closed++; value = true; }
    else if (req.action === 'read') { reads.push(req); value = true; }
    else if (req.action === 'take') {
      takes.push(req);
      value = displayAvailable ? {id: req.id, width: 20, height: 10} : null;
    } else throw new Error('unexpected stream action ' + req.action);
  } else if (req.kind === 'image' && req.action === 'recycle') {
    recycled.push(req.id);
    value = true;
  } else if (req.kind === 'projection') throw new Error('unexpected main display fallback');
  else value = true;
  return JSON.stringify({ok: true, value});
};
const assets = path.resolve(__dirname, '../../main/assets/node24');
require(path.join(assets, 'prelude.js'));
require(path.join(assets, 'modules/images.js'));
const images = require('images');

function reply(req, value, error) {
  events.push({type: '__ajs_java_result', payload: {id: req.id, value, error}});
}
async function main() {
  assert.equal(images, globalThis.images);
  assert.equal(images.openFrameStream, require('image').openFrameStream);
  await assert.rejects(images.openFrameStream({displayId: -1}), /VD_INVALID_DISPLAY/);
  await assert.rejects(images.openFrameStream({displayId: 2}), /VD_INVALID_DISPLAY/);

  const a = await images.openFrameStream({displayId: 7});
  const b = await images.openFrameStream();
  try {
    const opts = {mode:'latest', region:[2, 1, 20, 10], waitMs:500, compare:'off'};
    let settled = false;
    const first = a.read(opts).then(result => { settled = true; return result; });
    assert.deepEqual(reads[0].options, opts);
    assert.equal((await a.read()).reason, 'VD_FRAME_BUSY');
    const other = b.read();
    reply(reads[1], {status:'timeout'});
    assert.equal((await other).status, 'timeout');
    assert.equal(settled, false);

    const meta = {epoch:'a', sequence:42, displayId:7, changed:'unknown'};
    reply(reads[0], {status:'frame', meta, cursor:'a#42', ref:'c'});
    const r = await first;
    assert.deepEqual(r.meta, meta);
    assert.equal(r.image.width, 20);
    assert.equal(r.image.id, reads[0].id);
    assert.equal(takes.length, 1);
    const next = a.read({after:r.cursor});
    assert.equal(reads[2].options.after, r.cursor);
    reply(reads[2], {status:'unchanged', ref:r.ref, cursor:'a#43'});
    assert.deepEqual(await next, {status:'unchanged', ref:'c', cursor:'a#43'});
    assert.equal(takes.length, 1);
    assert.equal(a.stats().requests, 3);

    const fault = b.read();
    reply(reads[3], null, 'VD_FRAME_FAULT');
    await assert.rejects(fault, /VD_FRAME_FAULT/);

    const late = a.read();
    reply(reads[4], {status:'frame', meta});
    __autojsPoll();
    assert.equal(a.close(), true);
    assert.equal(a.close(), false);
    assert.equal((await late).status, 'unavailable');
    assert.equal((await a.read()).status, 'unavailable');
    assert.equal(takes.length, 1);
    assert.equal(r.image.width, 20);
    r.image.recycle();
    r.image.recycle();
    assert.deepEqual(recycled, [r.image.id]);

    const interrupted = b.read();
    b.close();
    assert.equal((await interrupted).status, 'unavailable');
    reply(reads[5], {status:'frame'});
    __autojsPoll();
    assert.equal(takes.length, 1);
    const idlePolls = polls;
    await new Promise(resolve => setTimeout(resolve, 40));
    assert.equal(polls, idlePolls);

    const c = await images.openFrameStream({displayId: 7});
    try {
      const frame = c.read();
      reply(reads[6], {status:'frame', meta});
      displayAvailable = false;
      assert.deepEqual(await frame, {status:'reset', reason:'VD_DISPLAY_CHANGED'});
      displayAvailable = true;
      // Check the handle guard across adjacent ids and several bitmap word boundaries.
      for (let i = 0; i < 70; i++) {
        const pending = c.read();
        reply(reads.at(-1), {status:'frame', meta});
        __autojsPoll();
        const result = await pending;
        const raw = result.image.toJSON();
        result.image.recycle();
        assert.throws(() => new images.Image(raw), /已回收/);
      }
    } finally { c.close(); }
  } finally {
    a.close();
    b.close();
  }
  assert.equal(closed, 3);
  console.log('Node24 frame stream contract passed');
}
main().catch(error => { console.error(error); process.exitCode = 1; });
