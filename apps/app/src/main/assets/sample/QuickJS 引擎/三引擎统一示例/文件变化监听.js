"quickjs";
(function () {
    // 用本次脚本目录中的独立文件测试变化事件，不依赖默认脚本目录。
    var path = files.join(files.cwd(), '__aijs_observer_contract__' + Date.now() + '.txt');
    if (!files.create(path)) throw new Error('无法创建监听测试文件：' + path);
    var watcher, updateTimer, checkTimer;
    var events = [];
    function cleanup() {
        if (updateTimer != null) clearTimeout(updateTimer);
        if (checkTimer != null) clearTimeout(checkTimer);
        try {
            if (watcher) watcher.stopWatching();
        } finally {
            files.remove(path);
        }
    }
    try {
        files.write(path, 'before');
        watcher = files.observe(path);
        watcher.on('any', function (event, relativePath) {
            events.push({event: String(event), path: relativePath});
        });
        updateTimer = setTimeout(function () {
            try {
                files.write(path, 'after');
            } catch (error) {
                cleanup();
                throw error;
            }
        }, 150);
        checkTimer = setTimeout(function () {
            try {
                watcher.stopWatching();
                var stopped = !watcher.isWatching();
                watcher.startWatching();
                var restarted = watcher.isWatching();
            } finally {
                cleanup();
            }
            var modified = events.some(function (event) {
                return event.event === 'modify' || event.event === 'close_write';
            });
            console.log('COMMON_OBSERVER_RESULT=' + JSON.stringify({
                events: events, modified: modified, stopped: stopped, restarted: restarted
            }));
        }, 900);
    } catch (error) {
        cleanup();
        throw error;
    }
})();
