"quickjs";
// 使用私有临时文件演示全局 open、io.open 和 files.open。
const JavaFile = Java.type('java.io.File');
const temp = JavaFile.createTempFile('quickjs-io-', '.txt', context.getCacheDir());
const path = String(temp.getAbsolutePath());

try {
    const writer = open(path, 'w');
    try {
        writer.writeline('第一行');
        writer.writelines(['第二行', '第三行']);
    } finally {
        writer.close();
    }

    const reader = io.open(path, 'r');
    try {
        const first = reader.readline();
        const partial = reader.read(2);
        const remainder = reader.read();
        if (String(first) !== '第一行' || String(partial) !== '第二') {
            throw new Error('逐行读取与定长读取的游标不一致');
        }
        console.log('首行 ' + first + '，下一行前两个字 ' + partial + '，剩余 ' + JSON.stringify(remainder));
    } finally {
        reader.close();
    }

    const appender = files.open(path, 'a');
    try {
        appender.writeline('追加行');
    } finally {
        appender.close();
    }

    const linesReader = files.open(path, 'r');
    try {
        const lines = Array.from(linesReader.readlines(), String);
        if (lines.join(',') !== '第一行,第二行,第三行,追加行') {
            throw new Error('文件内容不符：' + JSON.stringify(lines));
        }
        console.log('QUICKJS_IO_SAMPLE_OK', lines);
    } finally {
        linesReader.close();
    }
} finally {
    files.remove(path);
}
