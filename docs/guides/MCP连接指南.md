# MCP 连接指南

AI.js Pro 的 MCP 服务可让电脑上的 AI 客户端查找脚本和 API、运行三引擎脚本、读取日志以及操作设备。连接方式使用 Streamable HTTP。

## 连接手机

1. 在 AI.js Pro 左侧菜单打开「MCP 服务」，点进设备连接页。
2. 电脑与手机连接同一局域网，在客户端添加 Streamable HTTP 服务，粘贴设备页显示的地址。
3. 日常写脚本、查 API 和读日志可用地址末尾的 `/mcp/core`；需要浏览全部工具时使用 `/mcp`。切换后重新连接并刷新工具列表。

![设备连接页](images/mcp-guide-2-url.png)

同一手机上的 MCP 客户端可用 `http://127.0.0.1:8765/mcp`。电脑通过 USB 连接时，可先在电脑上执行 `adb forward tcp:8765 tcp:8765`，再用同一地址。端口冲突时服务会顺延到空闲端口，请按设备页的实际端口调整地址或转发命令。

## 连接后如何使用

| 任务 | 工具和用法 |
| --- | --- |
| 读服务说明 | `learn_aijspro_skill` 默认返回章节目录，可用 `section` 读取一节 |
| 查技能书 | `skills_list` 传 `source=builtin` 查询内置版本。`skill_read` 传同一来源与书名，保留摘要供续读 |
| 写代码和插入 | `skill_read {"source":"builtin","name":"aijs-code-edit"}`，或 `learn_aijspro_skill {"section":"代码插入"}`。先审阅可用工作区，直接新建前用 `workspace_mkdir` 确认父目录存在 |
| 虚拟屏与大文件 | 分别查询内置 `aijs-virtual-display` 和 `aijs-file-transfer` |
| 查引擎和状态 | `list_engines`、`get_status` |
| 查 API 文档 | `search_api_docs` 搜索后，用结果中的 `id` 和 `indexSha256` 调用 `read_api_doc`。可按章节读取 |
| 找示例 | `list_samples`、`read_sample` |
| 临时测试自动清理 | AI 自建测试、冒烟验证或复现问题直接用 `run_test`。传 `source` 或 `code`，可选 `engine`。默认等待，轻量地址查日志传 `includeLogs:true`。详见 `skill_read {"source":"builtin","name":"aijs-debug"}` |
| 运行与停止脚本 | `run_script`、`list_executions`、`stop_script`；`run_script` 的 path/file 仅支持 `.js` 文件；`stop_script` 的 `STOPPING` 只是已受理，用 `get_execution`/`wait_execution` 确认终态 |
| 查日志 | `read_apk_logs`、`get_mcp_log` |
| 使用虚拟屏和交互小窗 | 用 `vd_control` 的 `vdlist` 查看三块屏及实际屏号，`vdscript` 运行脚本，`vdscripts` 查本屏任务，`vdscriptstop` 停一条。见下方示例。 |
| [双向传输大文件](MCP大文件传输.md) | 调用 `file_transfer_guide {}` 查看内置流程。电脑用系统 curl 直传，支持断点续传和 SHA-256 校验，无需下载助手 |
| 下载编译工具链 | 连接 `/mcp`，使用 `apk_component_install`，按 `jobId` 查任务 |

工具参数以当前服务的 `tools/list` 为准。轻量连接和日志、源码、布局的分段读取见[轻量连接指南](MCP_COMPACT_DISCOVERY.md)。完整使用说明与常见问题见[随 APK 提供的 MCP 指南](../../apps/app/src/main/assets/mcp/AIjs-MCP-Guide.md)。

## 验证脚本并自动清理

AI 自建的测试直接使用下例，无需先往项目里写测试脚本。

```json
{"name":"run_test","arguments":{"engine":"quickjs","source":"files.write('./probe.txt', 'ok'); console.log(files.read('./probe.txt'));","includeLogs":true}}
```

`run_test` 强制使用本次私有目录，临时文件只写目录内的相对路径。默认等待 60 秒，可用 `timeoutSeconds` 调整。超时后脚本可能仍在运行。服务确认结束后自动清理，用 `get_execution` 查询本次 `executionId`，只有 `testCleanup.state=CLEANED` 表示已清理。失败时要保留的诊断文件写到 `./evidence/`。遇到 `RETAINED` 或 `FAILED`，报告位置与原因，勿手动批量删除。

普通运行、依赖项目路径或需要保留正式产物时用 `run_script`。已有的 `run_script` 调用仍可传 `source` 和 `testMode:true` 启用测试清理。目录外文件不参与清理。

## 在虚拟屏运行、查看和停止脚本

手机侧栏「开发 → 虚拟屏 → 连接设置」可选择内置 ADB 或外部 Shizuku。使用内置 ADB 时，先在本机组件页完成无线调试配对并启动。使用外部 Shizuku 时，先启动服务并授权 AI.js Pro。切换前先保存并停止所有虚拟屏。若遇到 `VD_PACKAGE_UID_MISMATCH`，可在连接设置中切换到本机配对的内置 ADB。

「自动重连」默认关闭。打开后，仅在实际开屏、运行命令等操作时连接。开机、打开应用及刷新状态不会主动启动 Shell。最后一块屏关闭且命令和安装任务均结束后，空闲 30 秒释放本应用的 Shell 服务，保留配对并保持外部 Shizuku 主服务不变。`backendOnDemand=true` 且 `active=false` 表示待命。再次使用时需本机已解锁、无线调试仍开启且配对有效。系统更换端口时，同一手机可能广播多条连接记录。已确认拒绝连接的旧记录会被忽略，可在 `discovery.ignoredOfflineCount` 查看。若仍有多个候选，请按系统无线调试主页的连接端口手选，配对码窗口中的端口仅用于配对。重启后需要重新开屏、获取新的显示 ID 和运行脚本。手动停止内置服务或切换到外部会关闭重连。`privilege_control` 的 `state` 可查 `autoReconnect` 和 `reconnectStatus`。用 `vdlist.backend` 确认当前虚拟屏服务。

vdlist、vdstatus 和 vdstop 的 systemCheck.verified 表示系统显示列表与当前服务已核对。residuals 只列有归属证据的残留：本服务曾报告为 active、后来不再 active 但仍被系统列出的同一 displayId 屏（持久化 owned id 账本）。仅同名、从未由本服务拥有过的外来屏不会列入，也不会再挡 vdstop/cleanup/自有屏切换；旧版升级或清除应用数据后账本为空，旧残屏不会自动认领，仍按「虚拟屏 → 检查旧服务」处理。vdstop 用 displayId 锁定目标，成功时 stopVerified=true 只证明该屏已释放。若有残留，保存工作并停用三屏，在手机「虚拟屏 → 检查旧服务」确认处理。普通查询不会启动 Shell。

vdlist 和 vdstatus 顶层带 backendRunning、backendAuthorized、backendOnDemand 和 backendError，用来区分「后端未运行或未授权」与「后端可用但无屏」：只有后者不标 isError。后端不可用时按 backendError 处理；仅传 slot 的 vdscript、vdfloat、vdmulti 会直接返回 VD_SHIZUKU_UNAVAILABLE 或 VD_INTERNAL_ADB_UNAVAILABLE，不再笼统报 VD_DISPLAY_CHANGED。

虚拟屏页可打开应用、选择脚本或内置示例，手机手动操作无需开启 MCP。示例及文件管理可点「⋮ → 在虚拟屏运行」，编程器可点「其他 → 在虚拟屏运行」或长按「托管」。在交互小窗顶部三点菜单或虚拟屏页「运行中脚本」按名称、引擎及启动时间选择要停止的任务。

两个 MCP 地址都支持 `vd_control`。调用 `vdlist` 查看手机尺寸和 1～3 号虚拟屏。`vdstart` 只创建目标屏，默认自动匹配手机分辨率与 DPI，已有屏沿用现有尺寸。以下示例分别新建跟随手机的 1 号屏和自定义尺寸的 2 号屏。3 号屏同样可用。

```jsonl
{"name":"vd_control","arguments":{"op":"vdlist"}}
{"name":"vd_control","arguments":{"op":"vdstart","slot":1}}
{"name":"vd_control","arguments":{"op":"vdstart","slot":2,"w":720,"h":1600,"dpi":320}}
```

`slot` 标识可复用的位置。连续操作注意核对 `displayId`，重建后重新取值。单屏命令未选屏时默认 1 号，脚本和 `vdfloat` 须显式选屏。以下每行单独调用，先将 `9` 换成实际屏号，最后一行仅在需要停止所选脚本时执行。

```jsonl
{"name":"vd_control","arguments":{"op":"vdscript","showPreview":true,"displayId":9,"path":"测试/任务.js"}}
{"name":"vd_control","arguments":{"op":"vdscripts","displayId":9}}
{"name":"vd_control","arguments":{"op":"vdscriptstop","displayId":9,"runId":"<从 scripts[] 选择 runId>"}}
```

- `vdscript` 使用操作目录下的 `.js`、`.mjs` 或含 `project.json` 的项目目录。支持 Rhino、QuickJS、Node.js。每次调用都新建任务。`vdmulti` 也可用同一 `displayId`，普通启动切回原页面。调用 `{"op":"vdmulti","displayId":9,"package":"com.android.settings","showPreview":true}` 同时显示小窗。屏号请从当前状态读取。旧参数 `display` 只兼容正数屏号，省略屏号默认选择 1 号虚拟屏。
- `vdscript` 可传 `showPreview:true`，先打开或复用本屏独立小窗，再启动脚本。打开失败时不会提交脚本。返回的 `preview` 记录打开时的状态，已收起时用 `vdfloat` 的 `expand` 展开。省略或传 `false` 保持原有显示状态。已有任务只需显示时用 `vdfloat` 的 `show`，请勿再次运行脚本。
- 同时让两至三块屏显示 UI 后，调用 `{"op":"vdcompare"}` 生成一张并排 JPEG 并返回路径及逐屏帧信息。`vdcompare` 顺序采集，不切换窗口。相同脚本的多次运行可能共用存储，预览有写入行为的界面请先隔离测试数据。
- `vdscripts` 包含从手机和 MCP 启动的本屏任务。`STOPPING` 只表示停止已受理，再查列表确认该 `runId` 已移除。当前 MCP 发起的脚本也可用 `executionId` 调 `get_execution`、`stop_script`、`wait_execution`。
- `pip` 默认优先使用本屏交互小窗。三块虚拟屏创建后，对每块屏分别调用 `{"op":"vdfloat","slot":1,"mode":"show"}`（依次将 `slot` 设为 1、2、3），可同时显示三个独立窗口。缩放、收起和隐藏仅影响该屏。`systemPip:true` 指定单实例系统画中画，若其他屏仍显示小窗会返回 `VD_PREVIEW_IN_USE`。用 `{"op":"vdfloat","displayId":9,"mode":"small"}` 切到锁定预览。拖动画面可移动预览，松手贴边，轻点放大。这些手势不传给应用。放大后拖顶部移动，拖底角缩放，点顶部三点展开菜单。缩到最小仍显示预览。将预览推过屏幕边缘可收成标签，向内拉出或轻点恢复。菜单里可单独收为图标，点 × 只隐藏该窗。`medium / large` 放大，`collapse / expand` 收为图标和恢复，`show / hide` 显示和隐藏。收起后先恢复再调档。若系统画中画已打开，先用 `pip` 传 `on:false` 关闭预览，再用 `vdfloat` 的 `show`。隐藏预览保留任务，`vdstop` 销毁整屏。
- `trustedDisplay` 仅说明系统确认该屏受信任。遇到权限弹窗请用户放大后手动处理，部分系统可能切回主屏。第三方插件和直接执行的系统命令可能影响主屏，见[插件兼容范围](虚拟屏插件独立进程.md)。更多操作可用 `learn_aijspro_skill {"section":"vd_control"}` 查阅。

### 同一脚本在三种分辨率下并排预览

游戏可在新建屏时单独请求 30 Hz。先查 `vdlist.refreshRateSupported`，Android 14 及以上可用。`vdstart` 示例为 `{"op":"vdstart","slot":1,"refreshRate":30}`。三窗按槽设置，例如 `{"op":"vdtriple","mode":"show","sizes":[{"slot":2,"refreshRate":30}]}`。沿用手机尺寸可省略宽高和 DPI，三窗自定义尺寸要同时提供 `w/h/dpi`。不传 `refreshRate` 时新屏使用系统默认，现屏保持原配置。调整已有屏需保存任务并手动停止该屏后重建。用 `vdstatus` 查看 `requestedRefreshRate`（0 为默认）与 `refreshRate`（系统报告的 Hz，-1 为不可用）。游戏实际帧率和发热取决于应用与设备。

`vdtriple` 一次处理三块内置虚拟屏，在其他应用上方显示需要允许悬浮窗。先用 `vdlist` 查看已有屏和手机尺寸。**只打开或重排三个小窗**执行下方命令，不会启动脚本。需要自定义新屏时，请直接使用带 `sizes` 的示例，避免先创建默认尺寸的屏。

```json
{"name":"vd_control","arguments":{"op":"vdtriple","mode":"show"}}
```

**同一脚本对比三种尺寸**时，先把支持多实例的纯界面脚本放在操作目录下的 `测试/界面对比.js`，或换成实际路径。Rhino、QuickJS 和 Node.js 均按文件或工程自动选引擎。每行单独调用，确认三屏界面都已绘制后再调最后一行生成对比图。

```jsonl
{"name":"vd_control","arguments":{"op":"vdlist"}}
{"name":"vd_control","arguments":{"op":"vdtriple","mode":"run","path":"测试/界面对比.js","sizes":[{"slot":1,"w":720,"h":1600,"dpi":320},{"slot":2,"w":1080,"h":2400,"dpi":420},{"slot":3,"w":1200,"h":800,"dpi":240}]}}
{"name":"vd_control","arguments":{"op":"vdcompare"}}
```

- `mode` 必填。仅 `run` 传 `path`，可选操作目录内的 `.js`、`.mjs` 或含 `project.json` 的项目目录。调用一次会在每个可用屏上各运行一份，脚本的存储和网络副作用可能共享。
- `sizes` 可省略或传空数组，最多三项。每项必填 `slot/w/h/dpi`，`slot` 为 1～3 且不可重复。未列出的位置沿用已有屏，新屏匹配手机。若已有屏与要求不同，预检返回 `VD_EXISTS_SIZE_MISMATCH`，不重建原屏。要保留原尺寸就省略该项。
- 检查 `count` 成功数和 `screens[]` 的 `slot`、`displayId`、实际尺寸、`ok`、`code` 和 `error`。部分失败时顶层也为 `ok:false`，错误码 `VD_TRIPLE_PARTIAL`，其余屏可能已成功。已有脚本的屏在 `run` 时返回 `VD_SCRIPT_BUSY`。先用 `vdscripts` 按屏核对，避免重复提交。
- 保留各屏的 `runId` 和 `executionId`。单停一个脚本用 `vdscriptstop` 加实际 `displayId` 和该次 `runId`。单独重排一个小窗可用 `{"op":"vdfloat","slot":2,"mode":"tile"}`，已收起会展开。只显示并保留现有位置和收起状态用 `show`。只查看已有任务无需再次运行脚本。

### 分析虚拟屏里的长页面

打开虚拟屏小窗后，点 AI 悬浮球的「布局」，选显示分辨率和 ID 的目标屏。需要 Android 11 及以上和已开启的无障碍服务。画框按小窗位置和缩放显示，属性保留虚拟屏原始坐标。刷新只读取所选屏。小窗被移动或关闭后请重新选屏。读已保存的快照从「手机主屏」进入。

竖屏小窗放大后，点顶部三点菜单中的裁边图标可隐藏一段状态栏高度的画面，再点还原。若应用把内容画到顶端，请保留完整画面。裁边只改变本地预览，脚本、截图和 MCP 均使用完整分辨率。

先用 `vdlist` 找到当前屏，以下示例用 1 号槽查询。需要在多次调用之间锁定同一块屏时，另传实际 `displayId`，屏重建后重新读取。

```jsonl
{"name":"vd_control","arguments":{"op":"vdlist"}}
{"name":"vd_control","arguments":{"op":"vdtree","slot":1,"text":"首页","maxNodes":5}}
```

- `vdtree` 在同一快照内逐页查找，再按可见范围和可选的文字或描述精确筛选。看 `snapshotNodeCount`、`visibleCount`、`matchedCount` 和 `count`，分别表示已采集、可见、匹配和实际返回的数量。返回上限 `maxNodes` 默认 80，最多 300。要找后面的控件，直接传 `text`。
- `outputLimited` 表示返回行数达到限制且还有匹配。`snapshotTruncated` 表示采集本身不完整，查看 `snapshotTruncationReason`。内部快照最多 2000 个节点，仍有时间、深度和字节上限。兼容字段 `truncated` 在任意一种限制生效时为真。
- `vdclick` 需要 `text`。同名多项、采集不全或复核发现目标已变都会拒绝点击。先看 `vdtree` 返回的 `bounds`（左、上、宽、高），确认位置后可用 `vdtap`。视频内嵌文字未必有无障碍节点，可用 `vdshot` 看原图。

## 让 AI 传大文件

从 dev-1824 起，`/mcp/core` 和 `/mcp` 的 `initialize` 响应都会在 `instructions` 里提示 `file_transfer_guide`。电脑上的 AI 客户端能访问本地文件和手机 HTTP 地址时，只需告诉 AI 传输方向、源文件和目标路径。

AI 用 `file_upload` 或 `file_download` 创建会话，电脑通过同源的 `streamUrl` 或 `streamPath` 直传文件，最后用 `file_resume` 的 `finish` 校验并提交。下载先在本地核对大小和 SHA-256，提交成功后再改名。文件内容不进入对话。详见[上传、下载和续传示例](MCP大文件传输.md)。

## 用 MCP 下载编译工具链

连接手机完整地址 `http://<手机 IP>:8765/mcp`，端口以设备页为准。先调用 `apk_component_status {}` 查看工具与编译环境的安装状态，再用下表中的 ID 安装需要的组件。

OCR、打包组件、象棋、内置 ADB、轻量模板和 YOLO 示例模型属于[文件组件](编译指南.md)，用 `file_component_list {}` 查询。`apk-resources` 提供 Android 编译资源，打包脚本用的轻量模板 ID 为 `apk-template`。

| 工具链界面 | 组件 ID |
| --- | --- |
| Android Java 的 APK 资源组件 | `apk-resources` |
| JDK | `android-jdk` |
| Android SDK | `android-sdk` |
| Gradle | `android-gradle` |
| C/C++ 工具链 | `cpp` |

例如，在 MCP 连接中发送以下 JSON-RPC 参数可下载 Gradle。返回 `jobId` 后，用 `apk_job_status {jobId}` 查状态，完成后用 `apk_job_result {jobId}` 看结果，再读 `apk_component_status {}` 核对已安装版本和来源。

```json
{
  "jsonrpc": "2.0",
  "id": 1,
  "method": "tools/call",
  "params": {
    "name": "apk_component_install",
    "arguments": {"component": "android-gradle", "background": true}
  }
}
```

从 dev-1723 起，完整 MCP 目录的状态、安装和删除工具都会列出这三个 `android-*` ID。升级后重新连接 `/mcp`，让客户端刷新工具列表。dev-1722 也可通过原始 `tools/call` 传入 ID。JDK、SDK、Gradle 同时提供局域网和 GitHub 组件源，APK 资源组件和 C/C++ 使用各自的组件清单。通常可省略 `manifestUrl`，让服务选择可用源。

连接失败时先核对设备页是否显示服务运行中、两端能否互访。节点分析和截图按工具提示在手机上确认相应权限。MCP 服务应在可信网络内使用。
