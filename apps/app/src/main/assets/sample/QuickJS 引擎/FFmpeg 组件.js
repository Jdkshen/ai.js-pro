"quickjs";
// 用途：从脚本工作线程调用 FFmpeg，输出底层音视频库版本。
// 前置：在组件页安装 FFmpeg 音视频组件，无需另装 APK。
const packageName = 'org.autojs.plugin.ffmpeg';
if (!$plugins.isInstalled(packageName)) {
    console.warn('请在组件页安装 FFmpeg 音视频组件，再运行本示例。');
} else {
    const ffmpeg = $plugins.load(packageName);
    const result = ffmpeg.inProcess.exec('-version');
    if (!result || result.code !== 0) throw new Error('FFmpeg 查询版本失败，返回码 ' + (result && result.code));
    console.log(String(result.output || 'FFmpeg 加载成功').split('\n')[0]);
}
