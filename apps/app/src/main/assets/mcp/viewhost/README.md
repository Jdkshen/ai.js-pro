# 内置 ViewHost 资产

来源：用户提供的 `viewhost_optimized_20261117.zip`（2026-11-17），保留原七个生产模块，新增 `client.js` 与 `lib/integration.js`。测试专用设备 RPC 没有装入 APK。

这是 Rhino / `:script` 内的显式视图托管服务。普通外部应用、Flutter 主界面、其他进程的 View 无法通过此服务搬运；Compose 被预检拒绝。其他应用及跨进程显示应使用虚拟屏真实 Surface 路线。

MCP 通过主进程 `HostScripts` 路由执行短命 Rhino 客户端：

```js
var result = require(privateAssetDirectory + '/client.js').control({
  action: 'start',
  assetVersion: 'v1-resource-digest',
  requestId: 'caller-observation-id',
  timeoutMs: 15000
});
```

生产目录和 `assetVersion` 由宿主提供，不能依赖 Download 目录或设备 IP。`start` 返回独立 `sessionId`、真实引擎 ID、进程 ID、`created`；`created=false` 表示复用了已有会话。所有修改命令必须带原 `sessionId`。`state` 没有会话时只读，不启动服务；升级资产时拒绝直接替换旧服务，应先明确关闭旧会话。

| action | params | 行为 |
| --- | --- | --- |
| state | 无 | 状态、实际窗口尺寸/比例、revision 和目标 |
| targets | 无 | 列出当前同进程脚本 Activity / Dialog / Popup；不自动托管 |
| host | targetId | 精确托管一个目标，Compose/失效目标拒绝 |
| resize | widthPx, heightPx=0 | 对外物理像素，0 为自动高度；保留最小窗口规则 |
| fit | mode=scale/stretch, uni? | 等比/独立轴拉伸；不改变内容自然布局尺寸 |
| query | targetId | 最多约300个控件，natural_view_pixels 坐标；truncated 明示 |
| tap | targetId, text 或 x/y | 对指定目标派发真实 View 触摸 |
| setText | targetId, index=0, value | 只写指定输入框，不模糊失败后自动改写其它框 |
| snap | targetId, path? | 目标 View 原始尺寸 PNG，最多800万像素；不是屏幕截图 |
| restore | targetId? | 指定目标或仅本会话全部还原 |
| close | 无 | 等还原与UI队列完成，再关本服务的浮窗；不停止别人的脚本 |

目标 ID 使用 `pid:sequence:sessionId`，同名 Activity 不共用标识。请求内部 UUID 与 `aijs.viewhost.v1.<session>.*` 命名空间独立；客户端实例重建不会重用 `req.1`。过期请求不执行，超时返回 `unknownOutcome=true`，不能当作失败且未修改后直接重复。`acceptedRevision` 表示已接收；`appliedRevision` 只在托管UI队列和排布完成后推进，不等于首帧已显示或 FPS 证明。

窗口 MOVE 合帧、自然尺寸、等比/拉伸及恢复自动高度保持优化版语义。几何计算应用与子 View 同步调用宿主 `ViewHostGeometry`，一次批量调用替代逐属性跨桥调用；这是原生热路径加Rhino控制层，没有宣称整个管理器已迁成 Java。生产路径不吞原生几何异常回退，Node模拟测试没有宿主类时才用旧纯JS路径。

恢复额外保存原 parent、child index、原 LayoutParams 及原 pivot/scale；窗口隐藏记录恢复原 flags，不清掉业务原有 flags。默认禁用自动搬窗、自隐和全局孤儿窗口修复，避免启动服务时干扰同进程其他脚本。

`snap.path` 对外由 MCP 桥限制在操作目录。客户端也可缺省保存到应用私有 `files/mcp-viewhost/snaps/`；导出文件需要宿主读取。没有申请 MediaProjection 或无障碍授权，也不会自动点击权限。

本地验证：`node tools/tests/viewhost/client-protocol.js`，以及设置 `VIEWHOST_LIB_DIR` 指向本目录 `lib` 后运行 `node tools/tests/viewhost/zoom-regression.js`。真实跨进程 MCP、拖动、恢复与终态仍须主控在集成 APK 上验证，不能引用原 ZIP 的 K40 8/8 代替。

新建会话优先采用显式sessionId，其次宿主唯一requestId，最后生成UUID；已有会话复用不因新requestId拒绝。这样MCP停止时可按预留候选ID清理尚未回包的新建会话，不触及别人的会话。

恢复交叉审查补充：队列标记不再当作还原成功证据。关闭前逐项验证原parent/index/LayoutParams/原变换及原窗口参数；parent拒绝add时回wrapper保留变换快照与restoreRecord，窗口更新失败保留记录，均不报closed/restored成功且可重试。目标已销毁则清理为target_gone，不把内容挂回已死父节点，状态单独计数。强停无法证实恢复时保留cleanup_failed与unknownOutcome，不伪造成功。

MCP实例ownerId随预留及ready状态保存；自动close的ownerOnly在客户端和服务端都核对ownerId，显式按已知session关闭仍可操作。周期1200ms全Activity扫描已移除；state/targets/host显式扫描，空闲只检查已托管项存活。新增恢复故障模拟8/8（拒绝原父、成功重试、变换未还原、窗口更新失败、目标销毁、marker假成功、强退失败身份保留）。


最终构建前补充（2026-11-18）：请求携带绝对 `deadlineMs`，排队后才执行的过期客户端直接返回 `REQUEST_EXPIRED`，不会预留或启动服务；服务记录带 `startDeadlineMs`，入口及 `floaty.rawWindow` 创建前都复核，过期启动仅清理自己的预留。退出按钮仅在 `shutdown()` 真正关闭后跳出循环，恢复失败继续接收 state / close 重试。协议24/24、恢复8/8、几何26/26为当前本地模拟结果。

中间候选 dev-1626 在 K40 已完成11项真实集成：main→:script，两个同名Activity目标、54节点及超过4096字节响应、连续缩放零拆挂、stretch自然尺寸、tap/setText、两客户端12次并发、Popup/Dialog、PNG、精确还原及关闭不停止另一个脚本。证据在 `.artifacts/viewhost-integration-20261118/qa-integration-retry.log`。本轮新增原生Android测试实际5/5通过，记录 `native-device-tests.log`。完整 androidTest 旧套件依赖已退役Miuix类，不能整体编译；本轮使用init脚本聚焦新增5项测试，不代表整个suite通过。

以上真实集成属于中间候选。最终候选仍在构建，尚未重新完成最终包验证或发布；不能将中间包结果改写为最终发布完成。MCP服务停止自动还原测试另有待主控审阅执行的 `qa-autoclose.py`，编写者未运行手机。
