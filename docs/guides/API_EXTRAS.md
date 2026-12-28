# 日志、脚本控制与回调

## [Rhino,QuickJS,Node.js] 日志控件 setLogFilter / getLogFilter

在同一页面放两份日志，例如左边只看导入警告，右边看完整记录。筛选器只影响绑定它的控件，原始记录和旁边的控件不受影响。

### 调用对象

先取得布局中的日志控件。Rhino 和 QuickJS 可以用 `ui.logs`，Node.js 的 Activity 可以用 `root.binding.logs`。下文用 `view` 代表这个控件。在全局 `console` 对象上找不到这些视图方法。

### 参数与返回值

| 调用 | 作用 |
| --- | --- |
| `view.setLogFilter(fn)` | 设置或替换一个同步判断函数。每次传入一条日志，返回 true 显示，false 隐藏 |
| `view.getLogFilter()` | 返回当前筛选器，没有时返回 null。Rhino 可能返回 Java 接口对象 |
| `view.setLogFilter(null)` | 撤销自定义条件，保留关键词和最低日志级别 |
| `view.reload()` | 从已绑定的数据源重新筛选。原函数依赖的外部条件改变时可主动调用 |

| 回调字段 | 含义 |
| --- | --- |
| `item.level` | 级别全名，依次为 TRACE、DEBUG、INFO、WARN、ERROR、FATAL |
| `item.content` | 此条日志的正文。跨引擎比较时用 `String(item.content)` |
| `item.time` | 日志记录时间，单位为毫秒。按时间筛选时可与 `Date.now()` 比较 |

### 示例

以下片段接在取得 `view` 的代码之后。要找完整页面，搜索「只显示导入警告」并选择相应引擎。

```js
view.setLogFilter(function (item) {
    return String(item.level) === "WARN" &&
        String(item.content).indexOf("导入") >= 0;
});
```

### 回调没有生效

判断函数只做短小的同步计算。QuickJS、Node.js 会拒绝返回 Promise 的筛选器。回调里不要再写同一份日志，否则可能不断触发新回调。函数抛错后先替换出错的条件，再重新加载。

## [Rhino,QuickJS,Node.js] 日志控件 setLogLevel / setSearchQuery / getContentView

如果日志内容正确但列表条数不对，依次检查最低级别、关键词和自定义筛选器。三个条件同时满足的记录才会出现。

### 参数和返回值

| 调用 | 说明 |
| --- | --- |
| `view.setLogLevel("W")` | 最低显示警告。可用 V、D、I、W、E、A 单个字母，传入 WARN 会报错 |
| `view.setSearchQuery("导入")` | 以普通文本匹配正文，忽略大小写和关键词首尾的空白。传空字符串取消 |
| `view.getContentView()` | 返回日志列表视图，不含底部输入行 |
| `view.getContentView().getAdapter().getItemCount()` | 读取列表当前包含的条数，含滚出视口的记录 |

### 恢复显示

```js
view.setLogFilter(null);
view.setSearchQuery("");
view.setLogLevel("V");
```

参数变化会引发重新筛选。不要把 `clear()` 当作取消筛选，它会清除绑定的日志数据。

### 从界面读取条数

Rhino 和 QuickJS 在列表显示后，可在按钮事件中读取。若从定时器发起查询，可用下面这段代码切到界面线程。

```js
ui.run(function () {
    var rows = ui.logs.getContentView().getAdapter().getItemCount();
    ui.countLabel.setText(String(rows));
});
```

这里的布局需要 `logs` 日志控件和 `countLabel` 文本控件。Node.js 通过当前 Activity 的 `root.binding.logs` 或浮窗的 `win.view.binding.logs` 取得列表。筛选和界面刷新会分批提交，刚调用日志方法就读条数，可能仍得到旧值。

## [Rhino] 只显示导入警告 · ui.logs.setLogFilter

用普通界面脚本嵌入本脚本的控制台。使用 `runtime.console` 绑定日志源，`console.warn` 负责输出。

### 完整示例

```js
"ui";
"rhino";
ui.layout(
    <vertical padding="16">
        <text text="导入警告" />
        <console id="logs" h="240" />
        <button id="restoreLogs" text="显示全部级别" />
    </vertical>
);
var pane = ui.logs;
pane.setConsole(runtime.console);
pane.setInputEnabled(false);
pane.setLogFilter(function (item) {
    return String(item.level) === "WARN";
});
ui.restoreLogs.on("click", function () {
    pane.setLogFilter(null);
});
console.log("导入了 12 条数据");
console.warn("导入时跳过了 1 条空记录");
```

### 预期结果

两条测试日志中，开始只看见跳过记录的警告。点「显示全部级别」后也能看见导入数量。其他控制台保留原始日志。若把 XML 直接放进 QuickJS 触发语法错误，请改用 QuickJS 的字符串布局示例。

## [QuickJS] 只显示导入警告 · ui.findView 和 setLogFilter

使用字符串布局。设置筛选器后，点按钮可以直接切换条件，无需重复创建控件。

### 完整示例

```js
"ui quickjs";
ui.layout('<vertical padding="16">' +
    '<console id="logs" h="240"/>' +
    '<button id="toggleLogs" text="切换警告和全部"/>' +
    '</vertical>');
const pane = ui.findView("logs");
pane.setConsole(runtime.console);
pane.setInputEnabled(false);
pane.setSearchQuery("导入");
const warnOnly = item => item.level === "WARN";
pane.setLogFilter(warnOnly);
ui.toggleLogs.on("click", () => {
    pane.setLogFilter(pane.getLogFilter() ? null : warnOnly);
});
console.log("导入了 12 条数据");
console.warn("导入时跳过了 1 条空记录");
console.warn("准备退出");
```

### 预期结果

第一次只出现含「导入」的警告。切换后会看到两条含「导入」的日志。「准备退出」仍被关键词拦下，需要显示时调用 `pane.setSearchQuery("")`。

## [Node.js] 只显示导入警告 · root.binding 和 setLogFilter

在 Activity 的 `onContentViewSet(root)` 里绑定控件。这里使用全局日志控件，因此为每次运行生成单独的关键词，避免把以前的日志混进本次观察。

### 完整示例

```js
"ui nodejs";
const ui = require("ui");
class ImportLog extends ui.Activity {
    get layoutXml() {
        return '<vertical padding="16">' +
            '<text text="导入警告"/>' +
            '<globalconsole id="logs" h="240"/>' +
            '</vertical>';
    }
    onContentViewSet(root) {
        const pane = root.binding.logs;
        const mark = "导入-" + Date.now();
        pane.setSearchQuery(mark);
        pane.setLogFilter(item => item.level === "WARN");
        console.log(mark + " 读取完成");
        console.warn(mark + " 缺少名称");
    }
}
ui.setMainActivity(ImportLog);
```

### 预期结果

页面只显示带本次标记的「缺少名称」。若要连错误级别一起显示，将 `pane.setLogFilter(...)` 一行改为 `pane.setLogLevel("W")`。重建页面后，通过新的 `root` 重新取得控件。

## [Node.js] floating_window.createWindow 与浮窗日志

把警告临时放到主界面之外。运行前先允许 AI.js Pro 显示悬浮窗。本例不接收触摸，显示五秒后自动关闭。

### 完整示例

```js
"nodejs";
const floating = require("floating_window");
async function previewLog() {
    if (!floating.canDrawOverlays()) {
        console.warn("请先在系统设置允许悬浮窗，再运行此示例");
        return;
    }
    const win = floating.createWindow({
        initialPosition: {x: 45, y: 270},
        initialSize: {width: 600, height: 355},
        touchable: false
    });
    try {
        win.setViewFromXml('<vertical bg="#ffffff">' +
            '<globalconsole id="logs" w="*" h="100"/>' +
            '</vertical>');
        win.show();
        const pane = win.view.binding.logs;
        const mark = "预览-" + Date.now();
        pane.setSearchQuery(mark);
        pane.setLogFilter(item => item.level === "WARN");
        console.log(mark + " 正在读取");
        console.warn(mark + " 没有找到封面");
        await new Promise(resolve => setTimeout(resolve, 5000));
    } finally {
        win.close();
    }
}
previewLog().catch(console.error);
```

### 预期结果与清理

只出现带本次标记的封面警告。这里的五秒是预览展示时长，不能用来判断日志是否刷新完成。若窗口要反复使用，可以先调用 `pane.setLogFilter(null)` 和 `pane.setSearchQuery("")`，再设新条件。关闭窗口后请丢弃旧的控件引用。

## [Rhino,QuickJS,Node.js] engines.startFloatingController / $engines.startFloatingController

从脚本打开悬浮控制条，让用户自行启动和停止另一个脚本。先允许悬浮窗。单独的 JS 文件也可以作为目标，不要求创建项目。

### 参数

| 参数 | 含义 |
| --- | --- |
| `path` | 必填，已存在且可读的 .js 或 .mjs 文件。相对路径从调用者的工作目录解析 |
| `config.arguments` | 可选，传给子脚本的普通对象，推荐仅使用可序列化的 JSON 数据 |
| `config.workingDirectory` | 可选，子脚本的工作目录 |
| `config.path` | 可选，模块搜索路径，可用字符串或路径数组。与第一个参数的目标文件路径不同 |
| `config.delay`、`config.interval`、`config.loopTimes` | 分别控制首次延迟、循环间隔和运行次数。时间单位为毫秒 |
| `options.runImmediately` | 默认 false，等待点击播放。设为 true 会在创建控制条时提交任务 |

### 第一步，保存被控脚本

在可读写目录中新建 `worker.js`。以下脚本每秒输出一次，最多运行五次。若需明确选择引擎，可在首行加上对应的引擎标记。

```js
var count = 0;
var clock = setInterval(function () {
    count += 1;
    console.log("已完成 " + count + " / 5");
    if (count >= 5) clearInterval(clock);
}, 1000);
```

### 第二步，从同目录的 main.js 启动

```js
var bar = engines.startFloatingController("./worker.js", {}, {
    runImmediately: false
});
console.log("控制条目标", String(bar.getPath()));
```

点播放后看「已完成」计数。想在 Rhino 启动页完成创建后退出，可在成功分支调用 `$ui.finish()`。内置示例在「Rhino 引擎 → 项目与打包 → 悬浮控制」。虚拟屏控制条跟随所属脚本生命周期，测试时请保持所属脚本运行。

### 返回的控制器

| 方法 | 返回或行为 |
| --- | --- |
| `bar.start()` | 返回布尔值，表示本次启动是否被接受。已有任务时不要重复启动 |
| `bar.isRunning()` | 当前控制条是否仍有关联的运行任务，包含等待停止的阶段 |
| `bar.stop()` | 只请求停止这条控制条启动的任务。无任务或已请求停止时可返回 false |
| `bar.getPath()` | 已解析的目标脚本路径，可用于排查路径拼错 |
| `bar.toggleLog()`、`bar.isLogVisible()` | 切换日志可见性并返回切换结果，或只查询当前状态 |
| `bar.close()` | 移除控制条。通过代码同时结束任务时，请先调用 stop，再确认结束 |

### 常见问题

控制条显示成功仅代表创建成功。若点播放后马上停止，先看子脚本的运行日志和引擎标记。路径报错时核对实际文件名，尤其留意数字后缀与相对目录。切勿用 `engines.stopAll()` 关闭单个任务。

## [Node.js] engines.execScriptFile / execution.on / execution.forceStop

用调用方的事件回调区分「启动了」「运行成功」「抛出异常」。适合父脚本需要监控某一个子脚本的情况，不需要悬浮窗。

### 子脚本 worker.node.js

```js
"nodejs";
const me = require("engines").myEngine();
console.log("收到数量", me.execArgv.count);
```

### 父脚本 main.js

将两个文件保存在同一目录。父脚本只保留自己申请的保活引用，收到结果或超过等待预算时释放。

```js
"nodejs";
const engines = require("engines");
const token = $autojs.keepRunning();
let done = false;
function finish(message) {
    if (done) return;
    done = true;
    clearTimeout(deadline);
    console.log(message);
    $autojs.cancelKeepRunning(token);
}
const deadline = setTimeout(() => finish("等待超时，请到任务管理核实子脚本状态"), 15000);
try {
    const job = engines.execScriptFile("./worker.node.js", {
        arguments: {count: 12}
    });
    job.on("start", () => console.log("开始运行"));
    job.on("success", () => finish("运行成功"));
    job.on("exception", (execution, error) => finish("子脚本异常 " + error.message));
} catch (error) {
    finish("提交失败 " + error.message);
}
```

### 返回值和停止

`execScriptFile(path, options)` 返回 execution。子脚本应能读到 12，父脚本报告运行结果。需要控制目标引擎时，在异步函数中使用 `await job.engine()`。尚未创建引擎就调用 `job.forceStop()` 可能抛错，请在 start 之后操作。父脚本等待超时仅代表没有收到结果，不能推断子脚本已经停止。

## [Rhino,QuickJS,Node.js] app.registerBroadcastReceiver / handle.unregister

在应用内传递一条通知。下面的例子给 action 加上本次运行的时间，并把接收范围限定到当前应用。每个引擎独立运行自己的示例。

### 参数和清理

| 参数 | 含义 |
| --- | --- |
| `action` | 非空字符串，可以传入多个 action 组成的字符串数组 |
| `callback` | 收到广播时调用，可用 `String(intent.getAction())` 检查动作名 |
| 返回句柄 | 调用 `handle.unregister()` 注销本次注册。已注销后再次调用返回 false |

### Rhino 与 QuickJS

在 Rhino 中用 `android.content.Intent`，在 QuickJS 中用 `Java.type`。下面的判断仅用于这两个引擎。

```js
var IntentClass = typeof Java !== "undefined" && typeof Java.type === "function"
    ? Java.type("android.content.Intent")
    : android.content.Intent;
var pkg = String(context.getPackageName());
var action = pkg + ".DEMO_" + Date.now();
var handle = app.registerBroadcastReceiver(action, function (intent) {
    if (String(intent.getAction()) === action) console.log("收到应用内广播");
});
try {
    var intent = new IntentClass(action);
    intent.setPackage(pkg);
    context.sendBroadcast(intent);
} finally {
    setTimeout(function () { handle.unregister(); }, 3000);
}
```

### Node.js

```js
"nodejs";
const app = require("app");
const pkg = String($autojs.androidContext.getPackageName());
const action = pkg + ".DEMO_" + Date.now();
const handle = app.registerBroadcastReceiver(action, intent => {
    if (String(intent.getAction()) === action) console.log("收到应用内广播");
});
try {
    app.sendBroadcast({action, packageName: pkg});
} finally {
    setTimeout(() => handle.unregister(), 3000);
}
```

### 预期结果

收到广播时会出现一次「收到应用内广播」。发送操作只提交请求。示例将监听限制为三秒，窗口期过后自动注销，超时没有日志时请核对 action 和包名。Node.js 的接收器会保留运行引用，长期使用时也应在业务结束时主动注销。

## [Rhino,QuickJS] auto.registerEvent / auto.registerEvents / dispose

在自己打开的测试页面统计按钮点击事件，不读取输入框内容，不代替用户点击。先在系统中启用无障碍服务，测试时不要切到其他应用。

### 单事件

```js
var count = 0;
var listener = auto.registerEvent("view_clicked", function () {
    count += 1;
});
setTimeout(function () {
    listener.dispose();
    console.log("收到的点击事件数", count);
}, 8000);
```

### 多事件

传入非空名称数组。给返回的事件对象逐个绑定回调，订阅名和监听名保持相同。

```js
var observer = auto.registerEvents(["view_clicked", "view_scrolled"]);
var clicks = 0, scrolls = 0;
observer.on("view_clicked", function () { clicks += 1; });
observer.on("view_scrolled", function () { scrolls += 1; });
setTimeout(function () {
    observer.dispose();
    console.log("点击事件", clicks, "滚动事件", scrolls);
}, 8000);
```

### 预期结果与边界

在八秒内点击、滚动测试页。到时脚本停止监听并输出事件计数。无障碍事件由系统和应用分发，一次手势可能对应多个事件，计数不能替代业务结果检查。监听来源没有自动限定到某个应用，真实项目应只处理目标事件，并在离开页面时调用 `dispose()`。
