"rhino";
// 建立一个核心线程数为2，最大线程数为5的线程池
let pool = $threads.pool({
    corePoolSize: 2,
    maxPoolSize: 5
});
try {
    // 向线程池提交 10 个任务。
    for (let i = 0; i < 10; i++) {
        execute(i);
    }
} finally {
    // 停止接收新任务，已提交的任务会继续执行。
    pool.shutdown();
}
// 从输出结果可以看到，部分任务复用了同一个线程

function execute(i) {
    pool.execute(function() {
        log("任务: %d, 线程: %s", i, $threads.currentThread());
        sleep(200);
    });
}
