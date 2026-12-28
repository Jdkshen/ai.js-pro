"quickjs";
// 文件夹变更监听（轮询）
// 用途：监听一个目录里的文件新增 / 修改 / 删除（不依赖 FileObserver 的轮询实现；
//      引擎已支持 files.observe，基于 FileObserver 的版本见同目录「文件夹变更监听.js」）
// 前置：请确保内置存储根目录可写，脚本会创建 quickjs-watch-demo/。
// 覆盖：files / Java 互操作

importClass('java.io.File');

var dir = files.join(files.getSdcardPath(), 'quickjs-watch-demo');
files.ensureDir(dir + '/');
console.log('监听目录 = ' + dir);

/** 拍一张快照：文件名 -> 类型/大小/最后修改时间 */
function snapshot() {
    var map = Object.create(null);
    var names = files.listDir(dir);
    for (var i = 0; i < names.length; i++) {
        var file = new File(files.join(dir, names[i]));
        map[names[i]] = file.isDirectory() ? 'dir'
            : (file.length() + 'B@' + file.lastModified());
    }
    return map;
}

/** 比较两张快照，返回变化描述 */
function diff(before, after) {
    var changes = [];
    var name;
    for (name in after) {
        if (before[name] === undefined) {
            changes.push('新增 ' + name);
        }
    }
    for (name in before) {
        if (after[name] === undefined) {
            changes.push('删除 ' + name);
        } else if (before[name] !== after[name]) {
            changes.push('修改 ' + name);
        }
    }
    return changes;
}

// ---------------- 1) 自测：制造三次变化并检测 ----------------
var last = snapshot();

function report(step) {
    var now = snapshot();
    var changes = diff(last, now);
    console.log('[' + step + '] ' + (changes.length ? changes.join('，') : '无变化'));
    last = now;
}

var target = files.join(dir, 'poll-' + Date.now() + '.txt');
if (!files.create(target)) throw new Error('未创建测试文件：' + target);
try {
    files.write(target, 'hello');
    sleep(1100);
    report('新建文件');

    files.write(target, 'hello quickjs');
    sleep(1100);
    report('改写文件');
} finally {
    if (!files.remove(target)) console.warn('请检查测试文件是否已移除：' + target);
}
sleep(1100);
report('删除文件');

// ---------------- 2) 真实监听：10 秒内盯着目录 ----------------
console.log('--- 开始实时监听 10 秒，可以自己去这个目录里丢个文件 ---');
var deadline = Date.now() + 10000;
while (Date.now() < deadline) {
    sleep(500);
    report('监听中');
}
console.log('监听结束');

// 小结：轮询间隔越短越灵敏、越费电；只关心内容变化时可以用 length + lastModified 组合判断。
