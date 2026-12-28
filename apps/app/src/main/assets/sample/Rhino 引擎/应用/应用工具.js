"rhino";
var vdTarget = $plugins.getDisplayInfo();
var i = vdTarget
    ? dialogs.select("虚拟屏应用工具", ["获取应用包名", "打开应用详情页"])
    : dialogs.select("请选择工具", "获取应用包名", "打开应用详情页", "卸载应用");

if (i == null || i < 0) exit();
var appName = rawInput("请输入应用名称", ["QQ", "微信", ""][i]);
if (appName == null || !String(appName).trim()) exit();
var targetPackage = getPackageName(String(appName).trim());
if (!targetPackage) {
    toast("未找到该应用");
    exit();
}

switch (i) {
    case 0:
        //获取应用包名
        if (vdTarget) {
            toastLog("包名：" + targetPackage);
            break;
        }
        setClip(targetPackage);
        toast("已复制到剪贴板：" + targetPackage);
        break;
    case 1:
        //打开应用详情页
        if (!openAppSetting(targetPackage)) toast("无法打开应用详情页");
        break;
    case 2:
        //卸载应用
        if (confirm("确定卸载应用 " + targetPackage + " 吗？")) {
            app.uninstall(targetPackage);
        }
        break;
}
