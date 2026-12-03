"quickjs";
// 安装 OCR 组件后，在同一张截图上比较 PP-OCR 与 ML Kit。
// PP-OCR 后端需要 arm64；截图权限在系统对话框中手动授予。

function recognize(frame, backend, label) {
    const session = $ocr.create({ backend: backend });
    try {
        const start = performance.now();
        const blocks = session.detect(frame, { max: 20 });
        console.log(label + ' 识别 ' + blocks.length + ' 块，耗时 ' +
            (performance.now() - start).toFixed(1) + ' ms');
        blocks.slice(0, 8).forEach(function (block) {
            console.log(block.text, '中心', Math.round(block.bounds.centerX), Math.round(block.bounds.centerY));
        });
    } finally {
        session.release();
    }
}

if (!requestScreenCapture('portrait')) throw new Error('没有获得截图授权');

let frame = null;
try {
    frame = captureScreen({ mode: 'fast', size: 720, fresh: true });
    recognize(frame, 'ppocr', 'PP-OCR');
    recognize(frame, 'mlkit', 'ML Kit');
    console.log('QUICKJS_PPOCR_SCREEN_COMPARE_OK');
} finally {
    try { if (frame) frame.recycle(); }
    finally { images.stopScreenCapture(); }
}
