# 三引擎手机找色回归与基准

每个 `*-color-bench.js` 都是完整独立脚本。MCP `run_script` 传 `engine`（rhino/quickjs/nodejs）、`source`（文件全文）、`wait:true`、`timeoutSeconds:180`。先读取当前手机的 tools/list；当前字段是 source，不是 script。

串行运行，避免其它 UI 操作、截图和编译干扰测量。脚本在私有缓存创建 1920×1080 图片，自检实际背景像素、已知坐标、alpha、阈值、ROI 外偏移、帧边界和截断；确认 `NativeColorSearch.isNativeAvailable()` 为 true 后进行 6 次预热与 31 次采样。

结果是单行 `COLOR_BENCH_RESULT` JSON，检查 `ok:true`、nativeAvailable、checks 及 cleanup。计时包含完整 JS 调用、图像读取与桥接开销；不包含截图、PNG 编解码及库冷加载。不能据此比较三个引擎的一切任务速度，也不能代替实际截图链路延迟。

Rhino 的 Java 数值重载会将裸 `bitmap.eraseColor(number)` 解析到 ColorLong。本夹具明确调用 `bitmap['eraseColor(int)'](...)` 并校验 getPixel(0,0)，避免把错误背景当找色错误。显式 ROI 的 ScreenMetrics 映射按旧接口语义检查；本地 PNG 的 QuickJS 逻辑/物理坐标比例为 1，没有覆盖高速截图的非等比缩放。

需要对大量匹配点计数或继续处理坐标时，可以优先 `findMultiColorsAllPacked`，避免创建大量 Point 对象。配合小 region 和合理 max；不要把基准数字写死为功能门槛。
