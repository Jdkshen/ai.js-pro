"rhino";
// 只上传本示例生成的测试文本，不读取用户存储根目录中的文件。
var uploadFile = files.path('./upload-demo-' + Date.now() + '.txt');
var uploadUrl = 'https://httpbin.org/post';
if (!files.create(uploadFile)) throw new Error("无法创建上传示例文件");
try {
    files.write(uploadFile, 'AI.js Pro multipart upload demo\n');
    console.show();
    // 1. 文件对象
    sendOpenedFile(1, {});
    // 2. 指定文件名
    send(2, { file: ["upload-demo.txt", uploadFile] });
    // 3. 指定文件名和 MIME 类型
    send(3, { file: ["upload-demo.txt", "text/plain", uploadFile] });
    // 4. 文件对象和普通字段
    sendOpenedFile(4, { aKey: "aValue" });
} finally {
    files.remove(uploadFile);
}

function sendOpenedFile(index, fields) {
    var file = open(uploadFile);
    try {
        fields.file = file;
        send(index, fields);
    } finally {
        file.close();
    }
}

function send(index, fields) {
    var res = http.postMultipart(uploadUrl, fields);
    var body = res.body.string();
    if (res.statusCode < 200 || res.statusCode >= 300) {
        throw new Error("例子 " + index + " 上传失败，HTTP " + res.statusCode);
    }
    log("例子 " + index + "：" + body);
}
