"nodejs";

const { requestScreenCapture } = require('media_projection');
const image = require('image');
const { findColor, findColorSync, findMultiColors, findMultiColorsSync } = image;
const { delay } = require('lang');
const { Color } = require('color');
const { showToast } = require('toast');


// 查找指定青色及其附近两个白点。当前画面未出现目标时返回 null。
const color = Color.parse('#009688');
const multiColorTarget = {
    // 多点找色的第一个颜色
    firstColor: color,
    // 多点找色的后续的点
    offsetColors: [{
        color: new Color(0xffffff),
        offsetX: 20,
        offsetY: 20
    }, {
        color: new Color(0xffffff),
        offsetX: 30,
        offsetY: 30
    }],
}

async function main() {
    // 请求截图权限
    const capturer = await requestScreenCapture();
    let capture = null;

    try {
        showToast("开始找色");
        await delay(2000);

        // 获取下一帧截图图片，也可以通过capturer.latestImage()来获取最新图片，无需等待，但可能会返回重复的图片
        capture = await capturer.nextImage();
        // 小尺寸虚拟屏或横屏裁剪区也要完整落在当前截图内。
        const left = Math.min(100, Math.floor(capture.width / 4));
        const top = Math.min(100, Math.floor(capture.height / 4));
        // 同步找色
        const p1 = findColorSync(capture, color, {
            threshold: 0,
            // 指定区域从(left, top)开始，[x, y] 表示到图片右下角
            region: [left, top],
        });
        console.log(p1);
        // 比色
        if (p1) {
            console.log(image.detectsColor(capture, color, p1.x, p1.y));
        }

        // 同步多点找色
        const p2 = findMultiColorsSync(capture, multiColorTarget, {
            threshold: 0,
            // 用数组指定区域 [x, y, width, height]
            region: [left, top, Math.min(500, capture.width - left), Math.min(500, capture.height - top)]
        });
        console.log(p2);
        // 多比色
        if (p2) {
            console.log(image.detectsMultiColors(capture, multiColorTarget, p2.x, p2.y));
        }

        const options = {
            threshold: 0,
        };
        // 异步找色
        console.log(await findColor(capture, color, options));
        // 等待三个找色任务的结果
        console.time();
        // 等所有任务完成后再释放同一帧，某一项失败时也不提前回收。
        const results = await Promise.allSettled([
            findColor(capture, color, options),
            findMultiColors(capture, multiColorTarget, options),
            findColor(capture, Color.parse('#000000'), options)
        ]);
        console.timeEnd();
        const failed = results.find(item => item.status === 'rejected');
        if (failed) throw failed.reason;
        console.log(results.map(item => item.value));
    } finally {
        // 无论找色成功、抛错还是提前退出，都要回收图片句柄并停止截图。
        if (capture) {
            try {
                capture.recycle();
            } catch (error) {
                console.warn('回收截图失败：', error);
            }
        }
        try {
            capturer.stop();
        } catch (error) {
            console.warn('停止截图失败：', error);
        }
    }
}

main().catch((error) => {
    console.error(error);
});
