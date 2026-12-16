# Android Lite 实验性硬件渲染

宿主硬件探测、客体图形输出和截图是三项独立检查。只有客体实际提交图形资源才会标记 `gpuFrame=true`。此功能共享宿主 GPU 和内核，限本地可信镜像测试。保留软件渲染选项。

## 构建与来源

在本目录运行下列命令。脚本单独写入 `$Lab/gpu-out`，不会替换软件版 native 目录，不会执行下载的 APK。联网仅发生在显式指定 `--download` 且没有缓存时。

```powershell
$Lab = 'E:\android-lite-build'
python -B .\build-gfxstream.py --lab $Lab --ndk C:\Android\ndk\28.2.13676358 --download
python -B .\build-gpu.py --lab $Lab --ndk C:\Android\ndk\28.2.13676358 --download --ahb
$env:AIJS_LITE_GPU = '1'
try {
    .\build-apk.ps1 -Lab $Lab -Sdk C:\Android
} finally {
    Remove-Item Env:AIJS_LITE_GPU -ErrorAction SilentlyContinue
}
```

构建 APK 时，设置环境变量 `AIJS_LITE_GPU=1` 或直接为 `build-apk.py` 传入 `--gpu` 才会打入上述 GPU 依赖。启用后会核对源文件和全部五个二进制的散列，缺少离线依赖时终止。APK 和对应源码包均含 `gpu-manifest.json`，便于比对版本。源码包内的 `wayondroid/` 同时保留了上游 GPU 构建脚本、Kumquat 入口、版本锁定文件及补丁，重建时仍需另备上游依赖。

额外构建工具为 Git、Meson 1.9.1（安装到当前 Python）、Ninja、pkg-config。请使用空的 Lab 目录或此前同一工具链的目录。直接检出本仓库时可给 `build-gfxstream.py` 传 `--source <Wayondroid 目录>`。解压配套的 AHB 版源码包时，已经包含上游原始源码 `gfxstream-source.zip` 和补丁，可省去第一条命令的 `--download`。

离线时第二条命令可用 `--apk <上游 APK 路径>` 替代 `--download`。输入为 [Wayondroid 发行资产 684003261](https://api.github.com/repos/yoro1836/wayondroid/releases/assets/684003261)，提交 [a45f80b1](https://github.com/yoro1836/wayondroid/tree/a45f80b1aaa463d199c9056bb8dda7c01be5ece7)。该资产共 33379021 字节，SHA-256 为 `785ad82a1b135e7b85419c17b5098337a1f339847d8a837749d03474bda7207e`。dev 标签会移动，脚本固定资产 ID 并逐库复核哈希，不接受未知版本。若资产已下架，请使用相同哈希的离线副本。

以下四个 ARM64 库先由脚本从原包中读取，版本锁定见 `build-gpu.py`。加 `--ahb` 后会用本地重编的 `libgfxstream_backend.so` 替换上游预编译的同名库。第五个库 `liblite_gpu.so` 由本目录的 `lite_gpu.cpp` 用 NDK 构建。各库大小、哈希与依赖写到 `gpu-out/manifest.json`。

| 位置 | 文件 | 用途 |
| --- | --- | --- |
| 宿主 | libvine_kumquat.so | 单独启动图形服务，提供图形资源和 AHardwareBuffer |
| 宿主 | libgfxstream_backend.so、libc++_shared.so | 通过宿主 Vulkan 设备渲染 |
| 客体 | libvine_vk_gfxstream.so | 由 helper 复制成 `/vendor/lib64/hw/vulkan.gfxstream.so`，依赖客体 HAL 库 |
| 宿主 | liblite_gpu.so | 探测驱动，按同一实例的资源 ID 接收 AHardwareBuffer |

打入 APK 的是 `gpu-out/lib/arm64-v8a` 下五个独立库，保留原有 helper、Wayland 服务、gralloc 和 CPU 路线。客体 HAL 只在客体内加载。四个上游预编译模块与主库锁定的 Wayondroid 版本不同，已逐文件对照两个提交的 `deps/deps.list`、`gpu/kumquat/{Cargo.toml,src/main.rs}`、`scripts/gpu/build-gpu.sh`、`rootless/gralloc_gpu.c`、`display/vinefb.h`、`rom/hwc/vinefb_writer.h`。

从源码构建四个上游模块可在 Linux 单独检出上述发行提交，按 [上游 GPU 构建脚本](https://github.com/yoro1836/wayondroid/blob/a45f80b1aaa463d199c9056bb8dda7c01be5ece7/scripts/gpu/build-gpu.sh) 使用 Linux NDK、CMake、Ninja、Meson、Rust 的 aarch64-linux-android 目标，以及 [固定的第三方源码版本](https://github.com/yoro1836/wayondroid/blob/a45f80b1aaa463d199c9056bb8dda7c01be5ece7/deps/deps.list) 和上游补丁。目前已重编 gfxstream 宿主后端及 JNI，另外三个库沿用上述固定哈希版本。

## Adreno 的 AHB 路径

2026-12-15 在小米 8 上，原后端在创建 ColorBuffer 时进入 Adreno 的 `vkAllocateMemory` 并崩溃。上游在 AHB 图像绑定内存前查询图像的内存需求，违反了 [Vulkan 的 AHB 查询约束](https://docs.vulkan.org/refpages/latest/refpages/source/vkGetImageMemoryRequirements.html)。本地 `gfxstream-ahb.inc` 先使用 Android 分配缓冲区，查询格式、可用内存类型与分配大小，按 [Vulkan 导入规则](https://docs.vulkan.org/refpages/latest/refpages/source/VkMemoryAllocateInfo.html) 绑定专用图像，再查询图像内存需求。不支持的格式或多级 mipmap 会明确失败。

本机的 Vulkan 1.1.128 驱动没有可调用的 `vkQueueSubmit2`。原先转换后的提交会调用空函数指针。新版同时处理直接提交和延迟提交，优先使用核心或 KHR 入口，缺失时将单设备任务转成 `vkQueueSubmit`。保留命令缓冲、等待与信号量、应用传入的 fence，在旧版接口上用更保守的全命令阶段等待。多设备掩码和不支持的提交结构会被拒绝。这项适配只针对队列提交，不能推定全部 Vulkan 1.3 特性可用。工作线程允许系统接收同步错误信号，不注册自定义信号处理器。

## 小米 8 实测记录

2026-12-15，Android Lite 配套 APK 3，Android 13 ARM64 客体，720×1280。实测宿主为 Adreno 630，Vulkan 1.1.128。对应 `libgfxstream_backend.so` 的 SHA-256 为 `f67e30a7c26cb4783df80c769e99b0536e0c6bf0f0125eed79808c65b062ceba`。

| 检查 | 结果 |
|---|---|
| 启动 | 指定 `graphics=gfxstream` 后达到 `RUNNING` 和 `bootCompleted=true`，没有回退原因 |
| 渲染 | 客体 GLES 报告 `ANGLE … Virtio-GPU GFXStream (Adreno (TM) 630)`，OpenGL ES 3.1。宿主日志记录 SurfaceFlinger、SystemUI、Launcher3 及设置创建了 Vulkan 设备 |
| 原图与交互 | 桌面、应用抽屉和计算器各返回一张不同的 720×1280 PNG，客体前台应用为 `org.fossify.math`。三张图后的状态为 `gpuScreenshots=3`、`gpuFrame=true`、`frameSource=gfxstream`、`frameSeq=506`，`readError` 为空 |

此机偶尔在探测 4×4 的 R8 单通道格式时打印 `format 56`、`Failed to create ColorBuffer … format:26` 和 `ComponentError(-22)`。驱动拒绝分配该格式，新版会把失败返回给申请方，图形服务仍能继续处理支持的格式。若仅出现这种小尺寸探测失败，检查帧号是否推进、能否读取变化后的 PNG。依赖该格式的应用仍可能失败。其他尺寸持续失败、进程退出或画面冻结需要另查，不要将其统一归为探测日志。

这次只验证上述设备的启动、界面输出和应用切换。其他机型、长时间负载、受保护内容、3D 游戏和持续帧率均未在此轮验收。

构建脚本校验 [gfxstream 7f77a8f 源码](https://github.com/google/gfxstream/tree/7f77a8faf1d67311deec9d9a1e5301223c06a039) 的 ZIP SHA-256 为 `0ffb0424ca4f6c3f0c6459828a874256b185dbeaa32507d50c8c2047950ced80`，在独立临时目录按顺序应用 Wayondroid 的三份补丁及本地修改。构建清单中的 `ahbImport` 会记录原始源码、重建脚本、适配代码及最终库的哈希。去掉 `--ahb` 会回到上游原始渲染器，仅用于对照。

本目录新增桥接代码使用 GPL-3.0-only。上游整体许可见 [Wayondroid LICENSE](https://github.com/yoro1836/wayondroid/blob/a45f80b1aaa463d199c9056bb8dda7c01be5ece7/LICENSE)。另核对 [Kumquat](https://github.com/yoro1836/wayondroid/blob/a45f80b1aaa463d199c9056bb8dda7c01be5ece7/gpu/kumquat/Cargo.toml)、[rutabaga](https://github.com/magma-gpu/rutabaga_gfx/tree/2f0c6a55fd36e61b22a1b3679f69d4273c056602)、[gfxstream](https://github.com/google/gfxstream/tree/7f77a8faf1d67311deec9d9a1e5301223c06a039)、[Mesa](https://gitlab.freedesktop.org/mesa/mesa/-/tree/06f9e28304d5d3f109c33535c1c25b9df5769af2) 和 Android NDK libc++ 的许可。正式分发前应交付对应源码、构建输入、版权、许可和 NOTICE。仅有哈希和仓库链接不能代替这些材料。

## 判定与回退

- `graphics=software` 不加载 GPU 桥。使用 `auto` 或 `gfxstream` 时，会查验各库，枚举真实 Vulkan 1.1 设备，检查 Android 外部硬件缓冲扩展和 RGBA 用途支持，并尝试创建图形队列所在的逻辑设备。检测失败时返回 `backend=software` 和 `fallbackReason`。
- `probe.available` 只表示宿主预检通过。检查 `frameSource`、`gpuFrame`、`frameSeq` 以确认 guest 实际输出。VFB1 的资源 ID 为零时仍按 CPU 帧读取。
- `gpuScreenshots` 仅在 GPU 帧导入、CPU 回读、PNG 编码和描述符创建均成功后才增加。无法读回受保护、尺寸不匹配或正在改写的缓冲时会报告失败，不使用旧的 CPU 图像。主线程不应高频轮询截图代替显示。
- 手机验收顺序为软件版截图，停止后以 gfxstream 启动同一实例，确认启动完成、非零资源 ID、连续两次有界面变化的原图和操作响应，再切换回软件版验证。若 GPU 服务异常，保留 `rootless/logs/vine_kumquat.log` 和启动阶段信息后正常停止本轮，再以软件版重启。不要在服务仍运行时切换后端。

硬件路径使用上游的本地 UNIX 套接字传递资源。新桥接会核实对端 UID。上游的图形服务本身不在这里重编译，正式部署前还需核实服务端连接权限、不同应用之间的隔离和硬件兼容性。仓库中的宿主设备验证记录不能代替对小米 8 目标机的实测。
