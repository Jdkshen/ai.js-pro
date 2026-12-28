// Test the device probe's resource accounting without Android. Real inference runs on the phone.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';

const probe = new vm.Script(readFileSync(
  new URL('../../modules/engine/src/test/device/yolo-lifetime.js', import.meta.url), 'utf8'));

for (const reuseDetector of [false, true]) {
  const mode = reuseDetector ? 'continuous' : 'lifetime';
  for (const fault of [null, 'load', 'detect', 'timing', 'close', 'count']) {
    test(mode + ' / ' + (fault ?? 'success'), () => {
      let opened = 0, closed = 0, detected = 0, recycled = 0;
      const results = [];
      function load() {
        if (fault === 'load') throw Error('load');
        ++opened;
        let active = true;
        return {
          detect() {
            assert.ok(active);
            ++detected;
            if (fault === 'detect' && detected === 2) throw Error('detect');
            return {
              length: fault === 'count' && detected === 2 ? 1 : 0,
              totalMs: fault === 'timing' ? NaN : detected,
            };
          },
          close() {
            assert.ok(active);
            active = false;
            ++closed;
            if (fault === 'close') throw Error('close');
          },
        };
      }
      const run = () => probe.runInNewContext({
        YOLO_QA: { rounds: 4, reuseDetector },
        yolo: { load },
        images: { read: () => ({ recycle() { ++recycled; } }) },
        console: { log(tag, value) {
          if (tag !== 'YOLO_SAMPLE') results.push([tag, JSON.parse(value)]);
        } },
      });
      if (fault) {
        assert.throws(run, new RegExp(fault, 'i'));
        assert.equal(results.length, 0);
      } else {
        run();
        assert.equal(opened, reuseDetector ? 1 : 4);
        assert.equal(detected, 4);
        assert.equal(results.length, 1);
        assert.equal(results[0][0], 'YOLO_' + mode.toUpperCase());
        assert.equal(results[0][1].p50, 2);
      }
      assert.equal(closed, opened);
      assert.equal(recycled, 1);
    });
  }
}
