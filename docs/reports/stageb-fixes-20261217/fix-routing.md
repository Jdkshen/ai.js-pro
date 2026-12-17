# 阶段 B 修复草稿 · b-fix-routing（P0-01 残项：G2 / G1+G4 / G5 / G6）

- 基线：`main` @ `387ad1db`（开工时本文件范围的源/测试干净；工作区其它改动来自并行的其他 agent）
- 日期：2026-12-17 ｜ 执行人：b-fix-routing（subagent）｜ 范围：P0-01 G2 → G1+G4 → G5 → G6（未做 G3 意图/定时大改，未做 G7/G8/G9）
- 状态：**四项均已最小实现并留有基线与改后对照**；未 `git add` / `commit` / `checkout` / `reset` / `push`；未构建 APK；未连 adb / MCP / LAN / 网络；未改版本号 / CHANGELOG / `.artifacts`。
- 证据目录：`output/stageb-fixes/fix-routing-logs/`（baseline/fixed probe、T04 harness、Gradle/Flutter 绿日志与 XML、inrt 编译日志、probe/harness 源码）
- 环境：JDK17 `C:\Program Files\Microsoft\jdk-17.0.19.10-hotspot`；Flutter `C:\Android\flutter-3.47.7\bin\flutter.bat`

---

## 0. 结果一览

| 项 | 改前（基线 387ad1db） | 改后 | 验证 |
|---|---|---|---|
| G2 :script 启动前失败可见 | 102 ERROR 只 `Log.w`；`onError` void，任务移除即消失 | 未 STARTED 且非 stopping 的任务 → `showToast("脚本启动失败：" + message)`；已 STARTED 不重复弹 | 基线 probe `surfaced=false startupToast=false` → `true/true`；`ScriptHostFailureSurfaceTest` 4/4 |
| G1 直跑嵌套入口 | `src/main.js` → preferred=null（Rhino），projectMode=false（不进 :native） | `findProjectRoot` 按 resolve canonical 匹配 → preferred=rhino，projectMode=true，workDir=项目根 | 基线 probe `null/ABSENT` → `rhino/findProjectRoot=<root>`；`PocProjectEntryTest` 12/12 |
| G4 入口 key 规范化 | `./src/main.js`：runProject=quickjs，preflight=rhino | `normalizeEntryKey` 后两边都 = rhino；ApkBuilder / AssetsProjectLauncher 用同一个 key | 基线 probe `quickjs vs rhino` → `rhino vs rhino`；`ProjectEngineMetadataTest.dotSlash…` 8/8 |
| G5 Dart 严格映射 | `mystery.engine`、`AutoFileSource.Engine` → Rhino | 精确 canonical/别名表，未知 → 待确认；Java `engineLabel` 同规则 | flutter test 改前 `+0 -1` → 改后 `+2` exit 0 |
| G6 :native 绑定失败不返假 token | bindService=false 仍返回 `native:1`（TASKS 已清空） | `run` 抛 `IOException("隔离脚本进程不可用（…）")`，TASKS/PENDING 无残留 | 基线 probe `token=native:1 thrown=none` → `token=null thrown=IOException…`；`PocNativeDispatchFailureTest` 4/4；T04 harness 67/67 |

真实测试汇总：Gradle 定向 5 个测试类 **36 tests / 0 failures / 0 errors**（exit 0）；Flutter `task_page_engine_test` **2 passed**（exit 0）；T04 harness **67 pass / 0 fail**（exit 0）；`git diff --check` exit 0；`:inrt:compileDebugKotlin` BUILD SUCCESSFUL（exit 0）。

> 红测口径（如实）：G5 是改前直接 `flutter test` 真红。G2/G1/G4/G6 的新测试先于实现写好，但第一次 Gradle 红跑撞上其他 agent 的并发 Gradle 编译污染（:engine 100 errors；:app 找不到 BuildConfig），没有拿到可信的断言红；改前红用 **fake-android 基线 probe**（从 `git show HEAD:` 编译 HEAD 的 4 个真实类）给出，见 §1–§4 与 `probe-baseline.log`。随后 Lead 协调静默窗口后，同一组 JUnit 跑绿（§5）。

---

## 1. G2 · :script 预启动失败只有 logcat → 用户可见错误

### 改前证据 / 根因

- `PocScriptHost.onError`（旧 :541-562）对 102 ERROR 只 `Log.w("脚本进程任务失败：" + message)`；任务在错误前已经从 TASKS remove。未知 engine（`project.json engine=v8`）在 `ScriptHostService.prepareRun` 的 `applyPreferredEngine` 抛 `IllegalArgumentException: Unsupported JavaScript engine: v8` → 102 ERROR，此时引擎还没创建，**引擎侧的错误 Toast 根本不存在**；:native 同场景有 `showToast("脚本运行失败：" + message)`。staging 失败同走该静默通道。
- 改前 probe（HEAD 类 + fake runtime，`probe-baseline.log`）：

```text
G2-PRESTART surfaced=false startupToast=false tasks=0
G2-STARTED-RUNTIME surfaced=false startupToast=false
G2-UNKNOWN-TOKEN toasts=0
```

### 改动（`scriptproc/PocScriptHost.java`）

- `Task` 新增 `boolean started`（:202）；`onStarted` 命中存活任务后 `task.started = true`（:521，stopping 不回退的既有语义不变）。
- `onError` 改返回 `boolean`（private，仅 REPLY_HANDLER 调用）：在 LOCK 内 `TASKS.remove(token)` 得到 task → `startupFailure = shouldSurfaceStartupError(true, task.started, "stopping".equals(task.state))`（:561）。
- 新增 `static boolean shouldSurfaceStartupError(boolean tracked, boolean started, boolean stopping)`（:590）：`tracked && !started && !stopping`。
- 非 STOP_MESSAGE 的 102：`Log.w` 照旧；`startupFailure` 时 `showToast("脚本启动失败：" + message)`（:579）。未知 token（remove 返回 null）→ false 不弹；STOP_MESSAGE → false；actor（RemoteScriptExecution）路径保持原样提前 return false；已 STARTED 的运行期错误 → false，不再重复弹（引擎侧已有 Toast）。
- 没有动 `ScriptHostService` / `NativeScriptService`。

### 改后绿

```text
G2-PRESTART surfaced=true startupToast=true tasks=0
G2-STARTED-RUNTIME surfaced=false startupToast=false
G2-UNKNOWN-TOKEN toasts=0
```

- 新 JUnit `ScriptHostFailureSurfaceTest`（4 项，全绿）：未 STARTED 的 unknown-engine ERROR 返回 surfaced=true 并移除任务；STARTED 后 runtime ERROR 不双报且 `started` 置位；未知 token / stopping / STOP_MESSAGE 静默；helper 真值表。
- 离线 fake-runtime probe 同时验证了 Toast 文案 `脚本启动失败：Unsupported JavaScript engine: v8`（`StagebProbe.java`）。

---

## 2. G1+G4 · 直跑嵌套入口 + 入口 key 规范化

### 改前证据 / 根因

- G1：`PocRuntime.runScript` 的 `isProjectEntry` 只认「文件名 main.js + 同目录 project.json」→ 直跑 `src/main.js` 时 `projectEntry=false`、preferred=null、projectMode=false（既丢项目引擎也不做 native 检测）；根目录残留的无关 main.js 又会被误判为入口。
- G4：`runProject` 用原始 `main` 字符串（`./src/main.js`）查 scripts，而 `PocPackaging.projectEngine` 用 canonical 相对路径（`src/main.js`）查 → 预判与实跑分裂；ApkBuilder / AssetsProjectLauncher 也拿原始 main 当 key。
- 改前 probe（`probe-baseline.log`）：

```text
G1-NESTED preferredEngineForScript=null findProjectRoot=ABSENT
G4-DOTSLASH runProjectKey=quickjs preflight=rhino entryKey=ABSENT
```

### 改动

- `modules/engine/.../ProjectConfig.java`：新增公开纯 helper `normalizeEntryKey(String)`（:735）：trim、反斜杠→`/`、去前导 `./`/重复斜杠/`.` 段、词法折叠 `..`；**不碰文件系统**，`dist/main.node.js` 配置 key 保持原样。ApkBuilder 与 AssetsProjectLauncher 都调它（两者不能 import flutterpoc 的 PocPackaging）。
- `PocProjectEntry.java`：
  - `resolve` 查找前先 `ProjectConfig.normalizeEntryKey(main)`（:20）——`./main.js`、`src\main.js` 在 Android/Linux 也能找到真实文件。
  - 新增 `findProjectRoot(File)`（:54）：从文件父目录向上找 `project.json`，解析后与 `resolve(dir,cfg)` 的 canonical 结果比较，相等才返回该根；坏/缺失配置被吞掉继续向上，从不抛异常；松散兄弟脚本（含根目录残留 main.js）不匹配。
- `PocPackaging.java`：新增 `configuredMain` + `entryKey(File root, String configuredMain)`（canonical root → 相对路径，`./main.js`→`main.js`，dev fallback 仍返 `dist/main.node.js`）；`preferredEngine(config, relativeEntry)` 先 `normalizeEntryKey`；`preferredEngineForScript` 改用 `findProjectRoot` + 配置 main 的 normalized key；`projectEngine` 用 `entryKey` 取文件与 key，root 先 canonical。
- `PocRuntime.java`：`runScript` 用 `PocProjectEntry.findProjectRoot(file)` → `projectEntry`；workDir = 项目根，preferred = `PocPackaging.preferredEngineForScript(file)`，`runFile(..., projectEntry, preferred)`（native 检测恢复）。删除了旧的按文件名 `isProjectEntry`。`runProject` 改 `PocPackaging.entryKey(project, configuredMain)` 再查 preferred（`./main.js`、反斜杠、`src/../src` 同 key）。
- `apps/app/.../ApkBuilder.java:2058`：`mMainScriptFile = ProjectConfig.normalizeEntryKey(json.optString("main", "main.js"))`（随后 `json.put("main", mMainScriptFile)` 写回规范 main；`getEngine(mMainScriptFile)` 与此一致）。
- `apps/inrt/.../AssetsProjectLauncher.kt`：新增 `mMainScriptKey`（:62）；`getEngine` / `getScriptConfig` 用 `mMainScriptKey`（:179/:182）。

### 改后绿

```text
G1-NESTED preferredEngineForScript=rhino findProjectRoot=<canonical project root>
G4-DOTSLASH runProjectKey=rhino preflight=rhino entryKey=main.js
```

- 新增/改测试（`ProjectEngineMetadataTest` → 8/8；`PocProjectEntryTest` → 12/12）：
  - `PocProjectEntryTest.nestedDirectEntryUsesProjectEngine`：project main=`src/main.js` + engine=quickjs + scripts[src/main.js]=rhino → `findProjectRoot(src/main.js)==root`、preferred=rhino；`src/loose.js`、根残留 `main.js` 都返回 null；无 scripts 覆盖时 nested → quickjs。
  - `PocProjectEntryTest.findProjectRootRejectsMalformedAndMissingDeclaredEntries`：坏 project.json → null；非声明根 main.js → null。
  - `ProjectEngineMetadataTest.dotSlashMainSelectsTheSameEngineEverywhere`：main=`./main.js` + scripts[main.js]=rhino + engine=quickjs → `entryKey`/`preferredEngine(cfg,"./main.js")`/`preferredEngine(dir,…)`/`projectEngine`/`preferredEngineForScript`/`ProjectConfig.getEngine(entryKey)` 全 = rhino；反斜杠 `src\main.js` 同理；普通 main 不变。
  - `developmentNodeEntryStillUsesTheConfiguredMainEngineKey` 追加：`entryKey(dir,"dist/main.node.js")=="dist/main.node.js"`；写 project.json 后 `preferredEngineForScript(resolved)=="rhino"`（仍按配置 main 的 key）。

### 需要 Lead 确认的行为边界

- `findProjectRoot` 用的是 `PocProjectEntry.resolve`（含 Node dev fallback）：**直跑** `main.node.js`（配置 main=`dist/main.node.js`、有 build hook + package.json）现在也算项目入口，会套用配置 main key 的 preferred（旧为 null → 后缀 Node24）。既有 fallback 测试仍通过（我们只是追加断言）。若 Lead 认为直跑 dev fallback 不应算项目入口，把 `findProjectRoot` 的匹配改成「严格 config.main canonical 相等（不走 resolve fallback）」即可，nested 修复不受影响。
- 新增 `ProjectConfig.normalizeEntryKey` 是 engine 模块的公开静态 API（无新文件、无新模块）；`ProjectEngineMetadataTest` 覆盖了它的语义。

---

## 3. G5 · task_page 引擎严格映射（并同步 Java engineLabel）

### 改前红（真实 flutter test）

命令（`flutter-ui` 目录）：`C:\Android\flutter-3.47.7\bin\flutter.bat test test/task_page_engine_test.dart --reporter compact`

```text
00:07 +0 -1: runtime receipt engine names map to task badges [E]
  Expected: 待确认
    Actual: Rhino
  test\task_page_engine_test.dart 33:5
FLUTTER_EXIT=1
```

- 旧 `task_page.dart:11-22`：`contains(quickjs/node/rhino) || endsWith(".engine")` 启发式 → `mystery.engine`、`AutoFileSource.Engine` 被标 Rhino。

### 改动

- `flutter-ui/lib/task_page.dart`：`rawEngine` 先 `trim().toLowerCase()`，再精确 switch：
  - QuickJS：`quickjs`、`com.stardust.autojs.script.javascriptsource.engine.quickjs`、`com.stardust.autojs.script.javascriptsource.quickjs`（后者是旧测试里已在用的历史写法，保留兼容）
  - Node：`node` / `nodejs` / `node24`、`…engine.node24`、`…javascriptsource.node24`
  - Rhino：`rhino`、`…javascriptsource.engine`
  - 其余（含 `mystery.engine`、`com.stardust.autojs.script.AutoFileSource.Engine`、`vendor.node.engine`）→ `待确认`。
- `PocScriptHost.engineLabel`（:1020）同步收紧为同一张表（canonical 常量精确比较 + 已知别名/历史全名 switch）；`vendor.node.engine`、`quickjs-notes`、`AutoFileSource.Engine` → `""`。`TaskEngineReceiptTest` 加负例与别名断言。
- 说明：既有 `flutter-ui/test/task_page_engine_test.dart` 的 `…JavaScriptSource.Node24`/`.QuickJS`（少了 `.Engine`）不是 Java 常量真值，但旧测试要求它们工作；本轮把它们当历史别名保留在表里，避免破坏既有断言。

### 改后绿

```text
00:02 +1: runtime receipt engine names map to task badges
00:02 +2: All tests passed!
FLUTTER_EXIT=0
```

---

## 4. G6 · :native 绑定失败仍返回成功 token

### 改前证据 / 根因

- `PocNativeRunner.run`（旧 :187-217）：`TASKS.put` → `dispatch`（void）→ 无条件 `return TOKEN_PREFIX + token`。`ensureConnected` 在 `bindService=false` 时清 TASKS/PENDING、Toast「隔离脚本进程不可用」后 return；run 仍返 `native:1`。对比 `PocScriptHost.run` 会移除任务并抛 `IOException`。
- 改前 probe（`probe-baseline.log`）：

```text
G6-BIND-FALSE token=native:1 thrown=none tasks=0
```

### 改动（`nativeproc/PocNativeRunner.java`）

- `ensureConnected()` → `boolean`（:648）：appContext==null → false；service/binding/bound → true；bindService=false 时照旧 `TASKS.clear(); PENDING.clear(); binding=false; connection=null` + Toast，然后 **return false**；成功 → `scheduleConnectTimeout(conn); return true`。
- `dispatch(Message)` → `boolean`（:825）：target!=null → send + true；否则 `return !needConnect || ensureConnected()`（与原排队/懒连接分支等价）。
- `run(...)` → `throws IOException`（:179/:190）：先加 `appContext == null` 提前失败守卫（:200，避免分配 token / 走到 Message.obtain 才崩）；`dispatch(message)` 返回 false → `LOCK` 内 `TASKS.remove(token)`、`PENDING.remove(message)` → `throw new IOException("隔离脚本进程不可用（NativeScriptService 未注册或不允许绑定）")`。成功路径返回 `native:N` 不变；`scriptFile==null` 仍返回 null。
- **T04 未动**：attempt 世代、8s 连接超时、onRemoteLost、1.5s 空闲释放、stop-while-binding 等逻辑一字未改（`PocNativeRunner::ensureConnected` 方法引用可兼容 boolean 返回值，Gradle 编译通过）。

### 改后绿

```text
G6-BIND-FALSE token=null thrown=IOException:隔离脚本进程不可用（NativeScriptService 未注册或不允许绑定） tasks=0
```

- 新 JUnit `PocNativeDispatchFailureTest`（4 项）：`ensureConnected()` 无 Context 返回 false；`dispatch(null)` 返回 false；`run(null,…)` 抛 IOException 且 TASKS/runningTasks/PENDING 空；null script 仍返回 null（JUnit 的 android stub 无法 bindService/obtain Message，appContext-null 分支可测）。
- **离线 fake-runtime T04 回归**：把 `build/t04-harness/Harness.java` 复制到 `build/stageb-routing-harness/`，适配当前 FW-02 的 `onStarted` 签名（3/4 参）并把 bind=false 的 native 预期改为 IOException。结果 `RESULT pass=67 fail=0`，exit 0（原 65 断言 + 2 条 G6 新断言；日志 `t04-regression.log`、源码 `Harness.java`）。
- 同一 harness 下 baseline probe 证实旧行为 token=native:1（`probe-baseline.log`）。

### 未改变 / 风险

- 8s 连接超时仍属异步：`run` 已返回 token 之后超时才清 TASKS + Toast（与 :script 现有行为一致）；本轮没有也无法在同步返回点上消除它。
- `ensureConnected` 里原有的 Toast「隔离脚本进程不可用」保留；现在 run 还会抛 IOException 由桥/Flutter 显示错误，可能「Toast + 错误提示」两条。要严格单条可删这行 Toast，但会改变既有行为，未擅自动。
- `PocNativeRunner.run` 新抛受检 IOException：全仓唯一调用点是 `PocRuntime.runFile`（已 `throws IOException`），Gradle 编译已验证；T04 harness/其他调用需 catch。

---

## 5. 测试命令与真实退出码

### 5.1 Gradle 定向（改后绿）

```powershell
$env:JAVA_HOME='C:\Program Files\Microsoft\jdk-17.0.19.10-hotspot'
.\gradlew.bat :app:testMiuixCompatDebugUnitTest --tests "com.jdkshen.aijspro.flutterpoc.ScriptHostFailureSurfaceTest" --tests "com.jdkshen.aijspro.flutterpoc.PocNativeDispatchFailureTest" --tests "com.jdkshen.aijspro.flutterpoc.ProjectEngineMetadataTest" --tests "com.jdkshen.aijspro.flutterpoc.PocProjectEntryTest" --tests "com.jdkshen.aijspro.flutterpoc.TaskEngineReceiptTest" -PflutterPoc=true -PflutterPocAbi=arm64-v8a --console=plain --offline
# BUILD SUCCESSFUL in 6s  →  GRADLE_EXIT=0
# PocNativeDispatchFailureTest tests=4 failures=0 errors=0 skipped=0
# PocProjectEntryTest            tests=12 failures=0 errors=0 skipped=0
# ProjectEngineMetadataTest      tests=8 failures=0 errors=0 skipped=0
# ScriptHostFailureSurfaceTest   tests=4 failures=0 errors=0 skipped=0
# TaskEngineReceiptTest          tests=8 failures=0 errors=0 skipped=0
# 合计 36 tests / 0 failures / 0 errors；日志 output/stageb-fixes/fix-routing-logs/gradle-targeted-green.txt + TEST-*.xml
```

过程如实记录：
- 第一次 Gradle 尝试（仅 G2 测试）：`:engine:compileDebugJavaWithJavac FAILED`（100 errors，缺 ActivityInfoProvider/ExecutionConfig 等）——并发 Gradle 污染；`:engine:compileDebugJavaWithJavac` 单独重跑 exit 0。
- 第二次：`:app:compileMiuixCompatDebugJavaWithJavac FAILED`（找不到 BuildConfig / Kotlin classes）——也是并发污染；等 Lead 的静默窗口后恢复。
- 实现后第一次完整跑：36 tests / **2 failed** —— 都是我的新测试 fixture 没把 project.json 写到磁盘（`preferredEngineForScript` 找不到配置 → null），补写 `project.json` 后绿；非产品缺陷。
- 期间另一次 Flutter 绿跑和 Gradle 绿跑结果曾被其他 agent 的 test-results 覆盖（已重跑并立即复制 XML 到证据目录）。

### 5.2 Flutter `task_page_engine_test`

```text
cd flutter-ui
C:\Android\flutter-3.47.7\bin\flutter.bat test test/task_page_engine_test.dart --reporter compact
# 改前 +0 -1（Expected 待确认 / Actual Rhino, :33:5）→ FLUTTER_EXIT=1
# 改后 +2 All tests passed! → FLUTTER_EXIT=0（日志 flutter-task-page-engine-green.txt）
```

### 5.3 inrt Kotlin 编译（验证 AssetsProjectLauncher.kt 改动能编译）

```text
.\gradlew.bat :inrt:compileDebugKotlin --console=plain --offline
# BUILD SUCCESSFUL in 10s → INRT_COMPILE_EXIT=0；仅既有 deprecation/type warnings（未改那些行）
```

### 5.4 基线 vs 改后 probe（fake android runtime）

```text
# 基线：java -cp "build/stageb-routing-harness;build/stageb-routing-harness/baseline-classes;<deps>" StagebProbe baseline
G2-PRESTART surfaced=false startupToast=false tasks=0
G2-STARTED-RUNTIME surfaced=false startupToast=false
G2-UNKNOWN-TOKEN toasts=0
G6-BIND-FALSE token=native:1 thrown=none tasks=0
G1-NESTED preferredEngineForScript=null findProjectRoot=ABSENT
G4-DOTSLASH runProjectKey=quickjs preflight=rhino entryKey=ABSENT
BASELINE_PROBE_EXIT=0
# 改后（同 probe 跑当前 app classes）: FIXED_PROBE_EXIT=0，输出见 §1–§4 的「改后绿」。
```

### 5.5 其他

- `git diff --check` → exit 0（无 whitespace 错误）。
- T04 harness：`java … Harness` → `RESULT pass=67 fail=0`，exit 0。

---

## 6. 未测 / 风险 / 回退

### 未测（本轮没有设备/未构建）

- 真机：v8（未知 engine）项目点运行是否看到「脚本启动失败：…」Toast；已 STARTED 运行期错误是否仍只有一条引擎 Toast。
- 真机：main=`src/main.js` 的 quickjs 项目直接运行是否 QuickJS、带 .so 时是否进 :native（`projectMode`+workDir）；直接跑根残留 main.js 是否不再套项目配置。
- 真机：:native 服务不可绑定时 run 桥 error 文案（本轮只离线 fake-runtime）。
- 未跑全量 Gradle/Flutter 测试（只指定向）；未构建 APK；未跑 `:inrt` 单测（仅有共享 helper 单测 + Kotlin 编译 + 静态核对）。
- `AssetsProjectLauncher` 无专属单测：改用共享 `ProjectConfig.normalizeEntryKey`（`ProjectEngineMetadataTest` 覆盖），并已通过 `:inrt:compileDebugKotlin`；实际启动路径未真机验证。
- 未跑 `:engine` 单测（未改既有语义，只加纯静态方法 `normalizeEntryKey`，已有 flutterpocTest 覆盖）。

### 风险 / 注意

- G1 向上查找：如果文件恰被某个祖先 project.json 的 main 声明（canonical 相等），会认那个根——这是「向上找」的预期；实际误判概率极低。坏 JSON 不会打断直跑（fallback 脚本规则）。
- G1 dev fallback 语义变化（见 §2 边界）：直跑 `main.node.js` 现在也套用项目 preferred（按配置 main key）。如不接受可单独收窄。
- `findProjectRoot` 用 `java.nio.file.Files.readAllBytes`（Android API 26+；flutterpoc 为 miuix 26+）；配置文件 >2MB 不读。
- G4：`ApkBuilder` 现在会把规范化的 main 写回 `json.put("main", …)`（只影响 `./main.js` 这类非规范写法，输出变为 `main.js`）；`projectEngine` 用 canonical root 与 `entryKey` 后，对 `dist/main.node.js`（build 前不存在）仍返回 ""（与旧行为一致）。
- G5 Java `engineLabel` 收紧：以前 `contains` 能命中的任意含 node/rhino/quickjs 的串现在 → `""`（未知→待确认）；`Node24`、`nodejs`、`quickjs`、历史全名仍通过（`TaskEngineReceiptTest` 8/8）。Dart 与 Java 两处别名表需同步维护。
- G2：`onError` 私有签名由 void 改 boolean（仅 REPLY_HANDLER 调用，返回值决定是否补 Toast）；`shouldSurfaceStartupError` 包可见、测试走反射。`appContext == null` 时 `showToast` 只写日志（正常 run 已 attach，不会碰到）。
- G6：见 §4 的「未改变 / 风险」（8s 超时仍异步；native 原 Toast 保留可能与桥错误双提示）。
- `build/stageb-routing-harness/`（含 baseline-src、baseline-classes、fakeclasses、Harness/StagebProbe）都是 gitignored 临时证据，不要提交；`output/stageb-fixes/` 同理。

### 回退

- 本轮没有 commit。按项回退（建议 Lead 分 4 个 commit 收）：
  - **G2**：`PocScriptHost.java` 的 Task.started / onStarted 置位 / onError boolean+Toast / shouldSurfaceStartupError + `ScriptHostFailureSurfaceTest.java`；可独立 revert。
  - **G1+G4**：`ProjectConfig.java` + `PocProjectEntry.java` + `PocPackaging.java` + `PocRuntime.java` + `ApkBuilder.java` + `AssetsProjectLauncher.kt` + `ProjectEngineMetadataTest` / `PocProjectEntryTest` 的新断言。
  - **G5**：`flutter-ui/lib/task_page.dart` + `flutter-ui/test/task_page_engine_test.dart` + `PocScriptHost.engineLabel` + `TaskEngineReceiptTest` 新增段。
  - **G6**：`PocNativeRunner.java` + `PocNativeDispatchFailureTest.java`。
- 混在 `PocScriptHost.java` 里的 G2 与 G5（engineLabel）改动相邻但互不依赖，按行可拆。

---

## 7. 给 Lead 的集成注意（文件清单）

生产改动（9 个文件，含新 helper）：
- `apps/app/src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/PocRuntime.java`（+17/-26）
- `apps/app/src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/PocPackaging.java`（+47/-12）
- `apps/app/src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/PocProjectEntry.java`（+41/-1）
- `apps/app/src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/scriptproc/PocScriptHost.java`（+56/-10）
- `apps/app/src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/nativeproc/PocNativeRunner.java`（+41/-12）
- `modules/engine/src/main/java/com/stardust/autojs/project/ProjectConfig.java`（+33）
- `apps/app/src/main/java/com/jdkshen/aijspro/autojs/build/ApkBuilder.java`（+3/-1）
- `apps/inrt/src/main/java/com/jdkshen/aijspro/inrt/launch/AssetsProjectLauncher.kt`（+4/-2）
- `flutter-ui/lib/task_page.dart`（+19/-10）

测试改动（6 个文件；2 个是 **untracked 新文件**，需 Lead `git add`）：
- `apps/app/src/flutterpocTest/java/com/jdkshen/aijspro/flutterpoc/ScriptHostFailureSurfaceTest.java`（新，4 项）
- `apps/app/src/flutterpocTest/java/com/jdkshen/aijspro/flutterpoc/PocNativeDispatchFailureTest.java`（新，4 项）
- `apps/app/src/flutterpocTest/java/com/jdkshen/aijspro/flutterpoc/ProjectEngineMetadataTest.java`（+48）
- `apps/app/src/flutterpocTest/java/com/jdkshen/aijspro/flutterpoc/PocProjectEntryTest.java`（+50）
- `apps/app/src/flutterpocTest/java/com/jdkshen/aijspro/flutterpoc/TaskEngineReceiptTest.java`（+8）
- `flutter-ui/test/task_page_engine_test.dart`（+14）

其它：
- 草稿：`output/stageb-fixes/fix-routing.md`；证据：`output/stageb-fixes/fix-routing-logs/`；临时 harness：`build/stageb-routing-harness/`（gitignored，勿提交）；临时 javac 检查 `build/stageb-routing-javac*`。
- 工作区同时有 `b-fix-ci` / `b-fix-yolo` / `b-fix-component` / `b-fix-mcp` 的改动（`.github/workflows/android.yml`、`McpHttpServer.kt`、engine 组件/YOLO 等）。**我的提交只应含上面列出的 15 个文件**（`git diff -- <上面路径>` 核对）；不要 `git add -A`。
- 与我无关但相邻：`PocRuntime.java` 的 F8 注释/死代码未动；`PocScriptHost.setLegacyRunner` 等未动。
- 若 Lead 做整库 Gradle 时再遇并发污染，请串行跑；本项定向命令见 §5.1。
