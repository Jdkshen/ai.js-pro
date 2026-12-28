# own-display 单屏自有界面

dev-1857 和 dev-1858 曾在虚拟屏页提供此验证入口。自 dev-1859 起，页面直接显示常规屏幕列表，不再读取此前选择的验证模式。组件和本地接口仍保留在工程中。

## 组件边界

- 组件在应用进程内创建一个 540 × 840、240 dpi 的私有虚拟屏，只绘制随组件提供的卡片。预览从本屏的 ImageReader 读取。可见色块编码当前轮次，空白帧和不同轮次的帧会被丢弃。
- 宿主只保存模式和会话状态。组件加载器只缓存工厂类。页面请求使用会话标识，避免旧回调操作新屏。桥接协议见 [Flutter 本地桥 API](../../../docs/guides/Flutter本地桥API.md) 中的 `ownDisplayControl`。
- Flutter 宿主构建时由 `:app:bundleOwnDisplay` 打包并生成本地资产清单。首次启动验证时通过标准文件组件安装器检查并恢复组件。打开虚拟屏页不会创建自有屏。

## 离线打包

在仓库根目录运行以下命令。需要 Python 3.9+、JDK 17、Android SDK Platform 35 和 Build Tools 34.0.0。

    python tools/components/build-own-display.py --out-dir .artifacts/own-display-package-test

输出目录中生成 `own-display-1.0.0.zip`，标准输出的 JSON 包含路径、字节数和 SHA-256。ZIP 只含清单和单个 DEX，供版本码 1857 及以上的宿主导入，最低 Android 8.0。

脚本优先使用命令行指定的 SDK 和 JDK。默认依次查找 local.properties 的 sdk.dir、ANDROID_HOME、ANDROID_SDK_ROOT，JDK 则从 JAVA_HOME 或 PATH 查找。可传入以下参数指定本机工具链。

    --sdk <SDK目录> --jdk <JDK目录> --compile-sdk 35 --build-tools 34.0.0

安装 Node.js 后可在电脑上运行测试。JVM 用例校验组件入口、像素通道、行跨度和旧帧拒绝。打包测试会检查重复构建的一致性、DEX 摘要、清单及篡改处理。

    python tools/components/own-display/tests/test_package.py

打包脚本使用简短文件名，校验器会提示缺少 `-component-`。单独交付时可命名为 `own-display-component-1.0.0.zip`。通用校验器还会提示没有 `nativePing`。这个组件没有原生库，提供 `ping`，宿主使用 `loadDefault` 加载。
