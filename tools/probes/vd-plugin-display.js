// Prefix this file with the requested engine directive, e.g. "quickjs"; or "nodejs";.
// Install tools/fixtures/node24-plugin before running. Calls no external applications.
(function () {
    var node = typeof $plugins === 'undefined';
    var api = node ? require('plugins') : $plugins;
    var pkg = 'org.aijsprobe.nodeplugin';
    function check(value, message) {
        if (!value) throw new Error(message);
    }
    function checkRemote(report, result) {
        report.sum = Number(result.get('sum'));
        report.workerPid = Number(result.get('pid'));
        report.hostPid = Number(android.os.Process.myPid());
        check(report.workerPid > 0 && report.hostPid !== report.workerPid && report.sum === 78,
            'legacy remote Binder failed');
        console.log('VD_PLUGIN_OK ' + JSON.stringify(report));
    }
    function verify(p) {
        var info = api.getDisplayInfo();
        var fromEntry = p.javaObject.getScriptDisplayInfo();
        check(JSON.stringify(info) === JSON.stringify(fromEntry), 'entry target mismatch');
        check(p.add(7, 11) === 18 && p.nativeAdd(13, 17) === 30, 'Java/JNI');
        check(String(p.text()) === 'real plugin resources' &&
            String(p.asset()) === 'real plugin assets', 'plugin resource lookup');
        check(String(p.pluginPackage()) === pkg &&
            String(p.relativeModule()) === 'real relative CommonJS module', 'package or relative module');
        var report = {display: info, java: true, jni: true, assets: true, nested: true};
        if (info) {
            check(info.displayId > 0 && info.width > 0 && info.height > 0 && info.dpi > 0, 'invalid screen');
            var rejected = false;
            try { api.launch(pkg); } catch (e) { rejected = /没有可启动的界面/.test(String(e)); }
            check(rejected, 'service-only plugin must reject launch');
            report.launchRejected = true;
            // Inspect the fixture's own SDK Context, independently of bridge metadata.
            var instance = p.javaObject.unwrap();
            var field = instance.getClass().getDeclaredField('context');
            field.setAccessible(true);
            var context = field.get(instance);
            var host = context.getApplicationContext();
            report.pluginDisplay = context.getSystemService('window').getDefaultDisplay().getDisplayId();
            report.hostDisplay = host.getSystemService('window').getDefaultDisplay().getDisplayId();
            check(report.pluginDisplay === info.displayId && report.hostDisplay === info.displayId,
                'plugin screen mismatch ' + JSON.stringify(report));
            if (node) {
                return instance.waitForConnection.invoke(instance, [], 'io').then(function (channel) {
                    return channel.call.invoke(channel, ['sum', {a: 37, b: 41}, null], 'io');
                }).then(function (result) { checkRemote(report, result); });
            }
            var args = new java.util.HashMap();
            args.put('a', 37);
            args.put('b', 41);
            return checkRemote(report, instance.waitForConnection().call('sum', args, null));
        }
        console.log('VD_PLUGIN_OK ' + JSON.stringify(report));
    }
    var loaded = api.load(pkg);
    if (loaded && typeof loaded.then === 'function') {
        loaded.then(verify).catch(function (e) {
            console.error('VD_PLUGIN_FAIL ' + (e.stack || e)); process.exitCode = 1;
        });
    } else verify(loaded);
})();
