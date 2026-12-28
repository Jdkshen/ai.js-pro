// @engine quickjs
// 支持已配对且开启自动重连的内置 ADB，或运行中的外部 Shizuku/Sui。
(function () {
    var api = typeof $plugins === 'undefined' ? require('plugins') : $plugins;
    var screen = api.getDisplayInfo();
    if (screen) {
        // 虚拟屏只支持定向命令，不额外发起手机系统授权。
        var path = files.path('./vd-shizuku-' + Date.now() + '.png');
        function verify(result) {
            if (Number(result.code) !== 0 || !files.isFile(path)) throw new Error('截图失败：' + result.error);
            console.log('虚拟屏 ' + screen.displayId + ' 截图已保存：' + path);
        }
        var shot = shizuku.shell('screencap -p "' + path + '"');
        if (shot && typeof shot.then === 'function') shot.then(verify).catch(function (error) {
            console.error(error);
            process.exitCode = 1;
        });
        else verify(shot);
        return;
    }
    var state = shizuku.getState();
    var wake = state.provider === 'internal-adb' && state.backendOnDemand === true;
    if (!wake && !shizuku.isAvailable()) { console.error('请先配置内置 ADB 或启动外部 Shizuku'); return; }
    function show() {
        console.log('Shizuku 状态：' + JSON.stringify(shizuku.getState()));
        var result = shizuku.shell('id', {timeout:wake ? 30000 : 5000,maxOutput:4096});
        if (result && typeof result.then === 'function') result.then(print, function(error){console.error(error);});
        else print(result);
    }
    function print(result) { console.log('退出码：'+result.code+'\n'+result.result); if(result.error)console.error(result.error); }
    if (wake || shizuku.hasPermission()) { show(); return; }
    var granted=shizuku.requestPermission(60000);
    if(granted && typeof granted.then === 'function') granted.then(function(ok){if(ok)show();else console.error('未获得Shizuku授权');});
    else if(granted) show(); else console.error('未获得Shizuku授权');
})();
