"nodejs";
// Run via vdscript on an isolated, already-bound test display showing your own Activity.
// Set the test plan here before copying to the device. No input, preview or resize calls.
// A legacy/file, B independent/file, C legacy/memfd, D independent/memfd.
// Run unchanged on a static Activity, then on an animated one. Trigger vdshot separately.
// Set trace:false for uninstrumented timing. Pixel export + read are then timed jointly.
(async () => {
  const probeOptions = {rounds: 3, pairs: 48, warmup: 4, waitMs: undefined, trace: true};
  const images = require('images'), image = require('image');
  const fs = require('node:fs'), accessibility = require('accessibility');
  const now = () => process.hrtime.bigint();
  const report = payload => console.log('VD_PIXEL_PROBE ' + JSON.stringify(payload));
  const check = (ok, reason) => { if (!ok) throw Error(reason); };
  const code = e => (String(e && e.message).match(/\b(?:VD|PIXEL)_[A-Z0-9_]+\b/) || ['VD_PROBE_ERROR'])[0];
  const round = v => Math.round(v * 100) / 100;
  const stats = values => {
    const a = values.sort((a,b) => a-b), n = a.length;
    return [round((a[(n-1)>>1] + a[n>>1]) / 2), round(a[Math.ceil(n*0.95)-1]), round(a[n-1])];
  };
  let binding, target, roi, hits = 0, shared = 0, files = 0;
  async function acquire(intent) {
    const r = await images.captureIndependent({intent, waitMs:probeOptions.waitMs});
    check(r && r.status === 'frame', r && r.reason || 'VD_NO_FRAME');
    try {
      const m = r.meta;
      check(m && m.displayId > 0 && m.independent === true && m.cached === false &&
        m.transport === 'raw' && m.epoch != null && m.source, 'VD_UNPROVEN_FRAME');
      if (!binding) binding = m;
      for (const k of ['displayId','source','epoch','width','height']) {
        check(binding[k] === m[k], 'VD_BINDING_CHANGED');
      }
      hits++;
      return r.image;
    } catch (e) {
      r.image.recycle();
      throw e;
    }
  }
  function readFile(d, out) {
    check(d.format === 'argb' && d.formatDetail.channelOrder === 'bgra' &&
      d.formatDetail.endian === 'little' && d.formatDetail.rowStride === d.width*4 &&
      d.bytes === out.length, 'PIXEL_LAYOUT_MISMATCH');
    const fd = fs.openSync(d.path,'r');
    try {
      check(fs.fstatSync(fd).size === out.length,'PIXEL_SIZE_MISMATCH');
      for (let off=0;off<out.length;) {
        const n = fs.readSync(fd,out,off,out.length-off,off);
        check(n>0,'PIXEL_SHORT_READ');
        off += n;
      }
      files++;
    } finally { fs.closeSync(fd); }
  }
  function readShared(img,out,region) {
    const info = image.readPixelsInto(img,out,{region});
    check(info.transport === 'sharedMemory' && info.bytes === out.length &&
      info.formatDetail === 'BGRA8' && info.rowStride === info.width*4,'PIXEL_SHARED_MISS');
    shared++;
  }
  async function preflight() {
    check(typeof images.captureIndependent === 'function' &&
      (!probeOptions.trace || typeof images.startCaptureTrace === 'function') &&
      typeof image.readPixelsInto === 'function',
      'VD_PROBE_UNSUPPORTED');
    const img = await acquire('full'); // Never request legacy capture before proving VD binding.
    try {
      const {width:w,height:h} = img;
      check(w >= 3 && h >= 3 && w*h*4 <= 64*1024*1024, 'PIXEL_SIZE_UNSUPPORTED');
      const rw = Math.floor(w*0.75) | 1, rh = Math.floor(h*0.625);
      roi = [Math.floor((w-rw)/2),h-rh,rw,rh];
      target = Buffer.alloc(w*h*4);
      const other = Buffer.alloc(target.length);
      for (const region of [undefined,roi]) {
        const bytes = region ? rw*rh*4 : target.length;
        const a = target.subarray(0,bytes), b = other.subarray(0,bytes);
        readFile(image.exportPixelsSync(img,{region}),a);
        readShared(img,b,region);
        check(a.equals(b),'PIXEL_BYTES_MISMATCH');
      }
      report({stage:'preflight',source:binding.source,size:[w,h],roi,byteEqual:2});
    } finally { img.recycle(); }
  }
  async function run(index,n,region) {
    const rows = {A:[],B:[],C:[],D:[]};
    const out = region ? target.subarray(0,region[2]*region[3]*4) : target;
    const t = probeOptions.trace && images.startCaptureTrace({capacity:n*24});
    const initial = [hits,shared,files];
    let failure;
    try {
      for (let i=0;i<n;i++) {
        const order = ['ABDC','BCAD','CDBA','DACB'][(index+i)%4];
        const intent = i%2 ? 'check':'cycle';
        for (const arm of order) {
          const start = now();
          const img = arm === 'A' || arm === 'C'
            ? await accessibility.takeScreenshot({intent}) : await acquire(intent);
          const grabbed = now();
          try {
            check(img.width === binding.width && img.height === binding.height,'VD_DIMENSIONS_CHANGED');
            if (arm === 'A' || arm === 'B') {
              const d = image.exportPixelsSync(img,{region});
              if (t) t.measureRead(d,()=>readFile(d,out));
              else readFile(d,out);
            } else {
              readShared(img,out,region);
            }
            const done = now();
            rows[arm].push({grab:Number(grabbed-start)/1e6,pixels:Number(done-grabbed)/1e6,
              total:Number(done-start)/1e6});
          } finally { img.recycle(); }
        }
      }
    } catch (e) {
      failure = code(e);
      throw e;
    } finally {
      const summary = t && t.stop({includeSamples:true});
      const result = {round:index,area:region?'odd':'full',raw:hits-initial[0],
        memfd:shared-initial[1],file:files-initial[2],error:failure || null,
        trace:probeOptions.trace,stats:'p50,p95,max ms'};
      const armPaths = {A:'legacy/file', B:'independentRaw/file', C:'legacy/sharedMemory', D:'independentRaw/sharedMemory'};
      const samples = summary && summary.samples;
      for (const [arm, frames] of Object.entries(rows)) {
        const get = key => stats(frames.map(v=>v[key]));
        const phase = name => stats(samples.filter(s => !s.error && s.phase===name &&
          s.path===armPaths[arm]).map(s=>s.ms));
        result[arm] = frames.length ? {n:frames.length,grab:get('grab'),pixels:get('pixels'),
          total:get('total')} : {n:0};
        if (summary && frames.length) {
          result[arm].exp = phase('export');
          result[arm].read = phase('read');
        }
      }
      if (summary) {
        result.dropped = summary.dropped;
        result.outstanding = summary.outstandingHandles;
        result.thermal = [...new Set(samples.filter(s=>s.phase==='grab').map(s=>s.thermalStatus))];
      }
      report(result);
      if (!failure) {
        check(result.raw===2*n && result.memfd===2*n && result.file===2*n, 'VD_PROBE_INCOMPLETE');
        if (summary) check(!summary.dropped && !summary.outstandingHandles &&
          summary.counts.total.count===4*n && !summary.counts.total.failed, 'VD_TRACE_INCOMPLETE');
      }
    }
  }
  try {
    const {rounds,pairs,warmup} = probeOptions;
    check([rounds,pairs,warmup].every(Number.isSafeInteger) && rounds>0 &&
      pairs>0 && pairs<=160 && warmup>=0 && warmup<=160,'VD_INVALID_PROBE_OPTIONS');
    await preflight();
    for (let i=0;i<=rounds;i++) {
      const n = i ? pairs : warmup; // round 0 never contributes to scored rounds.
      if (n) for (const region of i%2 ? [undefined,roi] : [roi,undefined]) await run(i,n,region);
    }
    report({ok:true,rounds,pairs,warmup,raw:hits,memfd:shared,file:files});
  } catch (e) {
    report({ok:false,error:code(e),raw:hits,memfd:shared,file:files});
    process.exitCode = 1;
  }
})();
