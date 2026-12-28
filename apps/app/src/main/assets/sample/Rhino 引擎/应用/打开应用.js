"rhino";
var appName = rawInput("请输入应用名称");
if (appName == null || !appName.trim()) exit();
appName = appName.trim();
if (!launchApp(appName)) toastLog("未能打开应用：" + appName);