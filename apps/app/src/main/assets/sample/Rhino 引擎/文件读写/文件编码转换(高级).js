"rhino";
var source = "./sample-text.txt";
var target = "./converted-gbk-lines.txt";
if (!files.exists(source)) files.write(source, "你好，AI.js Pro\n逐行编码示例\n", "utf-8");
convert(source, "utf-8", target, "gbk");
log("GBK 文件已保存到 " + files.path(target));

/**
 * fromFile: 源文件路径
 * fromEncoding: 源文件编码
 * toFile: 输出文件路径
 * toEncoding: 输出文件编码
 */
function convert(fromFile, fromEncoding, toFile, toEncoding) {
    var input = open(fromFile, "r", fromEncoding);
    var output = null;
    try {
        output = open(toFile, "w", toEncoding);
        var line;
        while ((line = input.readline()) != null) {
            output.writeline(line);
        }
    } finally {
        input.close();
        if (output) output.close();
    }
}
