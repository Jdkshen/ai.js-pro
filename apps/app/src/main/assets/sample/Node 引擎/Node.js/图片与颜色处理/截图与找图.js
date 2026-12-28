"nodejs";
const { requestScreenCapture } = require('media_projection');
const { readImage, findImage } = require('image');
const { showToast } = require('toast');
const { delay } = require('lang');
// 前置：同目录有 template.png，运行时在系统弹窗中手动授权屏幕捕获。
// 本例使用全屏模板匹配。每次匹配完成后检查时长和帧数，匹配成功则提前结束。
const MAX_FRAMES = 5;
const SEARCH_MS = 8000;
async function main() {
    const template = await readImage(require('path').join(__dirname, 'template.png'));
    let capturer = null;
    let frames = 0;
    let result = null;
    try {
        console.log(require('plugins').getDisplayInfo() ? '模板已读取，使用虚拟屏画面' : '模板已读取，请在系统弹窗中授权截图');
        capturer = await requestScreenCapture();
        const started = Date.now();
        showToast('开始找图');
        while (frames < MAX_FRAMES) {
            let capture = null;
            try {
                const before = Date.now();
                capture = await capturer.nextImage({ timeoutMillis: 3000 });
                const captured = Date.now();
                frames++;
                result = await findImage(capture, template);
                console.log('第 ' + frames + ' 帧：取帧 ' + (captured - before)
                    + ' 毫秒，找图 ' + (Date.now() - captured) + ' 毫秒');
                if (result) { console.log('findImage:', result); break; }
            } finally {
                if (capture) capture.recycle();
            }
            if (Date.now() - started >= SEARCH_MS || frames >= MAX_FRAMES) break;
            await delay(50);
        }
        console.log('NODE_FIND_IMAGE_DONE frames=' + frames + ' matched=' + !!result);
        showToast(result ? '已找到模板' : '本轮未找到模板');
    } finally {
        try { template.recycle(); }
        finally { if (capturer) capturer.stop(); }
    }
}
main().catch(error => {
    if (error.name === 'ScreenCaptureRequestError') {
        showToast('未授权截图，找图已取消');
        console.warn(error.message);
        return;
    }
    console.error(error);
    process.exitCode = 1;
});
