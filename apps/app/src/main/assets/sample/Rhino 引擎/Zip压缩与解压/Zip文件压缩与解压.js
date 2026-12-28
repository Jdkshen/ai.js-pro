"rhino";
// 每次单独创建目录，保留压缩产物供检查。
let root = $files.path("./zip-demo-" + Date.now()) + "/";
let dir = root + "zip_test/";
let out = root + "zip_out/";
if (!$files.create(root) || !$files.create(dir) || !$files.create(out)) {
    throw new Error("无法新建示例目录：" + root);
}
$files.write(dir + "1.txt", "Hello, World");
$files.write(dir + "2.txt", "GoodBye, World");
$files.write(dir + "3.txt", "AI.js Pro");

// 1. 压缩文件夹
// 压缩后的文件路径
let zipFile = out + '未加密.zip';
$zip.zipDir(dir, zipFile);

// 2. 加密压缩文件夹
let encryptedZipFile = out + '加密.zip';
$zip.zipDir(dir, encryptedZipFile, {
    password: 'Auto.js Pro'
});

// 3. 压缩单个文件
let zipSingleFile = out + '单文件.zip'
$zip.zipFile(dir + '1.txt', zipSingleFile);

// 4. 压缩多个文件
let zipMultiFile = out + '多文件.zip';
let fileList = [dir + '1.txt', dir + '2.txt']
$zip.zipFiles(fileList, zipMultiFile);

// 5. 解压文件
$zip.unzip(out + '未加密.zip', out + '未加密/');

// 6. 解压加密的zip
$zip.unzip(out + '加密.zip', out + '加密/', {
    password: 'Auto.js Pro'
});

// 7. 从压缩包删除文件
let z = $zip.open(out + '多文件.zip');
z.removeFile('1.txt');

// 8. 为压缩包增加文件
z.addFile(dir + '3.txt');
console.log("压缩和解压完成：" + out);
