# Wave 0 · CI 复活 + 2+2 基线清理 + CI 门禁 + apk-template 锁只读调查（b-fix-ci）

- 日期：2026-12-17　｜　基线：`main` HEAD `387ad1db`（工作树含其他 agent 的并发改动）
- 负责范围：Wave 0 的 (1) `menu_group_test` 期望、(2) 两个过期基线测试、(3) `.github/workflows/android.yml` 门禁、(4) apk-template 锁只读调查。
- 未改：`apk-template.json` 锁、URL、发布件、CI 守卫、版本号、CHANGELOG、`.artifacts`、设备；未 git add/commit/push；未构建 APK、未联网、未连设备。
- 本轮实际改动 4 个文件（全部为测试/CI 期望，无产品行为变更）：
  - `flutter-ui/test/menu_group_test.dart`（+1 行）
  - `apps/app/src/test/java/com/jdkshen/aijspro/build/MethodSignatureCallSiteTest.kt`（按当前契约重写 2 项）
  - `modules/engine/src/test/java/com/stardust/autojs/components/ComponentAutoProvisionerKnownIdsTest.java`（期望列表/计数）
  - `.github/workflows/android.yml`（+2 行：bridge strict、`:engine:testDebugUnitTest`）
- 草稿/日志均在 gitignored `output/stageb-fixes/`：`fix-ci.md`、`fix-ci-logs/`（红绿日志、JUnit XML、临时脚本）。

## 0. 结论速览

| 项 | 改前 | 改后 |
|---|---|---|
| Flutter `menu_group_test.dart` | `+1 -1`，exit 1（第 6 项位置是 `|` 而不是 `网页打包与构建记录`） | `+2` 全过，exit 0 |
| `MethodSignatureCallSiteTest`（app，2 项） | 2 failed（旧契约期望；改前红） | 2/2 全过，exit 0 |
| `ComponentAutoProvisionerKnownIdsTest`（engine，2 项） | 2 failed（expected 5 / 列表缺 2 个 id） | 2/2 全过，exit 0 |
| CI 门禁 | 无 bridge strict、无 engine 测试 | Flutter step 加 `node tools/flutter-bridge-contract.mjs --strict`；Gradle verify 加 `:engine:testDebugUnitTest` |
| apk-template 锁 | 锁 2782…/19,815,698 vs 模板 e9f68…/19,845,719；`--only apk-template` exit 1 | **只读调查**：隔离临时树模拟 1.0.1/VC2 成功（见 §4），仓库未改 |

> 说明：本轮只做了定向测试（不跑 app/engine 全量、不跑 CI、不构建 APK）。CI 真正变绿仍需 Lead 推送后看 Actions。

## 1. 改前红 → 改后绿（真实命令与退出码）

环境：JDK17 `C:\Program Files\Microsoft\jdk-17.0.19.10-hotspot`（`$env:JAVA_HOME` + `$env:Path`）；Flutter pinned `C:\Android\flutter-3.47.7\bin\flutter.bat`；`--offline`。

### 1.1 Flutter `menu_group_test.dart`

```powershell
cd flutter-ui
C:\Android\flutter-3.47.7\bin\flutter.bat test test/menu_group_test.dart --reporter compact
```

- **改前（exit 1）**：`00:04 +1 -1: Some tests failed.`；`Which: at location [5] is '网页打包与构建记录' instead of '|'`（`menu_group_test.dart:80`）。日志：`fix-ci-logs/red-flutter-menu_group_test.txt`。
- 根因：`flutter-ui/lib/browser.dart:1222-1228` 在目录/网页文件菜单里、`项目配置与编译` 之后新增 `网页打包与构建记录`；测试数组 87-103 未同步。产品行为有意新增，改测试不动产品。
- 改动：在期望数组 `'项目配置与编译',` 之后（第 6 项）插 `'网页打包与构建记录',`（`menu_group_test.dart:93`）。
- **改后（exit 0）**：`00:09 +2: All tests passed!`。日志：`fix-ci-logs/green-flutter-menu_group_test.txt`。

### 1.2 app `MethodSignatureCallSiteTest`（2 项）—— 过期契约，不是产品回归

**为什么是测试过期**：
- 现实现 `ApkBuilderPluginHelper.java:251-254` 的签名是无参 `private static String missingTemplateMessage()`，有两个无参调用点（`:98` 的 `throw new IOException(error.getMessage() + "。" + missingTemplateMessage(), error)`、`:119` 的 `nextActions`）。
- 文案当前是：`首次打包请联网重试，或在组件页下载「轻量打包模板」（apk-template）后离线使用。也可手动放置完整模板到 /sdcard/template.apk。`
- `git diff 6afe3ec6 500e999e -- .../ApkBuilderPluginHelper.java` 可见：dev-1806 的按需 `apk-template` 组件链路把旧 `missingTemplateMessage(Context)`（内置模板自检/“不需要安装组件 APK”）**有意**改为无参并以组件页 + 手动路径替代；旧测试自 `6afe3ec6` 起未更新（`git log -- .../MethodSignatureCallSiteTest.kt` 只有 6afe3ec6）。
- 旧断言（`missingTemplateMessage()` 调用必须为 0、必须有 context 调用、定义必须含 `Context`、文案必须含 `不需要`/`最后手段`）与当前实现矛盾；若改回旧签名反而与 dev-1806 的当前实现设计不符。故更新测试为当前真实契约，保留并增强有意义的源码级断言：
  1. 定义必须是无参 `private static String missingTemplateMessage()`；
  2. 无参引用（定义 + 2 调用点）≥3；必须没有 `missingTemplateMessage(` 后跟非 `)` 字符的旧 Context 调用/签名；
  3. 只提取 `missingTemplateMessage()` 方法体，断言含 `apk-template`、`轻量打包模板`、`/sdcard/template.apk`、`联网重试`；
  4. 方法体不含 `必须`/`必需`，也不含 `插件`（不得引导/要求安装插件）。
- **改前红（exit 1）**：`2 tests completed, 2 failed`（`BUILD FAILED in 2m 12s`）——`missingTemplateMessageIsNeverCalledWithoutContext`：`expected:<0> but was:<3>`（旧断言 line 25）；`pluginIsNeverDescribedAsRequiredInTheHelper`：`兜底文案必须说明不需要插件`（旧断言 line 35）。JUnit XML：`fix-ci-logs/red-app-method-signature.xml`。
- **改后绿（exit 0）**：`BUILD SUCCESSFUL in 29s`，`2 tests completed, 0 failed`；JUnit XML：`fix-ci-logs/green-app-method-signature.xml`（tests=2 failures=0 errors=0 skipped=0）。

### 1.3 engine `ComponentAutoProvisionerKnownIdsTest`（2 项）—— 期望漂移，改测试不改实现

**为什么是测试过期**：`ComponentAutoProvisioner.java:607-614` 的 `knownIds` 内建 id 现在是 6 个：`ocr`、`apkbuilder`、`apk-template`、`yolo-sample`、`xiangqi`、`privilege-adb`（609-614 行）；旧测试只列了其中 4 个，且第二项硬编码 `5`。
- 第 1 项：临时根目录再加 `vendor.feature-2_test`、`ThirdParty` → 期望应为 8 条（原 6 条 + 2 新内置 id）。
- 第 2 项：6 个内建 id + `vendor.discovered-in-script` = **7**（隐藏 `.data`/`.future-internal` 仍被过滤，原 `assertEquals(5, ...)` 过期）。按 Lead 指示改为 7，并补 `assertTrue(ids.contains("apk-template"))`、`assertTrue(ids.contains("yolo-sample"))` 让 7 有内容含义。
- **改前红（exit 1）**：`2 tests completed, 2 failed`——`:63 expected:<5> but was:<7>`；`:49 expected:<[ThirdParty, apkbuilder, ocr, privilege-adb, vendor.feature-2_test, xiangqi]> but was:<[ThirdParty, apk-template, apkbuilder, ocr, privilege-adb, vendor.feature-2_test, xiangqi, yolo-sample]>`。JUnit XML：`fix-ci-logs/red-engine-known-ids.xml`。
- **改后绿（exit 0）**：`BUILD SUCCESSFUL in 4s`，`2 tests completed, 0 failed`；JUnit XML：`fix-ci-logs/green-engine-known-ids.xml`（tests=2 failures=0 errors=0 skipped=0）。
- 未改 `ComponentAutoProvisioner.java` 实现（其他 agent 对该文件的并发修改与本项无关、未参与我的编辑）。

### 1.4 其他校验

- `git diff --check -- <我的 4 个文件>`：exit 0（无空白错误）。
- `node tools/flutter-bridge-contract.mjs --strict`：exit 0，末尾 `PASS: 0 gaps`（`native=123 dart=93 toolkits=10 doc=123 缺口=[]`）。
- workflow YAML 用 PyYAML 解析通过：`jobs = verify, release`；`Test and build Miuix compat/lite APKs` 步骤的 run 含 `:engine:testDebugUnitTest`；`Build the pinned Flutter UI and check release tooling` 步骤的 run 含 `node tools/flutter-bridge-contract.mjs --strict`。

## 2. 改动文件 + 关键逻辑

### 2.1 `.github/workflows/android.yml`（+2 行）

在 Flutter 步骤（`Build the pinned Flutter UI and check release tooling`）的 `flutter test` 之后、`node --test ...` 之前加：
```yaml
          node tools/flutter-bridge-contract.mjs --strict
```
在 Gradle verify 步骤（`Test and build Miuix compat/lite APKs`）的 `./gradlew \` 参数列表最前加：
```yaml
            :engine:testDebugUnitTest \
```
- 即 CI 会跑 engine 的 194 个测试类（约 983 项）；`-PflutterPoc=true -PflutterPocAbi=arm64-v8a` 对 engine 任务同样生效（原命令统一携带）。
- 未加 automator/common/xiangqi：未在本轮验证它们的全量测试，不引入新失败；建议 Lead 在 engine 绿后再评估单独 job。
- 未加 `check-template-lock`/模板守卫：当前锁是 stale，加了会让 CI 变红（按要求本轮不加）。见 §4。
- 注意：CI step 6 仍先跑 flutter test 再跑 bridge strict（若 flutter 先红，bridge 不会执行）；顺序不影响功能，若想更早暴露可前移。

### 2.2 `flutter-ui/test/menu_group_test.dart`（+1）
期望数组第 6 项在 `'项目配置与编译'` 后插入 `'网页打包与构建记录'`，对齐 `browser.dart:1222-1228`。其余 15 项断言、滚动/安全区断言未动。

### 2.3 `MethodSignatureCallSiteTest.kt`（重写 2 个测试方法）
- 新方法：`missingTemplateMessageKeepsTheNoArgContractAtEveryCallSite`、`missingTemplateMessageOffersSelfSufficientRecoveryAndNeverRequiresAPlugin`；无 `@Ignore`、无删测试。
- 实现细节：正则 `missingTemplateMessage\s*\(\s*\)` 计无参引用（≥3），`missingTemplateMessage\s*\([^)\s]` 必须为 0（旧 Context 调用/签名）；`Regex("private static String missingTemplateMessage\\(\\)\\s*\\{([\\s\\S]*?)\\n    \\}")` 截方法体断言文案。
- 保留原测试的“改签名必须同步调用点”的源码级钉子思想，但基线更新为当前无参签名。

### 2.4 `ComponentAutoProvisionerKnownIdsTest.java`
- 第 1 项期望列表加 `apk-template`、`yolo-sample` → 8 条（仍先排序再 assert）。
- 第 2 项 `assertEquals(5, ids.size())` → `assertEquals(7, ids.size())`，并新增两条 `assertTrue(ids.contains(...))`。

## 3. 验证命令与退出码（汇总）

| 命令 | 退出码 | 摘要 | 证据 |
|---|---|---|---|
| `flutter test test/menu_group_test.dart --reporter compact`（改前） | 1 | +1 -1，location[5] != '|' | `fix-ci-logs/red-flutter-menu_group_test.txt` |
| 同上（改后） | 0 | +2 All tests passed | `fix-ci-logs/green-flutter-menu_group_test.txt` |
| `:engine:testDebugUnitTest --tests ...ComponentAutoProvisionerKnownIdsTest`（改前） | 1 | 2 tests completed, 2 failed（:49 / :63） | `fix-ci-logs/red-engine-known-ids.txt/.xml` |
| 同上（改后） | 0 | 2/2 通过 | `fix-ci-logs/green-engine-known-ids.txt/.xml` |
| `:app:testMiuixCompatDebugUnitTest --tests ...MethodSignatureCallSiteTest`（改前） | 1 | 2 tests completed, 2 failed | `fix-ci-logs/red-app-method-signature.txt/.xml` |
| 同上（改后） | 0 | 2/2 通过 | `fix-ci-logs/green-app-method-signature.txt/.xml` |
| `git diff --check -- <4 files>` | 0 | 无输出 | — |
| `node tools/flutter-bridge-contract.mjs --strict` | 0 | PASS: 0 gaps | — |
| `python tools/components/build-resource-components.py --out $TEMP/... --only apk-template` | 1 | ValueError: missing or stale pin | `fix-ci-logs/readonly-apk-template-stale-pin.txt` |

> 改前红是怎么拿到的：我的首次 app 定向尝试撞上其他 agent 同时 Gradle 的编译竞态（`:engine:compileDebugJavaWithJavac` 报 `NoSuchFileException ... PikafishNativeBridge.class` 等多条 javac 错误，exit 1），**不计作基线红证据**。之后用脚本在无 Gradle wrapper 活动窗口内**临时把两个测试文件换回 `git show HEAD:<path>` 的原版**跑红并复制 JUnit XML，再换回新测试跑绿（脚本：`fix-ci-logs/run-gradle-red-green.ps1`，`try/finally` 保证还原）。当前文件已是新版本，`git diff` 可核对。

## 4. apk-template 锁漂移（0.4）—— 只读调查，未改仓库

### 4.1 现状（复读）

- 仓库模板 `apps/app/src/main/assets/template.apk`：**19,845,719 B**，SHA-256 **e9f68b276e264363e209b2809697301fe9cbacf9ac669c776be35ae8977be3aa**。
- 锁 `apps/app/src/main/assets/on-demand/apk-template.json`：version **1.0.0** / versionCode **1** / minAppVersion **1768**；`resourceBytes=19815698`、`resourceSha256=2782b4bbafedde51859c3f267f94ff84101afa463e20c605ac97cd978e8e23f2`；归档 `sizeBytes=19319366`、`sha256=a3891a34…`、URL 指向 `apk-template-component-1.0.0.zip`。→ **锁的 resource 指纹仍是旧模板，与当前 template.apk 不一致**。
- 复现（只写系统临时目录）：`python tools/components/build-resource-components.py --out $env:TEMP\aijs-stageb-lockcheck-* --only apk-template` → exit 1，`ValueError: apk-template: missing or stale pin. Prepare a new immutable version using --update-lock.`（日志 `fix-ci-logs/readonly-apk-template-stale-pin.txt`）。注意：该脚本会**先写出** `apk-template-component-1.0.0.zip`（本次 19,348,578 B）**再**抛 stale pin，临时目录产物不可当发布件。
- 影响：`ApkBuilderPluginHelper.selectTemplate` 在无手动模板、无兼容完整 apkbuilder 组件、无宿主缓存时走 `OnDemandAssets.require(apk-template)`；`OnDemandAssets.resolve`（55-67）要求 active 组件 version/versionCode == 锁，且 files 摘要 == 锁 → 会按旧锁下载 1.0.0 旧模板。即 dev-1806 的锁仍指向 12-13 发布的旧模板。

### 4.2 隔离临时树模拟（不改仓库）1.0.1 / VC2

把 `build-resource-components.py`、`template.apk`、`apk-template.json` 按同相对目录拷到 `%TEMP%\aijs-stageb-apk-template-sim`，运行：
```powershell
python <sim>\tools\components\build-resource-components.py --out <sim>\out --only apk-template --update-lock --version 1.0.1 --version-code 2 --min-app-version 1768
```
结果（exit 0）：
- 新归档：`apk-template-component-1.0.1.zip`，**19,348,581 B**，SHA-256 **fde2be2394ec019fa8f8b5c8749b0789527f992d4fcf1e282e719e070a2f43ca**；
- 新锁：version 1.0.1 / versionCode 2 / minAppVersion 1768，`resourceBytes=19845719` / `resourceSha256=e9f68b27…`（=当前 template.apk），`sizeBytes=19348581` / `sha256=fde2be23…`，URL/mirrors 变为 `…/apk-template-component-1.0.1.zip`；
- 再跑一次 `--only apk-template`（不带 `--update-lock`）→ exit 0 且同 size/sha（该输出在相同 Python/zlib 下可复现；发布请以实际产物为准，重建后重新算 lock，不要混用）。
- `node tools/components/verify-component.mjs <sim zip> --id apk-template --version 1.0.1 --selftest` → exit 0，`checks=10 pass=10 warn=0 fail=0`，selftest 15/15（可作发布前校验）。
- 仓库 `apk-template.json` 仍为原 SHA，`git diff` 不含该文件；模拟只在 `%TEMP%`。

### 4.3 建议的精确执行步骤（需维护者授权/发布权限，本轮未执行）

1. **前置**：确认维护者批准发布新组件（GitHub `components` release + `component-release` 分支）；记录当前 `components` release `apk-template-component-1.0.0.zip` 的 digest 与 `components.json`，确认 1.0.0 保留不动。
2. **重建 + 更新锁**（在仓库工作树；此步会改 `apk-template.json`，在发布完成前不要提交/发版）：
   ```powershell
   python tools/components/build-resource-components.py --out .artifacts/resources-20261217 --only apk-template --update-lock --version 1.0.1 --version-code 2 --min-app-version 1768
   ```
   预期即 §4.2 的 zip/lock（若实际 digest 不同，以本次实际输出为准；绝不可把两个不同 zip 用同一版本号发布）。
3. **校验新包**：`node tools/components/verify-component.mjs .artifacts/resources-20261217/apk-template-component-1.0.1.zip --id apk-template --version 1.0.1 --selftest`；并确认 `python ... --out <空临时目录> --only apk-template`（不带 update-lock）exit 0。
4. **增量更新目录（不要整体重发）**：在 `components.json`（`component-release` 分支/发布计划里那份）**按条新增** apk-template 1.0.1 条目（id/name/version/versionCode/minAppVersion=1768/abi/sizeBytes/sha256/notes/url/mirrors 与锁的 row 一致），**保留** 1.0.0 与其它 8 条；不要用 `build-components-manifest.mjs --publish` 整体重扫（历史已证会降级/丢版本）。如 `COMPONENTS.md` 列出组件版本，一并加 1.0.1 说明。
5. **先发附件，后更新目录**：按 `docs/reports/2026-11-17_GitHub组件双源更新与MCP组件管理.md` 的流程建 `publish plan*.json`（新 zip `metadata:false`、`components.json`/`COMPONENTS.md` `metadata:true`），先 `python tools/publish-components-github.py --plan <plan> --report <receipt>` 干跑核本地 size/sha，再 `--publish`；脚本先上传不可变 ZIP、后提交可变清单，并核对 `digestVerified`。**不要**给 ZIP 标 `metadata:true`（会允许覆盖 1.0.0/同版替换）。
6. **更新 `component-release` 分支**：把更新后的 `components.json`（及 `COMPONENTS.md` 等）按 current head 以 `expected_sha` 租约提交（非 force push，不改 `main`）；确认默认 Contents API 能读到 1.0.1 条目且 1.0.0 条目仍在。
7. **核对**：新 release asset 的 GitHub digest == `sha256:fde2be23…`（或实际）；`sha256`/`sizeBytes` 与锁一致；`OnDemandAssets.download` 按锁 version/versionCode/size/sha 能在目录中匹配到 1.0.1。
8. **提交 host 锁 + 守卫**（顺序在后）：提交 `apk-template.json`（1.0.1/VC2）＋新增纯 Node `tools/check-template-lock.mjs`＋CI 步骤；然后才发带新锁的 host 包。**CI 守卫不能在锁更新前单独加**（当前 stale 会红）。
9. **LAN staging**（可选/按发布安排）：`.artifacts/updates/components/components.json` 同步加 1.0.1 条目（gitignored，不进 git），保持 1.0.0。

### 4.4 建议 guard（本轮只给设计，未写文件/未接 CI）

- `tools/check-template-lock.mjs`（纯 Node、无第三方依赖）读 `apps/app/src/main/assets/on-demand/apk-template.json` 与 `apps/app/src/main/assets/template.apk`：
  - 校验 `resourceSha256 === sha256(template.apk)` 且 `resourceBytes === stat.size`；不等则打印两种指纹并 exit 1（若 template.apk 是未 smudge 的 LFS 指针，也会因 hash/size 不匹配而报错）；
  - 校验 `version`/`versionCode` 与 URL 文件名 `apk-template-component-${version}.zip` 一致，可加 `versionCode >= 2`（防回退到 1.0.0）；
  - 可选 `--archive <zip>`：校验 `sizeBytes`/`sha256`；
  - 退出码 0/1；配 `tools/tests/check-template-lock.test.mjs`（good fixture → 0；改 1 字节 → 1；缺文件 → 1；旧锁 2782… → 1）。
- CI：在 `verify` 作业 checkout 之后（或 Flutter step 内）加 `node tools/check-template-lock.mjs`；**必须与锁更新同一个提交**，当前 HEAD 加会立刻红。也可在 `:app:verifySlimPackagingTemplate` 内加同等断言（可选）。

### 4.5 风险 / 未验证

- **权限**：发布需 GitHub 写权限与网络；本轮无网络/无 token，未执行；`publish-components-github.py --publish` 需要 `GITHUB_TOKEN`/`GH_TOKEN` 或 git credential。
- **顺序**：锁一旦合入 host 而 1.0.1 尚未发布/未进默认目录，新 host 的首次打包会下载失败（`OnDemandAssets.require` 按锁 exact match）。必须先组件+目录，再 host。
- **旧 host 兼容**：必须保留 1.0.0 的 ZIP 与目录条目；新 host 的锁严格匹配 1.0.1，旧 host 继续用 1.0.0。不能覆盖 1.0.0 文件（脚本版本号递增保护 + publisher 拒覆盖）。
- **minAppVersion**：按现状沿用 1768；没有验证 1.0.1 模板是否要求更高 host。若模板依赖新的 host libs/excluded 清单，需要提升 minAppVersion（本项未验）。
- **内容差异未验**：本轮未下载 1.0.0 ZIP 对比 12-13→12-16 模板差异，未真机验证 1.0.1 打包/安装/启动；需发布前用 `verify-component --selftest` + 真机空缓存走打包验收（三引擎）。
- **确定性**：同机两次构建 sha 相同；不同 Python/zlib 版本可能不同 → 以 `--update-lock` 同一轮的 zip 为准，若重建须重算锁，不要拿旧锁配新包。
- **`--only apk-template` 无 --update-lock 也会写 1.0.0 zip 再报错**（见 4.1）；别把临时目录里的 1.0.0 包当发布件。
- 未改 `.artifacts` / LAN staging / release；未改 `docs/guides/瘦身打包模板生成.md`（其示例 min-app-version 写 1769，实际锁/建议用 1768；可顺手在后续文档项修正）。

## 5. 未测 / 风险 / 回退 / 给 Lead 的集成注意

### 未测
- 未跑 app/engine 全量（只定向 2+2）；未跑 `:app:testMiuixLiteDebugUnitTest`、lint、assemble、CI、APK、真机。
- 未在干净 clone 跑；本机工作树有其他 agent 的并发修改（`flutter-ui/lib/task_page.dart`、`modules/engine/...` 等）在我跑 Gradle 时存在；我的改前红/改后绿均在同一工作树/同一 Gradle 状态下取得（改前仅临时换我的两个测试文件），但**全量结论请 Lead 以集成后干净状态为准**。
- 并发期间首次 app 定向遇 Gradle 编译竞态（见 §3 表下说明），已等安静窗口重跑；日志 `fix-ci-logs/red-app-method-signature.txt` 已由真实红覆盖（旧竞态日志被覆盖；不引为证据）。
- 未改 `:app` 的其它基线；未验证 engine 全量在 CI 的 Ubuntu/JDK17 环境是否还有环境依赖（例如静态 native 挂载）；本轮只证明定向类通过。

### 风险
- CI 增加 `:engine:testDebugUnitTest` 会显著增加 verify 时间（194 类）；若首个 CI 在某个 engine 类暴露与本轮无关的环境失败，请先看日志定位，不要直接移除该任务。
- 并发改动中 `docs/guides/Flutter本地桥API.md` 正被其他 agent 修改；`--strict` 当前在含该修改的工作树 exit 0。若该修改未集成/回滚，集成后需重跑 `--strict`。
- bridge strict 只校验名字级（阶段 A 已记），本轮仅把它接进 CI，不扩大语义。
- 回退：4 个文件各自独立，可 `git revert`/还原单文件；无产品运行时改动。CI 两个新增行可单独回退（先回退 engine 任务，再回退 bridge）。

### 给 Lead 的集成注意
- 只动 4 个文件（见开头）；未新增 tracked 文件（草稿/日志在 gitignored `output/stageb-fixes/`）。请勿把其他 agent 的并发改动混入我的提交。
- 建议提交拆分（或合一条）：`test: align menu_group/knownIds/signature baselines` + `ci: add bridge strict and engine unit tests`。提交说明写明：MethodSignatureCallSiteTest 是 500e999e 有意改回无参后的过期契约，KnownIds 是 6 内建 id 的期望漂移。
- 请 Lead 先跑全量 `:app:testMiuixCompatDebugUnitTest` / `:app:testMiuixLiteDebugUnitTest` / `:engine:testDebugUnitTest`，再 push；CI 确认 step 6 过 Flutter 后，step 8 会先跑 engine 测试。
- 0.4 未动锁/URL/CI 守卫；若 Lead 决定继续 0.4，请按 §4.3 顺序：先发布 1.0.1 ZIP 到 components release 并更新 `component-release` 的 `components.json`（保留 1.0.0），再提锁 + guard + CI 同一提交。
- 相关日志：`output/stageb-fixes/fix-ci-logs/`（red/green txt + XML；`run-gradle-red-green.ps1`；`readonly-apk-template-stale-pin.txt`）。
