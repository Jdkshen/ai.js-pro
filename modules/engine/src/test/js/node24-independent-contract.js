// SPDX-License-Identifier: MIT
// node modules/engine/src/test/js/node24-independent-contract.js
// Exercises the real JS bridge and file descriptor I/O. The Android producer is mocked.
'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs'), os = require('node:os'), path = require('node:path');
const assets = path.resolve(__dirname, '../../main/assets/node24');
const calls = [], recycled = [], released = [];
let serial = 0, fd, fault = '', modify, lease = 0;
const descriptor = () => ({id: ++serial, width: 5, height: 2});
const bgra = Buffer.from([0,0,255,255, 255,0,0,255, 0,0,0,0, 10,20,30,128, 1,2,3,255, 7,8,9,100]);
const answer = value => JSON.stringify({ok:true, value});
globalThis.__autojsHost = text => {
  const r = JSON.parse(text);
  calls.push(r);
  if (r.kind === 'automation' && r.action === 'takeScreenshot') {
    if (fault === 'legacy') return answer({status:'noFrame',reason:'VD_FRAME_NO_FRAME'});
    return answer({...descriptor(), trace: r.trace && {displayId: 7, source: 'PIXEL_COPY_FLOATING',
      decodeNs: 1200, thermalStatus: 2, path: 'secret', cached: false}});
  }
  if (r.kind === 'automation' && r.action === 'captureIndependent') {
    if (fault === 'timeout') return answer({status: 'timeout', reason: 'VD_FRAME_TIMEOUT'});
    if (fault === 'unavailable') return JSON.stringify({ok:false,error:'VD_NO_BINDING'});
    const value = {status: 'frame', image: descriptor(), meta: {
      source: 'PIXEL_COPY_FLOATING', width: 5, height: 2, displayId: 7, epoch:'first',
      requestId: r.requestId, cached:false, independent:true, transport:'raw',
      timebase:'uptimeMillis', observedAt:123
    }, trace: r.trace && {copyNs: 700, thermalStatus: 2, path:'secret', backend:'surface',
      lateRequestId:'n91-prev-7', lateCallbacks:1}};
    if (modify) modify(value);
    return answer(value);
  }
  if (r.kind === 'image' && r.action === 'recycle') {
    recycled.push(r.id);
    return answer(true);
  }
  if (r.kind === 'image' && r.action === 'pixelsToFile') {
    const [, , width, height] = r.region;
    return answer({path: 'secret', width, height, bytes: width*height*4, format:'argb',
      trace:r.trace && {getPixelsNs: 9, bufferHit: true}});
  }
  if (r.kind === 'image' && r.action === 'acquirePixels') {
    if (fault === 'unsupported') return JSON.stringify({ok:false, error:'[PIXEL_SHARED_UNAVAILABLE]'});
    const [, , width, height] = r.region;
    return answer({fd, leaseId:'lease-'+ ++lease, width, height,
      format:'argb', formatDetail:'BGRA8', endian:'little', rowMajor:true,
      rowStride: width*4 + (fault === 'padding' ? 1 : 0), pixelStride:4,
      bytes:width*height*4, trace:r.trace && {getPixelsNs: 9, bufferHit: true}});
  }
  if (r.kind === 'image' && r.action === 'releasePixels') {
    released.push(r.leaseId);
    return answer(fault !== 'release');
  }
  if (r.kind === 'projection' || r.kind === 'frameStream') throw Error('unexpected fallback');
  return answer(true);
};
require(path.join(assets, 'prelude.js'));
require(path.join(assets, 'modules/images.js'));
const images = require('images'), image = require('image'), a11y = require('accessibility');
const request = action => calls.findLast(x => x.action === action);
const take = () => images.captureIndependent({waitMs: 300});

async function captures() {
  const old = await a11y.takeScreenshot();
  assert.deepEqual(request('takeScreenshot'),
    {kind:'automation',action:'takeScreenshot',maxWidth:0,maxHeight:0});
  image.exportPixelsSync(old);
  assert.deepEqual(request('pixelsToFile'), {kind:'image',action:'pixelsToFile',
    id:old.id, region:[0,0,5,2],format:'argb'});
  old.recycle();
  for (const invalid of [{waitMs:0}, {waitMs:5001}, {waitMs:0.5}, {displayId:7}, {mode:'latest'}]) {
    await assert.rejects(images.captureIndependent(invalid), /waitMs|captureIndependent/);
  }
  assert.equal(request('captureIndependent'), undefined);
  const first = await take(), second = await take();
  assert.notEqual(first.meta.requestId, second.meta.requestId);
  assert.equal(request('captureIndependent').trace, false);
  assert.equal(request('captureIndependent').waitMs, 300);
  assert.equal(first.image.width, 5);
  assert.equal(second.image.height, 2);
  // No evidence can be built from a returned cached handle or stale metadata.
  modify = r => {r.image = first.image.toJSON();};
  assert.equal((await take()).status, 'reset');
  assert(!recycled.includes(first.image.id));
  for (const bad of [{cached:true}, {transport:'jpeg'}, {independent:false}, {epoch:''}, {source:'IMAGE_READER'},
    {width:7}, {displayId:0}, {requestId:first.meta.requestId}, {timebase:'timestamp'}]) {
    modify = r => Object.assign(r.meta,bad);
    const rejected = await take();
    assert.equal(rejected.reason, 'VD_UNPROVEN_FRAME');
    assert.equal(rejected.image, undefined);
    assert.equal(recycled.at(-1), serial);
  }
  modify = null;
  first.image.recycle();
  first.image.recycle();
  assert.equal(recycled.filter(id => id === first.image.id).length,1);
  second.image.recycle();
  fault = 'unavailable';
  await assert.rejects(take(), /VD_NO_BINDING/);
  fault = '';
  assert.equal(calls.filter(c => c.action === 'takeScreenshot').length,1);
}

async function pixels() {
  const {image: img} = await take();
  const opts = {region: [1,0,3,2]}, out = Buffer.alloc(32, 255);
  const target = out.subarray(4, 28);
  for (const invalid of [{points:[]}, {path:'/private'}, {region:[4,0,2,2]}, {region:[1.5,0,1,1]}]) {
    assert.throws(() => image.readPixelsInto(img, target, invalid));
  }
  assert.throws(() => img.readPixelsInto(out), /Buffer/);
  assert.throws(() => img.readPixelsInto(new Uint8Array(64)), /Buffer/);
  assert.equal(lease, 0);
  const read = fs.readSync;
  try {
    // Positional reads must work even if the host offset is at EOF.
    fs.readSync = (f,b,o,n,p) => read(f,b,o,Math.min(n,7),p);
    const info = images.readPixelsInto(img, target, opts);
    assert.deepEqual(info, {width:3,height:2,bytes:24,format:'argb',formatDetail:'BGRA8',
      pixelStride:4,rowStride:12,rowMajor:true,endian:'little',transport:'sharedMemory'});
    assert.deepEqual(out, Buffer.concat([Buffer.alloc(4,255),bgra,Buffer.alloc(4,255)]));
    assert.equal(target.readUInt32LE(0),0xffff0000);
    assert.equal(target.readUInt32LE(4),0xff0000ff);
    assert.equal(fs.fstatSync(fd).size,24);
    fs.readSync = () => 0;
    assert.throws(() => img.readPixelsInto(target, opts), /PIXEL_SHORT_READ/);
  } finally {
    fs.readSync = read;
  }
  assert.throws(() => img.readPixelsInto(target, {region: [2,0,2,2]}), /PIXEL_SIZE_MISMATCH/);
  fault = 'padding';
  assert.throws(() => img.readPixelsInto(target, opts), /PIXEL_INVALID_LAYOUT/);
  fault = 'release';
  assert.throws(() => img.readPixelsInto(target, opts), /PIXEL_RELEASE_FAILED/);
  fault = 'unsupported';
  assert.throws(() => img.readPixelsInto(target, opts), /PIXEL_SHARED_UNAVAILABLE/);
  assert.equal(calls.filter(c => c.action === 'pixelsToFile').length,1);
  fault = '';
  img.recycle();
  assert.throws(() => img.readPixelsInto(target, opts), /回收/);
}

async function telemetry() {
  assert.throws(() => images.startCaptureTrace({capacity:4097}));
  const t = images.startCaptureTrace({capacity: 64});
  assert.throws(() => image.startCaptureTrace(), /VD_TRACE_ACTIVE/);
  fault = 'timeout';
  assert.equal((await take()).status, 'timeout');
  fault = 'legacy';
  await assert.rejects(a11y.takeScreenshot(), /VD_FRAME_NO_FRAME/);
  fault = '';
  assert.throws(() => t.markFallback('secret'));
  t.markFallback('VD_INDEPENDENT_FENCE_UNAVAILABLE');
  const legacy = await a11y.takeScreenshot({intent:'check'});
  assert.equal(request('takeScreenshot').trace,true);
  const r = await images.captureIndependent({intent:'cycle'});
  assert.equal(request('captureIndependent').trace,true);
  const old = image.exportPixelsSync(legacy);
  assert.equal(request('pixelsToFile').requestId, request('takeScreenshot').requestId);
  assert.equal(t.measureRead(old, () => 42),42);
  const denied = r.image.exportPixelsSync({region:[1,0,3,2]});
  assert.throws(() => t.measureRead(denied, () => {throw Error('secret');}));
  const b = Buffer.alloc(bgra.length);
  image.readPixelsInto(r.image, b, {region:{x:1,y:0,width:3,height:2}});
  assert.equal(request('acquirePixels').requestId,r.meta.requestId);
  assert.equal(request('acquirePixels').attempt,2);
  assert.throws(() => image.readPixelsInto(r.image, b, {region:[-1,0]}));
  legacy.recycle();
  r.image.recycle();
  const report = t.stop({includeSamples:true});
  assert.equal(report.peakHandles,2);
  assert.equal(report.outstandingHandles,0);
  assert.equal(report.captureCount,4);
  assert.equal(report.exportAttempts,4);
  assert.equal(report.reexports,2);
  assert.deepEqual(report.counts.grab,{count:4,failed:2});
  assert.deepEqual(report.counts.read,{count:3,failed:1});
  assert.deepEqual(report.counts.total,{count:4,failed:2});
  assert.equal(report.dropped,0);
  assert(report.groups.every(g => g.slowest.length <= 10 && g.p95Ms <= g.maxMs));
  assert.equal(report.samples.find(s => s.phase==='grab' && s.intent==='check').host.decodeNs,1200);
  assert.equal(report.samples.find(s => s.phase==='grab' && s.intent==='check').fallback,'VD_INDEPENDENT_FENCE_UNAVAILABLE');
  assert.equal(report.samples.find(s => s.phase==='grab' && s.intent==='cycle').fallback,undefined);
  assert.equal(report.samples.find(s => s.phase==='grab' && s.intent==='cycle').host.copyNs,700);
  assert.equal(report.samples.find(s => s.phase==='grab' && s.intent==='cycle').lateRequestId,'n91-prev-7');
  assert.equal(report.samples.find(s => s.phase==='grab' && s.intent==='cycle').backend,'surface');
  assert.equal(report.samples.find(s => s.phase==='export' && s.attempt===2).host.bufferHit,true);
  assert(!JSON.stringify(report).includes('secret'));
  assert.throws(() => t.stop(), /VD_TRACE_CLOSED/);
  const bounded = images.startCaptureTrace({capacity:3});
  for(let i=0;i<10;i++) (await take()).image.recycle();
  const result = bounded.stop();
  assert.equal(result.dropped,17);
  assert.equal(result.retained,3);
  assert.equal(result.counts.grab.count,10);
  assert(!result.samples);
  assert.equal((await take()).image.recycle(),true);
  assert.equal(request('captureIndependent').trace,false);
}

async function main() {
  await captures();
  const dir = fs.mkdtempSync(path.join(os.tmpdir(),'node24-fd-'));
  const file = path.join(dir,'bgra.bin');
  try {
    fd = fs.openSync(file,'wx+');
    fs.writeFileSync(fd,bgra);
    await pixels();
    await telemetry();
    assert.deepEqual(released,Array.from({length:lease},(_,i) => 'lease-'+(i+1)));
  } finally {
    if (fd !== undefined) {
      const original = fs.fstatSync(fd);
      fs.closeSync(fd);
      const current = fs.lstatSync(file);
      if (current.isFile() && current.dev===original.dev && current.ino===original.ino) fs.unlinkSync(file);
    }
    fs.rmdirSync(dir);
    assert(!fs.existsSync(dir));
  }
  console.log('Node24 independent capture, pixel FD and bounded trace contract passed');
}

main().catch(error => {console.error(error); process.exitCode = 1;});
