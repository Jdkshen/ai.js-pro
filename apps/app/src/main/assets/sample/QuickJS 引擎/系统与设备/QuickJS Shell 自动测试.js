"quickjs";
// Shell 自动测试
// 用途：自动化校验 shell 返回值与错误路径
// 前置：无
// 覆盖：shell

function assert(condition, message) {
    if (!condition) throw new Error('断言失败: ' + message);
}

console.log('=== QuickJS shell 自动测试 ===');

var target = $plugins.getDisplayInfo();
if (target) {
    // 虚拟屏验证本屏截图及越权命令拒绝，不向主屏派发输入。
    var output = files.path('./vd-shell-' + Date.now() + '.png');
    if (files.exists(output)) throw new Error('测试文件已存在');
    var capture = shell('screencap -p "' + output + '"');
    if (capture.code !== 0 || !files.isFile(output)) throw new Error('截图失败：' + capture.error);
    try {
        var image = images.read(output);
        if (!image) throw new Error('截图解码失败');
        try {
            if (image.width !== target.width || image.height !== target.height) throw new Error('截图尺寸不符');
        } finally { image.recycle(); }
    } finally { files.remove(output); }
    var blocked = shell('echo OK');
    if (blocked.code === 0 || !String(blocked.error).includes('VD_SHELL_UNSUPPORTED')) {
        throw new Error('未按预期拒绝普通 Shell 命令');
    }
    console.log('虚拟屏截图和命令隔离测试通过');
} else {
    var normal = shell("printf 'quickjs-shell-ok'");
    console.log('普通命令:', JSON.stringify(normal));
    assert(normal.code === 0, '普通命令退出码应为 0');
    assert(normal.result === 'quickjs-shell-ok', '普通命令输出不匹配');

    var limited = shell("printf '1234567890'", { maxOutput: 4 });
    console.log('输出限制:', JSON.stringify(limited));
    assert(limited.result === '1234', 'maxOutput 没有生效');

    var started = performance.now();
    var timedOut = shell('sleep 2', { timeout: 150, maxOutput: 1024 });
    var elapsed = performance.now() - started;
    console.log('超时测试:', JSON.stringify(timedOut), '耗时=' + elapsed.toFixed(3) + 'ms');
    assert(timedOut.code === -1 && timedOut.error === 'timeout', '超时结果不正确');
    assert(elapsed < 1500, 'shell 超时没有及时中止进程');

    console.log('=== shell 自动测试通过 ===');
}
