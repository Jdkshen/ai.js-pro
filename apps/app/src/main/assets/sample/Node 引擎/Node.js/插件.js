"nodejs";

const plugins = require('plugins');

async function main() {
    const packageName = 'org.autojs.plugin.ffmpeg';
    if (!plugins.isInstalled(packageName)) {
        console.warn('请在组件页安装 FFmpeg 音视频组件，再运行本示例。');
        return;
    }
    const ffmpeg = await plugins.load(packageName);
    const result = await ffmpeg.inProcess.exec("-version");
    if (!result || result.code !== 0) throw new Error('FFmpeg 查询版本失败，返回码 ' + (result && result.code));
    console.log(String(result.output || 'FFmpeg 加载成功').split('\n')[0]);
}

main().catch(console.error);
