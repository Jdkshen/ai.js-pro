# 阶段 B 修复草稿 · b-fix-yolo（ARCH-03 / P0-04 已证实项）

- 基线：`main` @ `387ad1db`（开工时工作区只有别的 agent 的改动，本任务 4 个文件均为基线干净）
- 日期：2026-12-17　｜　执行人：b-fix-yolo（subagent）
- 范围：Wave 1.1/1.2 —— P0-04 F-01（Rhino `yolo.load` 透传 `inputWidth/inputHeight`）、F-03（NaN 阈值绕过）、F-04（`nmsThreshold` no-op 只写 Javadoc）、可选 F-02（输入尺寸错配 hint）
- 状态：**实现 + 定向验证完成；未 git add / commit**；未构建 APK；未连 adb / MCP / LAN / 网络；未跑全量；未改版本号 / CHANGELOG / `.artifacts`。
- 证据目录：`output/stageb-fixes/fix-yolo/`（gitignored）

---

## 1. P0-04 F-01 · Rhino `yolo.load` 透传 `inputWidth/inputHeight`

### 改前证据 / 根因

- 基线 `modules/engine/src/main/assets/modules/__yolo__.js:131-139` 只读 `var inputSize = Math.round(numberOption(options.inputSize, 640));`，随后调用 3 参 `createOpenCv(path, inputSize, threads)` / `createOpenCvFromAssets(path, inputSize, threads)`；全文件 `inputWidth|inputHeight` 0 命中。
- `modules/engine/src/main/java/com/stardust/autojs/runtime/api/Yolo.java:61-63,70-72`：3 参重载就是 `createOpenCv(path, inputSize, inputSize, threads)`。所以 Rhino 传 `inputWidth:160,inputHeight:320`（不给 inputSize）时，实际加载尺寸 = **640×640**。
- QuickJS `quickjs_jni.cpp:6593-6598` 与 Node24 `node24/prelude.js:7157-7167` 都支持矩形；Node24 契约：任一维提供 → 两维都必须是 16..4096 的整数；都没给 → `inputSize`（默认 640）方阵。

### 改前红（同一测试文件，修前运行）

```text
$ node tools/tests/yolo-rhino-loader.test.mjs
✖ rhinoInputWidthForwardsRectangularSize ...
ℹ tests 7 / pass 0 / fail 7
EXIT=1
```

关键断言（`red-node.txt`）：

```text
rhinoInputWidthForwardsRectangularSize
  actual   [ 'abs:models/chess.onnx', 640, 4 ]          // 旧代码调 3 参重载
  expected [ 'abs:models/chess.onnx', 160, 320, 4 ]
```

> 说明：stub 记录到的是 JS 侧实参 `(path, 640, 4)`，经 `Yolo.createOpenCv(String,int,int)` 重载展开后等价于 `(path, 640, 640, 4)`。即 lead 所说「得到 (path,640,640,4)」的同一事实；3 参调用 → Java 方阵 640。

### 改动（`__yolo__.js`，+31 / -3）

- 新增 `dimensionOption(value, name)`（现 11-20 行）：`typeof value === "number" && isFinite(value) && Math.floor(value) === value`，否则 `yolo <name> 必须是 16~4096 的整数（收到 ...）`；`value < 16 || value > 4096` 则 `yolo <name> 必须在 16~4096 之间（收到 ...）`。
- 新增 `resolveInputDimensions(options)`（现 23-40 行）：
  - `inputWidth`/`inputHeight` 任一 `!== undefined && !== null` → 必须两者都给（否则 `yolo inputWidth 和 inputHeight 必须同时提供（16~4096 的整数）`）→ 两维逐个 `dimensionOption` → 矩形；
  - 两者都没给 → 沿用旧 `Math.round(numberOption(options.inputSize, 640))` 方阵（**旧 inputSize 的取值/取整/默认 640 语义未改**）；
  - 两维都给且同时有 `inputSize` 时矩形优先（Node24 语义，已测）。
- `yolo.load`（现 159 行）用 `resolveInputDimensions` 结果；`createOpenCv` / `createOpenCvFromAssets` 改传 4 参 `(path, input.width, input.height, threads)`（现 165-166 行）。旧 inputSize 路径数学上不变（方阵值相同，只是改走等价的 4 参重载）。
- 未改 QuickJS / Node24。

### 新增测试 `tools/tests/yolo-rhino-loader.test.mjs`（134 行，Node 24 ESM + `node:test`，无 Android）

`vm.runInNewContext` 加载真实的 `__yolo__.js`，`runtime.getYolo()` 返回记录实参的 `javaYolo` stub，`java.lang.Runtime` 也 stub；两条 native 入口 `createOpenCv` / `createOpenCvFromAssets` 都记录实参。7 个用例：

| 用例 | 覆盖 |
|---|---|
| `rhinoInputWidthForwardsRectangularSize` | `inputWidth:160,inputHeight:320`（另带 `inputSize:640`）→ `(path,160,320,4)`；矩形优先 |
| `rhinoInputWidthForwardsRectangularSizeForAssetModels` | `asset://` 路径 → `createOpenCvFromAssets(...,160,320,4)` |
| `rhinoInputSizeStillSelectsSquareInput` | `inputSize:160` → `(path,160,160,4)` 不变 |
| `rhinoDefaultInputSizeIsStill640Square` | 不传 → `(path,640,640,4)` 不变 |
| `rhinoInputDimensionsAcceptRangeBoundaries` | 16 / 4096 边界双向接受 |
| `rhinoInputDimensionsRequireBothWidthAndHeight` | 只给 width / 只给 height（含同时给 inputSize）、单侧 null → 报错且 native 0 调用；两侧 null/undefined → 仍走旧 inputSize |
| `rhinoInputDimensionsRejectNonIntegerAndOutOfRangeValues` | 0, -1, 15, 4097, 160.5, NaN, ±Infinity, `'160'`, `true` 对两个字段 → 报错含 `16~4096`、native 0 调用 |

### 改后绿

```text
$ node tools/tests/yolo-rhino-loader.test.mjs
ℹ tests 7 / pass 7 / fail 0
EXIT=0
```

额外冒烟（非提交文件）：用真实 **Rhino 1.7.15.1** shell 跑同一个 `__yolo__.js`（`output/stageb-fixes/fix-yolo/rhino-smoke.js`）：矩形/inputSize/default/asset 四个正向 + only-width/NaN/range 三个报错全部 PASS，`RHINO_SMOKE_FAILURES=0`，**EXIT=0**。证实在真 Rhino 里 `typeof number`、`isFinite`、4 参 Java 调用都正常，不是仅 Node vm 语义通过。

---

## 2. P0-04 F-03 · NaN `confidence` 绕过 0..1 校验

### 改前证据 / 根因

- 基线 `OpenCvYoloDetector.java:494-501`：`if (confidence < 0.0f || confidence > 1.0f)` / nms 同理；NaN 两侧比较都 false → 放行。
- 随后 `decode`（:434）`if (score < confidence) continue;` 在 confidence=NaN 时恒 false → 300 行全部通过过滤（审计反射探针 packed.length=9 已证）。
- Rhino/QuickJS 的 JS 层不拦 NaN（`Number('abc')` → NaN）。

### 改动（`OpenCvYoloDetector.java`）

- `validateThresholds` 由 `private` 改包内可见 `static`（仅测试可达；不是 public API）。
- 改为「是否在闭区间内」：`if (!(confidence >= 0.0f && confidence <= 1.0f)) throw ...`、`if (!(nmsThreshold >= 0.0f && nmsThreshold <= 1.0f)) throw ...`。
  - NaN 被拒（`!(false)`）；±Inf 被拒；0 与 1 接受；其余越界照旧拒绝；错误文案不变（仍含 confidence / nms）。
- 加 Javadoc 说明「用区间内写法」的原因（见下节 no-op 文档）。

### 新测试（`OpenCvYoloDetectorDecodeTest.java`）

- `nanThresholdIsRejected`（:313）：NaN confidence、NaN nms、±Inf confidence、±Inf nms → 都须抛 `IllegalArgumentException`，消息分别含 `confidence` / `nms`。
- `thresholdBoundariesZeroAndOneAreAccepted`（:323）：`(0,0)`、`(1,1)`、`(0.25,0.45)` 通过。
- `outOfRangeThresholdsAreRejected`（:330）：`-0.01` / `1.01` 对 confidence、nms 仍拒。
- 未改 FW-03 的转置 / `[1,300,300]` 等既有断言；原 12 项全过。

### 红 → 绿

| 步骤 | 命令 | 真实结果 |
|---|---|---|
| 红（已加可见性 + 测试，未改判断） | `.\gradlew.bat :engine:testDebugUnitTest --tests "com.stardust.autojs.runtime.api.OpenCvYoloDetectorDecodeTest" --console=plain --offline` | `nanThresholdIsRejected FAILED`（AssertionError @ test:341）；`15 tests completed, 1 failed`；**EXIT=1**（`red-gradle-threshold.txt`） |
| 绿（改 `!(v>=0 && v<=1)` 后） | 同上 | `BUILD SUCCESSFUL in 14s`，**EXIT=0**；XML `tests=15 failures=0 errors=0 skipped=0`（`green-gradle-threshold.txt`） |

---

## 3. P0-04 F-02（可选，已做）· 输入尺寸错配 hint（只改异常消息）

### 改前

- `detectFromSource` 的 catch（基线 :222-223）：`throw new IllegalStateException("OpenCV 5.0 DNN 推理失败：" + error.getMessage(), error);`。OpenCV C++ 的 `reshape2_layer` / `outTotal == inpTotal` 断言原样抛给用户，无输入尺寸提示。

### 改动（`OpenCvYoloDetector.java`）

- 新增包内静态 `explainInferenceFailure(Throwable, int, int)`（现 526-534）与 `hasInputSizeMismatchSignal`（536-548）；catch 改为 `new IllegalStateException(explainInferenceFailure(error, mInputWidth, mInputHeight), error)`（:234-235，**原异常仍作 cause，不吞栈**）。
- `hasInputSizeMismatchSignal` 沿 cause 链（最多 16 层）看 `getMessage()`（null 时用 `toString()`），命中 `reshape2_layer` 或 `outTotal == inpTotal` 或同时含 `outTotal` 与 `inpTotal` → 提示为
  `OpenCV 5.0 DNN 推理失败：输入尺寸可能不匹配（当前 160×320，请核对该 ONNX 导出时的 inputWidth/inputHeight）：<原 detail>`。
- 其它异常输出与旧格式逐字一致（`OpenCV 5.0 DNN 推理失败：<原 detail>`）；仅在 `getMessage()==null` 时改用 `toString()`（原会显示 `null`）。
- 不改正常推理、不改 decode、不读 ONNX 元数据（不做预检）。

### 新测试（`OpenCvYoloDetectorDecodeTest.java`）

- `inputShapeMismatchHintMentionsCurrentInputDimensions`（:351）：`reshape2_layer...outTotal == inpTotal` → 含 `输入尺寸`、`160×320`、原断言文本，前缀为 `OpenCV 5.0 DNN 推理失败：`。
- `inputShapeMismatchHintFollowsWrappedCause`（:363）：外层普通异常包着含 `outTotal == inpTotal` 的 cause → 仍识别，含 `640×640`。
- `unrelatedInferenceFailureGetsNoInputShapeHint`（:372）：`OutOfMemoryError("Java heap space")` → 原消息保留、**不含** `输入尺寸`。

### 红 → 绿

| 步骤 | 真实结果 |
|---|---|
| 红（先抽出旧文案 helper + 加 3 测试、未加 hint 逻辑） | `inputShapeMismatchHintMentionsCurrentInputDimensions FAILED`、`inputShapeMismatchHintFollowsWrappedCause FAILED`；`18 tests completed, 2 failed`；**EXIT=1**（`red-gradle-hint.txt`） |
| 绿（加 hint 逻辑 + Javadoc 后） | `BUILD SUCCESSFUL`，**EXIT=0**；XML `tests=18 failures=0 errors=0 skipped=0` |

---

## 4. P0-04 F-04 · `nmsThreshold` no-op（只加 Javadoc）

- `detect(...)` Javadoc（现 130-136 行）：`nmsThreshold` 是历史兼容参数，当前不参与解码（no-op）；YOLO26 端到端模型自带 TopK，本类不额外做 NMS；该值只按 0..1 校验，传值不改变检测结果；`score >= confidence` 才输出。
- `detectRgba(...)` Javadoc（现 150-152 行）：同 `detect`，仅兼容校验。
- `validateThresholds` Javadoc（现 505-511 行）：校验闭区间；nms 不参与解码。
- **没有加 NMS、没有改 decode 签名或语义、没有改调用点。** 既有 12 项（含 FW-03 转置/300 列兼容断言）不改一行、全过。
- 注：`docs/guides/API_REFERENCE.md` YOLO 段未改（不在本任务文件范围），建议 Lead 另派文档同步（nms no-op、inputWidth/inputHeight 语义）。

---

## 5. 最终验收记录（全部真实退出码）

```powershell
# 1) Node stub 测试
node tools/tests/yolo-rhino-loader.test.mjs
# EXIT=0；tests 7, pass 7, fail 0

# 2) Gradle 定向（JDK17: C:\Program Files\Microsoft\jdk-17.0.19.10-hotspot）
.\gradlew.bat :engine:testDebugUnitTest --tests "com.stardust.autojs.runtime.api.OpenCvYoloDetectorDecodeTest" --console=plain --offline
# EXIT=0；BUILD SUCCESSFUL in 1m 11s；XML tests=18 failures=0 errors=0 skipped=0 time=0.042
# 快照：output/stageb-fixes/fix-yolo/final-test-result.xml（final-gradle-confirm.txt）

# 3) 空白检查
git diff --check -- modules/engine/src/main/assets/modules/__yolo__.js modules/engine/src/main/java/com/stardust/autojs/runtime/api/OpenCvYoloDetector.java modules/engine/src/test/java/com/stardust/autojs/runtime/api/OpenCvYoloDetectorDecodeTest.java
# EXIT=0；新 .mjs 为未跟踪文件：另行检查无尾随空白、LF、末尾换行、node --check EXIT=0
```

最终测试文件为 18 项：原 12 + 阈值 3 + hint 3。

### 并发 / 环境噪声（不是本任务失败）

- 最初一次 Gradle（baseline-gradle.txt）`:engine:compileDebugUnitTestJavaWithJavac FAILED`：别 agent 新写的 `ComponentInstallerMinAppVersionTest` 引用了尚不存在的 `InstallRequest.appVersionCode`（他们正在先红后绿）。等其实现出现后重跑成功。
- 改完阈值后有一次 `compileDebugJavaWithJavac` 报约 100 个「找不到符号」（Kotlin 生成的 `RhinoJavaScriptEngine` / `ScriptContext` 等）——多个 agent 的 Gradle 共用 `modules/engine/build` 的增量编译打架；等 25s 重跑即 `BUILD SUCCESSFUL`。
- 期间别 agent 的 Gradle 跑走，曾清掉本类 JUnit XML；最终确认 run 已重新生成并复制到 `output/stageb-fixes/fix-yolo/final-test-result.xml`。

---

## 6. 改动文件 / 建议提交拆分 / 回退

| 文件 | 行数（numstat） |
|---|---|
| `modules/engine/src/main/assets/modules/__yolo__.js` | +31 / -3 |
| `modules/engine/src/main/java/com/stardust/autojs/runtime/api/OpenCvYoloDetector.java` | +51 / -4 |
| `modules/engine/src/test/java/com/stardust/autojs/runtime/api/OpenCvYoloDetectorDecodeTest.java` | +71 / -0 |
| `tools/tests/yolo-rhino-loader.test.mjs`（新，134 行，未跟踪） | new |

- **本 subagent 没有 `git add` / `commit` / `checkout` / `reset` / `push`。** HEAD 仍 `387ad1db`。
- 建议提交拆分（一任务一 commit）：
  1. loader：`__yolo__.js` + `tools/tests/yolo-rhino-loader.test.mjs`（ARCH-03 F-01）；
  2. detector：`OpenCvYoloDetector.java` + `OpenCvYoloDetectorDecodeTest.java`（F-03 + 可选 F-02 hint + F-04 Javadoc）。
- 回退：未提交时可按上面路径 `git restore`；若已提交，`git revert <loader commit>` 只回退 loader，`git revert <detector commit>` 回退阈值/提示/Javadoc。无数据、无配置、无 schema 迁移。

---

## 7. 未测 / 风险 / 给 Lead 的集成注意

1. **真机未测**（本任务禁止设备/网络）：只证明 Rhino JS 层现在把 `(160,320)` 正确传给 `createOpenCv`；Android OpenCV 5.0 对 chessai 320×160 模型是否真的不再 `reshape2_layer` 断言，**仍需按 P0-04 §4 C3 真机复测**（先 QuickJS 对照，再 Rhino 跑 chessai 160×320；并回归 yolo26_160 `inputSize:160`）。不能把本轮写成「chessai 已修」。
2. **16..31 的边界差**：本轮按 Node24 契约放行 16..4096；但 Java `OpenCvYoloDetector` 构造器（:45）仍要求 `>=32`（既有约束）。因此 16..31 会通过 JS 校验、在 Java 构造器抛 `inputWidth/inputHeight 不能小于 32`。未改（不扩大范围）；要完全对齐需另议是否放宽 Java 下界。
3. **类型收紧**：`inputWidth/inputHeight` 必须是 JS number（`'160'` 字符串被拒，已测）；与 Node24 `requireInt` 一致，而旧 `inputSize` 仍沿用 `Number()` 强转。另：只给一维 + 给了 inputSize 现在会抛错（按 lead 明确要求 / Node24，而 QuickJS 会用 inputSize 补缺维）。这类调用在旧 Rhino 里本次本来就被静默忽略，无既有可用行为被破坏，但可能有脚本依赖「传了没效果」的怪用法。
4. **hint 是启发式**：只看 Throwable 链的 `getMessage()/toString()`（16 层，命中 `reshape2_layer` / `outTotal == inpTotal` / 同时含 outTotal、inpTotal）。未在真实 Android OpenCV 5.0 堆栈上验证文案确含这些 token，也无设备日志；即便未命中，也只是保持旧消息，不影响功能。
5. **`nmsThreshold` 只写了 Javadoc**：没有新增 NMS 或行为测试；`docs/guides/API_REFERENCE.md` 未同步（超出文件范围）。`validateThresholds` 从 private 放宽为 package-private（仅同包测试可见），不是公开 API。
6. **没有跑全量**的 engine/app 单测、没有构建 APK、没有跑 Flutter；只跑了本类的定向 Gradle 与 Node stub。Gradle 刚跑完时工作树里还有别 agent 的大量改动（`git status` 很多 M/??）；**Lead 只 stage 我列出的 4 个路径**，不要整树 `git add -A`。
7. 新增 Node 测试是独立 ESM 脚本（`node tools/tests/yolo-rhino-loader.test.mjs`），**尚未接入任何 CI / npm script**（无 package.json 入口），请 Lead 在 CI/Wave0 门禁中决定接入。
8. 证据：`output/stageb-fixes/fix-yolo/{red,green}-node.txt`、`red-gradle-{threshold,hint}.txt`、`green-gradle{-threshold,}.txt`、`final-gradle-confirm.txt`、`final-test-result.xml`、`rhino-smoke.*`。
