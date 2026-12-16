# 内置 ViewHost 资产

来源：用户提供的 `viewhost_optimized_20261117.zip`（2026-11-17），保留原七个生产模块，新增 `client.js` 与 `lib/integration.js`。测试专用设备 RPC 没有装入 APK。

控制层运行在 Rhino / `:script`，显式启动的 Node 窗口由 Node 进程池内本地托管。普通外部应用、Flutter 主界面、其他进程的 View 无法通过此服务搬运；Compose 被预检拒绝。其他应用及跨进程显示应使用虚拟屏真实 Surface 路线。

MCP 通过主进程 `HostScripts` 路由执行短命 Rhino 客户端：

```js
var result = require(privateAssetDirectory + '/client.js').control({
  action: 'start',
  assetVersion: 'v1-resource-digest',
  requestId: 'caller-observation-id',
  timeoutMs: 3000
});
```

普通 `run_script` 会照常打开前台，不要依赖随后 `host` 隐藏启动画面。新脚本使用 MCP `launch`，已运行的同进程界面使用 `targets → host`。Rhino / QuickJS 的后台 Activity 在 `:script` 内保留，Node 原生 UI 由所属进程通过 WindowManager 承载，Messenger 按任务、请求和会话凭据核对结果。Node 需要 Android 8 以上、悬浮窗授权和可用进程池。旧版远程 Node UI 不会回退到前台。关闭 ViewHost 后用 `stop_script` 定向停止仍需结束的任务。

生产目录和 `assetVersion` 由宿主提供，不能依赖 Download 目录或设备 IP。`start` 返回独立 `sessionId`、真实引擎 ID、进程 ID、`created`；`created=false` 表示复用了已有会话。所有修改命令必须带原 `sessionId`。`state` 没有会话时只读，不启动服务；升级资产时拒绝直接替换旧服务，应先明确关闭旧会话。

| action | params | 行为 |
| --- | --- | --- |
| state | 无 | 状态、实测窗口尺寸、revision 和目标。window 描述 :script 浮窗，Node 专属窗口见 targets |
| launch | sessionId、path、timeoutSeconds? | dev-1742 新增的 MCP 宿主操作。先 start。启动带 UI 声明的脚本，后台任务拉起后按本次启动凭据托管，成功后返回 targetId 与 executionId |
| targets | 无 | 同进程脚本 Activity / Dialog / Popup 及本会话显式绑定的 Node 任务 |
| host | targetId | 精确托管一个目标，Compose/失效目标拒绝 |
| resize | widthPx, heightPx=0 | 展开本地托管面板并按物理像素调节。0 为自动高度，触发最小宽度时保留指定的正高度 |
| fit | mode=scale/stretch, uni? | 等比/独立轴拉伸；不改变内容自然布局尺寸 |
| query | targetId | 最多约300个控件，natural_view_pixels 坐标；truncated 明示 |
| tap | targetId, text 或 x/y | 主线程异步投递，文字优先用可点击控件，坐标使用真实 View 触摸。queued 只确认投递，用 query 验证结果 |
| setText | targetId, index=0, value | 只写指定输入框，不模糊失败后自动改写其它框 |
| snap | targetId, path?, whole? | 默认截交互目标原尺寸 PNG。whole=true 截当前展开小窗，含顶栏、内容和窗内弹窗。最多 800 万像素。 |
| restore | targetId? | 指定目标或仅本会话全部还原 |
| close | 无 | 同小窗 ×。还原成功后按启动记录停止本会话 launch 且仍在托管的脚本，返回 stopRequestedCount。已还原的脚本和外部 host 的脚本继续运行 |
| reset | sessionId | 独立于普通调用的排队锁。优先尝试还原，卡住时撤销该会话，未确认还原时返回 restored=false 和 unknownOutcome=true |

dev-1747 起，显式 launch、host、resize、fit 会展开已折叠的本地托管内容。轻点小方块一次也可以展开。state、query、snap 保持折叠状态。原始 winH 是高度设置值，0 表示自动高度。看 window.contentVisible 判断面板是否呈现，用 window.contentHeightPx 查看内容区域的实测高度，折叠时返回 0。此数据不判断其他窗口是否遮挡。若业务脚本已结束，应检查 get_execution，再按需重新启动，不能通过展开失效目标恢复脚本。

普通操作最多等待 3 秒。start 新建托管服务时需要初始化引擎和悬浮窗，默认且最多等待 6 秒。复用已有服务时内部状态查询仍限 3 秒。launch 启动脚本默认等待 15 秒，最多 30 秒。可用 timeoutSeconds 缩短等待时间。

每次请求拿到独立 requestId，内部各阶段另有独立收发序号。收到超时先检查 state，若已 inactive 则重新 start 并取得新目标。若仍卡住，可用 reset 和确切的 sessionId。失败的布局操作会标记 failedRevision，后续 state 不会将已失败的修改计作 applying。只有确认同一个活动窗口重建时才延用 targetId，重新 host 后再操作。

目标 ID 使用 `pid:sequence:sessionId`，同名 Activity 不共用标识。请求内部 UUID 与 `aijs.viewhost.v1.<session>.*` 命名空间独立；客户端实例重建不会重用 `req.1`。过期请求不执行，超时返回 `unknownOutcome=true`，不能当作失败且未修改后直接重复。`acceptedRevision` 表示已接收；`appliedRevision` 只在托管UI队列和排布完成后推进，不等于首帧已显示或 FPS 证明。

窗口 MOVE 合帧、自然尺寸、等比/拉伸及恢复自动高度保持优化版语义。几何计算应用与子 View 同步调用宿主 `ViewHostGeometry`，一次批量调用替代逐属性跨桥调用；这是原生热路径加Rhino控制层，没有宣称整个管理器已迁成 Java。生产路径不吞原生几何异常回退，Node模拟测试没有宿主类时才用旧纯JS路径。

恢复额外保存原 parent、child index、原 LayoutParams 及原 pivot/scale；窗口隐藏记录恢复原 flags，不清掉业务原有 flags。默认禁用自动搬窗、自隐和全局孤儿窗口修复，避免启动服务时干扰同进程其他脚本。

`snap.path` 对外由 MCP 桥限制在操作目录。客户端也可缺省保存到应用私有 `files/mcp-viewhost/snaps/`；导出文件需要宿主读取。没有申请 MediaProjection 或无障碍授权，也不会自动点击权限。

通过 launch 托管的脚本弹窗跟随所属页缩放，切换标签时隔离。默认 snap 在有弹窗时截弹窗，query、tap、setText 仍以当前交互目标为准。whole 只改变 PNG 的范围，不改变坐标系。目标折叠或未选中时返回 TARGET_NOT_VISIBLE。Android 11 以上的 Node 先在所属进程绘制页面和弹窗，再通过同一标签的变换合成顶栏。Android 8–10 的独立 Node 面板会返回 VIEWHOST_WHOLE_UNSUPPORTED。系统权限窗口和其他应用的窗口不在截图内。

本地验证：`node tools/tests/viewhost/client-protocol.js`，以及设置 `VIEWHOST_LIB_DIR` 指向本目录 `lib` 后运行 `node tools/tests/viewhost/zoom-regression.js`。真实跨进程 MCP、拖动、恢复与终态仍须主控在集成 APK 上验证，不能引用原 ZIP 的 K40 8/8 代替。

新建会话优先采用显式sessionId，其次宿主唯一requestId，最后生成UUID；已有会话复用不因新requestId拒绝。这样MCP停止时可按预留候选ID清理尚未回包的新建会话，不触及别人的会话。

恢复交叉审查补充：队列标记不再当作还原成功证据。关闭前逐项验证原parent/index/LayoutParams/原变换及原窗口参数；parent拒绝add时回wrapper保留变换快照与restoreRecord，窗口更新失败保留记录，均不报closed/restored成功且可重试。目标已销毁则清理为target_gone，不把内容挂回已死父节点，状态单独计数。强停无法证实恢复时保留cleanup_failed与unknownOutcome，不伪造成功。

MCP实例ownerId随预留及ready状态保存；自动close的ownerOnly在客户端和服务端都核对ownerId，显式按已知session关闭仍可操作。周期1200ms全Activity扫描已移除；state/targets/host显式扫描，空闲只检查已托管项存活。新增恢复故障模拟8/8（拒绝原父、成功重试、变换未还原、窗口更新失败、目标销毁、marker假成功、强退失败身份保留）。


最终构建前补充（2026-11-18）：请求携带绝对 `deadlineMs`，排队后才执行的过期客户端直接返回 `REQUEST_EXPIRED`，不会预留或启动服务；服务记录带 `startDeadlineMs`，入口及 `floaty.rawWindow` 创建前都复核，过期启动仅清理自己的预留。退出按钮仅在 `shutdown()` 真正关闭后跳出循环，恢复失败继续接收 state / close 重试。协议24/24、恢复8/8、几何26/26为当前本地模拟结果。

中间候选 dev-1626 在 K40 已完成11项真实集成：main→:script，两个同名Activity目标、54节点及超过4096字节响应、连续缩放零拆挂、stretch自然尺寸、tap/setText、两客户端12次并发、Popup/Dialog、PNG、精确还原及关闭不停止另一个脚本。证据在 `.artifacts/viewhost-integration-20261118/qa-integration-retry.log`。本轮新增原生Android测试实际5/5通过，记录 `native-device-tests.log`。完整 androidTest 旧套件依赖已退役Miuix类，不能整体编译；本轮使用init脚本聚焦新增5项测试，不代表整个suite通过。

以上真实集成属于中间候选。最终候选仍在构建，尚未重新完成最终包验证或发布；不能将中间包结果改写为最终发布完成。MCP服务停止自动还原测试另有待主控审阅执行的 `qa-autoclose.py`，编写者未运行手机。

## dev-1782 交互与截图

- `query` 最多返回 300 个节点及 `truncated`。dev-1782 起，三引擎保留未裁切的 `x/y/w/h/cx/cy`，`vis` 表示节点在当前目标视口内可见。`visibleBounds` 给出可见交集的 `left/top/right/bottom`，采用目标原始像素，右、下边界不包含在内。完全移出可见区域时为 `null`。该矩形不判断其他应用遮挡。
- `tap` 用 `text` 或 `x/y`，二者选一。部分可见时优先用文字，或取 `visibleBounds` 的中心。折叠、非当前标签先用 `host` 选中。离屏匹配不点击，滚动后请重新查询。
- `setText.index` 使用输入框的 `editIndex`，从 0 开始，包含离屏输入框，区别于节点序号 `i`。离屏返回 `NODE_NOT_VISIBLE`，禁用返回 `NODE_DISABLED`，不会改写其他输入框。密码框不回传明文。
- 容器观察输入和焦点，保留原业务触摸监听。PNG 由所属 UI 线程绘制后在后台编码，同目录临时文件写完并核对请求有效期后才发布。
