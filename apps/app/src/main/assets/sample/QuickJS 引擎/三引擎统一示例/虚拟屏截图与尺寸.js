"quickjs";
// 用途：核对脚本目标和截图尺寸。只在虚拟屏读取一帧，不保存图片、不发送触摸。
// 前置：从「虚拟屏 → 运行脚本 → 示例」启动，先在虚拟屏打开任意应用。
(function () {
    var node = typeof $plugins === 'undefined';
    var api = node ? require('plugins') : $plugins;
    var screen = api.getDisplayInfo();
    if (!screen) {
        console.log('当前是普通运行。请在虚拟屏中运行本例，未申请手机录屏。');
        return;
    }

    function check(frame) {
        if (!frame) throw new Error('虚拟屏尚未输出画面');
        try {
            var size = frame.width + ' × ' + frame.height;
            if (screen.width !== frame.width || screen.height !== frame.height) {
                throw new Error('截图尺寸与虚拟屏不符：' + size + ' / ' + screen.width + ' × ' + screen.height);
            }
            console.log('虚拟屏 ' + screen.displayId + ' · ' + screen.dpi + ' dpi · 截图 ' + size + ' px');
        } finally {
            frame.recycle();
        }
    }

    if (node) {
        require('media_projection').requestScreenCapture().then(function (capturer) {
            try { check(capturer.latestImage()); }
            finally { capturer.stop(); }
        }).catch(function (error) {
            console.error(error);
            process.exitCode = 1;
        });
    } else {
        if (!requestScreenCapture()) throw new Error('无法连接虚拟屏截图源');
        try { check(images.captureScreen()); }
        finally { images.stopScreenCapture(); }
    }
})();
