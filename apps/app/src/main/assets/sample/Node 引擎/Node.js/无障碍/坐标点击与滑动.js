"nodejs";

const { accessibility, click, swipe, longClick, press,
    performGesture, performGestures, StrokeDescription } = require('accessibility');

async function main() {
    const target = require('plugins').getDisplayInfo();
    if (!target) await accessibility.enableService({ toast: true });
    // 以下是 1080 × 1920 参考点。虚拟屏手势需要实际像素坐标。
    const x = n => target ? Math.floor(target.width * n / 1080) : n;
    const y = n => target ? Math.floor(target.height * n / 1920) : n;
    const point = (a, b) => ({ x: x(a), y: y(b) });
    await click(x(200), y(200));
    await swipe(x(500), y(10), x(500), y(1800), 2000);
    await longClick(x(500), y(500));
    await press(x(500), y(500), 1000);
    await performGesture([point(300, 1400), point(300, 400)], 400);
    await performGestures([300, 600, 900].map(column =>
        new StrokeDescription([point(column, 400), point(column, 1400)], 350)
    ));
}

main();
