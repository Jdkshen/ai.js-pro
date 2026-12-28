"quickjs";
// 前置：Android 11+、AI.js Pro 无障碍；通知使用权由弹窗手动开启。
// 运行后打开/关闭系统录屏，观察日志中的截图通道变化；不自动批准系统权限。
// 仅在已经取得过帧、切换期间无障碍通道短暂不可用时等待恢复，不重复申请授权。
function isServiceUnavailable(error) {
    return /录屏兼容截图需要 Android 11|无障碍服务已断开/.test(String(error));
}

var DEMO_MS = 180000;
var RECOVERY_MS = 5000;
var count = 0;
var active = false;
var interruptedAt = null;
try {
    active = requestScreenCapture({ mode: 'auto' });
    if (!active) throw new Error('未启用自动截图，请检查系统版本和无障碍服务');
    console.log('自动切换测试开始：可启动系统录屏，再停止录屏并确认高速截图授权');
    var deadline = Date.now() + DEMO_MS;
    while (Date.now() < deadline) {
        var frame;
        try {
            frame = images.captureScreen({ mode: 'fast', size: 720, fresh: false });
        } catch (error) {
            if (!count || !isServiceUnavailable(error)) throw error;
            if (interruptedAt === null) {
                interruptedAt = Date.now();
                console.warn('无障碍截图暂不可用，正在等待通道恢复；如有系统授权弹窗，请手动确认。');
            }
            if (Date.now() - interruptedAt >= RECOVERY_MS) throw error;
            sleep(350);
            continue;
        }
        try {
            if (interruptedAt !== null) {
                console.log('截图通道已恢复，等待 ' + (Date.now() - interruptedAt) + ' 毫秒');
                interruptedAt = null;
            }
            count++;
            if (count === 1 || count % 30 === 0) {
                console.log('截图成功：帧=' + count + ' 尺寸=' + frame.width + 'x' + frame.height);
            }
        } finally {
            frame.recycle();
        }
        sleep(30);
    }
    if (interruptedAt !== null) throw new Error('测试结束时无障碍截图仍未恢复');
    console.log('自动切换测试完成：帧=' + count);
} catch (error) {
    if (isServiceUnavailable(error)) {
        var reason = count ? '截图中途断开，已取 ' + count + ' 帧。' : '无障碍截图未就绪。';
        var hint = reason + '请在 Android 11 及以上系统开启 AI.js Pro 无障碍服务，更新后可尝试重新开启。';
        console.error(hint);
        toast(hint);
    }
    throw error;
} finally {
    if (active) images.stopScreenCapture();
}
