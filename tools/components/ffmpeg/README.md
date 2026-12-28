# FFmpeg 音视频组件 1.0.0

适用于 AI.js Pro dev-1829 及以上、arm64-v8a。组件 ID 为 `ffmpeg`。支持 Rhino、QuickJS 和 Node.js。使用 FFmpegKit Audio 6.0.1，运行时报告 FFmpeg n6.0，适合提取音轨和音频转码。视频编码器是否存在取决于编译选项，可执行 `-encoders` 查询。

## 手动安装

1. 先安装 AI.js Pro 主程序。把 `ffmpeg-component-1.0.0.zip` 原样复制到手机下载目录，保留 ZIP 格式。
2. 在 AI.js Pro 打开「组件」，下滑到「从 zip 安装」。路径填 `/sdcard/Download/ffmpeg-component-1.0.0.zip`，组件 ID 填 `ffmpeg`。首次安装不用勾覆盖。
3. 安装后重启正在使用旧组件的脚本。若提示进程已加载旧版，退出应用再打开。
4. 运行「QuickJS 引擎 / FFmpeg 组件.js」或「Node 引擎 / Node.js / 插件.js」。日志中应能看到 `ffmpeg version`。
5. Rhino 的「任务 / 视频文件提取mp3文件.js」会先询问是否登记视频打开任务。确认后用 AI.js Pro 打开可读的视频，脚本在原文件旁生成 `.mp3`。已有同名输出会保留。对于无法解析为本地文件路径的文档 URI，请先把视频存入可读写目录。

只有已包含此版本的下载源才能在线安装。随 ZIP 生成的 `components.json` 仅用于独立验包，只有一个组件，不要覆盖包含其他组件的清单。

## 脚本调用

兼容完整包名 `org.autojs.plugin.ffmpeg`。已启用的文件组件优先。如果只有已注册的旧插件 APK，可用完整包名加载它。短名 `ffmpeg` 专指文件组件。下述接口由组件提供，示例应在脚本工作线程使用。执行期间会等待命令完成，避免从安卓界面主线程调用。

Rhino 与 QuickJS 共用以下调用，换用相应引擎首行即可。把文件路径换成自己可访问的路径。

```js
"quickjs";
const id = "org.autojs.plugin.ffmpeg";
if (!$plugins.isInstalled(id)) throw new Error("请先安装 FFmpeg 组件");
const kit = $plugins.load(id);
const result = kit.inProcess.exec([
    "-n", "-i", "/sdcard/Download/输入 视频.mp4",
    "-vn", "-c:a", "libmp3lame", "/sdcard/Download/输出 音频.mp3"
]);
if (result.code !== 0) throw new Error(result.output);
console.log("提取完成", result.durationMs);
```

Node.js 的插件加载和方法调用可以用 `await`。

```js
"nodejs";
const plugins = require("plugins");
async function run() {
    const kit = await plugins.load("org.autojs.plugin.ffmpeg");
    const result = await kit.inProcess.exec("-version");
    if (result.code !== 0) throw new Error(result.output);
    console.log(result.output.split("\n")[0]);
}
run().catch(console.error);
```

- `inProcess.exec(command)` 和 `exec(command)` 接受字符串或字符串数组。文件路径含空格、引号时推荐数组。直接调用 FFmpeg 的原生接口，不解释管道、重定向或 Shell 变量。
- 默认追加非交互和禁止覆盖选项。仅在确实要替换目标时显式传 `-y`。FFmpeg 返回码放在 `code`，0 表示命令成功。返回值还包括 `durationMs`、`cancelled`、`output` 和 `truncated`。输出最多保留末尾 16,384 个字符。实际业务应检查输出文件。加载、传参和 Java 层错误会抛异常。
- 仅本轮验证过的入口和场景有实测保证。未对旧插件全部扩展接口、后台任务注册、所有编解码器和所有机型作兼容承诺。

## 维护与复现

在仓库根目录设置 JDK 17、`ANDROID_HOME`，安装 Android API 35 及 Build Tools 36.0.0。运行以下命令。

```sh
python tools/components/build-ffmpeg-component.py --cache .artifacts/ffmpeg-download --out .artifacts/ffmpeg-component-pack-local
node tools/components/verify-component.mjs .artifacts/ffmpeg-component-pack-local/ffmpeg-component-1.0.0.zip --id ffmpeg --version 1.0.0
node modules/engine/src/test/js/ffmpeg-plugin-contract.js
```

构建器固定了 Maven 依赖和许可文本摘要，检查 arm64 原生库的 ELF 装载段对齐，并把许可与上游源码说明放在 ZIP 内的 `assets/licenses/`。SDK 来自 [FFmpegKit Audio](https://github.com/maxrave-dev/ffmpeg-kit-16KB) 和 [smart-exception](https://github.com/tanersener/smart-exception)。发布到公共源前，应一并复核相应版本的许可证、对应源码与再分发材料。
