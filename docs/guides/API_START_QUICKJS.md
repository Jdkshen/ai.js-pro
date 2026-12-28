# QuickJS 脚本实战

快速试验现代 JavaScript、字符串布局和图色处理。每段示例都带有引擎指令，复制到独立的 `.js` 文件运行。做界面时用 `"ui quickjs";`，普通脚本使用 `"quickjs";`。

## QuickJS 运行第一段脚本

从「脚本 → 新建」创建 JS 文件。运行下面的价格合计，打开「日志」，搜索 `[入门]`。无需申请权限。

```js
"quickjs";
const prices = [6, 7, 9];
const total = prices.reduce((sum, price) => sum + price, 0);
console.log(`[入门] 合计 ${total} 元`);
```

预期输出 `[入门] 合计 22 元`。`reduce` 的初始值为 `0`，改为空数组也能运行。代码末尾没有待执行的定时器，输出后会自动结束。

### 从其他引擎迁移

| 想做什么 | QuickJS 写法 |
| --- | --- |
| 加载项目模块 | `require("./helper.js")` |
| 创建页面 | 将 XML 字符串传给 `ui.layout` |
| 访问 Java 类型 | `Java.type("java.lang.String")` |

遇到 `node:fs` 等 Node.js 内置模块时，可以改用脚本宿主的 `files`。依赖 Node.js 原生运行环境的项目请在 Node.js 下运行。

## QuickJS 定位并读取文件

本例在当前工作目录创建一份 JSON 文件，再读回其中的名称。脚本退出前只清理本次创建的文件。请在可写的脚本目录运行。

```js
"quickjs";
const path = files.path("./quickjs-" + Date.now() + ".json");
console.log("工作目录 " + files.cwd());
console.log("目标文件 " + path);
if (!files.createIfNotExists(path)) {
    throw new Error("同名文件已存在或当前目录不可写");
}
try {
    files.write(path, JSON.stringify({ name: "春风" }), "UTF-8");
    const raw = files.read(path, "UTF-8");
    console.log("读回 " + JSON.parse(String(raw)).name);
} finally {
    if (!files.remove(path)) console.warn("请检查 " + path);
}
```

看到 `读回 春风` 即完成读写。`files.path` 解析路径，`files.read` 获取文本，`JSON.parse` 把文本转换成对象。只读已有文件时，保留读取与解析两行并把 `path` 指向目标文件。

若系统未提供共享目录的授权开关，到「设置 → 脚本目录」切换到应用专属目录，在新的工作目录中创建脚本。原有文件可通过「新建 → 导入」选择。

## QuickJS 保存选项并恢复默认值

用 `storages.create` 保存少量 JSON 配置。示例分别读取未保存、已经保存和删除后的值。

```js
"quickjs";
const prefs = storages.create("aijs.guide.quickjs");
const key = "retry." + Date.now();
const read = () => prefs.get(key, 3);
console.log("初始 " + read());
try {
    prefs.put(key, 0);
    console.log("保存后 " + read());
} finally {
    prefs.remove(key);
}
console.log("移除后 " + read());
```

预期依次是 `3`、`0`、`3`。`0` 表示明确关闭重试，仍然是有效值。用 `get(key, 默认值)` 可以保留它。做真实设置页时请用项目独有的存储名和固定键名，去掉演示中的移除步骤。

不要把控件代理、图片句柄或带循环引用的对象保存到配置中。只保存可以重新创建它们的普通数据，例如文本、文件名和阈值。

## QuickJS 制作点击计数器

新建一份界面脚本。`ui.layout` 接收字符串，可以先把每行 XML 写进数组，再拼成布局。给按钮和文字指定不同的 ID。

```js
"ui quickjs";
ui.layout([
    '<vertical padding="16">',
    '  <text id="counter" text="已点击 0 次" textSize="20sp"/>',
    '  <button id="plusOne" text="加一次"/>',
    '  <button id="quitDemo" text="关闭"/>',
    '</vertical>'
].join(""));
let count = 0;
ui.findView("plusOne").on("click", () => {
    count++;
    ui.findView("counter").setText("已点击 " + count + " 次");
});
ui.findView("quitDemo").on("click", () => ui.finish());
```

第一次点「加一次」，文字变成「已点击 1 次」。点「关闭」结束页面。`ui.findView(id)` 要在布局设置后调用，找不到时返回 `null`。按钮无响应时先检查 XML 中的 ID 大小写。

### 与 Rhino 界面的差异

Rhino 示例里直接出现的 `<vertical>` 需要改成字符串。使用 `ui.xxx` 访问控件时，`layout`、`post`、`close` 等名称还可能指向 UI 方法。用 `ui.findView("xxx")` 可明确按 ID 查找。

## QuickJS 查找一个按钮

先开启 AI.js Pro 的无障碍服务。在普通脚本中运行，读取当前窗口中第一个标准按钮的文字，不发送点击。

```js
"quickjs";
const button = selector()
    .className("android.widget.Button")
    .findOnce();
if (button) {
    const title = String(button.text() || "（空）");
    console.log("按钮文字 " + title);
} else {
    console.log("当前界面没有匹配按钮");
}
```

`findOnce()` 同步查询一次，未命中时直接进入 `else`。如果知道按钮文字，可以用 `selector().text("加一次").findOnce()` 缩小范围。

### 为什么页面有按钮却查不到

- 首先确认无障碍已连接，目标页面位于当前脚本操作的屏幕。
- 自绘控件可能没有独立的按钮节点。界面刚发生跳转时，重新查询当前页面，不复用上个页面的对象。
- 查自己的脚本界面时，若已掌握布局，优先在页面代码里使用 `ui.findView`。它按布局 ID 查找，不依赖无障碍。

## QuickJS 截取一帧并区域找色

在普通脚本中运行，按提示同意截屏。下面只取一帧，在画面上半部查找绿色像素。识别结果只输出坐标。

```js
"quickjs";
if (!requestScreenCapture()) throw new Error("未获截屏授权");
try {
    const frame = images.captureScreen();
    if (!frame) throw new Error("没有可用画面");
    try {
        const h = Math.max(1, Math.floor(frame.height / 2));
        const point = images.findColor(frame, "#00C853", {
            region: [0, 0, frame.width, h],
            threshold: 12
        });
        console.log(point ? "命中 " + point.x + ", " + point.y : "没有命中");
    } finally {
        frame.recycle();
    }
} finally {
    images.stopScreenCapture();
}
```

`region` 依次为左上角 x、y、宽、高。`threshold` 控制容差，设为 `0` 可做精确匹配。若首个命中位于 `(14, 25)`，日志会显示 `命中 14, 25`。画面中没有接近目标的颜色时，`没有命中` 也是正常结果。

### 连续识别时减少开销

先申请一次截屏，在循环内每轮取一帧。同轮找色、读像素、模板匹配可共用这一帧。所有读取完成后回收该帧，退出循环时停止采集。若识别发生在页面点击之后，请检查预期文字或像素确实改变，防止把同一画面当成页面已经响应。

## QuickJS 确认虚拟屏目标

在「虚拟屏」里打开一个应用，选择「运行脚本」。此例只读屏幕信息，在编辑器中普通运行时不会请求主屏录制。

```js
"quickjs";
const info = $plugins.getDisplayInfo();
if (info) {
    console.log("目标屏 " + info.displayId);
    console.log("宽高 " + info.width + " × " + info.height);
    console.log("上半屏高度 " + Math.floor(info.height / 2));
} else {
    console.log("未绑定虚拟屏，跳过采集");
}
```

不同窗口可使用不同分辨率。比较三屏时请记录每次返回的 `displayId` 和尺寸，重新建屏后再查询一次。内置「QuickJS 引擎 → 三引擎统一示例 → 虚拟屏截图与尺寸.js」可继续验证实际帧的宽高。

## QuickJS 定时执行并退出

用 `setInterval` 安排重复任务。第三次触发时清掉间隔计时器，再用 `setTimeout` 延迟执行一次收尾。

```js
"quickjs";
let count = 0;
const timer = setInterval(() => {
    console.log("第 " + (++count) + " 次");
    if (count === 3) {
        clearInterval(timer);
        setTimeout(() => console.log("收尾完成"), 100);
    }
}, 300);
```

预期输出 1、2、3、收尾完成。`300` 和 `100` 的单位都是毫秒，实际触发时间受脚本任务调度影响。普通脚本不再有其他任务时会退出。

如果同一段逻辑需要等上一步完成再开始，改用 `require("lang").delay(ms)` 返回的 Promise 串接下一步。长时间的同步循环会挡住当前引擎上的计时器回调。
