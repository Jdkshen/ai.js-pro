"nodejs";

const { accessibility } = require("accessibility");
main();

async function main() {
    if (require("plugins").getDisplayInfo()) {
        if (!accessibility.status().ready) {
            console.warn('读取虚拟屏节点需要无障碍服务，请先在手机上手动开启。');
            return;
        }
    } else {
        await accessibility.enableService({ toast: true });
    }
    const root = await accessibility.root();
    console.log(root);
    const target = root && root.tree().find(it => it.clickable);
    if (target) console.log(await target.click());
    else console.log("当前屏幕未暴露可点击的无障碍节点");
}