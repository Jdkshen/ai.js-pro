"rhino";
// setTimeout 只执行一次，回调运行完毕后脚本可以自然结束。
toastLog("已安排两秒后的定时任务");
setTimeout(function () {
    toastLog("定时任务已执行");
}, 2000);
