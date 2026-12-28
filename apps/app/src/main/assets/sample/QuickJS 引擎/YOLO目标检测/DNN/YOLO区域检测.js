"quickjs";
// YOLO 区域检测
// 用途：detect 的 region 区域检测与检测框坐标回移
// 前置：截图授权
// 覆盖：yolo

var backend = 'dnn';
var CAPTURE_OPTIONS = { mode: 'fast', size: 720, fresh: false };
if (!yolo.isAvailable(backend)) {
    throw new Error(backend + ' 不可用：' + yolo.getUnavailableReason(backend));
}

// ---- 当前模型：由「模型管理.js」选择，没选过就用示例组件模型 ----
var MODEL_STORE = 'aijspro.yolo.models';
var BUILTIN_MODEL = {
    name: '示例 yolo26_160',
    model: 'asset://sample/QuickJS 引擎/YOLO目标检测/DNN/models/yolo26_160.onnx',
    labels: 'asset://sample/QuickJS 引擎/YOLO目标检测/DNN/models/labels.txt',
    inputSize: 160,
    inputWidth: 0,
    inputHeight: 0,
    source: '示例组件（首次加载自动下载，之后可离线使用）'
};
// 输入尺寸：方形用 inputSize；竖屏矩形（如 160x320）用 inputWidth/inputHeight，由「模型管理.js」设置
function rectShapeOf(id) {
    const store = storages.create(MODEL_STORE);
    const width = Number(store.get('inputWidth.' + id, 0));
    const height = Number(store.get('inputHeight.' + id, 0));
    return width >= 32 && width <= 2048 && height >= 32 && height <= 2048
        ? [Math.round(width), Math.round(height)] : [0, 0];
}
function shapeText(model) {
    return model.inputWidth > 0 && model.inputHeight > 0
        ? (model.inputWidth + 'x' + model.inputHeight + '（竖屏）')
        : ('inputSize=' + model.inputSize);
}
function loadOptionsFor(backend, model) {
    const options = {
        backend: backend,
        model: model.model,
        labels: model.labels || undefined,
        threads: 4
    };
    if (model.inputWidth > 0 && model.inputHeight > 0) {
        options.inputWidth = model.inputWidth;
        options.inputHeight = model.inputHeight;
    } else {
        options.inputSize = model.inputSize;
    }
    return options;
}

function resolveModel() {
    var store = storages.create(MODEL_STORE);
    var id = String(store.get('current', '@builtin'));
    if (id === '@builtin') return BUILTIN_MODEL;
    var dir = String(store.get('dir', files.join(files.getSdcardPath(), '脚本', '模型库')));
    var path = files.join(dir, id);
    if (!files.isFile(path)) {
        console.log('[模型] 模型库里的 ' + id + ' 已不存在，回退示例模型');
        return BUILTIN_MODEL;
    }
    var labels = String(store.get('labels.' + id, files.join(dir, 'labels.txt')));
    const shape = rectShapeOf(id);
    // 没有同名 .txt / labels.txt 时用发布包内置的默认标签（COCO 80），免得识别结果只剩 classId 数字
    const useBuiltinLabels = !files.isFile(labels);
    if (useBuiltinLabels) {
        console.log('[模型] 没找到标签文件（' + labels + '），改用内置默认标签（COCO 80）');
    }
    const modelLabels = useBuiltinLabels ? BUILTIN_MODEL.labels : labels;
    return {
        name: id.replace(/\.onnx$/i, ''),
        model: path,
        labels: modelLabels,
        inputSize: Number(store.get('inputSize.' + id, 640)),
        inputWidth: shape[0],
        inputHeight: shape[1],
        source: dir
    };
}
var MODEL = resolveModel();
console.log('[模型] 本次识别使用：' + MODEL.name + '（' + shapeText(MODEL) + '，来源：' + MODEL.source + '）');

var detector = yolo.load(loadOptionsFor(backend, MODEL));

var drawingShown = drawing.show();
console.log('DRAWING_SHOW', drawingShown);
if (!drawingShown) {
    toast('未获得悬浮窗权限，无法绘制检测框，请在系统设置里允许悬浮窗');
}

// ---- 统计工具 ----
function percentile(sorted, ratio) {
    var index = Math.min(sorted.length - 1, Math.ceil(sorted.length * ratio) - 1);
    return sorted[Math.max(0, index)];
}

function summarizeYolo(name, values) {
    var result = { p50: 0, p95: 0, max: 0, avg: 0 };
    if (values.length === 0) return result;
    var sorted = values.slice().sort(function (a, b) { return a - b; });
    var total = 0;
    for (var i = 0; i < values.length; i++) total += values[i];
    result.p50 = percentile(sorted, 0.50);
    result.p95 = percentile(sorted, 0.95);
    result.max = sorted[sorted.length - 1];
    result.avg = total / values.length;
    return result;
}

// ---- 参数 ----
var REGION;
var TOTAL_FRAMES = 1000;

// ---- 结果收集 ----
var fullTotalMs = [];
var regionTotalMs = [];
var errors = 0;

var frameIndex = 0;
var captureStarted = false;
try {
    if (!requestScreenCapture('portrait')) {
        throw new Error('用户取消了屏幕捕获授权');
    }
    captureStarted = true;
    // 预热 3 帧
    console.log('[YOLO] 预热 3 帧...');
    for (var w = 0; w < 3; w++) {
        var wf = captureScreen(CAPTURE_OPTIONS);
        try {
            if (w === 0) {
                // 区域按截图逻辑尺寸裁剪，兼容 720px 宽的虚拟屏、窄屏及横屏。
                var left = Math.min(100, Math.floor(wf.width / 4));
                var top = Math.min(100, Math.floor(wf.height / 4));
                REGION = [left, top, Math.min(700, wf.width - left), Math.min(700, wf.height - top)];
            }
            detector.detect(wf, { confidence: 0.25, nms: 0.45 });
        } finally {
            wf.recycle();
        }
    }

    console.log('[YOLO] 区域检测 x' + TOTAL_FRAMES + ' region=' + REGION.join(','));
    var loopStarted = performance.now();
    var summaryStarted = performance.now();
    var summaries = { full: { frames: 0, ms: 0, hits: 0 }, region: { frames: 0, ms: 0, hits: 0 } };

    for (var i = 0; i < TOTAL_FRAMES; i++) {
        var frame = captureScreen(CAPTURE_OPTIONS);
        var fullDetections = null;
        var regionDetections = null;
        try {
            fullDetections = detector.detect(frame, { confidence: 0.25, nms: 0.45 });
            fullTotalMs.push(fullDetections.totalMs);
        } catch (e) {
            errors++;
            if (errors <= 10) console.log('[ERROR] frame=' + i + ' stage=full ' +
                String(e.message || e));
        }
        try {
            regionDetections = detector.detect(frame, {
                confidence: 0.25, nms: 0.45,
                region: REGION
            });
            regionTotalMs.push(regionDetections.totalMs);
        } catch (e) {
            errors++;
            if (errors <= 10) console.log('[ERROR] frame=' + i + ' stage=region ' +
                String(e.message || e));
        } finally {
            frame.recycle();
        }

        frameIndex++;
        if (fullDetections !== null) {
            summaries.full.frames++;
            summaries.full.ms += fullDetections.totalMs;
            summaries.full.hits += fullDetections.length;
        }
        if (regionDetections !== null) {
            summaries.region.frames++;
            summaries.region.ms += regionDetections.totalMs;
            summaries.region.hits += regionDetections.length;
        }

        if (regionDetections !== null && regionDetections.length > 0) {
            regionDetections.forEach(function (item) {
                console.log('YOLO_ROI_HIT', backend, 'model=' + MODEL.name, 'region=' + REGION.join(','),
                    item.label, (item.score * 100).toFixed(1) + '%', item.bounds);
            });
        }

        if (drawingShown) {
            drawing.update(regionDetections || [], backend + ' ROI  '
                + (summaries.region.ms / summaries.region.frames).toFixed(0) + ' ms  '
                + '命中 ' + summaries.region.hits);
        }

        var now = performance.now();
        if (now - summaryStarted >= 5000 || (i + 1) === TOTAL_FRAMES) {
            console.log('YOLO_ROI_SUMMARY', {
                backend: backend,
                model: MODEL.name,
                region: REGION,
                full: {
                    averageMs: summaries.full.ms / Math.max(1, summaries.full.frames),
                    hits: summaries.full.hits
                },
                region: {
                    averageMs: summaries.region.ms / Math.max(1, summaries.region.frames),
                    hits: summaries.region.hits
                }
            });
            summaryStarted = now;
            summaries = { full: { frames: 0, ms: 0, hits: 0 }, region: { frames: 0, ms: 0, hits: 0 } };
        }

        // 全屏和 ROI 各推理一次，不再额外 sleep 拉低吞吐。
    }

    var totalElapsed = performance.now() - loopStarted;

    // ---- 输出统计 ----
    console.log('');
    console.log('========================================');
    console.log('[YOLO] 区域检测测试完成');
    console.log('[YOLO] 总耗时: ' + (totalElapsed / 1000).toFixed(1) + 's');
    console.log('[YOLO] frames=' + TOTAL_FRAMES + ' errors=' + errors);
    console.log('========================================');

    var sFull = summarizeYolo('full_total', fullTotalMs);
    var sRegion = summarizeYolo('region_total', regionTotalMs);
    console.log('[YOLO] full    p50=' + sFull.p50.toFixed(3) +
        'ms p95=' + sFull.p95.toFixed(3) + 'ms max=' + sFull.max.toFixed(3) + 'ms');
    console.log('[YOLO] region  p50=' + sRegion.p50.toFixed(3) +
        'ms p95=' + sRegion.p95.toFixed(3) + 'ms max=' + sRegion.max.toFixed(3) + 'ms');

    toastLog(backend + ' YOLO 区域检测 ' + TOTAL_FRAMES + ' 帧完成，errors=' + errors);

} catch (error) {
    if (!String(error && error.message ? error.message : error).match(/interrupt/i)) {
        throw error;
    }
} finally {
    try {
        if (drawingShown) drawing.hide();
        detector.close();
    } finally {
        if (captureStarted) images.stopScreenCapture();
    }
}
