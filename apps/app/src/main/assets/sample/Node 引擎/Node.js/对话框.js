"nodejs";

const dialogs = require('dialogs');
const { buildDialog, showDialog } = dialogs;
const { viewFile } = require('app');
const { showToast } = require("toast");

const samples = [
    { title: '确认框与提示框', func: confirm },
    { title: '单选框', func: singleChoice },
    { title: '多选框', func: multiChoice },
    { title: '输入和进度条对话框', func: inputUrlAndDownload },
    { title: '悬浮对话框', func: floatingDialog },
];

async function main() {
    const hold = $autojs.keepRunning();
    try {
        const position = await dialogs.showSelectDialog("请选择演示功能", samples.map(it => it.title));
        if (position >= 0) {
            await samples[position].func();
        }
    } finally {
        $autojs.cancelKeepRunning(hold);
    }
}

async function confirm() {
    const show = await dialogs.showConfirmDialog("是否要显示一个提示对话框？");
    if (show) {
        await dialogs.showAlertDialog("这是一个提示对话框");
    }
}

async function singleChoice() {
    const items = ["男", "女", "其他", "保密"];
    const which = await dialogs.showSingleChoiceDialog("请选择性别", items, -1, {
        positive: "确定",
        negative: "取消",
    });
    showToast(which < 0 ? "未选择" : `选择的是第${which + 1}个选项: ${items[which]}`);
}

async function multiChoice() {
    const dialog = await buildDialog({
        title: "喜欢的水果有",
        items: ["苹果🍎", "香蕉🍌", "菠萝🍍", "椰子🥥"],
        itemsSelectMode: 'multi',
        positive: "确定",
        negative: "取消"
    });
    // 取消后也会收到空的 multi_choice 事件，只提示一次。
    let canceled = false;
    dialog.on('cancel', () => {
        canceled = true;
        showToast("选择取消");
    }).on("multi_choice", (indices, texts) => {
        if (!canceled) showToast(`选择的选项是${indices}, 内容为${texts}`);
    });
    const dismissed = new Promise(resolve => dialog.on("dismiss", resolve));
    await dialog.show();
    await dismissed;
}

async function inputUrlAndDownload() {
    const url = await dialogs.showInputDialog("请输入要下载的文件url", "https://picsum.photos/1920/1080");
    if (url == null) return;
    if (!url.trim()) {
        showToast("输入为空");
        return;
    }
    const dialog = await showDialog({
        title: "文件下载中",
        progress: { max: 100, showMinMax: true },
        cancelable: false,
    });
    const file = require('path').join(__dirname, `pic-${Date.now()}.jpg`);
    try {
        await downloadFile(url.trim(), file, percent => dialog.setProgress(percent));
    } catch (error) {
        showToast(`下载失败: ${error}`);
        throw error;
    } finally {
        dialog.dismiss();
    }
    showToast(`文件已下载到${file}`);
    viewFile(file);
}

async function floatingDialog() {
    // showDialog 在窗口显示后就返回，改用等待用户关闭的提示框，避免两个窗口重叠。
    await dialogs.showAlertDialog("悬浮窗对话框", {
        content: "需要悬浮窗权限才能显示",
        type: 'overlay',
        positive: 'OK'
    });
    await dialogs.showMultiChoiceDialog("悬浮窗多选框", ["选项1", "选项2"], [], {
        type: 'overlay',
    });
}

async function downloadFile(url, file, onProgress) {
    const { pipeline } = require('node:stream/promises');
    const { Transform } = require('node:stream');
    const axios = require('axios');
    const fs = require('fs');
    const response = await axios.get(url, { responseType: 'stream' });
    const totalSize = Number(response.headers['content-length']);
    let receivedSize = 0;
    await pipeline(response.data, new Transform({
        transform(chunk, encoding, callback) {
            receivedSize += chunk.length;
            try {
                if (Number.isFinite(totalSize) && totalSize > 0) {
                    onProgress(Math.min(100, Math.floor(receivedSize * 100 / totalSize)));
                }
            } catch (error) {
                callback(error);
                return;
            }
            callback(null, chunk);
        }
    }), fs.createWriteStream(file));
}

main().catch(console.error);
