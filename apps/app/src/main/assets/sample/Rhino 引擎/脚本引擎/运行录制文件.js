"rhino";
var path = files.path("./test.auto");
if (!files.isFile(path)) {
    toastLog("请先将录制文件保存为当前目录下的 test.auto");
    exit();
}
engines.execAutoFile(path);
