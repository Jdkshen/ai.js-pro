"rhino";
// 使用 FFmpeg 组件或已安装的同名插件。直接运行会在确认后登记视频打开任务。
const pluginPackage = 'org.autojs.plugin.ffmpeg';
if (!$plugins.isInstalled(pluginPackage)) {
    console.warn('请在组件页安装 FFmpeg 音视频组件，暂未添加任务。');
    exit();
}
// 普通脚本可能没有 Activity，使用宿主默认弹窗策略。

// 获取Intent参数，用于获取要处理的文件路径等参数
const intent = $engines.myEngine().execArgv.intent;
// 若Intent不为空，则是打开外部文件触发的脚本执行
if (intent) {
    // 处理视频提取mp3文件
    handleIntent(intent);
    exit();
}

// 否则为直接运行脚本
// 直接运行的情况，我们将本脚本添加到任务中

// 获取本脚本路径
const source = $engines.myEngine().getSource().toString();
// 查看文件的Action
const action = 'android.intent.action.VIEW';
// 查询是否已经在任务中
const tasks = $work_manager.queryIntentTasks({
    action: action,
    path: source
});
// 已经在任务中了，提示用户并退出
if (tasks && tasks.length > 0) {
    showTaskTips();
    exit();
}
// 否则将自己添加到任务中：查看视频文件触发
if (typeof activity === "undefined" && !floaty.checkPermission()) {
    toastLog("请先允许 AI.js Pro 显示悬浮窗，再确认视频打开任务。");
    exit();
}
if (!confirm("添加视频打开任务", "用 AI.js Pro 打开视频时，在原文件旁生成 MP3。已有文件不会覆盖。")) exit();
const task = $work_manager.addActivityIntentTask({
    path: source,
    action: action,
    dataType: "video/*"
});
if (!task && !$work_manager.queryIntentTasks({ action: action, path: source }).length) {
    throw new Error("视频打开任务未添加，请检查任务管理");
}
showTaskTips();
exit();

function handleIntent(intent) {
    // 加载ffmpeg插件
    let ffmpeg;
    try {
        ffmpeg = $plugins.load(pluginPackage);
    } catch (e) {
        console.error(e);
        alert("请检查 FFmpeg 组件或插件版本");
        exit();
    }
    // 从Intent中获取要处理的文件的路径
    const path = $app.getPathFromUri(intent.data);
    if (!path || !files.isFile(path)) {
        alert("无法获取文件路径", intent);
        exit();
    }
    const mp3Path = path + ".mp3";
    if (files.exists(mp3Path)) {
        alert("已存在同名 MP3，未覆盖", mp3Path);
        return;
    }
    if (/["\\\r\n]/.test(path)) throw new Error("请先移除文件路径中的引号、反斜杠或换行");
    const result = ffmpeg.inProcess.exec(`-nostdin -n -i "${path}" -vn "${mp3Path}"`);
    if (result.code === 0 && files.isFile(mp3Path) && new java.io.File(mp3Path).length() > 0) {
        if ($plugins.getDisplayInfo()) {
            alert("提取mp3成功", mp3Path);
            return;
        }
        alert("提取mp3成功", `文件路径${mp3Path}，已复制到剪贴板`);
        setClip(mp3Path);
        $app.viewFile(mp3Path);
    } else {
        alert("提取mp3失败", JSON.stringify(result));
    }
}

function showTaskTips() {
    alert("任务已经添加，请在文件管理器中使用其他应用打开视频文件")
}