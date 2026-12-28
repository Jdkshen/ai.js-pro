"rhino";
// 请先在「组件」安装 OCR。旧版插件名称会映射到 ML Kit。
let MLKitOCR = $plugins.load('org.autojs.autojspro.plugin.mlkit.ocr');
let ocr = new MLKitOCR();

let captureStarted = false;
try {
    captureStarted = requestScreenCapture();
    if (!captureStarted) {
        toastLog("未授予截图权限，已取消识别");
    } else {
        // 留出系统授权框退场的时间，避免第一轮识别到确认文字。
        sleep(550);
        for (let i = 0; i < 5; i++) {
            let capture = images.captureScreen({ fresh: true, timeout: 200 });
            if (!capture) throw new Error("未取得截图");
            try {
                // 首次检测包含初始化耗时。
                let start = Date.now();
                let result = ocr.detect(capture);
                let elapsed = Date.now() - start;
                console.log("第 " + (i + 1) + " 帧，识别到 " + result.length + " 块文字");
                // 仅演示数量和耗时。若要读取内容，可查看 result 中各项的 text 属性。
                toastLog(`第${i + 1}次检测: ${elapsed}ms`);
            } finally {
                capture.recycle();
            }
            if (i < 4) sleep(3000);
        }
    }
} finally {
    try { ocr.release(); }
    finally { if (captureStarted) images.stopScreenCapture(); }
}
