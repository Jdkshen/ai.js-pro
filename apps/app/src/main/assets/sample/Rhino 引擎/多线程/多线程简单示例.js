"rhino";
// 三个线程以不同间隔输出，可以从日志看到它们交替执行。
function printThreeTimes(name, interval) {
    for (var i = 1; i <= 3; i++) {
        log(name + " 第 " + i + " 次");
        if (i < 3) sleep(interval);
    }
}

var first = threads.start(function () { printThreeTimes("线程 1", 300); });
var second = threads.start(function () { printThreeTimes("线程 2", 450); });
printThreeTimes("主线程", 600);
first.join();
second.join();
log("三个线程都已结束");
