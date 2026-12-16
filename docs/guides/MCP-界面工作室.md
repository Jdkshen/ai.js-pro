# 用 MCP 给界面工作室交稿

## dev-1760 交互与布局

- 原图预览的 `clickId` 和 `steps` 中的 `click` 共用可见范围检查。控件和动作接收者与视口、各级裁剪区没有共同可见像素时，返回 `performed:false`、`visibleInViewport:false`、`reason:"OUTSIDE_VIEWPORT"`，页面、文字和开关保持原状。部分可见时允许模拟点击。不会自动滚到屏外按钮。离屏渲染只检查几何裁剪，`hitTestVerified:false` 表示没有验证实际触摸命中或其他控件遮挡。
- 在绝对布局中纵向重复节点，`autoHeight:true` 会根据上一行实测高度和 `repeat.gap` 计算下一行位置。首行 y 为 216、行高 24、间距 4 时，前三行从 216、244、272 开始。固定行高使用原稿高度，横向重复和流式布局保留各自的规则。
- `runtime_targets` 会向已登记的进程重新查询窗口。查看 `discoveryStatus` 区分可用窗口 `READY`、没有进程回报 `NO_ENDPOINT`、进程中无运行窗口 `NO_WINDOW`、尚未挂载或量出尺寸 `WINDOW_NOT_READY` 和进程失联 `UNAVAILABLE`。目标和 ViewHost 各有自己的 ID。窗口重新挂载后应重新获取目标。

三个引擎都可给新导出的组件注册滑块和输入事件。以下示例假定稿件有 `volume` 滑块和 `nickname` 输入框。

```js
var panel = require("./panel.js").mount(container, {
  data: {volume: 30, nickname: "夜航"},
  onChange: {
    volume: function (e) { console.log("调节中", e.value) },
    nickname: function (e) { console.log("编辑中", e.value) }
  },
  onCommit: {
    volume: function (e) { console.log("音量已定", e.value) },
    nickname: function (e) { console.log("输入已确认", e.value) }
  }
})
```

事件字段为 `id`、`type`、`value`、`phase`、`source`、`fromUser`、`view`。滑块拖动过程中发出变化，松手提交，按键等离散调节单独提交。输入框键入时通知变化，输入完成或失焦提交一次，无法判断来源时 `fromUser` 为 `null`。初始化和 `panel.update({...})` 不发事件，离开页面时调用 `panel.dispose()` 解除订阅。旧组件需要重新导出，QuickJS 还需要提供事件桥的新版宿主或模板。

## 设计稿与预览

AI.js Pro dev-1741 增加 v2 多页自由布局，保留 dev-1740 的 v1 纵向模板。MCP 客户端负责生成设计稿。手机在本地校验、转换和接收稿件，无需模型密钥。操作界面和示例见[界面工作室](界面工作室.md)。

## 复测时先核对版本

从 dev-1753 起，`ui_studio` 返回的首段 `build` 记录手机应用版本，`version` 仍是稿件格式。旧版请先用 `get_status` 读取 `app.versionName`。测试组件缩放时，用同一份稿件分别传 `widthDp=280` 和 `widthDp=800`，比较返回的 `fitMode`、卡片高度、字号与圆角。运行时以实测父容器内容宽为准。

- v1 预览表维持原格式。直接传 `output=image` 可看原尺寸 PNG，服务在内存中把副本升级到 v2 后渲染。返回 `sourceVersion=1`、`renderVersion=2`、`upgradedForPreview=true`。原稿不变，图片对应升级后的排版。要编辑这份排版，传 `action=upgrade` 和同一份 `document`。v1 需要 `root` 对象和 `actions` 数组，缺少 `document.version` 时可在请求顶层补 `version=1`。带 `pages` 的 v2 稿请直接校验。
- v2 页面、卡片等的 `background` 可以写 `"linear-gradient(180deg,#7C5CFF,#22D3A6)"`。也可以保留纯色背景，另传 `"gradient":{"angle":90,"colors":["$brand","#22D3A6"]}`。画面会优先显示渐变。使用 2 到 8 个等距颜色，0 度向上，90 度向右，默认 180 度向下。颜色变量应先在 `theme` 中定义。两种渐变写法只选一种。
- `import_stitch` 可读取裸 YAML、Markdown 分节列表与表格。例如在 `source` 传入下方文本。v2 保留布局间距，导入后检查 `summary` 提示。

```yaml
colors:
  brand: '#1ad'
typography:
  body: 17sp
spacing:
  base: 22dp
```

## dev-1757 从入口找脚本工程里的界面

手上只有工程目录或入口文件时，先用 `project_scan`。它沿本地静态模块引用找可识别的布局。即使入口只写了 `require("./modules/FloatyLog")`，也能从结果里选择模块的浮窗。扫描、导入和生成副本都不执行工程脚本，不修改磁盘文件。

1. 传 `{"action":"project_scan","path":"日志悬浮窗/main.js"}`。也可以传工程目录或 `project.json`。路径必须在当前 MCP 脚本操作目录内。查看 `entry`、`layouts` 和 `warnings`。用布局的 `path`、`line` 和 `location` 确认目标，复制该项的 `layoutId`。扫描默认每次 24 项，最多 64 项，传 `offset=nextOffset` 继续。
2. 传 `{"action":"project_import","path":"日志悬浮窗/main.js","layoutId":"<复制的 layoutId>"}`。沿用扫描时的入口路径。默认返回 v2 设计稿，旧内联布局传 `version=1` 可指定纵向稿。用 `preview` 和 `edit` 处理返回的 `document`。
3. 传 `action=project_rewrite`、相同的入口 `path`、`layoutId` 和修改后的完整 `document`。按 `nextOffset` 续读并拼接 `code`，得到选中布局所在模块的源码副本。此处的偏移按 UTF-16 单元计算。核对副本保留了其他布局、事件和业务逻辑。

源文件有变化，先重新扫描并导入，再核对要改的控件。请勿把模块副本写进入口文件。动态拼出的模块名、运行时创建的控件和运行后才确定的样式，仍需对照原脚本检查。

### dev-1758 实时联动与模块保存

- `project_preview` 传入口 `path` 和选定的 `layoutId`，或只传单布局 `source`，直接离屏出 PNG。传 `output=table` 查看控件坐标。不会执行项目。
- `project_import` 返回源模块的 `sha256`。先检查 `project_rewrite` 的结果，确认要保存后才传 `project_apply(path,layoutId,document,expectedSha256)`。它用原入口定位实际模块。回退用 `project_rollback(path,expectedSha256)`，此时传保存结果里的**模块路径**和**新哈希**。都需要写权限。冲突后请重新扫描。只保留最近 20 份版本。
- 对已运行的脚本使用 `runtime_targets`，根据脚本、引擎和窗口类型确认 `targetId`，与 ViewHost 的目标 ID 独立。用 `runtime_import(targetId)` 读取独立平铺底稿，动态控件、业务监听和样式不保证还原。已有稿件请用 `runtime_match(targetId,document,pageId?)` 对照可见控件。优先唯一 ID，再用同类唯一文字，不按位置猜测。
- 核对匹配项后，`runtime_begin(targetId,queryId,indices)` 传本次匹配中要改的可编辑索引。取返回的 `token`，用 `runtime_move` 调整。例如下方示例假定第 3 项已绑定。各增量以开始联动时的 dp 为基准，不累加，未给出的轴为 0。
- 完成、取消或出错都要调用 `runtime_end(targetId,token,keep=false)`。默认复原，`keep=true` 只保留当前窗口的显示效果。5 分钟无移动自动恢复。窗口换源或控件重建后重新匹配。运行操作需要脚本执行权限，联动不会重启脚本或写入源码。

```json
{"action":"runtime_move","targetId":"替换为运行窗口ID","token":"替换为联动凭据","changes":[{"index":3,"dx":16,"dy":8,"dw":12,"dh":0}]}
```

## dev-1755 Android 原生布局

`ui_studio` 直接处理脚本目录下的 Android 工程。路径应指向 `res/layout` 或 `res/layout-*` 内的 XML，不需要 v2 设计稿。以下为独立请求，使用时将占位值换成上一步实际返回值。

```json
{"action":"android_read","path":"Demo/app/src/main/res/layout/main.xml"}
{"action":"android_preview","path":"Demo/app/src/main/res/layout/main.xml","widthDp":360,"heightDp":720,"dark":true,"edits":[{"id":"title","attrs":{"android:text":"收藏"}}]}
{"action":"android_edit","path":"Demo/app/src/main/res/layout/main.xml","edits":[{"id":"title","attrs":{"android:text":"收藏"}}]}
{"action":"android_apply","path":"Demo/app/src/main/res/layout/main.xml","expectedSha256":"<原 sha256>","edits":[{"id":"title","attrs":{"android:text":"收藏"}}]}
{"action":"android_rollback","path":"Demo/app/src/main/res/layout/main.xml","expectedSha256":"<保存后 sha256>"}
```

- `android_read` 返回 XML、节点、sha256。源码用 offset/limit 分页，节点用 nodeOffset/nodeLimit 分页。ID 缺失或重复时用 nodes 中的路径 ID。翻页和试改也可带 expectedSha256 防止文件变化。
- `android_preview` 可用磁盘内容、临时 source 或 edits，后两者互斥。返回 PNG、dp 坐标和警告。预览不执行 Activity、监听器、数据绑定或 Adapter。自定义控件只能近似显示。
- `android_edit` 试改白名单属性，null 删除属性。首段返回 diff，resultSha256 是草稿版本。核对后用相同 edits 和原 sha256 执行 android_apply。只写当前 XML，冲突时停止。回退用写入后的版本。
- `android_build` 传 path、当前 expectedSha256 以及 confirmBuild=true。先确认项目可信，构建会执行 Gradle 项目代码。使用 `{"action":"android_build_status","jobId":"<jobId>"}` 查询。成功返回 apkPath、apkSha256 和 packageName，尚需用户安装。任务状态仅保存在进程内。

Gradle 任务结果带 `variantNotice`。默认执行 `assembleDebug`，目标由项目 `local.properties` 的 `aijs.gradle.task` 决定。构建前请核对模块、资源目录和变体。XML 哈希仅约束选中的布局文件，不能代表整个项目的版本。

## dev-1754 列表模板、复用组件与多步预览

调用 `ui_studio`，先传 `{"action":"schema","version":2,"example":"patterns"}`。取返回的 `sample` 作为下次调用的 `document`，以下示例省略这个必填字段。

```json
{
  "action": "preview", "output": "image", "pageId": "home",
  "steps": [
    {"op":"click","id":"mix_1_name"},
    {"op":"click","id":"open"},
    {"op":"input","id":"nickname","value":"夜航"},
    {"op":"slide","id":"volume","value":72},
    {"op":"check","id":"shuffle","value":true},
    {"op":"click","id":"back"}
  ]
}
```

- 第一步会命中第二行卡片的动作。检查返回的 `steps` 和最后一页 PNG。一次请求保留各页状态，下次请求重新开始。可先用 `data` 填入初值，操作限 1 至 32 步，不能同时传 `clickId`。只执行设计稿中的模拟动作，不执行项目业务。输入用字符串，滑块用 0 到 100 的整数，开关和复选框用布尔值。
- 图片背景在页面或控件上设置 `"backgroundImage":"ic_launcher","backgroundScale":"contain"`。也可用 `"background":"image:ic_launcher"`。默认 `cover` 居中裁切，`contain` 保持完整，`stretch` 拉伸铺满。导出的脚本可读取本地路径，MCP 预览只加载内置资源，检查 `placeholderIds`，不支持网络 URL。
- 顶层 `symbols` 存放可复用的节点定义，如示例的 `playlist`。通过 `{"id":"picked","symbol":"playlist","props":{"title":"推荐","note":"本周"},"x":20,"y":88}` 插入实例。文字、输入初值、setText 动作值可用 `{{字段名}}` 占位，不能填写可执行表达式。
- 普通节点或实例均可设 `"repeat":{"data":["通勤","专注"],"gap":8}`，字符串用 `{{item}}`，对象用字段名，`{{index}}` 从 0 开始。也可仅传 `count`。绝对布局支持 `direction` 为 `row` 或 `column`，流式布局由父容器排版。展开后全稿最多 128 个控件，最多 6 层。行数在导出时确定。更改行数后重新导出，运行时可用组件 `update` 更新已有行。
- `edit` 每次传一个 `operation`。例如 `{"op":"update","id":"mix","props":{"repeat":{"gap":12,"data":[{"title":"夜航","note":"32 首"}]}}}`。编辑用原始 ID，预览和组件绑定用展开后的 ID，如 `mix_0_name`。列表重排会改变行号，请按更新后的数据绑定。
- `{"op":"makeSymbol","id":"shuffle","symbol":"preference"}` 把控件存为组件。`setSymbol` 用 `id` 指定组件名、`node` 提交完整定义，更新所有引用。`{"op":"detach","id":"mix"}` 把该组展开为普通图层。先拆分或删除所有引用，才能 `deleteSymbol`。导出 Rhino、QuickJS、Node 的独立脚本或单页组件共用这份稿件。保留联动关系请保存 v2 原稿，含复用关系的稿件不可直接覆盖旧脚本 XML。
- 绝对定位的纵向自动行高列表用 `{"op":"detach","id":"entry"}` 拆分后，`entry` 成为普通 `column` 分组。各行保持 `entry_0`、`entry_1` 等 ID 和原动作，按实际高度及原 gap 依次排布。用预览的 `absoluteY` 比较屏幕位置，`y` 是相对新父级的坐标。分组超过 6 层或整稿超过 128 个控件时拒绝修改。只有需要独立拖动、接受换行后位置固定时，才传 `{"op":"detach","id":"entry","fixed":true}`。
- `runtime_import` 将普通输入和密码框的提示文字映射到 `text`，密码框带 `password:true`。不采集运行中的输入值及其控件描述，不生成预填 `value`。项目或布局出现 `VERSION_CONFLICT` 时，重新读取最新内容和版本，再基于最新稿合并改动。

## 在原项目挂载一页

设计稿传入 `document`。使用 `action=export`、`engine=rhino|quickjs|node`、`mode=component` 和 `pageId=mine`，将分段返回的 code 顺序拼成一个 CommonJS 模块。也可在工作室选中该页的任一控件，另存时选择引擎和「当前页组件」。保留 .ui.json 源稿供下次编辑。组件文件只含所选页面，业务放在项目里。

```js
// 在 UI 线程执行。Node.js 用 ui.runOnUiThread，QuickJS 先将容器挂到当前界面。
var mine = require("./mine.js").mount(container, {
  data: {libraryCount: "42", pureBlack: false},
  on: {
    history: function () { openHistory(); },
    pureBlack: function (e) { changeAppearance(e.checked); }
  }
});
mine.update({libraryCount: "43"});
// 移除组件时调用 mine.dispose()，项目的其他子视图仍保留。
```

首次接入需提供原生容器和 ID 到回调的映射。再次改稿时保留 ID 和控件类型，重新导出组件即可。组件不执行独立界面的演示动作。列表或动态绑定只导入一份模板占位，旧页中的 input、密码属性、checkbox 和 fab 可在 v2 查看。流式或嵌套布局的任意坐标改写会被拒绝，避免 translation 影响显示却不改变占位。原生代码动态创建的页面应使用组件接入。

**升级后请重新导出组件。** 布局和数据绑定代码会写进 CommonJS 文件。旧文件仍使用旧模板。要让绝对布局跟随容器变化，还需使用包含 `StudioComponentSizing` 的新版宿主。

### 缩窄容器和更新长文

以原稿宽 340dp、宿主内容宽 280dp 为例。用同一份 v2 稿依次调用下列操作，表中省略每次都要传的 `document`。

| 用途 | 其余参数 |
| --- | --- |
| 查目标页的布局 | `{"action":"validate","pageId":"mine","widthDp":280}` |
| 比较控件坐标 | `{"action":"preview","pageId":"mine","widthDp":280,"output":"table"}` |
| 用示例长文看首屏 | `{"action":"preview","pageId":"mine","widthDp":280,"output":"image","data":{"bodyText":"这里替换为实际长文"}}` |
| 导出组件首段 | `{"action":"export","mode":"component","engine":"rhino","pageId":"mine","widthDp":280,"offset":0}` |

`widthDp` 是目标内容宽度，原稿 `width` 仍为 340。挂载时优先使用父容器实测宽度减去左右内边距。首次尚未测量时，依次取 `mount(container,{widthDp:280})` 的宽度、导出时的 `widthDp`、稿件宽度。后续跟随实测内容宽变化。移除页面时调用 `mine.dispose()`，同时解除尺寸监听。

- 页面 `fitMode` 可选 `auto`、`proportional`、`width`。自动模式下，自由布局且没有自动高度项时等比缩放，其余页面按宽度重排。需要强制等比时用 `{"op":"update","id":"home","props":{"fitMode":"proportional"}}`。改好设计稿后重新导出组件。页面诊断及组件分段中的 `fitMode` 表示本次实际策略。
- `proportional` 以稿件宽度为基准，同步调整横纵位置、宽高、字号、内边距、间距和圆角，适合固定比例卡片。阅读界面可用 `width`，保留字号和纵向尺寸，让 `autoHeight` 文本换行。在 `column` 内使用 `fillWidth`，横向等分使用 `weight`。
- v2 所有控件都能声明 `action`。例如给整卡设置 `{"type":"setText","target":"status","value":"已打开"}`。单页导出默认只接业务事件。需要执行稿件动作时，给每次分段导出都传 `includeActions:true`。挂载时 `on[id]` 优先，未绑定时 `setText` 在组件内执行，跳页和关闭交给 `onAction(event)` 读取 `event.action`。组件不会自行关闭宿主。
- `input.text` 是提示，`input.value` 是初始字符串，可用 `data` 覆盖。请勿写入真实密码。内边距单侧优先，再按 `paddingX` 或 `paddingY`、`padding`、`inset` 依次取值，均为 0 至 96 的整数 dp。
- 原图预览使用 `dataMode:"partial"` 可跳过类型不匹配的示例值，按 ID 返回 `dataErrors`，默认 `strict`。预览表默认及上限均为 32 项。页面操作支持 `{"op":"movePage","id":"home","index":0}` 和 `{"op":"deletePage","id":"home"}`，保留至少一页，先处理指向待删页面的跳转。
- 离屏 `setText` 改变自动高度文本后，预览会先重排当前页，再判定后续点击和生成最终原图。跨页返回保留本次请求内的改动。若并发出图返回 `PREVIEW_BUSY` 且 `retrySameArguments:true`，请等当前预览完成后原样重试。
- 长文用 `text` 配 `autoHeight=true`，让 Android 按挂载的 `data` 和后续 `update()` 中的文字重新测量。下方按钮要随文本下移时，把它们放进 `layout="column"` 的同一父级。需要撑开的外层容器也设置 `autoHeight`，固定视口需要纵向滚动时用 `scroll=true`。绝对定位的后续控件仍保留原 y 坐标。预览高度为估算值，离屏 PNG 只显示当前视口。

### 窄屏标题与四向内边距

要让标题随可用宽度换行、最多显示两行，可在 v2 设计稿中使用下面的页面。将同一份 `document` 分别以 `widthDp=360` 和 `widthDp=280` 预览，检查标题末尾和下方说明的位置。

```json
{
  "version": 2,
  "pages": [{
    "id": "reading", "name": "阅读", "width": 360, "height": 320,
    "layout": "column", "gap": 8, "background": "#FFFFFF",
    "padding": 12, "paddingLeft": 20, "paddingRight": 16,
    "children": [
      {"id":"heading","type":"text","x":0,"y":0,"width":324,"height":24,"fillWidth":true,"size":18,"autoHeight":true,"maxLines":2,"ellipsize":"end","text":"这是一段较长的标题，缩窄窗口后会换行，超出第二行的部分将在末尾显示省略号"},
      {"id":"detail","type":"text","x":0,"y":32,"width":324,"height":32,"fillWidth":true,"text":"点开文章阅读全文"}
    ]
  }]
}
```

- 页面、容器与控件均可设置 `paddingLeft`、`paddingTop`、`paddingRight`、`paddingBottom`。按物理方向分别使用 0 至 96 的整数 dp。缺省方向继承轴向或通用内边距。显式设置 0 可单独取消一侧的内边距。示例的上下内边距各 12dp，左右分别 20dp 和 16dp，360dp 页面可用宽度为 324dp。
- 仅 `text` 支持 `maxLines`（1 至 64 的整数）与 `ellipsize`（`end` 或 `none`）。设置行数上限后默认在末行末尾显示省略号。设为 `none` 可隐藏省略号，超出的文字仍受行数和高度限制。
- `autoHeight=true` 让短标题只占实际行高。要显示完整长文，省略 `maxLines`，并为父容器留足空间或开启滚动。若固定高度只放得下一行，即使指定 `maxLines=2` 也不会自动撑到两行。
- 上述字段用于 v2 设计、预览和新导出。导入旧内联 XML 后，修改这些无法安全回写的字段会触发 `unsupportedFields` 并拒绝整批修改。可保留旧项目代码，按页导出组件再挂载。

### 按 ID 更新数据

`mount(container,{data:...})` 和 `mine.update({...})` 先检查整批 ID 和值，再写入控件。未知 ID 或值类型错误会拒绝整批，例如 `mine.update({libraryCount:"43",pureBlack:"false"})` 会报错，原计数保留。将 `"false"` 改成布尔值 `false` 后再提交。程序更新不触发业务点击，使用 `mine.get("libraryCount")` 可以取得原生控件回读结果。

| 控件 | 接受的值 |
| --- | --- |
| `switch`、`checkbox` | 布尔值 |
| `progress`、`slider` | 0 至 100 的整数，含两端。`35.5` 和 `"35"` 均被拒绝 |
| `text`、`input`、`button`、`materialButton`、`fab` | 字符串或有限数值。转换后的文本最多 512 个 UTF-16 码元，不能包含空字符或不完整的代理对 |
| `image` | 本地资源名、绝对路径或空字符串 |
| `group`、`card`、`divider` | 不可当作值控件直接写入 |

### 校验和预览

- 在 v2 保留原整数尺寸和 x/y。页面、group 或 card 可设 layout 为 row、column 或 absolute，gap 与 padding 为 dp。主轴剩余空间按 weight 比例分配。fillWidth 拉伸宽度，autoHeight 按内容估算高度。scroll 启用纵向滚动。主题写在顶层 `"theme":{"accent":"#2959AA"}`，颜色用 `"$accent"` 引用。用 edit 的 `{"op":"setTheme","props":{"accent":"#173565"}}` 调整。
- `validate` 的结构错误返回 `valid=false` 和 `errors`。结构校验覆盖全稿，`valid=true` 后还要看 `layoutOk`。默认 `layoutScope=document` 汇总全稿布局，指定 `pageId` 则只报该页的告警。表格、原图预览和组件导出均为 `layoutScope=page`。原图模拟跳转后以实际展示页为准。三种操作的 `widthDp` 范围为 240 至 800，缺省采用稿件宽度。
- `warnings` 中的 `OUT_OF_BOUNDS`、`OVERLAP`、`SMALL_TOUCH_TARGET` 分别指越界、重叠和不足 48dp 的点击区。用 `pageId` 和 `id` 定位，重叠时另看 `otherId`。隐藏子树不参与检查。滚动内容按自身内容区检查，有意重叠时可给相关控件设 `allowOverlap=true`。至多返回 64 项，最后一项有 `truncated=true` 时还有省略。
- `export(mode=component)` 有告警仍返回源码。每段都有 `pageId`、`widthDp`、`widthMode`、`layoutOk`、`written=false`，仅首段带 `warnings`。续段的 `warningsOffset=0` 指向首段。请保持 `document`、引擎、页、宽度和模式不变，按 `nextOffset` 续读，直至 null。只拼接 `code`。检查 `layoutOk=false` 的原因后再挂载。
- `preview` 默认返回表格，absoluteX 和 absoluteY 从页面起点算，包含父级内边距。传 `output=image` 时由 Android 真机离屏生成原始 PNG，不分页。可设 `data={"libraryCount":"42","pureBlack":false}` 和 `clickId=history`。MCP content 中读取 image，结构化结果中读取 click、像素宽高和 placeholderIds。模拟点击只回报设计动作或回调 ID，核对真实业务仍需挂载到项目。预览不打开 Activity、不执行项目代码、不读取指定绝对路径的图片。超过内存上限的页面会报错，不会偷偷降采样。
- `edit` 设 includeDocument=false 可取 changes 中的 ID 和属性，保留本地稿件再发下一次操作。与动作无关的 version、includeDocument 会被忽略。其他未支持的参数仍会报错。

## 给 AI 的快捷指令

> 用 `ui_studio` 设计首页和设置两个页面。传 `{"version":2}` 读取规则和样例。首页显示“等待检测”，点“模拟检测”后改为“发现 2 个目标”。设置页加入提醒开关和阈值滑块。用 validate 校验，再用 preview 分页核对控件、按钮目标和返回首页的动作。通过后只 submit 一次，告诉我标题和稿件 ID。不要改文件或运行脚本。

手机打开「编程器 → 其他 → 界面工作室」。在自由设计页点「更多 → MCP 收件箱」，旧版纵向模板可直接点「MCP 收件箱」。对照「当前设计」和「MCP 来稿」，点击「应用此页」才会载入整份设计。需要脚本时再点「另存」，选择引擎和保存位置。

## 修改旧脚本并保留业务

1. 读取要编辑的完整脚本，调用 `ui_studio`，传 `action=import_script`、`version=2` 和 `source` 原文。保留原始字节及返回的 `document`。
2. 用 `edit` 调整坐标和属性。例如 `{"op":"update","id":"bump","props":{"x":72,"y":218,"width":196,"height":60}}`。继续操作时传最新的完整设计稿。
3. 传 `action=rewrite_script`、原始 `source` 与最新 `document`。拼接每段的 `code`，下一段沿用相同的源代码和设计稿并传 `offset=nextOffset`，直至 `nextOffset=null`。核对文件仍与读取时一致后另存副本，再由用户决定是否运行。返回 `preserved=true` 表示生成了保留业务的副本，`written=false` 表示未写盘。
4. 原 ID、类型、事件和来源需能确认。遇到删除、动态绑定、动作冲突等错误时先报告冲突。禁止自动改用 `export` 覆盖原文件。未修改的原文也用于工作室标记脚本的模板校验。

**v2 稿回写旧内联 XML 时**，`rewrite_script` 会将颜色引用解析为字面值。例如 `"theme":{"brand":"#3578F6"}` 配合 `"color":"$brand"` 会将对应文字色写为 `#3578F6`，不会把变量名传给 Android。未定义的主题色会被拒绝。保留带主题的设计稿，换色后重新生成副本。

旧内联 XML 用 v2 稿件回写时，检查首段 `appliedFields`、`designOnlyFields`、`unsupportedFields` 和 `skippedReasons`。模拟 `action` 留在设计稿，原监听器照常保留。可安全映射的卡片圆角等会写回。普通按钮的 `radius`、被绑定保护的圆角或无法映射的渐变会按 ID 列出跳过原因和替代办法，其他安全修改仍可写入副本。每组最多 32 项，`fieldsTruncated=true` 表示有省略。无法安全映射的布局改动（如 `layout`、`gap`、`autoHeight`）仍整批拒绝，请撤回冲突或导出组件。

## 调用

轻量地址 `/mcp/core` 和完整地址 `/mcp` 都提供 `ui_studio`。升级后重连并刷新工具列表。用 `tool_schema({"tool":"ui_studio"})` 读取参数定义，用 `learn_aijspro_skill({"section":"界面工作室"})` 读取随包说明。

第一次按需要选择模板。传 `{"version":2}` 取多页自由布局，传空参数 `{}` 取 v1。查询规则或导入脚本可指定版本，编辑时按设计稿自动识别。

```json
{
  "jsonrpc": "2.0",
  "id": 1,
  "method": "tools/call",
  "params": {"name": "ui_studio", "arguments": {"version": 2}}
}
```

读取 `result.structuredContent.data` 中的 `sample`、`rules` 和 `editRules`。以下示例仅展示 `arguments`。**每次传完整设计稿**，用返回的 `document` 作为下一次输入。多次调用不会自动共享底稿。

## 修改 v2 页面

下面的调用将首页标题改成“设备检测”。可先原样试用，再替换成上一轮返回的完整稿件。

```json
{
  "action": "edit",
  "document": {
    "version": 2,
    "pages": [{
      "id": "home", "name": "首页", "width": 340, "height": 560, "background": "#F5F7FB",
      "children": [
        {"id": "title", "type": "text", "x": 16, "y": 20, "width": 308, "height": 48, "text": "首页", "size": 24},
        {"id": "exit", "type": "button", "x": 16, "y": 80, "width": 308, "height": 50, "text": "关闭", "action": {"type": "close"}}
      ]
    }]
  },
  "operation": {"op": "update", "id": "title", "props": {"text": "设备检测"}}
}
```

查看结果时把 `action` 改成 `preview`，传回修改后的 `document`，去掉 `operation`。工具在 `pageIds` 中列出页面，缺省选择第一页。指定 `pageId` 可切换页面。每次按父节点在前、子节点在后的顺序返回至多 32 个控件，可用 `limit` 指定 1 至 32 个。`controls` 和 `buttons` 统计整稿，`total`、`offset` 和 `nextOffset` 只统计所选页。把 `nextOffset` 传回 `offset` 继续读取，换页时从 0 开始。

预览中的 `parent` 标明直接父节点，`x` 和 `y` 为相对坐标。开关、复选框、滑块和进度条配置的 `checked`、`value` 反映设计稿初始值。要读取正在运行的真实界面，请用节点分析工具。

### 一次编辑一个操作

以下对象放在 `operation` 中。每次都根据最新设计稿核对 ID，特别是复制后生成的新 ID。

| 用途 | 示例 |
| --- | --- |
| 增加控件 | `{"op":"add","parent":"home","node":{"id":"hint","type":"text","x":16,"y":146,"width":280,"height":40,"text":"就绪"}}` |
| 改位置或文案 | `{"op":"update","id":"title","props":{"x":20,"text":"控制面板"}}` |
| 换父容器或调整顺序 | `{"op":"move","id":"exit","parent":"home","index":0}` |
| 复制 | `{"op":"duplicate","id":"title"}` |
| 删除 | `{"op":"delete","id":"exit"}` |
| 添加页面 | `{"op":"addPage","page":{"id":"settings","name":"设置","width":340,"height":560,"background":"#F5F7FB","children":[]}}` |

`move` 使用从 0 开始的最终位置，保留相对坐标。跨页面移动要检查原来的按钮目标。锁定控件或父容器时，先单独用 `update` 设置 `"locked":false`。只有 `submit` 会新增收件箱来稿。若打算继续编辑，请保留缺省的 `includeDocument=true`。

### v2 设计约束

- 整稿不超过 128 KiB，可含 1 至 8 页、总计 128 个控件，最多嵌套 6 层。页面和控件共用 ID 空间，每个 ID 唯一且匹配 `[A-Za-z][A-Za-z0-9_]{0,31}`。
- 页面宽 240 至 800，高 240 至 2400。控件的 `x`、`y` 在父容器内容区内相对定位，取 0 至 2400，`width`、`height` 取 8 至 2400。使用整数 dp。
- 控件支持 `text`、`button`、`input`、`switch`、`checkbox`、`slider`、`progress`、`image`、`card`、`group`、`divider`、`materialButton`、`fab`。容器 `card` 和 `group` 必填 `children` 数组。图片使用本地资源名或绝对路径，滑块和进度条的 `value` 为 0 至 100 的整数。
- 所有控件可带 `action`。关闭用 `{"type":"close"}`，跳到已有页面用 `{"type":"page","target":"settings"}`，修改本页文本用 `{"type":"setText","target":"title","value":"就绪"}`。

## 使用已有的 v1 纵向模板

下面是完整 v1 预览请求。要转换为自由布局，保留 `document` 并把 `action` 改成 `upgrade`。

```json
{
  "action": "preview",
  "document": {
    "version": 1,
    "root": {
      "type": "vertical",
      "padding": 16,
      "background": "#F4F3FF",
      "children": [
        {"type": "text", "id": "status", "text": "等待检测", "size": 20, "color": "#242139"},
        {"type": "button", "id": "detect", "text": "模拟检测"},
        {"type": "button", "id": "exit", "text": "关闭"}
      ]
    },
    "actions": [
      {"source": "detect", "event": "click", "type": "setText", "target": "status", "value": "发现 2 个目标"},
      {"source": "exit", "event": "click", "type": "close"}
    ]
  }
}
```

此例的 `controls` 为 3，`buttons` 为 2。核对 `preview` 中的 `detect` 指向 `status`。交稿时保留同一份 `document`，将 `action` 改为 `submit`，可再添加 `"title": "检测面板"`。返回 `status=queued`、`id` 和 `title` 表示收件箱已收到。用户是否已应用或运行，需要另外确认。

## 十种脚本设计操作

| action | 输入 | 结果与范围 |
| --- | --- | --- |
| `schema` | 可省略 action，可选 `version` | 支持的版本、操作名、规则和完整样例 |
| `upgrade` | v1 `document`，稿件内没有 version 时传顶层 `version=1` | 将旧模板转换成可编辑的 v2 稿件 |
| `edit` | v2 `document` 和 `operation` | 返回修改后的完整 v2 稿件，保留原文件 |
| `validate` | `document`，v2 可选 `pageId`、`widthDp` | 先看 valid、errors，再看 layoutOk、warnings。语法错误或不支持的版本会返回工具错误 |
| `preview` | `document`，可选 `output`，v2 或原图可选 `pageId`、`widthDp` | v2 table 支持 offset、limit，v1 和 v2 image 支持 data、clickId |
| `import_script` | `source`，可选 `version` | 从脚本或 JSON 提取设计。旧脚本建议传 `version=2` 读取坐标，原业务代码保留在调用方 |
| `rewrite_script` | `source`、`document`，可选 `offset` / `limit` | 从 dev-1742 开始，按原脚本保留业务并返回副本代码。不会自动保存或执行 |
| `import_stitch` | `source`，可选 v1 或 v2 `document` | 静态 HTML 转换为独立布局。DESIGN.md 将样式应用到指定底稿，v2 保留各页面、控件坐标和动作。多套样式取第一套。未传底稿时默认返回 v1 |
| `export` | `document`、`engine`，可选 `mode`、`offset`、`limit` | 默认 standalone，v2 单页组件传 `mode=component`、`pageId`，可选 `widthDp`。分段返回源码，不创建文件或运行脚本 |
| `submit` | `document`，可选 `title`、`engine` | 每次新增一份收件箱来稿。标题最多 50 个 UTF-16 单元，不含控制字符。默认由工作室选择引擎 |

### 导入现有内容

```json
{
  "action": "import_stitch",
  "source": "<h1>设备检测</h1><button>开始</button><button>关闭</button>"
}
```

两种导入都用 `source` 传正文，UTF-8 上限为 256 KiB。传路径或 URL 不会自动读取内容。ZIP 请在手机「Stitch 导入 → 选择文件」打开。导入后先看 `summary` 中的简化提示，再根据返回的 `document` 调整动作。只看摘要和计数时可设 `includeDocument=false`。

### 源码分页

`engine` 可选 `rhino`、`quickjs`、`node`。兼容名 `nodejs`、`node24` 都映射到 `node`。首段 `offset=0`，每次保持设计和引擎一致，按顺序拼接 `code`。使用返回的 `nextOffset` 读取下一段，为空时结束。总长度 `total` 与偏移都按 UTF-16 码元计算。

`limit` 默认为 4096，范围为 1 至 8192。服务会避开代理对边界。指定 1 时，一个表情字符可能占 2 个码元。自行按字节数推进会导致重复、漏字或参数错误。

## v1 交稿前检查

- `document` 可传对象或 JSON 字符串，上限为 32 KiB。不要混入 Markdown 围栏、JS、表达式或多余字段。
- v1 只支持纵向布局。内边距为 0 至 48 的整数，控件数为 1 至 24，类型为 `text` 或 `button`。ID 必须唯一并匹配 `[A-Za-z][A-Za-z0-9_]{0,31}`。
- 文字最多 512 个 UTF-16 码元，按钮文字不能为空。可选字号取 12 至 32 的整数，文字色和背景色用 `#RRGGBB`。
- 每个按钮都有且只有一个 `click` 动作。`setText` 必须提供 `value`，并让 `target` 指向文本控件。`close` 只需 `source`、`event` 和 `type`。
- 收到工具错误时根据返回提示修正字段再校验。收件箱最多 8 份，满时请先在手机应用或删除旧稿。若交稿时网络中断，请先查看手机收件箱，避免重复提交。
