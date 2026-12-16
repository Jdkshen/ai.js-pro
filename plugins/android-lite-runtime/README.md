# AI.js Pro 内置 Android 运行时

## dev-1795 手机与系统、应用权限

运行组件仍为 v5。宿主监听默认网络，更新客体有线网络的 IPv4 DNS 并回读结果。手机与客体的网络验证状态独立显示。共享下载目录里的单个文件可交给手机系统分享，蓝牙配对在手机上完成。

「手机与系统」可以同步或还原字体比例、深浅色与时间格式。通过「应用权限」检查已安装应用，进入客体系统授权页。授权需由用户确认。客体未提供手机 SIM、蓝牙控制器直通或 Magisk 服务。

## dev-1794 客体管理和硬件预览

沿用 v5 的 15 个运行库和既有数据盘，不必重装组件。打开内置虚拟机，等桌面就绪，在「参数」中启用「客体 Root 管理」。授权仅限当前实例和本次会话，暂停、重启或退出后失效。服务核验运行组件使用应用 UID，再在客体读取虚拟 UID。此开关只允许验证身份、设置三项动画倍率、恢复该实例的原倍率。未向客体应用提供 su，也没有增加通用命令执行或 MCP 开关。共享权限边界同下，仍请仅运行可信应用。

开启管理不会自动修改动画。选择「动画 0.5×」时先按实例保存原值，写完回读并校验。关闭管理只撤权，动画设置会保留。若要撤销，重新开启管理并选择「恢复原值」。缩短过渡时间不会改变客体 GPU 驱动或实际帧率。

内置实例的主页及全屏使用 Flutter 纹理。首次绑定传入 Surface，会话变化、后台退场和尺寸变化后须重新绑定并取完整帧。预览在独立线程用独立的 OpenGL ES 上下文提交，静态帧只检查序号，失败时保留 JPEG 路径。普通截图仍为 PNG。surfaceStats.composition 为 egl 表示本次会话曾通过 EGL 向纹理提交成功，active 表示当前绑定，frameSource 标明像素来源。lastMs 和 averageMs 仅统计有新画面的读帧、绘制及提交，不含 Flutter 合成和最终上屏等待。Android 17 的 G925 继续使用客体软件渲染。

## dev-1793 的交互预览和系统语言

运行库仍使用 v5，不重装组件或系统。预览请求可以传 `preview:true,fast:true,sinceSeq`。首帧与丢帧后使用 -1，成功时只返回一个 JPEG 文件描述符，或用 `unchanged:true` 表示沿用同一会话的已显示帧。未指定 fast 的增量预览以及普通截图继续使用 PNG。切换会话、切换格式或丢失本地画面时禁止沿用原图。预览在锁外编码，滑动间隔可以继续读取画面。点击和滑动仍按客体原始像素定位。

Android 13 客体开机后从手机读取语言与时区。未自定义的英语（美国）和 UTC 分别跟随手机。保留用户在客体里选择的其他语言、时区和语言顺序。状态中的 regional 是最近一次同步结果，cached 表示复用上次记录，不代表再次读取了客体。仅在客体内执行独立的 guest/GuestRegionalSettings.java，主程序通过 Gradle 的 dexAndroidLiteRegion 编译它，无需安装 APK。系统设置和第三方应用的实际翻译取决于各自内置的语言资源。

## dev-1792 与按需运行组件 v5

AI.js Pro 自带管理界面与私有服务。ARM64 运行库独立下载，使用应用内的「下载运行组件」或 MCP 的 android_vm 操作 install_runtime。无需安装第二个 APK。dev-1791 的数据盘可以直接用，首次使用仍需下载或导入系统包。仅运行可信组件、镜像和应用。运行组件和客体与宿主共享应用权限，无独立 UID 边界。

按下节的 prepare-embedded.py 参数生成 AIjsPro-AndroidLite-5.zip 和对应源码包。只将 embedded/assets 及 Java 源码编入开发包。更新运行库后在编译宿主之前重新生成清单，局域网发布时将匹配的 ZIP 放入 android-lite 目录，禁止覆盖已发布的同版本组件。主程序内置包长度、SHA-256 和逐库哈希。下载后核验并原子安装到应用私有目录，只读运行。该开发通道不适用于禁止动态运行本地程序的系统或分发渠道。

Android 17 的 G925 在自动模式使用软件渲染。此组合实测硬件探测通过但客体 ANGLE 在创建首帧时崩溃。其他设备保留原有图形选择。客体存储控制通道使用 FUSE 7.13 的普通读取方式，不需要 splice，保留实际挂载检查。

## dev-1791 与内置运行时 v4（历史）

主程序包含运行时。系统镜像 android13-arm64-1.vrom 作为数据首次下载或手动导入，后续启动复用。运行时只在独立的 :lite 进程中加载，私有 Provider 和服务不对其他应用导出。客体共享手机内核和 AI.js Pro 的应用权限，只应加载可信的镜像和应用。旧版单独安装的运行组件有独立数据目录，升级不会删除或迁移那里已有的实例。

原生构建沿用下文 Wayondroid 和 GPU 的校验流程。准备好源码、NDK 与图形依赖后，在本目录运行 `python -B prepare-embedded.py --lab <工作目录> --source <Wayondroid目录> --sdk <AndroidSDK目录>`。运行时使用 15 个 ARM64 库。为避免覆盖引擎依赖，只有图形后端使用改名为 libc++_litevm.so 的运行库。embedded.json 记录成品哈希，gpu-manifest.json 记录改名前的来源。Gradle 校验库集合与 SHA-256。软件包内保留许可，构建目录生成配套源码。

启动前探测手机可用的接收缓冲，只在客体目录适配 ueventd 配置。前台预览按实例、会话和帧序号复用静止画面。MCP 截图仍返回完整图像。

## 以下为独立组件旧版说明

这是独立安装的 Android ARM64 测试组件。应用通过自身 UID 启动 Wayondroid 的 rootless 后端，支持软件渲染和可选的 gfxstream 图形组件，要求 Android 10 及以上的 ARM64 宿主。客体系统使用单独提供的 `android13-arm64-1.vrom`。镜像、用户数据和签名密钥均不随源码发布。运行环境共享宿主内核和组件应用的权限，只应加载受信任的镜像和应用。构建成功后仍需在目标手机上验证客体启动。

## dev-1790 与运行组件 v3

- 共享文件存放在每个实例自己的 `/storage/emulated/0/Download/AIjsPro`。手机端经系统文件选择器传入或另存，MCP 经操作目录读写。仅接收普通文件，单个文件不超过 512 MiB，默认禁止覆盖。
- 安装时把单个 APK 送入客体包管理器的标准输入，核验包名和版本。安装成功与启动验证分开记录。拆分 APK 和 XAPK 不适用。
- 网络随组件进程使用手机获准访问的网络，开机时读取当前连接的 IPv4 DNS。更换网络或首次开放联网权限后重启实例。若 LineageOS 限制了该组件，在系统应用信息的流量用量页确认「允许网络访问」和 Wi-Fi。不会自动打开系统开关。
- 运行中的状态按需查询客体存储挂载、默认网络、DNS 配置和宿主网络验证状态。尚未取得结果时省略相应字段。联网就绪无法保证任意站点可达。
- 图形模式可选自动、软件和 gfxstream。自动模式下 GPU 启动失败可回退一次。只有 `gpuFrame` 和 `frameSource` 能说明当前输出帧使用的路径，具体机型以截图和实际运行验证为准。

## Windows 构建

使用 JDK 17、Python 3.9 以上、Android SDK Platform 35、Build Tools 36.0.0、NDK 28.2.13676358。设置 JAVA_HOME，准备本机已有的 Android debug.keystore。宿主和组件应使用同一个本地调试证书。测试包仅供本地验证。

解压源码包后，在含本说明的目录执行下面的命令。基础运行时源码随包提供。含 GPU 的局域网包还要按 [GPU.md](GPU.md) 准备图形库。

```powershell
.\build-apk.ps1 -Lab E:\android-lite-build -Sdk C:\Android
```

从主仓库直接构建时，请将 Wayondroid 固定在下列提交，使用 `-Upstream` 指定检出目录。也可将检出目录放在 Lab 下并命名为 wayondroid。

```powershell
git clone https://github.com/yoro1836/wayondroid.git E:\android-lite-build\wayondroid
git -C E:\android-lite-build\wayondroid checkout --detach 99f64b19a62500f03ee3b82175fe06ebcf54299c
.\build-apk.ps1 -Lab E:\android-lite-build -Sdk C:\Android -RebuildNative
```

可用 `-Jdk` 和 `-KeyStore` 指定 JDK 及现有调试密钥库，别名为 androiddebugkey。修改过默认调试密码时用环境变量 ANDROID_DEBUG_STORE_PASSWORD。运行时由自己的清单决定版本号。构建在 Lab 下生成 APK、对应的 -source.zip 和 native-manifest.json。后续只改 Java 可以复用经过散列检查的本地原生库，切换 NDK 时请加 `-RebuildNative`。构建不会安装 APK 或上传到网络。

## 重建 Android 13 ARM64 镜像

`build-rom.py` 单独运行，使用 Python 3.9 以上版本。脚本会校验两份官方 OTA ZIP，再把原始 ext4 镜像直接压入 VROM。它不会修改镜像内的文件，也不依赖 Android SDK、NDK、手机或正在运行的应用。

以下命令在脚本所在目录执行。首次下载需要 curl 和大约 2 GiB 可用空间。缓存目录和输出目录请使用支持硬链接的本地文件系统，例如 NTFS。

```powershell
$Lab = 'E:\android-lite-build'
python -B .\build-rom.py --cache "$Lab\rom-data" --out "$Lab\android13-arm64-1.vrom" --download
python -B .\build-rom.py --verify "$Lab\android13-arm64-1.vrom" --exact
```

已有两个原始 ZIP 时放入 `$Lab\rom-data`，第一条构建命令去掉 `--download` 即为离线重建。脚本拒绝覆盖已有文件。缓存不匹配时会终止，请确认文件来源后改用干净目录。仅校验已有 VROM 时执行最后一条命令即可。

| 输入 | 上游记录 | OTA ZIP 字节数 | OTA ZIP SHA-256 |
| --- | --- | ---: | --- |
| [lineage-20.0-20260927-VANILLA-waydroid_arm64_only-system.zip](https://sourceforge.net/projects/waydroid/files/images/system/lineage/waydroid_arm64_only/lineage-20.0-20260927-VANILLA-waydroid_arm64_only-system.zip/download) | [VANILLA](https://ota.waydro.id/system/lineage/waydroid_arm64_only/VANILLA.json) | 733009660 | `a7806741ea8ca5be917d0c66b031d97a60abb7a95031ca5b35c40620b6273ccd` |
| [lineage-20.0-20261022-MAINLINE-waydroid_arm64_only-vendor.zip](https://sourceforge.net/projects/waydroid/files/images/vendor/waydroid_arm64_only/lineage-20.0-20261022-MAINLINE-waydroid_arm64_only-vendor.zip/download) | [MAINLINE](https://ota.waydro.id/vendor/waydroid_arm64_only/MAINLINE.json) | 77356908 | `b634f6376cd20accfa835a78381e16f076057f8ca9a538a17282f25af04b44cc` |

| 输出 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `system.img` | 1633239040 | `890bb709c06c68e95f7d35809996f3142bac67db741fc824b5f8617b0f5c13dd` |
| `vendor.img` | 235610112 | `629befa189a36fc82d35723efcc00b01e01cfee08e9f3d09872c063855863ad1` |
| `android13-arm64-1.vrom` | 955243114 | `ee227c9fdd17e4f4426e373c98e3fd0da8f4fb642b3663a58db0d104005ece47` |

2026-12-15 在 Windows 上用 CPython 3.14.5、zlib 1.3.1.zlib-ng 离线重建，整包与参考文件逐字节一致。压缩顺序固定为 `manifest.json`、`vendor.img`、`system.img`，采用 DEFLATE 级别 1，ZIP 时间戳固定为 1980-01-01。旧的未压缩 `waydroid-lineage20.vrom` 共 1868849832 字节，不能沿用其外层大小与哈希。

不同压缩库或重新封装时的 ZIP 元数据可能改变整包哈希。`--verify` 始终校验条目、清单及两张镜像的大小和 SHA-256，`--exact` 还要求整包字节数和 SHA-256 一致。校验本版下载包请保留 `--exact`。对外发布不同字节的归档时须为新产物重新生成下载大小与哈希。

## 来源与改动

上游 [Wayondroid](https://github.com/yoro1836/wayondroid/tree/99f64b19a62500f03ee3b82175fe06ebcf54299c) 使用 GPL-3.0，见 LICENSE。tawcroot 的原始 MIT 许可及作者声明见 LICENSE.MIT。此配套工程按 GPL-3.0-only 提供。分发修改后的 APK 时请同时提供匹配的完整源码包和本说明。源码包按构建输入清单收集，包含直接编译的原生模块、头文件、Java、构建脚本和许可。

2026-12-15 的适配为独立 ARM64 应用新增 Java 入口和构建脚本。替换原有 helper 入口，仅保留应用自身权限下的标准输入输出控制，去掉调试套接字入口、特权启动与模拟器后端。构建脚本从上游 JNI 副本中移除不使用的探测入口并更新旧提示。上游原文件保持不变。v3 允许单独编入 GPU 扩展，未包含 32 位兼容层或虚拟机镜像。

## 交付检查

1. 发布运行时 APK 时，按 [GPLv3 第 5、6 节](https://spdx.org/licenses/GPL-3.0-only.html) 保留改动声明、版权和许可证。在二进制下载处同时提供同次构建的 `AIjsPro-AndroidLite-<versionCode>-source.zip` 免费下载。核对解压后的原生源码、Java、清单、适配脚本和构建说明均能用于重建该版本。保留 `LICENSE` 和 `LICENSE.MIT`，不要打入本机密钥或用户数据。
2. 上述源码包对应配套运行时。VROM 由 Waydroid 提供的 LineageOS 20 二进制镜像重新封装，镜像内各组件适用各自的许可。保留其版权及 NOTICE，单独核对镜像中要求提供源码的组件并随分发提供匹配源码。仅有下载地址、打包脚本和浮动分支不能证明已备齐镜像对应源码。
3. 如需从源码编译客体系统，参阅 [Waydroid 官方镜像构建说明](https://docs.waydro.id/development/compile-waydroid-lineage-os-based-images)、[LineageOS 20 清单](https://github.com/LineageOS/android/tree/lineage-20.0) 和 [Waydroid 补丁与清单生成脚本](https://github.com/waydroid/android_vendor_waydroid/tree/lineage-20)。构建目标为 `lineage_waydroid_arm64_only-userdebug`，产物为 `systemimage`、`vendorimage`。应保存与每份实际镜像匹配的固定提交清单及补丁。当前复现范围是已固定版本的 OTA 到 VROM，尚未验证从 Android 源码重编的镜像可得到相同哈希。

