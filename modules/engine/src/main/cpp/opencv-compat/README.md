# OpenCV 5.0 扩展算法与高级版兼容接口

自 dev-1767 起，Rhino、QuickJS、Node.js 共用 [JS 入口](../../assets/modules/opencv-api.js)、[Java 适配层](../../java/com/stardust/autojs/runtime/api/OpenCvLegacyJs.java) 和同一套 OpenCV 5.0.0 ARM64 动态库。保留 libopencv_compat.so 文件名以兼容已有打包规则。扩展直接依赖主库的 core、imgproc、features、geometry、flann、video 和 dnn，无需 4.x SDK、运行库或独立下载。

- MSER 使用主库实现。缺少的 SVM、KNN、Haar/LBP、HOG、SURF、其他特征检测器、旧跟踪器、人脸识别、超像素、OCRHMM、Caffe 导入与 GOTURN 由算法源码适配到 5.0。上游算法和模型仍有 4.12.0 来源，原许可保留。
- 新模板走 nativeMatCall。JNI 在同一 ABI 下读取 Mat，保留一次原生输入快照以隔离可变算法和非连续 ROI。输出转移到调用者持有的 Mat，不再经 Java 字节数组往返。旧精简模板仍可通过 nativeCall 调用同一套 5.0 算法。脚本公开类型编号沿用旧版编码，由适配层转换。
- 新打包请启用图像模块并使用内置模板或打包组件 1.0.19 及以上版本。已安装的独立 APK 需要重新编译。

## 重建

使用与仓库 AAR 匹配的 OpenCV 5.0.0 源码与 ARM64 构建目录（含内置 protobuf 静态库），另备 OpenCV 与 opencv_contrib 4.12.0 的算法源码和数据文件。NDK 使用 r27c。切换源码、NDK 或编译参数时请更换工作目录。从仓库根目录执行以下命令。

```powershell
python tools/build-opencv-compat.py --llvm $llvmBin --opencv5 $opencv5Sources --build $opencv5Build --opencv $opencvSources --contrib $opencvContrib --work $buildDir
python tools/build-opencv-metrics.py --llvm $llvmBin --opencv5 $opencv5Sources --build $opencv5Build --work $metricsDir
```

- `llvmBin` 应包含 clang++ 与 llvm-strip。构建脚本通过 cv5_detectors.py 和 cv5_caffe.py 适配特征、级联和 DNN 算法，编译时只使用 5.0 的核心头文件。
- `opencvContrib` 包含 modules/tracking、ximgproc、face、text、xfeatures2d 及其源文件。使用的 4.12.0 标签归档 SHA-256 为 `52bef961072e464604f162010e71df769aa42794c95ce064a183056c4d5868e3`。仅 SURF 源文件启用 OPENCV_ENABLE_NONFREE。OCRHMM 解码器在临时目录应用空观测与负标签保护，构建时校验上游代码位置。
- `opencv5Sources` 和 `opencv5Build` 应与宿主 AAR 的源码及构建目录完全一致。第二条命令生成 libopencv_metrics.so，动态依赖 OpenCV 5 的 libopencv_core.so。它只在请求统计时加载，与兼容库分开编译。切换 OpenCV 5 版本时必须重编。
- 输出写入引擎的 jniLibs/arm64-v8a 和 assets/opencv-cascades。模型内容保留原 XML 许可，Android 打包会把 .xml.gz 展开为 .xml。宿主和两个模板都要检查 22 个模型。完整模板应含 libopencv_compat.so，精简模板从宿主按图像模块配置补库。
- 使用 llvm-readelf 检查各 LOAD 对齐至少 16384。使用 llvm-nm -D --defined-only 检查 nativeOpen、nativeClose、nativeCall、nativeMatCall 之外没有导出动态符号。重新构建精简模板、打包组件和宿主，再运行真机用例。

## 验证和边界

使用安装了 pyelftools 的 Python 执行 `python tools/check-opencv-runtime.py <宿主APK> <完整模板APK> <独立APK>`，验证实际二进制、依赖和模型。三个引擎分别运行 [单运行库专项](../../../test/device/opencv-single-runtime-contract.js)，检查 HOG 分配是否进入主库统计、非连续子图、双通道类型与释放顺序。该项需要无并发图像任务。

在三个引擎分别运行 [模型和统计专项](../../../test/device/opencv-compatibility-contract.js)。在可写的 `cvTestDir` 中准备 contrib/modules/text/samples 下的 `OCRHMM_knn_model_data.xml.gz` 和 `OCRBeamSearch_CNN_model_data.xml.gz`，重命名为 `ocr-nm.xml.gz` 和 `ocr-cnn.xml.gz`。这些样本不进入发布包。GOTURN 与 Caffe 测试用小型网络验证数据通路，不评价模型精度。

在三个引擎各运行一次 [完整回归](../../../test/device/opencv-legacy-contract.js)。测试需要悬浮窗权限和可写目录。默认以纯黑图检查误检。传入 `cvTestFace` 指向 OpenCV samples/data/lena.jpg 可启用已知框位置的正样本检查，测试不会把图片加入分发包。传入 `cvTestDir` 可指定临时目录。测试会删除自己创建的 SVM 和 HOG 文件。

Haar/LBP 当前走 CPU，`scaleFactor` 范围为 1.01 至 100。为避免积分图分配过大，按图像像素数除以 `1 - 1 / scaleFactor²` 估算，超过 24 × 1024² 时拒绝检测。可裁剪感兴趣区域、降低分辨率或增大步长。异步方法返回 Promise，计算仍占用当前引擎线程。图像窗口使用 Android 悬浮窗，不依赖桌面窗口管理器。
