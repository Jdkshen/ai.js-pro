# 虚拟屏插件独立进程验收

测试包 `org.aijsprobe.vdworker` 只在测试机上按需安装。工厂对象运行在 AI.js Pro 脚本进程。插件的 `.WorkerService` 和 `.PluginActivity` 运行在另一个应用 UID 的 `:worker` 进程。该包无网络、悬浮窗或无障碍权限。

## 生成测试包和脚本

需要 JDK 17、Android SDK 35、Build Tools 34.0.0 和本机默认 Android 调试签名。仓库根目录运行以下命令，按需替换输出目录和手机上的测试目录。生成器只写电脑本地文件。

```powershell
python tools/fixtures/vd-worker-plugin/build.py --out output/vd-worker
python -X utf8 tools/probes/vd-worker-scripts.py --out output/vd-worker/tests --device-dir /sdcard/脚本/__vd39qa
```

1. 在测试机安装 `vd-worker-plugin.apk`。将三份 JS 放入专用临时目录，确认该目录可写。请勿将用户文件命名为 `resultRhino.txt`、`resultQuickJS.txt` 或 `resultNode.txt`，每次测试会覆盖对应输出。
2. 在虚拟屏里先开一个应用作对照。通过「虚拟屏 → 运行脚本」或 MCP 的 `vd_control` → `vdscript` 依次启动 `Rhino39.js`、`QuickJS39.js`、`Node39.js`。每次取新的 `vdstatus.displayId`，核对结果日志和对应 JSON 的 `screen.displayId`。
3. 每次核实 `ok`、`worker`、`closed` 和 `errors`。三个脚本默认仅请求插件关闭本轮创建的独立任务。需要截图时，生成命令加 `--keep-page`，脚本会保留当前测试页。截完点「关闭测试页」再跑下一项。
4. 用 Android 系统任务列表对照两个显示屏各自的前台应用。脚本回执只证明插件页的目标屏和任务，不能单独证明主屏始终未切换。结束时移除测试文件和本轮临时安装的测试包。

## 验证内容

- SDK v2 自动绑定明确声明协议的服务。独立进程读取 `com.jdkshen.aijspro.vd.TARGET` 中的屏号和尺寸，用 `DisplayManager` 和绑定目标屏的 Context 实测。
- 服务仅通过宿主传递的 `Messenger` 请求打开自身标准桌面入口。没有目标屏、协议或启动回执时报告失败，不自行启动主屏界面。
- 在插件页布局完成后检查实际显示屏号、窗口尺寸、任务号，回读双方 UID、PID、包名和进程名。
- 使用工厂收到的两个 Context 分别尝试绑定未声明协议的 `.LegacyService`，均应报告 `VD_PLUGIN_PROTOCOL_REQUIRED`。
