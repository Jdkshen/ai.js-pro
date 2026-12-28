"quickjs";
// 文件夹变更监听（FileObserver）：QuickJS 引擎已支持 files.observe，
// 事件名与 Rhino 的 $files.observe（以及 Auto.js Pro）完全一致：
// create / delete / modify / moved_from / moved_to / open / close_write / attrib / ...
// 前置：请确保内置存储根目录可写，脚本会创建 quickjs-watch-demo/。
// 另见：同目录「文件夹变更监听（轮询）.js」——不依赖 FileObserver 的轮询实现

var dir = files.join(files.getSdcardPath(), 'quickjs-watch-demo');
files.ensureDir(dir + '/');

// 监听该目录（FileObserver 只监听一级目录，不递归子目录）
var watcher = files.observe(dir);
var target = files.join(dir, 'observer-' + Date.now() + '.txt');
try {
    console.log('监听目录 = ' + watcher.getPath() + '，isWatching = ' + watcher.isWatching());
    watcher.on("any", function (event, path) {
        console.log('事件: ' + event + ' 相对路径: ' + path);
    });
    if (!files.create(target)) throw new Error('未创建测试文件：' + target);
    try {
        sleep(1000);
    } finally {
        if (!files.remove(target)) console.warn('请检查测试文件是否已移除：' + target);
    }
    sleep(1000);
} finally {
    watcher.stopWatching();
}
console.log('停止监听，isWatching = ' + watcher.isWatching());
