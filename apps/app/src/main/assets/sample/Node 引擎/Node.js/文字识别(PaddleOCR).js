"nodejs";
// 请先在「组件」安装 OCR，再使用 PP-OCRv6 tiny 后端。截图授权需要手动确认。
const { createOCR } = require('ocr');
const { requestScreenCapture } = require('media_projection');
const { delay } = require('lang');
const { showToast } = require('toast');
async function main() {
    console.log('正在初始化 OCR...');
    const ocr = await createOCR({ backend: 'ppocr' });
    console.log('OCR 已初始化，正在申请截图...');
    let capturer = null;
    try {
        capturer = await requestScreenCapture();
        // 等系统授权框退场，再读取新帧。
        await delay(550);
        console.log('截图通道已就绪');
        for (let i = 0; i < 5; i++) {
            let capture = null;
            try {
                capture = await capturer.nextImage();
                const start = Date.now();
                const blocks = await ocr.detect(capture);
                console.log('第 ' + (i + 1) + ' 帧，识别到 ' + blocks.length + ' 块文字');
                showToast(`第${i + 1}次检测: ${Date.now() - start}ms`);
            } finally {
                if (capture) capture.recycle();
            }
            if (i < 4) await delay(1000);
        }
        console.log('NODE_OCR_SAMPLE_OK backend=ppocr frames=5');
    } finally {
        try { ocr.release(); }
        finally { if (capturer) capturer.stop(); }
    }
}
main().catch(console.error);
