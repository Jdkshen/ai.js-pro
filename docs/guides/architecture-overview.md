# AI.js Pro 架构与优化建议

AI.js Pro 由 Android 宿主承接界面和设备操作，由 Rhino、QuickJS、Node.js 24 执行脚本。打包、OCR 和象棋能力可以随组件独立更新。理解这套架构，先看一次请求从哪里进入，再看具体能力由谁提供。

> **基线 2026-11-22 / dev-1630**。本文是一页带图的速读版，细节与完整清单见 [架构总览](ARCHITECTURE.md)；图用 Mermaid，GitHub 可渲染，本地纯文本查看器会显示源码块。

本文依据 2026-11-22 的项目结构说明和已有验收记录整理。要**全仓数字版**（模块/进程/工具数/体积/风险）见 [代码架构总览](代码架构总览.md)。源码位置按所给目录标注，图中箭头表示职责之间的调用或交付关系，具体类之间的调用仍以源码为准。模块和进程的完整清单见 [现有架构文档](ARCHITECTURE.md)。

## 1. 一次请求从哪里进入

```mermaid
flowchart TD
    F["Flutter 页面"] <--> B["PocBridge(Java) / bridge.dart(Dart)"]
    B <--> H["Android 宿主功能"]
    N["原生面板、悬浮窗、终端"] --> H
    C["MCP 客户端"] --> M["MCP HTTP 服务"]
    M --> H
    H --> D["设备操作"]
    H --> P["组件管理与打包"]
    H --> S["脚本任务"]
    S --> E["ScriptEngineManager"]
    E --> R["Rhino"]
    E --> Q["QuickJS"]
    E --> J["Node.js 24"]
```

图中的“Android 宿主功能”统称已有 Android 侧实现。一条请求只进入它需要的分支。例如，组件页查询已安装版本会用到宿主的组件能力，只有启动脚本的任务才需要选择脚本引擎。Flutter 和 Android 之间的桥负责传递调用、结果和事件。原生入口和 MCP 均可进入对应的 Android 功能。

| 要定位的问题 | 从哪里看 | 关注什么 |
| --- | --- | --- |
| Flutter 页面显示错误，或操作有响应但状态未刷新 | `flutter-ui/lib/bridge.dart`、`bridge_call.dart`、`apps/app/src/flutterpoc/.../PocBridge.java` | 分开核对 Dart 发出的参数、Android 返回的数据，以及页面收到的事件。原生面板和悬浮窗另看 `apps/app/`。 |
| MCP 工具能连接但执行结果异常 | `apps/app/` 下的 `mcp/McpHttpServer.kt`、`McpDeviceTools` 等工具实现 | HTTP 服务负责接入和分发，继续按工具名追到实际设备或组件操作。工具箱使用的 `:tools` 是 Android 进程名。 |
| 独立 APK 打包失败 | `flutterpoc/PocPackaging.java`、`apps/inrt/`、`plugins/apkbuilder-plugin/` | 分别检查任务状态、运行时模板和已安装的打包组件。页面上显示的版本与最终选中的模板都值得核对。 |
| 同一脚本只在一个引擎中异常 | `ScriptEngineManager` 和对应引擎的入口 | Rhino 查 `modules/engine-rhino/`、`modules/rhino-language/`。QuickJS 查 `modules/engine/src/main/cpp/quickjs_jni.cpp`。Node 查 `Node24JavaScriptEngine`、`modules/engine/src/main/assets/node24/`。 |
| 自动化 API 调用没有产生设备动作 | `modules/automator/` 及调用它的引擎适配代码 | 先核对脚本参数是否送到 Android 侧，再检查无障碍服务状态和目标设备返回值。 |

**快照中的三个数字。** 项目说明列出的 MCP 端口是 `8765`（**设备端** HTTP 端口；PC 侧经 `adb forward tcp:18768 tcp:8765` 访问 `127.0.0.1:18768`），工具数是 `238`。核对工具数量时，记录应用版本、`tools/list` 的筛选条件及别名计数口径。`assets/modules/` 所列的 `54` 是目录资产数。已有记录明确三引擎共同加载的例子是 `common-api.js`。排查单个 API 时，应核对该引擎的加载入口。

## 2. 一项能力如何交付到手机

```mermaid
flowchart TD
    A["apkbuilder、ocr、xiangqi 工程"] -->|构建| K["组件构建用 APK"]
    K --> T["tools/components 打包脚本"]
    S["示例脚本、模型和其他资源"] -->|按组件选取| T
    T --> Z["可下载的组件 ZIP"]
    Z --> I["宿主校验并安装组件"]
    I --> L["已安装的组件文件"]
    L -->|使用打包组件| P["生成用户项目的独立 APK"]
    L -->|使用 OCR 或象棋组件| R["识别或引擎调用"]
```

`plugins/` 放组件的构建工程，`modules/engine/.../components/` 放与组件管理有关的实现，`apps/app/` 提供用户和 MCP 的操作入口。`third-party/` 是依赖源码目录。例如，查象棋搜索内核看 Pikafish，查手机选用了哪个二进制、如何启动 UCI 进程，则看象棋组件的加载与启动代码。

**用象棋组件定位问题。** K40 的 1.3.1 记录验证了 ZIP 安装、摘要校验、选择 `armv8-dotprod` 和 UCI 启动成功。若出现“安装成功但引擎起不来”，可依次核对已安装版本、所选二进制、传给 `linker64` 的 `binaryArgs`，最后检查 UCI 握手。若引擎正常启动但走棋慢，则应采集搜索耗时和温度数据。两类问题的排查入口不同。

## 3. 优先优化什么

| 顺序 | 建议改动 | 如何判断有效 |
| --- | --- | --- |
| 1 · 组件状态一致性 | 用同一组件从 Flutter 或 MCP 发起操作，再从另一入口观察。覆盖下载成功、取消、校验失败和使用中无法删除。发现版本或状态不符时，优先复用已有的组件状态查询和错误映射。 | 操作结束后，两个入口给出的已安装版本和最终状态一致。升级校验失败时，之前已安装的版本仍可使用。 |
| 2 · 三引擎公共 API | 从实际共用的 `common-api.js` 选一个 API，例如 `engines.capabilities()`。复用同一脚本，在三种引擎上检查公共字段、类型和调用结果，并分别核对各引擎特有的能力值。 | 某一引擎的实现变化时，测试能指出具体引擎和变化的字段。合法的能力差异继续保留。 |
| 3 · 识别链路耗时 | 用同一台设备、同一 Release 包和固定输入场景，分别测取帧、图像转换或复制、原生识别、结果回到脚本四段。单独测端到端耗时，记录冷启动与预热后的 p50、p95 和识别准确率。 | 根据实际占时选择改动。如果原生识别只占一小段，先查重复取帧或跨边界拷贝。复测时同时比较整帧 p95 和准确率。 |

**落地状态（2026-11-22）**

- ① **已落地**：`node tools/check-component-consistency.mjs` —— 目录 ↔ 磁盘 ↔ 包内 `component.json` 三重对账（+ 孤儿/缺失检测；`--device` 追加设备已装版本对账）。当前 8 条全部一致。
- ② **已落地**：`node tools/check-engine-parity.mjs` —— 分别解析三个注入点（`init.js` / `QuickJsHostBridge.modernModulesScript()` / `Node24Prelude.MODULE_ASSETS`）确认三引擎都加载 `common-api.js`，并用 Rhino + Node 运行时对拍 `capabilities()`/`suggestEngine()` 字段（当前一致，exit 0）。首轮曾因只查 `prelude.js` 误报 Node24 缺失，已修正并写进检查器注释。
- ③ **工具已就绪**：`node tools/probe-recognition-timing.mjs` —— 通过 MCP 在设备上把一次识别拆成取帧 / 转换 / 原生识别 / 回传四段，输出每段 p50/p95/mean 与冷启动首轮，同时记文字条数用于准确率对照；`--engine rhino|quickjs|nodejs`、`--iterations N`、`--json`。真机三段引擎各跑一轮待设备在线时执行（本轮设备侧数据未采集）。

详见 [落地报告](../reports/2026-11-22_架构建议落地_引擎对拍与组件一致性.md)。
第一轮可以直接复用 K40 的象棋组件场景。通过 MCP 安装组件，从 Flutter 组件页读取版本，再运行脚本启动 UCI。一次流程就覆盖安装状态、跨入口可见性和组件可用性。已有的迁移验收和删除保护分别见 [文件组件迁移记录](../reports/2026-11-17_文件组件迁移与打包识别验收.md) 和 [跨进程保护记录](../reports/2026-11-17_组件删除与跨进程保护.md)。
