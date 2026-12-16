# viewhost

把本进程的 Activity / Dialog / PopupWindow 视图搬进悬浮窗，读控件树、派发触摸、填字、截图，可随时还原。
不需要无障碍 / root / 截图授权。

| 文件 | 职责 |
|---|---|
| `service.js` | 服务本体，独立引擎启动 |
| `api.js` | 客户端 + MCP 工具层（`dev_vh` / `dev_snap`） |
| `example.js` | 调用示例 |

## 用法

```js
// 起服务：dev_script(path=".../viewhost/service.js", wait=false)
var vh = require(".../viewhost/api.js");
vh.ensure();                                      // 冷启动；已在跑则零开销
vh.ask("launch", { file: "/sdcard/app/main.js" }); // 起脚本并托管
vh.ask("query");                                  // 读控件树
vh.ask("tap", { text: "确定" });                  // 真实触摸
vh.ask("setText", { text: "账号", value: "abc" });
vh.ask("snap", { path: "/sdcard/a.jpg" });        // 零权限截图
vh.ask("exit");                                   // 还原 + 关窗
```

## 指令

| 指令 | 参数 |
|---|---|
| `state` | — |
| `host` / `unhost` / `restore` | `name` / `file`（unhost 优先精确匹配，`restore` 全量） |
| `query` | `max` 1500（上限 5000） |
| `tap` | `text` \| `x,y` \| `longPress` \| `holdMs`（上限 10000） |
| `swipe` | `x1,y1,x2,y2` |
| `setText` | `text` \| `index`，`value` 必填 |
| `snap` | `whole` \| `format` png/jpeg \| `path` \| `maxWidth` |
| `resize` / `zoom` / `fit` / `bar` | `w`/`scale` 最小 420dp · `zoom` 0.15~1 · `fold` true/false/0/1/`"toggle"` |
| `launch` | `file` `name` `host` `wait` 30s `reload` `exit_on_double_back` |
| `key` | `value` home/back/enter/del/tab/up/down/left/right/esc \| `code` |
| `start` / `finish` / `hostWindow` | `cls` / `name` · `index`/`cls`，可选 `wait` 秒 |
| `banwake` | `on` \| `mode` opaque/translucent（持久化） |
| `wake` / `kill` / `exit` | — |

`host` `query` `snap` `tap` `setText` `swipe` `key` 支持 `file` 参数定位同名脚本。

在 `service.js` 中设置 `autoWin = false` 后，仍可用 `vh.ask("hostWindow", {cls: "DecorView", wait: 2})` 手动托管一个 Dialog。也可给出窗口表的 `index`。省略 `wait` 时立即查找，传入时等待窗口与内容就绪，最长 120 秒，受请求剩余时间限制。选定窗口后若窗口关闭，会停止等待，避免误搬替换它的新窗口。已登记的 live 弹窗保持直连。

## 配置

### 通信

| 键 / 常量 | 值 | 说明 |
|---|---|---|
| `viewhost.req.<seq>` | — | 请求 |
| `viewhost.res.<seq>` | — | 回包 |
| `viewhost.wake` | nanoTime-seq | 唤醒哨兵，值变才扫 |
| `viewhost.lease` / `.ts` | ms 时间戳 | 单实例租约 |
| `viewhost.transMode` | `"0"`/`"1"` | 透明托管开关 |
| `vh_exit_<path>` | `"0"`/`"1"` | 双击返回退出标记 |
| 指令过期 | 60000 ms | 超时丢弃 |
| 回包清扫 | 10000 ms 一次，>60000 清 | 按 `ts` 不按 seq |
| 租约过期 | 2500 ms | 接管 |
| 租约续期 | 2000 ms | — |
| 客户端判活 | 10000 ms | `leaseFresh()` |

### 窗口

| 常量 | 值 |
|---|---|
| 初始宽 `W` | 648dp |
| 最小宽 | 420dp |
| 最大高 | 屏高 × 0.88 − 顶栏 |
| `zoom` 范围 | 0.15 ~ 1 |
| 缩放算法 | `min(W/最宽, 可用高/最高) × zoom` |
| 压暗层 | `0x99000000`（多托管项时插在最后一项前） |
| 边距 | 4dp（`clampWinPos`），初始定位 12dp / 160dp |

### 遍历

| 常量 | 值 |
|---|---|
| `WALK_MAX` | 1500 节点（`query` 默认上限） |
| `query.max` 上限 | 5000 |
| `WALK_MAX_DEPTH` | 60 层 |
| `_idNameCache` | 200 条 |
| 文本截断 | 40 字（`_full` 保留全文） |
| `screenSize` 缓存 | 500 ms（303μs/次 → 0，拖动时每帧都调） |

### 触摸

| 常量 | 值 |
|---|---|
| 普通点击 UP 延时 | 60 ms |
| 长按默认 | 600 ms（`longPress:true`） |
| 长按上限 | 10000 ms |
| 滑动 | 14 步 / 260 ms |
| 拖动阈值 | 24px（顶栏）/ 4dp（缩放角） |

### 截图

| 常量 | 值 |
|---|---|
| 像素上限 | 24000000（超限自动降采样） |
| JPEG 质量 | 85 |
| 默认格式 | jpeg（`.png` 后缀或 `format:"png"` 才走无损） |

### 时序

| 常量 | 值 |
|---|---|
| 主循环间隔 | 25 ms |
| 扫 Activity | 1000 ms |
| 扫弹窗 | 每拍（先比条目数，变了才算 identityHashCode 指纹） |
| `sweepOrphanWins` | 2000 ms |
| `sweepZombieActivities` | 5000 ms，观察 6000 ms |
| `awaitHosted` | host 5000 / launch 4000 ms |
| `launch.wait` 默认 | 30 s（静默窗 30000 ms） |
| `waitActStopped` | 700 ms |
| `ensure()` 冷启 | 25 次退避，150ms ×1.6 封顶 1500 |

### 标记

| 常量 | 值 | 用途 |
|---|---|---|
| `TAG_HELD` | `0x7f0f0f01` | content 上「视图已搬走」锚点 |
| `TAG_PH` | `0x7f0f0f02` | 占位牌 |
| `TAG_TOUCH` | `0x7f0f0f03` | 我们的触摸监听器 |
| `TAG_TOUCH_ORIG` | `0x7f0f0f04` | 被覆盖前的原监听器 |

## 约束

1. 尺寸只有一个自由度：宽 `W`，高恒为「内容高 × 缩放比」。排布只有 `layout()`，签名不变时只改 scale/LP。
2. 视图操作必须走 `post()` / `onWinAnim()`；关键路径用 `tryLog()` 不用空 `catch`。
3. Java 对象身份用 `akey()`（identityHashCode），不能 `===`。
4. 屏幕尺寸用 `screenSize()`，不用 `device.width/height`（不随旋转更新）。
5. 递归必须带深度上限 —— `StackOverflowError` 是 `Error`，`catch(e)` 抓不住，会杀掉 `:script` 进程。
6. `CMD[op]` 查表必须 `hasOwnProperty`（`op:"toString"` 会命中原型链返回假成功）。
7. 参数非法必须报错，不能静默用默认值（`fold:"abc"` 曾被当成 false、`max:"abc"` 曾被当成 1500）。
8. 窗口位置必须 `clampWinPos()`；宽度接近屏宽时 `x` 钉死为 0。
9. 拖拽/缩放手柄：只在 `ACTION_DOWN` 后处理 `MOVE`，`UP`/`CANCEL` 清状态。
10. 监听器要摘，且记住挂时的 observer（detach 后 `getViewTreeObserver()` 返回新对象）。
11. 生命周期回调分档：`PreCreated`~`PreResumed` 只抹 alpha，`Resumed` 后才 `moveTaskToBack`。
12. **UI 线程要判断再投递**：`runOnUi(fn)` 检测当前是否已在主线程，是就直接执行。
    无脑用 `onUiSync` 会让「本来就在 UI 线程」的调用方自己等自己，必然超时
    （实测 `cleanZombieWins` 因此从来没成功清过任何窗口）。

## 边界

- 横屏未实测（`Display.getSize()` 已改，AutoJS Activity 固定竖屏无法验证）。
- 反射依赖：`ActivityThread.mActivities`、`WindowManagerGlobal.mViews/mParams`、
  `View.mListenerInfo.mOnTouchListener`、`ScriptExecuteActivity.mScriptSource`。
- `sendTouch` 默认 DOWN/UP 同一 `eventTime`；长按走 `tap{longPress}` 路径（两次独立投递，共享 `downTime`）。
- `setText` 触发 TextWatcher 1 次；逐字输入用 `key`。

## 易错点

| 场景 | 要点 |
|---|---|
| 弹窗类型 | 必须含 `TYPE_APPLICATION_OVERLAY(2038)`，否则 AutoJS 的 Dialog 扫不到 |
| 移出屏幕 | 必须 `gravity = TOP\|LEFT` + `x=-5000` + `alpha=0`（`CENTER` 时 `x` 是相对偏移） |
| 弹窗压暗 | 必须清 `FLAG_DIM_BEHIND`（WMS 层面，与窗口位置无关） |
| 内容判定 | `contentOf` 跳过占位牌和 `ViewStub`，否则幽灵项跨重启存活 |
| scroll 残值 | 用 `\|scrollX\| ≤ 自身宽度` 判（`compute*ScrollRange` 400μs/次，慢 150 倍） |
| 遍历截断 | `walk` 到上限不能 return，要「继续递归但不收集」 |
| 文本查找 | 三级评分：完全相等 +100、可点击 +50、可见 +20；空字符串必须拦掉 |
| 假阴性 | `launch`/`host` 大树要等 4-5s + 超时后复核托管区内容 |
| `resize` | 必须同步等 `layout()` 跑完，`relayout()` 只是 post |
| `snap whole` | 底色取 `win.root` 自己的，不能用内容视图的 |
| 僵尸弹窗 | 判据「`reg` 无人认领 + content 全是占位牌」；`isAttachedToWindow`/宿主存活/`getParent()===wrap` 都会误杀 |
| 僵尸 Activity | 判据「`it.file` 不在 `engines.all()` + 未 hosted/everHosted + 已 stopped + 6s」 |
| 弹窗闪烁 | `FLAG_DIM_BEHIND` 是系统在 `show()` 时加的，只能事后清；清得越早闪越短。
  用 `postAtFrontOfQueue` 插队（46ms），别用普通 `post`（150ms），更别延后清（屏幕会一直暗） |
| DIM 压错对象 | 弹窗移到 `x=-5000` 后仍在 Z 序最上层，DIM 压的是**浮窗和整屏**，不是弹窗背后的 Activity。
  保留 DIM 会让屏幕一直暗（实测 `#ff080607`），必须清 |
| 点按闪屏 | `ACTION_DOWN` 里调 `win.disableFocus()` 会让 WMS 重新合成整屏。
  浮窗本就默认不持有焦点，非输入框不需要还焦点 —— 这段已删 |
| 焦点切换 | `setWinFocus` 有 16ms 防抖；`requestFocus`+`setWinFocus`+`kickKeyboard` 三连统一走 `focusEditText()` |
| 弹窗残留 | 登记新窗口前先查 content：全是占位牌 → 上一任空壳，清掉不登记（否则永久残留） |
| `removeViewImmediate` | 视图已 `isAttachedToWindow()===false` 时调它会抛 `IllegalArgumentException`，要先判 |

## 内部辅助函数

改代码时先看有没有现成的，别重复造：

| 函数 | 用途 |
|---|---|
| `targetItem(o)` | 取指令目标界面项（`name`/`file` 精确找，否则当前项） |
| `nodePos(root, ox, oy, pv)` | 算 View 在内容坐标系的位置/可见性。**返回复用对象**，必须立刻读走 |
| `eachPopupWin(visit)` | 遍历候选弹窗窗口（筛 `type=2038` / `DecorView` / 有 content），倒序 |
| `isWinOwned(v)` | 窗口是否被 `reg` 里**真在托管**的项认领（`hosted` 且 `wrap` 挂在 `hostArea` 下） |
| `countPlaceholders(cv)` | 数 content 的子视图数和占位牌数 → `{cnt, phs}` |
| `dropPlaceholderWin(v, cv, label)` | 清占位牌 + 移除窗口（自动处理线程和 attached 判断） |
| `runOnUi(fn)` | 在 UI 线程执行并同步拿结果；**已在 UI 线程就直接跑** |
| `focusEditText(et)` | 输入框拿焦点 + 抢窗口焦点 + 踢键盘（三步缺一不可） |
| `awaitHosted(it, ms, tag)` | 等托管完成 + 超时复核托管区内容 |
| `setActAlpha(a, alpha)` | 设 Activity 窗口 alpha |
| `bringToFront(a)` | 把 Activity 的 task 拉到前台 |
| `dropItemListeners(it)` | 摘焦点/触摸/弹窗 detach 监听（**必须在摘视图之前**） |
| `findWinItemByIndex(idx)` | 按窗口下标找已登记的 win 项 |
| `findFreshItem(before, nameKey)` | 在 `reg` 里找「新面孔」 |
| `execTargetScript(file, exitOnDb)` | 起目标脚本（主路径和重试路径共用参数） |

## 改完代码

同步两份（`AjMcp/autojs-mcp` 与 `MT2/mcp/autojs-mcp`）+ 强制重启服务。
`api.js` 的 `DIR` 自定位优先取「已在运行的实例」，不重启测出来全是旧行为。

---

## DP 修复（2026-12-14，T01–T16）

本次针对独立脚本版做了四批修复，**客户端（api.js）与服务端（service.js）必须成对更新**，旧客户端不能绕过新校验。

### 行为变更（会拒绝旧版会「误操作」的调用）

| 旧行为 | 新行为 |
|---|---|
| 同名 `service.js`/相似路径也可能被识别、停止 | 只认规范路径 + 服务身份一致的实例；`ensure/countInstances/kill` 共用判据；探活超时后复核租约/心跳/进度，恢复的实例不误停 |
| `launch` 把先到的 B/Dialog 认成 A；超时按文件全停重试 | 绑定本次 `ScriptExecution`→真实引擎→Activity；冲突/歧义报错；重试只处理本次实例并确认退出、剩余预算够才重试 |
| `prune` 会摘 live/从未托管/已还原内容；未知状态自动 finish | 只拆本实例实际拥有的承载关系；无归属/反射失败/枚举失败/正常切后台不清理；明确归属且确认已结束才回收 |
| 只给 `code:66` 却发 back；双返回误伤普通目标；24 框只搜前 21 框、index 被夹到末框 | 先解析键码/键名再处理 back；双返回只对 `exit_on_double_back` 目标；普通键按焦点/托管树路由；输入框全量搜索、index 严格校验、非法零写入 |
| 请求无期限，超时后排队任务仍执行；重复请求重复生效 | 请求带 `reqId`/期限（`sentMono+budgetMs`）；出队/UI 回调开头/副作用前重验；过期/取消/退出中零副作用；同 `reqId` 只执行一次；长按/滑动中按忙期续租 |
| 预检拒绝仍报托管成功；`hostWindow` 报 `reused:true`；`host:false` 空等 | 以真实挂载（`v→wrap→hostArea`+锚点+占位）为准：`hosted/mounted/drawn/reused` 分开；`hostWindow`/复用失败报错；`host:false` 不搬运不等待 |
| 失败不回滚；还原后丢监听/丢视图/覆盖原父级新内容；`restoreAll` 动无关 B | 首次改动前快照（父级/索引/LP/缩放轴心/alpha/背景/窗口参数）；失败回滚或保留可重试状态；`unhost/restore` 等真实 UI 结果；只还原本次改过的目标 |
| `exit` 先回 `bye` 再执行同批 tap；无 owner/代次 | `exit` 一旦出现即进入退出态：同批其余请求取消并回包；`bye` 只表示已接收（`accepted:true`）；收尾顺序：注销回调→还原→drain→关窗→清排队→释放租约（按实例身份，旧回调不能清新租约） |
| 滑动在一个 UI 任务里瞬发全部 MOVE；长按异常被吞 | 滑动按真实时间逐帧派发（保持 downTime，异常/取消补 CANCEL 并回收）；长按/滑动异常明确报错，不补单击、不报命中成功 |
| 滚动坐标按自身 scroll 减且「超一屏归零」，`editAt` 另一套 | `walk/nodePos/findByText/editAt` 统一：父级可见原点 + left/top，下降时减父级有效滚动（`canScroll*` 验证，容忍跨视口滚动）；隐藏同文项默认不抢可见可点目标，显式 `offscreen:true` 才参与 |
| 截图共用 `hosted.png`、全解码、丢图仍报成功 | 每请求独立临时文件+成功后发布；按尺寸估算像素/字节预算（默认 24M 像素 / 96MB，可 `maxPixels`/`memBudgetMb`/系统属性覆盖）再降采样；压缩/写文件/读取/解码/回传分阶段报错，绝不把无图当成功；`path`/`keep` 保留语义 |
| 弹窗首次空 content 后数量不变不再看；同数替换漏检；自动弹窗先藏后拒 | 空 content 保留待复查（强制复扫）；按窗口身份指纹识别同数替换；自动弹窗先预检再决定隐藏；多 live 弹窗仅在最后一个关闭时恢复折叠 |
| `state` 只有宿主汇总；`dev_vh` schema 缺字段 | `state` 增加 `hostState/hostError/translucent/hidden/live/liveCount/directCount/transparent/busy/targetId`；`dev_vh`/`dev_snap` 声明并校验 `force/mode/maxWidth/keep/targetId/offscreen/wait/maxPixels/memBudgetMb` 等；`fmt("state")` 同步展示 |

### 期限与预算

| 项 | 值 |
|---|---|
| `launch.wait` | 默认 30s；须有限正数；上限 120s |
| `ask` 默认预算 | 一般 op 30s；`launch` 默认 `2×wait + 8s`（覆盖首次等待+一次可执行重试+收尾）；`tap` 长按 `max(30s, holdMs+8s)`；上限 180s（`_CFG.VH_MAX_BUDGET_MS` 可配） |
| MCP/call/直调 ask | 共用同一套期限语义；显式更短 `timeoutMs` 直接生效、不被延长 |
| 忙期（lease） | 长按/滑动/截图/launch 等待期间写 `busyUntil` 并续租；普通心跳不清忙期；`state.busy` 可查 |
| 截图预算 | 默认 24M 像素 / 96MB；超过先降采样（`downscaled/origW/origH` 如实回包）；`maxPixels`/`memBudgetMb` 或系统属性 `viewhost.snap.maxPixels` / `viewhost.snap.memMb` 可调 |
| 截图期限 | 服务沿用请求忙期，压缩超时会放弃发布临时文件。`dev_snap` 和 `dev_vh` 的回图共用启动与截图的请求期限。原生编码调用无法中途打断，超时返回时会丢弃回图，按 `path` / `keep` 规则清理或保留原图 |
| 布局重建 | 正在重建或检查期间布局发生变化时，在 UI 线程复核挂载。复核超时保留托管状态，清扫推迟到后续检查 |

### 测试与证据

- `tests/batch1.test.cjs`（T01–T04，16 用例）、`tests/batch2.test.cjs`（T05–T08）、`tests/batch3.test.cjs`（T09–T13）：Node 隔离模拟；`node tests/batchN.test.cjs`。
- 完整文件用 Rhino 编译（`Context.compileString`，不执行整份含 E4X 源码）；真机 Rhino 离屏与端到端项另记。
- 验收对照见 `验收对照-修复结果.csv`；无真机验证的项明确标「待离屏/端到端」，不以模拟通过冒充发布通过。

### 兼容与旧入口

- 保留旧入口与共享通道（`vh*.js`、`lib/`、`snapshow.js`），不移动不删除；`require("./api.js")` 导出 `ask/ensure/DEFS/isTool/handle` 不变。
- 旧字段保留并增量添加；`dev_snap` 默认仍 JPEG（显式 `format:"png"` 或 `.png` 路径走 PNG）。
- 需要悬浮窗权限（建浮窗）；截图是「绘制同进程 View」，不需要截图授权/无障碍/root；缺权限不会替用户开启：`ensure()` 先检查 `floaty.checkPermission()` 并立即返回可操作提示，`call` 失败信息也会提示检查权限/路径/日志（见 example）。

### 真机验证（2026-12-15，MI 8 Explorer / AI.js Pro dev-1777）

独立脚本部署在独立测试目录（不覆盖手机上的正式脚本、不操作业务脚本），启动专用测试页后完成：

- **完整文件编译**：手机 Rhino `Context.compileString` 通过（service 230,578 字符 / 5,393 行；api 38,190 字符 / 766 行；SHA 与 PC 一致）。
- **端到端**：`ensure` 0.65s → `launch` 1.3s（`hosted/mounted/drawn`，`file` 正确绑定）→ `query` 21 节点 → `tap` 按钮后回读文本 → `setText` 回读 → `swipe` 14 帧/约 300ms 且 `consumed:true`、行坐标随真实滚动变化 → `snap` JPEG/PNG（1080×2160，约 100/129KB）→ `dev_snap{maxWidth:540}` 回图 540×1080（约 52KB）→ 弹窗自动搬移（926×457，`query` 含「取消/确定」，`tap("确定")` 命中 `MDButton` 并回读「状态: 弹窗确定」）→ 透明 live 弹窗（`folded:true`、`tap("取消")` 直接命中、关闭后折叠恢复并回读「状态: 弹窗取消」）→ `unhost`→`host`→`finish` → `exit` → 立即 `ensure` 重启单实例（0.8s）→ 再 `exit`（实例 0、租约清空）。
- **真机修正**：① `launch` 不再传 `viewhost_headless`（dev-1777 会把它路由到 production 的 LocalActivityManager 子 Activity，独立脚本版改用普通 `ScriptExecuteActivity`）；② `actScriptFile` 沿父类链找 `mScriptSource`；③ 顶层弹窗（win 项）存在时文本/坐标操作默认只作用于弹窗，不穿透点到背景页（需操作背景页显式传 `targetId/file`）；④ 默认目标/候选优先 live 顶层弹窗（`state.current` 仍保留旧语义）；⑤ `state.busy` 不再把 `state` 自身显示为忙；⑥ 悬浮窗权限预检与陈旧取消/回包标记清理。
- **真机观察（非缺陷）**：dev-1777 的 `dialogs.build` 用 `positive`/`negative`（不是 `positiveText`/`negativeText`，后者被忽略，按钮会空白）；MaterialDialogs 的 `MDButton` 文本可由 `query` 读取，但宽高/位置为 0×0（`MDRootLayout` 自绘），所以按文本命中按钮后用其自身控件派发触摸才可靠；托管弹窗经历过短时窗口替换（targetId 递增），最终无幽灵项/空框。

### r2 专项验证（小米 8，Android 15，dev-1778）

- `query` 在单次遍历中按 Java Class 复用控件类名。600 个文本控件和 1 个状态控件的测试页上，5 次完整查询耗时中位数从 4,146 ms 降到 685 ms。修改后末项点击三次，状态文字逐次变化，未漏项或重复。对照组使用同一部手机、同一份 dev-1778 APK、相同测试页和断言，仅替换服务脚本。这组耗时仅供该场景参考。
- 两个客户端同时启动仅产生一个服务。同一文件的两个界面可以按目标分别操作，退出同批的后续点击被取消。实测 Enter 按下与释放、10 秒长按、失焦取消、超过 17 秒的慢批次均正常。
- 关闭自动接管后，显式 `hostWindow` 可以选取弹窗，重复请求复用同一目标。两轮均触发原弹窗确认回调并移除目标。
- 在隔离副本模拟移出、占位和布局失败后，原视图可恢复并再次托管。压缩失败能保留旧文件，后续 JPEG 截图正常。发布文件不含故障注入代码。
- 1080×20000 的长页面在 16 MiB 位图预算下连续导出 3 张 475×8813 PNG。预算约束单张位图，进程还要容纳控件树、脚本引擎和编码缓冲。
- 仍需覆盖低版本 Android 生命周期、不同运行时的 CAS 路径、UI 线程冻结、死引擎以及设备旋转与布局重建同时发生的情况。

### 已知限制

- `finish` 需目标已托管：先还原再结束界面；未托管目标会被拒绝（避免结束无法证明归属的界面；未托管脚本请用 `host` 后再 `finish` 或宿主 stop）。
- `unhost`/`restore`/`finish`/`resize`/`zoom`/`bar` 已接请求期限；`launch` 的超时收尾仍可能占用剩余预算内的时间（过期会明确报错，不再谎报等待秒数）。
- 锁/租约在 `Properties` 无 `putIfAbsent/replace` 的运行时走 `setProperty` 回退路径（本机 dev-1777 即此路径，双客户端与旧退出回调用例通过）；有 CAS 的运行时走原子路径。
- 启动前预检依赖 `floaty.checkPermission()`；若宿主不提供该 API 则跳过预检，启动超时会提示检查权限/日志。

### 回退

- 服务与客户端成对回退到 `baseline/viewhost/` 的 `service.js` + `api.js`（及 README/example）；不要新旧混用（协议字段/语义不兼容）。
- 旧版 `scripts/viewhost` 运行时状态（`viewhost.lease.owner`、`viewhost.transMode` 等）与新版字段兼容；回退前先 `exit` 让当前实例完成收尾。
