"auto";
"rhino";
if ($plugins.getDisplayInfo()) {
    toastLog("虚拟屏无法单独监听物理返回键，请使用界面内事件。");
    exit();
}
var 长按间隔 = 1500;

var curPackage = null;
var timeoutId = null;

events.observeKey();

events.onKeyDown("back", function(event) {
    curPackage = currentPackage();
    timeoutId = setTimeout(function() {
        backBackBackBack();
    }, 长按间隔);
});

events.onKeyUp("back", function(event) {
    clearTimeout(timeoutId);
});

function backBackBackBack() {
    while (curPackage == currentPackage()) {
        back();
        sleep(200);
    }
}