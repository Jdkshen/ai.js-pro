# AI.js Pro 仓库目录导览

按开发任务查目录用下表。首次接手项目看 [HANDOFF_AI.md](../HANDOFF_AI.md)，开发约定见 [AGENTS.md](../../AGENTS.md)，构建命令和版本码计算见[编译指南](编译指南.md)。本页后半部分保留 2026-11-22 的整理记录。

## 做一项改动，从哪里开始

| 要改什么 | 首先看 | 什么时候再看别处 |
| --- | --- | --- |
| 主程序页面、设备页、组件列表 | `flutter-ui/lib/` | 页面布局与交互在 Dart 侧。设备调用、组件安装或 Android 权限问题，再查 `apps/app/src/main/` 的宿主实现。 |
| 原生悬浮面板、MCP、Android 服务 | `apps/app/` | 若问题只在某个脚本引擎中出现，再检查 `modules/engine/` 对应实现。 |
| 脚本运行 ID、任务状态、进程内统计 | [modules/runtime-contract/](../../modules/runtime-contract/src/main/java/com/jdkshen/runtime/contract/) | RunRequest、RunState、RunMetrics 由主程序与独立 APK 共用，模块不依赖 Android。具体进程回执见 `apps/app/src/flutterpoc/`，MCP 仍用 executionId 查询和停止。 |
| Flutter 与 Android 请求协议 | [Flutter 本地桥 API](Flutter本地桥API.md) | Flutter 调用见 `flutter-ui/lib/bridge.dart`，宿主协商和回执见 `FlutterBridgeProtocol.java`、`FlutterBridgeReply.java`。 |
| QuickJS、Node.js 24、脚本 API 与原生图像算法 | `modules/engine/src/main/` | JS 模块看 `assets/modules/` 和 `assets/node24/`。JNI、图色、帧缓存、棋盘检测看 `cpp/`。Rhino 实现看 `modules/engine-rhino/`、`modules/rhino-language/`，无障碍操作看 `modules/automator/`，共享代码看 `modules/common/`。 |
| 象棋组件、引擎与走棋示例 | `plugins/xiangqi-plugin/` | 走棋示例在 `samples/象棋自动走棋/`，插件构建会从这里取脚本。棋盘检测在运行时的 `cpp/`，Pikafish 源码在 `third-party/`。详见 [象棋插件源码导读](象棋插件源码导读.md)。 |
| 打包出的独立 APK | `apps/inrt/`、`plugins/apkbuilder-plugin/` | 前者提供独立 APK 的运行时模板，后者提供打包组件。制作模板看 `tools/build-slim-template.ps1`，制作和分发组件 ZIP 看 `tools/components/`。 |
| OCR 组件 | `plugins/ocr-plugin/` | 构建工程可以产出 APK。排查用户下载或升级时，检查分发的组件 ZIP、清单和宿主安装器。 |
| 主程序候选构建与发布 | `tools/flutter-poc/`、`tools/` | Flutter embedding 与原生库基座位于 `flutter-payload-base/`。候选构建和发布流程见[编译指南](编译指南.md)。 |
| App 内置示例 | [apps/app/src/main/assets/sample/](../../apps/app/src/main/assets/sample/) | 分为 Rhino、QuickJS 和 Node 三个目录。点文件行、运行和托管的操作见[脚本与大文件预览](分页预览与网页打包.md)。 |
| 训练与示例 | `chess-aistudio/`、`samples/` | 前者放象棋训练脚本，后者放用户可运行的示例。排查训练问题时先看脚本使用的模型、数据和输出路径。 |

## 根目录里容易混淆的文件

| 文件或目录 | 用途与整理方式 |
| --- | --- |
| `project-versions.json`、`version.json`、`plugin-release/plugins.json` | 工程版本以 [project-versions.json](../../project-versions.json) 为入口，主程序默认版本码还受模板和模型最低宿主版本约束。填写「已发布版本」时另核对对应渠道清单。 |
| `settings.gradle`、`build.gradle`、`gradlew`、`gradlew.bat` | 留在根目录，便于 Gradle 定位工程并保持现有调用方式。 |
| `build-miuix-debug.ps1`、`release.ps1` | 保留现有入口。只做本地编译时，使用 `.\build-miuix-debug.ps1 -NoPublish`。 |
| `Readme.md`、`AGENTS.md`、`LICENSE.md`、`requirements-build.txt` | 分别用于项目介绍、开发约定、许可证和构建依赖。本页可从 `AGENTS.md` 和[文档索引](../README.md) 进入。 |
| `local.properties` | 用于本机 Gradle 环境。保留构建所需的位置，可用 `git ls-files -- local.properties` 核实是否受 Git 跟踪。 |

## 三件事的处理状态（2026-11-22，均已收口）

### 1. `undefined/temp/task-native-stubs/` —— ✅ 已清理

该目录曾入库 5 个 Kotlin 文件（`GlobalAppContext`、`McpSettings`、`Pref`、`ToolkitException`、`ToolkitIo`），是早期某个脚本把未定义变量当路径写盘的产物。**已用 `git rm -r undefined/` 移除并提交**。

根因追查结论：全仓（排除 `build/`）已无 `task-native-stubs` 字符串引用，生成器脚本**不在当前仓库**，无法复现；作为防御，`.gitignore` 已加 `/%SystemDrive%/`（同类「路径变量未展开」残留的另一实例，曾出现 `%SystemDrive%/ProgramData/Microsoft/Windows/Caches/*.db`）。若日后再次出现同类目录，先 `git ls-files -- <目录>` 确认是否入库，再从构建/生成脚本的路径拼接查起。

### 2. 本地数据归档 —— ✅ 已完成

| 项 | 体积 | 处置 |
| --- | --- | --- |
| `chess-preview/`（121 张识别对比图） | 119.9 MB | 移到 `.artifacts/archive-local-20261122/`（未跟踪，保留证据） |
| `yolo26s.pt`（模型权重） | 19.5 MB | 同上 |
| `bench.raw`（基准数据） | 9.9 MB | 同上 |
| `tmp-node24-find-image-contract/`、`tmp-node24-images-contract/` | 0 | 空临时目录，已删除 |

`.artifacts/updates/` 是现役 LAN 更新源，未动。归档目录都在 `D:\ai-js-pro-artifacts\`（`.artifacts` 是指向 D: 的 junction，不占 C:）。

### 3. 报告入口 —— ✅ 已完成（2026-11-22）

[文档索引](../INDEX.md) 新增 **§4.4.0「2026-11-07 之后的新增报告 · 四类快捷入口」**：按「文件组件 / 脚本引擎 / 构建与验收 / 主程序发布」四类挑出 31 篇常用报告（带日期与标题，链接直达 `reports/`）。更早的 380 篇仍在 §4.4.1–§4.4.x 的主题索引里。

维护约定（INDEX.md §7）：新增报告/指南时在同一提交里补一行；本页新增时也已按此登记。

长文档分工：`docs/guides/` 放长期手册，`docs/plans/` 放方案，`docs/REMAINING_WORK.md` 维护待办，旧版 AGENTS 全文在 [历史归档](../reports/2026-11-21_AGENTS-history.txt)。

## 磁盘占用与清理基线（2026-11-22 清理后）

### `.artifacts/` 只保留「对源码/发布有用」的

| 保留 | 理由 |
| --- | --- |
| `updates/` | **LAN 更新源（红线）**：`update.json`（当前 dev-1630）、组件 ZIP 与 `components.json`、`plugins.json`。只按条清理：删旧候选 APK 时保留当前版本，删组件 ZIP 时只删不在 `components.json` 里的版本 |
| `pro-apk/`、`pro-base/`、`pro-official/`、`pro-libs/`、`pro-dexdump-classes*.txt` | AutoJs Pro 逆向参考（源码对齐/兼容判定依据，多份报告引用）|
| `AutoJsPro源码树-2026-11-09/` | Pro 源码树快照，上面的母本 |
| `archive-local-20261122/` | 一次性证据归档（棋盘识别对比图等），可随时删 |

其余 **AI 任务产物目录与散落文件（截图/logcat/UI dump/探测脚本）已清空**：`.artifacts` 从 27 GB 降到约 5 GB。清理时注意：被占用的目录可能 `EPERM`，用 `cmd /c rmdir /s /q` 或 `Remove-Item -Recurse -Force` 重试即可。

### 改动后的自查（2026-11-22 新增）

```powershell
node tools/check-engine-parity.mjs            # 三引擎公共 API 对拍（加载点 + Rhino/Node 运行时字段）
node tools/check-component-consistency.mjs    # 组件目录 ↔ 磁盘 ↔ 包内 component.json 对账
node tools/check-component-scenarios.mjs --device cccc62c7 --scenario all  # 组件升级/校验失败场景
node tools/check-resource-table-parity.mjs    # 宿主 vs 打包模板 resources.arsc（打包前必跑）
node tools/probe-chess-pipeline.mjs --device cccc62c7 --mode all  # 象棋链路分段测速
```

两端都支持 `--device cccc62c7` 在真机上跑；退出码 0 = 一致。判据不通过时**先怀疑判据本身**（首轮曾因只查
`node24/prelude.js` 误报 Node24 未加载 `common-api.js`，实际在 `Node24Prelude.MODULE_ASSETS` 里）。

### C: 盘优化

- **`.git/lfs/objects` 已迁到 D: 并用 junction 挂回**（`mklink /J`）：仓库 44 个 LFS 跟踪文件（`*.so`、`*.onnx`、`template.apk`、`flutter_embedding_release.jar`）的对象缓存约 7.6 GB，数据未丢、`git lfs fsck OK`。**不要用 `git lfs prune` 清这块**——历史是本地-only，prune 会从老提交里永久删掉二进制。
- **Gradle `build/` 中间产物**可安全删除（先 `gradlew --stop` 停 daemon、确认 `build/` 静默）：删后首次构建会全量重编，但代码与产物定义不变。批处理示例：`apps/app/build`、`apps/inrt/build`、`modules/*/build`、`plugins/*/build`。
- **`output/`** 只保留 `flutter-poc/`（红线：Flutter AOT 构建输入）与 `samples/`，其余任务目录按 `output/<任务名>-<日期>/` 约定用完即清。

## 怎样核对顶层目录/文件数

口径必须先说清是**提交树**还是**本机工作区**，两者不同：

```powershell
# 当前提交树：顶层目录数与 blob 数
@(git ls-tree -d --name-only HEAD).Count
@(git ls-tree HEAD | Where-Object { $_ -match '^\d+ blob ' }).Count

# 本机工作区（含隐藏项，排除 .git）
Get-ChildItem -LiteralPath . -Force -Directory | Where-Object { $_.Name -ne '.git' } | Select-Object -ExpandProperty Name
Get-ChildItem -LiteralPath . -Force -File | Select-Object -ExpandProperty Name
```

2026-11-22 实测：**提交树 16 个顶层目录 / 15 个 blob**；**本机根目录 21 个目录（含 7 个隐藏）+ 16 个文件（含隐藏）**，其中非隐藏具名目录 14 个。旧口径里的「16 个目录 + 16 个文件」是本机清单，且当时包含未入库的本地目录，不要直接写进发布说明。

文档正文以稳定的目录职责为主。需要文件数、体积或版本时，随该次盘点注明日期和统计范围。
