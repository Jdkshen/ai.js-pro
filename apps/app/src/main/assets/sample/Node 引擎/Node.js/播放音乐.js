"nodejs";

const media = require('media');
const {delay} = require('lang');

// 音乐链接
const url = 'https://music.163.com/song/media/outer/url?id=1309394512.mp3';
async function main() {
    // 使用链接播放音乐
    await playByUrl();

    // 使用本地文件播放音乐
    await playByFile();
}

async function playByUrl() {
    const player = await media.playMusic(url);
    try {
        console.log('时长: ', player.duration);
        console.log('当前位置: ', player.currentPosition);
        // 10秒后暂停音乐
        await delay(10000);
        player.pause();

        await delay(2000);
        // 2秒后调节进度到60秒位置，并继续音乐
        player.start();
        await player.seekTo(60 * 1000);

        // 10秒后结束音乐
        await delay(10000);
        player.stop();
    } finally {
        player.release();
    }
    console.log("播放Url结束");
}

async function playByFile() {
    // 下载链接到本地并播放音乐
    const file = require('path').join(__dirname, 'music-demo-' + Date.now() + '.mp3');
    console.log("下载文件中...");
    await download(url, file);
    console.log("下载成功:", file);

    // 扫描音乐文件加入媒体库（也可以用于扫描图片加入相册）
    // 这一步和播放音乐无关，不需要这行也能播放，仅为演示加入媒体库代码
    media.scanFile(file);

    // 本地文件需要用绝对路径，指定音量为0.8，循环播放为false
    const player = await media.playMusic('file://' + file, 0.8, false);
    try {
        // 播放时保持屏幕常亮
        player.setScreenOnWhilePlaying(true);
        // 等待播放结束
        await player.awaitForCompletion();
    } finally {
        player.release();
    }
    console.log("播放本地文件结束");
}

async function download(url, file) {
    const { pipeline } = require('node:stream/promises');
    const axios = require('axios');
    const fs = require('fs');
    const response = await axios.get(url, { responseType: 'stream', timeout: 30000 });
    const target = fs.createWriteStream(file, { flags: 'wx' });
    let created = false;
    target.once('open', () => { created = true; });
    try {
        await pipeline(response.data, target);
    } catch (error) {
        if (created) await fs.promises.unlink(file).catch(() => {});
        throw error;
    }
}

main().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
