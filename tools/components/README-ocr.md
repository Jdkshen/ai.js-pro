# OCR 文件组件：PPocr 与 ML Kit 完整载荷

## OCR 1.0.4（versionCode 5）

本版保留原有模型与两套后端。PP-OCR 先截取选区再转换色彩，检测框按旋转后在图像中的实际宽高校验，修复窄条选区整行文字被误滤。更新组件后需重新启动应用，原生版本应为 `PPOCR ncnn 1.1 (ppocrv5/v6)`。

本次候选包基于核验过的 1.0.3 组件，沿用同版加载入口，未重编 DEX。用 NDK r27c 及 OpenCV 5 编译 `modules/engine/src/main/cpp` 的 `ppocr` 目标（Release、arm64-v8a、android-21、c++_static），替换 `lib/arm64-v8a/libppocr.so` 并更新组件清单，另 34 项资源字节未变。工程内原生载荷放在 `plugins/ocr-plugin/payload/lib/arm64-v8a/`，执行 `node tools/plugins/sync-ocr-plugin-payload.mjs` 同步锁文件和插件目录，再构建插件用于后续版本。

三个脚本引擎共用宿主会话。PP-OCR 对不超过 262144 像素的 ARGB_8888 输入只保留最近一次成功结果，逐像素相同且 `max` 一致才可复用。返回的坐标按当前选区重新计算，`release()` 清除缓存。旧版 1.0 原生库仅在窄条有候选框却没有任何识别线程时尝试补边一次，限长边 1536 像素以内。ML Kit 对小于 32 像素的边补色，避免读入相邻文字。

在安装好组件的手机上用 Rhino 运行 `tools/pro-api/ocr-region-contract.js`，可验证合成图的识别框、重复调用、移动选区、修改像素和空白边缘，不需要录屏。结果将相同画面和变化画面的耗时分开报告。

## 1.0.2 历史记录

更新：2026-11-17。本轮修复补齐旧 OCR 1.0.1 ZIP 缺少的 ML Kit pipeline 与中文模型。当前 **OCR 1.0.2 / VC3 / minAppVersion 1620** 已完成 LAN staging 与 K40 下载校验。内置 OCR 以 ZIP 文件组件分发，不安装组件 APK；主 APK 与独立应用模板不重新内置这些大载荷。普通工程打包产物仍是 APK。

## 新版组件内容与来源

OCR 1.0.2、`versionCode=3`、`minAppVersion=1620` 保留 PPocr 载荷，并增加完整 ML Kit 载荷：

| 载荷 | 组件内路径 | 本轮输入来源 |
| --- | --- | --- |
| 5 个 PPocr 模型 | `assets/ocr/models/**` | 原 OCR 插件构建输入，继续与 `plugins/ocr-plugin/payload-sources.json` 对账 |
| PPocr JNI 与 C++ 运行库 | `lib/arm64-v8a/libppocr.so`、`libc++_shared.so` | 同上，不替换已有字节 |
| ML Kit pipeline | `lib/arm64-v8a/libmlkit_google_ocr_pipeline.so` | `com.google.mlkit:text-recognition-bundled-common:17.0.0` AAR 的 `jni/arm64-v8a/` |
| 完整 ML Kit 中文/拉丁模型树 | `assets/mlkit-google-ocr-models/**` | `com.google.mlkit:text-recognition-chinese:16.0.1` AAR，全部 25 文件原样保留 |
| SDK DEX 与脚本 | `dex/classes.dex`、`assets/scripts/index.js` | 原 OCR 插件构建输入；宿主 OCR 桥负责实际后端调用 |

本地真实 AAR 的 pipeline 为 **11,064,544 B**，SHA-256：

```text
fa41d509a661e8aa8b3e3ac1a28541f8823f308414fcad733fe26d61feea2646
```

该 arm64 库的 3 个 PT_LOAD 段均为 16,384 字节对齐。25 个 ML Kit 模型总计 **2,490,310 B**。制包器原样复制 AAR 资产路径，包含 Hani/Latn 权重、LabelMap、检测器、布局模型和 runner/engine 配置，不只复制其中一个权重文件。

`modelsDir` 保持 `assets/ocr/models`，供 PPocr 使用。ML Kit 路径单独为 `assets/mlkit-google-ocr-models`，不能把两者混用。原始 `component.json` 的 `mlkit` 扩展段记录模型目录、库路径、数量、字节数及两个输入 AAR 的 SHA。

## 制包命令

先取得最新可用的 OCR 插件构建输入和两个真实 AAR。本工具不运行 Gradle，也不编译或修改 Java；AAR 路径由参数提供，脚本不硬编码本机 Gradle 缓存路径。

在仓库根运行，替换两个输入路径：

```powershell
$ocrCommonAar = '<本机缓存>/text-recognition-bundled-common-17.0.0.aar'
$ocrChineseAar = '<本机缓存>/text-recognition-chinese-16.0.1.aar'
$versions = Get-Content -Raw project-versions.json | ConvertFrom-Json
node tools/components/build-ocr-component.mjs --source apk --apk plugins/ocr-plugin/build/outputs/apk/release/ocr-plugin-release.apk --version $versions.ocrPluginVersionName --version-code $versions.ocrPluginVersionCode --min-app-version 1620 --mlkit-common-aar $ocrCommonAar --mlkit-chinese-aar $ocrChineseAar --out '<任务目录>/ocr-component-pack' --json
node tools/components/verify-component.mjs <输出ZIP> --id ocr --selftest
```

若输入本身已带完整 pipeline 和模型，可以省略 AAR 参数；仍会验证全部必需文件、路径和 16 KB 对齐。缺库、缺任意一个必需模型、模型为空、同路径存在不同载荷时直接失败，不再生成仅有 PPocr 却宣称含 ML Kit 的包。

旧 `--include-mlkit-models` 参数继续接受，但新版始终保留并要求完整 ML Kit 载荷，不再默认排除模型。`--version-code`、`--min-app-version` 接受非负安全整数；省略时保留原 APK/发布清单版本号、`plugin.json.minAppVersion` 的读取逻辑。新载荷需配合 dev-1620 的文件路径、native 搜索与 ML Kit 资产桥，发布时显式设 `--min-app-version 1620`。

`--check` 使用相同输入和选项重算，比较既有 ZIP 的整包 SHA，不写入新包。未重新编译 OCR DEX 的原因须保留在候选来源记录中，不能声称重新构建了插件源码。

## 加载、完整性与独立 APK

`native.load=host` 必须保留。OCR Java 实现位于宿主，JNI 必须绑定宿主类加载器；不能改成象棋组件使用的 `native.load=component`。

本轮声明库顺序：

```json
{
  "load": "host",
  "abi": "arm64-v8a",
  "libraries": [
    "libc++_shared.so",
    "libmlkit_google_ocr_pipeline.so",
    "libppocr.so"
  ]
}
```

PPocr 的 OpenCV 依赖由当前宿主/运行模板已有的 OpenCV 库提供。ML Kit 的 `libEGL.so` 为系统依赖；离线检查器可能仍将它列在未随包依赖警告中。静态对齐、文件存在或 `System.load` 成功都不等于 ML Kit 模型可读，必须实测资产桥和识别结果。

文件组件安装到 `root/ocr/<version>`，其中 `root=<当前应用 filesDir>/components`；可写数据在 `root/.data/ocr/<version>`，不放入受安装收据保护的载荷目录。`files` 记录所有 35 个载荷文件的 SHA，安装收据进一步保护 manifest 与文件清单。

Rhino/QuickJS 的旧 `plugins.load('org.autojs.autojspro.plugin.ocr')` 保留为 `ocr` 文件组件别名。Node 通过模块加载：`await require("plugins").load("org.autojs.autojspro.plugin.ocr")`，不要使用全局 `plugins` 示例。工程需随独立 APK 带 OCR 时，在 `project.json` 显式写 `components: ["ocr"]`；`components: []` 覆盖推断，动态组件名称必须显式声明。随包 ZIP 从独立应用自身资产恢复到它自己的私有目录，不依赖原 AI.js Pro 或组件 APK 的安装态。随包 bootstrap 不拿最终应用 versionCode 与宿主目录的最低版本门槛比较。

## 本地验收和手机边界

本轮工具测试 **9/9 通过**，真实 AAR 测试未跳过：

- 校验 CLI 的默认值、versionCode/minAppVersion 的边界与帮助。
- 两个真实 AAR 合入后，25 个模型逐文件与源 AAR 字节相同；原 PP 资产不变。
- 逐个删除任意模型均被拒绝；仅有 pipeline 也不能当作完整组件。
- 重复合并相同字节稳定，不同载荷冲突时拒绝覆盖。
- pipeline 的 AArch64、SHA 和 16 KB ELF 对齐检查通过。

复跑测试时显式传真实本机 AAR 路径；未提供时对应集成测试会标为跳过，不能报告完整通过：

```powershell
$env:MLKIT_COMMON_AAR = $ocrCommonAar
$env:MLKIT_CHINESE_AAR = $ocrChineseAar
node --test tools/components/test-ocr-component.mjs
```

本轮 ZIP 在 `.artifacts/components-file-only-20261117/ocr-mlkit-candidate/ocr-component-pack-20261117/ocr-component-1.0.2.zip`，大小 **21,119,547 B**，SHA-256：

```text
deb3796619291e312f9189016860c86a2f5a2fbbf637b13185f0ca7140265a9c
```

ZIP 包含 36 个条目，35 项载荷 SHA，保留完整 PPocr。所有 3 个 SO 的 PT_LOAD 对齐已另行检查为 16 KB。原始日志和独立检查在 `.artifacts/components-file-only-20261117/ocr-mlkit-candidate/` 下的 `build.log`、`tool-tests.log`、`verify.log`、`inspection.json`。

此前 K40 使用 APK 打包组件 1.0.5 / VC6 模板生成独立 Rhino APK，PPocr 与显式 ML Kit 均识别出 `HELLO 2026 1234567890`，各 2 个结果，并正常 release/pass。证据为 `.artifacts/components-file-only-20261117/ui-rhino-native-compat.json`。独立 QuickJS、Node APK 的双后端也已通过，VM 断言分别确认 QuickJS 与 Node 24.22.0；证据为同任务目录 `standalone-quickjs-native-compat-logcat.txt`、`standalone-node-ocr-final-logcat.txt`。Node 最终通过记录为 09:42、PID 32266；此前把 PP 专属 `threads` 参数传给 ML Kit 的失败日志不属于最终通过轮次，ML Kit 调用必须去掉该参数。Rhino 最终 VM 断言也已通过：09:57:37–38，主进程 PID 2199、脚本进程 PID 2489，继承链为 `XJavaScriptEngine → LoopBasedJavaScriptEngine → RhinoJavaScriptEngine`。PPocr 592ms、ML Kit 124ms，均识别 `HELLO 2026 1234567890`、返回 2 个结果并 release/pass；证据为 `.artifacts/components-file-only-20261117/ui-rhino-ship-independent-ocr.json` 和 `standalone-rhino-ship-logcat.txt`。

最终发布的 release/R8、非 debuggable 主包已安装，三引擎最新组件矩阵 **20/20 通过**，包含 PPocr、旧包名别名与显式 ML Kit；证据为 `.artifacts/components-file-only-20261117/device-results-latest.json`。主包未内置 OCR native/模型，识别实际使用文件组件。

组件 native 升级后需完全退出并冷启动应用。已实测重启保护会拒绝同进程新旧库混用；仅停止脚本不会卸载已加载的 SO。最终发布主包为 dev-1620，120,053,338 B，SHA-256 `2e1ed8d73f3a5326a2e603c2662d0b329c0c5bd69d15e08ff092c1266edd0962`；LAN 发布已完成，feed 1620、手机 HTTP 200；不自动点击授权弹窗。

完整迁移和按版本区分的测试矩阵见[本轮验收报告](../../docs/reports/2026-11-17_文件组件迁移与打包识别验收.md)。


本轮手机结果限定 K40 arm64 的静态图和短搜索验收，不表示所有 ROM、所有设备或持续实战已验证。完整测试和最终主包记录见[迁移验收报告](../../docs/reports/2026-11-17_文件组件迁移与打包识别验收.md)。


## 独立 APK 的载荷核验

三份独立 APK 内导出的 OCR ZIP SHA 都是 `79a4913d57e2e6d5995772d04592f7e6358d68f5ed39cbb0e0c6c9bf00335787`，35 个载荷文件 SHA 与正式 OCR 1.0.2 ZIP 完全一致。导出 ZIP 经过重新压缩，容器字节和正式分发 ZIP 不同，不能直接要求整包 SHA 等于 `deb379…`。证据为 `.artifacts/components-file-only-20261117/standalone-final-artifact-validation.json`。

Rhino 最终复核应用为 `FileComp-rhino-ship-verified.apk`，97,321,479 B，SHA-256 `70798dc54099ea61c151f85e81773f830ebc46bfa2d01f06bd5894c4ddf22050`。该 SHA 属于独立测试应用，不是主程序或 OCR ZIP。


## 最终更新安全回归与发布

隐藏目录过滤、显式更新重查和版本保护已完成完整回归：**app 1501 + engine 847 + inrt 13 = 2361，0 失败**；6 条版本安全单测已包含在 engine 847 中，不再加一次。Flutter 57/0、HTTP 集成 21/21、象棋插件 4/0、示例检查 358 项通过。正式组件 catalog 为 APKbuilder 1.0.7 / VC8、OCR 1.0.2 / VC3、象棋 1.2.2 / VC10，均 minAppVersion 1620；旧 APKbuilder 1.0.5/1.0.6 已移出 curated。最终主包已安装并再次完成最新组件矩阵20/20，已成功发布 LAN，feed 1620、手机 HTTP 200。主包 120,053,338 B，SHA-256 `2e1ed8d73f3a5326a2e603c2662d0b329c0c5bd69d15e08ff092c1266edd0962`；[局域网下载](http://192.168.10.7:8080/AI-js-Pro-Flutter-dev-1620.apk)。发布与四份产物 HTTP 字节/SHA 复核见 `ROOT/publish-1620.log`、`release-final-verification.json`，其中 ROOT 为 `.artifacts/components-file-only-20261117/`。


## 检查更新与本机可用状态

已修复“组件已 ready 后，点击检查更新仍直接返回”的问题：以前 `ensureAsync` 在判断 `UI_RETRY` 前就无条件采用已安装组件快路，导致按钮不重新查清单。现在显式 `UI_RETRY` 真正重查 catalog，并可绕过更新重试退避；普通脚本/页面取用仍保留本机 active 快路，不因每次使用组件都访问网络。

`ready` 只代表本机当前组件可用，不代表已检查到最新版。更新失败时旧 active 继续可用，同时保留 `code`、`error`、`hint`，不能把失败抹成“已经最新”。清单与 ZIP 的 `version`、`versionCode` 在安装提交前核对；过期 catalog 不得把较新 active 降级，返回值须报告实际保留/安装的版本，不能把目标版本或旧 active 冒充本次更新成功。

长期回归工具为 `tools/components/verify/verify-auto-update.py`：真实本地 HTTP 服务、编译当前组件生产源码，只有 Android 边界使用桩，**21/21 通过**；不以预编译引擎或假下载器替代完整更新路径。另有下载版本安全单测 **6/6 通过**。复现命令、功能结果和最终发布记录见[验收报告](../../docs/reports/2026-11-17_文件组件迁移与打包识别验收.md)。本地测试与已完成的手机/HTTP发布验证分开记录。


UI 与 MCP 的语义不同：UI“检查更新”走 `ensureAsync` 的显式重查，已实测 1.0.5→1.0.7；同版 UI 复查为 `bytes=0/fromCache=true/shaVerified=false`，表示本次未重下并重算远端整包 SHA。MCP `retry:true` 则走 `ensureRepairAsync` 主动修复，可同版本替换并返回 native 需重启 warnings；它不是 UI 无替换复查，也不承诺 `fromCache=true`。对应证据为 `release-apkbuilder-download-status-raw.json`、`release-ui-cache-verified-raw.json`、`release-cache-start-raw.json`、`release-apkbuilder-cache-verified-raw.json`。


## 最终模板额外 Node 实测

最新 1.0.7 / VC8 模板已在手机额外打包并安装 `FileComp-node-release-1620.apk`，97,322,055 B，SHA-256 `8d88d11116ea3e75531b9864c8b638ea4ff8dacee5e72a69d849e30b393fefe9`。10:38:01–02，script PID 6036，实际 Node 24.22.0 / V8 13.6；PPocr 615ms、ML Kit 269ms，均精确得到 `HELLO 2026 1234567890` 并 release/pass。导出 OCR ZIP 的 `79a491…` 与35项载荷也已再次核验。证据为任务目录中的 `standalone-node-release-summary.json`、`standalone-node-release-logcat.txt`、`ui-node-release-independent-ocr.json`。此前1.0.5模板三引擎记录保留为历史，不声称三引擎均重打了最终模板。


最终组件页已无 `.data` 卡（`release-final-components.png`）；六个旧组件/自建测试应用包均未安装，工程/产物/证据保留，K40已冷启动返回组件页。最终复核记录活动MCP运行、终端作业、悬浮任务均为0，设备4未操作。
