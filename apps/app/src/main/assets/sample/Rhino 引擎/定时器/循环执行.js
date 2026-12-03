"rhino";
var count = 0;
var timer = setInterval(function () {
    count++;
    toastLog("循环任务第 " + count + " 次");
    if (count === 3) clearInterval(timer);
}, 800);
