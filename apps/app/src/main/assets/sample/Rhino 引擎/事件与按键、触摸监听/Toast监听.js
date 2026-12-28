"rhino";
if ($plugins.getDisplayInfo()) {
    toastLog("虚拟屏无法单独监听系统 Toast，请使用界面内事件。");
    exit();
}
auto();
events.observeToast();
events.onToast(function(toast) {
    var pkg = toast.getPackageName();
    log("Toast内容: " + toast.getText() +
        " 来自: " + getAppName(pkg) +
        " 包名: " + pkg);
});
toast("监听中，请在日志中查看记录的Toast及其内容");