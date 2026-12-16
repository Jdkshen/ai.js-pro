// MI 8 / development device smoke. Send only to the current application.
// Check native Android delivery, not just JS EventEmitter registration.
(function () {
    'use strict';
    var node = typeof process === 'object' && process.versions && process.versions.node;
    var quick = !node && typeof __aiRegisterCallback === 'function';
    var api = node ? require('app') : app;
    var ctx = node ? $autojs.androidContext : context;
    var action = String(ctx.getPackageName()) + '.QA_BROADCAST_' + Date.now();
    var hits = 0, active = true, handle, problem = '';
    function fire() {
        if (node) {
            api.sendBroadcast({action: action, packageName: String(ctx.getPackageName())});
        } else {
            var Intent = quick ? Java.type('android.content.Intent') : android.content.Intent;
            var intent = new Intent(action);
            intent.setPackage(String(ctx.getPackageName()));
            ctx.sendBroadcast(intent);
        }
    }
    function receive(intent) {
        try {
            if (String(intent.getAction()) === action) hits++;
            if (!active) problem = 'callback after unregister';
        } catch (e) { problem = String(e); }
    }
    function stop() {
        var ok = handle.unregister();
        active = false;
        return ok && !handle.unregister() && (node || handle.active === false);
    }
    handle = api.registerBroadcastReceiver(action, receive);
    try { fire(); } catch (e) { stop(); throw e; }
    setTimeout(function () {
        var removed = stop();
        fire();
        setTimeout(function () {
            var report = {hits: hits, removed: !!removed, error: problem};
            console.log('PROBE=' + JSON.stringify(report));
            if (!removed || hits !== 1 || problem) throw new Error('Broadcast contract ' + JSON.stringify(report));
        }, 350);
    }, 800);
})();
