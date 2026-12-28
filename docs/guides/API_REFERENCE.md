# AI.js Pro API 参考（Rhino / QuickJS / Node24）

> 面向在本项目里写脚本的开发者。版本号不写死，以仓库更新页和实际 APK 为准；文中用“仅 Node/仅 Rhino”等文字标注归属，未标注的功能不等于三引擎都支持。
> “有导出”不等于“真机已验证”；本文不把类型声明数量、模块数量或工具数量当成兼容率。路径受应用沙箱/存储权限约束，自动化动作还受无障碍、截图和悬浮窗权限约束。

## 0. 三引擎速查
| 主题 | Rhino | QuickJS | Node24 |
|---|---|---|---|
| 首选标记 | `"rhino";` 或 `// @engine rhino`；不写且工程未配置时 Rhino | `"quickjs";` 或 `// @engine quickjs` | `"nodejs";` / `"node";` / `"nodejs ui";`；`// @engine node24` |
| UI 标记 | `"ui";`（XML/E4X） | `"ui";`（XML 用字符串） | `"ui nodejs";`；或先声明 `"ui";` 再声明 `"nodejs";` |
| 模块 | 内置 `require` + 相对/npm（jvm-npm） | 内置 `require` + 兼容模块 | Node 原生解析；`require('files')` 等被适配器接管 |
| 选择器 | `selector()` 等，同步 | `selector()` 等，同步 | `select()` 查询 Promise；节点动作同步 |
| 布尔设置 | `$settings` | `$settings` | `$settings` 或 `require('settings')` |
| 截图 | `images.*`，同步 | `images.*`，同步 | `media_projection`/`accessibility`，Promise |
| OCR/YOLO | `$ocr`/`yolo`，同步 | `$ocr`/`yolo`，同步 | `ocr` Promise；`yolo` 同步 |
| UI/浮窗 | 传统 `ui` + `floaty` | 传统 `ui` + `floaty` | `ui.Activity` + `floating_window` |
| Java/dex | `Packages`、`runtime.loadDex` | `Java.type`、`DexClassLoader` | `$java`、`host.runtime.loadDex` |
| 进程 | 脚本进程/主进程路径 | 脚本进程 | `:node24_1..3` 池；旧 UI/对话框在 `:nodeui` |

**从内置示例开始**

打开「示例」，进入「Rhino 引擎」「QuickJS 引擎」或「Node 引擎」下的「三引擎统一示例」，选择 `基础接口一致性.js`。点文件名查看源码，点右侧三角运行。要修改示例，先导入「我的脚本」，再编辑副本。

这个示例会在 `/sdcard/脚本/__aijs_common_contract__/` 下临时读写文件。运行后在日志搜索 `COMMON_API_RESULT=`，查看 `failed` 数组里的检查名和原因。文件相关检查失败时，先确认脚本目录可以读写。要对比三个引擎，请分别运行各自目录中的同名脚本，保留文件开头的引擎标记。

## 1. 引擎标记与 `require` 安装
下文含 `await` 的片段应放在 `async` 函数内，或支持顶层 await 的 ES Module 中。普通 `.js` 可用 `(async () => { /* 片段 */ })().catch(console.error)`。Node 的 require 片段与 Rhino/QuickJS 全局接口示例按标注分别使用，不要整段混合运行。

引擎选择优先级（`JavaScriptSource.java`）：MCP 的 `engine` 参数 > 首行 `// @engine ...` 或字符串指令 > 工程 `project.json` 的 engine > 默认 Rhino。建议把字符串指令写在文件开头并独占一行。`"ui";` 和 `"auto";` 指定执行模式，也可以放在引擎指令之前。
```js
// Node：UI + 引擎标记；Java 包全局按需安装
"ui";
"nodejs";
require('rhino').install();          // 可选、幂等；安装 java/android/... 包代理
const ui = require('ui');
const fs = require('node:fs');       // 原生 fs，与 require('files') 不同
```
- `require('rhino').install()` 是 **Node 兼容入口**，只补 Java 包/类访问和事件轮询；不支持 `JavaAdapter`。Rhino/QuickJS 不需要也不保证有同名模块。
- Node 的 `$java` 始终可用，`$java.findClass` 要求完整类名；QuickJS 用 `Java.type(...)`，Rhino 用 `Packages`/`importClass`。
- Node 中 `require('fs'|'http'|'path'|'worker_threads')` 是原生模块；`files/storages/accessibility/image/ocr/yolo/ui` 等是本项目模块。`require('events')` 是原生 EventEmitter 加旧式模块级 `emit`，与全局 `events` 不是同一对象。
- 不是所有 Pro 高级模块都已导出；`require` 未命中时交给 Node/npm，找不到就是普通 `MODULE_NOT_FOUND`。

## 2. 日志、退出与保活
```js
console.log('info', value); console.warn('warn'); console.error('err');
toast('短提示');
$autojs.keepRunning();               // Node：任务结束/回调后继续存活
$autojs.stopRunning();
exit(0);                             // Rhino/QuickJS；Node 也提供全局 exit
process.exit(1);                     // Node：非 0 → SCRIPT_ERROR；退出码 0 才是 SUCCESS
```
- Node 普通 headless 脚本默认 **60s** 运行预算；当前服务对 UI/保活脚本不套用这个普通脚本超时，界面持续到关闭或显式停止。旧 `UI_HOLD_MILLIS` 常量不能据此理解成当前 UI 必定 10 分钟自动退出；还需区分 MCP 等待结果的超时与脚本自身运行预算。
- Node 的 `process.exit` 被补丁：先发 `lifecycle.exitRequested`，停保活和浮窗轮询；`exit`/`beforeExit` 钩子抛错不会把退出码改成 1。Rhino/QuickJS 的 `exit()` 直接结束引擎，可在 `events.on('exit')` 做清理；Node 对应 `process.on('exit')`，钩子异常被吞掉。
- Node `sleep(ms)` 用 `Atomics.wait` 阻塞 Node 线程；要让事件循环转起来用 `const { delay } = require('lang'); await delay(ms)`。Rhino/QuickJS 的 `sleep` 同样阻塞。日志不需要权限；停止/超时不是业务异常，不要把 `TIMED_OUT` 当成功。

## 3. 文件、存储、HTTP、Shell、线程、定时器、事件、引擎
### 3.1 files / storages
```js
const files = require('files');
files.write('a.txt', 'hi');                 // 文本写入；目录需自行 ensureDir
const text = files.read('a.txt');
files.writeBytes('a.bin', [1, 2, 3]);
const names = files.listDir('.');           // 文件名数组
const st = files.stat('a.txt');             // Node: {path,size,lastModified,isFile,isDirectory,...}
const h = files.open('a.txt', 'r'); h.readline(); h.close();
files.remove('a.txt');                      // 只删文件；目录用 removeDir
```
- 三引擎共用 `common-api.js` 适配；`files.remove` 对目录不递归。Node 还有原生 `fs`/`fs.promises`，不要混用返回值。
- 从 dev-1807 起，三引擎可用 `files.stat(path).readable` 或 `isReadable()`，同样支持 writable、executable、hidden 及对应的 is 方法。全局 `app.getInstalledApps({get:'GET_META_DATA',match:[0]})` 和 `app.getInstalledPackages(0)` 可按标志查询系统允许查看的应用。QuickJS 无参数的应用列表仍返回轻量 packageName、label。
- Node 额外提供 `files.observe(path)`，返回 EventEmitter，带 `startWatching()/stopWatching()/isWatching()`；Rhino/QuickJS 的文件监听是各自实现，不能据此认为三引擎语义一致。
- 对象存储用命名 JSON 存储；Node 的 `$autojs.storages.get/put` 是旧平铺字符串接口，不要拿它存对象：
```js
const store = storages.create('demo');     // 三引擎都有
store.put('user', {name: '甲', n: 1});    // 只接受 JSON 可序列化值
const user = store.get('user', null);      // 第二个参数是 fallback
store.contains('user'); store.remove('user'); store.clear();
```
- 直接值 `undefined`、函数，或循环引用会抛 `TypeError`（对象里的函数属性会被 JSON 序列化忽略）；`null/false/0/''` 会保留。写共享存储需要系统存储权限/SAF，应用私有目录不需要。

### 3.2 HTTP
```js
// Rhino：无 callback 时同步；有 callback 时异步回调 (response, error)
const res = http.get('https://example.com', {headers: {Accept: '*/*'}});
console.log(res.statusCode, res.body.string());
http.postJson('https://example.com/api', {a: 1}, {}, (r, e) => { /* ... */ });

// Node：内置 axios 返回 Promise；也可直接用原生 http/https
const axios = require('axios');
const r = await axios.get('https://example.com', {headers: {Accept: '*/*'}});
console.log(r.status, r.data);
```
- Rhino 的 `http.request` 在无 callback、UI 线程、continuation 可用时可能走 continuation；非 UI 线程无 callback 时是同步 `execute()`。QuickJS 走宿主 `httpRequest`，不要把 Rhino 的同步形状直接套到 QuickJS。
- Node 的 `axios` 只实现 `get/post/request`、最多 5 次重定向、`responseType:'stream'`，不是完整 axios；原生 `http` 与它并存。网络权限 `INTERNET` 是基础，HTTPS/证书/代理由系统/宿主决定。

### 3.3 Shell
```js
// Rhino：第二参数 root
const out = shell('ls /data/data', true);

// QuickJS：同步返回 {code,result,error}，支持 root/shizuku/timeout/maxOutput
const q = shell('echo ok', {timeout: 5000, maxOutput: 4096});

// Node：Promise；cwd/env/timeout 在 options
const shell = require('shell');
const n = await shell.exec('echo ok', {timeout: 5000});
console.log(n.code, n.result, n.error);
```
- Node 的 `shell.checkAccess()`/`isRootAvailable()` 仍返回false，Tap/KeyEvent及root_automator的root/adb边界未因本次改变；新增的是三引擎统一Shizuku命令通道。普通shell默认应用UID，显式`shizuku.shell()`或`{shizuku:true}`走已授权后端；root与shizuku不能同时开启。

### 3.4 threads / timers
```js
const thread = threads.start(function (n) {   // Node：参数必须可 JSON 序列化
  let sum = 0; for (let i = 0; i < n; i++) sum += i;
  return {sum, threadId: require('worker_threads').threadId};
}, 100);
thread.join(5000);                            // 同步阻塞等待
console.log(thread.result, thread.error);     // 结束后读取

setTimeout(fn, 1000); setInterval(fn, 1000); clearTimeout(id);
```
- Node 的 `threads.start` 是 **Worker 独立堆**：不能共享闭包，函数会 `toString()` 到 Worker，最多回传约 256 KiB JSON。从 dev-1896 起，threads.exec(name, source, args) 在独立 Worker 执行脚本字符串，通过 __args 接收参数。threads.atomic(n) 创建共享整数，可作为 threads.start 的直接参数传给 Worker。普通对象仍按 JSON 复制。线程池接口暂不支持。
- Rhino/QuickJS 的 `threads.start(fn)` 也是线程/Worker；QuickJS 参数用 `__args`、结果可用 `waitForResult()`，`join()` 在两端都阻塞；Rhino 另有 `threads.pool`（`__threads__.js`）。三者不要假设可共享可变 JS 对象。定时器在 Node 是原生 Timer，`Deferred`/`lang.delay` 会按需持活；自然退出取决于是否还有定时器/保活。

### 3.5 events / engines
```js
events.on('message', (v) => console.log(v));
events.emit('message', 1);                   // Node 全局 events 是本地 EventEmitter
require('events').emit('legacy', 1);         // Node 模块级旧式兼容入口

const me = engines.myEngine();
console.log(me.id, me.engine, me.execArgv, me.source);
me.on('command', (v) => { me.emit('reply', v); });
const ex = engines.execScriptFile('child.js', {arguments: {n: 1}});
ex.on('success', () => console.log('done'));
ex.on('exception', (execution, error) => console.error(error));
// 引擎已创建后需要时：ex.forceStop()
```
- Node 的全局 `events` 是新建的本地 EventEmitter，不污染 `require('node:events')`；模块级 `require('events').emit` 被接管为 `kind:"events"` 宿主事件，实例的 `emit` 仍是原生方法。
- 跨引擎通信走 `engines.myEngine().on/emit` 或 `engines.execScriptFile`；Node execution 事件为 `start/success/exception`，可先 `on` 后 `engine()` 等待真实 ID，`engines.stopAll()` 影响全局。
- Rhino/QuickJS 的 `engines.execScript`/`execScriptFile` 返回 Java/JS execution，`all()` 是当前运行引擎；子脚本参数通过 `execArgv`/`config.arguments` 传，`path/workingDirectory/loopTimes` 的传播仍需逐项验证。

#### engines.startFloatingController(path, config, options)

Rhino、QuickJS 和 Node.js 可以用 `engines` 或 `$engines` 打开脚本控制条。先获得悬浮窗权限。普通 JS 文件无需项目配置。相对路径以调用方工作目录为准，目标文件需要存在且可读。

```js
const bar = engines.startFloatingController("./worker.js", {
    arguments: {mode: "demo"}
}, {runImmediately: false});
// 默认等用户点播放。改成 true 可在显示时立即执行。
```

参数支持 JSON 数据、`delay`、`interval`、`loopTimes`、`workingDirectory` 和模块搜索路径 `path`。返回对象提供 `start()`、`isRunning()`、`stop()`、`close()`、`getPath()`、`toggleLog()` 和 `isLogVisible()`。代码调用 `stop()` 只停止这个控制条启动的任务，`close()` 只收起并移除控制条。主屏上的控制条可以在启动脚本退出后使用，虚拟屏上的控制条随所属脚本退出。

### 3.6 $settings.isEnabled / $settings.setEnabled（Rhino / QuickJS / Node24）

用 `$settings.isEnabled(key)` 同步读取布尔值，用 `$settings.setEnabled(key, value)` 写入。键名必须是非空字符串，值用 `true` 或 `false`。三引擎都接受下表的三种键名，同一行的名称对应同一个内置开关。

| 内置键 | 驼峰别名与 Node 属性 | 高级版原始键 | 用途 |
|---|---|---|---|
| `stable_mode` | `stableMode` | `key_stable_mode` | 稳定模式 |
| `enable_accessibility_service_by_root` | `enableAccessibilityServiceByRoot` | `key_enable_accessibility_service_by_root` | 是否尝试用 Root 启用无障碍服务 |
| `stop_all_on_volume_up` | `stopAllOnVolumeUp` | `key_use_volume_control_running` | 音量上键停止所有脚本 |
| `not_show_console` | `noConsoleOnLaunch` | `key_dont_show_main_activity` | 启动时隐藏日志界面 |
| `foreground_service` | `foregroundService` | `key_foreground_service` | 前台服务 |

方法调用还接受 `notShowConsole` 作为 `not_show_console` 的别名。主程序支持全部五项。独立 APK 支持前四项，读写 `foreground_service` 或其别名会报错。

自定义键按原名保存，区分大小写，未写入时读取为 `false`。同一安装内的脚本跨引擎、跨进程共享这些值，重启后仍可读取。自定义键与宿主私有偏好分开存储，建议在键名前加项目名，避免脚本之间互相覆盖。

```js
// 三引擎通用。只写入示例项目自己的开关。
$settings.setEnabled('demo.showHints', true);
console.log($settings.isEnabled('demo.showHints')); // true
console.log($settings.isEnabled('stop_all_on_volume_up'));
```

`stayAwake` 和 `stay_awake` 是两个独立的自定义键。写入任一键只保存脚本偏好，不会唤醒屏幕、保持常亮或授予系统权限。遇到旧版“未知的设置项”错误时，请检查运行脚本的宿主版本或独立 APK 的运行时模板。

Node 的 `require('settings')` 提供同样的两个方法。方法不可枚举，`Object.keys(settings)` 仍只列出表中的五个驼峰属性。通过属性的 `.value` 访问内置开关，自定义键用方法读写。

```js
"nodejs";
const settings = require('settings');
console.log(settings.stopAllOnVolumeUp.value);
console.log(settings.isEnabled('demo.showHints'));
```

## 4. 无障碍、选择器与触控
```js
// Node：查询是 Promise，节点动作是同步 boolean
const { accessibility, select } = require('accessibility');
await accessibility.enableService({timeout: 60000});   // 需要系统设置授权
const node = await select({text: '登录', className: /Button$/}).firstOrNull();
if (node) console.log(node.bounds, node.click(), node.setText('测试'));
await accessibility.click(100, 200);
await accessibility.swipe(100, 800, 100, 200, 300);
```
- Node 选择器：`select(spec).firstOrNull()/findFirst({timeout,maxRetries})/all()` 返回 Promise；`findOnce()/findOne()/waitFor()` 同步并阻塞事件循环。`where(fn)`、`from(parent)`、`atMost(n)`、`atLeast(n)` 可用；节点属性包括 `text/desc/id/className/packageName/bounds/boundsInParent/drawingOrder/clickable/enabled/scrollable/editable/checkable/checked/focusable/focused/selected/longClickable/visibleToUser/password/depth/indexInParent/childCount/path`，遍历用 `parent()/children()/child(i)/findByText(t)/find(selector)/findOne(selector)`。动作除 `click/longClick/setText/scrollForward/scrollBackward` 外，还支持 `clickCenter/copy/cut/paste/select/collapse/expand/dismiss/show/scrollUp/scrollDown/scrollLeft/scrollRight/contextClick/focus/clearFocus/accessibilityFocus/clearAccessibilityFocus/setSelection/scrollTo/setProgress`；完整三引擎映射见 `docs/guides/Node24控件选择器API.md`。
- Rhino/QuickJS 是传统同步选择器：`selector().text('登录').findOne(2000).click()`；`auto.waitFor()` 等待无障碍。QuickJS 也经同一 Java selector 桥，但不要依赖 Node 的 `select()` 形状。
- 触控：Rhino/QuickJS 用 `touch.create({backend:'root'|'adb'|'shizuku'})`，再 `down/move/up/exit`（root 最多 10 指，Shizuku/ADB 单指）。Node **没有** `touch`；用 `accessibility.gesture`，或仅 root 的 `root_automator`（`adb/Shizuku` 未接入，`touchDown/Move/Up` 近似 swipe）。
- 权限：无障碍服务需在系统设置开启，Node 的 `enableService` 只负责引导/轮询，不能绕过用户授权；坐标手势、节点点击和截图都要求无障碍可用，`takeScreenshot` 受系统频率/`FLAG_SECURE` 限制。

### 4.1 dev-1294：Node 快照完整性、分页与跨布局身份

`require('accessibility')` 新增（Node 专有；Rhino/QuickJS 无同形接口）：

- `accessibility.snapshotInfo()` → `{nodes, complete, truncated, firstMissingPath, generation}`；`complete=false` 时用 `firstMissingPath` 定位首个缺失节点。
- `accessibility.treePage(limit[, cursor][, {signal}])` → `{nodes, complete, truncated, snapshotComplete, firstMissingPath, generation, seen, cursor}`；`complete=true` 时 `cursor=null`。
- `select(spec).findPage(limit[, cursor][, {signal}])` → 同字段查询分页（另带 `offset`）；把上一页 `cursor` 原样传回续页，树/查询变化时报“游标已过期”，`signal.aborted` 时抛“已取消”。
- 节点身份：`node.token`、`node.generation`、`node.isStale()`；插入/删除/列表复用后同一 path 换成别的节点时 `isStale()=true`，动作返回 `false`，不做坐标兜底。`algorithm("BFS")` 只在完整快照上按真实层序执行。
- 宿主单次预算仍未变（约 200KiB JSON / 500 节点 / 5s / 5000 访问），截断时只如实报告且不返回被截断节点；服务端 cursor 分页未实现。

示例：

```js
const { accessibility, select } = require('accessibility');
(async () => {
  const info = accessibility.snapshotInfo();
  console.log(info.complete, info.nodes, info.firstMissingPath, info.generation);
  let page = accessibility.treePage(50);
  while (page.cursor) page = accessibility.treePage(50, page.cursor);   // 续页
  const node = await select({ text: '确定' }).firstOrNull();
  if (node && !node.isStale()) node.click();                            // click 同步返回 boolean
})().catch(console.error);
```

## 5. 截图、images、OCR 与 YOLO
从 dev-1807 起，三引擎的同步 `images.captureScreen()` 默认取最新可用帧，静态画面可以复用。普通录屏可用 `images.captureScreen({fresh:true,timeout:200})` 等待下一帧，已有可用帧时超时仍可能复用；请用预期像素变化验证操作结果。Node 的异步 `media_projection` 接口不变。

```js
// Rhino / QuickJS：同步
if (!requestScreenCapture()) throw new Error('未授权');
const frame = captureScreen();
const p = images.findImage(frame, images.read('tpl.png'), {threshold: 0.9});
const ocr = $ocr.create({backend: 'mlkit'});
const blocks = ocr.detect(frame, {max: 1000}); ocr.release();
const det = yolo.load({model: '/sdcard/model.onnx', labels: ['a']});
const boxes = det.detect(frame, {confidence: 0.25, nms: 0.45});
frame.recycle();

// Node：截图和 OCR 的创建/识别是 Promise；image 有异步版和 *Sync 版
const { requestScreenCapture } = require('media_projection');
const { readImage, findImage } = require('image');
const { createOCR } = require('ocr');
const cap = await requestScreenCapture();
const img = await cap.nextImage();
const tpl = await readImage('./tpl.png');
const hit = await findImage(img, tpl, {threshold: 0.9});
const session = await createOCR({backend: 'mlkit'});
const blocks2 = await session.detect(img); session.release();
img.recycle(); tpl.recycle(); cap.stop();
```
- Node `media_projection` 一次 job 只能成功建立一次投影会话（`Session.mUsed` 对齐）；拒绝/超时可重试，`stop()` 后 `nextImage()` 会 reject。`accessibility.takeScreenshot({maxWidth,maxHeight})` 是另一条无障碍截图路径，不占用录屏会话。
- Node `Image` 是句柄：`id/width/height/pixel()/recycle()/close()/isRecycled()`；回收后访问抛错，重复回收返回 true。`findImageSync`/`findColorSync` 等同步版会阻塞，优先用异步版。`readImage`/`writeImage` 相对路径按脚本目录，`files` 相对路径按工程工作目录。
- OCR：Node `createOCR`/`detect` 是 Promise，`release()` 是同步 boolean；Rhino/QuickJS 的 `$ocr.create`/`detect`/`release` 全部同步。MLKit 是内置离线中文；`ppocr` 参数只在 ppocr 后端生效，PP-OCR 资源受 ABI/打包约束。
- **OCR 后端怎么选（2026-11-22 同帧实测，K40）**：同一帧上 `mlkit` 比 `ppocr` 快 **1.5–2.5x**（quickjs 268 vs 675 ms、rhino 499 vs 764 ms、nodejs 593 vs 880 ms），且返回更多行/字符；但两者**文字粒度不同**（mlkit 行更细），要吃逐行 bbox 的旧逻辑先对拍。`mlkit` 上把输入缩到 0.5 再识别约再省 32%（字符数不降、行数约 86%），`ppocr` 对输入尺寸不敏感（压尺寸收益 <15%）。ROI 裁剪在两个后端都会丢内容，除非目标区域已知。实测细节见 [落地报告](../reports/2026-11-22_架构建议落地_引擎对拍与组件一致性.md)。
- YOLO：当前只支持 `backend:'opencv'`；Node `load({model|modelPath|modelAsset, labels, inputSize, threads})`，Rhino/QuickJS 主要用 `model`（也支持 `asset://`）；`detector.detect(image,{confidence,nms,region})` 返回含 `classId/label/score/bounds`（可选 `keypoints`）的数组。Node 用完 `release()/close()`，Rhino/QuickJS 用 `close()`；Node `yolo` 是同步宿主调用，`region` 会 clamp 到帧内。
- YOLO 示例用 `model: "asset://sample/QuickJS 引擎/YOLO目标检测/DNN/models/yolo26_160.onnx"` 和 `inputSize: 160`。三引擎首次加载示例模型时自动下载并校验 `yolo-sample` 组件，以后可离线复用。首次加载请在脚本工作线程执行，也可先运行「YOLO运行环境测试.js」准备模型，无需录屏授权。自备的 ONNX 文件不会触发下载。
- 权限：MediaProjection 需系统录屏授权（每次会话），无障碍截图需无障碍服务，模型/模板读取需文件权限；不要把“有 API”当成“已拿到授权”。

### 5.1 images.openFrameStream 虚拟屏连续取帧（Rhino / QuickJS / Node.js）

从「在虚拟屏运行」或 MCP 的 `vd_control` → `vdscript` 启动脚本。打开一次流，每次业务采样时读取当前最新画面。可只取一块区域，适合连续预览和区域找色。不申请手机录屏，不切换主屏。原有 `captureScreen()` 和 `takeScreenshot()` 保留原路径。

- Rhino、QuickJS 在脚本工作线程同步调用 `images.openFrameStream({displayId: id})` 和 `stream.read(options)`。避免在 UI 线程等待。
- Node.js 用 `await require('images').openFrameStream({displayId: id})` 和 `await stream.read(options)`。同一流请串行读取，等前一次完成再发下一次。
- `displayId` 可省略，默认用任务绑定的虚拟屏。指定时只能传当前绑定的屏。普通运行或目标失效不会改抓手机主屏。打开失败或传参非法时需处理异常。
- `stream.stats()` 查看本次订阅统计，`stream.close()` 释放订阅，均可同步调用。每张返回的图片用完单独 `recycle()`。关闭流不会关闭虚拟屏。

| `stream.read(options)` 选项 | 含义 |
|---|---|
| `mode` | 支持 `'latest'`，取最新可用画面。两次读取间的中间帧可能跳过 |
| `region` | 默认整屏。按虚拟屏原始像素传 `[x,y,width,height]` 或 `{x,y,width,height}`，宽高为正且区域须在屏内。单次最多 4,194,304 像素，超出时缩小区域。返回图的左上角为区域内 `(0,0)` |
| `after` | 上一次成功消费的 `cursor`。首次读取、区域变化或本地没有副本时省略。游标不跨订阅复用 |
| `compare` | 默认 `'exact'`，有对应游标时精确核对区域像素。`'off'` 关闭跨帧游标比较，仍识别相同来源序号。每次都要独立图片时省略 `after` |
| `waitMs` | 等待预算，整数 0 到 5000，默认 1500 毫秒。传 0 不调度新复制 |
| `maxAgeMs` | 可选非负整数，限制可接受的观测年龄。超龄画面不当新图返回 |

| `status` | 如何处理 |
|---|---|
| `frame` | `image` 与 `meta` 来自同一次取样。处理成功后保存结果、`cursor` 和 `ref`，在 `finally` 中回收图片 |
| `unchanged` | 无新图片。仅在本地仍有结果且 `ref` 相同时沿用，更新游标并保留原图时间。否则清空游标，下次完整读取 |
| `noFrame` / `timeout` | 暂无可用帧或等待超时。跳过这次预览，不能判断为静止 |
| `reset` | 来源或显示实例变化。清空旧游标和结果，复核当前屏后再读 |
| `unavailable` / `error` | 来源不可用或读取失败。检查返回原因，不能用旧图代替本次结果 |

`meta` 包含屏号 `displayId`、来源 `source`、世代 `epoch`、观测编号 `sampleId`、区域 `region` 和变化状态 `changed`（`true`、`false` 或 `'unknown'`）。`observedUptimeMs` 记录此次获取缓冲或完成复制的单调时间，`contentObservedUptimeMs` 保留已复用内容的原始观测时间。缓存淘汰后可能再次返回完整图片。

后台读帧可以在像素完全一致时复用只读传输缓冲，包括 `compare:'off'`。每次 `frame` 都给脚本独立持有的图片，按原方式回收。`stats().transportHits` 统计传图时省去重复副本的次数，`transportCompareMs` 记录为复用传输缓冲单独进行的比对耗时。游标比对耗时记在 `compareMs`，同一次比对只计一处。

小窗、收为图标及画中画可能要先执行 PixelCopy 才能确认像素相同。`unchanged` 不保证底层没有发生复制。用 `stats()` 对比 `requests`、`copies`、`unchanged`、`pixelBytes` 和 `copiedBytes`。图片句柄、复制完成时间或两次读取同一内容都不能证明点击已经生效，正式操作仍需独立回读预期变化。

下面两个示例分别读取虚拟屏左上角 64×64 像素区域两次。每次收到新图时保留左上角的像素值，不长期持有图片。

```js
// Rhino / QuickJS
(function () {
    var s = images.openFrameStream({});
    var last = null;
    try {
        for (var i = 0; i < 2; i++) {
            var opts = {region: [0, 0, 64, 64], compare: 'exact'};
            if (last) opts.after = last.cursor;
            var r = s.read(opts);
            if (r.status === 'frame') {
                try {
                    last = {pixel: images.pixel(r.image, 0, 0), ref: r.ref, cursor: r.cursor};
                } finally { r.image.recycle(); }
            } else if (r.status === 'unchanged' && last && last.ref === r.ref) {
                last.cursor = r.cursor;
            } else {
                last = null;
            }
            console.log(r.status, last && last.pixel);
        }
        console.log(s.stats());
    } finally { s.close(); }
})();
```

```js
"nodejs";
(async () => {
    const api = require('images');
    const s = await api.openFrameStream({});
    let last;
    try {
        for (let i = 0; i < 2; i++) {
            const r = await s.read({region: [0, 0, 64, 64], after: last?.cursor, compare: 'exact'});
            if (r.status === 'frame') {
                try {
                    last = {pixel: api.pixel(r.image, 0, 0), ref: r.ref, cursor: r.cursor};
                } finally { r.image.recycle(); }
            } else if (r.status === 'unchanged' && last && last.ref === r.ref) {
                last.cursor = r.cursor;
            } else {
                last = undefined;
            }
            console.log(r.status, last?.pixel);
        }
        console.log(s.stats());
    } finally { s.close(); }
})().catch(console.error);
```

### 5.2 Node.js 虚拟屏独立截图和像素读回（dev-1885）

`require('images').captureIndependent({waitMs, intent})` 每次向当前任务绑定的小窗或画中画单独请求 PixelCopy。只在脚本已绑定虚拟屏时可用，不接受屏号。请在输入操作提交完成后再请求。默认预算 1500 ms，可指定 1–5000 的整数。超时结果作废，底层复制结束前不复用工作位图。同步宿主桥调用可能占用 Node 线程，预算用于拒绝迟到结果。单帧原始图上限 16 MiB，超过限制不缩图。

- 成功返回 `{status: 'frame', image, meta}`。核对 `requestId / displayId / epoch / source / width / height`，以及 `independent === true`、`cached === false`、`transport === 'raw'`。来源是 `PIXEL_COPY_FLOATING` 或 `PIXEL_COPY_PIP`。每张图有独立句柄，用完 `recycle()`。
- `observedAt` 采用 `uptimeMillis`，表示本次复制成功回调的时间。静止时两次观测像素可以一样。必须用业务状态、文字或预期像素核验操作，不能用复制完成、帧号变化、流式预览或时钟先后替代。原图与 JPEG 解码图可能存在颜色差异，切换正式识别前须复验阈值和拒识。
- `noFrame / timeout / busy / reset / cancelled / unsupported` 带 `reason`，不交付图像。后台 ImageReader 缺少同一时基的生产端证据时返回 `VD_INDEPENDENT_FENCE_UNAVAILABLE`。遇到切屏、旋转、世代失效、归属不明或取消，放弃本次判断。不会自动改抓主屏或缓存。
- `require('image').readPixelsInto(image, buffer, {region})` 同步写入调用方的 Node Buffer，返回尺寸、字节数和布局。可省略选项读整图，或传 `region: [x, y, width, height]`。BGRA8、little-endian，按行连续，无补齐，每像素 4 字节。读取成功后 Buffer 归脚本所有。出错时丢弃本次缓冲内容。Android 11+ 尝试进程内匿名内存文件，每个任务同时只借出一份，正常、短读和异常均归还。旧系统或设备不支持时抛出 `PIXEL_SHARED_UNAVAILABLE`，可显式选择对同一图片调用原 `exportPixelsSync` 并完整读取。
- 显式开启 `const t = images.startCaptureTrace({capacity: 2048})`，容量按事件计，范围 1–4096，默认 512。可给截图传 `intent` 为 `cycle/check/hand/full`。旧文件路径用 `t.measureRead(descriptor, () => readFileCompletely(descriptor))` 计同步读取。手动回退前可用 `t.markFallback(code)` 标记下一次尝试。最后调用 `t.stop({includeSamples:true})`，查看抓图和导出尝试次数、失败、丢弃、分组耗时、慢请求及明细。统计按保留样本计算，host 的 Ns 字段为纳秒时长，Node 汇总为毫秒，重叠区间不可相加。未启用时不记录样本。

下面的函数只读取像素。expected 是调用方在动作前已确认的虚拟屏绑定和来源世代。要更换目标时先终止当前判断，再重新建立绑定。

```js
"nodejs";
const images = require("images"), image = require("image");
async function readBoundPixels(expected, waitMs) {
    if (typeof images.captureIndependent !== "function" ||
        typeof image.readPixelsInto !== "function") return null;
    const r = await images.captureIndependent({waitMs, intent: "check"});
    if (r.status !== "frame") return null;
    try {
        const m = r.meta;
        if (!expected || !m || m.displayId !== expected.displayId ||
            m.epoch !== expected.epoch || m.source !== expected.source ||
            m.width !== expected.width || m.height !== expected.height ||
            m.cached !== false || m.independent !== true || m.transport !== "raw") return null;
        const pixels = Buffer.alloc(m.width * m.height * 4);
        const d = image.readPixelsInto(r.image, pixels);
        if (d.bytes !== pixels.length || d.formatDetail !== "BGRA8" ||
            d.rowStride !== m.width * 4 || d.pixelStride !== 4) return null;
        return {meta: m, pixels};
    } finally { r.image.recycle(); }
}
```

## 6. UI、浮窗、Node Java 桥、资源与 recreate
### 6.1 Rhino / QuickJS 传统 UI
```js
"ui";
ui.layout('<vertical><button id="ok" text="OK"/></vertical>');
ui.run(() => ui.ok.setText('done'));         // Rhino/QuickJS：切 Android UI 线程
ui.post(() => ui.run(() => { /* 更新控件 */ }), 100);
var w = floaty.window('<frame><text id="t" text="浮窗"/></frame>');
w.setPosition(100, 300); w.setSize(400, 200); w.close();
```
- Rhino 可直接用 E4X XML 字面量；QuickJS 必须传 XML 字符串。`ui.registerWidget` 可注册自定义控件；`floaty.rawWindow` 返回原始 View 浮窗。`ui.run` 在 Rhino/QuickJS 会阻塞等待 UI 线程。Rhino 的 `ui.post` 投递到 UI 线程；QuickJS 的 `ui.post` 延后在脚本线程执行，需切 UI 时在回调内用 ui.run。浮窗需要悬浮窗权限（`floaty.checkPermission/requestPermission`），普通 `ui` Activity 不需要。

文字控件支持 `view.attr('textColor', value)` / `view.attr('color', value)` 及 `textColorHint`，读取为当前 `#AARRGGBB`。颜色支持十六进制、整数、`@color/name` 和 `@android:color/name`；Node 的原生 View 使用同一颜色处理。QuickJS 在 `ui.run` 内先设置再读取会立即看到新值；获取普通界面控件用 `ui.layout` / `ui.findView`；dev-1294 起 QuickJS 公开 `ui.inflate(xml, parent?, attachToParent?)`（宿主实现见 `QuickJsHostBridge` 的 `uiInflate`），返回真实 View 的 Java 代理，非法 XML/父容器会给出可读错误；`$ui.inflate` 仍是未暴露的 C++ 白名单入口。Node 的 `ui.inflate` 是另一入口，仍只接受 XML 字符串。

### 6.2 Node `ui.Activity`
```js
"ui";
"nodejs";
require('rhino').install();
const ui = require('ui');

class Main extends ui.Activity {
  get layoutXml() { return '<vertical><button id="btn" text="点我"/></vertical>'; }
  onContentViewSet(view) {
    this.btn = view.binding.btn;
    this.btn.setOnClickListener(() => console.log('clicked'));
  }
}
ui.setMainActivity(Main);
```
- Node 还提供 `ui.R`、`ui.loadAndroidResources()`（Promise）、`ui.inflate(xml,parent,attach)`、`ui.inflateBatch(layoutIdOrXml,count,parent)`、`ui.afterFirstFrame(cb)`、`ui.imageLoader`、`ui.close()`、`ui.currentActivity()`。
- `ui.run(fn)` 在 **Node 线程立即执行**，`ui.post` 用 Node `setTimeout` 调度，二者都不会把回调迁到 Android 主线程；`ui.isUiThread()` 通过 `Looper` 真实判断，Node 通常为 `false`。View 操作由宿主切线程，不能因为 `ui.run` 返回就直接改 View。Node UI 优先真实 Activity，失败回退 overlay，回退才需要悬浮窗权限；Node UI 在独立进程/槽运行，不能假设与主进程共享静态 Java 状态。

### 6.3 Node `ctx.loadResources` 与 `recreate`
```js
const path = require('path');
const ctx = $autojs.androidContext;
ctx.loadResources(path.join(__dirname, 'build/resources.ap_')); // 同步 Java 方法
const ui = require('ui');
ui.setMainActivity(Main);          // 资源已加载，自动走原生 Activity
// 当前 Activity 内：
this.recreate();                   // 仅 Node ui.Activity；重新 inflate
```
- `$autojs.androidContext` 是每个 Node job 独立的 `ScriptResourceContext`；`loadResources(String)` 支持 `.ap_`/`.apk`，相对路径按项目目录解析。加载失败保留旧表，同包名重载替换旧表，空路径/非 ZIP/无资源表会抛错。
- `ui.loadAndroidResources()` 是旧入口，仍挂载到同一资源 Context；`ctx.loadResources()` 成功后 `ui.setMainActivity` 自动选择真实 Activity，不必再调一次。`Activity.recreate()` 只在当前 Activity 已显示、未关闭时可用，编译 `layoutId` 已支持重建，不要求非空 `layoutXml`；旧 Activity 的 View/资源引用不能当成新 Activity 的。

### 6.4 Node 浮窗与 Java 桥
```js
const fw = require('floating_window');
if (!fw.canDrawOverlays()) {
  fw.manageDrawOverlays();
  throw new Error('请在系统设置授权悬浮窗后重新运行');
}
const w = fw.createWindow({initialPosition: {x: 100, y: 200}, touchable: true});
w.setViewFromXml('<vertical><text id="t" text="Node"/></vertical>');
w.show(); w.setPosition(120, 260); w.setSize(400, 200); w.close();

// $java.setThreadMode(javaObject, 'io')  // current|io|compute|ui|ui-sync
await $java.defineClass(class MyView extends android.view.View {
  onDraw(canvas) { super.onDraw(canvas); }
  onClick(v) { }
}, {packageName: 'org.example', implements: [android.view.View.OnClickListener]});
```
- Node 浮窗方法包括 `show/hide/close/setText/setPosition/getPosition/setSize/getSize/setViewFromXml/reload/enableDrag/addFlags/removeFlags/on('touch'|'drag'|'click')`。优先用 XML；真实 View 只能在支持该路径的同进程窗口中挂载，不能跨进程直接传 View。未找到工程 `res/layout` 时会明确报错。`floating_window` 是 Node 模块，Rhino/QuickJS 用 `floaty`，不能互换。
- Node Java 桥：`$java.Packages`/`findClass`/`getClass`/`implement`/`defineClass`/`setThreadMode`/`setDefaultThreadMode`。JS 回调通常用接口代理或具名生成类，任意函数直传受重载/回调通道限制；Java 同步回调不能返回 Promise。
- 权限：`defineClass`/`loadDex` 不会绕过 Android 权限；自定义 View/Activity 仍受宿主进程与主题/资源约束。

## 7. 插件与 Java dex
```js
// Node：普通插件 load 是 Promise；MLKit OCR 官方包名有内置兼容构造器
const plugins = require('plugins');
const ffmpeg = await plugins.load('org.autojs.plugin.ffmpeg');
plugins.list(); plugins.isInstalled('pkg'); plugins.info('pkg'); plugins.launch('pkg');
plugins.unload('pkg'); plugins.unloadAll();

host.runtime.loadDex('/sdcard/x.dex');          // Node，同步 boolean
const loader = host.runtime.getAndroidClassLoader();
```
- Rhino `$plugins.load(pkg)`、QuickJS `$plugins.load(pkg)` 是同步，入口脚本 `module.exports` 的返回值就是 `load()` 结果。Node 普通插件返回 Promise，且要求宿主返回真实 `mainScriptPath` + Java 对象；入口缺失会明确失败。
- 在文件菜单或编程器选择「在虚拟屏运行」，也可以在「虚拟屏 → 运行脚本 → 示例」选择三引擎统一示例「虚拟屏截图与尺寸」。先在虚拟屏打开应用提供画面。未指定目标的普通运行仍使用手机屏幕。
- 有脚本运行时，放大小窗，点顶部三点菜单中的「停止虚拟屏脚本」，按名称、引擎和启动时间选择「停止」。虚拟屏页也能逐条停止。隐藏小窗、收为图标或切换应用均保留任务。结束虚拟屏会停止该屏脚本。
- 最多三块虚拟屏。`vd_control` 用 `vdlist` 查 `phone` 与 `screens`。`vdstart` 指定 `slot`（1～3）新建时默认匹配手机像素尺寸和 DPI，可传 `w/h/dpi` 自定义。已有屏省略尺寸会复用。`vdscript` 传 `slot` 或实时 `displayId` 和脚本路径即可定向运行。用 `vdcompare` 将两到三块有画面的运行屏按顺序采集合成一张 JPEG。对比图坐标经过缩放，点击用各屏实际像素。
- 新建屏可单独开启小窗预览目标 30 帧，底层虚拟屏沿用系统刷新率。先查 `vdlist.refreshRateSupported`，Android 14 及以上可用。`vdstart` 示例为 `{"op":"vdstart","slot":1,"refreshRate":30}`。三窗按槽设置，例如 `{"op":"vdtriple","mode":"show","sizes":[{"slot":2,"refreshRate":30}]}`。沿用手机尺寸可省略宽高和 DPI，三窗自定义尺寸要同时提供 `w/h/dpi`。不传 `refreshRate` 时新屏使用系统默认，现屏保持原配置。调整已有屏需保存任务并手动停止该屏后重建。用 `vdstatus` 查看 `requestedRefreshRate`（0 为默认）与 `refreshRate`（系统报告的 Hz，-1 为不可用）。游戏实际帧率和发热取决于应用与设备。
- 单次检测应用帧率可传 `{"op":"vdfps","slot":1}` 或指定 `displayId`。只读取本服务的活动虚拟屏，按可见任务和图层父子关系核对归属。返回 `appLayerFps`（应用图层实际呈现帧率）、`source`、`package`、`spanMs`、`frameCount`、`frameIntervalP95Ms`，小窗有近期采样时另给 `previewFps`。图层呈现不代表内部逻辑更新。系统不可用、静止、样本不足、多个可见任务或图层不明确时报告失败，不以小窗帧数或刷新率代替。按需调用即可。
- `vd_control` 一键并排三个小窗用 `{"op":"vdtriple","mode":"show"}`。三屏运行同一脚本用 `{"op":"vdtriple","mode":"run","path":"测试/界面对比.js","sizes":[{"slot":2,"w":720,"h":1600,"dpi":320}]}`。未指定尺寸的屏沿用现屏或匹配手机。已有屏尺寸冲突时保留原屏，已有任务的屏不重复启动。顶部 `count` 是成功数，部分失败也请按 `screens[]` 逐屏核对结果。单屏打开并归位用 `vdfloat` 的 `mode=tile`。
- 用 `vdstatus` 获取指定屏状态，`vdfloat` 带 `displayId` 或 `slot` 和 `mode=show` 显示该屏独立小窗，可同时显示三个。收起、缩放和隐藏只作用于所选屏。系统画中画为单实例，与小窗互斥。用 `vdscripts` 列出该屏任务，`vdscriptstop` 传同一次运行的 `displayId` 与 `runId`。收到 `STOPPING` 后再查列表确认，不要用 `vdstop` 停单条。
- 虚拟屏任务中，Rhino 和 QuickJS 用 `$plugins.getDisplayInfo()`，Node 用 `require('plugins').getDisplayInfo()`，同步读取 `{displayId, width, height, dpi}`。宽高以像素为单位。未指定虚拟屏的普通运行返回 `null`，目标已关闭则抛错。
- 插件入口 `module.exports = function (plugin) { ... }` 里用 `plugin.getScriptDisplayInfo()` 读取同一目标。这个方法属于入口参数。插件自己的返回值、`unwrap()` 返回的 Java 对象不会自动增加该方法。虚拟屏运行时，SDK 工厂接收的宿主、插件包 Context 均绑定目标屏。旧 SDK 从这两个 Context 用无参数的 `startActivity` 或单个 Intent 的 `startActivities` 打开本包默认桌面入口时，入口 Activity 可在独立进程运行，无需修改插件。缩放只改变小窗尺寸。最小档保留预览，拖动画面后松手贴边，轻点放大。这些手势不传给应用。放大后拖顶部移动，拖底角缩放。在顶部三点菜单中收为图标，点图标按原大小恢复。独立进程的 Service 可以按[虚拟屏插件协议](虚拟屏插件独立进程.md)声明 `com.jdkshen.aijspro.vd.PROTOCOL=1`，读取目标并请求在该屏打开本包入口。缺少协议且有 Activity 时拒绝绑定，报 `VD_PLUGIN_PROTOCOL_REQUIRED`。旧版纯计算服务仍可绑定。未接入的独立进程、原生库或自行获取的其他 Context 不会自动重定向，只加载可信代码。
- 三引擎的 `plugins.launch(pkg)` 与 `plugins.open(pkg)` 启动已安装 SDK 插件的桌面入口。虚拟屏运行时只向该屏请求启动，无启动页或目标失效则报错。SDK 收到的虚拟屏 Context 仅兼容上文所述的本包入口启动，拒绝其他直接启动、批量启动及 `startIntentSender`，避免误操作主屏。
- `org.autojs.autojspro.plugin.mlkit.ocr` 在三个引擎中都有内置 MLKit 兼容路径（未安装该 APK 时使用内置 OCR）；其它包名仍要求真实安装的插件 APK。不能把“内置别名”当成插件已安装。
- dex：Rhino 暴露 `runtime.loadDex(path)`；QuickJS 示例用 `new dalvik.system.DexClassLoader(...)`；Node 当前实际是 `host.runtime.loadDex(path)`/`getAndroidClassLoader()`。类型声明里写了 `$java.loadDex`，但当前 `prelude.js` 的 `$java` 没有该方法，不能照声明直接调用。动态代码没有额外安全沙箱，只加载可信 dex。

## 8. MCP 与终端入口
- 高频入口的用途、参数、返回值、权限和清理说明见 [API 详解与实践](API_DETAILS.md)。MCP 搜索使用同名 category；搜索结果含 sectionTitles/exampleCount，`read_api_doc` 可传 section 精读“参数”等目录项。完整页返回带 language/code 的 examples 数组；分页时不额外返回整段示例，保留原文 content 分页契约。界面上的语法颜色不写入代码或 MCP 内容。
- MCP 可用 `search_api_docs` 按关键词、引擎、专题和 guide/legacy 搜索本页与同源离线文档，再用 `read_api_doc(id,indexSha256)` 读参数说明及保留缩进的 Markdown 示例。搜索 limit 默认 10、最大 20，用 nextOffset 翻页；读取 maxChars 默认 16000、范围 128..32000，offset/nextOffset 为 UTF-16 字符偏移。索引更新后应重新搜索 ID。两项工具不启动脚本，不执行示例；传统 Rhino 参考不是其它引擎的支持证明。
- 在侧栏开启 **MCP 服务**，按设备页显示的地址和端口连接。日常编写脚本、查 API、读日志可用 `/mcp/core`，需要完整工具列表时使用 `/mcp`（JSON-RPC 2.0，Streamable HTTP）。切换后重新连接并刷新工具列表。
- 默认端口为 8765。通过 USB 连接时可先执行 `adb forward tcp:8765 tcp:8765`，客户端填 `http://127.0.0.1:8765/mcp`。端口被占用时请按设备页修改端口。
- 常用工具：`list_engines`、`get_status`、`list_scripts`/`read_script`、`run_script`、`check_syntax`、`call_engine_api`、`probe_engine_api`、`get_ui_layout`、`capture_screen`、`ui_*`、`app_*`、`workspace_*`、`list_overlays`/`close_overlays`、`terminal_*`、`get_build_tools`。工具名/参数以 `tools/list` 为准，不以本文或截图数量为准；`ui_*`/`capture_screen`/`get_ui_layout` 需要无障碍，截图还受 Android 11+/`FLAG_SECURE` 限制。
- `run_script` 的 `path/file/source` 三选一；要拿结果/日志必须 `wait:true`（建议 `timeoutSeconds` 30–120）。`wait` 超时只表示 `timedOut=true`，任务可能仍在跑，用 `get_execution`/`wait_execution`/`stop_script` 继续。源码入口不落盘；文件/工作区路径限制在手机 MCP 操作目录内。
- 终端与应用内终端复用同一底层，但 MCP 自管任务：`terminal_exec` 立即返回 `jobId`，`terminal_read` 按 `offset/nextOffset` 读合并 stdout/stderr，`terminal_write` 写 stdin（`eof` 关闭），`terminal_stop` 停同进程组，`terminal_list` 查询。默认超时 300s（1..3600），最多 3 个并发，单任务保留约 256Ki 字符；非 PTY，不支持全屏终端程序。
- 终端以应用 UID 运行，不提供 root；`workingDirectory` 限制不是 shell 沙箱。内置只有 D8（JAR/class→DEX，API26+）和 Smali（Smali→DEX）转换入口，**没有**预装 JDK/clang/完整 Android SDK/NDK，不能据此宣称手机端能完整编译 Java/C/C++/APK。
- 安全：MCP 目前免访问令牌，任何能访问该端口的设备都能运行脚本和调用设备工具；只在可信局域网/VPN 使用，不要映射到公网。

## 9. 已知边界与源码依据
**明确边界**
- 不是“高级版全兼容”：类型/契约清单存在大量 `unverified` 记录，不能拿导出数、模块数、工具数当验证数；三引擎同名 API 也不保证参数、异常、线程和资源释放一致。
- Rhino 传统 UI 仍有主进程路径；原“听海播放器”工程未取得，不能宣称全部高级版 UI/播放器场景已等价。Node UI 独立进程/overlay 与 Rhino/QuickJS 的 `ui` 不是同一实现。
- Node 的 `shell` root/adb/Tap、`floaty`、`$java.loadDex`、完整 Pro UI 组件等未实现或仅部分实现；不要把示例中的目标态当现状。
- Node 自动化在主 App 已覆盖，但打包运行时（inrt）和独立打包 APK 的能力面可能不同；Node UI/截图/无障碍需按实际包单独验证。
- Android 11+ 的无障碍截图有频率/页面保护限制；MediaProjection 每次授权只对应一个 job 会话；设备厂商可能额外限制后台启动/悬浮窗。本文未逐项执行 Android 真机回归，类型声明、示例和源码只能证明入口存在。

### 9.1 Node UI 已知问题状态（dev-1297 真机复测，2026-10-31）

下表记录早期版本的 Node.js 界面行为。问题来自 Android 16 上的 dev-1294，复测设备为小米 8，使用 dev-1297。接入新项目时，请用当前引擎验证布局加载、事件回调和资源解析。

| 编号 | 现象 | dev-1294 实测状态 | 依据 |
| --- | --- | --- | --- |
| 6.12 | `ViewGroup.LayoutParams.MATCH_PARENT` 被当类名解析 | ✅ 已修（设备实测） | `LP.MATCH_PARENT` 可直接取（-1）；`new LP(-1,-1)` 与 `new LP(LP.MATCH_PARENT, LP.MATCH_PARENT)` 均可用 |
| 6.10 | `ui.inflate(layoutId)` 找不到布局 | ✅ 真机已验证（MI8 dev-1297） | 数字 id / `ui.R.layout.x` / `{type,name}` / 名字都可用；最小工程 `ui.inflate(R.layout.page_a)` 通过 |
| 6.11 | `ui.inflate()` 返回 NodeUI 包装对象，`getParent()` 恒 null | ✅ 真机已验证（MI8） | 真实 View 句柄；`addView` 后 `getParent()` 身份一致、`childCount` 递增 |
| 6.13 | `setOnClickListener` / `setOnCheckedChangeListener` / `view.on('check')` / `addTextChangedListener` 不回调 | ✅ 真机已验证（MI8 dev-1297） | Activity/绑定路径 click/check/text_change 全部回调；真实 ADB 点击也触发 |
| 2.1 | 输入框无文本变化事件，只能轮询 `getText()` | ✅ 真机已验证（MI8 dev-1297） | `input.setText("abc")` 触发 `on('text_change')`；旧宿主仍轮询兜底 |
| 2.6 | `JsViewPager.initAdapterFromChildren()` 不识别 `<include>` | ✅ 真机已验证（MI8 dev-1297） | 最小工程：`childCount=3`、`adapterCount=3`、`setCurrentItem(1)` 生效 |
| 2.7 | `BottomNavigationView` itemId 与 `ui.R.id` 不一致、监听不回调 | ✅ 真机已验证（MI8 dev-1299） | `menuSize=3`、id 与 `ui.R.id` 同源、itemSelected 回调触发；`setSelectedItemId` 的拆箱 NPE 已修（JS 回调 undefined 按基本类型补默认值） |
| 2.2 | `Handler.postDelayed` 在 `onContentViewSet → _bind` 链里不执行 | ✅ 代码已修（JVM 契约） | 宿主提供主 Looper `postDelayed/removeCallbacks`；JS 侧 `setTimeout` 仍可用 |
| 2.3 / 6.6 | 工程自建 vector drawable 不进编译资源 | ⚠️ 仅可执行诊断 | 未实现 vector 渲染；按提示跑 `tools/build-project-res.ps1` 或改用内置图标 |
| 6.3 | `view.findViewById(id)` 返回包装对象，`setText` 会覆盖包装对象本身 | ⚠️ 待真机确认 | 继续用 `view.binding.<id>`；协议句柄已返回真实 viewId |
| 6.4 | `binding[id]` 是函数但带 `setText/getText/setChecked` | — 行为说明（非缺陷） | 判空用 `if (!w || !w.setText) return;` |
| 6.5 | `TextInputLayout` 文字渲染不出来 | ❌ 未修 | 换 `TextView` 标签 + 原生 `EditText` |

**脚本约束（dev-1295 真机验收前仍按旧策略）**：

- 开关/输入框保留轮询兜底；真机确认 listener 稳定回调后再改事件驱动。
- 多页保留单页滚动兜底；真机确认 `childCount=3` 且切页不叠加后再回到 `JsViewPager + BottomNavigationView`。
- 被 `include` 的页面根不能再是 `ScrollView`，否则外层手势冲突。

**MCP 侧独立待办**（与本表不是同一实现）：`ui_input` 曾把待写入文本混进节点查找条件，代码未改，仍按“待修/待验”记录；见 [听海 Node UI 兼容修复](../reports/2026-10-26_听海NodeUI兼容修复.md)。

> 复测步骤和结果见 [Node UI 事件与视图树修复](../reports/2026-10-31_NodeUI事件与视图树修复dev-1297.md)。

**源码依据**
- 引擎选择：`modules/engine/src/main/java/com/stardust/autojs/script/JavaScriptSource.java`（指令与优先级）；`Node24JavaScriptEngine.java`（60s/10min、feature 推断）。
- Node prelude/模块表：`modules/engine/src/main/assets/node24/prelude.js`（模块系统 704–747、builtin 6434–6462、require 补丁 6775–6792、Java 桥 754–858、engines/threads 1215–1738、shell 5937–6065、yolo 6132–6414）。
- Node UI/资源：`node24/ui.js`（Activity 1190–1258、资源 1573–1605、导出 2017–2049）；`ScriptResourceContext.java`；`NodeUiHost.java`；`docs/reports/2026-10-25_Node资源Context与UI进程隔离.md`。
- Node 自动化：`node24/modules/accessibility_extra.js`（选择器 934–1061、导出 1130–1144）；`docs/guides/Node24基础自动化API.md`、`docs/guides/Node24控件选择器API.md`。
- Node 图像/OCR/YOLO：`node24/prelude.js`（image 2520–4036、accessibility 4472–4496、projection 4502–4665）；`node24/modules/ocr.js`；`node24/modules/floating_window.js`；`node24/modules/plugins.js`。
- 三引擎公共层：`modules/common-api.js`、`common-lang.js`、`__http__.js`、`__threads__.js`、`__events__.js`、`__engines__.js`、`__images__.js`、`__ocr__.js`、`__yolo__.js`、`__touch__.js`、`__selector__.js`、`__ui__.js`。
- MCP：`apps/app/src/main/assets/mcp/AIjs-MCP-Guide.md`、`docs/guides/MCP连接指南.md`、`docs/reports/2026-10-25_MCP手机终端与编译入口.md`。
- 类型声明（仅作对照，不等于运行时实现）：`@autojs/types-pro9` 的 `libautojs9.d.ts`；
  旧副本 `flutter-payload-base/assets/flutter_assets/assets/project_templates/…` 已于 2026-11-06 清理（新 Flutter 管线不消费该目录，需要时从上游包取）。

**未确认/未验证项**
- QuickJS 的 HTTP/continuation 细节、部分高级模块的 Promise/回调差异未逐项实测；本文只写能从当前源码确认的形状。
- Node 的 `$java.loadDex` 只存在于类型声明，运行时请用 `host.runtime.loadDex`，等待后续版本是否补齐。
- Rhino/QuickJS 的 `threads`/`shell` 在 inrt/独立打包 APK 中的行为未逐项验证；Node `ui.Activity` 的完整 Pro 控件/自定义 View/多窗口/系统栏等价性也未全部验收。

## Shizuku 三引擎与内置命令

需要运行中的Shizuku/Sui，并为当前实际包名授权。独立APK是单独应用，不能继承主App授权。主进程、脚本进程和Node池各自通过官方多进程接口取得Binder；`isAvailable()`表示连接，不能替代权限检查。

| 接口 | 参数 / 返回 |
| --- | --- |
| `shizuku.isAvailable()` | boolean；是否已连接。在工作线程首次调用可短暂等待连接，主线程不等待 |
| `shizuku.hasPermission()` | boolean；当前进程是否可使用授权后端 |
| `shizuku.getState()` | `{sdkSupported,binderAlive,permissionGranted,backendUid,serverVersion,processName,lastError}`；未知为null，backendUid通常2000或0，serverVersion是协议版本 |
| `shizuku.requestPermission(timeout?)` | 超时毫秒，默认60000，范围1000..120000；Node返回Promise<boolean>，Rhino/QuickJS脚本线程返回boolean；主线程不阻塞等待授权 |
| `shizuku.shell(command, options?)` | command字符串；timeout毫秒默认10000、范围1..3600000；maxOutput每条stdout/stderr上限字节默认1048576、范围0..16777216 |
| 命令结果 | `{code,result,error}`；非零命令仍保留stdout；超时code=-1且error包含timeout。Node返回Promise，Rhino/QuickJS同步 |

```js
// Rhino / QuickJS：在普通脚本线程运行
if (shizuku.isAvailable() && shizuku.hasPermission()) {
  const result = shizuku.shell('id', {timeout:5000,maxOutput:4096});
  console.log(result.code, result.result, result.error);
}
```

```js
// Node：全局对象与require模块是同一对象
const shizuku = require('shizuku');
shizuku.shell('printf ok; exit 7').then(function(result) {
  console.log(result.code, result.result); // 7 / ok
});
```

`shell(command,{shizuku:true,...})`在Rhino/QuickJS可用；Node为`require('shell').exec(command,{shizuku:true,...})`。Node使用后台Java桥，脚本结束时中断并回收所属命令。普通命令和Shizuku任务分别保留原权限含义，不自动提权。

App终端与MCP共用任务底层，支持app/shizuku后端选择。MCP：`terminal_exec({command:'id',backend:'shizuku'})`或`shell_rish`均返回jobId，使用terminal_read/write/stop管理，非同步code/result/error。app后端另有内置函数：

```sh
rish -c 'id'
rish "id"
i "/storage/emulated/0/Download/有 空格.apk"
i base.apk split_config.apk
```

`rish`为命令模式兼容入口，读取已安装APK代码，通过同UID本地通道管理远端命令；不含官方PTY、不解压外置DEX、不内置ADB、不自动启动Shizuku。`i`支持私有APK和split，通过会话流式写入；默认-r及应用所在用户，-g/--user须显式传入。仅在App终端/MCP app后端自动提供这两个函数，不能假设Node原生child_process或普通脚本shell已有这些终端函数。

Android 17及以上使用兼容引导：由已授权Shizuku启动只读APK中的执行进程，直接创建执行类，避开系统创建Application的兼容问题。受权限保护的Provider用一次性令牌交接Binder并核对后端UID；命令继续使用原有文件描述符和所有者Binder，停止或所有者死亡时清理所属进程组。此路径由终端、MCP、三引擎共用，不改变上述调用写法，不新增TCP端口，不自动降级为普通应用身份。

停止/超时只处理该命令的远端进程组；命令自行setsid脱离组的守护进程不在保证内。普通4KB手机的验证不能替代真实16KB内核或其他系统版本的验收。

## 多点找色：批量结果与低开销调用

三个引擎的同步 `images` 模块提供以下接口，坐标、颜色容差和回收规则沿用各引擎已有找色接口。

| API | 结果 |
| --- | --- |
| `images.findMultiColorsAll(img, firstColor, paths, options?)` | 按从上到下、从左到右排序的点数组，未找到为 `[]` |
| `images.findMultiColorsAllPacked(img, firstColor, paths, options?)` | 同样结果的扁平数组 `[x0,y0,x1,y1,...]`，减少大量点对象开销 |

`paths` 为 `[[dx,dy,color], ...]`；允许负偏移，偏移点可以超出搜索区域，但必须在图片内。空数组表示只匹配首色。`options.region` 是 `[x,y,width,height]`，`threshold` 为各 RGB 通道最大误差（默认 4，忽略 alpha），`max` 默认 20000，范围 1～1000000，达到上限停止扫描。返回的是首色基点，内部选择筛选色不会改变输出坐标。旧的首个结果 API 返回点或 `null`，仍可直接使用。

```js
// Rhino/QuickJS 已有全局 images；Node 可 const images = require('images');
var points = images.findMultiColorsAll(img, '#112233', [
  [-2, 0, '#445566'], [0, 3, '#778899']
], {region: [10, 20, 100, 80], threshold: 4, max: 100});
var flat = images.findMultiColorsAllPacked(img, '#112233', [], {max: 100});
```

优先缩小 region、只取所需 max，并复用一次截图做多次分析；用完图片在 finally 中 recycle。原生批量扫描减少逐像素 JNI 开销，实际耗时仍包含截图、Bitmap 复制与引擎桥接。Node 原有 `require('image')` 提供异步同名 API 与 `*Sync` 同步变体，不能把 Promise 当点数组。

## MCP 精简目录、节点读取与文档编辑

这些是 App 的 MCP 工具，不是三引擎脚本函数。标准 `tools/list` 默认仍返回全量工具和完整 schema；显式传 `params:{detail:"summary",category:"device"}` 可只读分类短目录，调用前用 `tool_schema({tool:"get_ui_layout"})` 取真实参数。summary 的空 object schema 仅用于发现，不能代替参数说明。aliasOf 标记别名，sinceBuild 未知时为 null，get_status.toolCatalog 同时统计 canonical 与别名。

`get_ui_layout({maxNodes:100,attrs:["class","text","content-desc","bounds"]})` 默认只输出紧凑 nodes，完整结果在 structuredContent，text 是简短摘要。旧客户端可以传 `includeXml:true,fullAttributes:true` 恢复 XML、完整属性与 JSON text。classes 数组使用完整类名，保留祖先且用 classMatch 区分；scannedNodeCount 表示过滤前读取量。省略的属性不是 false；truncated=true 时不能推断已读完整树。attrs 只筛选 nodes，XML 保持完整。

`file_edit_text/file_write_bytes` 对已存在的目标保持原路径，版本检查与提交共用目标锁。新产出仍默认归置，可传 organize:false 禁用。成功的 resolvedPath 及失败的 error.details.resolvedPath/organized 可用于确认实际写入位置。terminal_exec 新增 waitMillis=0..10000，默认0兼容旧行为；短等候返回已有输出与 processActive，后续从 nextOffset 调 terminal_read。是否成功仍看任务终态与 exitCode。

录屏授权弹窗由用户手动确认；引擎不再自动点击、轮询点击或使用固定坐标确认。取消后可再次请求，普通脚本点击 API 保留。

## 文件组件管理（MCP）

以下工具管理 OCR、APK 打包模板等文件形态组件；它们不属于脚本全局 API，也不是逆向工具链的 `apk_component_*`。先 `tools/list` 读取当前版本实际 schema。

| 工具 | 参数与完成条件 |
| --- | --- |
| `file_component_list` | `{}`，只读；返回 active、各版本及跨进程下载状态，包括首次失败尚无目录的组件 |
| `file_component_auto_status` | `{id}`，只读，不触发下载；读取 state、stage、进度、code/error/hint、重试时间和 ownerPid |
| `file_component_install` | `{path,id?,replaceExisting?,background?,timeoutSeconds?}`；path 必须在 MCP 操作目录内，默认后台，返回 jobId 后轮询 `apk_job_status`，终态后读完 `apk_job_result` |
| `file_component_download` | `{id,retry?}`；从配置目录源下载，返回当前状态；轮询 auto_status 到 ready 或 failed，返回本身不表示安装成功；retry=true 显式修复或重试终态失败 |
| `file_component_deactivate` | `{id}`，取消激活且清除旧 ready；不终止其它脚本；已加载 native 需结束相应进程后才能释放 |
| `file_component_remove` | `{id}`，同步删除本机版本文件和身份确认的下载缓存；成功须 `installed=false`，返回 `removedVersions/removedBytes/cacheRetainedCount/warnings`。不删除源 ZIP、脚本和工程；占用返回 `COMPONENT_IN_USE`，下载或安装冲突返回 `COMPONENT_BUSY`，不可把失败当已删除 |

```json
{"name":"file_component_download","arguments":{"id":"ocr"}}
{"name":"file_component_auto_status","arguments":{"id":"ocr"}}
{"name":"file_component_list","arguments":{}}
```

安装校验清单、包和文件摘要后原子激活；失败保留旧版。取消后台安装用 `apk_job_cancel`，提交前响应取消，提交后以真实安装结果为准。共享进程寿命锁会阻止回收仍在使用的版本；停用不会强行卸载已加载的库。终态错误需要读取原因再显式重试，不应无限轮询触发下载。编译器工具链仍使用下面的 `aijs-toolchain`，不要把 jdk17/python3 等任意名称传给 `apk_component_install`。

组件页的“停用”保留本机文件，“删除”需要确认后才释放组件载荷；内建 D8、Smali、apksig 属于主 APK，不提供单独删除。删除可选 MCP 工具使用 `apk_component_remove {component}`，组件 ID 先从 `apk_component_status` 获取；APK 工具任务、终端命令或常驻分析会话未结束时会拒绝删除。文件组件保护采用跨进程全局租约，任意文件组件已加载也可能要求先重启应用。身份不明的下载断点会保留并通过 warnings 说明；锁文件和少量管理状态保留，供跨进程安全复装。系统 DEX 优化缓存交由系统管理。

## C/C++ 可选编译组件（终端/MCP）

此接口属于 App 终端和 MCP app 后端，不是三引擎脚本全局函数。主 APK 只提供管理入口，编译器、链接器、头文件和标准库通过组件 ZIP 按需下载；没有使用需求时不下载。当前组件只支持 ARM64 Android9/API28+ 主机，生成 Android API26+ ARM64 的可执行文件、`.so` 和静态库。C++ 默认静态链接 libc++，不需要额外配置 libc++_shared.so 搜索路径。

| 命令/接口 | 含义 |
| --- | --- |
| `aijs-toolchain status` | 查询组件安装状态，不运行编译器 |
| `aijs-toolchain install cpp` | dev-1307+默认公网加速下载，网络失败尝试备用加速源和GitHub直连；不需要与开发电脑同一局域网 |
| `aijs-toolchain install cpp --manifest URL` | 显式使用公网、LAN或自托管清单，不自动替换用户指定源；验证ZIP后切换版本，失败保留旧版本 |
| `aijs-toolchain path` | 激活组件所在私有目录，未安装时为空 |
| `aijs-toolchain remove cpp` | 取消激活并删除组件；先结束使用它的编译任务，项目目录独立保存 |
| `get_build_tools` | MCP 返回 PATH 工具和 optionalComponents 状态；found 不等于已经通过试编译 |

```sh
aijs-toolchain install cpp
# dev-1306也可显式使用公网地址：
# aijs-toolchain install cpp --manifest https://gh-proxy.org/https://github.com/Jdkshen/ai.js-pro/releases/download/toolchains-cpp-r29-v1/cpp-arm64-v1.json
mkdir -p "$HOME/cpp-work"
cd "$HOME/cpp-work"
printf '#include <stdio.h>\nint main(){puts("Hello C");return 0;}\n' > main.c
clang main.c -O2 -o hello
./hello
# C++：clang++ main.cpp -std=c++17 -O2 -o hello-cxx
# .so：clang -shared -fPIC main.c -Wl,-z,max-page-size=16384 -o libdemo.so
```

MCP 通过 `terminal_exec({backend:'app',command:'aijs-toolchain ...',timeoutSeconds:1800})` 创建异步任务，再用 terminal_read/write/stop；processActive=false 且 status=SUCCEEDED/exitCode=0 才表示任务完成。get_build_tools.optionalComponents的installCommand/publicManifests提供默认命令和公网地址。公网加速清单为`https://gh-proxy.org/https://github.com/Jdkshen/ai.js-pro/releases/download/toolchains-cpp-r29-v1/cpp-arm64-v1.json`，直连为`https://github.com/Jdkshen/ai.js-pro/releases/download/toolchains-cpp-r29-v1/cpp-arm64-v1.json`。备用加速清单为`https://gh-proxy.com/https://github.com/Jdkshen/ai.js-pro/releases/download/toolchains-cpp-r29-v1/cpp-arm64-v1.json`。使用局域网时，将 `--manifest` 设为本机可访问的组件清单地址。

安装后新命令自动配置 PATH/CC/CXX，同一任务的 install 成功后也刷新 PATH。编译无需 Shizuku，产物放 `$HOME` 等应用私有目录；共享存储通常不能执行 ELF。组件位于 no_backup 目录，不包含项目源码，也不进入主 APK/系统备份。

未包含完整 Android APK 工程构建、JDK/Gradle、CMake/Ninja、其他 ABI 和调试器。当前 target28 应用的实测不能代替 target29+ 私有目录执行限制的适配；入口检测到不支持时报告原因。来源、版本、下载大小及摘要以具体组件清单为准。
