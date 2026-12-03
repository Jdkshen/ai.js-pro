"rhino";
// 只监听本次示例目录中的文件事件。文件夹监听不会递归到子目录。
var dir = files.path("./observer-demo-" + Date.now());
var path = files.join(dir, "example.txt");
files.ensureDir(dir + "/");
var watcher = null;

function cleanup() {
    if (watcher) {
        watcher.stopWatching();
        watcher = null;
    }
    if (files.exists(path)) files.remove(path);
    if (files.isDir(dir)) files.removeDir(dir);
}

events.on("exit", cleanup);
watcher = files.observe(dir);
watcher.on("any", function (event, relativePath) {
    log("事件 %s，相对路径 %s", event, relativePath);
});
setTimeout(function () {
    files.write(path, "监听示例");
}, 150);
setTimeout(function () {
    files.remove(path);
}, 450);
setTimeout(cleanup, 1000);
