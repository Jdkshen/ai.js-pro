# 旧版 SDK 桌面入口兼容性测试

测试包 `org.aijsprobe.vdlegacy` 使用 SDK v1 工厂。插件不读取目标屏参数，也不调用宿主虚拟屏接口。三个脚本在宿主侧读取虚拟屏信息，调用同一份插件，核对插件独立进程实际绘制的窗口。

## 准备

使用 JDK 17、Android SDK 35、Build Tools 34.0.0 和已有的本机 Android 调试签名。从仓库根目录执行以下命令。

```powershell
python -X utf8 tools/fixtures/vd-legacy-launcher/build.py --sdk C:/Android --out output/vd-legacy-launcher
python -X utf8 tools/fixtures/vd-legacy-launcher/generate.py --out output/vd-legacy-launcher/tests --device-dir /sdcard/脚本/__vd40qa
```

这两个命令只在本地生成文件。测试前检查目标包名和输出路径未被其他项目占用，安装生成的 `vd-legacy-launcher.apk` 并复制三个测试脚本到对应目录。仅供测试机临时使用。

## 运行与核对

1. 启动虚拟屏，记录屏号，保留一个测试应用作为之前的任务。各脚本应串行运行，避免复用另一次测试的页面。
2. 从虚拟屏选脚本或使用 MCP 的 `vd_control` → `vdscript` 依次启动 `Rhino40.js`、`QuickJS40.js`、`Node40.js`。读取前缀为 `VD_WORKER legacy-launcher` 的日志和同目录 `resultRhino.txt`、`resultQuickJS.txt`、`resultNode.txt`。
3. 每份 JSON 应包含 `ok: true`、`closed: true`、`errors: []`。检查 `worker.pages` 三次记录的实际显示屏号、任务号、绘制尺寸、PID、UID 和关闭结果。每次新建的页面都应在插件的 `:worker` 进程绘制，与宿主应用的 UID 和 PID 不同。
4. 独立核实主屏前台任务没有切换，虚拟屏恢复此前的任务。测完只移除本次安装的包和生成的文件。

## 测试范围

| 调用 | 预期 |
| --- | --- |
| 宿主 Context 的 `startActivity(getLaunchIntentForPackage(...))` | 插件的桌面页在目标虚拟屏绘制 |
| 插件包 Context 的 `startActivity(explicit, null)` | 同一入口在目标虚拟屏绘制 |
| Application Context 的 `startActivities(new Intent[]{launcher}, null)` | 单项数组在目标虚拟屏绘制 |
| 其他包、非入口组件、额外参数、非空 options、URI、多个 Intent | 全部明确拒绝，详见 `worker.rejected` |

测试专用的 `ReceiptProvider` 只接受 AI.js Pro 的调用，使用随机票据关联本次 Activity。它不会发起界面、设置显示屏或操作其他应用。Activity 的 DecorView 进入首次绘制时记录实际显示屏和尺寸，每轮读取后只结束本次测试页，并等待 `onDestroy`。这个测试不覆盖其他应用独立服务内部自行发起的界面或系统浮窗。
