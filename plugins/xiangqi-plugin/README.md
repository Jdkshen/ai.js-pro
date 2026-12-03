# AI.js Pro 象棋引擎插件

当前 **1.3.1 / code 16**，包名 `com.jdkshen.xiangqi.plugin`。自带 Pikafish 原生引擎、NNUE、原生温控和温度分档自适应线程。

**Auto.js Pro 兼容**：1.3.1 修正 `getVersion()` 为整数协议版本 1；APK 发布版本继续由 `xq.version` / `capabilities.versionName` 返回。接入页新增普通 JavaScript（Rhino）示例，使用 `plugins.load()`，无需 QuickJS / Node.js 指令。同步温控、棋风、完整历史判重和棋钟接口共用。

**棋风与重复和棋**：同步 `start` / Node `createUci` 接受 `style:"aggressive"|"balanced"|"conservative"` 和独立的 `drawPolicy:"avoid"|"neutral"|"seek"`。API 默认稳健/中性，示例默认稳健/避和。进攻与保守在最多三条评分接近的候选中选择，可能增加开销；没有棋力提升结论。重复判断需要 `analyzePosition("position startpos moves ...")` 的完整历史。规则终局返回 `ok:false,gameOver:true,outcome:"draw"|"win"|"loss",move:null`，脚本应停止走棋。界面选择只写入复制的示例，已有脚本需显式改参数。

沿用 1.2.1 的三页界面：首页接入入口前移；电池参考值在温控页前台每 5 秒刷新；代码折叠与完整复制、深浅色、大字号和滚动位置保留。1.3.0 在接入卡片新增棋风与和棋偏好选择。

**同步指令优化**：QuickJS 同步 JNI 用基线 CPU 探测库读取系统能力，支持 dotprod 时加载优化库；不支持或优化库加载失败时使用通用 JNI。`xq.engine.nativeInfo()` 返回选中的库、指令版本和加载状态。插件更新后若宿主仍缓存旧 JNI，会明确提示重启宿主。

**棋钟管理**：同步 `xq.engine.analyze(fen, options)` 和 Node `await engine.analyze(fen, options)` 均接受 `clock:{wtime,btime,winc,binc,movestogo}`、`moveOverheadMs` 和 `timeoutMs`。剩余时间/加秒均为毫秒，w 为红方、b 为黑方；每次请求由调用方提供真实棋钟。原固定用时接口保留，棋钟不能混用 movetime/depth/nodes；后台思考不接受棋钟。详情见接入指南。

**温度自适应线程**：`xq.engine.start({threads:"auto"})` 或 `createUci({threads:"auto"})` 会按电池温度选 3（<40℃）/ 2（40～42.9℃）/ 1（>=43℃）线程，读数未知时 2；每次算棋前复查。1.1.8 起同时读取引擎的原生 thermal 等级（同步 `thermalInfo().native`、异步 `engine.thermal()`），与电池分档取更严格者，过热恢复期不会提前加线程。原生温控仍会做最终硬限载；显式数字线程保持原来的固定行为。`xq.engine.thermalThreads()` 可只读查询当前档位。

界面分为概览、温控、接入三页，支持系统深色模式；接入页可复制独立的 AI.js QuickJS / Node.js 及 Auto.js Pro 示例。三份示例由 `src/main/assets/examples/` 直接读取，与 APK 中打包的代码一致，默认已使用 `threads:"auto"`。

**不再打包 `samples/象棋自动走棋` 旧工程**，也不附带识别模板、棋规模块、旧测试和报告。本地旧源码继续保留。`xq.engine` API 保持兼容；`installProject()` 返回明确的 `project-not-bundled`，旧工程模块与识别调用明确报错，避免误用宿主残留缓存。

1.1.9 正确区分原生 unknown 与 rank 0；异步温控查询可在搜索过程中执行，自适应只读取自己的 UCI 状态，失败时保持保护。异步 `engine.thermalThreads()` 为电池桥与最近一次本进程原生状态的只读建议；实时状态请 `await engine.thermal()`。

- [1.3.1 Auto.js Pro 兼容与验证](../../docs/2026-10-25_插件1.3.1兼容AutojsPro.md)
- [1.3.0 棋风、重复和棋及验证](../../docs/2026-10-25_插件1.3.0棋风与重复和棋.md)
- [1.2.1 界面优化与实机验证](../../docs/2026-10-25_插件1.2.1界面优化与验证.md)
- [1.2.0 优化、棋钟与实机验证](../../docs/2026-10-25_插件1.2.0同步指令优化与棋钟管理.md)
- [1.1.9 修复与验证](../../docs/2026-10-25_插件1.1.9温控查询与自适应修复.md)
- [AI.js Pro 接入指南](../../docs/guides/AIjsPro象棋插件_接入.md)
- [1.1.8 原生热等级与真实对局 A/B](../../docs/2026-10-25_插件1.1.8原生热等级与真实对局AB.md)
- [1.1.7 温度自适应线程](../../docs/2026-10-25_插件1.1.7温度自适应线程.md)
- [1.1.6 界面与示例更新](../../docs/2026-10-25_插件1.1.6界面与示例更新.md)
- [原生温控策略与 1.1.5 验证](../../docs/2026-10-25_插件1.1.5完善与验证.md)

源码：`src/main/java/` 为插件 SDK、原生界面和电池桥接；`src/main/assets/scripts/` 为引擎接口与 UCI 客户端；`src/main/assets/examples/` 为三个独立调用示例；`src/main/cpp/` 为原生构建。

```powershell
node plugins/xiangqi-plugin/tools/check-plugin-api.js
node plugins/xiangqi-plugin/tools/check-time-control.js
node plugins/xiangqi-plugin/tools/check-strategy.js
node plugins/xiangqi-plugin/tools/check-adaptive-uci.js
python tools/xiangqi-release.py verify-apk --plugin --apk deliverables/xiangqi-plugin-1.3.1-autojs-pro.apk
```

APK 白名单为 13 项 assets、5 份 ARM64 原生库，包含通用/dotprod JNI、基线 CPU 探测库及两份 UCI。1.3.0 的原生接口修订号为 4，旧库缓存会提示重启宿主；NNUE 不变。
