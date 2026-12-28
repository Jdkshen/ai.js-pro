"nodejs";

const { accessibility, takeScreenshot } = require('accessibility');
const { writeImage } = require('image');
const path = require('node:path');

async function main() {
    if (!require("plugins").getDisplayInfo()) await accessibility.enableService({ toast: true });
    // 使用无障碍权限截图需要Android11或以上，并且频率最多为1秒一次
    const img = await takeScreenshot();
    if (!img) throw new Error('截图没有返回画面');
    try {
        const dest = path.join(__dirname, 'capture-' + Date.now() + '.png');
        if (!await writeImage(img, dest)) throw new Error('截图保存失败');
        console.log('已保存到', dest);
    } finally {
        img.recycle();
    }
}

main().catch(console.error);
