# ViewHost 独立脚本版 · DP 修复交付记录（T01–T16）

> **r2 更新**　[最新真机结果与限制](2026-12-15_续接验收_dev-1778.md) · [独立脚本包](http://192.168.10.2:8080/viewhost-dp-20261215-r2.zip)。下文的哈希和待验清单属于首版。当前目录已更新到 r2，含弹窗手动登记、布局保护、截图期限与查询优化，111 项独立测试通过。

- 日期：2026-12-15（开发 12-14 晚～12-15 凌晨）
- 范围：独立脚本版 `脚本/viewhost/`（只改 `service.js`、`api.js`、`README.md`、`example.js` 与独立测试；不改 APK、AI.js Pro 内置 `viewhost_control`、虚拟屏、`脚本/托管工具/`、旧入口 `vh*.js`/`lib/`/`snapshow.js`）。
- 基线：`baseline/viewhost/`（service `66e64f03…`、api `d852369b…`）；未改动的交接材料仍在只读解压包。
- 最终产物：`service.js` 272,763 B / SHA-256 `346be90886169b5aeb8e116a919a9207f56bd69d02d2c329323b90c1f81cfffa`；`api.js` 46,167 B / SHA-256 `297cf630e5e5d3399bfe0fc7733e4feb240737f442eb5cdf5f4f21e50c834dd1`。
- 交付目录：[viewhost-dp-20261215/](viewhost-dp-20261215/)（含最终四文件、4 套测试、验收对照结果、补丁、真机证据与专用测试脚本）。开发副本：`output/viewhost-dp-fix-20261214/`。
- 结论：**四批 T01–T16 已实现；隔离回归 101/101 通过；PC 与手机 Rhino 整文件编译通过；MI 8 / AI.js Pro dev-1777 真机端到端（启动→托管→查询→点击/滚动/填字→截图/回图→弹窗搬移/透明 live→还原/finish→退出→立即重启）通过**。真机故障注入、多实例并发等专项仍列待验（见 §6），不以模拟通过冒充发布通过。

## 1. 交付物

| 路径 | 说明 |
|---|---|
| [viewhost-dp-20261215/viewhost/](viewhost-dp-20261215/viewhost/) | 最终 `service.js`、`api.js`、`README.md`、`example.js` |
| [viewhost-dp-20261215/tests/](viewhost-dp-20261215/tests/) | `batch1`（T01–T04，16）、`batch2`（T05–T08，30）、`batch3`（T09–T13，40）、`batch2-lead`（Lead 补充，15） |
| [viewhost-dp-20261215/验收对照-修复结果.csv](viewhost-dp-20261215/验收对照-修复结果.csv) | 44 条原对照逐条填写状态与实测证据（保留原 8 列） |
| [viewhost-dp-20261215/viewhost-dp.patch](viewhost-dp-20261215/viewhost-dp.patch) | 相对基线的统一补丁（`git apply --check` 通过；4 文件 +3025/−1175 行） |
| [viewhost-dp-20261215/device-evidence/](viewhost-dp-20261215/device-evidence/) | 真机 E2E 结果、编译/SHA、重启结果、页面与弹窗截图、专用测试脚本 |
| 本报告 | 批次改动、真机发现、审计响应、待验项、回退与复现 |

## 2. 最终验证结果

| 验证 | 结果 | 证据 |
|---|---|---|
| 隔离回归 batch1（T01–T04） | 16/16 | 交接目录 `tests/batch1.test.cjs` |
| 隔离回归 batch2（T05–T08） | 30/30 | 交接目录 `tests/batch2.test.cjs` |
| 隔离回归 batch3（T09–T13） | 40/40 | 交接目录 `tests/batch3.test.cjs` |
| Lead 补充回归（T05–T08/T13） | 15/15 | 交接目录 `tests/batch2-lead.test.cjs` |
| PC Rhino 整文件编译 | 通过 | service 230,578 字符 / api 39,841 字符（`Context.compileString`） |
| 手机 Rhino 整文件编译 | 通过 | service 230,578 字符、api 39,841 字符；SHA 与 PC 一致（`device-evidence/final-evidence.json`） |
| 手机端到端（E2E） | 通过 | `device-evidence/e2e-final.json`（49 步，`FATAL=null`） |
| 手机 exit→立即 ensure | 通过 | `device-evidence/restart-result.json`（814ms、单实例、state 干净、最终实例 0/租约清空） |
| 手机环境清理 | 完成 | 测试目录/临时图/临时属性已清，原 `viewhost-m8-20261117`、`_qa_vhd_*` 保留，`viewhost.*` 属性为空 |

### 真机 E2E 关键读回（MI 8 Explorer / dev-1777，专用目录 `脚本/viewhost-dp-test/`，不碰正式脚本与业务脚本）

- `ensure` 651–736ms；`launch` 1.3s（`hosted:true, mounted:true, drawn:true`，`file` 正确绑定，正向绑定链在 dev-1777 可用）。
- `query` 21 节点；`tap("点我开始")` 命中真实按钮并回读「状态: 已点击」；`tap("切换标题")` 回读标题变化；`setText` 回读「你好DP-123」。
- `swipe` 14 帧 / 298–347ms、`consumed:true`，行坐标 896→849、1241→1194（真实滚动；`滚到底部` 按钮可用）。
- `snap` JPEG 100,165B / PNG 129,208B（1080×2160）；`dev_snap{maxWidth:540}` 回图 540×1080、JPEG 52,748B（bounds + inSampleSize 生效）。
- 普通弹窗：自动发现并搬移（926×457，无幽灵/空框）；`query` 含「取消/确定」；`tap("确定")` 命中 `MDButton`，弹窗关闭并回读「状态: 弹窗确定」。
- 透明 live 弹窗：`liveCount:1`、`folded:true`；`query`/`tap` 默认指向 live 弹窗；`tap("取消")` 直接命中并关闭；关闭后 `folded:false`，回读「状态: 弹窗取消」。
- 弹窗打开时 `tap("点我开始")`（背景页按钮）被拒绝：「没找到文本…；当前顶层为弹窗，默认不穿透弹窗操作背景页」，未叠出第二个弹窗。
- `unhost`→`host`（`mounted:true`）→`finish`→`state` 空；`exit`（`bye:1, accepted:true, completed:false`）→立即 `ensure` 单实例→再 `exit`，最终实例 0、租约清空。
- 截图证据：[shot_page_final.jpg](viewhost-dp-20261215/device-evidence/shot_page_final.jpg)（页面含输入值/滚动列表）、[shot_dialog_final.jpg](viewhost-dp-20261215/device-evidence/shot_dialog_final.jpg)（弹窗含取消/确定）。

## 3. 分批改动摘要

### 第一批 · T01–T04（P0：先阻止误操作）
- **T01 认准实例**：`ensure/countInstances/kill` 共用规范路径 + 服务身份 + 租约判据；探活超时后复核心跳/进度/租约；只停自有引擎；陈旧租约（>3s）不再当健康；收尾中旧实例先等待不误停。
- **T02 绑定本次启动/目标**：`execScriptFile` 返回执行句柄→真实引擎→Activity 关联；`targetId` 消歧、`name+file` 同时匹配；未托管/越权目标统一拒绝；live 不进搬运/还原；`finish` 需已托管并先确认还原成功；重试只处理自有实例并确认退出。
- **T03 清理归属**：`prune` 只拆本实例实际拥有的承载关系；live/未托管/已还原/反射失败/枚举失败/正常切后台不误清；不按“全是占位牌”或瞬时脱离清窗；明确归属且确认结束才回收。
- **T04 按键与输入框**：`code`/`value` 先解析合法键码再判 back；双返回仅 `exit_on_double_back` 目标；普通键按焦点/托管树路由；24 框全量搜索、index 严格校验、写前同一控件/写后回读；`banwake` 全量校验零副作用。

### 第二批 · T05–T08（P0：托管、还原、超时和退出）
- **T05 统一期限**：`reqId`/`sentMono`/`budgetMs`/单调 deadline；`ensure` 冷启动、停旧、启动探测、排队、两轮等待、UI 提交与回滚共用同一预算；显式短期限直接生效；出队/UI 回调开头/副作用前重验；`ask/call/MCP` 同一语义；过期/取消结构化回包与一次性 CANCEL；`wait` 两端校验（默认 30/上限 120）；无图/pending 不报成功。
- **T06 挂载成功判据**：登记/搬运中/已挂载/live/还原中/失败 + 操作代次；`host/launch/hostWindow/自动弹窗/重建` 共用 `verifyItemMounted`（`v→wrap→hostArea`+锚点+占位）与 `mounted/drawn/reused/targetId`；预检拒绝不等待/不误报、`force` 仅本次布尔、`blockedFor` 绑定换树失效；`host:false` 不搬运不等待；布局临时项参与排布、失败不缓存 `lastSig`；`hostWindow`/复用未挂载不再报 `reused:true`。
- **T07 回滚与原样还原**：首次改动前完整快照；隐藏（透明转换失败且压后台抛错）、摘下/wrap/布局、放回、窗口参数失败均可回滚或明确可恢复失败；`unhost/restore` 等真实 UI 结果并校验窗口恢复；成功后才清锚点/占位/记录；原父级新增内容且锚点不匹配时拒绝覆盖；应用监听保留；`restoreAll` 只处理实际改过项并兜底恢复未登记隐藏 alpha；静默隐藏绑定本次目标、无归属不隐藏、`hideHost=false` 尊重。
- **T08 单实例/长任务/退出**：owner 带 `instanceId/gen/engineId/busyUntil`，获取/续租/释放按所有权校验；`poll` 每条命令前设有限忙期（4–60s）、结束显式清零；`state.busy` 仅在长任务显示；`exit` 同批其余请求取消并回包、`bye` 明示 `accepted:true, completed:false`；收尾顺序：注销回调→还原（逐项续租）→drain→关窗→按所有权取消请求→按实例身份释放租约；旧回调不清新租约；`ensure` 等收尾中旧实例释放后再启动。

### 第三批 · T09–T13（P1：截图、交互、弹窗、状态）
- **T09 截图**：原图保存与缩图回传分离；默认 JPEG（显式 `format:"png"` 或 `.png` 路径走 PNG）；每请求独立临时文件+成功后发布、只清自己的临时图；像素/内存预算（默认 24M px / 96MB，`maxPixels`/`memBudgetMb`/系统属性）→先估算再降采样；compress/写文件/读取失败分阶段；API 侧显式同格式且不缩放时直接复用原编码，缩放走 `inJustDecodeBounds`+`inSampleSize`；`keep/path` 保留语义；无图/损坏文件/压缩失败/解码失败/回传失败不报成功。
- **T10 坐标与可见命中**：`nodePos/walk/findByText/editAt` 统一父级可见原点 + `left/top` + 递归父级滚动（`canScroll*` 验证，忽略搬运后残值）与父级变换（scale/translation）；隐藏同文项默认不抢可见可点目标，唯一隐藏匹配默认拒绝，显式 `offscreen/allowOffscreen/includeHidden` 才操作；遮挡/越界与显式离屏分开。
- **T11 手势**：滑动按真实时间逐帧派发（不再一个 UI 任务瞬发全部 MOVE），保持 downTime、超时/异常/取消/失焦补 ACTION_CANCEL 并回收；长按检查请求过期、派发异常与失焦/脱离（补 CANCEL、不补 UP/单击）；返回 `frames/durationMs/dispatched/consumed`，不因 `consumed:false` 盲目二次点击；`CMD.swipe` 在脚本线程调用避免 UI 等自身。
- **T12 弹窗**：空 content 保留待复查并强制复扫；窗口身份指纹识别同数替换；自动弹窗先预检再隐藏；`live` 直连不搬运并在最后一个相关弹窗关闭后恢复折叠/宿主透明（保留用户主动折叠）；`unTransByLive` 仅恢复因弹窗被改不透明的宿主；顶层弹窗时文本/坐标默认不穿透背景页；默认目标/候选优先 live 顶层；多弹窗折叠归属转交最后关闭者；`attachWinListener` 即时摘除承载框。
- **T13 状态/参数/说明**：`state` 保留旧汇总字段并新增 `hostState/hostError/blocked/translucent/hidden/live/liveCount/directCount/transparent/busy/targetId`；`fmt("state")` 同步；`dev_vh`/`dev_snap` 声明并校验 `force/mode/maxWidth/keep/targetId/offscreen/wait/maxPixels/memBudgetMb` 与未知 op/非法值零副作用；默认 JPEG 与显式 PNG、直调与 MCP 一致；README/example 同步。

### 第四批 · T14–T16（P2 + 发布回归）
- **T14**：悬浮窗权限预检（只检查不自动授权，缺权限立即提示）；`call` 失败提示权限/路径/日志；`example.js` 可配置目标并核验 `hosted`/失败原因；清理写死示例路径；低 Android 保留常规生命周期回调（未实测旧版，列待验）。
- **T15**：关键视图操作已置于 UI 线程；触摸/滑动在脚本线程按帧投递 UI；观察者/监听器释放；反射缓存仅用于 id 名等无状态读取；保留深度守卫；基线已有的父级严格比较（100/100 相等）不做全局替换。大树/冷启/等待性能基准**待真机专项测量**。
- **T16**：完整回归 + 文档 + 回退 + 真机 E2E（见 §2、§4、§7）；旧入口 `vh*.js`/`lib/`/`snapshow.js` 保留；不移动/不删除；验收对照 44 条逐项填写。

## 4. 真机发现与修复（本轮新增）

| 真机现象 | 根因 | 修复 | 验证 |
|---|---|---|---|
| `launch ui_app.js` 等 25s 未绑定；state 出现 `file:null, vw:0` 的 Activity | dev-1777 把 `viewhost_headless:"1"` 路由到 production ViewHost 的 `ViewHostScriptExecuteActivity`（LocalActivityManager 子 Activity，不在 WindowManager，不参与 layout）；且 `mScriptSource` 在父类，单层 `getDeclaredField` 读不到 | `CMD.launch` 不再传 `viewhost_headless`（独立脚本版走普通 `ScriptExecuteActivity`）；`actScriptFile` 沿父类链查找 `mScriptSource` | 真机 launch 1.3s `hosted/mounted/drawn`、`file` 正确；后续完整 E2E 通过 |
| 弹窗打开时 `tap("打开弹窗")` 仍点到背景页，叠出第二个弹窗 | `createCandidates` 跨候选依次找文本，弹窗里没有该文本时落到背景页并直接向背景按钮派发触摸（绕过了模态遮挡） | `pickCands`：未显式指定 `targetId/file/name` 且顶层存在 win 项时，默认只在弹窗候选中查找；报错并提示显式指定 | 真机 `22_modal_guard_tap`、`31_modal_guard_live` 均被拒绝，无第二个弹窗 |
| live 弹窗已显示，但 `query` 仍返回旧搬运弹窗/背景页 | `currentItem/resolveTarget/candidates` 仍以 `cur`/普通 hosted 为准 | 新增 `topItem()`（live win 优先）用于默认目标与候选；`state.current` 保留旧语义以兼容 T13 契约 | 真机 `30_query_live` 返回「测试弹窗/弹窗内容/取消/确定」 |
| `state.busy` 显示 `batch:state` 30s | `poll` 对每条命令（含 state）都设置忙期 | `state` 不设忙期；其余命令结束显式清零 | 真机各步 `busy:null`；batch2 C28/C29 仍通过 |
| 弹窗按钮 `query` 显示 0×0/空文本 | 首轮测试页误用 `positiveText/negativeText`；dev-1777 `dialogs.build` 只认 `positive/negative`，MaterialDialogs 的 `MDButton` 由 `MDRootLayout` 自绘（true 尺寸不暴露，`getText` 有值、位置 0×0） | 测试页改为 `positive/negative`；产品侧沿用按文本命中后向目标控件/可点击祖先派发（真实 `performClick` 走 onTouch/UP），无需按坐标 | 真机 `tap("确定")`/`tap("取消")` 命中 `MDButton` 并触发真实回调、`query` 文本完整、snap 截图含按钮 |
| 弹窗出现短时窗口替换（targetId 递增） | MaterialDialog 展示期间窗口/内容短暂重建 | 现有空窗待复查 + 同数替换指纹处理；真机最终仅 1 个 win 项、无幽灵/空框 | `19_state_dialog` 仅 1 win；退出/finish 后 items 清空 |
| `finish` 在 `unhost` 后报未托管 | T02 新语义要求 `finish` 必须指向已托管/可证明对象 | 保留拒绝（先 `host` 再 `finish`；README 已注明）；真机 `unhost→host→finish` 通过 | `40_host_again`→`42_finish`→`43_state_finish` items 0 |

> 真机测试页与探针保存在 `device-evidence/device-test-scripts/`；测试目录与临时文件已清理，未覆盖手机上的 `viewhost-m8-20261117` 与正式脚本。

## 5. 只读审计清单响应（audit-batch2，快照 00:21；此后已修复项）

| 条目 | 状态 | 说明 |
|---|---|---|
| P0-1 冷启动 ensure 不计入预算 | 已修 | `call` 先算总 deadline，`ensure(deadlineMono)` 内探活/停旧/等就绪均受同一预算；真机 ensure 0.65–0.75s、冷启超时有说明 |
| P0-2 unhost/restore 不接 reqCtx | 已修 | `CMD.unhost/restore/finish/resize/zoom/bar` 传 `_reqCtx`；`doUnhost/restoreAll/runOnUi/onUiSync` 贯通，UI 回调和逐项前重验 |
| P0-3 陈旧租约当健康 / TTL 不一致 | 已修 | 客户端 TTL 与服务端 2.5s 判活对齐为 3s；`alive=0` 的旧租约/收尾中 owner 不再直接信任；真机 exit→立即 ensure 重启单实例 |
| P0-4 exit 只回已接收、重启空等 | 已修（部分） | `bye` 明示 `completed:false`；`ensure` 遇 `owner.op=shutdown` 先等释放（上限 8s 且不计出预算）再决定；真机 exit→立即 ensure 814ms 通过；未新增“退出完成可查询”接口（调 `engines.all()`/租约可验证） |
| P0-5 慢命令/慢批不占忙期 | 已修 | `poll` 每条前按请求预算设 4–60s 忙期、结束清零；真机 state 不自报忙；batch2 C28/C29 通过 |
| P0-6 finish 忽略 unhost 失败/未托管 | 已修 | `finish` 要求 operable、先 `doUnhost` 成功再 `a.finish()`；失败中止并保留重试；传 `_reqCtx` |
| P0-7 rollbackItemHost 引用未定义 applyShowWin | 已修 | 已实现同步返回 `{ok,err}` 的 `applyShowWin`，doUnhost/rollback/restoreAll 统一使用 |
| P1-1 隐藏前不重验/超时报失败留 hosting | 部分 | 出队/onUiSync/doHost post 有重验，hide 前未再加一次；`host` 超时语义保持现状（待补 pending 结果查询） |
| P1-2 unhost 不恢复宿主 alpha/前台 | 已修 | doUnhost 成功后按标志恢复 alpha/前台并清零；restoreAll 避免重复 bringToFront |
| P1-3 restoreAll drain/alpha 无结果 | 部分 | doUnhost/窗口参数已同步校验；`restoreAll` 对未托管隐藏项仍走可注入 `showWin`（无同步返回值）；`restoreOneAlpha` 仅改过才写回 |
| P1-4 隐藏窗口恢复路径不一致 | 已修 | doUnhost 用 `applyShowWin` 同步校验且失败保留 `hiddenBySelf`；rollback 失败保留；restoreAll 未托管项走 `showWin`（见 P1-3） |
| P1-5 退出清理只保 5s 忙期 | 已修 | 忙期按托管项数估算（每项 3.5s+3s，封顶 60s），restoreAll 逐项续租 |
| P1-6 旧清理取消新实例请求 | 已修 | `cancelPendingRequests(msg, guardOwner)` 仅在本实例仍持有租约时取消；poll exit/cleanup 均传 guard |
| P1-7 CAS 回退路径原子性 | 未改（已记录限制） | 保留 `putIfAbsent/replace` 优先 + 回退；`renewLease` 已支持显式 0 清忙期，旧回调按 instanceId 校验；目标运行时 CAS 路径待专门实测（本机 dev-1777 走回退路径，双客户端/退出用例通过） |
| P1-8 过期/取消只有字符串、CANCEL 残留 | 部分 | reply 增 `expired/cancelled`（api.ask 已映射）；CANCEL 读取即清、重试前清、陈旧标记 10min 清理；未加独立 `code/pending` 字段 |
| P1-9 launch 收尾超预算/wait 校验不一致 | 部分 | `validateArgs` 两端统一校验 wait（有限正数、≤120）；launch 停旧等待仍为 1.5s 未按剩余预算收紧；过期错误已明确 |
| P1-10 finish/resize/zoom/bar 未接 reqCtx | 已修 | 均传 `o._reqCtx`，onUiSync 回调开头重验 |
| P1-11 layout 重建瞬态误判 | 未改（待验） | 已有挂载校验/锚点/占位保护；未加 `layoutBusy`，真机 E2E 未复现；列待验 |
| P1-12 自动弹窗二次预检/换树重检 | 部分 | 自动弹窗先预检再隐藏、拒绝即恢复；`syncWindows` 已登记窗口不重跑预检（显式 hostWindow/C07 会重评）；列待验 |
| P1-13 autoWin=false 无法 hostWindow | 未改（既有缺口） | 记录于 README 已知限制 |
| P1-14 正向 launch 引擎/Activity 关联死路 | 已修（真机验证） | 去掉 headless 路由 + 父类链取 `mScriptSource` 后，真机 launch 1.3s 绑定成功；仍依赖 `mScriptSource` 字段（dev-1777 实测可用） |
| P1-15 挂载/绘制上报不完整 | 部分 | host/launch 有 `mounted/drawn/reused`；hostWindow 未补 `drawn`、state 未加 mounted/drawn（state 有 hostState/hostError） |
| P2-1 未登记隐藏 Activity 兜底 | 已修 | restoreAll 末尾兜底恢复 `_selfAlphaHidden` 中未登记项 |
| P2-4 moveTaskToBack 返回值 | 已修 | 返回 `false` 视为隐藏失败并回滚 |
| P2-6 poll 同批顺序 | 未改 | 仍按 Properties 枚举顺序；同批多条无顺序保证（任务单未要求） |
| P2-7 清理重入 | 已修（部分） | 增加 `_cleanupRunning` 防重入；`shutdownInProgress` 仍为状态标记 |
| P2-8 忙期/超时时间线 | 部分 | snap 仍固定 8s 忙期；回图编码不计入调用方预算（回图在服务返回后） |
| P2-9 timeoutMs 透传/未校验 wait | 已修 | `call` 不再透传 `timeoutMs`；wait 校验见 P1-9；schema 未声明 `timeoutMs`（内部参数） |

## 6. 未验证 / 待验（不冒充通过）

- **真机故障注入类**（隔离模拟已全部覆盖）：隐藏/摘下/wrap/布局/放回/窗口参数失败、压缩/写文件/解码/回传失败、UI 队列冻结/延迟/插队、预检拒绝（Compose/超预算/换树）、反射失败/死引擎清理。
- **真机专项**：10s 长按与失焦、17s 慢命令/慢批、同批 exit+tap、多实例并发/双客户端并行 ensure、KeyEvent 序列、显式 `hostWindow`、`autoWin=false`、低 Android 版本生命周期、1080×20000 真实内存/PSS、大树查询/冷启动基准（T15）。
- **已知限制**：见 README「已知限制」与 §5 中标注“部分/未改”的条目；`finish` 需先托管；顶层弹窗时操作背景页需显式 `targetId/file`；`dev_snap` 默认无 `format` 时解码（可如实报解码失败），显式同格式才复用原编码；`autoWin=false` 时 `hostWindow` 不登记。

## 7. 回退办法

1. 先 `exit` 让当前实例完成收尾（或停掉承载测试的脚本），确认 `viewhost.lease.owner` 空、实例 0。
2. 服务与客户端**成对**回退到基线：`service.js`、`api.js`、`README.md`、`example.js`（基线 SHA 见文首；可用 `viewhost-dp.patch -R` 反向应用）。新旧协议字段/语义不兼容，禁止只换其中一个。
3. 运行时属性兼容：`viewhost.transMode`、`viewhost.lease.owner` 等旧字段保留；回退后首次 `ensure` 会按旧规则重建；如有残留 `viewhost.cancel.*`/`viewhost.res.*`，新版 `ensure` 会清 >10min 的陈旧键，旧版可忽略。
4. 未覆盖手机正式脚本；若已把新版部署到某测试目录，回退后重启该目录服务并回读 `state`/`query` 验证。

## 8. 复现命令

```powershell
# 隔离回归（在 docs/reports/viewhost-dp-20261215 目录）
node tests/batch1.test.cjs   # 16/16
node tests/batch2.test.cjs   # 30/30
node tests/batch3.test.cjs   # 40/40
node tests/batch2-lead.test.cjs  # 15/15

# Rhino 整文件编译（PC；设备端同理用 Context.compileString，见 evidence）
# service.js 含 E4X，不要用 Node 直接解析整文件；测试仅按标记切片后在 vm 运行
java -cp modules/rhino-language/libs/rhino-1.7.15.1.jar org.mozilla.javascript.tools.shell.Main -version 200 -e "…compileString…"
```

设备端复现：把 `viewhost/` 四文件与 `device-evidence/device-test-scripts/ui_app.js` 放到独立测试目录（如 `脚本/viewhost-dp-test/`），用 MCP `run_script` 执行同目录 `probe_e2e2.js`（需先 `require("./api.js")`；`run_script` 以 `path` 方式执行），等待结束后读 `e2e2-result.json`；结束务必 `exit` 并停掉测试 UI 引擎；不要覆盖 `脚本/viewhost` 正式版本或业务脚本。

## 9. 每批交付（按任务单格式）

| 批次 / 任务 | 修改文件 | 验证 | 未通过/未验 | 回退 |
|---|---|---|---|---|
| ① T01–T04 | `service.js`、`api.js`、`README.md` | batch1 16/16；真机正向 launch/query/tap/setText/unhost/finish；真机 unknown op 校验 | 真机故障注入/多目录负例/KeyEvent 待验 | 成对回退基线 |
| ② T05–T08 | `service.js`、`api.js` | batch2 30/30、lead 15/15；真机 ensure/launch/exit→立即 ensure/单实例/租约清空 | 真机 10s 长按、失焦、17s 慢批、同批 exit+tap、UI 冻结待验 | 成对回退基线 |
| ③ T09–T13 | `service.js`、`api.js`、`README.md`、`example.js` | batch3 40/40；真机 snap JPEG/PNG/回图 540、滚动/逐帧 swipe、弹窗搬移/live/折叠/回读、state 字段、顶层不穿透 | 1080×20000 PSS、真机预检注入、缩放/遮挡点击待验 | 成对回退基线 |
| ④ T14–T16 | `README.md`、`example.js`、测试、证据 | 真机编译；真机 E2E 49 步；验收对照 44 条填写；手机环境清理；补丁可应用 | 低 Android、性能基准、真机注入项待验 | 成对回退基线 |

## 10. 局域网下载（r2，2026-12-16 更新）

- 交接目录：http://192.168.10.2:8080/viewhost-dp/ （PC `192.168.10.2:8080`，静态目录 `.artifacts/updates`）
- 整包 ZIP（r2）：http://192.168.10.2:8080/viewhost-dp-20261215-r2.zip （大小与 SHA-256 以 `viewhost-dp/hashes.json`、`LAN下载说明.md` 与 `2026-12-15_续接验收_dev-1778.md` 为准）
- r2 四文件：`viewhost/service.js`（SHA `f099b0a571c356b3d51527df8fa27b18d2b151ab54de8b6de27122ae20819449`，275728 B）、`viewhost/api.js`（SHA `8c94fe3da54d7d6a91734a0cea8fbd65b1884f012072c11ef1734c901e9b3a36`，47222 B）、`README.md`、`example.js`。
- r2 变更：弹窗手动登记/按 decor 复用与撤销还原、布局重建保护、`snap` 继承轮询忙期与压缩后超时不覆盖目标、回图解码超时与预算、类名缓存限单次遍历等；新增 `window-layout-snap.test.cjs`（10 用例）。独立测试合计 **111**（16+30+40+15+10）。
- 部署/回退见包内 `LAN下载说明.md`：先停旧服务 → 备份 → 四文件成对替换 → `ensure()`/`state`/`query` 回读；回退用 `viewhost-dp.patch -R` 或备份。不要覆盖未知来源的正式版本，不自动改权限。
- 同批 LAN 进展：`update.json` → dev-1802；内置 Android 已切到轻量 Android（Wayondroid/Android 13，运行组件 v5 + `android-lite/` 镜像按需）；`components/` 为 9 条（旧 `androidvm` 目录与 `vm-handoff/`、dbg3 已从 LAN 清理）。记录见 [2026-12-15_交接.md](2026-12-15_交接.md) 顶部与 §10。
- 本次只发局域网；**未推 GitHub**。
