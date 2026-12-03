"rhino";
// 首次单独运行时创建示例文件。已有文件则直接读取其内容。
var path = "./sample-text.txt";
if (!files.exists(path)) files.write(path, "你好，AI.js Pro\n", "utf-8");

var file = open(path, "r", "utf-8");
try {
    log(file.read());
} finally {
    file.close();
}
