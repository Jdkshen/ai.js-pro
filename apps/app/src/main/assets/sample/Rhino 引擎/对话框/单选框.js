"rhino";
var engineNames = ["Rhino", "QuickJS", "Node.js"];
var index = dialogs.singleChoice("请选择脚本引擎", engineNames, 0);
toast(index == null || index < 0 ? "未选择" : "选择了第" + (index + 1) + "个选项：" + engineNames[index]);
