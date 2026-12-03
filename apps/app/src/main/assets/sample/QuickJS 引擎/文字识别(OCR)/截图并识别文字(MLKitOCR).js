"quickjs";
// 安装 OCR 组件后，用 ML Kit 识别截图中的中文。截图权限在系统对话框中手动授予。
const session = $ocr.create({ backend: 'mlkit' });
let captureStarted = false;
try {
    captureStarted = requestScreenCapture('portrait');
    if (!captureStarted) throw new Error('没有获得截图授权');

    for (let round = 1; round <= 3; round++) {
        const frame = captureScreen({ mode: 'fast', size: 720, fresh: true });
        try {
            const start = performance.now();
            const blocks = session.detect(frame);
            console.log('第 ' + round + ' 轮识别 ' + blocks.length + ' 块，耗时 ' +
                (performance.now() - start).toFixed(1) + ' ms');
            blocks.slice(0, 8).forEach(function (block) {
                console.log(block.text, '中心', Math.round(block.bounds.centerX), Math.round(block.bounds.centerY));
            });
        } finally {
            frame.recycle();
        }
        if (round < 3) sleep(1500);
    }
    console.log('QUICKJS_MLKIT_SCREEN_OCR_OK');
} finally {
    try { session.release(); }
    finally { if (captureStarted) images.stopScreenCapture(); }
}
