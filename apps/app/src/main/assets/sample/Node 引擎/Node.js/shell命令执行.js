"nodejs";

const { createShell, checkAccess, isRootAvailable,
    exec, setDefaultShellOptions, Tap } = require("shell");

async function main() {
    const screen = require("plugins").getDisplayInfo();
    if (screen) {
        // 虚拟屏执行单条受限命令。向当前脚本目录写入该屏截图，不申请主屏录屏。
        const path = require("node:path").join(__dirname, "vd-" + Date.now() + ".png");
        const result = await exec('screencap -p "' + path + '"');
        if (result.code !== 0) throw new Error(result.error);
        console.log("虚拟屏 " + screen.displayId + " 截图已保存：" + path);
        return;
    }
    console.log(`是否已Root: ${await isRootAvailable()}, 是否有Root权限: ${await checkAccess('root')}, 是否有adb权限: ${await checkAccess('adb')}`);

    // 创建shell，无特殊权限
    const sh1 = createShell();
    // 执行命令并打印结果
    console.log(await sh1.exec('ls'));
    // 可以直接执行node/npm命令（在node和npm初始化完成后）
    console.log('当前内嵌 Node 版本:', process.version); // 内嵌 libnode 不等同于系统安装了 node 命令
    await sh1.exit();

    // 创建root权限的shell
    if (await checkAccess('root')) {
    const sh2 = createShell({ root: true });
    console.log(await sh2.exec('ls /'));
    // 监听shell的输出
    sh2.on('line', (line) => {
        console.log('line: ', line);
    });
    await sh2.exit();
    } else {
        console.warn('Root permission is unavailable; skipping privileged shell commands.');
    }

    // 使用adb权限执行命令（需要shizuku授权）
    if (await checkAccess('adb')) {
        console.log(await exec('ls /data/local/tmp', { adb: true }));
    } else {
        console.warn('Shizuku/ADB permission is unavailable; skipping ADB shell commands.');
    }

    // 设置默认的shell选项为开启root
    if (await checkAccess('root')) {
    setDefaultShellOptions({ root: true });
    // 使用adb权限执行input tap命令
    await Tap(100, 100);
    }
}

main().catch(console.error);
