# 阶段 B · fix-component：A-03 手动 ZIP minAppVersion + A-05 组件一致性检查可移植

- 执行：b-fix-component（子 agent）｜日期：2026-12-17｜基线：main HEAD 387ad1db
- 范围：Wave 1.3 必做 A-03（手动 ZIP 安装补 minAppVersion）+ 可选 A-05（一致性检查可移植；已做）
- 边界：未 git add/commit/checkout/reset/push；未改版本号/CHANGELOG/.artifacts/LAN/设备；未构建 APK；未联网/连 adb/MCP。
- 未跑全量（Lead 负责）：engine 全量、app 测试、Flutter。
- 本文件：output/stageb-fixes/fix-component.md；日志证据：output/stageb-fixes/fix-component-evidence/（含 test-results-components/ 15 份 JUnit XML 快照）。

## 0. 结论速览

| 项 | 改前 | 改后 |
|---|---|---|
| A-03 手动 ZIP minAppVersion | minAppVersion=999999 的 ocr@9.9.9 ZIP 经 5 参 install 仍 INSTALLED（HEAD 复现） | appVersionCode=465 时拒：COMPONENT_MIN_APP_VERSION，未建 ocr 目录；=465/新宿主放行；0/缺省仍旧语义 |
| A-03 Flutter/MCP 接线 | 两入口 -> ComponentRegistry.install，无宿主 versionCode | Registry 读宿主 versionCode 后传入；读失败按 0=不判 |
| A-05 一致性检查 | 固定读仓库 .artifacts + execFileSync('powershell') 读 zip；干净 root/Linux CI 不能跑 | --root/--catalog；纯 Node ZIP（EOCD/中央目录/deflate/store），无 PowerShell 可跑 |
| A-05 Node 测试 | 5 passed | 9 passed（原 5 条原样 + 4 条可移植用例） |
| 真实 staging | 23 problems | 仍 23 problems、exit 1（未掩盖；staging 缺口不属本项修改目标） |

改动文件（仅这些；其他 agent 的并发改动未参与本项）：
1. modules/engine/src/main/java/com/stardust/autojs/components/ComponentInstaller.java（M）
2. modules/engine/src/main/java/com/stardust/autojs/components/ComponentRegistry.java（M）
3. modules/engine/src/main/java/com/stardust/autojs/components/ComponentAutoProvisioner.java（M，仅 appVersionCode 委托 1 处）
4. modules/engine/src/test/java/com/stardust/autojs/components/ComponentInstallerMinAppVersionTest.java（新增，9 测试）
5. tools/check-component-consistency.mjs（M）
6. tools/tests/check-component-consistency-json.test.mjs（M，+4 用例）

（注：git status 里的 flutter-ui/...、OpenCvYoloDetector*、task_page*、__yolo__.js、ComponentAutoProvisionerKnownIdsTest.java 等是其他 agent 的改动，不是本项的。）

---

## 1. A-03 · 手动 ZIP 安装 minAppVersion

### 1.1 改前证据（HEAD 387ad1db 复现）

- 先复跑审计的 JVM 探针（不改仓库文件）：把 output/arch-audit/p1-meta/minapp-probe/MinAppVersionBypassProbe.java 用 JDK17 + engine 已编 classes + org.json + android.jar 重编后运行（output/stageb-fixes/fix-component-evidence/probe-baseline-classes/、probe-work/）。
- 真实输出（baseline-probe-java.log）：
  - I C-COMP ComponentInstaller: installed id=ocr version=9.9.9 files=3 sha256Verified=2 replaced=false elapsedMs=139 warnings=0 dir=...\ocr\9.9.9
  - RESULT=INSTALLED version=9.9.9 minAppVersion=999999
  - javac_exit=0 / java_exit=0
- 结论：HEAD 上手动 ZIP 安装完全忽略 component.json 的 minAppVersion（审计 A-03 成立）。

### 1.2 测试先行：红 → 绿

1) **写测试后、实现前（编译红）**：新增测试引用 InstallRequest.appVersionCode(...) 与新字段；Gradle：
   .\gradlew.bat :engine:testDebugUnitTest --tests 'com.stardust.autojs.components.ComponentInstallerMinAppVersionTest' --console=plain --offline
   → > Task :engine:compileDebugUnitTestJavaWithJavac FAILED，exit 1；javac 报 找不到符号 appVersionCode(int)/appVersionCode。
   日志：fix-component-evidence/red-1-compile.log。
2) **只加字段 + setter、还没加校验时（行为红）**：同一测试直接 JUnit4 跑（当时另一 agent 的 OpenCvYoloDetector 临时编译红色挡住了 Gradle unit test 编译；用同份 Gradle 刚编出的 main classes 跑，不改仓库）：
   java -cp ... org.junit.runner.JUnitCore com.stardust.autojs.components.ComponentInstallerMinAppVersionTest
   → Tests run: 9, Failures: 3（恰好 3 条负例：incompatible... / rejectedUpgrade... / rejectedReplacement...），exit 1。
   失败均是 “minAppVersion=999999 must reject ...” / “incompatible upgrade must be rejected” / “incompatible replacement must be rejected” —— 即安装成功而没有抛错。
   日志：fix-component-evidence/red-2-manual-junit.log（red-2-assertion.log 是同阶段 Gradle 被别人的临时编译错误挡住的记录）。
3) **加校验 + 接线后（Gradle 绿）**：见 §1.4。

### 1.3 改动与关键逻辑

#### ComponentInstaller.java
- InstallRequest 增加 public int appVersionCode（默认 0）；链式 setter appVersionCode(int)。
  行：字段 62-63，setter 89。旧调用/5 参 install 全部默认 0 → 不判 → 源码与行为兼容。
- installLocked 在 metadata 解析 + expectedId/expectedVersion/expectedVersionCode/ABI 校验之后、
  preserveNewer/建目录/解压之前增加（行 231-240）：
  ~~~java
  if (request.appVersionCode > 0 && metadata.minAppVersion() > 0
          && request.appVersionCode < metadata.minAppVersion()) {
      throw new ComponentException(ComponentDownloader.CODE_MIN_APP_VERSION, id, zip.getAbsolutePath(),
              "组件包 minAppVersion=" + metadata.minAppVersion()
                      + " 高于本机 appVersionCode=" + request.appVersionCode
                      + "（宿主版本过低）：请升级 App 后重试；未解压，已安装版本未改动");
  }
  ~~~
- 错误码复用 ComponentDownloader.CODE_MIN_APP_VERSION = "COMPONENT_MIN_APP_VERSION"（既有码，不新增码）。
- 位置说明：只做 root.mkdirs + .install.lock（安装锁既有行为）；组件 id 目录 / .tmp-* / .trash-* 均不会创建；
  active/旧版本不动。检查顺序保持：expectedId → expectedVersion → expectedVersionCode → ABI → minAppVersion → preserveNewer。
- 未改降级语义：手动 install 若显式 replace（replaceExisting=true）仍可降级；preserveNewer 仍只由下载路径设置（审计给的最小选项 a）。若要禁降级需 Lead 产品决策，另做。

#### ComponentRegistry.java
- 新增包内 static int hostAppVersionCode(Context host)（行 131-139）：
  getPackageManager().getPackageInfo(getPackageName(), 0).versionCode；任何 Throwable → ComponentLog.w + 返回 0（= 不判；
  与原 ComponentAutoProvisioner 的语义一致，读不到不崩）。
- install(Context host, File zipFile, String expectedId, boolean replaceExisting) 改为构造 InstallRequest 并
  .expectedId(expectedId).replaceExisting(replaceExisting).deviceAbi(deviceAbi()).appVersionCode(hostAppVersionCode(host))（行 146-152）；
  其它参数/行为不变。
- 调用链确认（无需改这两处）：
  - Flutter componentsFileInstall：flutter-ui/lib/components_page.dart:725 → ComponentsBridge.fileInstall →
    ComponentsBridge.java:600 ComponentRegistry.install(activity, zip, expectedId, replace) → 现在带真实宿主 versionCode。
  - MCP file_component_install：AndroidToolkitRuntime.kt:285 ComponentRegistry.install(context, source, id, replaceExisting) → 同上。
  - 其它调用 ComponentInstaller.install 的下载路径（ComponentDownloader.java:718）/ bundled / 离线脚本均不传 appVersionCode（默认 0，行为不变）；
    下载目录选择仍有 ComponentCatalogSources.java:106 的 minAppVersion 过滤。

#### ComponentAutoProvisioner.java
- private static appVersionCode(Context) 现在委托 ComponentRegistry.hostAppVersionCode(host)（行 1083-1086），
  去掉重复读 PMS 的 5 行；同一语义、单一实现。日志 TAG 从 ComponentAutoProvisioner 变成 ComponentRegistry（消息同文）；
  已 grep 测试，无断言依赖该日志 TAG。

#### 新增测试 ComponentInstallerMinAppVersionTest.java（JUnit4，TemporaryFolder；9 条）
- incompatibleMinAppVersionIsRejectedBeforeExtractionOrDirectoryCreation（999999 vs 465 → code/消息含 999999+465；无 ocr 目录；active 为 null）
- equalMinAppVersionIsAccepted（min 465 vs 465 放行）
- hostNewerThanMinAppVersionIsAccepted（5000 > 465 放行）
- zeroMinAppVersionIsAcceptedRegardlessOfHostVersion（min 0 放行）
- omittedHostVersionCodeKeepsLegacyInstallBehavior（默认字段 0；5 参 install 仍装成功）
- explicitZeroHostVersionCodeSkipsTheCheck（显式 0 不判）
- rejectedUpgradeKeepsExistingActiveAndCreatesNoNewDirectory（先装 1.0.5，再拒 9.9.9；active 仍 1.0.5；无 9.9.9、无 tmp/trash）
- rejectedReplacementLeavesTheExistingSameVersionIntact（replaceExisting=true 被拒后文件字节与 ComponentIntegrity 不变）
- existingIdentityChecksStillRunBeforeTheMinAppVersionCheck（expectedVersion/expectedId 错仍先报各自码）
- 测试用合法 OCR zip：schema=1、id=ocr、dex + assets/scripts/index.js + files sha256、native.load=none（同 ComponentDownloadVersionSafetyTest 构造）。

### 1.4 测试命令 + 真实退出码

环境：$env:JAVA_HOME='C:\Program Files\Microsoft\jdk-17.0.19.10-hotspot'；$env:Path="$env:JAVA_HOME\bin;$env:Path"；--offline。

**新测试（绿）**
~~~powershell
.\gradlew.bat :engine:testDebugUnitTest --tests 'com.stardust.autojs.components.ComponentInstallerMinAppVersionTest' --console=plain --offline
~~~
- exit 0；BUILD SUCCESSFUL in 38s；JUnit XML：tests=9 skipped=0 failures=0 errors=0（test-results-components/TEST-...ComponentInstallerMinAppVersionTest.xml）。
- 日志：fix-component-evidence/green-new-test.log。
- 静默窗口结束后再复跑：BUILD SUCCESSFUL in 9s，exit 0（fix-component-evidence/final-new-test.log）。

**组件包回归（含相关既有测试）**
~~~powershell
.\gradlew.bat :engine:testDebugUnitTest --tests 'com.stardust.autojs.components.*' --console=plain --offline
~~~
- exit 0；BUILD SUCCESSFUL in 1m 12s；聚合：classes=15 tests=83 failures=0 errors=0 skipped=1。
- 包含 ComponentCatalogSourcesTest、ComponentDownloadVersionSafetyTest、ComponentMultiSourceDownloadTest、ComponentBundledInstallerTest、
  ComponentDataDirectoryTest、ComponentFileLockLifetimeTest、ComponentMlKitAssetsTest、ComponentNativeLookupTest、ComponentPluginAliasesTest、
  ComponentCatalogUrlResolverTest、FileComponentOcrJsTest、HostNativeLibraryPathTest、ResourceComponentTest、ComponentAutoProvisionerKnownIdsTest（b-fix-ci 修后）。
- skipped=1 是既有的 Linux-only 控制用例 ComponentFileLockLifetimeTest.linuxControlReproducesDuplicateFdCloseDroppingAStillValidLock（Assume os=linux；Windows 上照旧 skip，非本次新增）。
- 日志：fix-component-evidence/green-component-package-2.log；聚合小结 green-component-package-2-summary.txt；15 份 XML 快照已复制 test-results-components/。

**其它**
- git diff --check：exit 0（无空白错误）。
- 未跑：:engine:testDebugUnitTest 全量（983 项）、app 测试、Flutter、构建 APK、真机。

### 1.5 未测 / 风险 / 回退 / 给 Lead 的集成注意

未测 / 风险（按严重度）：
1. **真机 host versionCode 接线未实测**：本机无 Robolectric/无设备；ComponentRegistry.hostAppVersionCode 的 PMS 读取只做了编译 + 代码走查。
   建议按审计真机验证：组件页选 minAppVersion 高于当前宿主 versionCode 的合法 ZIP → 应得 COMPONENT_MIN_APP_VERSION 且旧 active 不变；再装正常 ZIP 确认可装。
   （MCP 同一 registry 入口；真机测一入口即可覆盖两者。）
2. **ComponentsBridge.installHint 没有 COMPONENT_MIN_APP_VERSION 的 case**（该文件不在给我的改动范围，未改）：
   Flutter 会走 default 泛化 hint；但 error 文案本身含 minAppVersion/appVersionCode/升级提示，data.error 会带出完整说明。
   建议 Lead/后续在 ComponentsBridge.installHint 的 switch 增一条，例如：case "COMPONENT_MIN_APP_VERSION": return "宿主版本过低：请升级 App 后重试（旧组件未改动）"。
3. **下载路径未传入 InstallRequest.appVersionCode**：ComponentDownloader.Request 无此字段；下载前由 ComponentCatalogSources.query 按 appVersion 过滤。
   若绕过 query 用任意 Catalog 直接 ComponentDownloader.download(...)，installLocked 仍不会判 minAppVersion（这是改前既有状态，不在 A-03 的“手动 ZIP”范围）。
   若要 defense-in-depth，可后续给 Request 加 appVersionCode 并在 718 行 InstallRequest 链上 .appVersionCode；本轮未做。
4. **手动降级仍允许**：preserveNewer 不接入手动路径。显式 replaceExisting=true 的旧 ZIP 仍可替换 active（审计选项 a）。
   若要禁手动降级需产品决定；本轮仅补 minAppVersion，不改变降级语义（草稿如实说明）。
5. 宿主 versionCode 读不到 → 0 → 不判（按要求与下载路径同语义）。若设备 PMS 查询异常，此 guard 会静默跳过（有 C-COMP:...w 日志）。
6. getPackageManager().getPackageInfo(name, 0).versionCode 在 API 33 已 deprecated（全仓现有 appVersionCode 同法）；按审计不顺手改，只编译 warning。

回退：
- revert 上述 4 个 A-03 文件（ComponentInstaller / ComponentRegistry / ComponentAutoProvisioner / 新测试）即可；无持久化状态/迁移。
- 单独停用：不传 appVersionCode（默认 0）即可恢复旧行为；不要只回滚 Registry 而保留字段校验（会变成无保护调用默认 0，但不会崩）。
- 新旧 API additive：旧源码调用 unchanged；若他分支基于旧类合并，仅 appVersionCode 段落冲突风险。

给 Lead 的集成注意：
- 我的 A-03 改动与 b-fix-ci 在 ComponentAutoProvisionerKnownIdsTest 的改动无关；ComponentAutoProvisioner.java 我只改 appVersionCode 委托。
- 我编辑期间，同工作区曾先后出现 (a) OpenCvYoloDetectorDecodeTest 对 private validateThresholds 的临时编译红、(b) Kotlin compileDebugKotlin 的构建目录并发冲突；等 b-fix-ci 静默窗口后重跑即绿（green-component-package-2.log 是最后一次，1m12s 成功）。如 Lead 末次全量撞到类似冲突，先排队重试。
- 你跑全量 engine 时，我可预期无回归：组件包 83 项全绿；但全量还有其它 agent 的改动，不在我这保证。
- 可用 2 处易漏的接线复核：git grep -n "hostAppVersionCode" 和 git grep -n "appVersionCode" -- .../components/ComponentInstaller.java。
- 未 git add；请把 4 个文件按我列的范围（不要带上别人的）纳入提交。

---

## 2. A-05（可选）· 组件一致性检查可移植

### 2.1 改前红（真实）

- 基线（改前）node tools/tests/check-component-consistency-json.test.mjs → 5 passed, 0 failed，exit 0（原 5 条都过）。
- **新增 4 条测试对 HEAD checker 回放（红）**：本轮是先改脚本后补测试（非严格时序 TDD）；为补红证据，我用 git show HEAD:tools/check-component-consistency.mjs 生成 old-checker.mjs（output/.../old-checker.mjs），
  把新测试文件的 CHECKER 常量指向它（old-checker-red.test.mjs，其余断言不变）后运行：
  → 5 passed, 4 failed，exit 1；4 条新用例全红（旧脚本忽略 --root/--catalog，固定读自己旁边的 .artifacts，报 catalog 缺少）。
  日志：fix-component-evidence/red-3-old-checker-portability.log。
- **无 PowerShell 时旧脚本会崩**：把 HEAD checker 放临时 tools/、Fixture 放合法 components.json + Java 生成的 ocr-9.9.9.zip，$env:PATH='' 运行：
  → exit 1，Error: spawnSync powershell ENOENT（execFileSync('powershell')，readZipComponentJson 栈顶）。
  日志：fix-component-evidence/old-checker-no-powershell.log。
- **新脚本同一夹具、同样 PATH=''**：exit 0，problems=[]（成功纯 Node 读该 zip 并核对）→ 日志 fix-component-evidence/new-checker-no-powershell.log。

### 2.2 改动与关键逻辑

#### tools/check-component-consistency.mjs
- 新参数（顶部 usage + optionValue，缺值 exit 2）：
  - --root <dir>：仓库/夹具根，默认脚本上级仓库；默认 catalog = <root>/.artifacts/updates/components/components.json。
  - --catalog <file>：显式 components.json 路径（resolve 相对 cwd）；COMP_DIR=dirname(catalog)，UPDATES=dirname(COMP_DIR)（toolchains 兄弟目录按此找）。
  - 两者可同用（root 仅用于问题路径的 path.relative 显示）；只 --root 时 layout 是 <root>/.artifacts/updates/components/...。
- 删除 import { execFileSync } from 'node:child_process'；加 import zlib from 'node:zlib'。
- readZipComponentJson 改为纯 Node：
  - readZipEntryBytes(zipPath, 'component.json')：从尾部找 EOCD（0x06054b50，含注释扫描范围）→ 中央目录（0x02014b50）拿 compressedSize/method/name/localOffset →
    local header（0x04034b50）取 nameLen/extraLen → 数据 → method 0 原样 / method 8 zlib.inflateRawSync。
  - 校验：中央目录越界/损坏、local header 损坏、数据越界、解压后大小、加密 flag、uncompressedSize > 4MiB 限（防 zip bomb）；ZIP64（0xffff/0xffffffff）不支持。
  - 读不出/坏 JSON 一律 return null → 上层既有 “zip 里读不到 component.json” 的 problem（旧实现是整脚本抛异常崩掉）。不校验 CRC（治理脚本，zip 完整性由 sha256 条目校验兜底）。
  - 不改 --json 字段/文本输出/退出码/--write-tool-index/device 逻辑。
- 未修改 staging（.artifacts）、未改 components.json；真实仓库运行仍 23 problems/exit 1（与改前一致，不掩盖）。

#### tools/tests/check-component-consistency-json.test.mjs
- run(checker,args,env) 支持 env；新增 envWithoutPowerShell()（删所有 Path/PATH 后设 PATH=''）。
- 新增纯 Node 夹具：crc32、buildZip(entries, deflate)（store 或 deflate，central directory 完整）、writeValidStaging（ocr@9.9.9，catalog=component.json 自洽）、
  makePortableFixture（root/staging/components，无 .artifacts）、makeRootOnlyFixture（root/.artifacts/updates/components）。
- 新增 4 条 check（共 9 条）：
  1. 可移植：干净 root（无 .artifacts）+ --catalog + PATH 无 PowerShell，deflate ZIP 仍 exit 0（rows[0].ok=true, problems=[]）
  2. 可移植：目录与包内 version 不一致时，纯 Node 读 ZIP 仍能点名（problems[0].detail 含 “包内 version=9.9.9”，不是 “读不到”）
  3. 可移植：store(未压缩) ZIP 也能纯 Node 读取并 exit 0
  4. --root 单独使用：读 <root>/.artifacts/updates/components 默认布局，不落回真实仓库
- 原 5 条断言一字未改，仍通过。

### 2.3 测试命令 + 真实退出码

~~~powershell
node tools/tests/check-component-consistency-json.test.mjs
~~~
- 改后：9 passed, 0 failed；EXIT=0（green-consistency-tests.log）。
- 改前：5 passed, 0 failed；EXIT=0。
- 对 HEAD checker 副本的新 4 条回放：5 passed, 4 failed；exit 1（red-3-old-checker-portability.log）。
- node --check tools/check-component-consistency.mjs：exit 0。
- node tools/check-component-consistency.mjs --json：exit 1，problems=23（staging 未恢复；测试内 INFO 当前基线 problems=23 exit=1）；与改前相同。
- git diff --check：exit 0。
- 无 PowerShell 探针：旧 exit 1（ENOENT）/ 新 exit 0 problems=[]（见 §2.1）。

### 2.4 未测 / 风险 / 回退 / 给 Lead 的集成注意

未测 / 风险：
1. **staging 没动**：真实 .artifacts 仍 0 ZIP → 真实仓库 23 problems/exit 1。本项只做“可移植”（--root/--catalog/纯 Node zip）；23→0 要 Lead 恢复 staging 并核 sha（读 origin/component-release + GitHub Releases 资产，不在本轮）。
2. **未改 CI workflow**（b-fix-ci 的 .github/workflows/android.yml 范围，避免冲突）：建议 Lead 在 verify step 的 node 测试列表加
   node tools/tests/check-component-consistency-json.test.mjs（注意该文件是普通 node 脚本不是 node:test 文件，直接 node 调用；不要塞进 node --test 列表）。
   该测试对真实仓库是只读的，并会在 staging 恢复后自然变 0；但它当前含“真实仓库基线 problems 与 text 一致”，staging 恢复后也仍应通过。
3. **ZIP 解析限制**：不支持 ZIP64、加密条目；不校验 CRC；整包 readFileSync 入内存（最大组件 ~78MB，CI 可接受，逐个读后即释放）。store/deflate 都测了；
   Java ZipOutputStream 生成的真实 ocr-9.9.9.zip 也解析通过（new-checker-no-powershell.log）。没有对 GitHub Release 的大 ZIP 实测（本机无 staging）。
4. 坏 zip 从“抛异常崩”变为“该行报 zip 里读不到 component.json”的软失败——更稳但丢失底层原因；排查坏包时可临时 node -e 调内部函数（未导出）。
5. --catalog 指定后，toolchains 从 catalog 的父目录找；--root 仅影响显示用 relative path。若 Lead 的 staging 用其他目录结构，用 --root 即可（默认 .artifacts 布局）。
   另外 “无 tools 清单/无 index 时不报 13 个 tool-manifest” 的既有行为保留（干净夹具不会假报）。

回退：revert tools/check-component-consistency.mjs 与 tools/tests/check-component-consistency-json.test.mjs 两文件即可（纯治理脚本，无运行时影响）。未改 staging；--write-tool-index 未执行。

给 Lead 的集成注意：
- 本项与 b-fix-ci 的 workflow 改动只在 CI 接线处有交接，未改 workflow。
- 若 staging 恢复后跑出 problems 不为 0：先看是不是 tools 清单缺失（13 个必需工具），不要为了变绿改 components.json；--write-tool-index 只在 problems 为空时写。
- --root 语义是“仓库/夹具根”，不是 updates 目录；--catalog 才是 components.json 文件。示例：
  node tools/check-component-consistency.mjs --root D:\arch-audit-clone
  node tools/check-component-consistency.mjs --catalog D:\stage\components.json
- 我未改 docs/README 等（不在范围）；如需把新参数写进指南，请 Lead 处理。

---

## 3. 证据索引（均在 gitignored output/stageb-fixes/fix-component-evidence/）

| 文件 | 内容 |
|---|---|
| baseline-probe-java.log | HEAD 387ad1db 的 minAppVersion=999999 仍 INSTALLED 的原样输出 |
| red-1-compile.log | 新测试先写、未实现的 Gradle 编译红（exit 1） |
| red-2-manual-junit.log | 只加字段未加校验：Tests run 9, Failures 3（exit 1） |
| green-new-test.log / final-new-test.log | 新测试 Gradle 绿（exit 0，9/9；静默窗口后复跑 exit 0） |
| green-component-package-2.log / -summary.txt | 组件包 83 tests / 0 failures / 1 既有 skip（exit 0） |
| test-results-components/*.xml | 最新 15 个组件测试类 JUnit XML 快照 |
| old-checker.mjs / old-checker-red.test.mjs / red-3-old-checker-portability.log | HEAD checker 回放：新 4 条红（5 passed, 4 failed） |
| old-checker-no-powershell.log / new-checker-no-powershell.log | PATH='' 下旧 ENOENT exit 1 / 新 exit 0 |
| green-consistency-tests.log | Node 9 passed、exit 0 |
| probe-baseline-classes/、probe-work/ | 基线 probe 的编译类与成功安装产物（仅 output 内） |

（注：上述日志中 PowerShell 的 Tee-Object 写 UTF-16LE 且中文在部分终端里显示为乱码；英文关键结果与退出码可读。）

## 4. 快速核对清单（给 Lead）

- [x] A-03 改前可复现红（baseline probe INSTALLED；新测试先写编译红 → 只加字段行为红）
- [x] A-03 改后 Gradle 定向绿：ComponentInstallerMinAppVersionTest 9/9；组件包 83 tests / 0 failures / 1 既有 skip
- [x] A-03 Flutter/MCP 两入口经 ComponentRegistry 传真实 host versionCode（读失败 0=不判）
- [x] A-03 appVersionCode 默认 0；旧 5 参调用/下载/bundled 行为不变
- [x] A-05 --root/--catalog + 纯 Node ZIP；无 PowerShell 可跑（旧 ENOENT → 新 exit 0）
- [x] A-05 原 5 测试仍绿；新 4 测试绿 → 9 passed；对 HEAD checker 回放 4 failed 红
- [x] 真实 staging 仍 23 problems exit 1，未掩盖、未改 .artifacts
- [x] git diff --check exit 0；未 git add/commit；未改版本号/CHANGELOG/设备/网络
- [ ] 未做（非本项或需 Lead）：真机 host versionCode 验证、ComponentsBridge.installHint 的 minApp case、CI workflow 加 node 测试、staging 恢复。

**回退一句话**：A-03 revert 4 文件（ComponentInstaller/ComponentRegistry/ComponentAutoProvisioner/新测试）；A-05 revert 2 文件（checker/test）。两者无迁移、无持久化状态。
