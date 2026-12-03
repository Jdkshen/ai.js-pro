"rhino";
// 用原子变量传递停止信号，等待期间让出 CPU。
var running = threads.atomic(1);
var worker = threads.start(function () {
    while (Number(running.get()) === 1) sleep(50);
    log("工作线程已看到停止信号");
});

sleep(500);
running.set(0);
worker.join(2000);
if (worker.isAlive()) {
    worker.interrupt();
    throw new Error("工作线程未按时退出");
}
