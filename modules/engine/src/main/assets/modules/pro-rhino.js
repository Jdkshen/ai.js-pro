// The task store belongs to the current app (host or standalone APK).
// Never infer an id from another task that happens to use the same path.
(function (g) {
    'use strict';
    g.requestScreenCaptureAsync = function () {
        return g.images.requestScreenCaptureAsync.apply(g.images, arguments);
    };
    function options(input) {
        var copy = {};
        if (input != null) {
            if (typeof input !== 'object' || Array.isArray(input)) throw new TypeError('任务选项需要对象');
            Object.keys(input).forEach(function (key) { copy[key] = input[key]; });
        }
        if (copy.path != null && String(copy.path).trim()) copy.path = g.files.path(String(copy.path));
        if (copy.date instanceof Date) copy.date = copy.date.getTime();
        return copy;
    }
    function manager() {
        var wm = g.$work_manager || g.work_manager;
        if (!wm) throw new Error('当前运行时没有加载定时任务管理器');
        return wm;
    }
    var tasks = {};
    ['addDailyTask','addWeeklyTask','addDisposableTask','addIntentTask',
        'getTimedTask','getIntentTask','removeTimedTask','removeIntentTask',
        'queryTimedTasks','queryIntentTasks'].forEach(function (key) {
        tasks[key] = g.timers[key] = function (arg, callback) {
            var wm = manager();
            if (key.indexOf('query') === 0) {
                if (typeof arg === 'function') { callback = arg; arg = null; }
                var list = wm[key](options(arg)), rows = [];
                for (var i = 0, count = list.size(); i < count; i++) rows.push(list.get(i));
                if (typeof callback === 'function') callback(rows);
                return rows;
            }
            return wm[key](key.indexOf('add') === 0 ? options(arg) : arg);
        };
    });
    if (!g.$tasks) g.$tasks = tasks;

    // Building a notification does not request permission, create a channel or post it.
    g.$notifications = g.$notifications || {};
    g.$notifications.build = function (input) {
        var opts = input || {};
        var context = g.context, api = android.os.Build.VERSION.SDK_INT;
        var service = context.getSystemService(android.content.Context.NOTIFICATION_SERVICE);
        var channel = String(opts.channelId || 'script_notifications');
        var builder = api >= 26 ? new android.app.Notification.Builder(context, channel)
            : new android.app.Notification.Builder(context);
        var id = opts.id == null ? null : notificationId(opts.id);
        function notificationId(value) {
            if (typeof value !== 'number' || (value | 0) !== value) throw new TypeError('通知 ID 需要整数');
            return value;
        }
        var setters = {
            title:'setContentTitle', contentTitle:'setContentTitle', content:'setContentText',
            text:'setContentText', contentText:'setContentText', subText:'setSubText',
            ticker:'setTicker', smallIcon:'setSmallIcon', largeIcon:'setLargeIcon',
            priority:'setPriority', autoCancel:'setAutoCancel', ongoing:'setOngoing',
            onlyAlertOnce:'setOnlyAlertOnce', when:'setWhen', showWhen:'setShowWhen',
            contentIntent:'setContentIntent', deleteIntent:'setDeleteIntent', color:'setColor',
            category:'setCategory', visibility:'setVisibility', number:'setNumber'
        };
        builder.setSmallIcon(context.getApplicationInfo().icon || android.R.drawable.ic_dialog_info);
        function apply(name, value) {
            if (!Object.prototype.hasOwnProperty.call(setters, name)) throw new Error('不支持的通知属性 ' + name);
            if (name === 'color' && typeof value === 'string') value = android.graphics.Color.parseColor(value);
            builder[setters[name]](value);
        }
        Object.keys(opts).forEach(function (key) {
            if (key !== 'id' && key !== 'channelId' && key !== 'channelName') apply(key, opts[key]);
        });
        return {
            set: function (name, value) { apply(name, value); return this; },
            build: function () { return builder.build(); },
            notify: function (value) {
                if (value != null) id = notificationId(value);
                if (id == null) id = Number(android.os.SystemClock.uptimeMillis()) & 0x7fffffff;
                if (api >= 24 && !service.areNotificationsEnabled()) throw new Error('应用通知未开启');
                if (api >= 26) {
                    var existing = service.getNotificationChannel(channel);
                    if (!existing) service.createNotificationChannel(new android.app.NotificationChannel(
                        channel, String(opts.channelName || '脚本通知'), android.app.NotificationManager.IMPORTANCE_DEFAULT));
                    else if (existing.getImportance() === 0) throw new Error('通知渠道已关闭');
                }
                service.notify(id, builder.build());
                return id;
            },
            cancel: function () { if (id != null) service.cancel(id); }
        };
    };
})(typeof globalThis === 'object' ? globalThis : global);
