# APK 打包组件：ZIP 分发、模板与独立应用

**dev-1768 起**，以下完整 `apkbuilder` SDK 与 [轻量模板组件](../../docs/guides/瘦身打包模板生成.md) 分开发布。普通独立打包可直接使用 `apk-template`，不需要下载整个 SDK。下文的内置模板回退说明适用于历史版本。

更新：2026-11-17。本页说明本轮文件组件迁移后的用法；本轮手机验收和发布状态见[验收报告](../../docs/reports/2026-11-17_文件组件迁移与打包识别验收.md)。

## 组件和 APK 的区别

OCR、APK 打包、象棋三个内置组件均以 ZIP 文件组件分发，由组件管理页下载、校验并安装到 AI.js Pro 自己的私有目录。无需安装组件 APK，也不通过 PackageManager 查找它们。

| 文件 | 用途 |
| --- | --- |
| `apkbuilder-component-<version>.zip` | 用户下载的打包组件，包含 DEX、SDK 脚本及生产版完整模板 |
| 组件内的 `assets/template.apk` | 生成独立应用所需的运行模板；作为普通文件读取，不安装为组件应用 |
| `apkbuilder-plugin-release.apk` | 编译 SDK 时的中间输入，用于提取新 DEX/资产；不作为组件下载物发布 |
| 用户工程生成的 `<应用名>.apk` | 最终独立 Android 应用；仍正常安装和运行 |

旧的内置包名调用保留为文件组件别名：

| 旧调用名称 | 文件组件 id |
| --- | --- |
| `org.autojs.autojspro.plugin.ocr` | `ocr` |
| `com.jdkshen.apkbuilder.plugin` | `apkbuilder` |
| `com.jdkshen.xiangqi.plugin` | `xiangqi` |

保留别名不表示继续从已安装的组件 APK 加载；缺少文件组件时应明确提示下载或升级。其他第三方插件不属于这三个内置组件的迁移范围。

## 制作可用的打包组件

先由统一构建流程编译最新 `apkbuilder-plugin` 源码，并把最新完整模板与配对的 `template-manifest.json` 放入构建输入。旧 DEX 不能只改清单版本号后重新发布。

文件 Context 兼容版的打包 SDK 最低要求仍是 `versionCode >= 4`。本轮完整模板的选用门槛则为 **versionCode >= 6**，当前已制包组件为 **1.0.7 / VC8 / minAppVersion 1620**。两种门槛不可混用：VC4/5 可以具有文件 Context SDK，但旧模板缺少最新随包 bootstrap 或 ML Kit native 路径兼容；主程序遇到旧模板会回退宿主内置模板，不把旧模板当作本轮完整运行时。

在仓库根运行，路径和版本替换为本次统一构建选定值：

```powershell
node tools/components/build-apkbuild-component.mjs --source apk --apk <最新插件构建输入.apk> --include-template --abi arm64-v8a --version 1.0.7 --version-code 8 --min-app-version 1620 --out <任务目录>/apkbuilder-component-pack-20261117
node tools/components/verify-component.mjs <输出组件.zip> --id apkbuilder --selftest
```

生产分发必须使用 `--include-template`。工具仍可生成不带模板的小包用于格式、指纹和体积实验，但安装这种小包不代表具有完整打包能力，不能将它替代生产组件。选择模板时需继续检查 `templatePresent`、`templateUsable`、`decision`，不能只看 `installed=true`。

`--min-app-version` 接受非负安全整数，覆盖 `component.json.minAppVersion`；不传时保持读取 `plugin.json.minAppVersion` 的原行为，显式 `0` 也会生效。本轮新 SDK 依赖 dev-1620 的文件 Context/Bridge，发布时必须显式设为 `1620`，防止旧主程序下载不可加载的新版组件。此下载目录门槛不用于拒绝独立 APK 自带组件的恢复：随包 bootstrap 使用应用自己的组件清单和载荷，不按应用自己的 versionCode 比较宿主更新目录门槛。

`--template` 覆盖输入时，模板必须与其指纹清单配对。校验失败应停止制包，不能沿用旧模板冒充最新运行时。当前示例声明 `arm64-v8a`；不能把它解释成已经提供或验证了 v7a 模板。

ZIP 的主要内容：

```text
component.json
dex/classes.dex
assets/scripts/index.js
assets/template-manifest.json
assets/template.apk
```

APK 的清单、资源表和签名不作为文件组件安装态。最终独立应用的 Android 清单、资源和签名来自正常 APK 打包流程。

## SDK 从文件目录读取

组件入口仍使用 `PluginRegistry.loadDefault(...)`，宿主传入文件组件 Context。SDK 通过 `getComponentDir()`、`getComponentAssetsDir()`、`getComponentManifestJson()` 读取目录、模板和版本，不依赖组件的 AssetManager 或 PackageManager。

设 `root` 为当前应用的 `files/components`：

```text
root/apkbuilder/<version>/                 # 校验后的组件载荷
root/apkbuilder/<version>/assets/template.apk
root/.data/apkbuilder/<version>/           # getFilesDir() 返回的可写数据目录
root/.data/apkbuilder/<version>/cache/     # getCacheDir()
```

不要把缓存或运行数据写入载荷目录。安装收据保护载荷目录的 manifest 和文件清单；可写数据位于单独的 `.data` 目录。

Rhino、QuickJS 可继续同步调用旧包名：

```javascript
var builder = plugins.load("com.jdkshen.apkbuilder.plugin");
console.log(builder.capabilities);
```

Node 通过 `require("plugins")` 取得模块，加载是异步的；不要依赖全局 `plugins` 变量：

```javascript
(async function () {
  const builder = await require("plugins").load("com.jdkshen.apkbuilder.plugin");
  console.log(builder.capabilities);
})().catch(console.error);
```

调用原有 SDK 方法时继续遵循其参数与返回值；文件迁移不意味着把所有方法改为 Promise。

## 工程依赖和独立 APK 恢复

工程在 `project.json` 声明运行时真正需要的组件：

```json
{
  "components": ["ocr", "xiangqi"],
  "abis": ["arm64-v8a"]
}
```

`components` 缺省时仅做有预算的静态推断；显式 `[]` 会覆盖推断，表示不随包带组件。组件名由变量、配置或其他动态逻辑决定时必须显式声明。打包工具使用打包组件，不代表生成的应用也必须带 `apkbuilder`；只有应用自己的脚本运行时调用它，才应把它列为依赖。

打包器从本机已校验的文件组件目录导出所需 ZIP，写入最终 APK 的 `assets/aijs-components/` 与 `manifest.json`。独立应用首次需要组件时，经 `ComponentBundledInstaller` 恢复到**该应用自己 UID 下**的 `files/components`，不借用 AI.js Pro 私有目录，不安装另一个组件 APK。

导出前验证原安装收据以及 manifest/载荷 SHA；导出 ZIP 的大小和整包 SHA 写入随包清单，恢复时再次校验。组件 ZIP 最大 256 MiB，且仍受解压条目和总量限制。SHA 与收据用于完整性检查，不替代最终 APK 的签名流程。

有 `native.abi` 的组件必须与最终实际产出的 SO 架构匹配；缺少 SO、错误架构或混合且不明确的架构组合应在打包时失败。打包组件自己的 DEX 没有 JNI，也不能因此推定内部模板具有所有 ABI。

## 验证与发布检查

本轮本地已确认：随包组件测试 **20/20**，包含单文件依赖、显式空数组、收据和联动篡改、SDK 升级门槛、大小边界、ABI，以及真实 `stage → ComponentBundledInstaller.Core → 新私有目录` 恢复。打包工具参数测试 **7/7**，覆盖默认兼容、最低主程序版本覆盖/边界与 ABI。

上述本地测试使用小型安装契约 fixture。另保留此前 K40 实测记录：组件 1.0.5 / VC6 从局域网下载并通过 SHA；使用 VC6 模板生成的独立 Rhino APK，PPocr 与显式 ML Kit 都识别出 `HELLO 2026 1234567890`。原始界面证据为 `.artifacts/components-file-only-20261117/ui-rhino-native-compat.json`。最新手机打包的独立 QuickJS、Node APK 也已完成 PPocr/ML Kit 双后端识别，日志分别为 `standalone-quickjs-native-compat-logcat.txt`、`standalone-node-ocr-final-logcat.txt`；VM 标记确认实际使用 QuickJS、Node 24.22.0。Rhino 最终 VM 断言也已通过：09:57:37–38，主进程 PID 2199、脚本进程 PID 2489，继承链为 `XJavaScriptEngine → LoopBasedJavaScriptEngine → RhinoJavaScriptEngine`。PPocr 592ms、ML Kit 124ms，均识别 `HELLO 2026 1234567890`、返回 2 个结果并 release/pass；证据为 `.artifacts/components-file-only-20261117/ui-rhino-ship-independent-ocr.json` 和 `standalone-rhino-ship-logcat.txt`。

当前 1.0.7 / VC8 组件 ZIP 为 **75,970,140 B**，SHA-256 `17b18b2ee28a172829267c8e0670ce89f1f4634f39882e6937ef50381753b6d5`，已完成制包、离线校验与 LAN 发布，K40 真实 UI 从1.0.5升级到1.0.7，75,970,140 B、shaVerified=true。完整模板为 **78,072,784 B**，SHA-256 `fda30742ba40bfd57a2d7ebf4d72e7715e50a63454962781d89581d498234116`；SDK DEX 保持 **8,532 B**。此次模板仅同步更新检查和版本保护，不改变 OCR 算法；此前独立三 APK 的 1.0.5 模板实测保留为历史结果，最新模板额外 Node 打包/安装/双后端识别已通过，详见下文。最终发布的 dev-1620 主包已构建安装，release/R8、非 debuggable；主包大小 120,053,338 B，SHA-256 `2e1ed8d73f3a5326a2e603c2662d0b329c0c5bd69d15e08ff092c1266edd0962`。主包文件为 `.artifacts/components-file-only-20261117/candidate-release-1620/AI-js-Pro-Flutter-release-candidate-1620.apk`。

组件包含 native 的版本更新后，应完全退出并冷启动应用；已实测重启保护会拒绝在同一进程混用新旧 native，停止脚本不等于卸载 SO。

发布清单使用 `components.json`，同时保留 `ocr,apkbuilder,xiangqi` 三个选定 ZIP。每个 id 显式 pin 本次 ZIP 的完整 SHA，避免自动候选选择选到旧 SDK 或无模板实验包。旧1.0.5模板三引擎实测与最终1.0.7模板额外Node实测分别保留；最终主包最新20/20通过并已LAN发布。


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
