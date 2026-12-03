# 象棋文件组件：制作与真实代码验收

更新：2026-11-17。本轮手机验收和发布状态见[验收报告](../../docs/reports/2026-11-17_文件组件迁移与打包识别验收.md)。

OCR、APK 打包和象棋三个内置组件统一采用 ZIP 文件组件。象棋 ZIP 包含编译后的 SDK、JNI 引擎、Node UCI 载荷、NNUE、脚本与视觉模型/模板。安装目标是当前应用私有 `files/components/xiangqi/<version>/`，不通过 PackageManager 安装组件 APK。编译产生的插件 APK 仅作为制包中间输入，不能当作组件下载物发布。普通工程打包后生成的独立应用仍是 APK。

当前组件为 **1.2.2 / VC10 / minAppVersion 1620**，已完成 LAN staging 与 K40 下载校验。ZIP 为 63,592,490 B，SHA-256 `af34ac6e03f550525ae66ccd3afb08f73d14d48b108fa407de73177fdb0e4eb0`。

象棋文件 Context SDK 最低仍要求 `versionCode >= 8`；`versionCode=7` 等旧 SDK 会明确拒绝。APK 打包组件对应门槛为 `versionCode >= 4`。升级门槛是组件 SDK 版本号，不能通过只修改 `component.json` 让旧 DEX 获得文件 Context 兼容性。

先用父端统一构建编译最新插件源码，再在仓库根制包：

```powershell
node tools/components/build-xiangqi-component.mjs --apk plugins/xiangqi-plugin/build/outputs/apk/release/xiangqi-plugin-release.apk --version 1.2.2 --version-code 10 --min-app-version 1620 --out <任务目录>/xiangqi-component-pack-20261117
node tools/components/verify-component.mjs <输出ZIP> --id xiangqi --selftest
node --test tools/components/test-xiangqi-component.mjs
```

制包器拒绝：早于插件源码/原生载荷的 APK、缺 `FileComponentPaths` 的旧 DEX、多 DEX、缺 NNUE/识别模板、错误 JNI 导出、非 arm64、未按 16 KB 对齐的载荷。`component.json` 使用 `native.load=component`；JNI 必须由该组件的 DexClassLoader 自行加载，不能先从宿主类加载器 `System.load` 同一库。归档复用现有组件格式、逐文件 SHA 与确定性 ZIP 实现。

`--min-app-version` 接受非负安全整数，覆盖 `component.json.minAppVersion`；不传时沿用 `project-versions.json.appVersionCode`，显式 `0` 也生效。本轮新 SDK 需要 dev-1620 的文件 Context/Bridge，发布时显式使用 `1620`，避免旧主程序下载后加载失败。独立 APK 的随包 bootstrap 不拿该宿主下载目录门槛与应用自身 versionCode 比较，仍正常恢复自己的依赖。

```text
component.json
dex/classes.dex
lib/arm64-v8a/libxiangqi_engine.so
lib/arm64-v8a/libxiangqi_uci.so
lib/arm64-v8a/libxiangqi_uci_dotprod.so
assets/pikafish.nnue
assets/scripts/index.js
assets/scripts/{engine,library,uci-client,uci-parser}.js
assets/scripts/src/**
assets/scripts/assets/**
assets/scripts/templates/**
```

文件组件 Context 的 `getAssets()` 不提供 AssetManager。SDK 通过公开的 `getComponentDir/getComponentAssetsDir/getComponentManifestJson` 读取当前版本目录；NNUE 优先且严格使用该组件自己的完整权重，版本来自 `component.json`，脚本直接来自 `assets/scripts`。不借用宿主权重掩盖缺失资产。

设 `root` 为当前应用的 `files/components`：载荷目录为 `root/xiangqi/<version>`；`getFilesDir()` 返回独立可写目录 `root/.data/xiangqi/<version>`，缓存位于其中的 `cache/`。不要在受收据保护的载荷目录写日志、临时权重或运行缓存。

旧 `plugins.load("com.jdkshen.xiangqi.plugin")` 调用名称保留为 `xiangqi` 文件组件别名，不会因此查找已安装 APK。Rhino/QuickJS 可同步加载；Node 必须先 `await require("plugins").load(...)`，不依赖全局 `plugins`，随后按 SDK 的既有同步/异步方法契约调用。

工程希望独立 APK 携带象棋能力时，应在 `project.json` 中声明：

```json
{
  "components": ["xiangqi"],
  "abis": ["arm64-v8a"]
}
```

`components` 缺省时仅作有预算的静态推断；显式 `[]` 覆盖推断，表示不带组件。动态计算组件名必须显式声明。打包器从已校验目录导出 ZIP 到 APK 的 `assets/aijs-components`；独立应用再恢复到自己私有目录，不依赖原宿主的文件或安装态。导出验证原安装收据、manifest 和逐文件 SHA，恢复验证 ZIP 大小、整包 SHA 及内层声明。单个随包 ZIP 不得超过 256 MiB。

当前象棋 JNI/PIE 载荷仅声明 `arm64-v8a`；产物实际 SO 架构必须与组件 ABI 匹配。无 SO、仅 v7a 或混合且不明确的输出架构不能当作此组件已可运行。

Node 独立 UCI 的文件组件路线使用系统 `/system/bin/linker64`，并通过独立参数向量传入经清单校验的 PIE。它避免把可写 app-data 文件当作直接 execve 目标；具体 Android/SELinux 仍必须真机验证。`uciInfo.executionVerified=false` 只是静态可用性，只有 `uciok/readyok` 及短搜索成功才能验收。启动失败应保留真实错误，不能回退安装 APK 或标为成功。

真实验收至少包含以下四项，并在原安装式组件不可用时运行：

1. 三引擎分别加载 `com.jdkshen.xiangqi.plugin`（Node 使用 `await require("plugins").load(...)`），确认 `capabilities.componentKind=file-form`、脚本目录/NNUE 位于当前组件目录。
2. `engine.start({threads:1,hashMb:32})`，完整初始 FEN 短搜索，验证合法四字符着法，再 `stop/quit`。
3. Node `engine.createUci({compatible:true,threads:1,hashMb:32})`，真实启动/就绪/搜索/退出，记录 launcher、参数和 PID。
4. Rhino/QuickJS/Node `board.readFile(paths.scriptDir+"/assets/board-sift/board.png",{})`，比较 `layout`、`unknownCells=0` 与 32 个棋子。固定图的独立目视真值是 `rnbakab1r/9/3c2nc1/p1p1p1p1p/9/9/P1P1P1P1P/2N1C2C1/9/R1BAKABNR`；真值只作结果评分，不能注入识别器。

小型验收脚本归档于本轮 `.artifacts/components-file-only-20261117/plugin-fixtures/`：

| 脚本 | 引擎与用途 | 本轮手机状态 |
| --- | --- | --- |
| `xiangqi-jni-smoke.js` | Rhino/QuickJS，同步加载并做 JNI 短搜索 | **1.2.2 通过** |
| `xiangqi-node-jni-smoke.js` | Node，通过插件模块异步加载后做 JNI 短搜索 | **1.2.2 通过** |
| `xiangqi-node-uci-smoke.js` | Node，真实 UCI 启动、就绪和短搜索 | **1.2.2 通过** |
| `xiangqi-recognition-smoke.js` 及对应 Rhino/Node 脚本 | 三引擎固定棋盘图识别并独立比较真值 | **1.2.2 三引擎通过：32 子、unknownCells=0、精确 layout** |

本地已确认：制包/SDK Node 专项 **9/9**（含最低主程序版本覆盖和边界），文件路径反射 JUnit **4/4**，随包组件集成测试 **20/20**。最新 K40 已无旧的三个组件 APK；1.2.2 的三引擎固定图识别已通过，证据为 `.artifacts/components-file-only-20261117/device-*-xiangqi-recognition*-summary.json`。Rhino 本轮也完成实际 32 子识别，不再沿用旧版“Rhino 无法跑此识别”的结论；这不表示任意第三方 ES6 工程语法均兼容。最终 dev-1620 主包上的最新 1.2.2 三引擎 JNI 短搜索、Node 真实 UCI 启动/就绪/搜索也已通过，统一证据为 `.artifacts/components-file-only-20261117/device-results-latest.json`（整体 20/20）。

组件 native 升级后需要完全退出并冷启动；已实测重启保护会拒绝同进程新旧库混用，不能用仅停止脚本替代冷启动。

发布新清单时保留 OCR 与打包组件，并对本轮全部选定 ZIP 显式 pin SHA，避免挑到旧 SDK 或无载荷小包。最终发布的主包已构建安装，release/R8、非 debuggable，120,053,338 B，SHA-256 `2e1ed8d73f3a5326a2e603c2662d0b329c0c5bd69d15e08ff092c1266edd0962`。LAN 发布已完成，feed 1620，手机读取更新源 HTTP 200。


本轮手机结果限定 K40 arm64 的静态图和短搜索验收，不表示所有 ROM、所有设备或持续实战已验证。完整测试和最终主包记录见[迁移验收报告](../../docs/reports/2026-11-17_文件组件迁移与打包识别验收.md)。


## 最终更新安全回归与发布

隐藏目录过滤、显式更新重查和版本保护已完成完整回归：**app 1501 + engine 847 + inrt 13 = 2361，0 失败**；6 条版本安全单测已包含在 engine 847 中，不再加一次。Flutter 57/0、HTTP 集成 21/21、象棋插件 4/0、示例检查 358 项通过。正式组件 catalog 为 APKbuilder 1.0.7 / VC8、OCR 1.0.2 / VC3、象棋 1.2.2 / VC10，均 minAppVersion 1620；旧 APKbuilder 1.0.5/1.0.6 已移出 curated。最终主包已安装并再次完成最新组件矩阵20/20，已成功发布 LAN，feed 1620、手机 HTTP 200。主包 120,053,338 B，SHA-256 `2e1ed8d73f3a5326a2e603c2662d0b329c0c5bd69d15e08ff092c1266edd0962`；[局域网下载](http://192.168.10.7:8080/AI-js-Pro-Flutter-dev-1620.apk)。发布与四份产物 HTTP 字节/SHA 复核见 `ROOT/publish-1620.log`、`release-final-verification.json`，其中 ROOT 为 `.artifacts/components-file-only-20261117/`。


## 检查更新与本机可用状态

已修复“组件已 ready 后，点击检查更新仍直接返回”的问题：以前 `ensureAsync` 在判断 `UI_RETRY` 前就无条件采用已安装组件快路，导致按钮不重新查清单。现在显式 `UI_RETRY` 真正重查 catalog，并可绕过更新重试退避；普通脚本/页面取用仍保留本机 active 快路，不因每次使用组件都访问网络。

`ready` 只代表本机当前组件可用，不代表已检查到最新版。更新失败时旧 active 继续可用，同时保留 `code`、`error`、`hint`，不能把失败抹成“已经最新”。清单与 ZIP 的 `version`、`versionCode` 在安装提交前核对；过期 catalog 不得把较新 active 降级，返回值须报告实际保留/安装的版本，不能把目标版本或旧 active 冒充本次更新成功。

长期回归工具为 `tools/components/verify/verify-auto-update.py`：真实本地 HTTP 服务、编译当前组件生产源码，只有 Android 边界使用桩，**21/21 通过**；不以预编译引擎或假下载器替代完整更新路径。另有下载版本安全单测 **6/6 通过**。复现命令、功能结果和最终发布记录见[验收报告](../../docs/reports/2026-11-17_文件组件迁移与打包识别验收.md)。本地测试与已完成的手机/HTTP发布验证分开记录。


UI 与 MCP 的语义不同：UI“检查更新”走 `ensureAsync` 的显式重查，已实测 1.0.5→1.0.7；同版 UI 复查为 `bytes=0/fromCache=true/shaVerified=false`，表示本次未重下并重算远端整包 SHA。MCP `retry:true` 则走 `ensureRepairAsync` 主动修复，可同版本替换并返回 native 需重启 warnings；它不是 UI 无替换复查，也不承诺 `fromCache=true`。对应证据为 `release-apkbuilder-download-status-raw.json`、`release-ui-cache-verified-raw.json`、`release-cache-start-raw.json`、`release-apkbuilder-cache-verified-raw.json`。


最终组件页已无 `.data` 卡（`release-final-components.png`）；六个旧组件/自建测试应用包均未安装，工程/产物/证据保留，K40已冷启动返回组件页。最终复核记录活动MCP运行、终端作业、悬浮任务均为0，设备4未操作。
