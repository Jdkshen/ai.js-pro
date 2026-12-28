"rhino";
if ($plugins.getDisplayInfo()) {
    // 虚拟屏不运行交互 Shell。文件 API 可在本脚本的工作目录列出示例。
    console.show();
    console.log("虚拟屏使用文件 API 列目录：" + files.cwd());
    console.log(files.listDir(files.cwd()));
} else {
    var sh = new Shell(false);
    sh.setCallback({
        onOutput: function(str) {
            print(str);
        }
    })
    console.show();
    sh.exec("cd /sdcard/");
    sh.exec("ls .");
    sh.exitAndWaitFor();
}
