"rhino";
// 此操作会同时结束其它项目中正在运行的脚本。
if (confirm("确定停止所有正在运行的脚本吗？")) {
    engines.stopAllAndToast();
}