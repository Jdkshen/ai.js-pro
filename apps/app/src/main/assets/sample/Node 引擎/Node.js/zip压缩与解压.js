"nodejs";

const { zipDir, zipFile, zipFiles, unzip, open } = require("zip");
const { mkdtemp, writeFile, mkdir } = require("fs").promises;

main().catch(error => {
    console.error(error);
    process.exitCode = 1;
});

async function main() {

    // 每次单独创建目录，保留压缩产物供检查。
    const root = await mkdtemp(require("path").join(__dirname, "zip-demo-"));
    const dir = root + "/zip_test/";
    const out = root + "/zip_out/";
    await mkdir(dir);
    await mkdir(out);
    await writeFile(dir + "1.txt", "Hello, World");
    await writeFile(dir + "2.txt", "GoodBye, World");
    await writeFile(dir + "3.txt", "AI.js Pro");

    // 1. 压缩文件夹
    // 压缩后的文件路径
    const zp = out + '未加密.zip';
    await zipDir(dir, zp);

    // 2. 加密压缩文件夹
    const encryptedZipFile = out + '加密.zip';
    await zipDir(dir, encryptedZipFile, {
        password: 'Auto.js Pro'
    });

    // 3. 压缩单个文件
    const zipSingleFile = out + '单文件.zip'
    await zipFile(dir + '1.txt', zipSingleFile);

    // 4. 压缩多个文件
    const zipMultiFile = out + '多文件.zip';
    const fileList = [dir + '1.txt', dir + '2.txt']
    await zipFiles(fileList, zipMultiFile);

    // 5. 解压文件
    await unzip(out + '未加密.zip', out + '未加密/');

    // 6. 解压加密的zip
    await unzip(out + '加密.zip', out + '加密/', {
        password: 'Auto.js Pro'
    });

    // 7. 从压缩包删除文件
    const z = open(out + '多文件.zip');
    await z.removeFile('1.txt');

    // 8. 为压缩包增加文件
    await z.addFile(dir + '3.txt');
    console.log("压缩和解压完成：" + out);
}
