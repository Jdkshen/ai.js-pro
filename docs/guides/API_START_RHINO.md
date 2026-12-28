# Rhino 脚本实战

适合已有 Auto.js 脚本和 XML 界面。每段代码都可以单独保存成一个 `.js` 文件。先跑无权限示例，再按需要开启无障碍或截屏。涉及文件的示例请在自己的脚本目录运行。

## Rhino 运行第一段脚本

在「脚本 → 新建」创建 JS 文件，粘贴整段后点「运行」。打开「日志」，查找 `[入门]`。

```js
"rhino";
var prices = [6, 7, 9];
var sum = 0;
for (var i = 0; i < prices.length; i++) {
    sum += prices[i];
}
console.log("[入门] 合计 " + sum + " 元");
```

预期输出 `[入门] 合计 22 元`，随后任务自动结束。脚本不需要文件或屏幕权限，也不需要额外保活。

### 如何选入口

| 场景 | 放在文件开头的指令 | 适用操作 |
| --- | --- | --- |
| 普通脚本 | `"rhino";` | 文件、计算、查找控件 |
| 带界面的脚本 | `"ui rhino";` | `ui.layout` 和按钮事件 |

在工程内复用文件时保留引擎指令。通过 MCP 运行时还要核对请求显式指定的引擎，避免让别的引擎解析 Rhino 的 XML 字面量。

## Rhino 定位并读取文件

先用 `files.path` 看相对路径的最终位置。下面只在工作目录创建本次示例文件，读回后尝试清理。遇到同名文件就停止，不会覆盖原文件。

```js
"rhino";
var path = files.path("./rhino-" + Date.now() + ".txt");
console.log("文件路径 " + path);
if (!files.createIfNotExists(path)) {
    throw new Error("文件已存在或目录不可写");
}
try {
    files.write(path, "春风", "UTF-8");
    var value = String(files.read(path, "UTF-8"));
    console.log("读回 " + value + "，长度 " + value.length);
} finally {
    if (!files.remove(path)) console.warn("请检查 " + path);
}
```

预期日志包含 `读回 春风，长度 2`。读写双方用相同编码。若脚本需要读取已有配置，去掉创建、写入和清理，只保留路径解析与 `files.read`。

共享目录不可写时，到「设置 → 脚本目录」选择应用专属目录，再从该目录运行。写死的外部绝对路径仍指向原位置。

## Rhino 保存选项并恢复默认值

用 `storages.create` 按名称打开存储。示例复用一个演示存储，每次只删除刚写入的键。

```js
"rhino";
var prefs = storages.create("aijs.guide.rhino");
var key = "panel." + Date.now();
var defaults = { enabled: true, scale: 1 };
try {
    prefs.put(key, { enabled: false, scale: 0.8 });
    var saved = prefs.get(key, defaults);
    console.log("已保存 " + JSON.stringify(saved));
} finally {
    prefs.remove(key);
}
console.log("默认缩放 " + prefs.get(key, defaults).scale);
```

先看到 `enabled` 为 `false`，最后看到 `默认缩放 1`。要跨次运行保留选项，请使用项目独有的存储名和固定键名，并去掉演示清理。第二个参数只在键不存在时生效。不要用 `读到的值 || 默认值` 处理开关，否则会把 `false` 当成未设置。

## Rhino 制作点击计数器

在单独的界面脚本中保留首行 `"ui rhino";`。Rhino 可以直接在 `ui.layout` 中写 XML 字面量。普通 Activity 中的按钮无需悬浮窗或无障碍权限。

```js
"ui rhino";
ui.layout(
    <vertical padding="16">
        <text id="counter" text="已点击 0 次" textSize="20sp"/>
        <button id="plusOne" text="加一次"/>
        <button id="quitDemo" text="关闭"/>
    </vertical>
);
var count = 0;
ui.plusOne.on("click", function () {
    count++;
    ui.counter.setText("已点击 " + count + " 次");
});
ui.quitDemo.on("click", function () {
    ui.finish();
});
```

点「加一次」后显示「已点击 1 次」，再点「关闭」退出界面。`setText` 接收拼好的字符串，避免把整数当作 Android 文本资源 ID。

### 常见错误

- XML 开始位置报语法错误时，先核对运行引擎。QuickJS 和 Node.js 的对应示例把 XML 放在字符串里。
- 提示需要 UI 模式时，检查首行是否有 `ui`。控件查找和监听注册放在 `ui.layout` 后面。
- 文件读写、长循环和等待控件会占用线程。不要把阻塞操作直接放进点击回调。

## Rhino 查找一个按钮

先在系统中为 AI.js Pro 开启无障碍服务。在普通脚本中运行，查询当前界面，整个过程不点击控件。

```js
"rhino";
var query = selector().className("android.widget.Button");
var button = query.findOnce();
if (button) {
    console.log("按钮文字 " + String(button.text() || "（空）"));
} else {
    console.log("当前界面没有匹配按钮");
}
```

`findOnce()` 只查一次，没有命中就返回 `null`。`button.text()` 是方法。要精确定位前面计数器里的按钮，可以改用 `selector().text("加一次").findOnce()`，查询时该窗口要在前台。

部分界面把按钮画在自定义画布内，节点树未必提供 `android.widget.Button`。先核对控件类型和当前窗口，再调整选择条件。

## Rhino 截取一帧并区域找色

在普通脚本中运行，按照系统提示授权截屏。示例只读屏幕上半部，不保存图片、不点击。选一个带绿色图标的普通页面测试。

```js
"rhino";
if (!requestScreenCapture()) throw new Error("未获截屏授权");
try {
    var frame = images.captureScreen();
    if (!frame) throw new Error("没有可用画面");
    try {
        var h = Math.max(1, Math.floor(frame.height / 2));
        var point = images.findColor(frame, "#00C853", {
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

| 参数 | 本例的含义 |
| --- | --- |
| `region` | 从左上角开始，依次传入 x、y、宽、高 |
| `threshold` | 颜色容差。只接受精确颜色时设为 `0` |
| `point.x`、`point.y` | 命中点在整张截图中的坐标 |

找不到颜色时先确认目标位于上半屏。没有合适的测试页面，可先打开内置「Rhino 引擎 → 图片与图色处理 → 精确找色.js」，在本地画布上验证颜色匹配，无需录屏。

## Rhino 确认虚拟屏目标

在「虚拟屏」中选一块屏并启动应用，再从该屏的「运行脚本」启动本例。直接在编辑器普通运行时也可以安全检查，脚本不会回退到手机主屏截图。

```js
"rhino";
var target = $plugins.getDisplayInfo();
if (target) {
    console.log("目标屏 " + target.displayId);
    console.log(target.width + " × " + target.height + " px");
    console.log("密度 " + target.dpi + " dpi");
} else {
    console.log("未绑定虚拟屏，跳过采集");
}
```

这里的宽高指虚拟屏画面。拖动浮窗边角后，以本次返回的尺寸计算裁剪区。想进一步核对截图尺寸，可运行「Rhino 引擎 → 三引擎统一示例 → 虚拟屏截图与尺寸.js」。

## Rhino 定时执行并退出

使用定时器把任务拆成三次，每次执行完就把控制权交还给引擎。第三次清掉重复计时器，再安排一次收尾。

```js
"rhino";
var n = 0;
var timer = setInterval(function () {
    n++;
    console.log("第 " + n + " 次");
    if (n === 3) {
        clearInterval(timer);
        setTimeout(function () {
            console.log("收尾完成");
        }, 100);
    }
}, 300);
```

预期顺序是 1、2、3、收尾完成。在没有其他活动任务的普通脚本里，引擎随后自然退出。若重复输出，请核对传给 `clearInterval` 的是否为同一个计时器句柄。
