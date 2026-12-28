"nodejs";

// Android 10 及以上请保持应用在前台。已有剪贴板内容时不覆盖。
const { setClip, getClip, clearClip, hasClip, clipboardManager } = require('clip_manager');

async function main() {
    if (require('plugins').getDisplayInfo()) {
        console.log('虚拟屏与手机共用剪贴板，不写入或清空。');
        return;
    }
    const clipboard = $autojs.androidContext.getSystemService("clipboard");
    if (clipboard.hasPrimaryClip() || hasClip()) {
        console.log("剪贴板已有内容，跳过写入和清空演示。");
        return;
    }
    const text = "Hello, AI.js Pro";
    // 系统可能对同一段文字发出多次通知。只处理本次示例的第一次变化。
    let seen = false;
    function onChange() {
        if (seen || getClip() !== text) return;
        seen = true;
        console.log("监听到示例文本");
    }
    clipboardManager.on("clip_changed", onChange);
    try {
        setClip(text);
        if (getClip() !== text) throw new Error("剪贴板回读失败，请保持应用在前台");
        console.log("示例文本已写入");
        await new Promise(resolve => setTimeout(resolve, 1000));
    } finally {
        clipboardManager.off("clip_changed", onChange);
        // 等待期间用户可能复制了其它内容。
        if (getClip() === text) {
            clearClip();
            console.log("示例文本已清空：", !hasClip());
        }
    }
}

main().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
