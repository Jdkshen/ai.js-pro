# 文件组件：构建、校验与分发

2026-11-17。文件组件迁移基线为 dev-1620，当前主程序 dev-1626 已发布到 GitHub 与局域网。内置 OCR、APK 打包和象棋引擎统一用 ZIP 文件组件，不需要安装对应的插件 APK。工程打包生成的独立应用仍是 APK。第三方插件保留既有接口，不属于本轮内置组件迁移范围。dev-1626增加内置ViewHost MCP与原生几何，虚拟屏真机按用户安排后测；组件载荷沿用dev-1623。Shizuku独立组件尚未实现。

## 当前分发

| 组件 | 版本 / versionCode | 说明 |
| --- | --- | --- |
| OCR | 1.0.2 / 3 | PPocr、完整 ML Kit pipeline 和中文/拉丁模型 |
| APK 打包 | 1.0.10 / 11 | 当前完整独立应用模板及 SDK；minAppVersion=1623，另有 1.0.9 / 1.0.7 兼容记录 |
| 象棋引擎 | 1.2.2 / 10 | Pikafish JNI / UCI、NNUE、脚本与识别资源 |

OCR、象棋组件的 `minAppVersion=1620`，新 APK 打包组件为 `minAppVersion=1623`；当前载荷均为 arm64-v8a。新打包组件 ZIP 为 75,973,321 字节，SHA-256 `e77ce7cfb02e287480083ac468aaffbf5e3ece2b9a988e56ac51610e6c469e34`；其中完整模板为 78,078,884 字节，SHA-256 `504b43baaa3c0940ca3b5d1fff370331c1e6250e4303600adc7307ef5238cf4b`。官方及局域网脚本目录均保留 1.0.9 / VC10 / minApp1621、1.0.7 / VC8 / minApp1620 的兼容包，共 5 条版本记录、3 个 id，自动选最高兼容版本。当前删除/锁修复见[验收记录](../../docs/reports/2026-11-17_组件删除与跨进程保护.md)，输入来源、制包命令及历史实机验收见：

- [OCR](README-ocr.md)
- [APK 打包](README-apkbuilder.md)
- [象棋引擎](README-xiangqi.md)
- [迁移与打包识别验收记录](../../docs/reports/2026-11-17_文件组件迁移与打包识别验收.md)

## GitHub 与自定义源

[GitHub 组件 Release](https://github.com/Jdkshen/ai.js-pro/releases/tag/components) 已发布脚本组件和MCP工具/编译环境。当前[主程序dev-1626](https://github.com/Jdkshen/ai.js-pro/releases/tag/dev-1626)与LAN同包：120263753字节，SHA `1ff4bfe6a30b16445ca5ee5e6b58e9f23b71ec2454139f189203f78a6704a84b`。App JVM1612项、JS58项、K40聚焦原生5项及ViewHost集成/自动还原/系统拖动通过。虚拟屏修复代码已合入但正向真机延期；Shizuku组件仅方案，未添加虚假安装入口，见[总验收](../../docs/reports/2026-11-18_ViewHost原生热路径接入与虚拟屏优化.md)和[后续方案](../../docs/reports/2026-11-18_Shizuku组件化内置可行方案.md)。本轮没有改脚本组件载荷，仍沿用dev-1623。

默认可信脚本目录的逻辑地址为 `https://raw.githubusercontent.com/Jdkshen/ai.js-pro/component-release/components.json`，MCP 工具清单逻辑地址为同目录 `<id>-arm64-v1.json`。默认请求实际使用 GitHub 官方 Contents API、`ref=component-release`、`Accept: application/vnd.github.raw+json` 及缓存破除参数；逻辑来源保持不变，`metadataRequestUrl` 仅供诊断。默认内部不再顺序补 raw 备用、多轮请求或扩大预算，403/429 如实失败。设置里的自定义 `update.json` 网址同时生效，脚本组件目录取同目录下 `components/components.json`，MCP 工具取 `components/<id>-arm64-v1.json`，C/C++ 自定义目录取 `toolchains/cpp-arm64-v1.json`；自定义和显式清单 URL 不改写、不擅自加参数。填写自定义源不会关闭默认公网源，清空则只使用默认源。

C/C++ 的默认清单逻辑地址同样为官方 raw 的 `cpp-arm64-v1.json`，其 ZIP 复用 `toolchains-cpp-r29-v1` 的既有附件。当前目录对应 13 个可下载组件 id（3 脚本 + 10 工具/编译），含旧主程序兼容包的发布计划共 26 项（13 ZIP + 13 清单/说明）、418,551,399 字节；Release 另保留不被当前目录引用的旧 1.0.8 ZIP，实际共 27 项（14 ZIP + 13 元数据）、494,523,010 字节。官方 `component-release` 分支仅发布 13 个元数据/说明文件，最新提交 `6188ba44d5876cfd57456877c28e85d4b67e2f82`，未上传本地源码历史。完整指纹、51 项工具来源复验和 HTTP21 项复验见 [GitHub 双源与 MCP 组件管理报告](../../docs/reports/2026-11-17_GitHub组件双源更新与MCP组件管理.md)。

每个候选的版本、附件 URL、大小和 SHA 保持绑定，切换源不会混用校验值。目录来自 GitHub 官方 HTTPS，ZIP 主附件沿用既有 `gh-proxy.com` 加速，清单的 `mirrors` 提供 GitHub 直连附件；代理只负责传输，不能替换官方目录的 SHA/大小。MCP 工具每个清单最多两镜像，切换仅更换附件 URL，版本/校验/活动版本守护保持原值。脚本文件组件按兼容 ABI/minAppVersion 和 versionCode 选择；实际使用的目录通过 `catalogUrls` / `selectedSource` 返回。工具组件按自己的工具清单格式下载，使用独立仓库，不把两类 ZIP 混装。

## 安装与使用

在主界面第四个「组件」页下载、导入 ZIP 或检查更新。页面在下载进行且可见时只读观察状态，结束后自动更新真实版本与大小；离开页面停止观察但不取消后台任务。加载器验证文件指纹后解压到应用私有目录，通过 DEX、原生库和文件资产接口装配；没有 `pm install` 步骤。已加载过原生库后升级组件，需要重启 AI.js Pro 使新版本生效。

三引擎继续兼容已知旧组件包名的 `plugins.load` 调用，由宿主映射到文件组件。Node 使用 `await require('plugins').load(...)`；不要假定存在全局 `plugins`。保留别名不表示恢复旧 APK 安装路径。

独立工程可在 `project.json` 声明所需组件，例如：

```json
{"components": ["ocr"]}
```

打包器将经过指纹校验的组件存入产物的 `assets/aijs-components/`。首次运行在该独立应用自己的私有目录安装，不借用 AI.js Pro 的目录或 UID。显式 `components: []` 表示不打入组件；省略字段时仅对受限工程源码做已知组件的静态推断，不遍历 `node_modules` 与构建目录。原生组件 ABI 必须与实际产物一致。

## MCP 调用

`file_component_list {}` 只读列出本机组件。显式下载或修复使用：

```json
{"name":"file_component_download","arguments":{"id":"ocr","retry":true}}
```

随后用 `file_component_auto_status {"id":"ocr"}` 轮询。MCP 的 `retry=true` 是主动修复入口，会允许替换同版本；已加载原生库时须遵守返回的重启提示。UI「检查更新」使用另一条非修复路径，同版本会校验并复用缓存。仅想判断是否有新版时，先比较本机版本与配置的组件清单，不要对每个已装组件反复发起修复。

`downloading` / `installing` 表示任务仍在运行；`installed=true`、`ready` 表示磁盘上存在可用版本，并不保证已升到清单最新版本。判断结果还需检查 `version`、`code`、`error`、`hint` 和 `warnings`：更新失败时会保留旧版及真实错误，不能只看 `ready` 就宣布升级成功。普通使用和只读刷新不主动查询更新；重复下载请求按组件单飞。

另外两个内置 id 为 `apkbuilder`、`xiangqi`。从手机 ZIP 安装使用 `file_component_install`；默认后台返回任务标识，再通过 `apk_job_status` / `apk_job_result` 取结果。停用用 `file_component_deactivate`，不代表卸载进程内已加载的原生库。

从 dev-1623 起，组件页提供独立的“删除”按钮，确认后删除本机版本文件及身份可确认的下载缓存；停用仍只取消激活。MCP 对应 `file_component_remove {"id":"..."}` 和 `apk_component_remove {"component":"..."}`；内建 D8/Smali/apksig 不可独立删除。占用或下载中会拒绝删除，成功后按真实清单刷新。删除不会移除源 ZIP、脚本或工程。为了保护跨进程锁，保留少量管理元数据；身份不明的断点缓存保留并返回 warnings，系统 DEX 优化缓存由系统管理。

## MCP 工具组件的检查与安装

MCP 工具页复用既有 `:tools` 隔离进程及 `ToolkitJobs`，不经 HTTP 调用自身。`apk_component_status {}` 只读列出 10 个可下载工具/编译组件，以及 D8/R8、Smali/Baksmali、APK 签名验签三个真实内建状态，不联网或下载。

```json
{"name":"apk_component_status","arguments":{"refresh":true}}
{"name":"apk_component_status","arguments":{"refresh":true,"component":"cpp"}}
```

显式检查默认后台返回 `jobId`，只获取目录，不安装。用 `apk_job_status` / `apk_job_result` 读取完成情况，再调用 `apk_component_status {}` 查看缓存的 `availableVersion`、`updateAvailable`、`sources`、`sourceErrors` 和安装事实。全量检查最多同时执行 4 个组件检查、6 个 HTTP 请求，共用 9 秒总时限；超时按 id 报错。取消使用 `apk_job_cancel`，剩余连接与临时 worker 会收尾。

需要下载或更新时调用 `apk_component_install {"component":"jadx"}`，C/C++ 使用 `component:"cpp"`，仍默认后台返回任务。C/C++ 与终端共享原有仓库；`source` 保留上游软件来源，`downloadSource` / `sourceLabel` 表示实际下载源。任务登记、安装成功和工具实际执行成功是不同事实，须分别核对。旧清单不能将新活动版本降级，活动版本被其他操作改变时返回 `COMPONENT_CHANGED`，重新检查后再试。

## 离线校验

构建脚本只重装箱已有插件构建产物；Java / DEX 和模板输入的编译仍由既有 Gradle 流程完成，不得把重新装箱写成重新编译源码。

```powershell
node tools/components/verify-component.mjs '<组件.zip>' --id ocr --selftest
```

其他组件使用对应 `--id apkbuilder` 或 `--id xiangqi`。校验器检查清单、路径、限额、入口 DEX、逐文件 SHA 和原生载荷；`--selftest` 还执行反例自检。JVM 实现复验可使用 `verify-poc-java.ps1`。协议依据见[文件形态组件设计](../../docs/plans/2026-11-16_文件形态组件_格式与加载器设计方案（task-147）.md)。

发布时使用 `publish-components-to-lan.ps1`，核对清单中的版本、大小、SHA与真实HTTP下载结果。制包输入不要混入旧原型；当新包提高minAppVersion时，发布目录和清单须保留此前的兼容包。生成多版本目录可使用 `build-components-manifest.mjs --all-versions`，并从经过审核的正式包目录取输入。不要将组件ZIP当作可安装APK。

K40 已卸载三种旧组件 APK，再验证三引擎调用和独立应用；具体通过项目与未覆盖场景以验收记录为准。

## 后续 GitHub 发布

使用已跟踪脚本，先不带 `--publish` 校验审核后计划里的实际路径、大小和 SHA，再用同一计划上传：

```powershell
python tools/publish-components-github.py --plan '<审核后的计划.json>' --report '<回执.json>'
python tools/publish-components-github.py --plan '<审核后的计划.json>' --report '<回执.json>' --publish
```

计划 `assets` 每项为 `path / name / size / sha256 / metadata`；ZIP 用 `metadata:false`，目录/说明用 `true`。同名 ZIP 不同指纹拒绝覆盖，上传顺序为档案先、目录后。本轮 `.artifacts/dual-source-20261117/component-publication-plan.json` 仅为实例，不是长期源码生成器。

发布工具在草稿转公开后重新读取最终Release/附件URL及digest，回执不保留临时untagged地址。

Release 附件发布后还须同步 `component-release` 的 13 个元数据/说明文件，否则默认源不会更新：`create_tree → create_commit（父为刚读取的当前 head）→ update_ref（expected_sha 租约保护）`，冲突时重新复核，不强推。不要推本地源码历史。详细核验与维护步骤见上面的双源报告。
