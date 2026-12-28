// Manual device regression. Replace the two test paths before running, or set
// globalThis.YOLO_QA = {model, image, rounds, inputWidth, inputHeight, threads}.
// Set reuseDetector:true in YOLO_QA for a separate single-load continuous-inference pass.
// Run on an idle phone. Never request screen capture or modify the supplied files.
(function () {
    var cfg = typeof YOLO_QA === 'undefined' ? {} : YOLO_QA;
    var rounds = cfg.rounds == null ? 1000 : cfg.rounds;
    if (!(rounds >= 1 && rounds <= 1000 && Math.floor(rounds) === rounds)) {
        throw Error('rounds must be an integer between 1 and 1000');
    }
    if (cfg.reuseDetector != null && typeof cfg.reuseDetector !== 'boolean') {
        throw Error('reuseDetector must be boolean');
    }
    var reuse = cfg.reuseDetector === true;
    var api = typeof yolo === 'undefined' ? require('yolo') : yolo;
    var options = {
        model: cfg.model || '/sdcard/Download/chessai_160x320_v5r.onnx',
        inputWidth: cfg.inputWidth || 160,
        inputHeight: cfg.inputHeight || 320,
        threads: cfg.threads || 2
    };
    var image = images.read(cfg.image || '/sdcard/Download/color1807.png');
    if (!image) throw Error('Missing test image');
    var timings = [], started = Date.now(), firstLoadMs, boxes;
    var detector = null;
    function release() {
        var active = detector;
        detector = null;
        if (active) active.close();
    }
    function percentile(p) { return timings[Math.ceil(p * timings.length) - 1]; }
    try {
        for (var i = 1; i <= rounds; i++) {
            if (!detector) detector = api.load(options);
            if (i === 1) firstLoadMs = Date.now() - started;
            try {
                var batch = detector.detect(image, {confidence: 0.25});
                if (typeof batch.totalMs !== 'number' || !isFinite(batch.totalMs)) throw Error('Invalid timing');
                if (i === 1) boxes = batch.length;
                if (batch.length !== boxes) throw Error('Detection count changed at ' + i);
                timings.push(batch.totalMs);
            } finally {
                if (!reuse) release();
            }
            if (i === 1 || i % 100 === 0) {
                console.log('YOLO_SAMPLE', i, 'elapsedMs', Date.now() - started);
            }
        }
        release();
        timings.sort(function (a, b) { return a - b; });
        console.log(reuse ? 'YOLO_CONTINUOUS' : 'YOLO_LIFETIME', JSON.stringify({
            rounds: rounds, firstLoadMs: firstLoadMs, elapsedMs: Date.now() - started,
            boxes: boxes, p50: percentile(0.50), p95: percentile(0.95), p99: percentile(0.99)
        }));
    } finally {
        try { release(); } finally { image.recycle(); }
    }
})();
