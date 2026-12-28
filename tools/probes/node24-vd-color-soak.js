"nodejs";
// Run with vdscript on an already bound floating test display. Read-only, no app launch,
// input or filesystem writes. Stop the task to abort. Inspect "VD_SOAK_RESULT" and
// "VD_SOAK_ERROR" in get_execution. Screen contents never appear in these logs.
// A 60s smoke run by default. Change frames to 14408 for 30 minutes at 8 reads/s.
const plan = {frames: 480, periodMs: 125, warmup: 10, expectedDisplay: null};
const images = require('images');
const image = require('image');
const now = () => process.hrtime.bigint();
const elapsed = (a, b) => Number(b - a) / 1e6;
const round = n => Math.round(n * 100) / 100;
const requireCheck = (ok, label) => { if (!ok) throw Error(label); };

function summarize(rows) {
  const result = {};
  ['grab', 'pixels', 'grabAndPixels', 'hit', 'miss', 'full'].forEach((name, index) => {
    const ns = rows.map(row => row[index]).sort((a, b) => a - b);
    const n = ns.length;
    result[name] = [
      (ns[(n - 1) >> 1] + ns[n >> 1]) / 2, ns[Math.ceil(n * 0.95) - 1],
      ns[n - 1], ns.reduce((a, b) => a + b) / n,
    ].map(round);
  });
  return result;
}

async function run() {
  const {frames, periodMs, warmup, expectedDisplay} = plan;
  requireCheck(Number.isInteger(frames) && frames >= 1 && frames <= 30000 &&
    Number.isInteger(periodMs) && periodMs > 0 && Number.isInteger(warmup) &&
    warmup >= 0 && warmup <= 100, 'INVALID_PLAN');
  const rows = [];
  let late = 0, start, binding, buffer, search, peakRss = 0;
  const rgb = (x, y) => buffer.readUInt32LE(4 * (x + binding.width * y));
  const equal = (a, b) => ((a ^ b) & 0xffffff) === 0;
  for (let i = -warmup; i < frames; i++) {
    if (!i) start = now();
    if (i > 0) {
      const left = i * periodMs - elapsed(start, now());
      if (left < 0) late++;
      if (left >= 1) await new Promise(resolve => setTimeout(resolve, Math.floor(left)));
    }
    const t = now();
    const r = await images.captureIndependent({intent: i % 2 ? 'check' : 'cycle'});
    const grabbed = now();
    requireCheck(r && r.image, 'NO_INDEPENDENT_FRAME');
    const im = r.image;
    try {
      const m = r.meta;
      requireCheck(m && m.displayId > 0 && m.epoch && m.independent === true &&
        m.cached === false && m.transport === 'raw' && m.source === 'PIXEL_COPY_FLOATING' &&
        (expectedDisplay === null || m.displayId === expectedDisplay), 'SOURCE_UNPROVEN');
      if (!binding) {
        const {displayId, width, height, epoch} = m;
        requireCheck(width > 35 && height > 88 && width * height <= 16777216, 'INVALID_SIZE');
        binding = {displayId, width, height, epoch};
        buffer = Buffer.alloc(width * height * 4);
        search = {threshold: 0, region: [0, 0, width, height]};
      }
      requireCheck(Object.keys(binding).every(key => m[key] === binding[key]), 'SOURCE_CHANGED');
      const info = image.readPixelsInto(im, buffer);
      const exported = now();
      requireCheck(info.transport === 'sharedMemory' && info.bytes === buffer.length &&
        info.rowStride === 4 * m.width && info.formatDetail === 'BGRA8', 'PIXEL_LAYOUT');
      // Derive the positive probe from this very frame. Never assume the anchor is unique.
      const x = m.width - 35, y = m.height - 88;
      const a = rgb(x, y), b = rgb(x + 2, y), c = rgb(x, y + 2);
      const begin = now();
      const hit = images.findMultiColors(im, a, [[2, 0, b], [0, 2, c]], search);
      const matched = now();
      const miss = images.findMultiColors(im, '#ef13b8', [[6, 3, '#124abc'], [7, 8, '#fa2000']], search);
      const end = now();
      requireCheck(hit && hit.x >= 0 && hit.x + 2 < m.width && hit.y >= 0 && hit.y + 2 < m.height &&
        equal(rgb(hit.x, hit.y), a) && equal(rgb(hit.x + 2, hit.y), b) &&
        equal(rgb(hit.x, hit.y + 2), c), 'BAD_MATCH');
      // A scene containing the sentinel is unsuitable for this negative control.
      requireCheck(miss == null, 'NEGATIVE_PATTERN_FOUND');
      if (i < 0) continue;
      rows.push([elapsed(t, grabbed), elapsed(grabbed, exported), elapsed(t, exported),
        elapsed(begin, matched), elapsed(matched, end), elapsed(t, end)]);
      if (i % 10 === 0) peakRss = Math.max(peakRss, process.memoryUsage.rss());
      if (rows.length % 480 === 0) {
        console.log('VD_SOAK_WINDOW ' + JSON.stringify({frames: rows.length, late,
          grabAndPixels: summarize(rows.slice(-480)).grabAndPixels}));
      }
    } finally {
      im.recycle();
    }
  }
  const durationMs = round(elapsed(start, now()));
  const {displayId, width, height} = binding;
  console.log('VD_SOAK_RESULT ' + JSON.stringify({
    displayId, width, height, frames: rows.length, late, durationMs, peakRss,
    order: 'p50,p95,max,mean ms', stats: summarize(rows),
    first3840: rows.length > 3840 ? summarize(rows.slice(0, 3840)) : undefined,
  }));
}

run().catch(error => {
  console.error('VD_SOAK_ERROR ' + String(error.message).slice(0, 120));
  process.exitCode = 1;
});
