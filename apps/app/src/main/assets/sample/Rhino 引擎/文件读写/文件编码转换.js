"rhino";
var source = "./sample-text.txt";
var target = "./converted-gbk.txt";
if (!files.exists(source)) files.write(source, "你好，AI.js Pro\n", "utf-8");

// 小文本可直接整体读取。处理大文件可参考逐行转换示例。
var text = files.read(source, "utf-8");
files.write(target, text, "gbk");
log("GBK 文件已保存到 " + files.path(target));
