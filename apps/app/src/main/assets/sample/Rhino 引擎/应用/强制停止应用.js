"auto";
"rhino";
if ($plugins.getDisplayInfo()) {
    toastLog("虚拟屏与手机共享应用，已取消强制停止。");
    exit();
}
var appName = rawInput("请输入应用名称");
if (appName == null || !String(appName).trim()) exit();
appName = String(appName).trim();
var targetPackage = getPackageName(appName);
if (!targetPackage) { toastLog("应用不存在：" + appName); exit(); }
if (!confirm("打开 " + appName + "（" + targetPackage + "）的详情页，尝试停止应用吗？")) exit();
if (!openAppSetting(targetPackage)) { toastLog("无法打开应用详情"); exit(); }
var stopButton = textMatches("(?i)强行停止|强制停止|Force stop").findOne(5000);
if (!stopButton) { toastLog("未找到停止按钮，请在应用详情页操作"); exit(); }
if (!stopButton.enabled()) { toastLog("停止按钮不可用，请检查应用状态"); exit(); }
if (!stopButton.click()) toastLog("点击失败，请在详情页手动操作");
// 系统可能再弹确认框，请核对目标应用后确认。
