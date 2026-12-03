"nodejs";

const { createDatastore } = require('datastore');

async function main() {
    // 每次运行使用独立示例存储，清理时只触及此次写入的数据。
    const demo = 'aijs.demo.' + process.pid + '.' + Date.now();
    const datastore = createDatastore(demo);
    const encrypted = createDatastore(demo + '.encrypted', { encryptionKey: 'ExampleOnlyKey!!' });
    try {
        await datastore.set('hello', 'world');
        console.log('get hello:', await datastore.get('hello'));
        console.log('remove hello:', await datastore.remove('hello'));
        console.log('contains hello:', await datastore.contains('hello'));

        // 对象必须能转为 JSON。同步读取适合脚本已有结果的短操作。
        await datastore.set('versions', { nodejs: process.version });
        console.log('versions:', await datastore.get('versions'));
        console.log('nodejs:', datastore.getSync('versions').nodejs);

        await datastore.edit(editor => {
            editor.set('boolKey', true).set('arrayKey', [1, '2', false]).remove('versions');
        });
        console.log(await datastore.get('arrayKey'));
        await encrypted.set('timestamp', Date.now());
        console.log('timestamp:', await encrypted.get('timestamp'));
    } finally {
        await Promise.all([datastore.clear(), encrypted.clear()]);
    }
}

main().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
