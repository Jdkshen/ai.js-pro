# 三引擎选型与引擎建议 API（engines.suggestEngine / engines.capabilities）

[三引擎常用接口兼容说明](./三引擎常用接口兼容说明.md) 收录 dev-1761 的图片、广播、定时任务及 OpenCV 使用方式。

> 建立：2026-11-15（W1 task-138，P1-3）。依据 `.artifacts/三引擎找色性能-建议.md`（三引擎「多点找色」实测报告，下称「报告」）。
> 原则：**只写代码里能证实的**；证不了的写 `unknown`，并给出证据级别（live 实物探测 / code 源码调用点）。
> 相关：`docs/guides/ARCHITECTURE.md`（三引擎架构）、`docs/reports/2026-11-15_P1-3引擎建议与optimizeLevel口径（W1）.md`（本轮改动与验证）。

---

## 1. 三引擎定位（数字全部来自报告实测：同一台 Android arm64、同一 :script 进程）

| 引擎 | 92 万 px 纯 JS 找色 | 5M 次整数循环 | Uint8Array 写 368 万次 | 355 万 px 原生找色 | 定位 |
| --- | ---: | ---: | ---: | ---: | --- |
| Rhino | **746 ms** | 1074 ms | 1412 ms（383 ns/次） | 12 ms | 默认引擎、兼容面最全；**不要写像素循环** |
| QuickJS | **70 ms** | 87 ms | 366 ms（99 ns/次） | 4 ms | 主力：JS 逻辑 + 像素循环 + 原生调用都能用 |
| Node(V8) | **3 ms** | 6 ms | 34 ms（9 ns/次） | — | 纯计算最快；Auto.js 模块名/签名与另两个不同（§4.3） |

报告 §1.2：355 万 px 原生 `images.findMultiColors` 在两个 host 上是**同一份 Java/JNI 代码**（`ColorFinder.nativeFindMultiColorsByBuffer`），4–12 ms 的差异属 ART 预热噪声 ⇒ **换引擎不会让原生找色变快**。

---

## 2. 选型判据（报告 §3 P1-3 + §1.1 + §1.3）

1. **有 for/while 循环，且碰类型化数组/像素访问** → **QuickJS**。Rhino 的瓶颈是 `NativeTypedArray` 元素访问（≈383 ns/写，走 ScriptRuntime 装箱），**与优化等级无关**（报告 §2.2）。
2. **纯计算密集、且不依赖 Auto.js 专属 API** → **Node(V8)**（92 万 px 3 ms）。迁移前必须核对模块名：Node 侧是 `require('image')` 而不是全局 `images`（§4.3）。
3. **只用原生 API**（`findColor`/`findMultiColors`/`findImage`/`matchTemplate`） → **留在 Rhino**：原生已是 JNI 快路径，迁移没有可见收益，反而丢兼容性。
4. **含 Rhino 专属写法**（`"ui";`、`ui.layout(<xml>)`（E4X）、`importClass`、`Packages.`） → 整脚本迁不走；若里面还有像素热点，把那段循环**拆成子脚本**，子脚本首行加 `// @engine quickjs`。
5. 什么都没看出来 → **保持当前引擎**（理由与返回值必须一致）。

> ⚠️ 别把 `optimizeLevel` /「优化等级」当性能开关：见 §5。

### Rhino 现代 JavaScript 语法

在脚本开头写 `"rhino";` 即可继续使用 Rhino API。脚本用到 `class`、默认参数、剩余参数、数组或对象展开、`for (const … of …)`、可选链、空值合并或 `async/await` 时，引擎按需转换源码。原有的 XML 界面布局与 Java 互操作可以继续使用。

转换器优先在独立的 QuickJS 环境里运行。它将脚本文本交给 Babel 解析，转换结果仍由 Rhino 执行。缺少 QuickJS 库的独立包会用 Rhino 运行转换器。相同源码的转换结果可在当前进程内复用。

```js
"rhino";

class Counter {
    constructor(value = 1) { this.value = value; }
}

async function run() {
    const result = await new Promise(resolve => setTimeout(() => resolve(new Counter()), 30));
    log(result?.value ?? 0);
}

run().catch(error => console.error(error));
```

项目内可以在 `.js` 文件间使用 `import` / `export`。例如 `import { run } from "./helpers.js"` 会通过项目已有的 `require` 路径加载 `helpers.js`，其中可写 `export function run() { … }`。MCP 的 `check_syntax` 使用 `engine: "rhino"` 时走同一套编译逻辑；独立 APK 的加密预编译也使用这套逻辑。

`await` 请放在 `async` 函数内。代码中的动态 `eval` 与 `new Function` 仍由 Rhino 自身解析。需要转换的源码如果混用了 `node.@attr` 等 E4X 专用运算符，可以把对应 XML 操作留在独立 `.js` 模块里用 `require` 加载。Rhino 的运行时对象与 API 按实际引擎能力使用，Node 标准库需用 Node 引擎。

---

## 3. engines.suggestEngine(source)

静态分析脚本文本，返回建议引擎 + 理由 + 证据强度。**纯函数**：不读运行时、不改任何状态。

### 3.1 返回字段

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `engine` | `'rhino' / 'quickjs' / 'nodejs'` | 建议引擎 |
| `reason` | string | 中文理由，带报告章节号与实测数字 |
| `score` | number | 推荐引擎的**相对证据分**（不是百分比） |
| `confidence` | `'high' / 'medium' / 'low'` | 结论置信度 |
| `scores` | `{rhino, quickjs, nodejs}` | 三引擎各自证据分 |
| `signals` | object | 命中信号计数：`loops/typedArrays/pixelAccess/nativeImageApi/rhinoOnlyApi/nodeOnlyApi/autoJsApi/hotLoop/pureCompute/decisive/chars` |
| `currentEngine` | string | 当前引擎（判据见 §3.3） |
| `migrationHint` | string / null | 仅「Rhino 专属写法 + 像素热点」时给（拆子脚本方案） |
| `basis` | string | 引用的报告章节 |

### 3.2 识别规则（代码即判据，`modules/engine/src/main/assets/modules/common-api.js`）

源码先**剥掉注释**（`advStripComments`；字符串内容保留，因为 `require('fs')` 这类判据要看字符串），再按 7 组正则计数：

| 信号 | 正则要点 |
| --- | --- |
| `loops` | `for (` / `for (… of/in)` / `while (` / `do {` |
| `typedArrays` | `Uint8Array`…`Float64Array` / `ArrayBuffer` / `DataView` |
| `pixelAccess` | `readPixels` / `getPixels` / `exportPixels` / `pixelBuffer` / `.getBitmap(` / `images.pixel(` / `getPixel(` |
| `nativeImageApi` | `images.findColor|findMultiColors|findImage|matchTemplate|matchFeatures|detectColors` 及同名裸调用 |
| `rhinoOnlyApi` | 行首 `"ui";` / `ui.layout(` / `ui.inflate(` / `importClass(` / `Packages.` / `E4X` / `cx.newXML` |
| `nodeOnlyApi` | `require('fs'|'path'|'child_process'|'zlib'|'node:'…)` / `.mjs/.ts/.node` / `process.argv|env|exit|platform|versions` / `module.exports` |
| `autoJsApi` | `auto/click/swipe/press/gesture/toast/sleep/app/device/threads/events/floaty/http/storages/shell/ocr/plugins/yolo/engines/files` 后跟 `.` 或 `(` |

打分（只表达证据强度）：`hot=(typed+pixel>0 && loops>0)`、`pure=(nativeImage==0 && rhinoOnly==0 && autoJs==0)`；
`hot → quickjs+50 / rhino+3 / nodejs+(pure?25:0)`；`typed>0 → nodejs+15, quickjs+10`；`autoJs>0 → rhino+20, quickjs+18, nodejs+6`；
`nativeImage>0 → rhino+45, quickjs+10, nodejs-20`；`rhinoOnly>0 → rhino+60, quickjs-60, nodejs-60`；`nodeOnly>0 → nodejs+50, rhino-40`；`pure&&loops>0 → nodejs+30`。
`decisive = hot || rhinoOnly>0 || nativeImage>0 || nodeOnly>0 || (pure&&loops>0)`；**decisive 为假或最高分 ≤0 ⇒ engine = 当前引擎，confidence=low**（避免「理由说保持当前引擎、返回值却是别的」）。

### 3.3 当前引擎判据（与引擎侧同源）

* `node`：`process.versions.node`（common-api.js 第 4 行原有判据）
* `quick`：`g.Java && typeof g.Java.type === 'function'`（`pro-modern-platform.js:8-11` 同判据）
* 否则 `rhino`：Rhino 引擎 `init()` 会挂全局 `__engine__`（`RhinoJavaScriptEngine.kt:220`），且 Rhino 是 ScriptEngineManager 的默认引擎

### 3.4 真实输出示例（Rhino 1.7.15.1 shell 实跑，命令见 §6）

```js
// A: Uint8Array + 循环 + images.findColor + toast
engines.suggestEngine(srcA)  // => engine=quickjs score=88 confidence=high
                             //    loops=1 typedArrays=1 hotLoop=true decisive=true
// B: captureScreen + findMultiColors + click（没有像素循环）
engines.suggestEngine(srcB)  // => engine=rhino   score=65 confidence=medium
// C: 只有 for 循环 + 纯算术（无 Auto.js API）
engines.suggestEngine(srcC)  // => engine=nodejs  score=30 confidence=medium decisive=true
```

`reason` 会带具体数字，例如：「Rhino 的 Uint8Array 单次写 ≈383 ns（368 万次写 1412 ms），92 万 px 纯 JS 找色 746 ms；QuickJS 分别 ≈99 ns / 366 ms / 70 ms…」

---

## 4. engines.capabilities(engine?)

返回该引擎**真实可用清单**，目标：别再靠「试着调一下看抛不抛错」。

### 4.1 取值语义

| 值 | 含义 |
| --- | --- |
| `true` | 有（live=本次真的 typeof 到了；static=源码里有注册点/调用点） |
| `false` | 明确没有（源码里就不存在） |
| `'partial'` | 有但不完整 / 语义不同（例：Node 的 `java` 只有 `$autojs.java.findClass`） |
| `'unknown'` | 证不了。**既不要当 false，也不要当 true 用** |

### 4.2 两种模式

* `mode:'live'`：省略参数或等于当前引擎 ⇒ 在**当前运行时**逐个 typeof 入口（`resolvedPaths` 记录命中的实际路径）。注意 live =「绑定/模块存在」，**不代表底层库可用**（例：`ocr` 还取决于打包是否带 ppocr/mlkit，`optimization.removeOcr=true` 会被移出）。
* `mode:'static'`：问的是**另一个引擎** ⇒ 只给「源码可证」的项，`evidence` 列证据（模块清单/调用点），拿不准的进 `unknown` 数组。

返回字段：`engine / requested / currentEngine / isCurrent / mode / apis / names / resolvedPaths / evidence / unknown / notes / optimizeLevel / capabilityKeys / advisorRevision`。

### 4.3 三引擎静态表（本轮写入的结论，`evidence` 里有行号级证据）

| 能力 | Rhino | QuickJS | Node |
| --- | --- | --- | --- |
| `images` | ✅ 全局 | ✅ 全局（C++ bootstrap） | ✅ 但是 **`require('image')` / `$autojs.image`**（无全局 `images`） |
| `findColor/findMultiColors/findImage/matchTemplate/pixel` | ✅ | ✅（`pro-modern-compat.js:195-242` 直接调用） | ✅（`findColorSync` 等同步版才同步，否则返回 Promise） |
| `readPixels` | ✅ 但签名是 `readPixels(path)`，NativeFrame 后端走 PNG 编解码兜底（`__images__.js:633`，commit 247604e0） | `unknown`（本仓库未取证） | `unknown`（Node 侧对应 `getPixels/exportPixels`） |
| `pixelBuffer` | ❌ 未实现（Roadmap P0-1，`__images__.js:631`） | ❌ | ❌ |
| `java` | ✅ `java.*` / `Packages` / `importClass` | ✅ `Java.type`（兼容层 6.3 µs/次，报告 P1-2） | `partial`：只有 `$autojs.java.findClass` |
| `ui` | ✅ | ✅（`qjs-canvas.js:164` 包了一层 Proxy） | ✅（`node24/ui.js`，语义不同） |
| `device/storages/files/events` | ✅ | ✅（`common-api.js:198-240` 对 quick 生效 + `register('events')`） | ✅ |
| `automator` | ✅ | `unknown` | `partial` |
| `engines.execScript` | ✅ | `unknown` | ✅（`legacy-runtime.js:640-647`） |
| `threads/floaty/http/shell` | ✅ | `unknown` | ✅（threads / floating_window / axios / shell） |
| `ocr` | `unknown`（取决于打包是否带 ppocr/mlkit） | `unknown` | `unknown` |
| `yolo` | ✅ | `unknown` | ✅（`prelude.js:6815`） |
| `sjbc` | ✅（`__globals__.js:84-97`） | ✅（`qjs-sjbc.js`，上一轮真机验过） | ❌ |
| `typedArrays` | `partial`（≈383 ns/写） | ✅（99 ns/写） | ✅（9 ns/写） |

### 4.4 安装状态与兜底入口

`common-api.js`（三引擎都会加载）在末尾把两个方法挂到 `engines` 上：

| 状态 | 含义 |
| --- | --- |
| `patched` | 原地挂成功（Rhino/Node 的 engines 是普通对象） |
| `replaced` | 原对象不可扩展（QuickJS 原生全局可能如此）⇒ 建原型链 + 自有属性副本并替换全局（与本文件 `io` 同一手法） |
| `unavailable` | 都失败 ⇒ 看 `__aijsEngineAdvisor`（兜底入口）与 `__aijsEngineAdvisorError` |

诊断对象：`__aijsEngineAdvisor = {revision, state, currentEngine, suggestEngine, capabilities}`。

---

## 5. optimizeLevel 的口径：**不是性能开关**

**报告 §2.2（同脚本、函数声明式定义、4 轮预热取稳态）**：

| 配置 | 5M 算术循环 | 720p 找色扫描 |
| --- | ---: | ---: |
| 默认 `-1` | 1069 / 1074 / 1077 ms | 800 / 812 / 812 ms |
| `setOptimizationLevel(9)` | 1079 / 1087 / 1094 ms | **828 / 830 / 832 ms（慢 ≈2%）** |

⇒ **opt 9 零收益，扫描还慢 2%**。早先看到的「2364 ms → 850 ms」是冷启动假象（首次调用含编译与类加载）。真正的瓶颈是 `NativeTypedArray` 元素访问（383 ns/写），与优化等级无关。

**本仓库现状（代码可证）**：

* `RhinoJavaScriptEngine.kt:265` 硬编码 `context.optimizationLevel = -1`；
* 全仓 `getEngineArg` **0 命中** ⇒ 脚本/执行配置传 `optimizeLevel` **不会生效**（报告附录 A 说 Pro 侧可在脚本层覆盖，本仓库不成立）；
* 唯一出现「优化等级」的是 `ScriptCompiler.java:20,31-32`（`OPTIMIZATION_LEVEL = 9`）——那是**打包时把脚本编译成 .class 字节码**用的，与运行期性能无关，**不是用户开关**。

**口径要求**：任何设置项/文案/文档都不得把 `optimizeLevel`（或「优化等级」「开优化器」）当性能开关宣传；只能写「实测无收益（报告 §2.2：opt 9 零收益且扫描慢 2%），仅兼容用途」。

---

## 6. 复现与验证命令

**(a) 离线验证建议 API 的逻辑**（不需要手机、不需要构建）：

```powershell
# 1) Node 24 下跑（抽 common-api.js 的 P1-3 段，喂假 globals）
node output\p13-engine-advisor-2026-11-15\smoke.js

# 2) 真实 Rhino 1.7.15.1 下跑（引擎用的就是这版 jar）
java -cp "modules\rhino-language\libs\rhino-1.7.15.1.jar" `
  org.mozilla.javascript.tools.shell.Main -version 200 "output/p13-engine-advisor-2026-11-15/rhino-harness.js"
```

**(b) 性能数字复现**：报告 §5 —— MCP `run_script(engine, source, wait:true)` 分别跑 rhino/quickjs/nodejs，取日志里的 `BENCH` 行；脚本见 `.artifacts/bench-multicolor.js`。

**(c) 代码级核对**：`Select-String -Path modules\engine\src\main\assets\modules\common-api.js -Pattern "advSuggest|advCapabilities|ADV_STATIC"`；`Select-String -Path . -Pattern getEngineArg -Recurse` 期望 **0 命中**。

---

## 7. 未验证边界（照实写）

* **没有真机验证**：本轮只做了 Rhino shell（1.7.15.1）+ Node 24 的离线验证；App/打包版里这两个方法是否真的可用、QuickJS 上安装状态是 `patched` 还是 `replaced`，**都没上机**。
* `capabilities(engine)` 的 **static 表**是「源码注册点/调用点」级证据，不是运行时实证；拿不准的项已写 `unknown`（QuickJS 9 项、Node 2 项、Rhino 1 项）。
* `suggestEngine` 是**正则近似**：注释会剥掉，但字符串里的词仍会命中（有意保留，便于识别 `require('fs')`）；动态拼正则、把代码放字符串里 eval 这类写法会判错。阈值（+50/+45/…）是本轮工程取值，未经大规模脚本集校准。
* `images.readPixels` 在 Node/QuickJS 侧的语义、`images.pixelBuffer`（P0-1 在制）都不在本轮范围，写 `unknown`/`false` 是为了不误导。
