# dev-1801 内置 Android 13 与 Wayondroid 接入核对

2026-12-16，局域网开发通道，ARM64。沿用 internal 后端及 v5 运行组件。手机如已有 v5 和固定版 Android 13 镜像，只更新主程序即可。原实例不需要重新导入或重建。新建实例时可以指定首次语言。

## 来源与边界

交接包校验清单 36 项通过，去除换行差异后上游 540 个文件与构建工作区的 Wayondroid `99f64b19a62500f03ee3b82175fe06ebcf54299c` 对应。核对了 v5 包中 15 个运行库。手机上的 1.87 GB 镜像保留原处，使用交接包中 system.img、vendor.img 的记录与本地镜像核对，两者摘要均相同。没有把独立调试应用、镜像或第二份运行时加进主 APK。

| 环节 | 代码与产物 | 本轮结果 |
|---|---|---|
| 内置控制 | `McpAndroidVm.action` → `AndroidGuestVm` → `LiteProvider.dispatch` → `Helper` → `libvine_helper.so` | 已有。保留按需安装，操作仍绑定实例和会话 |
| 组件校验 | `LitePayload.require`、`assets/licenses/android-lite/embedded.json` | 沿用 v5，运行包 4,659,438 字节，SHA-256 为 `f463d869674d64c8c0f6fbb57344c0cab0f7be4450a43eb007a6923861df3f51` |
| 启动与旧数据 | `plugins/android-lite-runtime/build-native.py` 的 `lite_uevent_buffer`、`Rom.install/createInstance`、`GuestUevent.inspect` | v5 已在 init 前按本机容量调节。新增配置来源检查，以及导入和新建的独占暂存目录、提交前复核和原子改名。清理限于本次创建且身份一致的目录 |
| 启动诊断 | `GuestBootEvidence`、`LiteProvider.refresh/checkServices`、`AndroidGuestVm.diagnostics` | 首个明确致命错误与退出信息并列。准备阶段失败时不引用旧 kmsg。停止指令先核对目标，避免在停止前触发图形重试 |
| 语言与界面 | `GuestLocale.sync`、`PocBridge`、`flutter-ui/lib/android_guest_vm_page.dart` | 新建首次语言分为跟随手机、简体中文、镜像默认。重新启动回读实际设置，保留客体手动选择。时区单独处理 |
| 显示与输入 | `GuestSurface`、`GuestBlitter`、`GuestFloatWindow`、`LiteGpu` | 复用原生画面、浮窗和目标校验。测试使用软件渲染，不能据此判定硬件加速成功 |
| 共享目录 | `GuestFiles.publishNew`、`LiteGpu.loadBridge` | 软件渲染时按需组件的 JNI 库也按已验证路径加载。保留原子改名、禁止覆盖同名目标和路径检查，无需初始化 Vulkan |
| VMOS+、权限 | 原有专用接口 | 未改默认后端、手机权限和内核设置，没有增加对外任意命令通道 |

## MCP 调用

新建仅在确实需要新实例时调用。已有实例通过 `status` 查找并用 `select` 切换，避免每次启动都新建。以下参数均用于 `android_vm`。

```json
{"backend":"internal","action":"create","name":"中文测试","localeMode":"zh-CN"}
```

`localeMode` 仅用于 create。可选 `phone`（省略时使用）、`zh-CN`、`image`。选择镜像默认时保留客体语言。启动后从 status 获取实际的 `instanceId` 和 `sessionId`，用于 screenshot、tap、swipe、key、float、stop 等操作。暂停、恢复和重新启动后重新取会话。

- `state` 指进程状态，`bootCompleted` 指系统启动属性，`screenAvailable` 指已有可取帧。`servicesReady` 未返回时表示尚未确认。检查包括 zygote、活动、窗口、包管理服务响应。
- `health=READY` 表示已启动、服务有响应并有画面。联网、共享存储分别查看 `networkReady`、`storageReady`。交互效果要回读图像，不能只看 READY。
- `ueventConfigBytes` 是按固定镜像核验过的实例配置值，并非内核实际返回字节数。手动定制值无法核验时不填。进入失败状态可用 diagnose 读取 `lastError` 和截断后的日志。仅看到 139 时不推断一定由 ueventd 引起。

## 验证与限制

小米 8 探索版，宿主 Android 15，4 KiB 页，内置 Android 13，720 × 1280，3072 MiB，软件渲染。首次解包使用初版候选，之后停止客体，覆盖安装最终 APK，再在同一个专用测试实例上完成三轮启动与停止。约每 4 秒查询一次，秒数为从发出启动请求到首次观测到状态的时间，不能当成精确的系统内部耗时或界面操作延迟。

| 轮次 | 发现画面 | 系统已启动 | 服务及画面就绪 |
|---|---:|---:|---:|
| 初版候选，新实例 | 48.81 s | 52.86 s | 61.13 s |
| 最终包第 1 次 | 20.38 s | 24.42 s | 28.45 s |
| 最终包第 2 次 | 20.36 s | 24.40 s | 28.44 s |
| 最终包第 3 次 | 20.47 s | 24.50 s | 28.55 s |

- 真机原图确认中文桌面、应用列表、设置、HOME 及浮窗。重复显示/隐藏浮窗、暂停与恢复、过期会话、错误实例、重复 start 均已验证。语言回读 `zh-Hans-CN,en-US`，时区 `Asia/Shanghai`。新建弹窗的三个选项可见，实际启动测试用简体中文。
- 初版候选的 push 在软件渲染下返回 link EACCES。最终 APK 通过组件路径加载 JNI 后，push、files、pull 通过，94,208 字节测试文件往返 SHA-256 一致，同名传入、同名取回和越界文件名被拒绝。后两次重启均可列出原测试文件。测试结束已选回原实例，使用应用管理界面仅移除本轮创建的测试实例，原实例列表和主要参数与测试前一致。
- Android 宿主 42 项定向单测、Flutter 20 项测试、Flutter 静态检查和插件 5 项测试通过。独立 Android 测试通过 GuestUeventTest、FramePreviewTest 的 16 种组合和 GuestSurfaceTest。构建通过资源表与两个内嵌项目比对。开发包使用项目测试签名。
- 电脑端用本地 VROM 和相同内容的无压缩重封包完成全量导入和双镜像校验，Android 文件权限/状态接口由测试替身模拟。覆盖并发、取消、空间不足及目录冲突。未直接导入他人手机上的整包。
- 小米 8 的原生配置为 16 MiB，真机未复现交接设备的 8 MiB 上限。在独立临时目录里编译并执行 v5 同一段适配函数，通过限制测试套接字请求量模拟较小上限。16 MiB 不改、8 MiB 适配、重复执行、3 MiB 适配、探测失败、提交失败、恢复 16 MiB 共 7 项通过。未对真实客体强设容量。交接包原日志另行回放，保留 `Could not open uevent socket` 与 139。
- 本次没有替换 v5 的 AF_UNIX 探测实现，也没有增加实际 NETLINK bind 测量和独立的原始 rc 备份恢复工具。标记和固定镜像哈希仅用于识别与校验。未覆盖原故障机、16 KiB 页、旧实例实际迁移、中途杀 helper、手动更换客体语言、第三方 APK 安装、GPU、音频、外网访问、旋转及多指长稳。软件渲染切页仍可能需要数秒，未做提速承诺。

## 构建、交付与回退

用 JDK 17、Flutter 3.47.7 构建。按项目构建说明配置缓存和签名。先执行 `tools/flutter-poc/build-aot.ps1 -Offline`，再用 `tools/flutter-poc/build-release-candidate.ps1 -TestSigning -NoUsbDiscovery -VersionCode 1801 -VersionName dev-1801` 构建。运行 `tools/check-resource-table-parity.mjs` 核对 dev-1800、模板和项目，真机验证后用 `tools/publish.ps1 -SkipBuild` 发布已验证文件。

- 局域网 `AI-js-Pro-Flutter-dev-1801.apk` 共 110,537,506 字节，编译结果、小米 8 的安装文件、清单及完整 HTTP 下载 SHA-256 均为 `f9ae7fc0cae3642035f69efad8245cc48f72bf91ed14cc128e6a9215aa3fa291`。
- 对应的运行组件源码和构建资料 `android-lite/AIjsPro-AndroidLite-5-dev-1801-source.zip` 已回读，SHA-256 为 `8c1545e7f21385e733f9364212a6a04b8a5ffa5c34959b44b272f4e66f6f0c23`。保留第三方声明。仅在局域网开发通道测试，未进行公开分发许可评估或 GitHub 发布。
- 回退时先停止虚拟机，保留原实例、系统镜像和 v5 运行组件。对本轮宿主改动做源代码回退后，用同一签名和更高版本号构建覆盖更新。不要通过卸载、清数据、删除实例或删除 stamp 来降级。遇到配置冲突先保留现场，核对对应镜像和本机初始化记录。

