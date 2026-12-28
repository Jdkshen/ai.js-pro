# Node.js 脚本实战

用 CommonJS 引入内置模块和 Android 宿主接口。每段代码都可以单独保存成一份 `.js` 文件。示例把 `await` 放在 `async` 函数内，可以直接在普通脚本中运行。

## Node.js 运行第一段脚本

在「脚本 → 新建」里创建 JS 文件。运行后打开「日志」，搜索 `[入门]`。脚本只在本地计算，无需权限。

```js
"nodejs";
const prices = [6, 7, 9];
const total = prices.reduce((sum, price) => sum + price, 0);
console.log(`[入门] 合计 ${total} 元`);
console.log("Node 版本 " + process.version);
```

先看到 `[入门] 合计 22 元`，再看到当前运行时的版本号。普通脚本不需要调用 `process.exit()`。还有待处理的异步工作时，强行退出可能让回调来不及完成。

### 根据任务选择模块

| 任务 | 入口 | 结果 |
| --- | --- | --- |
| 读脚本文件 | `require("files").read(path)` | 同步读取 |
| 查询首个节点 | `require("accessibility").select().firstOrNull()` | Promise |
| 获取采集器 | `require("media_projection").requestScreenCapture()` | Promise |
| 查找颜色 | `require("image").findColor(frame, color)` | Promise |
| 创建页面 | `require("ui").setMainActivity(Main)` | 发起界面创建 |

## Node.js 定位并读取文件

用宿主模块 `files` 获取相对脚本工作目录的绝对路径，再交给原生 `node:fs/promises` 异步读写。这样不用猜测当前进程的工作目录。

```js
"nodejs";
const files = require("files");
const fs = require("node:fs/promises");

async function run() {
    const path = String(files.path("./node-" + Date.now() + ".txt"));
    console.log("文件路径 " + path);
    const file = await fs.open(path, "wx");
    try {
        try {
            await file.writeFile("春风", "utf8");
        } finally {
            await file.close();
        }
        console.log("读回 " + await fs.readFile(path, "utf8"));
    } finally {
        await fs.unlink(path);
    }
}
run().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
```

看到 `读回 春风` 表示成功。`wx` 要求新建文件。若文件已经存在，打开阶段就会失败，后面的清理不会删除它。

- 遇到 `EACCES`，检查打印的目标目录和系统授权。没有共享存储访问入口时，可以在「设置 → 脚本目录」选择应用专属目录，再在那里创建脚本。
- 遇到 `ENOENT`，核对父目录是否存在。仅读取配置时保留 `fs.readFile`，不用创建和清理步骤。
- `require("files")` 是宿主提供的模块。`require("node:fs/promises")` 使用 Node.js 文件接口，返回 Promise。

## Node.js 保存选项并恢复默认值

用 `require("storages").create(name)` 创建命名存储。此例保存一个颜色选项，演示对象的读回与单键移除。

```js
"nodejs";
const prefs = require("storages").create("aijs.guide.node");
const key = "theme." + Date.now();
const defaults = { color: "#334155" };
try {
    prefs.put(key, { color: "#00C853" });
    console.log("已保存 " + prefs.get(key, defaults).color);
} finally {
    prefs.remove(key);
}
console.log("默认色 " + prefs.get(key, defaults).color);
```

顺序是 `#00C853`、`#334155`。要让同一项目下次启动时继续使用设置，换成项目独有的存储名和固定键名，并去掉演示清理。命名存储接受 JSON 数据。原来的 `$autojs.storages.get/put` 是另一套字符串接口，读配置时要与写入入口一致。

## Node.js 制作点击计数器

用 `"ui nodejs";` 进入界面模式。`layoutXml` 提供布局，`onContentViewSet` 在视图就绪后绑定按钮。这份示例不需要工程资源或悬浮窗。

```js
"ui nodejs";
const ui = require("ui");

class CounterPage extends ui.Activity {
    get layoutXml() {
        return '<vertical padding="16">'
            + '<text id="counter" text="已点击 0 次" textSize="20sp"/>'
            + '<button id="plusOne" text="加一次"/>'
            + '<button id="quitDemo" text="关闭"/>'
            + '</vertical>';
    }
    onContentViewSet(root) {
        const views = root.binding;
        let count = 0;
        views.plusOne.on("click", () => {
            count++;
            views.counter.setText("已点击 " + count + " 次");
        });
        views.quitDemo.on("click", () => ui.close());
    }
}
ui.setMainActivity(CounterPage, { hostResourcesOnly: true });
```

点「加一次」后显示「已点击 1 次」。点「关闭」退出页面。`hostResourcesOnly` 适合这里使用的纯字符串布局。若布局引用工程内的 `res/` 资源，请按 Node UI 资源章节加载对应资源表。

### 处理页面重建

每次设置内容视图都会得到新的 `root`。计数保存在此回调的局部变量中，重建后从零开始。需要恢复时可以在回调开始时从命名存储读取计数值。不要让延迟任务长期保留上次页面的控件引用。

## Node.js 查找一个按钮

开启无障碍服务后，在普通脚本内查找一个标准按钮。本例只读，不滚动、不发送点击。

```js
"nodejs";
const { select } = require("accessibility");

async function readButton() {
    const node = await select({
        className: "android.widget.Button"
    }).firstOrNull();
    if (!node) {
        console.log("当前界面没有匹配按钮");
        return;
    }
    console.log("按钮文字 " + (node.text || "（空）"));
}
readButton().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
```

`firstOrNull()` 需要等待 Promise。找到时，读取 `node.text` 属性。没有命中时返回 `null`。如果只想匹配计数器中的按钮，用 `select({ text: "加一次" })` 替换类名选择器。

| 查询方式 | 如何读取文字 |
| --- | --- |
| `await select({...}).firstOrNull()` | 先判空，再读 `node.text` |
| `select({...}).findOnce()` | 同步兼容入口，先判空，再调 `node.text()` |

提示 `text is not a function` 时，先检查所用的查询方式。控件树变化后重新查找，不要拿旧快照代替新界面。

## Node.js 截取一帧并区域找色

普通脚本通过 `media_projection` 请求系统截屏授权。用 `image` 查找上半屏的绿色像素，等待找色完成后再释放图片。

```js
"nodejs";
const { requestScreenCapture } = require("media_projection");
const image = require("image");

async function captureOnce() {
    const capturer = await requestScreenCapture();
    try {
        const frame = await capturer.nextImage();
        try {
            const h = Math.max(1, Math.floor(frame.height / 2));
            const point = await image.findColor(frame, "#00C853", {
                region: [0, 0, frame.width, h],
                threshold: 12
            });
            console.log(point ? "命中 " + point.x + ", " + point.y : "没有命中");
        } finally {
            frame.recycle();
        }
    } finally {
        capturer.stop();
    }
}
captureOnce().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
```

`region` 的四个数是 x、y、宽、高。命中后输出相对整帧的坐标。没有该颜色时会输出 `没有命中`。录屏授权被拒绝或取帧失败时则进入错误处理。

### 如何连续取帧

- 同一 Node.js 任务只建立一次投影。连续识别时复用采集器，循环取帧并逐帧回收，全部结束后再调用 `stop()`。
- `await capturer.nextImage()` 等待新帧。`capturer.latestImage()` 同步获取可用画面，静态页面可能返回相同内容。
- 多个异步识别任务共用一帧时，可以用 `await Promise.allSettled(...)` 等全部完成后再回收，并检查其中的失败项。同步查色可选 `image.findColorSync`。

## Node.js 确认虚拟屏目标

在「虚拟屏」里选择应用，再从同一块屏的「运行脚本」启动。此例只检查绑定信息，普通运行时不会启动主屏录制。

```js
"nodejs";
const plugins = require("plugins");
const target = plugins.getDisplayInfo();
if (target) {
    console.log("目标屏 " + target.displayId);
    console.log(target.width + " × " + target.height + " px");
    console.log("密度 " + target.dpi + " dpi");
} else {
    console.log("未绑定虚拟屏，跳过采集");
}
```

三屏运行同一脚本时，分别记录 `displayId` 与尺寸。窗口在手机屏幕上显示的大小不能代替截图尺寸。内置「Node 引擎 → 三引擎统一示例 → 虚拟屏截图与尺寸.js」提供了进一步验证。

## Node.js 定时执行并退出

如果每次操作完成后都要等待一段时间，再继续下一次，用 `await delay(ms)` 串行执行。三个步骤共用一个异步函数，无需增加永久定时器。

```js
"nodejs";
const { delay } = require("lang");

async function run() {
    for (let i = 1; i <= 3; i++) {
        await delay(300);
        console.log("第 " + i + " 次");
    }
    console.log("收尾完成");
}
run().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
```

日志顺序是 1、2、3、收尾完成。`delay` 让出事件循环。若改成阻塞式 `sleep`，同一线程上的回调需要等阻塞结束才能继续处理。

普通脚本仍不退出时，检查尚未清理的 `setInterval`、文件监听和主动调用的 `$autojs.keepRunning()`。对应的收尾操作分别是 `clearInterval`、停止监听和 `$autojs.stopRunning()`。
