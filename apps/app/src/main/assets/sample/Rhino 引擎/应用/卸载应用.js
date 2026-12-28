"rhino";
//输入应用名称
if ($plugins.getDisplayInfo()) {
    toastLog("虚拟屏与手机共享应用，已取消卸载。");
    exit();
}
var appName = rawInput('请输入要卸载的应用名称');
if (appName == null || !appName.trim()) exit();
appName = appName.trim();
//获取应用包名
var packageName = getPackageName(appName);
if (!packageName) {
    toast("应用不存在！");
} else if (confirm("确定要卸载 " + appName + "（" + packageName + "）吗？")) {
    // 最后由系统弹窗确认。
    app.uninstall(packageName);
}