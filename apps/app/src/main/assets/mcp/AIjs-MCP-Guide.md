# AI.js Pro MCP 使用说明

本说明对应本项目的 Rhino / QuickJS / Node.js 三引擎和当前公开工具。先调用 list_engines 确认可用引擎。

逆向 APK / DEX / SO：先 `reverse_guide({"topic":"index"})` → `reverse_capabilities({})` → `reverse_plan({"goal":"inspect"})`。独立教程、完整工具参数示例、组件安装、后台任务及错误处理已内置；不用从历史聊天找说明。标准 MCP 客户端还可通过 `resources/list/read` 读取 `aijs://reverse/guide`、`aijs://reverse/workflows`，通过 `prompts/list/get` 取得工作流提示模板。手机「文件与 APK 工具」也可打开同源调用指南。

## 轻量连接

日常脚本、日志和 API 文档用 `/mcp/core`。将现有 MCP 地址末尾改为 `/mcp/core` 后重连并刷新工具列表。同一聊天保留一个地址即可，避免重复加载工具目录。轻量地址默认公布常用工具及完整参数，可以用 `tool_schema` 查已知工具。需要发现完整目录时用 `/mcp`。

`get_ui_layout` 在轻量地址默认遍历最多 80 个节点，`nodes` 数组的 JSON 预算为 24 KiB。可调整 `maxNodes` 和 `maxBytes`，或使用 `ui_find` 按文字、控件 ID 等定位目标。显式请求的 XML 与窗口诊断另行返回。

`learn_aijspro_skill` 默认返回章节目录，传 `section` 只读需要的一节。需要导出整份指南时传 `section=all`。轻量地址的 MCP 指南正文从 `structuredContent.data.text` 读取。`read_api_doc` 默认每页 4,000 个 UTF-16 码元，`includeExamples=false`，可显式调整。`read_script`、`read_sample` 默认每页 8,192 字节。按 `nextOffset` 续读。

## 工具分类

tools/list 的每项都带 category/categoryTitle，description 也以 [分类] 开头；get_status 的 toolCategories 返回各类数量。分类只用于导航，不改变工具名、参数和权限。

| 分类 | 工具 |
|---|---|
| 状态与诊断 | get_status（含 `toolCatalog`/`mcp`/`template`/`toolCategories`/`baseline` 等自检块）、**get_baseline**、read_apk_logs、get_mcp_log |
| 脚本与执行 | list_scripts、read_script、search_scripts、continue_result、run_script、check_syntax、list_executions、get_execution、wait_execution、stop_script、stop_all_scripts |
| 工作区 | workspace_open/list/read/write/delete/diff/request_apply/mkdir/cancel/cleanup |
| 项目目录 | project_folder（state/create/set/tidy；产出自动归置） |
| 引擎与 API | list_engines、list_engine_api、probe_engine_api、engine_api_diff、call_engine_api |
| 设备与无障碍 | get_ui_layout、capture_screen、**dev_screen_diff**、ui_find/click/long_click/node_action/input/swipe/global/wait/scroll、app_list/info/launch/open_settings/open_url、apk_install/uninstall |
| 终端与构建 | terminal_exec/read/write/stop/list（app / shizuku / adb）、shell_rish、get_build_tools、privilege_control（内置 ADB） |
| 悬浮窗 | viewhost_control（三引擎脚本 View 托管）、list_overlays、close_overlays（无参仅清 MCP 所在进程的浮窗，不停止脚本） |
| 示例与帮助 | search_api_docs、read_api_doc、list_samples、read_sample、learn_aijspro_skill |
| 文件与 APK 工具 | toolkit_status、file_*、zip_*、apk_*（工作区/会话/列表/读取/编辑/搜索/DEX/Smali/资源/ELF/打包/签名元数据；签名元数据不是密码学验签）、**vm_survey**、**chain_resume**、**crypto_** |
| 逆向分析 | reverse_guide/capabilities/plan、**entry_**、Apktool 工程解包/回编译、native_*、yara_scan、native_emulate、frida_*；按需组件状态以 apk_component_status 为准 |

## 快速开始（AI 客户端必读）

1. 先调用一次 learn_aijspro_skill，再调用 get_status / list_scripts / list_engines 了解现场。
2. 只读：list_scripts → read_script / search_scripts；不要猜文件是否存在。
3. 运行：run_script 的 path/file/source 三选一；path/file 仅支持操作目录内的 .js 文件（.mjs/.auto/.xml 目前只能从手机运行）；需要结果与错误日志必须 wait:true（timeoutSeconds 建议 30~120）。
4. 改真实文件：workspace_open → workspace_read/write/delete → workspace_diff → workspace_request_apply（workspace_write 本身不落盘）。
5. 任何失败：先看返回的 error/status，再调用 get_execution / wait_execution / get_mcp_log；不要重复猜参数。

清理浮窗前先 `list_overlays` 看 `pid/ownerEngineId`。`close_overlays({})` 仅移除 MCP 所在进程登记的 View，不停止其它脚本，也不保证移除其它进程的浮窗；返回的 `overlayCount` 是跨进程剩余项。指定 `executionId` 会定向停止对应的 MCP 任务并清理其浮窗；需要停止全部脚本时显式使用 `stop_all_scripts`。

## 返回结构与参数错误（新版兼容契约）

轻量地址对原本有长正文镜像的结果保留一份完整的 `structuredContent`，`content[0].text` 给简短摘要。只支持读取兼容文本的客户端可继续用 `/mcp`。

### 扁平标量工具（get_status / toolkit_status / get_build_tools）

这三个工具的新版本会同时提供两种读法：

- content[0].text：保持旧扁平 JSON，老代码继续按原字段读，形状不变；
- structuredContent：标准信封 {ok:true,data:{...}}，data 内是同一批标量字段。

新代码优先读 structuredContent.data；老代码继续读 content[0].text 即可。若当前构建还没有 data 镜像（升级前），以 content[0].text 为准；升级后两处字段应等价，不要因为多了一个 data 就认为旧字段被删除。当前实现里 get_status/get_build_tools 已加镜像；toolkit_status 结果来自 :tools 桥接进程，若该构建尚未镜像同样以 text 为准。

`get_status` 里还有几块**不属于扁平标量**的自检信息，不要漏读：`toolCatalog{toolCount,build,fingerprint}` 与顶层 `toolCount`/`canonicalToolCount`（K40 **dev-1433** 实测 **225 / 216**，另有 **16 个只派发族别名**不进 tools/list）、`mcp{...}`（MCP 服务自身状态，字段与排查顺序见 Playbook「get_status.mcp」）、`template{source,path,sizeBytes,sha256,engineRequireRootFix,templateStale,warnings,nextActions}`（dev-1404：打包**实际会用哪份模板**、是否含 require 根修复——`templateStale=true` 时按 `nextActions` 重建模板）、`toolCategories{}`（各分类工具数）、以及 `baseline{}`/`jobs{}`/`limits{}`/`outputConventions{}`。

### 参数类错误的 error.details

INVALID_ARGUMENT 或缺参数时，人类可读的 message 仍会给「可用参数/必填/tool_schema 提示」；新版本还会在 structuredContent.error.details 提供机读字段：

- tool：工具名；
- availableParameters[]：该工具可用参数名；
- required[]：必填参数名；
- schemaTool："tool_schema"（可直接调用 tool_schema 查完整类型/默认值/别名）；当前实现也可能附 schemaArguments，作为 tool_schema 的 arguments 快捷值。

机读请读 error.details，不要解析 message；顶层 details 可能作为镜像出现，以 error.details 为准。若旧构建没有 details，退回 message + tool_schema，不要声称参数可用。

**参数默认值以 `tool_schema` 为准**（工具描述里的「省略时=…」与 schema 的 `default` 同源；不要凭旧文档猜必填）。dev-1416 起放宽了一批假必填：`file_list` **零必填**（`recursive` 缺省 false、`limit` 缺省 200）、`file_search.recursive` 缺省 true、`file_copy.overwrite` 缺省 false、`file_replace_text.expectedReplacements` 缺省 -1、`zip_create.level` 缺省 6；安全闸仍保留必填（`file_delete_directory.recursive`、`zip_extract.overwrite`、`zip_create.overwrite`）。

## 产出目录约定（必须遵守）

> 这是产品行为，不是建议。所有 MCP 产出都归到**项目目录**，不再散落在脚本根；AI 一上手就先读本节。

1. **统一位置**：APK/ZIP、反编译结果、截图、导出的证据/JSON/日志，一律放操作根下的项目目录 `<root>/<项目名>/`（例如 `<root>/云镜分析/build/out.apk`）。
2. **没有就先建**：先调 `project_folder {action:"create",name:"云镜分析"}`；再用 `project_folder {action:"set",name:"云镜分析"}` 设为默认项目。`state` 可随时查看根目录/当前项目/已有项目。
3. **不要直接写根目录**：`<root>/out.apk`、`<root>/__verify/x.apk`、`tmp/out/test` 这类一次性名字都不要再出现；用项目名 + 子目录（`build/`、`recovered/`、`analysis/`、`screenshots/`）。
4. **工具会自动归置**：裸文件名或落在根目录的输出会被改写进默认项目，返回体出现 `organized:{from,to,projectDir,reason}`。**看到 `organized` 就说明你原本写错了位置**；下次直接传项目目录，而不是反复依赖自动归置。
5. **显式关闭**：确实需要关闭自动归置时传 `organize:false`（例如一次性只读/临时命令）；不要用它绕过项目目录约定。

`project_folder` 用法：
```json
{"name":"project_folder","arguments":{"action":"state"}}
{"name":"project_folder","arguments":{"action":"create","name":"云镜分析"}}
{"name":"project_folder","arguments":{"action":"set","name":"云镜分析"}}
{"name":"project_folder","arguments":{"action":"tidy","dryRun":true}}
```

- `state`：查看操作根、当前/默认项目、已有项目；不确定放哪时先看它。
- `create`：在 `<root>/<name>/` 创建项目目录；已存在时幂等返回项目路径。
- `set`：把项目设为默认，后续裸输出/自动归置都落到它。
- `tidy`：把已有散落产物收进项目；**默认 `dryRun:true`**，先看计划，确认后传 `dryRun:false` 执行；只移动/归置，不删除源文件。

正确示例：
```json
{"name":"file_create_directory","arguments":{"path":"云镜分析/notes"}}
{"name":"file_edit_text","arguments":{"path":"云镜分析/notes/todo.txt","targetVersion":"missing","encoding":"utf-8","edits":[{"mode":"write_target","matchText":"","writeText":"hello"}]}}
{"name":"file_create_directory","arguments":{"path":"云镜分析/build"}}
{"name":"apk_build","arguments":{"workspaceId":"${WORKSPACE_ID}","editSessionId":"${EDIT_SESSION_ID}","overwrite":true,"sign":true,"outputName":"/storage/emulated/0/脚本/云镜分析/build/app-signed.apk"}}
{"name":"apk_job_export","arguments":{"jobId":"${JOB_ID}","outPath":"云镜分析/recovered/job-result.json"}}
```

**怎么验证**：
1. `project_folder {action:"state"}` 记录 `root/currentProject/projects`；
2. 调 `project_folder {action:"create",name:"验证项目"}` 和 `set` 后，用裸文件名/根目录路径调用一个输出工具（如 `file_edit_text`），返回应出现 `organized.from/to/projectDir/reason`；
3. 再按 `<root>/验证项目/build/out.apk` 直传项目路径，返回不应再有 `organized`；
4. `project_folder {action:"tidy"}` 应默认 `dryRun:true` 并列出计划；确认后再传 `dryRun:false`，用 `file_list` 核对文件在项目目录内。


## API 文档与代码示例（离线）

编写脚本前先用 `search_api_docs` 查接口，再用 `read_api_doc` 阅读参数、返回值、兼容范围及完整示例。两项工具读取与 App「API 文档」完全相同的离线索引，不访问网络、不占用三引擎运行槽、不执行示例。

```json
{"name":"search_api_docs","arguments":{"query":"loadResources","engine":"nodejs","limit":5}}
{"name":"read_api_doc","arguments":{"id":"上一步返回的 api-N","indexSha256":"上一步返回的 indexSha256"}}
```

- 搜索：`query` 可省略（列目录），支持多个空格分隔关键词、不区分大小写；`engine=all/rhino/quickjs/nodejs`（兼容 node/node24/rhinojs），`kind=all/guide/legacy`；`category` 必须精确使用响应 `categories` 中的一项，省略表示全部。`offset=0`、`limit=10`，limit 范围 1..20；用 `nextOffset` 继续搜索页。
- 读取：`id` 使用搜索结果，推荐同时带 `indexSha256`，App 更新后旧索引会明确报错、要求重搜，避免同一 ID 指向不同内容。返回 `contentFormat=markdown` 的 `content`，代码保留缩进、换行、中文。`offset/nextOffset/contentLength` 是 UTF-16 字符数，`maxChars=16000`、范围 128..32000；`hasMore=true` 时用 `nextOffset` 继续拼接，分页可能经过代码块中间。
- 详细条目可用 `category="API 详解与实践"` 查询。搜索结果带 `sectionTitles` / `exampleCount`；`read_api_doc` 可传 `section` 精确读取“参数”“返回值”“权限与前置条件”等目录项，省略则读全文。返回 `sections` 目录和 `examples:[{language,code}]` 原文代码数组；只在内容未分页时返回完整 examples，分段时 `examplesOmittedReason=paged_content`。只读说明可设 `includeExamples=false`，必须是 JSON 布尔值。高亮色与 HTML 装饰只供人看，MCP 始终读取纯 Markdown/原文代码。
- 每项返回 `kind/source/engines`，`supportEvidence=documentation_only`。`guide` 是现行使用手册/Node 专题，`legacy` 是传统 Rhino 原文，不能推断 QuickJS/Node 支持。真实导出/成员用 `list_engine_api` / `probe_engine_api` 探测；同名函数的行为仍需目标引擎验证。
- 文档工具是只读能力，不需要脚本执行/写入权限。示例工程仍通过 `list_samples` / `read_sample` 读取；没有搜索结果时不要凭空编造接口。
### 文档与实现不一致：先看 list_engine_api.documented（.4 实战反馈：matchTemplateMulti）

> 来源：`.4` 的 poker-recog 反馈：旧文档把 `matchTemplateMulti` 写成「仍未接入 Node24」，但 `list_engine_api` 里本来就有，真机实测 21ms 可用。以下是对账方法，不要再用旧文档反推实现不存在。

- **`documented` 的含义**：`list_engine_api {"engine":"nodejs","module":"image"}` 每项带 `documented`/`documentedItems`/`build`；`documented:false` 只表示当前离线索引没有逐成员记录（标题/指南启发式），不是运行时能力判定。`build` 告诉你索引对应版本。
- **三步实测**：
  1. `probe_engine_api {"engine":"nodejs","module":"image","name":"matchTemplateMulti"}` 看导出类型/arity；
  2. `run_script {"engine":"nodejs","path":"<示例根>/图片与颜色处理/多模板匹配(matchTemplateMulti).js","wait":true,"timeoutSeconds":60}`（示例名用 `list_samples` 查找），预期 `ok:true`、`api:Image.matchTemplateMulti`；
  3. 需要组合参数时用 `call_engine_api` 直接调用并记录耗时/返回；只有 probe 与 run_script 都明确不存在/报未实现，才写「未接入」，并附 `build` 和错误原文。
- 旧文档源（当前定位到 `docs/guides/Node24基础自动化API.md` §3.3）仍有同类『matchTemplate（多结果）…仍未接入』的过期句子（与 `.4` 反馈的 `matchTemplateMulti` 在同一段/同一批结论）；已报告维护者修源并重建索引。本页只改随包 `assets/mcp` 文档，`search_api_docs` 若读到旧句子，以上面的实测为准。


## 界面工作室 ui_studio

### dev-1760 交互与布局

- 原图预览的 `clickId` 和 `steps` 中的 `click` 共用可见范围检查。控件和动作接收者与视口、各级裁剪区没有共同可见像素时，返回 `performed:false`、`visibleInViewport:false`、`reason:"OUTSIDE_VIEWPORT"`，页面、文字和开关保持原状。部分可见时允许模拟点击。不会自动滚到屏外按钮。离屏渲染只检查几何裁剪，`hitTestVerified:false` 表示没有验证实际触摸命中或其他控件遮挡。
- 离屏 `setText` 改变自动高度文本后，预览会先重排当前页，再判定后续点击和生成最终原图。跨页返回保留本次请求内的改动。若并发出图返回 `PREVIEW_BUSY` 且 `retrySameArguments:true`，请等当前预览完成后原样重试。
- 在绝对布局中纵向重复节点，`autoHeight:true` 会根据上一行实测高度和 `repeat.gap` 计算下一行位置。首行 y 为 216、行高 24、间距 4 时，前三行从 216、244、272 开始。固定行高使用原稿高度，横向重复和流式布局保留各自的规则。
- `runtime_targets` 会向已登记的进程重新查询窗口。`discoveryStatus` 区分：`READY`（已发现可用的运行窗口）、`NO_ENDPOINT`（未发现运行进程：请先运行脚本并保持界面打开）、`NO_WINDOW`（已发现运行进程，但没有运行窗口：请运行带界面的脚本并保持窗口打开）、`WINDOW_NOT_READY`（运行窗口尚未挂载或未完成测量：请等界面就绪后重试）、`UNAVAILABLE`（运行进程失联或未及时响应：请确认脚本仍在运行后重试）。手机端“选择运行窗口”的提示与 MCP `runtimeRules` 共用 `StudioLiveChannel.DiscoveryReason.reason` 的同一份文案。目标和 ViewHost 各有自己的 ID。窗口重新挂载后应重新获取目标。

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

### 提交与预览

用 `ui_studio` 在手机上校验、预览和接收界面设计稿，支持 Rhino、QuickJS 和 Node.js。

### dev-1758 实时联动与模块保存

- `project_preview` 传入口 `path` 和选定的 `layoutId`，或只传单布局 `source`，直接离屏出 PNG。传 `output=table` 查看控件坐标。不会执行项目。
- `project_import` 返回源模块的 `sha256`。先检查 `project_rewrite` 的结果，确认要保存后才传 `project_apply(path,layoutId,document,expectedSha256)`。它用原入口定位实际模块。回退用 `project_rollback(path,expectedSha256)`，此时传保存结果里的**模块路径**和**新哈希**。都需要写权限。冲突后请重新扫描。只保留最近 20 份版本。
- 对已运行的脚本使用 `runtime_targets`，根据脚本、引擎和窗口类型确认 `targetId`，与 ViewHost 的目标 ID 独立。用 `runtime_import(targetId)` 读取独立平铺底稿，动态控件、业务监听和样式不保证还原。已有稿件请用 `runtime_match(targetId,document,pageId?)` 对照可见控件。优先唯一 ID，再用同类唯一文字，不按位置猜测。
- 核对匹配项后，`runtime_begin(targetId,queryId,indices)` 传本次匹配中要改的可编辑索引。取返回的 `token`，用 `runtime_move` 调整。例如下方示例假定第 3 项已绑定。各增量以开始联动时的 dp 为基准，不累加，未给出的轴为 0。
- 完成、取消或出错都要调用 `runtime_end(targetId,token,keep=false)`。默认复原，`keep=true` 只保留当前窗口的显示效果。5 分钟无移动自动恢复。窗口换源或控件重建后重新匹配。运行操作需要脚本执行权限，联动不会重启脚本或写入源码。

```json
{"action":"runtime_move","targetId":"替换为运行窗口ID","token":"替换为联动凭据","changes":[{"index":3,"dx":16,"dy":8,"dw":12,"dh":0}]}
```

### 入口扫描与静态设计

dev-1757 起可从工程入口编辑模块化脚本。先传 `{"action":"project_scan","path":"项目/main.js"}`，也可传工程目录、project.json 或 package.json。工作室沿本地静态引用查找布局，包括悬浮窗。按 layouts 中的 path、line 和 location 选定 layoutId，检查 warnings。动态拼接路径和运行时创建的控件可能无法识别。

保持最初的 path，传 project_import 和 layoutId 取设计稿，用 edit 调整、preview 检查，再把改好的 document、原 path 与 layoutId 交给 project_rewrite。按 nextOffset 拼接 code，返回的 path 才是界面模块。只生成副本，不写盘、不运行脚本。源文件变更后重新扫描。

1. 多页自由布局传 `{"version":2}` 取 `structuredContent.data.sample`、`rules` 和 `editRules`。空参数仍取 v1 纵向模板。由当前 MCP 客户端的 AI 生成设计稿，不要提交模型密钥。
2. 传 `action=validate` 和完整的 `document`，先看 valid、errors，再查 warnings。v2 的 `action=preview` 默认返回第一页前 32 个控件，含相对和绝对坐标，按 `pageIds` 选 `pageId`，按 `nextOffset` 续读。需原图时传 `output=image`，可附 `data` 示例值与 `clickId`，读取 PNG 和 click 结果。真机离屏渲染不执行项目业务。
3. 用户要求交稿时，传 `action=submit`、`document`、可选的 `title` 与 `engine`。返回 `status=queued` 和 `id` 表示已进收件箱。手机打开「编程器 → 其他 → 界面工作室」，在自由设计页点「更多 → MCP 收件箱」，纵向模板直接点「MCP 收件箱」。用户确认后才应用，不要把排队当作已应用或已运行。
4. 仅需源码时传 `action=export`、`document` 和 `engine=rhino|quickjs|node`。按 `nextOffset` 续读 `code`。导出只返回文本，不会保存脚本。

回归记录应使用首段 `build` 区分应用版本，`version` 是稿件格式。v1 直接传 `preview(output=image)` 可按临时升级的布局渲染，`upgradedForPreview=true` 表示未改原稿。升级时 v1 需提供 root 对象和 actions 数组，缺 document.version 时可用请求顶层 version=1。v2 的 pages 稿件直接 validate。

dev-1754 可用 `schema(version=2,example=patterns)` 获取双页 sample。v2 的 symbols 定义复用组件，repeat.data 按行展开。edit 使用源 ID，setSymbol 改所有实例，detach 拆分实例或列表。展开后全稿至多 128 个控件。预览和运行使用展开 ID，例如 mix_1_name。backgroundImage 支持资源名，backgroundScale 可选 cover、contain、stretch。MCP 离屏预览不读取文件路径，请看 placeholderIds。

用 sample 作 document，调用 `preview(output=image,steps=[{"op":"click","id":"open"},{"op":"input","id":"nickname","value":"夜航"},{"op":"slide","id":"volume","value":72},{"op":"check","id":"shuffle","value":true},{"op":"click","id":"back"}])`。允许 1 到 32 步，不能与 clickId 同传。检查 steps 和最后一页 PNG。预览只模拟稿件交互，无业务副作用，状态限本次请求。

原生 Android 工程在 `ui_studio` 使用 `path` 指向脚本目录内 `res/layout[-限定符]/文件.xml`。先 android_read 取 nodes 和 sha256。android_preview 支持 dark、widthDp、heightDp 及临时 source 或 edits。android_edit 用 `edits:[{"id":"title","attrs":{"android:text":"收藏"}}]` 查看差异，确认后 android_apply 传相同 edits 和原 expectedSha256。android_rollback 传保存后的 expectedSha256。只对可信工程用 android_build（当前 expectedSha256、confirmBuild=true），android_build_status 传 jobId。构建会执行工程代码，成功后需手动安装。预览不会运行项目监听器，不支持 Compose 源码回写。

已有项目使用 v2 单页组件，按以下顺序操作。

- 页面和卡片等的 `background` 可填 `"linear-gradient(180deg,#7C5CFF,#22D3A6)"`，或在纯色底上设置 `"gradient":{"angle":90,"colors":["$brand","#22D3A6"]}`。支持 2 至 8 个等距色值，可引用已定义的主题色，默认 180 度向下。

- `validate` 默认检查全稿。指定 `pageId` 后只对该页报告布局告警，结构校验仍覆盖全稿。`preview` 只报告展示页。用相同的 `document`、`pageId` 和 `widthDp`（240 至 800，默认稿件宽度）校验、预览和组件导出。`valid=true` 只表示结构正确，还要查 `layoutOk` 与 `warnings` 中的越界、重叠和小点击区。有意叠放可设 `allowOverlap=true`。
- `export` 加 `mode=component` 与 `pageId`。布局告警不拦截导出。首段 `offset=0` 带 `warnings`，续段 `warningsOffset=0` 指向首段。各段都有 `layoutOk`、`pageId`、`widthDp` 和 `widthMode`。另看实际 `fitMode`。保持参数一致，按 `nextOffset` 续读到 null，只拼接 `code`。
- 页面 `fitMode` 可选 `auto`、`proportional`、`width`。自动模式下，自由布局且没有自动高度项时等比缩放，其余页面按宽度重排。需要强制等比时用 `{"op":"update","id":"home","props":{"fitMode":"proportional"}}`。改好设计稿后重新导出组件。页面诊断及组件分段中的 `fitMode` 表示本次实际策略。
- `proportional` 以稿件宽度为基准，同步调整横纵位置、宽高、字号、内边距、间距和圆角，适合固定比例卡片。阅读界面可用 `width`，保留字号和纵向尺寸，让 `autoHeight` 文本换行。在 `column` 内使用 `fillWidth`，横向等分使用 `weight`。
- v2 所有控件都能声明 `action`。例如给整卡设置 `{"type":"setText","target":"status","value":"已打开"}`。单页导出默认只接业务事件。需要执行稿件动作时，给每次分段导出都传 `includeActions:true`。挂载时 `on[id]` 优先，未绑定时 `setText` 在组件内执行，跳页和关闭交给 `onAction(event)` 读取 `event.action`。组件不会自行关闭宿主。
- `input.text` 是提示，`input.value` 是初始字符串，可用 `data` 覆盖。请勿写入真实密码。内边距单侧优先，再按 `paddingX` 或 `paddingY`、`padding`、`inset` 依次取值，均为 0 至 96 的整数 dp。
- 原图预览使用 `dataMode:"partial"` 可跳过类型不匹配的示例值，按 ID 返回 `dataErrors`，默认 `strict`。预览表默认及上限均为 32 项。页面操作支持 `{"op":"movePage","id":"home","index":0}` 和 `{"op":"deletePage","id":"home"}`，保留至少一页，先处理指向待删页面的跳转。
- 在原项目 UI 线程调用 `var m=require('./mine').mount(container,{data:{count:'42'},on:{history:openHistory}})`。实测父容器内容宽优先，未测量时依次用 `mount` 的 `widthDp`、导出宽、稿件宽。长文用 `autoHeight` 配合纵向排列，需要滚动时设 `scroll`。用 `m.get(id)` 取控件，离开页面调用 `m.dispose()`。
- v2 窄屏标题可用 `{"op":"update","id":"title","props":{"autoHeight":true,"maxLines":2,"ellipsize":"end"}}`。仅 `text` 支持 `maxLines`（整数 1 至 64）与 `ellipsize`。限行默认尾部省略，设为 `none` 可隐藏省略号。固定高度可能放不下指定行数。要显示完整长文，使用自动高度并省略行数上限。
- v2 页面、容器、控件可设 `paddingLeft`、`paddingTop`、`paddingRight`、`paddingBottom`（各为 0 至 96 的整数 dp）。缺省方向继承轴向或通用内边距。例如 `{"padding":12,"paddingLeft":20,"paddingRight":0}` 的上下各 12dp、左 20dp、右 0dp。请在新版中重新导出组件。
- 挂载数据与 `m.update({count:'43'})` 按 ID 整批预检。开关和复选框传布尔值，进度与滑块传 0 至 100 的整数，分数或数字字符串会拒绝整批。预检失败时已有值不变。程序更新不触发业务点击。

旧稿传 `action=upgrade` 和 v1 `document` 转换为 v2。编辑传 `action=edit`、完整 v2 `document` 和一个 `operation` 对象，如 `{"op":"update","id":"title","props":{"text":"我的工具"}}`。下一次调用使用返回的 `document`，不会自动保存。设 `includeDocument=false` 只取 changes 和摘要。

修改旧脚本先用 `action=import_script,version=2,source=原文` 提取布局，再用 `edit` 调整设计稿。用 `action=rewrite_script`、同一份完整原文 `source` 和修改后的 `document` 生成保留原业务的副本。按 `nextOffset` 分段读取 `code` 至 null。`preserved=true`、`written=false` 表示仅返回副本，未写盘或执行。保留原 ID、类型和监听器，不用独立 `export` 覆盖旧脚本。

旧内联 XML 用 v2 稿件回写时，检查首段 `appliedFields`、`designOnlyFields`、`unsupportedFields` 和 `skippedReasons`。模拟 `action` 留在设计稿，原监听器照常保留。可安全映射的卡片圆角等会写回。普通按钮的 `radius`、被绑定保护的圆角或无法映射的渐变会按 ID 列出跳过原因和替代办法，其他安全修改仍可写入副本。每组最多 32 项，`fieldsTruncated=true` 表示有省略。无法安全映射的布局改动（如 `layout`、`gap`、`autoHeight`）仍整批拒绝，请撤回冲突或导出组件。主题色引用会解析为实际颜色。DESIGN.md 可提供裸 YAML、Markdown 分节、列表或表格，导入后检查 summary。

导入脚本或 JSON 用 `action=import_script`，静态 HTML 或 DESIGN.md 用 `action=import_stitch`。用 `source` 传正文，最多 256 KiB，不传本地路径或链接。只看导入结果摘要时设 `includeDocument=false`。需要完整参数时调用 `tool_schema({"tool":"ui_studio"})`。

## 高级版兼容入口

| 高级版名称 | 本项目名称 | 参数与结果 |
|---|---|---|
| getUiLayout | get_ui_layout | 可选 windowId、displayId、packageName、maxNodes、maxDepth、timeoutMillis；返回 nodeCount、节点属性、窗口和诊断，XML 可选 |
| captureScreen | capture_screen | 可选 format=png/jpg、quality=1..100、dataUri、maxWidth、timeoutMillis；返回 MCP image 和尺寸信息 |
| checkSyntax | check_syntax | code 必填；可选 engine=rhino/quickjs/nodejs、name；只编译，返回 valid、errors、executed=false |
| runScript | run_script | path/file/source 三选一；path/file 仅支持操作目录内的 .js 文件（.mjs/.auto/.xml 只能从手机运行）；可选 engine、wait、timeoutSeconds、name、workingDirectory、config |
| learnAutoJsSkill | learn_aijspro_skill | 返回本说明 |
| stopAllScripts | stop_all_scripts | 停止整个应用的脚本，包括非 MCP 启动的脚本 |
| getMcpLog | get_mcp_log | 可选 maxChars（默认 20000，最大 200000）、executionId、channel=script/service/all |

两套名称调用同一实现。客户端应从 tools/list 读取实际参数定义。JSON 参数中的布尔和数字要使用原生类型，不要传字符串 "true" 或 "100"。

## 权限与观察

手机端开启 MCP 服务后即可读写与运行；当前 dev 通道免令牌，客户端使用手机显示的 MCP URL。设备操作仍需要 Android 对应权限。

节点读取还需要启用 AI.js Pro 无障碍服务。默认选择当前应用窗口，避免把输入法或悬浮菜单当成目标；指定 windowId 可切换窗口。空节点时检查 success/readable/status/diagnostics，再使用截图确认页面。不能假设空树表示画面为空。

直接截图使用 Android 11+ 的无障碍截图通道，不占用脚本的 MediaProjection 会话。无障碍未开启或页面受系统保护时会返回失败原因。旧系统可通过脚本 requestScreenCapture()/captureScreen() 使用录屏权限。maxWidth=0 默认保留原图尺寸；缩小截图时按 sourceWidth/sourceHeight/scale 换算触摸坐标。

节点树默认最多 3000 个节点、64 层、3000ms；参数上限分别为 10000、128、15000ms。truncated=true 时不能认为已读完整页面。

## 无障碍 UI 自动化（无 root）

需要无障碍服务。省略窗口参数时，节点动作使用当前活动窗口。

| 工具 | 作用 |
|---|---|
| ui_find | 按 text/resourceId/contentDesc/className/bounds 或 x/y 查找节点，返回 matches（含中心坐标） |
| ui_click | 点击匹配节点；节点不可点击时尝试可点击祖先；也支持只给 x/y |
| ui_long_click | 长按匹配节点或坐标 |
| ui_node_action | 对匹配节点执行通用 UiObject 动作：copy/cut/paste/select/collapse/expand/dismiss/show/scroll*/contextClick/focus/accessibilityFocus/setSelection/scrollTo/setProgress；args 为对象 |
| ui_input | 向匹配的 editable 节点写入 text |
| ui_swipe | 按像素坐标滑动 |
| ui_global | back / home / recents / notifications |
| ui_wait | 阻塞等待匹配节点出现（上限 15s） |
| ui_scroll | 按 up/down/left/right 执行滑动手势 |

先用 `get_ui_layout({"windowsOnly":true})` 获取 `windows`，这次调用只做窗口发现。把目标的 `id` 作为顶层 `windowId` 传给读树、查找、点击或输入。可同时传 `displayId` 和 `packageName` 校验目标。窗口关闭或重建后重新发现；窗口匹配失败时，工具返回错误。

指定窗口的点击和长按通过目标节点执行，输入通过目标节点设置文本。独立坐标手势仍走 `ui_swipe` 等工具，显式窗口目标无法保证命中时会拒绝执行。系统自由窗口启动后，以无障碍窗口列表实际出现的窗口为准。ViewHost 的窗口由 `viewhost_control` 管理，虚拟屏按下文的显示 ID 与抓帧流程操作。

```json
{"name":"ui_find","arguments":{"text":"保存","windowId":42,"displayId":0,"packageName":"com.example"}}
{"name":"ui_click","arguments":{"text":"保存","windowId":42,"displayId":0,"packageName":"com.example"}}
{"name":"ui_input","arguments":{"resourceId":"com.example:id/input","text":"你好","windowId":42,"displayId":0,"packageName":"com.example"}}
```

其他选择器示例

```json
{"name":"ui_find","arguments":{"text":"安装","limit":10}}
{"name":"ui_click","arguments":{"text":"安装"}}
{"name":"ui_input","arguments":{"resourceId":"com.example:id/input","text":"你好"}}
{"name":"ui_node_action","arguments":{"text":"推荐","action":"scrollDown"}}
{"name":"ui_node_action","arguments":{"text":"输入框","action":"setSelection","args":{"start":0,"end":2}}}
{"name":"ui_swipe","arguments":{"x1":540,"y1":1800,"x2":540,"y2":600,"durationMillis":300}}
{"name":"ui_global","arguments":{"action":"back"}}
```

节点匹配是精确匹配（text/contentDesc/className；className 也接受简单名）；坐标以屏幕像素计。`ui_find` 的 `scannedNodeCount` 记录扫描数量，`hasMore:true` 表示确实还有匹配，`hasMore:null` 表示扫描上限或节点读取失败导致剩余匹配数未知。`truncationReason` 给出原因。

用 `get_ui_layout({"windowId":42,"pageSize":30})` 捕获节点树快照，后续 `get_ui_layout({"cursor":"上页的 nextCursor"})` 继续读取。页内节点和父节点编号都基于同一次捕获，快照最长保留 60 秒。`hasMore` 表示快照内还有页，原始遍历或快照保留是否截断看 `snapshotTruncated`。分页与 `windowsOnly`、`includeXml` 各自单独使用。
## Node floating_window 坐标系与根布局（.4 实战反馈）

> 来源：`.4` poker-recog 反馈：「浮窗坐标系目前完全没有文档，建议写清『根 View 的 layout_* 会被 WindowManager 无视、必须 match_parent + 子 View 固定 px』这类已经验证过的结论」。下面按已验证结论写成可执行步骤。
>
> 本节只讲 **Node** 的 `floating_window`；Rhino/QuickJS 用 `floaty`，API、坐标参数和根布局规则不是同一套，不要互相套用。

### 坐标系与换算

- `floating_window` 的 `setPosition(x,y)` / `setSize(w,h)` / `getPosition()` / `getSize()` 使用 **WindowManager 窗口坐标（Android px）**；不是截图像素、不是 dp。
- 同一台设备可能有 `panel`（物理面板）与 `appDisplay`/`windowBounds` 差异（挖孔、虚拟显示、缩放）。先量：

```json
{"name":"coordinate_convert","arguments":{"action":"state","measureScreenshot":true}}
```

返回里的 `spaces.panel`、`spaces.appDisplay`、`spaces.windowBounds`、`spaces.screenshot` 与 `affine` 要先核对。两者不一致时用两点 `calibrate`，不要把截图坐标直接当窗口坐标：

```json
{"name":"coordinate_convert","arguments":{"action":"convert","from":"window","to":"screenshot","point":[100,200]}}
```

### 根布局（已验证结论）

- **根 View 的 `layout_width`/`layout_height`/其它 `layout_*` 会被 WindowManager 的窗口参数覆盖/无视**；在根上写 `w="400"`、`h="200"` 不能决定窗口大小。
- 根必须 `match_parent` + `match_parent`；窗口大小用 `setSize(w,h)` 或 `createWindow({initialSize:{width,height}})` 控制。
- 子 View 用固定 px（或按 density 换算出的 px）；`match_parent` 只用于根，子控件不要依赖根的 `layout_*` 撑开。
- 位置/尺寸改变后用 `getPosition()`/`getSize()` 记录真实值；需要截图对位时用 `coordinate_convert` 换算，不要用截图缩放比反推窗口位置。

```js
const fw = require("floating_window");
if (!fw.canDrawOverlays()) { fw.manageDrawOverlays(); throw new Error("请先授权悬浮窗"); }
const w = fw.createWindow({initialPosition:{x:100,y:200}, touchable:true});
w.setViewFromXml(
  '<frame w="match_parent" h="match_parent">' +
  '<vertical w="360" h="120"><text id="t" text="demo"/></vertical>' +
  '</frame>'
);
w.show();
w.setSize(360, 120); // 窗口大小由 setSize/initialSize 控制；不要依赖根 layout_*
console.log(JSON.stringify({position:w.getPosition(), size:w.getSize()}));
```

### 常见坑与验证

| 症状 | 根因 | 正确做法 |
|---|---|---|
| 根写 `w="400"` 但窗口仍全屏/0 尺寸 | WindowManager 覆盖根 `layout_*` | 根 `match_parent`，用 `setSize`/`initialSize` 定窗口大小，子 View 定 px |
| 点击位置偏左/偏上 | 用截图坐标直接 `setPosition`（两者可能不同空间） | 先 `coordinate_convert state`；不一致就 `calibrate`，再 `convert` |
| `setPosition` 后 `getPosition` 对但画面没动 | 窗口还没 `show()`，或宿主的窗口参数未更新 | 先 `show()` 再 `setPosition`；重新 `getPosition/getSize` 并截图复核 |
| 子 View 挤在一起/被裁 | 子 View 用了 `match_parent` 或 dp/px 混用 | 子 View 固定 px；dp 先按 density 换算；根只负责窗口 |

**怎么验证**（`.4` dev-1359 已返回过同样的 hint）：
1. 先调 `coordinate_convert{action:"state",measureScreenshot:true}`，记录 `windowBounds` 与 `screenshot`；
2. 运行上面的脚本，创建 360×120 窗口在 (100,200)，记录 `getPosition/getSize`；
3. `capture_screen` 后对 (100,200) 调 `coordinate_convert{action:"convert",from:"window",to:"screenshot",point:[100,200]}`，确认窗口左上角与截图位置一致；
4. 再把根改成固定 `w/h` 重复一次；若窗口大小仍由 `setSize` 决定（而不是根属性），说明已验证结论成立；若相反，说明宿主实现变了，记录版本后报告。


## dev-1294 后的节点 API 变化（MCP 相关）

以下变化属于脚本侧 Node API（`require('accessibility')`）。MCP 现有 `ui_find` / `ui_click` / `ui_node_action` / `ui_input` 只覆盖固定定位子集，**没有**直接暴露分页/快照/身份字段；要用这些能力，请用 `run_script`（engine=nodejs）在脚本里调用，或先 `search_api_docs` / `read_api_doc` 查参数再运行。

### 快照完整性与分页（R05/R06）

| 调用 | 返回 / 行为 |
| --- | --- |
| `accessibility.snapshotInfo()` | `{nodes, complete, truncated, firstMissingPath, generation}`；`complete=false` 时 `firstMissingPath` 指出首个缺失节点路径 |
| `accessibility.treePage(limit[, cursor][, {signal}])` | 整棵树稳定分页；返回 `{nodes, complete, truncated, snapshotComplete, firstMissingPath, generation, seen, cursor}`，`complete=true` 时 `cursor=null` |
| `select(spec).findPage(limit[, cursor][, {signal}])` | 同一快照内的查询结果分页；字段与 `treePage` 一致 |

- **游标绑定代次**：把上一页返回的 `cursor` 原样传回续页。树内容或查询条件发生变化（代次不同）时明确报“分页游标已过期”，不会把两页拼成看似完整的树；此时从第一页重新开始。
- **取消**：`signal.aborted` 为真时抛“已取消”，不是静默返回空页。
- **截断如实报告**：宿主单次遍历预算未变（约 200 KiB JSON / 500 节点 / 5 秒 / 5000 次访问），被截断时只设置 `truncated/snapshotComplete/firstMissingPath`，**不返回被截断的节点**。`complete=true` 才代表本次快照完整；服务端 cursor 分页仍未实现，客户端只能如实报告截断。
- **BFS 只对完整快照生效**：`algorithm("BFS")` 在完整快照上按真实层序执行；快照被截断时明确拒绝，不拿截断的 DFS 结果排序冒充 BFS。

### 跨布局身份与过期（R07）

- 节点新增 `token`（宿主身份串）、`generation`（快照代次）、`isStale()`（是否已过期）。
- 插入/删除/列表复用后，同一 `path` 换成别的节点时 `isStale()=true`，动作返回 `false`，**不做坐标兜底**。
- `index` / `findOnce(index)` 仍是 `0..255`；更大位置用 `path` + 身份条件重新定位。

### Java 反射可变参数（R01）

- `Class.getMethod(name)`（省略空参数数组）现在可用，与 `getMethod(name, [])` 行为一致；零个/一个/多个 varargs 均支持，基本类型按组件类型收窄，固定参数重载优先于 varargs。
- **#14 反射示例（Rhino，dev-1374 起已修）**：Rhino **没有全局 `System`**（写 `java.lang.System`）；`Math.abs` 是 JS 函数，不是 `java.lang.reflect.Method`，所以 `Math.abs.invoke` 不是有效反射。必须从 `java.lang.Class.forName("java.lang.Math").getDeclaredMethods()` 里取 `abs(int)`，再 `.invoke(null, 5)`。dev-1374 起按目标形参收窄，直接传 Number 返回 `5`；dev-1373 及更早才需要 `new java.lang.Integer(5)` 包装。

**#14 可跑示例（Rhino）**：
```js
var methods = java.lang.Class.forName("java.lang.Math").getDeclaredMethods();
var abs = null;
for (var i = 0; i < methods.length; i++) {
  var m = methods[i];
  if (m.getName() === "abs" && m.getParameterTypes().length === 1 &&
      String(m.getParameterTypes()[0].getName()) === "int") { abs = m; break; }
}
if (!abs) throw new Error("Math.abs(int) not found");
var result = abs.invoke(null, 5);   // dev-1374+ 预期 5
console.log(result);
```

### QuickJS 的 ui.inflate（R04）与边界

- QuickJS 公开 `ui.inflate(xml, parent?, attachToParent?)`，返回真实 Android View 代理；`$ui.inflate` 仍未暴露（C++ 白名单 Proxy，需改 `quickjs_jni.cpp` 并重编 native）。
- Node 的 `ui.inflate` 仍**只接受 XML 字符串**，传布局资源 ID 会报“找不到布局”；返回的 View 未挂到父容器时 `getParent()` 为 null，是否属于真实视图树依产物路径而异（设备实测见 `docs/guides/API_REFERENCE.md` 的 Node UI 已知问题表）。
- 完整参数、引擎差异与设备实测见 `docs/guides/Node24控件选择器API.md`「dev-1294 新增」与 `docs/guides/API_REFERENCE.md`。

## 应用管理（无 root）

`app_list`、`app_info`、`app_launch`、`app_open_settings`、`app_open_url` 使用 PackageManager/Intent，无需 root。

`app_freeform` 请求系统在当前主显示器启动应用小窗。普通应用身份发起请求，支持默认竖窗、`reading`、`video`、`mini` 预设，也可用 `bounds` 提供 `[left, top, right, bottom]`。默认单位为比例 `ratio`，也可用 `px` 指定整数像素。`bounds` 与 `preset` 只能选一个。默认动画为 `system`，也可请求 `none`、`fade`、`slide`。

调用后在 `structuredContent.data` 读取 `REQUESTED` 状态、`requestedBounds` 和 `displayBounds`。`runtimeVerified=false` 时实际窗口模式和尺寸未知。有些系统会让已有任务维持原窗口状态，`featureDeclared` 是设备声明。隐藏接口不可用时返回 `FREEFORM_API_UNAVAILABLE`。确认小窗激活后可用现有无障碍工具读取节点。

`apk_install` 只打开系统 APK 安装器（Android 8+ 可能先要求允许安装未知应用），`apk_uninstall` 只打开系统卸载确认页；两者都必须由用户确认，**不会静默安装/卸载，也不报告“安装成功”**。返回里的 `requiresUserConfirmation=true`、`silentInstall=false`/`silentUninstall=false` 表示界面已打开，最终结果由系统 UI 决定。

```json
{"name":"app_list","arguments":{"query":"browser","includeSystem":true,"limit":20}}
{"name":"app_launch","arguments":{"packageName":"com.android.settings"}}
{"name":"app_freeform","arguments":{"packageName":"com.android.settings","preset":"portrait"}}
{"name":"app_open_settings","arguments":{"packageName":"com.example.app"}}
{"name":"app_open_url","arguments":{"url":"https://example.com"}}
```

### 终端里的 aijs-ui

手机终端可直接用 `/system/bin/am` 向本应用无障碍桥发命令（不需要 root；新版本 APK 才包含）：

```sh
am broadcast --user 0 -n com.jdkshen.aijspro/.mcp.AijsUiReceiver \
  -a com.jdkshen.aijspro.AIJS_UI --es command click --ei x 500 --ei y 900
```

支持 ping/status/click/tap/longClick/swipe/back/home/recents/notifications/input/settext；结果写入应用私有 `files/aijs-ui/last-result.json`，普通 am broadcast 不展示结果，可用终端读取该文件或看 logcat tag=AijsUi。receiver 不导出，只接受同 UID 显式广播。

## 检查并执行

```json
{"name":"checkSyntax","arguments":{"engine":"quickjs","code":"console.log('hello');"}}
```

```json
{"name":"runScript","arguments":{"engine":"quickjs","source":"console.log('hello'); 1 + 2;","wait":true,"timeoutSeconds":30}}
```

source 在内存中执行，不写入或覆盖真实脚本。workingDirectory 默认操作目录；文件入口默认文件所在目录，路径均限制在手机选定的 MCP 操作目录内。

config 支持：

- path：工作目录字符串；或模块搜索目录数组。
- workingDirectory：工作目录；显式字段优先于 path 字符串。
- engine：引擎；顶层 engine 优先。
- delay、interval：0..600000 毫秒。
- loopTimes：默认 1；0 表示持续循环，其他值最多 100000。
- arguments：传给 engines.myEngine().execArgv 的 JSON 对象。

```json
{"name":"run_script","arguments":{"file":"main.js","engine":"rhino","wait":true,"config":{"arguments":{"message":"hello"},"loopTimes":1}}}
```

任务结果包含 `executionId`、`engine`、`status`，以及引擎提供的结果或错误。完整保存 `executionId`。服务重启后，旧 ID 返回 `SERVICE_RESTARTED`。`wait` 超时返回 `timedOut:true`，任务仍可运行。用 `get_execution` 查看状态，或用 `stop_script` 停止指定任务。`stop_script` 返回 `stopRequested:true`，其中 `status:"STOPPING"` 只表示停止已受理，不代表已退出；再调用 `get_execution` 或 `wait_execution` 确认 `STOPPED` 终态（若停止前已自然结束，也可能是 `SUCCEEDED`/`FAILED`）。重复调用是安全的，返回 `alreadyStopping:true`。

同步等待共用两个独立槽位。槽位满时返回 HTTP 503 `wait_busy`，可按 `Retry-After` 短暂退避。`run_script {wait:true}` 收到该错误时本次任务未提交，改用 `wait:false` 提交后获取执行 ID。

轻量地址的 `list_executions` 默认返回最新 20 条任务摘要。可传 `offset` 和 `limit`，单页最多 50 条。用返回的 `nextCursor` 作为下次调用的 `cursor` 继续翻页。用 `get_execution(executionId)` 单独读取结果和错误详情。

任务日志只包含当前任务的控制台输出，最多保留最近 300 条，每条最多 16 KiB。轻量地址的 `get_execution`、`wait_execution` 和 `run_script`（`wait:true`）默认省略日志。需要日志时传 `includeLogs:true`，再用 `nextAfterLogId` 作为下次的 `afterLogId`。默认每页最多 30 条、总计 8,192 个 UTF-16 码元，可用 `logLimit` 和 `maxLogChars` 调整。有 `hasMoreLogs=true` 时还可续读当前保留的日志。

全局 `read_apk_logs` 用 `nextAfterId` 作为下一次的 `afterId`，可设 `limit` 和 `maxChars`。轻量地址默认最多 30 条、总计 8,192 个 UTF-16 码元。`get_mcp_log` 不指定任务时可能包含其他脚本输出，`channel=service` 读取 MCP 服务最近 30 条请求记录，`channel=all` 同时读取。

stopAllScripts 影响整个应用；只处理一个任务时使用 stop_script(executionId)。停止状态是 STOPPED，不属于脚本执行错误。注意 `stop_script` 首次返回的 `STOPPING` 只是受理态：继续用 `get_execution`/`wait_execution` 确认 `STOPPED` 终态，不要把 `STOPPING` 当作已退出。

### 后台任务结果保留（dev-1378）

`apk_job_*` 的结果不是长期存档：输出只保留 **6 小时**（`windowMillis=21600000`）或**最多 64 条已完成任务**（`maxRetainedFinished=64`）；单结果最大 24 MiB（`maxResultBytes=25165824`），墓碑最多 256 条。超出后**删除输出缓存**并留墓碑：`apk_job_list.evicted[]` 里 `code=JOB_EVICTED`、`reason=retentionLimit`/`retentionWindow`；不是 `SERVICE_RESTARTED`。

- **`.4` 实测真因**：升级后看不到结果，实际是 64 条 finished + 3 条活跃触发了 `retentionLimit`（`apk_job_list` 返回 32 条墓碑），与升级清空无关；升级清空只会出现 `SERVICE_RESTARTED`。先看 `retention` 和 `evicted[]`，不要臆断。
- **正确做法**：任务一到终态就立即 `apk_job_result` 把 `content` 取回，写入自己的项目目录（如 `<项目>/recovered/`），不要等几个小时或升级后再找；Playbook 的留档约定也点名这条。
- **原样留档用 `apk_job_export`**：`apk_job_export {jobId,outPath}` 把结果原样原子导出到工具操作目录（outPath 父目录会自动创建；省略 offset/maxChars 时导出全部，显式 maxChars ≤1 MiB；同名文件覆盖）。导出后内容归用户，但**不会延长任务缓存的 6 小时/64 条保留**，所以仍要尽早导出。
- `apk_job_result` 默认读取窗口 **1,048,576 字符**（dev-1378；旧版 16,384），大结果一次可拿回；响应里 `hasMore`/`nextOffset`/`totalChars`/`defaultMaxChars` 仍按分页语义。显式传 `maxChars` 时 schema 上限已是 **1 MiB**（dev-1380）；但 `apk_decompile_*` 是另一套：默认/上限 **200000**，仍会在 200000 截断（详见下方 B11），大结果用 `apk_job_export`/`offset` 续读。

轻量地址 `/mcp/core` 每页默认 8,192 个 UTF-16 码元。正文在 `structuredContent.data.content`，`hasMore=true` 时按 `nextOffset` 续读。显式 `maxChars` 可以加大窗口。上段默认值适用于 `/mcp`。

**怎么验证**：调 `apk_job_list {}`，检查 `retention` 是否包含 `windowMillis/maxRetainedFinished/maxTombstones/maxResultBytes`；若有 `evicted[]`，确认 `code=JOB_EVICTED` 且 `reason=retentionLimit|retentionWindow`。对墓碑 jobId 调 `apk_job_result` 应报 `JOB_EVICTED`；对 `SERVICE_RESTARTED` 的 job 才说明是进程重启丢失。用全量地址 /mcp 跑一个 >16K 的后台结果（如反编译类），不传 `maxChars` 调 `apk_job_result`，检查 `content` 长度 >16384、`defaultMaxChars=1048576`、必要时 `hasMore/nextOffset`。


## 三种引擎与 API 调用

- engine 支持 rhino、quickjs、nodejs；node / node24 是 Node 别名。首行 `// @engine quickjs`、`// @engine rhino`、`// @engine node24` 也可选择引擎；工具的 engine 参数优先于源码首行。字符串指令如 `"nodejs";` 应独占一行。
- 无引擎参数且源码无指令时，compat 版默认 Rhino。lite 版没有 Rhino 执行引擎，应显式选 QuickJS。
- Rhino 保留 E4X/XML 布局，并应用本项目模板字符串和对象简写预处理；QuickJS 使用本项目 XML 布局转换。
- checkSyntax 不调用业务 API，不请求脚本中的权限，也不执行无限循环；语法通过不表示所用 API、控件、文件或权限都存在。
- 返回 preprocessed=true 时错误位置来自转换后源码，尤其列号可能与原代码不同。
- Node 引擎使用真实 Node24 进程池，支持 Buffer、fs、child_process、process 及本项目内置 require 模块。Rhino/QuickJS 不自动拥有 Node 模块。
- list_engine_api(engine) 返回实际全局名称，Node 同时返回模块目录；增加 module 参数可枚举 require(module) 的导出。模块可枚举不代表其全部功能已验收或设备权限齐全。
- probe_engine_api(engine,name,module?,includeInherited?) 探测成员类型、原型成员及函数 arity，不执行 getter。arity 是 JS 函数长度，不代表完整 Java 重载或参数签名。动态 Java 包/代理成员不能只靠静态枚举，使用 run_script 调用真实反射 API。
- call_engine_api(engine,name,module?,args?) 调用全局或模块函数，保持函数接收者，支持 Promise；args 是 JSON 数组，返回 JSON 结果、returnType 或 error。BigInt 以十进制文本返回。需要函数回调、持久对象句柄、连续识别、UI 或多个 API 组合时使用 run_script，在同一个真实引擎任务内完成。
- engine_api_diff 对比三引擎的全局名称，保留此前 Rhino/QuickJS 字段并增加 Node 名称和三引擎交集；同名不代表语义完全一致。
- Node check_syntax 使用与运行时一致的真实 Node CLI --check，只编译 CommonJS 源码，不注入或执行任何脚本；不接受 Node E4X/XML 字面量（应使用 XML 字符串）。
- Node.js 脚本使用 `require('shell').exec('npm config get registry')` 查看本次 npm 命令的实际镜像。应用镜像在「设置 → Node.js → npm 镜像」，支持官方源、npmmirror 和自定义地址。命令显式指定的 `--registry` 或环境变量优先，项目锁文件的下载地址按 npm 规则处理。重复安装可用 `--prefer-offline` 优先使用已有缓存。
- ui.performClick(view) 用于脚本自身 UI/悬浮窗控件；目标应用自动化点击使用选择器节点 click() 或坐标 click()/press()。

```json
{"name":"call_engine_api","arguments":{"engine":"nodejs","module":"path","name":"join","args":["/sdcard","脚本","main.node.js"]}}
```

```json
{"name":"probe_engine_api","arguments":{"engine":"nodejs","module":"ui","name":"Activity.prototype","includeInherited":true}}
```

## 文件、示例与修改

- list_scripts/read_script/search_scripts/continue_result：检索操作目录。
- list_samples/read_sample：获取实际内置示例。
- workspace_open/read/write/delete/diff/request_apply：建立私有副本、修改、查看并应用；应用会校验外部修改、备份并支持手机历史回退。
- workspace_mkdir/cancel/cleanup：目录创建、请求取消和副本清理。
- list_executions/get_execution/wait_execution/stop_script：管理本 MCP 服务启动的任务。

不要把工作区写入当作已修改真实文件；必须完成 workspace_request_apply，并检查返回结果。

## 文件与 APK 工具（toolkit，全部本地实现，不依赖 MT）

这组工具由 AI.js Pro 自己实现，运行在独立的 `:tools` 进程（与主进程、脚本进程隔离），通过私有 ContentProvider + 文件 IPC 通信，不会因为解析大 APK 拖垮脚本引擎。`toolkit_status` 返回工具数、分组和真实限制；参数以 `tools/list` 的 inputSchema 为准。路径和 ZIP 条目都按不可信输入校验，拒绝 `..`、绝对越界、URI、反斜线和符号链接逃逸。

参数与预算以当前设备的 `tools/list`、`toolkit_status` 和工具返回为准。

### 文件工具

`file_get_access_policy/list/stat/read_text/read_bytes/search_text` 只读；`file_edit_text`、`file_write_bytes`、`file_patch_bytes`、`file_append_*`、`file_truncate_bytes`、`file_replace_text` 等修改接口按 schema 要求 `targetVersion`/`expectedHex` 或原字节校验，路径始终限制在操作目录。文本处理上限 10MiB，二进制写入上限更小；搜索使用 Java 正则并受节点/时间预算，结果可能标 `truncated`。

### 推荐流程：快照 → 编辑会话 → 读取/修改 → 检查 → 构建

1. `toolkit_status` 确认工具可用性与限制；`apk_list_available_apks` 找包。
2. `apk_workspace_open` 建不可变快照：`temporary=true` 为一次性工作区；已保存工作区用 `temporary=false` 打开。已有 APK 上下文可用 `path="aijs://current-apk"` 取回（没有上下文时先按实际路径打开）；保存后的工作区路径是 `aijs://workspace/<workspaceId>`。公开写法只使用 `aijs://`；旧 URI 输入和旧 `mt_*` 工具名仅作兼容，不应写进新配置。
3. `apk_session_create` 建写时复制编辑会话；之后的浏览、读取和修改都在会话视图上完成，不会改源 APK。
4. 先读取再修改：`apk_read_text`/`apk_read_bytes`/`apk_resource_read` 返回 `targetVersion`；编辑时原样传回。`apk_read_text` 的 `offset`/`nextOffset` 是 **Unicode 码点**，普通 `zip_entry:` 文本也会真正按 offset 切；续读优先用 `nextOffset`，`offset` 与 `startLine/startColumn` 二选一（同时传 offset 优先）。DEX 类/方法先用 `apk_read_text` 的 `dex_class:`/`dex_method:` 定位符读取文本，再编辑。`apk_edit_text` 新建目标用 `targetVersion="missing"` 加唯一 `write_target`（可新建 DEX 类或普通文本条目）；`write_target` 的 `matchText` 必须为空串（可省略，默认空串），其它模式必须唯一匹配。
5. 修改后调用 `apk_session_check(runBuildChecks=true)`；`apk_build` 会再检查一次，失败不导出。构建默认不签名；`sign=true` 使用本机 AI.js Pro 身份重签并移除原签名，不能沿原作者签名。
6. 保留条目保护：普通 `zip_entry:` 的 `apk_patch_bytes` 不能处理 `classes*.dex`、`resources.arsc`、二进制 AXML/Manifest；`apk_delete_target` 不能删除 `classes*.dex`/`resources.arsc`，源码包中这些保留条目被移除时 `apk_session_check` 也会失败。DEX 用 `dex_class:`/`dex_method:`，资源用 `apk_resource_*`，**AXML/Manifest 用 `apk_read_text(locator="axml:...")` + `apk_edit_text(locator="axml:...", ...)`**（不要拿 `apk_resource_*` 改 AXML）。
### 改打包版应用资源（.4 实战反馈：解包→改资源→回编→重签→安装）

> 来源：`.4` 的 MCP反馈-云镜逆向会话要求把「改打包版应用资源」写成可执行一节；如果以后有「装探针包」类工具，应把 clear + 授权 + 启动串成一步（当前没有该工具，下面是手动步骤）。

**适用**：改已打包 APK 里的字符串/布局/资源表，再覆盖安装做验证；不是改源码工程。先 `apk_component_status` 看 `apktool`/`apk-resources`，缺组件就用 `apk_component_install` 装。

**路线 A：Apktool 工程（完整解包 → 改 → 回编）**
1. 解包：
```json
{"name":"apk_decode_project","arguments":{"path":"<源 APK>","outDir":"<新工程目录>","decodeResources":true,"background":true,"timeoutSeconds":300}}
```
2. 在返回的 `PROJECT_DIR` 改 `res/values/strings.xml`、`res/layout/*.xml` 等；用 `terminal_exec` 的 `sed`/`perl`/`cp` 或 `file_*` 工具写回。不要手改 `apktool.yml`、签名文件或二进制 `resources.arsc`。
3. 回编 + 重签：
```json
{"name":"apk_build_project","arguments":{"projectDir":"<PROJECT_DIR>","outPath":"<新 APK>","sign":true,"background":true,"timeoutSeconds":300}}
```
4. 用 `apk_verify` 检查输出并记录 SHA-256；日志与组件版本一起留档。
5. 安装：**不要直接 `pm install /storage/...`**，先按下一节「安装测试包」`cp` 到 `/data/local/tmp` 再安装。
6. 启动前按需 `pm clear`（仅测试包，会清数据/运行时权限）→ `pm grant` 需要的运行时权限 → `am start -W -n <pkg>/.<Activity>`；以 `pm path`/`dumpsys package`/logcat 确认。

**路线 B：MCP 编辑会话（无 Apktool 工程，直接重打包）**
```text
apk_workspace_open → apk_session_create → apk_resource_read（拿 targetVersion）
  → apk_resource_edit（edits[] 带 locator/variant/targetVersion/valueXml）
  → apk_session_check(runBuildChecks=true) → apk_build(overwrite=true, sign=true, outputName="...")
```
- 只改 `resources.arsc` 资源值时用这条；`apk_resource_edit` 的 `edits[]` 必须带 `locator`/`variant`/`targetVersion`/`valueXml`，不要用普通 `zip_entry:` 改 `resources.arsc`。**AXML/Manifest 不走 `apk_resource_*`：先 `apk_read_text(locator="axml:...")` 拿 targetVersion，再 `apk_edit_text(locator="axml:...", ...)`；或 `apk_decode_project` → `file_edit_text` → `apk_build_project`。**
- `apk_build` 默认不签名；`sign=true` 用本机 AI.js Pro 身份并移除原签名，**不能沿用原作者签名**。覆盖安装要求同证书，否则报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`；测试包可先卸载（会丢数据）。
- 回编/构建失败时保留 stderr、组件版本和实际输出路径；不要把 `apk_build_project` 的结构检查通过当成业务可启动。


**怎么验证**：
- 构建：`apk_verify` 检查输出并记录 SHA-256；`apk_build_project`/`apk_build` 的 `signed`/`signer`/`schemes` 与日志一起留档。
- 安装：`pm path <pkg>` + `dumpsys package <pkg> | grep versionName` 与本次构建版本一致；启动用 `am start -W -n ...` 看 `Status`/`LaunchState`，`logcat` 无新 FATAL。
- 资源：安装后重新 `apk_workspace_open` 快照，或直接看 UI/截图确认改后的字符串/布局出现；同时用 `apk_resource_read` 读回对应 `variant`/值，确认不是只改了本地工程目录。
- 覆盖安装失败（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`）先核对签名是否同证书；不同证书只能卸载旧包（会丢数据）或重新用同证书签名，不要把未安装成功写成通过。


### 搜索与定位

`apk_search` 的 `target` 覆盖：`overview`（ZIP 路径、解码后的 AXML 文本、资源名/值、DEX 类/字段/方法/字符串）、`files`（ZIP 路径及 AXML 文本）、`resource_table_names/values/file_paths`（`file_paths` 单独使用）、`dex_names`（类名、字段/方法；`prefix` 可用 Java 包名前缀）、`dex_strings`（字段常量、注解和指令字符串）、`dex_string_members`、`smali`（完整 Smali 类）、`native_symbols/native_strings`（仅 native 目标扫描 .so）。

- `queryType=literal|regex`；正则使用 Java `java.util.regex`，支持环视/反向引用。`prefix` 按目标类型过滤（DEX 可用 Java 包名，资源可用名称或 0x ID，ZIP/native 用路径；`overview` 时必须为空）；`matchMode=literal|literalWord|regex|contains|exact`（`literal`=子串，默认；`literalWord`=按词/标识符边界，搜 `frida` 不会命中 `FRIDAY/friday/blackfriday`；`regex`=Java 正则；`contains/exact` 为兼容旧值），`smali` 只支持 contains。`caseSensitive=false` 时是**子串**匹配，要按标识符匹配请显式用 `literalWord`；返回 `matchModeUsed/caseSensitiveUsed/matchModeHint` 自证匹配方式。`overview` 现在**真执行**：对每个 target 跑小预算并聚合，返回 `searchedTargets/skippedTargets/partialTargets/targetHitCounts/overviewLimits`，不要因为 `total=0` 就当成没搜。
- `snippetMaxChars` 默认 240，设 0 不返回 snippet；`includeMatchOffsets=true` 返回 Java UTF-16 `start/end` 偏移和 `matchOffset`，不是 Unicode 码点偏移。结果同时放在 `items` 和 `hits`，并带 `nextCursor`/`hasMore`。
- 扫描是预算内的部分搜索：`truncated=true` 或出现 `notSearchedTargets`/`skippedScopes` 时不能当作“没有匹配”或全量结果；缩小 `prefix` 或目标后重试。
- DEX 按需逐个读取；字符串搜索先按 `prefix` 过滤所属类，再遍历其成员，达到结果/时间预算即停止。解压、第三方 DEX 解析前后均检查预算，但单次解析不是硬实时可中断操作。

`apk_dex_list_classes` / `apk_dex_list_methods` 指定 `dexEntry` 可跳过无关 DEX 的解压和解析。分页只生成当前页的 JSON，返回的 `total` 仍是全部候选中的精确匹配数；因此 `limit=1` 不代表只扫描一个类。大 APK 优先指定 DEX，再使用 `prefix` 或 `owner` 缩小候选；游标仍回传原列表工具。

### 正则预算（Java）

`apk_search`、`file_search_text`、`file_replace_text` 使用 Java 正则语义（lookahead/lookbehind、反向引用、内联 flags 等可用）。每个 matcher 默认 750ms（实现上限 5000ms），并限制 8,000,000 次字符访问；同时检查线程中断和栈溢出。文件搜索另有 3 秒总预算，APK 搜索另有 8 秒总预算。超预算时，搜索返回部分结果并标 `truncated`、`stopReason` 或跳过范围；不能返回部分结果的操作报 `REGEX_BUDGET_EXCEEDED`。先加 `prefix` 缩小候选。

### ZIP：AES/ZipCrypto 与预算

`zip_list/read_text/read_bytes/test/extract/create/update` 都支持未加密条目；读取支持 **ZipCrypto 和 AES**（AES 条目必须有合法 0x9901 extra，压缩方式只能是 Stored/Deflate），**加密条目**才必须传非空 `password`；`password` 是可选项，未加密条目省略或传空字符串皆可（dev-1368 起不再强制）。写入只生成 **AES-256** 或明文：`zip_create`/`zip_update` 的非空 `password` 使新增/替换文件条目用 AES-256，目录条目不加密；不新写 ZipCrypto。`zip_update` 对未改/重命名条目保留原始压缩/加密字节与密码，失败保留原档，且不做 APK 签名。

- `zip_read_text`：每页 1..2000 行、2..131072 码点；`startLine/startColumn` 从 0 开始，续页沿用返回的 `encoding`。预览不校验整个条目，完整性用 `zip_test`。
- `zip_read_bytes`：每页 1..65536 字节，`byteOffset` 是未压缩偏移；同样只是预览。
- `zip_test`：完整读取每个文件条目并核对长度/CRC；AES 额外校验 HMAC，ZipCrypto 校验密码与 CRC。预算为 50,000 条目/512MiB；预算不足或中断时报告未完成，绝不当作通过。
- `zip_extract`：显式 `entryPath→destinationPath` 映射；拒绝绝对路径、`..`、反斜线、重复/冲突目标、符号链接和不安全覆盖，`overwrite=true` 才能替换普通文件。解压前检查 50,000 条目、512MiB 声明总量和 250:1 压缩比（小文件按 256KiB 阈值判断）。
- `zip_create`：Stored/Deflate，level 0..9；输出不能位于源目录内或同时作为输入；最多 50,000 条目，写入/源数据预算 2GiB。
- `zip_update`：操作无序且不能形成链、交换或竞争目标；`targetVersion` 可选，传入时先校验，省略时也在写入期间检查源未变化。
- `zip_list`：每页 1..1000；`listing` 保留旧字符串行（“压缩后 原始 加密 路径”），新增同页同序的 `items[]`（name/path/relativePath/fullPath/isDirectory/size/compressedSize/encrypted/method/crc32 等），推荐按 `items` 解析；分页游标 30 分钟过期且绑定 ZIP 版本，源变化后必须从空 cursor 重新列出。

### 签名：只读元数据，不是验签

`apk_read_signature` 读取 V1/V2/V3/V3.1 方案和证书元数据：方案、证书 SHA-256/MD5/SHA-1、算法 OID/名称、subject/issuer、序列号和有效期、`hasDifferentCertificates` 等，`verified` 始终为 false。工作区打开摘要只给 `available/signaturePresent/schemes/certificateCount`；构建结果中的 `signatureSummary` 同样是只读元数据。只读取签名块/证书，不做密码学验签、证书链信任、内容摘要核对，也不保证 APK 可安装、可升级或未被篡改。解析失败时 `available=false`，并可能在 `warnings` 中给出原因。

### 资源读取：逐项预算、默认配置与 XML

`apk_resource_read` 一次 1..200 项，`variant` 省略或传 `default` 表示默认配置；精确配置名不存在返回 `RESOURCE_VARIANT_NOT_FOUND`。默认 `maxValueChars=4096`（1..32768）、`maxValueXmlChars=32768`（1..1048576）、`maxItemsPerValue=50`（0..2000）、`resolveDepth=0`（0..1）。

- 每项独立返回；一个 locator 失败只写该项的 `index/locator/variant/errorCode/message`，不丢弃同批其他结果；整批输出上限 8MiB。
- `value` 按码点截断；`valueXml` 超预算时返回 `null`，并给 `valueXmlTruncated/valueXmlComplete/valueXmlCharCount`，`editableReason` 会标 `VALUE_XML_TRUNCATED`；不要拿半截 XML 写回。复杂资源另给 `itemCount/itemsTruncated/items`。
- `resolveDepth=1` 仅解析当前项直接引用的第一级目标（优先同配置，其次默认配置），不递归展开；引用目标也受同一预算限制。
- 写入/编辑 AXML/资源 XML 时会拒绝 DOCTYPE/ENTITY；XML 文本上限 10MiB；解码结果把数字字符引用还原为字符，命名实体保持原样。

### ELF 指令分析与补丁

`apk_native_inspect/list_items/map_address/xref/disassemble/analyze_control_flow` 支持 32/64 位 ELF。原生库可用时用本机 Capstone 5.0.6 解码 **AArch64、ARM/Thumb、x86、x86-64**；原生库不可用时只回退有界 AArch64 小端常见指令子集。未知字节明确标 `decoded=false`；xref 只覆盖直接静态引用和可静态解析的 REL/RELA 槽，CFG 只覆盖有界直接控制流，不保证完整调用图、数据流或语义等价。

- `apk_native_patch_instructions` 支持 **AArch64、ARM/Thumb、x86、x86-64** 的小端等长补丁。内置汇编器只覆盖 AArch64 常见指令；其他架构或内置不覆盖的形式需要可选外部 clang（应用终端运行 `aijs-toolchain install cpp`，不是电脑端工具）。缺后端会明确报错，不会静默改成其他架构。
- 指令补丁先用 `expectedHex` 校验原字节，汇编结果不得超过原窗口；`paddingMode=none|nop`，最多 256 字节窗口，Thumb/x86 边界校验依赖 Capstone。只保证局部等长替换，不保证栈平衡、寄存器约定、重定位或函数语义。
- `apk_native_patch_string` 只处理严格 UTF-8 字符串：默认等长；`null_pad`/`space_pad` 只能利用目标位置已有的 NUL/空格 padding 增长，窗口最大 4096 字节；不调整条目大小、长度字段、指针或重定位。

### 分页与陈旧保护

- 分页上限按类型区分：APK列表/DEX大纲1000项、native列表500项，其余列表200项。以 `pagination.limitMax` 为准；有更多时返回 `nextCursor` 和 `nextActions`，用 `apk_continue` 续页。**例外**：`apk_dex_list_classes`/`apk_dex_list_methods` 的 `nextCursor` 属于原工具，回传原工具的 `cursor`（同过滤条件、同 workspace/session/revision），不能传给 `apk_continue`。
- 分页游标绑定 `workspaceId`、`editSessionId` 和会话 revision，5 分钟过期；编辑、删除、重建会话或超时后必须重新查询，不能把两页拼成一份视图。
- `apk_edit_text`/`apk_resource_edit` 使用 `targetVersion` 防止旧读覆盖；`apk_patch_bytes` 用逐段 `expectedHex`；`apk_native_patch_*` 用 `expectedHex`/`expectedText`。看到“内容已改变”时重新读取，不要重试旧参数。
- `apk_read_text` 的普通文本源超过 10MiB 时只返回前缀并标 `editable=false`/`sourceTruncated=true`；此时不要写回，改用分页或字节接口。
- 构建时保留每个条目的 Stored/Deflate 方式，移除 `META-INF` 旧签名文件；Stored 的 `.so` 按 16KiB 对齐、Stored 的 `resources.arsc` 按 4 字节对齐。`apk_session_check` 会检查 Manifest、不能删除的 `classes*.dex`/`resources.arsc` 以及变更的 DEX/ARSC/ELF/AXML/Manifest 结构，但不保证业务行为、安装性或原签名兼容。

### 容量上限

APK 快照单包 512MiB、工作区总量 1GiB、最多 16 个工作区；每个工作区最多 8 个编辑会话，单会话最多 2000 个变更条目/512MiB；单条目分析上限 64MiB，普通文本 10MiB，大条目用 `apk_read_bytes` 分页；分页结果最多 80,000 项、16 个游标；工具响应上限 24MiB。旧 `mt_*` 名称只是 dispatch 兼容别名，不额外注册为规范工具。

## 审阅暂存、局部编辑和整批回退

在手机 MCP 页面打开「代码改动」和「应用历史」。先用 get_status 记下完整 deviceId，后续请求可带 expectedDeviceId，校验失败会在执行前返回 DEVICE_MISMATCH。状态页短码便于辨认，调用时使用完整 ID。它和每次服务启动变化的 executionServiceInstance 分开。

1. workspace_open 打开相对操作目录的项目。记录 workspaceId 和 stagedRevision。用 workspace_read 分页读文件，保留 fileRevision（当前暂存字节的 SHA-256）。
2. workspace_edit_file 传 workspaceId、expectedStagedRevision、path、expectedFileRevision、mode、writeText。唯一原文匹配用 replace_match，前后插入用 insert_before_match 或 insert_after_match，正则用 replace_regex，三者均传 matchText。正则遵守 RE2，替换文本按字面处理。replace_lines 传从 1 开始的 startLine 和 endLine，保留末行原有换行。
3. 跨文件用 workspace_write_files，每批最多 32 项。示例 `{"workspaceId":"ws-…","expectedStagedRevision":"…","files":[{"path":"main.js","op":"edit","expectedFileRevision":"…","matchText":"old","writeText":"new"},{"path":"lib/help.js","op":"write","expectedFileRevision":"<missing>","content":"// new"}]}`。删除用 op=delete。任意一项冲突即保留整批原状，见 details.errors。HTTP 请求总计 256 KiB，项目最多 500 个文本文件、4 MiB。大文件建议传局部修改。
4. workspace_diff 传 details=true 获取真实行号、上下文和统计。precise=false 表示超出精确计算预算。truncated=true 时把 nextCursor 作为 cursor 续读。continued=true 表示长行还有后续。只使用看完的 stagedRevision 作为 workspace_request_apply 的 expectedStagedRevision。旧调用可以不传版本，此时 reviewRevisionChecked=false。
5. 默认写入已授权的真实文件，reviewOnPhone=true 则先进入 PENDING_APPROVAL。手机确认请求会换发版本，撤销申请后保留暂存。STAGED_REVISION_CONFLICT 需重读差异，SOURCE_CHANGED 需核对磁盘文件。手机回退会验证应用后未另存。RECOVERY_REQUIRED 请保留备份并核对 recoveryFailed 中的路径。

## 项目技能书和运行证据

- learn_aijspro_skill 可传 section、offset、maxChars。以 structuredContent.data.text 拼接，按 nextOffset 续读，回传 expectedSha256。目录、章节和全文仍可读取。
- skills_list 的 projectPath 相对操作目录。同名先选项目，再选个人、内置。项目文件使用 skills/名称/SKILL.md，或在 docs/*.md 的 --- 头部标明 name 和 skill: true。可附 description、version、engines。仅把文档作为参考。个人收藏由手机用户保存，远程接口只读。
- skill_read 传 name 和 source（project、personal、builtin）。续读回传 offset、expectedSha256，项目来源还要原 projectPath 和 expectedProjectId。变化时重新列目录。
- execution_archive 传 executionId 保存状态和日志，可另传操作根内一个 path 导入 JSON、文本、PNG 或 JPEG。运行失败也能归档。检查 skipped，单文件 4 MiB，每次运行 16 MiB，总计 64 MiB，保留期跟随 MCP 历史。execution_artifacts 按 executionId 列出归档。execution_artifact_read 另传 artifactId、offset、maxBytes，按原字节 nextOffset 续读，逐页解码 base64 后校验 sha256。

## APK 安装跟踪和自有版本比较

apk_install 传 path 后记录 installationId。apk_install_status 等待系统确认，只有 installed 且 installationConfirmed 为真才算当前安装已确认。unverified 请核对系统信息。apk_install_cancel 取消可撤销请求，apk_install_list 查状态，apk_install_clear 只清结束记录。系统安装权限和最终确认由用户操作。

两个自有测试包各用 apk_workspace_open 创建快照。apk_compare_versions 传 beforeWorkspaceId 和 afterWorkspaceId，area 可选 all、permissions、signature、entries、resources、methods。按 sections 中各自 nextOffset 指定单项续读，limit 1–40。未完成的扫描不能证明某项已删除。

## 手机终端与编译

MCP 和应用内终端复用同一底层，默认使用手机应用 UID，无需占用三引擎运行槽。

> B13：执行前先用 `shell_capabilities` 按所选 `backend` 自检；`terminal_exec` 是管道终端（`pty=false`），不提供全屏编辑器、交互 PTY 或完整作业控制。grep/cat/归档/python 的实际能力按当前后端探测，不把历史缺口当成所有设备的固定结论。`workingDirectory` 须在 MCP 操作目录内，命令只能访问所选身份实际有权限的文件。

### Android 客体

`android_vm` 默认使用 `backend: "internal"`（Android 13 ARM64，按需下载运行组件与系统镜像）。`backend: "vmos"` 操作手机上已连接的 VMOS+ 实例。先对选定后端调用 `capabilities` 读取支持的动作与参数，再用 `status` 核对实例。除 `capabilities/status/screenshot` 外均需 MCP 执行权限。

#### 轻量 Android

1. `runtimeAvailable=true` 表示控制接口可用。`runtimeIncluded=false` 表示运行库按需下载。若 `runtimeInstalled=false`，在停机时调用 `{"backend":"internal","action":"install_runtime"}`。该操作仅从已配置的局域网更新源下载固定 ZIP，校验后加载，无需另装 APK。禁止传 URL 或本地路径。`state=IMPORTING` 表示任务进行中，等待 `status.runtimeInstalled=true`，不要把提交请求当成安装完成。组件缺失时已有实例与镜像仍保留，可切换实例。`runtimeAvailable=false` 时请核对 Android 10 或以上的 64 位 ARM 系统。客体共享宿主内核及权限，只使用可信镜像与应用。旧独立版数据保留原处，不自动迁移。
2. `imageInstalled=false` 时调用 `download_rom`，或在手机导入对应的 `.vrom` 系统镜像。与运行组件分步下载。`archiveKind` 为 `runtime` 或 `rom`，进度见 `archiveNote/archiveDone/archiveTotal`。待 `runtimeInstalled=true`、`imageInstalled=true` 且已选中实例再启动。若失败，读取 `lastError`。
3. 停机后可用 `create` 加 `name` 新建独立数据实例，`select` 加 `instanceId` 切换实例，`rename` 还需提供 `name`。标识取自 `status.instances[].id`。删除仅在手机界面操作。
4. `start` 默认 720×1280、4096 MiB。可传 `graphics` 为 `auto`、`software` 或 `gfxstream`，默认自动探测。实际模式看 `status.guestGraphics`，如回退查看 `gpu.fallbackReason`。网络或共享存储未探测时，`networkReady` 和 `storageReady` 可能缺失，不应当作已就绪。可传当前 `instanceId` 核对目标，`resolution: "phone"` 读取启动时手机主屏的实际像素。`virtualCpus` 已移除。`screenAvailable` 表示有帧可读，`bootCompleted` 表示系统已完成启动。配合 `screenshot` 验证实际桌面，启动异常用 `diagnose` 查只读日志末尾，`truncated=true` 表示仅返回最后 4096 个字符。
5. `pause/resume` 必须传当前 `instanceId`，暂停只保留当前进程内存。`stop` 请求关机，继续核对 `status.state`。切换、暂停、继续或重启后，重新读取 `instanceId/sessionId`。

```json
{"backend":"internal","action":"start","resolution":"phone","memoryMiB":4096}
```

#### 轻量客体安装和互传

先确认 `status.state=RUNNING`、`bootCompleted=true`。以下操作都须携带同一次状态中的 `instanceId` 与 `sessionId`，切换或重启后重新读取。文件通过只读文件描述符传输，无需 ADB。单文件最大 512 MiB。

- `install_apk` 的 `path` 指向 MCP 操作目录内的单个可信 APK。核对 `installed=true` 和 `packageName`，`launchVerified=false` 表示尚未验证启动。安装可能更新客体内的同名应用。
- `files` 仅列出 `/sdcard/Download/AIjsPro` 下的普通文件，不传 `directory`。用 `offset/limit` 分页，默认 32 项，每页最多 200 项。返回 `entries`、`total`、`nextOffset`。
- `push` 从操作目录内的 `path` 传入，可用 `name` 指定客体文件名。用 `pull` 将指定 `name` 保存至操作目录内未占用的 `path`。两个方向均不覆盖同名文件。`name` 只允许单个可见文件名，最多 180 个 UTF-8 字节。

```json
{"backend":"internal","action":"files","instanceId":"从状态读取","sessionId":"从状态读取","offset":0,"limit":32}
```

#### 画面与输入

两个后端都支持 `screenshot/tap/swipe/key/float`。坐标为客体截图左上角起算的非负整数像素。`tap` 传 `x/y`，`swipe` 再传 `endX/endY`。按键 `key` 支持 `home/back/power/volume_up/volume_down/enter`。`float` 传布尔 `show`，首次显示需手机已授予悬浮窗权限。`tapped:true` 或 `sent:true` 仅表示输入已发出，操作后重新截图确认效果。

轻量运行时的截图在 `structuredContent` 返回 `instanceId/sessionId`。在后续输入、截图、开关小窗或启停会话（`pause/resume/stop`）时带回这两个值，防止把旧画面的操作发送到新会话。示例中的标识和坐标应替换为本次截图中的值。

```json
{"backend":"internal","action":"swipe","instanceId":"i12345678","sessionId":"从截图回读","x":360,"y":900,"endX":360,"endY":260}
```

#### VMOS+

在 VMOS+ 启动 Android 15 客体并开启该实例的 ADB，进入「工具链 → VMOS+」填写本机端口，在客体内手动确认调试授权。用 `backend: "vmos"` 访问已连接的实例，`diagnose` 检测客体调试状态和权限。连接、断开和实例启停在手机端完成。

仅 `vmos` 支持 `shell`（传 `command`）和 `cast_settings/display_settings`。此后端的 `install_apk`（传 MCP 操作目录内的 `path`）和 `files/push/pull` 通过已连接的 ADB 执行。文件操作的 `directory` 相对客体 Download 目录，`pull` 的目标文件必须不存在。客体未连接时调用失败，命令不会转到宿主执行。

### 终端后端：app / shizuku / adb

| backend | 执行身份与前置条件 | 路由规则 |
|---|---|---|
| `app`（默认） | 普通应用 UID；适合应用私有目录及已安装的编译组件 | 普通命令保持应用身份。`autoRoute` 默认关闭；显式开启时只允许既有只读白名单切换，并返回真实执行后端 |
| `shizuku` | **固定外部** Shizuku/Sui；外部服务须已运行并由用户授权。真实 UID 以诊断为准 | 不跟随三引擎默认 provider；连接或授权失败不会改走内置 ADB 或 app。显式 `autoRoute` 的命令分类预路由见下文 |
| `adb` | **内置 ADB 组件**已安装，用户完成本机无线调试配对并显式激活；服务真实 UID 必须为 **2000** | 应用自用的 shell 服务，无需 Root、不依赖外部 Shizuku 应用；未激活或失联明确失败，不会改走外部服务或 app |

内置服务以 shell UID 2000 执行命令，仅接受本应用 UID 的调用；它不会把应用自身 UID 改成 2000，也不提供 Root 权限。外部 Shizuku/Sui 仍可独立选择使用。应用内终端同样提供这三项后端选择和各自的真实连接状态。

任务返回的 `backend` / `requestedBackend` 是请求值；`executionBackend` 是启动器确认的实际后端，未取得进程句柄时为 null，`backendVerified` 为 false。取得句柄后以 `executionBackend` / `effectiveBackend` 判断执行路由，不根据命令自行输出的文字猜身份；远程服务已接收但命令执行失败时，仍会保留该服务的真实后端。`autoRoute=true` 可把只读编译器探测从 shell 后端改走 app；它不会把显式 `adb` 系统命令改成外部 `shizuku`，也不会自动激活内置服务。

### 内置 ADB 组件：privilege_control 操作流程（无 Root）

按 `state → install → 本机 UI 手动配对 → activate → terminal_exec backend=adb` 使用。首次无线配对要求 Android 11+；配对码只由用户在手机本机界面输入，MCP **没有 `pair` 动作，也不接收 `code` 参数**。AI 不代填或自动点击系统授权弹窗，不把配对码写入工具参数、脚本或日志。

1. 调 `privilege_control {action:"state"}` 查看 `wirelessSupported`、`componentInstalled`、`paired`、`available`、`backendUid` 和错误信息。dev1629 起，`deviceIp/localAddresses` 表示当前本机地址，`pairPort/connectPort` 分别表示已确认本机的唯一配对/连接端口；零表示尚未发现或存在多个候选，不能沿用为有效端口。`host/port` 是历史成功连接配置，`pairingAssistant.executionHost` 是通知助手使用的本机回环地址，均不冒充本轮发现结果。手动 `activate` 仍使用经本机地址校验的 `host`。
2. 缺组件时调 `action:"install"`，随后查询 `state`，等 `componentInstalled:true`；开始下载不表示安装完成。
3. dev1628 起，请用户在「组件 → 内置 ADB → 配对与启动」点击“通知栏配对并启动”，手动打开系统「无线调试 → 使用配对码配对设备」。保持该窗口可见，在通知栏回复六位配对码；没有自动发现配对端口时，按通知提示输入“配对端口 六位配对码”。配对完成后，助手在发现本机连接端口时启动执行服务。通知被关闭时先由用户打开通知设置；也可使用分屏，选择“分屏手动配对”同时显示系统窗口和 App 输入框。全屏切回 App 会使系统配对窗口失去可见状态，不应指导用户这样输入。MCP 可调 `discover` 查本机端口，但不接收或代填配对码。
4. 需要自动获取地址时调用 `action:"discover"`，再有界轮询 `state.discovery` 与 `services`（每项 `kind:"pair"/"connect"`、`host`、`port`）。这是异步发现，刚提交时列表可能为空。打开系统配对码窗口后才可能发现配对端口；发现错误或多个候选时应展示原因，不扫描全网端口。用户完成配对后，MCP 可用 `action:"activate"`、本机**数字 IP 地址** `host` 和当前 `connectPort` 或系统无线调试主页的**连接端口** `port` 启动服务。连接端口不是配对码页面的配对端口；端口变化后须重新发现。只接受本机接口 IP 或 `127.0.0.1` / `::1`，拒绝域名、通配地址和其他设备地址。
5. `activate` 是后台操作；入队返回 `acceptedOperationId`，继续查询 `state`，核对同一 `operationId`、`operationOutcome:"succeeded"`、`busy:false`、`available:true` 且 `backendUid:2000`。`paired:true` 只表示保存过配对身份，不保证当前连接已建立；另一个操作完成也不能当作本次成功。失败读取 `operationError` / `lastError`，不要改用另一个身份重试同一写操作。`pairingAssistant` 只返回通知助手的开关、阶段、结果和本机连接端口，不含输入内容；助手活动也不等于执行服务可用。
6. 启动成功后显式使用 `terminal_exec backend:"adb"`，再通过原有 `terminal_read/write/stop/list` 管理任务；与 app、shizuku 共用同一个 MCP 任务表。

```json
{"name":"privilege_control","arguments":{"action":"state"}}
{"name":"privilege_control","arguments":{"action":"install"}}
{"name":"privilege_control","arguments":{"action":"discover"}}
```

用户在手机完成手动配对后再执行以下步骤。`37123` 只是示例，必须替换为系统无线调试主页当前的连接端口：

```json
{"name":"privilege_control","arguments":{"action":"activate","host":"127.0.0.1","port":37123}}
{"name":"privilege_control","arguments":{"action":"state"}}
{"name":"terminal_exec","arguments":{"command":"id","backend":"adb","timeoutSeconds":30}}
{"name":"terminal_read","arguments":{"jobId":"terminal-返回的ID","offset":0,"waitMillis":1000}}
```

`activate` 会选择内置 provider。`privilege_control` 的 `action:"select"` 接受 `provider:"internal-adb"` 或 `provider:"shizuku"`，只切换三引擎公共 `shizuku` API 和 `rish` / `i` 的默认 provider，不会替你启动服务或申请授权；MCP 显式 `backend:"shizuku"` 继续固定使用外部服务。选择外部 provider 会停止内置服务。`action:"stop"` 停止整个内置服务及其命令，保留内置选择状态；再次调用前须重新激活，或显式选择外部 provider。普通 `terminal_stop(jobId)` 只停止指定任务，不停止整个服务。

**虚拟屏尚未迁移到内置 ADB。** `vd_control` / `vdstart` / `pip` 的虚拟屏执行入口仍需**外部 Shizuku** 运行并由用户授权；`privilege_control.available:true` 和 `backend:"adb"` 不能代替这项前置条件。

### 终端任务与输出

1. `get_build_tools` 检测 PATH 中 clang/clang++、javac/java、Gradle、aapt2、zipalign、apksigner 等；`found=true` 仅表示定位到命令，`verified=false` 表示尚未试编译。`optionalComponents` 另返回可选 C/C++ 组件的状态与安装命令；此查询不会下载或执行编译器。

   引擎能力、工具 API 和终端 CLI 是三件事：`list_engines` 中 Node 可用只表示内嵌 Node 运行时可运行脚本，不代表 `terminal_exec` 的 PATH 中存在 `node`；同理，D8/Smali API 可用不代表已经安装 `java/javac` 命令。先检查 `get_build_tools` 的对应命令，再决定是否安装工具链；不要把内嵌运行时目录直接加入 PATH。
2. `terminal_exec(command, workingDirectory?, env?, timeoutSeconds?, backend?, autoRoute?)` 异步创建任务，立即返回 jobId；backend 接受 app（默认）/ shizuku（固定外部）/ adb（内置）。env 是字符串对象，不能伪造内部后端变量或替换 RISH_APPLICATION_ID。最多 3 个并发、保留最近 16 条；超时默认 300 秒，范围 1..3600。
3. `terminal_read(jobId, offset?, maxChars?, waitMillis?)` 按 `nextOffset` 继续读合并后的 stdout/stderr。偏移以 UTF-16 码元计，首次从 0 开始。maxChars 在轻量地址默认 8,192，在完整地址默认 16,384，最大 65,536。waitMillis 为 0 到 10,000，仅控制等待输出。每个任务保留最近 256 Ki 个码元，`truncated=true` 表示有旧输出被淘汰，可将完整编译日志重定向到项目文件。
4. `terminal_write(jobId,input?,eof?)` 排队写 stdin，不自动补换行；eof=true 关闭输入。accepted 只表示入队，读取结果中的 inputError/pendingInput 确认是否写入。
5. `terminal_stop(jobId)` 只停止该命令及同进程组子进程，`terminal_list` 查询本 MCP 所有终端任务。MCP 服务停止会清理自己的终端，应用界面的终端由界面生命周期独立管理。
6. `shell_rish(command, workingDirectory?, env?, timeoutSeconds?)` 是固定**外部 Shizuku** 任务后端的兼容工具，**异步返回 jobId**，不是同步 code/result/error；用 terminal_read/write/stop 继续管理。内置服务须用 `terminal_exec backend:"adb"`。停止远程任务由所属执行服务回收进程组。

状态：STARTING / RUNNING / SUCCEEDED / FAILED / STOPPED / TIMED_OUT。停止后 processActive 可能短暂仍为 true，应继续读取直到清理完成。判断编译成功需状态 SUCCEEDED、exitCode=0，并检查实际产物；服务/应用进程重启后任务不会自动重放，输出不可恢复，旧任务的丢失/淘汰信息可查 `terminal_list`。后台守护进程自行 setsid 脱离进程组不受本接口管理，不要用于启动守护服务。

```json
{"name":"terminal_exec","arguments":{"command":"pwd; ls -la","timeoutSeconds":30}}
```

```json
{"name":"terminal_read","arguments":{"jobId":"terminal-返回的ID","offset":0,"waitMillis":1000}}
```

```json
{"name":"terminal_exec","arguments":{"command":"id","backend":"shizuku","timeoutSeconds":30}}
```

app 后端及内置终端可直接使用 `rish -c 'id'`、`rish "id"`、`i "/路径/有 空格.apk"`；它们跟随用户选择的默认 provider，内置未激活时不会回退外部。这是 APK 内置的命令模式兼容入口，不是官方交互 PTY rish；无外置 DEX 或 ~/r 脚本依赖。`i` 通过安装会话流式写入单个或多个 split APK，支持私有文件；默认覆盖安装、使用调用应用所在用户，不默认授予全部权限。支持显式 -r/-d/-t/-g/--user；文件名前以 `--` 结束选项。Node 子进程和脚本普通 shell 不自动注入终端函数，脚本使用 `shizuku.shell`。

三引擎全局 `shizuku` 提供 isAvailable/hasPermission/getState/requestPermission/shell；Node 也可 `require('shizuku')`。公共门面跟随选中的 provider，`getState().provider` 区分 `internal-adb` / `external-shizuku`。内置模式的可用和授权仅在真实 UID 2000 服务活跃时为 true，`requestPermission` 不跳转外部授权；配对仍由本机 UI 完成，`serverVersion` 为 null，不冒充官方 Shizuku 版本。Node 授权/命令返回 Promise，Rhino/QuickJS 在脚本线程同步返回；shell 参数为 `command,{timeout,maxOutput}`，结果 `{code,result,error}` 保留非零退出时 stdout。先用 search_api_docs 查询“Shizuku”。

内置已有 D8 和 Smali，通过独立 app_process 执行，编译器 CLI 的退出不会退出宿主。环境变量 AIJS_APK 是当前 APK 路径，AIJS_BUILD_MAIN 是编译入口：

```sh
# JAR/class → DEX；D8 需 Android 8.0/API26+。Java 源码必须先由 javac/ECJ 编译成 class。
mkdir -p out && CLASSPATH="$AIJS_APK" app_process /system/bin "$AIJS_BUILD_MAIN" d8 --min-api 26 --output out input.jar
# Smali → DEX
CLASSPATH="$AIJS_APK" app_process /system/bin "$AIJS_BUILD_MAIN" smali assemble src -o classes.dex
```

编译工具链按需安装。在完整 `/mcp` 连接先用 `apk_component_status {}` 查看状态，再用 `apk_component_install {component:"android-jdk"}` 安装 JDK。Android SDK、Gradle、C/C++ 和 APK 资源组件的 ID 分别为 `android-sdk`、`android-gradle`、`cpp` 和 `apk-resources`。后台任务返回 `jobId`，用 `apk_job_status` 和 `apk_job_result` 确认结果，完成后重读组件版本。编译页面会自动识别已安装的 Android 工具链。工程仍需匹配 Wrapper 版本、SDK 平台和仓库依赖。
### 安装测试包：pm install 不能直接读 /storage（.4 实战反馈 FUSE 坑）

> 来源：`.4` 云镜会话/安装测试要求：FUSE 路径喂 install 会失败；先拷到 `/data/local/tmp` 再 `pm install`。`.4` 的 Android 16/17 也要求这样处理。

- 症状：`pm install -r /storage/emulated/0/脚本/xxx.apk` 读取失败或 `No packages staged`；`/sdcard`/FUSE 路径可能被 SELinux 拒读，`pm install-write` 不能直接拿 FUSE 路径当源。
- 正确：用已授权的 shell 后端（内置服务 `terminal_exec backend="adb"`、外部服务 `backend="shizuku"`，或默认 provider 下的 `rish`）先 `cp` 到 `/data/local/tmp`，再安装。无需 Root；**app UID 不能写/列 `/data/local/tmp`**，不要用默认 app backend 做这两步。
```sh
cp /storage/emulated/0/脚本/build/app-signed.apk /data/local/tmp/app-signed.apk
chmod 644 /data/local/tmp/app-signed.apk
pm install -r /data/local/tmp/app-signed.apk
```
PC 侧等价：`adb push <apk> /data/local/tmp/app-signed.apk`，再 `adb shell pm install -r /data/local/tmp/app-signed.apk`。

- 不确定当前后端能做什么时先调 `shell_capabilities` 并显式指定 app / shizuku / adb；它们的 `cp`/`pm` 能力和可访问目录不同，不要假设 app backend 能 `pm install`。
- 安装后按测试需要清数据/授权/启动（仅测试包；`pm clear` 会清数据，运行时权限通常也要重新授予）：
```sh
pm clear com.example.pkg
pm grant com.example.pkg android.permission.READ_EXTERNAL_STORAGE  # 按实际声明/需求
am start -W -n com.example.pkg/.MainActivity
```
- 验证：`pm path com.example.pkg`、`dumpsys package com.example.pkg | grep versionName`、`am start -W` 的 Status/LaunchState、`logcat` 无新 FATAL；覆盖安装失败先核对签名是否相同。
- 如果以后做「装探针包」工具，建议把 `cp`→`pm install`→`pm clear`→按需 `pm grant`→`am start` 串成一步，并在返回里给实际包名/版本/启动结果；当前没有该工具，不要假装有。


### C/C++ 按需下载组件

新增 `aijs-toolchain` 函数只出现在 App 终端/MCP 的 **app 后端**。主 APK 只含管理入口；编译器 ZIP 及头文件独立下载到应用 no_backup 私有目录，不会增加主 APK 的编译器载荷。安装可停止，进度按终端输出读取；失败保留原先激活的版本。使用已核验的组件清单，下载完成验证 SHA-256/大小，再解压和切换版本。当前基础组件为 ARM64、Android 9/API28+ 主机，目标为 Android API26+ ARM64；不含跨 ABI、CMake/Ninja、JDK、Gradle 或完整 APK 构建环境。

dev-1307起默认使用公网加速源，网络失败依次尝试备用加速源和GitHub直连，手机不需要连接开发电脑。显式`--manifest`仍支持LAN/自托管，不替换用户指定源。dev-1306也能使用下方公网完整地址，但不支持省略`--manifest`。

```json
{"name":"terminal_exec","arguments":{"backend":"app","command":"aijs-toolchain install cpp","timeoutSeconds":1800}}
```

返回 jobId 后持续 `terminal_read(offset=nextOffset)`，直到 processActive=false，且 status=SUCCEEDED、exitCode=0；不能把开始下载当成安装成功。之后新命令自动有 clang/clang++/llvm-ar，`get_build_tools.optionalComponents` 可读取安装状态。一个任务内 `install ... && clang --version` 也会刷新 PATH。

```sh
aijs-toolchain status
# 公网默认安装（dev-1307+）
aijs-toolchain install cpp
# 公网完整地址，dev-1306也可用；网络不通时可换另一条
aijs-toolchain install cpp --manifest https://gh-proxy.org/https://github.com/Jdkshen/ai.js-pro/releases/download/toolchains-cpp-r29-v1/cpp-arm64-v1.json
# 备用加速：https://gh-proxy.com/https://github.com/Jdkshen/ai.js-pro/releases/download/toolchains-cpp-r29-v1/cpp-arm64-v1.json
# GitHub直连：https://github.com/Jdkshen/ai.js-pro/releases/download/toolchains-cpp-r29-v1/cpp-arm64-v1.json
# 局域网自定义：aijs-toolchain install cpp --manifest http://192.168.10.7:8080/toolchains/cpp-arm64-v1.json
clang --version
mkdir -p "$HOME/cpp-work"
cd "$HOME/cpp-work"
printf '#include <stdio.h>\nint main(){puts("Hello C");return 0;}\n' > main.c
clang main.c -O2 -o hello
./hello
# C++：clang++ main.cpp -std=c++17 -O2 -o hello-cxx
# 共享库：clang -shared -fPIC main.c -Wl,-z,max-page-size=16384 -o libdemo.so
```

编译不需要 Shizuku；Shizuku 身份通常不能读取应用私有编译目录。源码可来自共享存储，可执行产物应放私有目录。Android 对 target29+ 应用执行私有目录下载文件有限制；入口会报告不支持，不更改 targetSdk 绕过。卸载组件前先结束使用它的任务，再执行 `aijs-toolchain remove cpp`；项目源码不放组件目录，卸载不会主动删除项目目录。该管理入口不代表 Node 原生 child_process 已自动注入终端函数。

应用内终端与 MCP 终端复用同一底层，默认执行期限 **1 小时**。界面（dev-1411/1412）：控制台**跟随式自动滚动**（只在你本就在底部时才跟随，上翻阅读不被打断，滚回底部自动恢复）、**运行状态行**（空闲=后端+cwd；运行中=jobId+200ms 计时；结束=成功或退出码+耗时）、**快捷命令横滑条**（pwd / ls -l / id / 日志=`logcat -d -t 200` / 前台=`dumpsys window | grep -i mCurrentFocus` / 端口=`ss -tlnp`）、**↑/↓ 或长按输入框**回溯最近 **50 条**命令（软键盘没有方向键，所以长按输入框也能弹历史）、**清空 / 复制全部**。

控制台保留上限 **20 万字符**（旧的 64Ki 说法已过期）：超出时**一次丢弃到约 10 万字符**，并在**状态行**提示一次「控制台已截断」——提示放状态行是因为它不随日志滚动，不会被截掉。运行中输入的 stdin 不进命令历史；退出界面会清理自己的命令。

## 运行项目与暂存目录（dev-1410）

App 内「运行项目」会把共享存储里的脚本项目**暂存到应用私有目录再执行**（`:script` 用 `files/script-staging/<hash>`，`:native` 用 `files/native-staging/<hash>`）。dev-1410 起**暂存不再是「每次清空重建」**：

- **脚本自己下载/写下的文件会保留**。自更新类脚本把 `脚本.js`、任务脚本下载到运行目录后，下一次 RUN **不会再被清掉**——dev-1410 修的就是「第二次运行报 `Module ".../script-staging/<hash>/脚本.js" not found`」。
- 只删**上次从源项目拷过、这次源项目里已经没有**的文件；清单文件 `.aijs-staging-manifest.txt` 记录上次拷过的相对路径。
- 复制失败**不再整目录删除**（旧实现会把脚本下载的依赖一起删掉）。
- 过滤规则不变：跳过 `.git/` 与普通 `*.apk`；任意嵌套的 `build/` 只保留 `project-res.apk`（+可选 `project-res.json`）；单文件 64MB / 整树 256MB 上限，超限直接报错、不静默截断。
- `.aijs-staging-origin.json` 记录「源目录 ↔ 暂存目录」映射；删掉它会让设置与编译资源映射失效。

### 相对依赖找不到时，先看引擎给的可执行诊断（dev-1410）

Rhino 下 `require("./脚本.js")` 相对路径解析失败时，不再只回 Rhino 那句 `Can not resolve relative module ID … outside of a module`，而是先给可执行诊断：

```text
找不到模块 "./脚本.js"：相对 /storage/emulated/0/脚本 解析为 /storage/emulated/0/脚本/脚本.js，该文件不存在。该目录下现有：(没有 .js/.json 文件)。若这是「云端下载 / 自更新」类脚本，请确认依赖已下载成功，且下载与运行使用同一个工作目录。
```

看到这句时按顺序排查：① 诊断里给的绝对路径是否真的存在；② 自更新脚本的**下载目录**是否等于**运行目录**（暂存后 cwd 是私有暂存目录，不是脚本根）；③ 目录列表是否为空——为空通常说明**下载这一步就没成功**（常见伴随「获取用户信息错误」＝用户信息/卡密校验失败）。

> **版本门禁（重要）**：这条诊断在仓库工作树的模板里**已重建但尚未发布**；**当前发布的 dev-1412 打包产物仍是旧文案**（其模板 `assets/modules/jvm-npm.js` 不含该诊断）。要让打包版拿到它，必须用含该修复的模板**重新打包**；`get_status.template.engineRequireRootFix` 只能证明 require 根修复，**不能**证明诊断存在——判断依据是模板内 `assets/modules/jvm-npm.js` 是否含「找不到模块」。

## MCP 状态面：running / listener / degraded（dev-1414 起）

`get_status.mcp` 这一批有 5 处语义变化，**字段名基本不变但判读方式变了**（完整字段表与判读顺序见 Playbook「get_status.mcp」）：

1. **`running` 与 `listening` 同源**：都等于「服务实例活着 **且 accept 循环在跑**」。进程被回收、或 accept 循环死掉时，**同一次响应里 `running` 不再为 true**（旧实现直接回持久化布尔，只看 `running` 的调用方会误判成健康）。
2. **新增 `persistedRunning`**：持久化布尔，即**旧 `running` 的值**。它只代表「上次记录是运行中」，**不是健康判据**（进程被回收后仍可能为 true）。
3. **新增 `listener{alive,failureCount,degraded,lastFailure}`**：accept 循环现场。`alive`=循环在跑；`failureCount`=监听侧失败次数；`lastFailure` 形如 `respond_503: OutOfMemoryError: …`、`prepare_socket: <异常类>: <消息>`（写 503 响应失败连 `Error` 也会被记录，且**不再让 accept 循环退出**）。注意 **`listener.degraded=true` 只表示「失败过」（`failureCount>0`），不等于循环已死**——别和 `status=degraded` 混为一谈。
4. **`status` 新增 `degraded`**：完整枚举 `starting|running|stopped|error|degraded|stale`。**`degraded` = 服务实例还在、但 accept 循环已经死了**（占着端口却不再 accept 的「静默僵尸」）→ 此时 `listening=false`、`listener.alive=false`，排查看 `listener.lastFailure`。
5. **`recovery` 改为 30 秒冷却**：`recovery` 仍只在 `listening=false` 时出现，但文案已改为「若刚刚启动失败过（例如端口被占），自动拉起会在 **30 秒**后重试，期间请在 MCP 页面手动开启」。旧的「失败过就永不再试、除非手动重启」已废：失败后冷却 `RETRY_AFTER_MS=30000` 就允许自动拉起（手动开启不受冷却限制）。

**判读顺序**：① 先看 `listening`；② `listening=false` 时再看 `status`——`degraded` = 实例在但 accept 循环死了（看 `listener.lastFailure`），`stopped`/`stale`/`error` = 进程没跑或服务没起来（看 `recovery`）；③ **任何时候都不要用 `persistedRunning` 判健康**。

> 版本边界：以上是 **dev-1414 起** 的语义。**dev-1413 及更早为旧契约**：`running` 是持久化布尔、没有 `persistedRunning`/`listener`、`status` 没有 `degraded`、`recovery` 也没有 30 秒冷却。

## dev-1409~1412 行为变化（dev-1409~1412 新增项；上一节见 dev-1368）

| 工具/字段 | 现在的行为 |
|---|---|
| `get_status.mcp` | **新增**（dev-1411 P1-G / dev-1412 J3-J5；**dev-1414 起字段与判读方式有变 → 见上一节**）：`status`（`starting|running|stopped|error|degraded|stale`）/`listening`/`fresh`/`running`（**与 `listening` 同源**）/`persistedRunning`（旧 `running` 的值）/`listener{alive,failureCount,degraded,lastFailure}`/`port`/`localUrl`/`lanUrl`/`updatedAt`/`heartbeatAgeMs`/`heartbeatIntervalMs`/`heartbeatTimeoutMs`/`lastError`/`startReason`/`autoStarted`/`foregroundService`/`sticky`/`state`，仅 `listening=false` 时多一个 `recovery`。`listening` 是**进程内真实监听**（= 实例活着 **且 accept 循环在跑**），不是心跳推断。K40 dev-1412 实测：`status=running`/`listening=true`/`state=running`/`startReason=auto`/`heartbeatAgeMs≈0.9s` |
| `get_status.template` | **新增**（dev-1404）：`source`（`bundled_assets`/`host_cache`/`sdcard`）、`path`、`sizeBytes`、`sha256`、`engineRequireRootFix`、`templateStale`、`warnings`、`nextActions` |
| HTTP **503** | body 改为**结构化 JSON**（`error.code` + 顶层 `errorCode` = `service_busy`、`recovery`、`retryAfterMs`）；503 的原因是**连接队列满**（4 worker + 16 队列），**不代表真实负载**，也不代表工具失败 |
| 相对 `require` 失败 | 先给可执行诊断（解析后绝对路径 + 目录现有 `.js/.json` + 自更新脚本排查提示），见上节 |
| 项目暂存目录 | 清单化合并：脚本自己写下的文件保留，只清「上次拷过、这次源里没有的」；失败不再整目录删除，见上节 |
| 内置终端界面 | 跟随式滚动 / 运行状态行 / 快捷命令条 / ↑↓ 与长按历史 50 条 / 清空+复制全部；控制台上限 **20 万字符**（超限丢到约一半 + 状态行提示一次） |
| `reverse_guide` 参数 | 只有 `topic`（`index`/`all`/`<section-id>`）、`offset`、`maxChars`；**没有** `sectionIds` 入参——`sectionIds` 只是**响应字段**（章节名列表），逐节读取要用 `topic=<section-id>` |

## dev-1368 行为变化（相对 dev-1365，改前请对照）

这一批按用户反馈修了 11 条工具行为；**调用方按下列新语义写代码**：

| 工具/字段 | 现在的行为 |
|---|---|
| `app_trace_start.withLogs` | **布尔**（以前 schema 错写成 string，任何客户端都传不进去）。同批修正的还有 `workspace_cleanup.dryRun/protectApplied`（布尔）、`pid/keepLatest`（整数） |
| `native_analysis_open` | **会真校验文件 SHA-256**：与入参不一致直接报 `ANALYSIS_STALE_INPUT`（写盘前拦截，不再落 `native-analysis/0000000000000000/`）；`sourceSha256` 是实测值 |
| `native_analysis_close` / `open` | `close` 把状态**归档**为 `archive-<sessionId>.json`（返回 `archived/archivePath/retainedStateBytes`）；同 sha 再 `open` 会恢复 `functions/types/noreturns/overlays` 并返回 `reused=true/restored=true/restoredFrom`；坏归档回 `restored=false + restoreError`，不静默归零 |
| `apk_session_check/diff/edit_text/patch_bytes/delete_target/copy_entry` | 成功返回新增 **`revision` + `revisionChanged`**：编辑后用新 `revision` 调 `apk_session_checkpoint` 才能通过；跨版本报错会给出当前值与你传的值 |
| locator 报错 | 直接列出前缀清单与示例（`zip_entry:` / `dex_class:` / `dex_method:` / `resource:`，跨 DEX 用 `uniqueLocator`） |
| `apk_search` | `target=overview` 真执行（见「搜索与定位」）；新增 `matchMode=literal|literalWord|regex` |
| `terminal_read/write/stop/list` | 结构化错误码 **`JOB_NOT_FOUND` / `JOB_EVICTED` / `SERVICE_RESTARTED`**；`terminal_list` 返回 `retention{…}`、`evicted[]`（含 code/reason/recordedAt）、`tombstoneCount`、`ownershipEnforced:false`、`service{…}` |
| MCP 错误体 | 工具抛出的结构化错误现在带 **`errorCode` 与 `argument`**（以前被折叠成纯文本）；`errorCode` 只在基础设施级失败时填，操作级失败看 `reason` |
| `file_access_diagnose` | `conclusion` 从 `ACCESSIBLE` 改为 **`STAT_ONLY`**（只证明存在/可 stat），新增 `probeStatus`（`not_probed`/`eacces`/`read_probe_ok`）与 `legacyConclusion`；可读性以 errno/notes 为准 |
| `apk_job_status/list` | 失败任务现在给出 **`errorCode` + `errorHint`**（例如 Frida 失败会给 `FRIDA_CONNECT_FAILED`/`SERVER_MISSING`/`COMPONENT_MISSING`） |
| `apk_build_project` | 新增 **`buildInPlace`**（默认 false）：工程在工具目录内且可写时可**原地构建**，跳过整树复制；会前后各算一次工程树 SHA-256，不一致报 `IN_PLACE_SOURCE_MODIFIED`。返回 `stagingMode`（copy/in_place）、`copyMs`、`copiedEntries/skippedEntries/skippedBytes`、`sourceTreeUnchanged` |
| `get_status.limits` | 新增 `childHeapMbAppliesTo`（该 `-Xmx` 只对我们拼装的 apktool/jadx 子进程生效）与 `observedChildHeapBytes`（已知 jadx 实测 256MB）；`maxProjectEntries/maxProjectBytes/maxTimeoutSeconds` 不变 |

> `apk_build_project` 的顶层 `alignment` 只读诊断：未签名导出时 `checked=false`（没有 verifier 报告就不声称对齐），签名导出时为 `checked=true` 并给 `storedEntriesChecked/storedEntriesMisaligned4Bytes/nativeLibrariesMisaligned16Kb` 等。

## dev-1373 已修（对照 .4 反馈 #12/#13/#18）

> 来源：`.4` 的 `MCP-AIjsPro-功能与遗留问题-dev1371.md` 第七节仍把 #12/#13/#18 列为未修；dev-1373 已修并 K40 实测。以下可直接复测，复测后请自行划掉。

### #12 `apk_inject_gadget interactionType=script`：不再要求 endpoint/token

现在 script 模式不构建网络配置：结果只有 `interaction=script` + `scriptPath`（以及 `providerProcess/providerProcessSource`），**没有 endpoint/token**；`nextActions` 也不会再提 endpoint/token。旧版本「endpoint 必须为字符串」的报错不再出现。

复现（把路径换成本机工具目录内真实文件；`outPath` 必须是父目录存在的新文件）：
```json
{"name":"apk_inject_gadget","arguments":{"path":"/storage/emulated/0/脚本/target.apk","outPath":"/storage/emulated/0/脚本/target-script.apk","interactionType":"script","scriptPath":"/data/local/tmp/a.js","providerProcess":":remote"}}
```

预期：`interaction=script`、`scriptPath=/data/local/tmp/a.js`、`providerProcess=:remote`、`providerProcessSource=explicit`、`signed=true`，**结果里没有 `endpoint`/`token`**；`nextActions` 无 endpoint/token。安装打开后 Gadget 按 `scriptPath` 加载（不碰网络）。

**怎么验证**：记录返回 JSON 的 `interaction/scriptPath/providerProcess/providerProcessSource`，确认 `endpoint`/`token` 不存在；安装后用 `frida_status`/logcat 确认 Gadget 加载，script 模式不找网络端口。
**输出路径坑（dev-1374）**：`apk_inject_gadget.outPath` 必须是**父目录已存在的新文件**，工具不会建父目录；父目录不存在会报 `outPath 必须为父目录存在的新文件`。要写子目录先建目录再传绝对路径：
```json
{"name":"file_create_directory","arguments":{"path":"autojs_crack/_mcp_test"}}
{"name":"apk_inject_gadget","arguments":{"path":"/storage/emulated/0/脚本/target.apk","outPath":"/storage/emulated/0/脚本/autojs_crack/_mcp_test/target-script.apk","interactionType":"script","scriptPath":"/data/local/tmp/a.js"}}
```

**怎么验证**：先传一个父目录不存在的 `outPath` 复现错误；`file_create_directory` 返回 `created:true` 后再传同一路径（`outPath` 不能已存在）应成功。

### apk_inject_gadget detail=summary 与 partialReasons（dev-1378 引入，dev-1379 更正归因）

`apk_inject_gadget` 新增可选 `detail=full|summary`（默认 full，老调用不变）。摘要只回 `path/size/sha256/signed/signer/schemesApplied/providerProcess/providerProcessSource/partial/installable/note`；同一云镜样本实测 full 42 KB → summary 480 字符。**summary 不含 `partialReasons`**；要定位 partial 真因必须用 full（默认）或 `apk_verify`。

```json
{"name":"apk_inject_gadget","arguments":{"path":"<原APK>","outPath":"<新APK>","interactionType":"script","scriptPath":"/data/local/tmp/a.js","detail":"summary"}}
```

full 诊断示例：

```json
{"name":"apk_inject_gadget","arguments":{"path":"<原APK>","outPath":"<新APK>","interactionType":"script","scriptPath":"/data/local/tmp/a.js","detail":"full"}}
{"name":"apk_verify","arguments":{"path":"<输出APK>"}}
```

**16 KiB 页对齐告警的真实归因（dev-1379 更正）**：full 结果若 `verification.status="partial"`，先看 `partialReasons[].entry`/`scope`（`target`=目标包自带的库，`injected`=本工具注入的 Gadget；`upstream`/`impact` 是辅助字段）。**本次 K40 云镜样本的 5 条告警不是 Gadget 引入的**：

- `lib/arm64-v8a/libroot_automator.so` 3 段（`p_align=0x1000`，其中 2 段还不同余）；
- `lib/arm64-v8a/libyj_aj_02_309.so` 2 段（`p_align=0x4000` 但 offset/vaddr 不同余）；
- 对**未注入的原包**单独 `apk_verify` 也是同样 5 条；注入的 `lib/arm64-v8a/libaijsgadget.so` 3 段全部通过。

**三种情形**：
1. **目标库不合规**：只能由目标 APK 提供方用 NDK r27+（`-Wl,-z,max-page-size=16384`）重编；我们不要直接改 `p_align`——32 位段不同余时要连带改 `p_vaddr/p_offset` 或重链接，风险高且不保证运行。
2. **注入的 Gadget 不合规**：只有 32 位 ABI 会（上游 armeabi-v7a/x86 的 `p_align=0x1000`）；64 位 arm64/x86_64 的 Gadget 已合规。16 KiB 页设备是 arm64，32 位 Gadget 不会用于该场景，当前无需为它重编/替换。
3. **4096 页设备上不影响加载**：K40 与 `.4` 实测 `getconf PAGE_SIZE=4096`，没有真实 16 KiB 加载失败证据；但真正的 16 KiB 页硬件仍需实测，不能把「4K 设备能加载」当成 16K 合格。

**排查怎么验证**：
1. 用 `detail=full`（summary 不含 `partialReasons`）注入同一 APK，读取顶层 `partialReasons[]`（`verification` 里也会带一份）；每项看 `entry/scope/errorCodes/messages`。`scope=target` 即目标自有库；`scope=injected` 才是我们注入的 Gadget。若旧构建还没有 `entry/scope`，用 `upstream`/`impact` 辅助，并对原包/输出做 `apk_verify` 对照。
2. **原包 vs 注入包对比**：对未注入的原包（本次样本为 `yj-orig.apk`）和注入输出各跑一次 `apk_verify`。native 的 `ELF_PT_LOAD_ALIGNMENT_16K` 条目在两边相同 ⇒ target-owned；只有注入后才多出的 `entry=lib/.../libaijsgadget.so` 才是 injected Gadget。
3. 在设备终端跑 `terminal_exec {"command":"getconf PAGE_SIZE"}`（K40/`.4` 当前为 4096）；16 KiB 页设备另行实测，报告里要写清是静态检查还是真实加载结果。


### #13 `providerProcess` 已进 schema，省略时自动判定

`apk_inject_gadget` 新增可选 `providerProcess`。省略时按 MAIN+LAUNCHER 入口 `activity/activity-alias` 的 `android:process` 自动判定；入口未声明则用 `application` 的 `android:process`；都没有则默认进程。返回 `providerProcess` + `providerProcessSource=explicit|manifest|default`。

复现：
```json
{"name":"apk_inject_gadget","arguments":{"path":"<原APK>","outPath":"<新APK>","interactionType":"script","scriptPath":"/data/local/tmp/a.js"}}
```
预期 `providerProcessSource` 为 `manifest` 或 `default`（取决于该 APK 入口/application 的 `android:process`）；显式传 `"providerProcess":":remote"` 时必须是 `:remote`/`explicit`。
- **真实样本实测（dev-1374）**：对 `.4` 的 `云镜快照样本-原件.apk`（真实 Auto.js 打包包，入口 activity 声明 `android:process=":script"`）省略 `providerProcess`，`apk_inject_gadget` 返回 `providerProcess=":script"`、`providerProcessSource="manifest"`；**不需要再手工把 Provider 挪到 `:script`**——工具新增独立 Provider 条目，不复制原 Provider 条目，也不会复制成两条。
- 边界：显式分支和该真实 manifest 分支已实测；其它 APK 仍按上面的入口/application/default 规则判定；遇到入口和 application 都没有 `android:process` 的包返回 default，不要假设一定是 `:script`。

**怎么验证**：用该样本按下面命令省略 `providerProcess`，检查返回 `providerProcess=":script"`、`providerProcessSource="manifest"`；安装后看 `:script` 进程/日志是否加载 Gadget。显式传 `:remote` 时仍应返回 `:remote`/`explicit`。


### apk_inject_gadget.preloadMode：provider / dt_needed / clinit

apk_inject_gadget 的 preloadMode 有三个取值：**provider（默认）、dt_needed、clinit**（clinit **dev-1416 起**；dev-1414 及更早只接受 provider|dt_needed，传 clinit 会被参数校验直接拒绝）。它和 providerProcess 不是一回事：providerProcess 决定注入的 Provider 跑在哪个进程（`:script`/`:remote` 等），preloadMode 决定 Gadget 在启动链的哪个阶段加载。

**provider（当前可用，较晚）**

- 走现有 ContentProvider.onCreate 路径；ContentProvider 在 Application.attachBaseContext 之后才创建，对加固壳可能太晚。
- 成功时以 preload.earlyLoad=false、preload.preloadImplemented=false 如实标注（字段以当前返回为准）；不要把它当成已提前加载，也不要因为有 provider 就声称能抢在壳的 native 初始化前。

**dt_needed（支持时；失败/不支持时明确失败）**

- 可选 preloadTarget：指定 APK 内目标 .so（完整 lib/... 路径或文件名）；省略时从 lib/*/*.so 自动选择第一个可安全 patch 的目标（排除 gadget/config）。
- 支持时的语义：就地给目标 .so 的 .dynamic 增加一条 DT_NEEDED=libaijsgadget.so，并在 .dynstr 追加库名或复用已有同名串；让 linker 在加载目标壳 .so 之前先加载 Gadget。这是 .4 手工 patchelf --add-needed 的自动化版本。
- 成功保证（仅当工具明确支持并成功时）：只使用 .dynamic 已有的可替换 DT_NULL 空槽（通常要保留后一个 DT_NULL 作终止符）和 .dynstr 尾部 NUL 余量，不移动节/段/PT_LOAD，输出文件大小不变；原子写出，失败不留下半坏产物、不改原文件。
- 成功时以 preload.applied=true、earlyLoad=true、preloadImplemented=true、sizeUnchanged=true、verified=true、targetPath 为准；只有这些字段都成立才算提前加载。只有 provider 时是 earlyLoad=false、preloadImplemented=false。
- 失败时不要伪造成功：顶层通常是 PRELOAD_DT_NEEDED_FAILED（旧版/模式不可用可能是 PRELOAD_MODE_UNAVAILABLE），错误信息里带 preload 计划（applied=false）；reason 举例：DYNAMIC_NO_SPARE_NULL（没有可替换且后续仍保留 DT_NULL 的槽）、DYNSTR_NO_ROOM（尾部 NUL 余量不足）、NO_DYNAMIC_SEGMENT（没有可读 PT_DYNAMIC/.dynamic）、NOT_ELF/UNSUPPORTED_ENDIAN/UNSUPPORTED_ELF_CLASS 等；完整清单以错误/计划里的 preload.targets[].reason/reasons 为准，不要把这里当成全集。
- 失败/不支持时的正确路径：对目标 .so 的副本执行外部 patchelf --add-needed libaijsgadget.so --page-size 16384 <目标.so>（page-size 按目标/设备页大小，16 KiB 用 16384），再回填 APK、重签并用 apk_verify 复核；这不是工具自动完成的步骤。
- 必须回退外部 patchelf 的情形：目标不是动态 ELF、没有 .dynamic、没有空闲且可替换的 DT_NULL 槽或 .dynstr 没有 NUL 余量、需要移动节/段/PT_LOAD、字节序/架构不支持，或返回 PRELOAD_DT_NEEDED_FAILED 及任何细分 reason；不要反复试到“看起来成功”。
- 边界：目标 .so 必须在壳初始化前被 linker 加载；多 .so/多 ABI/分包、加固壳自定义 linker、页对齐不满足的包不保证成功。provider 模式仍可作为兼容回退，但它不解决“早于 attachBaseContext”的问题。

**clinit（dev-1416 起：Java 类初始化阶段，最早的一条路径）**

- 语义：生成 Application 子类 `com.aijs.instrumentation.AijsApplication`（`.super` = 原 `application@name`），其 `<clinit>` 里 `System.loadLibrary("aijsgadget")`（整段 `.catch Ljava/lang/Throwable;` 只 `Log.e`，加载失败不会崩 App），作为**新的 `classesN.dex` 追加**；`AndroidManifest.xml` **只改 `application@name` 一个属性**——不重编资源、既有 DEX 一个字节不动。
- 可选 `clinitTarget`：显式指定要继承的原 Application 全限定类名（例如解包后确认的壳 Application）；省略则读 Manifest 的 `application@name`，未声明时用 `android.app.Application`。
- **时序边界**：保证早于 `Application.attachBaseContext`；但父类先初始化（JLS 12.4.2），**不保证早于加固壳自身的 native 初始化**（壳可以在 native 或自身 `<clinit>` 里抢跑）。工具返回 `runtimeVerified=false`、`verificationScope=static_dex_manifest_only`、`timingNote`——**只做静态字节级校验，不声称运行时已验证**。
- 成功看 `preload.applied=true`、`earlyLoad=true`、`preloadImplemented=true`、`method=application_clinit_loadLibrary`、`clinitClass`、`originalApplication`、`targetSource`（`application@name`|`clinitTarget`）；结果顶层另有 `clinitClass`/`clinitOriginalApplication`/`clinitDexEntry`。
- 失败码（失败**不产出任何 APK**）：`PRELOAD_CLINIT_UNSUPPORTED_APPLICATION`（原 Application 是 final / 是接口 / 不在 APK 的 `classes*.dex` 里（壳加密或动态加载）/ 声明了 `android:appComponentFactory` / APK 里已存在同名生成类）、`PRELOAD_CLINIT_MANIFEST_PATCH_FAILED`、`PRELOAD_CLINIT_DEX_ASSEMBLY_FAILED`。
- 边界：只覆盖 Java 初始化路径；新增 DEX 与重签会改变签名，壳若自校验 DEX/签名会检测到。clinit 与 provider 钩子并存（二次 `loadLibrary` 是同 classloader no-op）。provider/dt_needed 的 `earlyLoad` 语义不变（provider 仍是 false）。

### #18 `apk_build` 增加 `detail=summary`

`apk_build` 新增可选 `detail=full|summary`（默认 full，老调用不变）。summary 只回关键字段：`path/size/sha256/signed/signer/schemesApplied/schemesVerified/changed*/signature{verified,schemes}/alignment{checked,misalignedEntries,zipStatus}/detail/detailNote`，不再回完整 `verification`/`signatureSummary`。

复现（build 仍要求 `workspaceId/editSessionId/overwrite/sign`）：
```json
{"name":"apk_build","arguments":{"workspaceId":"${WORKSPACE_ID}","editSessionId":"${EDIT_SESSION_ID}","overwrite":true,"sign":true,"detail":"summary"}}
```

**怎么验证**：对同一编辑会话分别用 `detail=full`（默认）和 `detail=summary` 构建，比较返回键集合；summary 不应有完整 `verification`/`signatureSummary`，且 `path/sha256/signed` 必须与 full 一致。`detailNote` 会说明这是精简结果。

**outputName 路径限制（dev-1374）**：`apk_build.outputName` 只接受**纯文件名或绝对路径**；带子目录的相对路径（如 `autojs_crack/_mcp_test/x.apk`）会被拒，报 `outputName 只接受文件名或绝对路径`。要输出到子目录：
1. 先 `file_create_directory {"path":"autojs_crack/_mcp_test"}`（目录已存在时返回 `created:false`，可安全重试）；
2. `apk_build` 用绝对路径 `outputName`：`/storage/emulated/0/脚本/autojs_crack/_mcp_test/x.apk`（必须在工具操作根内）。纯文件名会落在操作根，不要写 `../`/符号链接。

**怎么验证**：先直接用相对子目录复现报错；建目录后改绝对路径应成功，返回的 `path` 与传入绝对路径一致。

## dev-1380 手册补丁（B9/B11/B12/B13/B15/B17/B18 + §11）

> 来源：`.4` 的 `MCP-AIjsPro-总结-dev1378.md`（使用手册 + B1~B15）及 §11 实测。以下每条给正确用法与验证；旧版差异单独标注。

### B9 `apk_inject_gadget.detail=summary`

`apk_inject_gadget` 可选 `detail=full|summary`（默认 full，dev-1378 起）。`summary` 只回 `path/size/sha256/signed/signer/schemesApplied/providerProcess/providerProcessSource/partial/installable/note`，同一云镜样本实测 **42 KB→480 字符**；**summary 不含 `partialReasons`**，要诊断 partial 必须 `detail=full`（或 `apk_verify`）。

**怎么验证**：同一输入分别 `detail=summary`/`full`，summary 只有上述关键字段、full 有 `verification/partialReasons`；不要用 summary 判断 partial 原因。

### B11 `maxChars` 两套上限不要混

- `apk_decompile_class`/`apk_decompile_method`：`maxChars` **默认 200000、上限 200000**；超过仍在 **200000 截断**（B3 正在修，先如实现状），不会自动分页。要拿全，用 `apk_job_export`/`offset` 续读，或把类/方法拆小。
- `apk_job_result`：默认读取窗口 **1,048,576 字符**，schema 上限 **1 MiB**（dev-1380 起；旧构建曾为 200000）。大结果一次取回，超过再用 `nextOffset` 续读。**dev-1431 起文本型任务默认 `format:"text"`（`content` 即正文），`totalChars` 随之变成正文长度——要原始 JSON 大小看 `rawTotalChars`**，详见「dev-1431~1433 行为变化」。
- `apk_job_export`：默认导出全部结果，`offset`/`maxChars` 可选（`maxChars ≤1 MiB`）；适合把反编译等大结果原样留档。

**怎么验证**：对一个 81,162 字符的反编译结果不传 `maxChars` 调 `apk_job_result`，确认 `hasMore=false`、`defaultMaxChars=1048576`，且 `totalChars` **等于你实际拿到的正文长度**（文本型任务默认 `format:"text"`；显式 `format:"json"` 或结构化任务才是原始 JSON 长度），原始大小另看 `rawTotalChars`；再对输出调 `apk_job_export`，`file_stat` 的 SHA/字节与导出返回一致。`apk_decompile_*` 传 `maxChars=200000` 与传更大值对比，确认仍按 200000 截断（不要宣称已修）。

### B12 `zip_create` 与 `file_edit_text` 两个易错参数

- `zip_create` **文件源**的 `entryPath` 必须是完整文件路径、**不能以 `/` 结尾**（传 `脚本/` 会报「文件源的 entryPath 必须是非空文件路径」）；目录源才以 `/` 结尾。**输出 ZIP 不能位于任一源目录内**（把整个项目目录当源会失败）。
- `file_edit_text` **新建文件**必须 `targetVersion="missing"`、`encoding` 用实际编码、`edits` 只能是**一个** `write_target`；传 `"new"` 会报 `INVALID_ARGUMENT`（它只接受 64 位 SHA-256 或 missing）。
- `edits[].matchText`：`write_target` 模式下必须为空串（可省略，省略时默认空串）；`replace_match`/`insert_before_match`/`insert_after_match` 模式必须给出，且必须在原文中恰好出现一次。

正确示例：

```json
{"name":"zip_create","arguments":{"outputPath":"out/archive.zip","sources":[{"sourcePath":"脚本/a.txt","entryPath":"a.txt"}],"overwrite":false,"level":6}}
{"name":"file_edit_text","arguments":{"path":"notes/new.txt","targetVersion":"missing","encoding":"utf-8","edits":[{"mode":"write_target","matchText":"","writeText":"hello"}]}}
```

**怎么验证**：`zip_create` 文件源 `entryPath="脚本/"` 复现报错，改 `a.txt` 成功；输出放在源目录内应失败，移到 `out/archive.zip` 成功。`file_edit_text` 传 `targetVersion="new"` 复现 INVALID_ARGUMENT，改 `missing` 成功；成功后 `file_read_text` 回读。

### B13 `terminal_exec` 无 PTY 与能力缺口（执行前自检）

`terminal_exec` 是**无 PTY** 管道终端，stdout/stderr 合并；`ls/grep/cat` 等是设备 shell 实现，不保证 GNU 特性。执行前先调 `shell_capabilities`（无参数）看当前后端清单，再按替代写法：

- `grep` 可能不支持 `\b`/`\s`：用 `[[:space:]]`、显式边界或 `awk`；先 `grep --help` 确认。
- `cat` 可能没有 `-n`/`-A`：用 `sed -n '1,20p'`、`awk '{print NR":"$0}'`、`od`/`xxd` 代替。
- 没有 `zip`/`jar`/`7z`，通常只有 `tar`；ZIP 操作直接用 MCP 的 `zip_create`/`zip_extract`/`zip_update`，不要在终端里赌工具存在。
- `python` 可能是坏软链：先 `command -v python3`/`ls -l`，用可用绝对路径；别再假设 `python` 可用。

**怎么验证**：`shell_capabilities {}` 返回后逐项对照；再跑 `command -v zip jar 7z python3; grep --help | head; cat --help | head`，用 `grep -E '[[:space:]]'`/`sed -n` 各跑一条；在报告里写实际能力，不要写「命令不存在」为工具 bug。

### B15 两套 native 工具别混

| 目的 | 用哪套 | 输入 | 环境 | 不适合 |
|---|---|---|---|---|
| 分析本机/已导出的 so 或任意文件 | `native_*`（radare2） | 手机文件 `path` | r2/r2ghidra 组件 | 不能传 `workspaceId`/`locator` |
| 分析 APK 快照内的 so | `apk_native_*`（Capstone） | `workspaceId`+`editSessionId`+`locator=zip_entry:...` | 不落盘 | 不能传本机 `path` |
| 要 r2ghidra 伪代码 | `native_decompile` | 先 `apk_copy_entry` 导出，再 `path` | r2ghidra | 先导出再分析 |
| 要改 APK 内 so | `apk_native_patch_*` | 会话/locator | 内置汇编/可选 clang | 不改源包 |

**怎么验证**：对同一 so，先 `apk_native_inspect`（locator）确认可读；再 `apk_copy_entry direction="workspace_to_local"` 导出，用 `native_analyze {path}` 分析；两边地址/架构一致即路径选对。反向把 `workspaceId` 传给 `native_*` 应报参数错误，把 `path` 传给 `apk_native_*` 应报 locator 错误。

### B17 `native_functions` 的 offset 是条目索引

`native_functions(path,offset,limit)` 的 `offset` 是**函数条目索引，不是地址**；跨页用返回的 `nextOffset`，不要拿 `address` 当 offset。返回 `heuristic=true` 表示启发式扫函数，**不保证覆盖全部函数/边界准确**；要按地址看单个函数用 `native_function_detail`。

**怎么验证**：`native_functions {path,offset:0,limit:10}` → 用 `nextOffset` 取下一页（不要 `address`）；确认响应 `heuristic:true`，并在报告里写明「启发式列表，不是完整函数表」。

### B18 批量反编译产物的非 ASCII 文件名

批量反编译输出的文件名可能含非 ASCII 类名（如 `okhttp3.internal.io.ვ.java`），部分文件/压缩工具链会踩坑。机器处理时做 **name→ASCII 映射**（如 base64/hex 安全名 + 单独 manifest 记录原类名），或跳过/转义；不要把文件名当类名。MCP 的 `apk_read_text` 用 locator、`apk_job_export` 用指定 `outPath`，**不经过反编译产物文件名**，不受影响。

**怎么验证**：对一个非 ASCII 类名的目标跑 `apk_decompile_class`，检查产物文件名；改用 `apk_read_text(locator="dex_class:...")` 读取同一类，确认内容可达；`apk_job_export` 导出到自定义 `outPath` 检查文件存在。

### §11 `run_script` 超时与 Node 执行槽

- MCP `run_script.timeoutSeconds` 上限 **600**；`wait:true` 最多等 600 秒，超时返回 `timedOut=true`，但脚本可能仍在运行。用 `get_execution`/`wait_execution`/`stop_script` 继续处理，**不要把 timedOut 当脚本终止**。`stop_script` 返回 `stopRequested:true` 且通常 `status:"STOPPING"` 只是受理态；继续 `get_execution`/`wait_execution` 看 `STOPPED` 终态。
- 按 `path` 运行的脚本原生超时是 **1 小时**（`nativeTimeoutMillis=3600000`），MCP 的 600 秒不会真杀脚本；需要停止要显式 `stop_script`。
- Node 执行槽 **3 个**；第 4 个会等待（≤8 秒）后抛 `PoolBusyException`，不是「engine 不存在」。先停一个 Node 脚本或复用任务；C 正在改排队/补文案，先按现状处理。

**怎么验证**：`run_script {path:"<长脚本>",wait:true,timeoutSeconds:1}` 预期 `timedOut=true`，随后 `get_execution` 仍 `RUNNING`，再 `stop_script`；同时启动 3 个 Node 长任务再起第 4 个，预期 `PoolBusyException`（不要在真机留无限循环，验证后立即停止）。

### Rhino 版本边界：`String.valueOf(42)`

`.4` 的 **dev-1378** 在 Rhino 上 `Packages.java.lang.String.valueOf(42)` 仍是 `42.0`；**dev-1380+** 才返回 `42`（K40 实测；`valueOf(1.5)` 仍 `1.5`）。Node 早就返回 `42`。不要按手册的「已 OK」在旧 Rhino 上断言整数输出；先 `get_status.app.build` 或实测。

**怎么验证**：分别用 `run_script {engine:"rhino",...}` 与 `engine:"nodejs"` 打印 `Packages.java.lang.String.valueOf(42)`；dev-1380+ Rhino 应为 `42`，`.4` dev-1378 是 `42.0`，Node 一直 `42`；报告里写清构建版本。


## 新增工具（dev-1422~1433）

以下 5 个工具是 dev-1422 起陆续加入的：**用途 / 最小参数 / 返回关键字段 / 诚实边界 / 常见误用**。参数细节一律以 `tool_schema{tool:"..."}` 为准。

### `vm_survey`（dev-1422，静态 VM/dispatch 壳调查）

- **用途**：对 APK/DEX 做**静态启发式**调查——逐方法给可解释分数找 switch/dispatch 候选（`features`/`contributions` 逐项）、按 opcode 直方图聚类、列大常量负载候选、摊平 dispatch 数组、用你给的 `opcodeRules` 做**线性**反汇编、给只到基本块起点的 CFG。
- **最小参数**：`workspaceId`(+`editSessionId`) 或工具目录内 `path`；**只给非空 `blobHex`(+`opcodeRules`) 即走 blob-only**——不扫 DEX、不需要 workspace。
- **返回关键字段**：`candidates[]`（`score`+`rawScore`+`contributions`）、`scoreBuckets`（与 `candidateCount` **同集合**、不受 `limit` 截断）、`clusters[]`、`payloads[]`、`dispatchArray{entries,indexBase,truncated,entriesSha256}`、`instructions[]`+`coveragePercent`+`stopsAt`/`stopReason`、`sources[]`/`dexCount`、`notes[]`。
- **权重可校准（dev-1430 起）**：可选 `weights{switchCount,switchCases,dispatchLoopBackEdges,arrayIndexOps,invokeCount,instructionCount,classPayloadBytes}` 覆盖这 **7 个**特征权重；返回 `weightsSource=default|custom`、**实际生效的权重表**、`scoreFormula`（`score=min(100, Σ normalized×weight)`）。**封顶 100 会让候选并列**，所以校准时看候选的 **`rawScore`（不封顶）**；非法权重（负数 / 非整数 / **全 0** / 未知键）→ `INVALID_ARGUMENT`（消息会列出 7 个可用键），**显式给 0 = 关闭该项**（该贡献项仍出现在 `contributions` 里、值为 0）。
- **诚实边界**：静态启发式；**不做反编译、不承诺任意 VMP 一键还原**；**0 候选是合法结果**（返回会写清扫了多少 dex/类/方法，以及为何可能为 0：没有 switch/大常量表、被 R8 内联、壳加密）；权重**未用真实 VMP 样本校准**（可用 `weights` 自行校准，见上一条）；CFG 偏移是 code units；大常量负载只看静态字段初始值（`fill-array-data`/native 解密后的 blob 看不到）。
- **常见误用**：把 `candidateCount` 大当成「壳多」（先看 `scoreBuckets` 分布，notes 有提示）；把分数当结论；用 `payloadRef` 却不给 dex 集。

### `dev_screen_diff`（dev-1424，逐帧像素差异）

- **用途**：截当前帧（与 `capture_screen` **同一条管线**、支持 `region`）与基线比，给像素级差异。
- **最小参数**：**无必填**——`{"mode":"count"}` 即可（不传 `baseline` 就与进程内**上一帧**比）；`captureMode` 与 `capture_screen` 的 `mode` 是**同一套预设**。常用：`{"baseline":"shot.png","mode":"mask","saveDiffTo":"diff/"}`。
- **返回关键字段**：`changedPixels`/`ratio`/`bbox{x,y,w,h}`/`comparedPixels`/`maxChannelDelta`/`tolerance`/`frameSha256`/`baselineSha256`/`baselineSource`/`sizeSource`；`mode=mask` 另出掩码（变化=白）。
- **诚实边界**：**像素级**，不做语义/模板匹配（模板匹配用 `matchTemplate` 系列）；**`ratio` = 变化像素/比较像素，不等于界面变化程度**；两次调用的 `region`/`captureMode`/`maxDims` 要一致，**尺寸不一致直接 `SIZE_MISMATCH`（不裁剪、不缩放）**，等比时给可抄的 `suggestedArguments`/`copyableCommand`；帧缓存是**进程内只留一帧**。
- **常见误用**：第一次调用报 `NO_BASELINE` 就以为坏了——它已把这帧记为上一帧，**同参数再调一次**就拿到 `ratio`；`capture_screen{mode:"fast"}` 之后直接 diff 没问题（省略 `maxDims` 会沿用上一帧宽度），但**显式传了不同 `maxDims` 就会 MISMATCH**。

### `entry_`（dev-1425，静态入口分析）

- **用途**：一次拿到 APK 入口画像，并给**与注入器同源**的提前加载建议。
- **最小参数**：`path`（工具目录内）或 `workspaceId`(+`editSessionId`)，二选一。
- **返回关键字段**：`application{class,classSource,appComponentFactory}`、`launcher[]`（`activity-alias` 给 `targetActivity` 的声明值与展开值）、`exportedComponents[]`（含 `android:process`）、`nativeEntryHints[]`（`soname`/`needed[]`/`jniOnLoad{address,size,binding}`/`initArray`，按 confidence 分层）、`preloadRecommendation{mode,reason,reasonSource,suggestedArguments}`、`modes.*.checkedBy`、`staticConclusions[]`/`needsDynamicConfirmation[]`。
- **诚实边界**：**纯静态**，`runtimeVerified=false`；组件可能被壳动态注册/替换；**「没找到 JNI_OnLoad」≠「没有 native 初始化」**（可能在 `.init_array`/`DT_INIT`、被壳 dlopen 或加密、符号被裁剪）；`preloadRecommendation` 是**静态建议不是保证**，注入时以 `apk_inject_gadget` 的 `PRELOAD_*` 失败码为准（`reasonSource` 回显用了哪个函数与实参，便于交叉核对）。
- **常见误用**：把 `preloadRecommendation.mode` 当成「一定能成功」；只读 `staticConclusions[]` 而忽略 `needsDynamicConfirmation[]`。

### `chain_resume`（dev-1426，配合 dev-1427 的构建侧 AXML 分层）

- **用途**：`checkpoint → 回编 → 对齐/签名 → 验签` 一条链跑完。
- **最小参数**：`workspaceId`+`editSessionId`；可选 `checkpoint`（给了就必须带 `expectedRevision`）、`steps`（默认 `all`；`build`/`sign`/`verify` 是依赖闭包）。
- **返回关键字段**：`ok`、`stoppedAt`、`failure{where,phase,code,message}`、`steps[]`（含 `skipped`）、`finalArtifact{path,bytes,sha256}`（**磁盘实测**）、`verified`（**只来自 verifier 的逐方案结论**）、`runtimeVerified`、`restoredFrom{source:current|checkpoint}`。
- **诚实边界**：**任一步失败立即停**，返回 payload `ok=false`（**不是抛异常**——客户端必须看 `ok`，不能只看有没有报错）；**`verified` 不是「签过名」的同义词**；`finalArtifact` ≠ 可安装证明；不重编资源、不安装、不覆盖源包；不传 `expectedRevision` 只是弱并发保护。
- **dev-1427（构建侧）**：Manifest 需要资源上下文才能解析时，构建检查**不再硬失败**，改为回退独立 AXML 解析、在 `warnings[]` 记 `MANIFEST_PRIMARY_DECODER_FALLBACK`（带 `failureKind`/`primaryError`）并**继续构建**；`res/**/*.xml` 仍按原样失败。
- **常见误用**：因为没抛异常就当成功；把 `schemes=V1/V2/V3` 存在当成验签通过（看 `verified`）；裁剪 `steps` 后仍声称「未签名产物可安装」。

### `crypto_`（dev-1428，现场通用密码学）

- **用途**：JCA 原语——`op=hash`（MD5/SHA-1/256/384/512）、`hmac`、`aes_gcm`（仅 NoPadding，`mode=encrypt|decrypt` 或 `decrypt=true`）、`rsa_sign`/`rsa_verify`（PKCS#1 v1.5）。
- **最小参数**：只 **`op` 必填**；输入 `inputHex`|`inputText`|`path` 三选一；密钥**只允许显式** `keyHex` 或**工具目录内** `keyRef`；输出 `outputHex`（≤64 KiB）或 `outPath`（原子写、不覆盖已存在）。
- **返回关键字段**：`bytes`、`digestOfInput`、`provider`（实际 JCA 实例）、`algorithmSource=JCA`、`keyBytes`/`keySha256Prefix`、`integrityVerified`、RSA 的 `valid`/`verificationMethod`。
- **诚实边界**：**不管理密钥**（不读 App 私有密钥库/签名身份；只承诺「不返回密钥内容」，**不**承诺「密钥不落任何日志」）；**不做 KDF、不做 RSA-PSS、不做口令加密 PEM、不做 CBC 等模式**；AES-GCM 解密通过只说明 **tag 校验通过，不构成信任判断**；`rsa_verify` 用公钥时 `valid=false` 表示**签名不匹配（工具执行成功）**，不是工具失败；输入 >64 MiB 在读之前就 `INPUT_TOO_LARGE`。
- **失败码**：`ALG_UNSUPPORTED`/`KEY_INVALID`/`MAC_INVALID`/`DECRYPT_FAILED`/`INPUT_TOO_LARGE`；**失败不留半成品**（所有校验与运算都在写盘前完成）。
- **常见误用**：`keyRef` 指向工具目录外（`../x` → `KEY_INVALID`）；同时给 `inputHex` 和 `path`（`INVALID_ARGUMENT`）；把 hash/HMAC 当密钥派生用。

### 族前缀别名：`dex_*` / `so_*`（dev-1429）

- **16 个只派发别名**：`dex_read_class_outline`/`dex_xref`/`dex_search_members`/`dex_call_graph`/`dex_hierarchy`/`dex_interface_table`/`dex_list_classes`/`dex_list_methods` → 对应 `apk_dex_*`；`so_inspect`/`so_list_items`/`so_map_address`/`so_xref`/`so_disassemble`/`so_analyze_control_flow`/`so_patch_instructions`/`so_patch_string` → 对应 `apk_native_*`。
- **新旧等价、旧名（canonical）长期保留**：`dex_xref` 与 `apk_dex_xref` 是同一个工具，同一 workspace 调用返回键集逐字相同。
- **别名不出现在 `tools/list`**（advertised 仍是 **225**，不占客户端上下文）；用 `tool_schema{tool:"dex_xref"}` 查参数会回显 `resolved=apk_dex_xref` 与 `familyAliases[]`。
- 未知工具名仍会给近邻建议（近邻池含族别名）；`tier=core`/`groups` 过滤**不含**别名。

## dev-1431~1433 行为变化（基线自检 / job 默认正文 / 警告收窄）

### `get_baseline`（dev-1431，运行时就绪基线）

- **用途**：一次拿到「运行时就绪状态」，不额外加往返；同一条基线也会自动挂在 `get_status` 与**首个 `tools/call`** 上（见下一条）。
- **参数**：`refresh:true` 强制重建（否则 15s 内复用同一份缓存）。
- **返回 `baseline`**：`version`（**内容不变则不变**，客户端可据此去重）、`root`、`currentProject`、`outputRule`、`workspaces{script, apk{used,quota,temporary,ttlHint}}`、`toolchain{sampled,ready,missing,present}`、`jobs{retention,advice}`，有缺失时给一条最短 `recovery`。
- **同源约束**：`toolchain` 与 `get_build_tools` 的 `ready/missing/present` **逐字相等**；`workspaces.apk.used/quota` 与 `apk_workspace_inventory` **逐字相等**；`jobs.retention` 与 `toolkit_status` 同一份。baseline **不自己统计**（不重探 PATH、不重算工作区）。
- **预算**：总量 **≤512 字节**；超了按「**先丢统计、保 `version`/`missing`/`recovery`**」裁剪并加 `trimmed`/`trimNote`（丢字段顺序：jobs → backends/outputRule → workspaces 明细 → toolchain.present → currentProject → workspaces → root）。
- **未采样时**：`toolchain{sampled:false,note}`（**不是** `missing:[]`——空数组会被读成「什么都不缺」）；首次入口会触发一次与 `get_build_tools` 同源的采样（30s 内不重试，失败路径不采样）。

### `baseline` 出现在哪里（以及一个已知小瑕疵）

| 位置 | 带什么 |
|---|---|
| `get_status` | **完整版** |
| **首个 `tools/call`** | **完整版**（只挂一次；latch 之后普通调用不带，省上下文） |
| **所有失败信封**（`isError=true`） | **失败专用裁剪版**：只有 `version` + `recovery`（有缺失时再加 `missing`）+ `trimmed:"failure"`/`trimNote`，**不带** workspaces/jobs/toolchain 明细 |
| `tools/list` 与普通成功调用 | **不带** |
| `get_baseline` | 完整版（`refresh:true` 强刷） |

- **已知小瑕疵（正在修）**：失败信封的 `content[0].text` 镜像**暂不含 `baseline`**（只有 `structuredContent` 里有）→ 读失败信封的基线请**以 `structuredContent` 为准**；修好后本节会更新。
- 另外注意：JSON-RPC 层错误（`-32602` 之类）**不带** `baseline`；无缺失时失败版不会出现 `missing`。

### `apk_job_result`：文本型任务默认 `format:"text"`（dev-1431）

- **文本型任务**（`apk_decompile_class/method` 等）**默认 `format:"text"`**：顶层 `content`（与 `text`）**直接就是正文**，不再 JSON-in-JSON；要旧形状显式传 `format:"json"`。
- 新增 `formatDefaulted`/`formatSource`（`default|explicit`）/`pagingSource`（`text|raw_json`）——**审计用**，不要靠猜。
- **行为变更**：text 形态下 `totalChars`/`nextOffset`/`hasMore`/`chars`/`truncated` 描述的都是**正文**；**旧 `totalChars` 曾是「原始 JSON 长度」，现在要原始大小请看 `rawTotalChars`**（另有 `rawNextOffset`/`rawHasMore`）。`nextOffset` 的用法不变（原样回传即可续读）。
- 结构化任务默认仍是 `json`（结果不是正文文本）。

### 警告语义收窄（dev-1431）

- **只有真 warning 才 `SUCCEEDED_WITH_WARNINGS`**，判据（原文回显在 `warningCriteria`）：文本型任务**正文为空**；`warningCode=EMPTY_RESULT`/`RESULT_TRUNCATED`；正文含 **JADX ERROR** 或 **Method dump skipped**；组件给出其它**非 `DECOMPILE_INCOMPLETE`** 的 `warningCode`。
- **`JADX INFO` 注释与 `errorsCount`/`warningsCount` 等全局计数只进 `notes`**（`notesCount`；`noteCount` 是旧别名，两者同值），**不改变 `SUCCEEDED`**。
- `warningSource`（`empty_result|truncated|decode_error|component_warning|incomplete`）说明判据来自哪一类；空 `warningCode` 视为**无** warning（旧组件常回 `""`，之前会被误判）。

## 常见错误与修法

| 返回/现象 | 常见原因 | 正确做法 |
|---|---|---|
| 路径超出操作目录 / 文件不存在 | 传了 /sdcard 绝对路径或路径写错 | path 用相对操作目录的路径；先 list_scripts 看实际文件 |
| 必须提供 path/file/source 之一 | run_script 三个入口都没给 | path/file 是相对路径字符串；source 直接放源码字符串 |
| engine 无效 | 传了 node / node24 / 大小写错误 | 可用 rhino、quickjs、nodejs（node24 是 nodejs 别名） |
| run_script 成功但拿不到 result/logs | 没传 wait:true | 加 wait:true, timeoutSeconds:60；或事后 wait_execution |
| wait=true 返回 timedOut=true | 脚本还在跑/死循环 | 不能当成成功；继续 wait_execution 或 stop_script |
| run_script 报“只能运行存在的 .js 文件” | 传了 .mjs/.auto/.xml 或路径不存在 | MCP 目前仅支持操作目录内的 .js 文件；其它类型从手机运行 |
| stop_script 返回 status=STOPPING | 停止已受理，尚未到达终态 | 用 get_execution/wait_execution 确认 STOPPED；重复 stop_script 返回 alreadyStopping=true |
| workspace_write 后真实脚本没变 | 只改了私有工作区 | 继续调用 workspace_request_apply 并检查应用结果 |
| get_ui_layout 返回空/失败 | 无障碍未开启或页面受保护 | 先确认无障碍；用 capture_screen 截图确认页面；看 diagnostics |
| capture_screen 后点击坐标不对 | 截图被 maxWidth 缩小 | 用 sourceWidth/sourceHeight/scale 换算回原图坐标 |
| 参数类型错误 | 布尔/数字传成了字符串 | JSON 原生类型：true/false、数字；不要 "true"/"100" |

## 给 AI 客户端的接入提示（可复制）

> 你已连接 AI.js Pro MCP。按需调用 learn_aijspro_skill 取目录并读相关章节；参数以 tools/list 的 inputSchema 为准。JSON 布尔/数字用原生类型；path 用相对操作目录；run_script 的 path/file/source 三选一；要结果必须 wait:true；修改真实文件必须走 workspace_open→write→diff→request_apply；失败先看 error 再调用 get_execution/wait_execution/get_mcp_log，禁止猜字段和猜文件路径。


## APK 深入分析与可选资源编译

新增接口以 tools/list 的 schema 为准；不要继续仅靠工具名称猜参数。

- `apk_verify` 用 apksig 真正验签，并分开报告 ZIP 4B/SO 16KB、ELF LOAD、Manifest/ABI。证书元数据仍由 `apk_read_signature` 读取，二者用途不同；静态报告不保证安装或业务行为。
- `apk_dex_search_members` 直接定位方法与行/指令；`apk_dex_call_graph` 查 callers/callees/both；`apk_dex_hierarchy` 查继承/实现/覆盖。保留原始描述符 locator，跨 DEX 同名类要带 dexEntry；动态/反射与预算截断不得当作完整解析。
- `artifact_open` 可直接开 DEX、SO/ELF 或 APK 分包容器；独立文件用 `artifact_export` 导出，不用 apk_build 冒充 APK。分包用 apk_set_members → apk_set_open_member 后继续 APK 工具。
- 修改前可 `apk_session_checkpoint`；预览 `apk_session_diff`；回退 `apk_session_rollback` 必须给当前 expectedRevision，回退不改原 APK。
- 大任务：apk_job_start → apk_job_status → apk_job_result（分块拼接其 content，offset=nextOffset）；apk_job_cancel 请求取消，CANCELLING 仍在等待真实 worker 结束，已提交操作可能完成。进程重启后不自动重放写入任务。
- 主 APK 不包含 JADX/AAPT2 负载。apk_component_status 只查询；apk_component_install 显式下载 jadx/apk-resources，manifestUrl 可指定清单。当前默认组件在局域网更新服务器的 components/ 下；不在该局域网时需给可访问的清单地址。
- `apk_decompile_class/method` 使用可选 JADX，Java 仅供分析，不能承诺任意反编译代码能原样重建。offset/maxChars 分页，保留方法锚点。
- 混淆类被 JADX 改名/内联时仍可能报 `JADX未找到类`；改用 `apk_read_text(locator="dex_method:…")` 直接读 Smali，或去调用方反编译结果里找内联代码；详见 `AIjs-Reverse-Guide.md` 的「Java 阅读流程」。
- `android_resources_compile` 输入项目目录，自动读 project.json 的 androidResources，默认针对本机实际宿主 sourceDir 编译，原子写 project-res.apk 与 sidecar。自定义 hostApk 只能使用工具目录中的 APK。主机版本或资源变动后重编，不要手改 sidecar 摘要。
- component_install、decompile、resources_compile 默认返回后台 jobId；确需同步时 background=false。首次生成组件的安装不代表本轮编译探测通过，能力表会标明 verified=false。

示例（以下为 tools/call 的 arguments）：

```json
{"projectDir":"chess-auto/node-port"}
```

上例调用 android_resources_compile；收到 jobId 后调用 apk_job_status，结束再调用 apk_job_result。

```json
{"workspaceId":"<返回的工作区ID>","locator":"dex_method:Ldemo/Main;->start()V","direction":"callees","maxDepth":2,"maxNodes":100,"maxEdges":300}
```

上例调用 apk_dex_call_graph。先从列表/搜索得到真实 locator，不照抄示例中的类名。

## capture_screen 完整参数说明（工具描述里的长文已搬到这里，省 tools/list 上下文）

脚本的 MediaProjection 截图授权由用户手动确认；Android 14+ 支持时可选单应用或整个屏幕，不再强制整屏。单应用仅捕获所选窗口，目标不可见时不能自动扩大为整屏；图像尺寸与坐标也不一定等于屏幕。MCP 无障碍截图是另一通道，不等同于单应用录屏授权。从悬浮入口申请权限使用独立临时任务，不主动前置主界面。悬浮运行/停止共用按钮，运行中为红色，沿用停止全部脚本范围。

截屏并返回 MCP 图像内容。本地工具，不需要连电脑。

### mode 四种预设（MI8 1080×2160 实测）
| mode | 宽度 | 格式 | 质量 | 超时 | 实测 | 用途 |
|---|---|---|---|---|---|---|
| `fastest` | 360 | JPEG | 40 | 1500ms | 约 23KB | 只够看有没有/大概在哪 |
| `fast` | 540 | JPEG | 60 | 2000ms | 约 0.22~0.28s / 36KB | 定位、轮询、先看一眼 |
| `balanced`（缺省）| 540 | JPEG | 60 | 3000ms | 约 40KB | 日常；2026-11-13 起改为此值 |
| `quality` | 原尺寸 | PNG | 100 | 6000ms | 约 0.63~0.65s / 217KB | 存档、像素级比对 |

耗时主因是 **PNG 编码（约 550ms）**；`fast` 靠缩小 + JPEG 把它省掉。
显式传的 `format` / `quality` / `maxWidth` / `timeoutMillis` **始终覆盖**预设。

### region（只截一块）
支持三种写法：`[left,top,right,bottom]` · `"[l,t][r,b]"` · `{x,y,width,height}`；越界自动夹取。
**只截一块时先裁后缩** ⇒ 编码成本极低且保留 1:1 像素，比整屏缩小更清楚。
缩小或裁剪后：**块内坐标 = 屏幕坐标 − 区域左上角，再乘 scale**（返回里给 `region`/`scale`/`regionNote`）。

### savePath（逐帧 CV 的关键）
只要路径不要图像 —— 写入脚本目录内文件，只返回 `{path,width,height,bytes,captureMs/encodeMs/writeMs/totalMs}`，**不回传 base64/JSON**。
- `saveFormat=raw`：直接写 **RGBA8888 原始像素**（`stride=width*4`、无文件头，与 `image.exportPixels` 布局一致），省掉约 550ms 的 PNG 编码 ⇒ 适合逐帧循环。
- `saveFormat` 也可 `auto`（按扩展名）/ `png` / `jpg`。

### 返回字段
`output:"image"` 回一个 MCP 图片块，`output:"dataUri"` 把图只放在 `structuredContent.dataUri`，`output:"file"` 与 `savePath` 配合，只返回保存路径和元数据。轻量地址在省略 `output` 时按保存路径、旧 `dataUri` 开关和普通图片的顺序选择一种输出。完整地址省略 `output` 时可用旧 `dataUri` 兼容行为。

结果给出 `captureMs`、`encodeMs`、`totalMs`、`size`、`scale` 和 `effective`。
`effective` 是**自检抓手**：它回填最终生效的 format/quality/maxWidth/timeout，改错立刻能看出来。

### 示例
```json
{"mode":"fastest"}
{"savePath":"poker-recog/calib/live-6.png","saveFormat":"raw"}
{"mode":"quality","maxWidth":1080}
{"mode":"fast","region":[0,1000,1080,1400]}
```

需要 Android 11+ 无障碍截图权限。

## dev_screen_diff 完整说明（长文已搬到此处）
逐帧像素级差异，与 `capture_screen` **同一条管线**，支持 `region`；`captureMode` 与 capture_screen 的 `mode` 是同一套预设（fastest/fast/balanced/quality，默认 balanced=540 宽 JPEG60）。
- `maxDims`＝最大宽度；显式给了以你为准，**省略时沿用上一帧宽度**（这样 `capture_screen{mode:fast}` 之后再调本工具不会因 540 vs 720 而 SIZE_MISMATCH），都没有才用预设默认。
- `baseline` 可给脚本目录内的 PNG/JPEG 路径；不给则与进程内上一帧比。**第一次调用会明确失败 NO_BASELINE，但会把这一帧记为上一帧**，所以用同样参数再调一次就能拿到 ratio；不会拿黑图当基线。
- 输出：`changedPixels/ratio/bbox{x,y,w,h}/comparedPixels/frameSha256/baselineSha256/baselineSource/maxChannelDelta/tolerance`。
- `mode=mask` 另生成掩码（变化=白/不变=黑）；`saveDiffTo` 落盘 PNG（走既有 organize 归置），不传则内联返回。
- `tolerance` 是每通道灰度容差（基线是 JPEG 时默认 8，否则 0），用来吸收 JPEG 压缩噪声。
- **诚实边界**：这是像素级差异，不做语义/模板匹配（模板匹配用 matchTemplate 系列）；`ratio=变化像素/比较像素`，不等于界面变化程度；两次调用的 region/captureMode/maxDims 要一致，尺寸不一致直接 SIZE_MISMATCH（不裁剪、不缩放），等比时 nextActions 会给出可抄的参数。

## get_baseline 完整说明
运行时就绪基线（自检，只读）：`root/currentProject`、`workspaces{script,apk{used,quota,temporary,ttlHint}}`、`toolchain{ready,missing,present}`、`jobs{retention,advice}`，有缺失时给一条最短 recovery。
- 数字与 `get_build_tools` / `apk_workspace_inventory` / `toolkit_status` **同源**（不另算一份），15s 内复用同一份缓存；内容不变时 `version` 不变（可去重）。
- 总量 ≤512 字节，超了按「先丢统计、保 version/missing/recovery」裁剪并标注 `trimmed`。
- 同一条 baseline 也会**自动出现在**首个 `tools/call`（或 `get_status`）与所有失败信封里；`tools/list` 与普通工具返回**不带**（省上下文）。`refresh:true` 强制重建。
- 口径：成功路径**以 structuredContent(ok/data)/结果顶层为准**，`content[0].text` 不保证包含 baseline（`get_status` 的扁平 text 会含，普通工具的文本镜像不含）；**失败路径三处同值**（顶层 / structuredContent / content[0].text）。

## dev_gesture_probe 完整说明
手势回调表泄漏探针（诊断用）：`action=report` 只读当前进程 AccessibilityService 的框架隐藏字段 `mGestureStatusCallbackInfos`（SparseArray.size()）与 `mGestureStatusCallbackSequence`，并给跨进程派发计数（dispatched/withCallback/withoutCallback + bySite）。
- `action=stress` 真派发 `count` 次 1px/1ms 手势（默认 100，上限 10000；`withCallback` 默认 true = 会进框架回调表的那条路径，正是可能泄漏的路径），返回 before/after 表读数、dispatched/failed/elapsedMs/stoppedBy 与 tableDelta。
- **诚实边界**：① 反射隐藏字段跨版本脆——字段改名/被裁/被 OEM 改过就读不到，此时给 `supported=false` + reason（含异常类名），**绝不伪造数字**、也绝不影响手势路径；② 表条目数不等于内存泄漏的完整证明（还要结合 Java heap/PSS 与长跑前后对比）；③ stress 会真的动屏幕，不要在业务关键路径上跑（建议 ≤2000 次）；④ 计数器跨进程汇总（每进程一个 `gesture-dispatch-pid.txt`），未 init 时显示 0 不代表没有派发。
- `reset=true` 只清计数文件，不影响手势。

参数的标准类型为：`action` 字符串（`report|stress`，默认 `report`）；`count` 整数 1..10000（默认 100）；`timeoutSeconds` 整数 1..600（默认 30）；`intervalMs` 整数 0..2000（默认 0）；`withCallback` 布尔值（默认 true）；`reset` 布尔值（默认 false）。只读诊断使用 `{"action":"report","reset":false}`。

返回遵循 MCP `CallToolResult`：`content` 为文本内容数组，`structuredContent` 为 `ok/data/error/nextActions` 业务信封，探针的 `action/table/counters` 在 `structuredContent.data` 内；失败带 `isError:true`。不要把业务 `action:"report"` 当作协议顶层字段。`table.supported:false` 可以是正常的诊断结果，只表示当前系统不支持该隐藏字段读取，不是泄漏或无泄漏的结论。

## coordinate_convert 完整说明
截图/显示/浮窗三套坐标系的换算与标定。
- `action=state`：给 `panel`（物理面板≈截图尺寸）、`appDisplay`（无障碍与浮窗同一套）、可选 `measureScreenshot` 实测截图尺寸，并给仿射 `dst=src*(scaleX,scaleY)+(offsetX,offsetY)`。
- `action=calibrate`：传两组对应点（`windowPoint1`/`screenshotPoint1`[/2]）持久化标定值。
- `action=convert`：传 `from`/`to`/`point|rect` 换算。`action=clear` 清除标定。

## run_script 完整说明
运行现有文件或内存源码（`path`/`file`/`source` 三选一；`source` 传源码字符串）；需要结果/错误日志时 `wait=true`。`path`/`file` 仅支持操作目录内存在的 `.js` 文件；`.mjs`、`.auto` 与非布局 `.xml` 目前只能从手机运行（MCP 会报参数错）。
- `timeoutSeconds` 是 **MCP 等待上限**（1..600 秒，默认 60），**不是脚本生命周期**：`path` 脚本在 Node 宿主最长 1 小时；超过 600 秒请 `wait=false` 后轮询 `wait_execution`/`get_execution`。
- **Node 执行池并发上限 3 个**、最多排队 5 个/30 秒，超过会返回带「并发上限 3 个」的启动失败，请串行或错峰。
- 示例：`{"engine":"quickjs","source":"console.log(1)","wait":true,"timeoutSeconds":30}`

## locator 参数完整说明（APK / DEX / 资源族工具通用）

`locator` 一律**取自列表/搜索类工具的返回**，不要自己拼。支持四种前缀：

| 前缀 | 示例 | 指向 |
|---|---|---|
| `zip_entry:` | `zip_entry:assets/project/main.js` | APK 里的普通条目 |
| `dex_class:` | `dex_class:Lcom/example/Foo;` | DEX 类 |
| `dex_method:` | `dex_method:Lcom/example/Foo;->bar()V` | DEX 方法（精确签名）|
| `resource:` | `resource:0x7f010001` | 资源表条目 |

**跨 DEX 同名类**：请使用搜索结果返回的 `uniqueLocator`，格式为
`dex_entry:classes.dex!dex_class:Lcom/example/Foo;` —— 单纯的 `dex_class:` 在多 DEX 里会有歧义。

典型来源工具：`apk_search` / `apk_dex_list_classes` / `apk_dex_list_methods` / `apk_resource_list` / `apk_job_list`。

## frida 工具组完整说明（描述已精简，这里保留全文）

### apk_inject_gadget（免 Root 给单 APK 集成 Frida Gadget）
参数 `path` → 新 `outPath`；自动添加启动 Provider/DEX、对应 ABI 库及本机配置、对齐并重新签名验签。需 frida-gadget 组件；**不重编资源、不覆盖原 APK、不安装**。

- `interactionType=listen`（默认）：返回 endpoint/token，用 `frida_status`/`frida_processes`/`frida_eval` 连接。**listen 跨 UID 可能被 SELinux 静默 DROP（实测停在 SYN_SENT，不是组件问题）** ⇒ 改用 `interactionType=script` + `scriptPath`（启动即加载脚本，不碰网络），此时返回 `interaction=script` + `scriptPath`，不再生成 endpoint/token。
- `providerProcess` 可选：显式指定 Provider 的 `android:process`；省略时自动按 MAIN+LAUNCHER 入口 activity/activity-alias 的 `android:process` 判定，读不到再用 application 的，仍无则默认进程并返回 `providerProcessSource=manifest|explicit|default`。
- **实战**：Auto.js 打包类应用业务在 `:script`，注入的 Provider 需要进 `:script` 才会加载（入口 activity 的 `android:process=":script"` 会被自动判定）；**不要复制成两条 Provider 条目**，否则脚本进程可能起不来。本工具是新增独立 Provider 条目，不复制/修改原 Provider。
- `on_load=resume` 默认不阻塞界面，`port=27042` 可改。重签不能直接覆盖不同证书的原应用；不支持 Split/sharedUserId。后台 jobId。
- script 模式会把工具目录内脚本复制到目标 App 外部 files 目录并写绝对路径，返回 `script.checks/nextActions`；复制失败明确 `SCRIPT_NOT_MATERIALIZED`，不伪造可达。

**preloadMode 三档**：
| 模式 | 做法 | 是否真提前加载 |
|---|---|---|
| `provider`（默认）| 走能力评估：Provider.onCreate 在 attachBaseContext 之后 | 否（earlyLoad=false，不伪造）|
| `dt_needed` | 就地给目标 .so 的 PT_DYNAMIC 增加 `DT_NEEDED=libaijsgadget.so`（复用同名串或 .dynstr 尾部 NUL 余量），**不改变文件大小** | 是（`preloadImplemented=true`，但 `runtimeVerified=false` 表示只做静态字节校验）|
| `clinit` | **不重编资源**，只追加一个新 DEX（`Lcom/aijs/instrumentation/AijsApplication;`，super=原 application@name，可用 `clinitTarget` 覆盖），在 `<clinit>` 里 `System.loadLibrary("aijsgadget")`，整段 `.catch Throwable` 只 `Log.e`（加载失败不崩启动）；Manifest **只改 application@name 一个属性** | 是（早于 attachBaseContext；但不保证早于加固壳自身 native 初始化）|

**dt_needed 失败码**：`PRELOAD_DT_NEEDED_FAILED`，details 带 `NOT_ELF` / `UNSUPPORTED_ELF_CLASS` / `UNSUPPORTED_ENDIAN` / `NO_DYNAMIC_SEGMENT` / `DYNAMIC_NO_SPARE_NULL` / `DYNSTR_NO_ROOM:<need>x<have>` / `VERIFY_FAILED`。
常见原因：`.dynstr` 尾部可用空隙不足（判定为「最后一个非零字节 + 2」到节尾的字节数，需 ≥17，即尾部至少 18 个连续 NUL；默认 soname 16 字符 + NUL），或 `.dynamic` 没有「改掉后仍保留 DT_NULL 终止符」的空槽。**回退**：按 nextActions 用外部 `patchelf --add-needed libaijsgadget.so --page-size 16384 <目标.so>` 再重新打包。可选用 `preloadTarget` 指定目标 .so（省略自动挑一个同 ABI、可打补丁的非 Gadget 库）。

**clinit 失败码**：`PRELOAD_CLINIT_UNSUPPORTED_APPLICATION`（父类 final / 不在 DEX 集 / 非法名 / 声明了 appComponentFactory / 已存在同名类）、`PRELOAD_CLINIT_MANIFEST_PATCH_FAILED`、`PRELOAD_CLINIT_DEX_ASSEMBLY_FAILED`。

## 虚拟屏（vd_control）实操要点

依据 device4 的 vd-画中画-路线A.md（§4.6~§4.10 实测）与 K40 复测。

当前虚拟屏后端仍为**外部 Shizuku**，尚未迁移到内置 ADB；`privilege_control` 激活成功不能替代虚拟屏的外部服务授权。

### 两种模式
| 模式 | op | 说明 |
|---|---|---|
| 后台屏（AI 自测用，推荐）| `vdstart` → `vdstatus` → `am start --display <id>` → `vdgrab` / `vdtap` | 不需要 PiP、不需要人看 ✓ |
| 画中画（给人看）| `pip{on:true}` | Surface 直通显示。Android 管理小窗触摸，MCP 远程操作使用 `vdtap` 和 `vdswipe`。 |

### PiP 参数与生命周期

调用形如 `vd_control({"op":"pip","on":true,"w":540,"h":1200,"dpi":320,"fullscreen":false})`，别名 `vd` 使用同一 Schema。`on/fullscreen` 为 JSON 布尔值，`w/h/dpi` 为整数；默认值为 1200×2652、520 dpi。每边 1..8192，dpi 1..1600，且总像素不得超过 16777216；非法参数在请求 Activity/虚拟屏前失败，设备仍可能拒绝有效范围内的尺寸。

`w/h/dpi` 是**新建虚拟屏**的配置，传给 Surface 缓冲和虚拟屏创建；不是系统 PiP 小窗的物理像素尺寸。`fullscreen:true` 只控制新建窗口不自动进入 PiP。已有 PiP 时重复打开会复用原窗口、保留原模式和尺寸，不是调整大小或全屏切换接口。

`on:false` 请求关闭现存窗口；返回 `stopped` 表示是否找到 Activity 并提交关闭请求，不表示已同步验证虚拟屏销毁。调用后按需要查询 `vdstatus`；不要根据一个 `ok:true` 就推断创建、显示或关闭已全部完成。

`vdtap/vdswipe` 使用虚拟屏像素坐标。坐标、滑动时长 `ms`、`user`、`display` 及 `port` 都使用整数，`forceStop` 使用布尔值。`vdshot` 或 `vdgrab{outPath}` 成功后返回文件路径与字节数。读取失败时查看 `error` 所列的无帧、窗口或绑定状态。

### 起应用进虚拟屏的正确姿势（§4.7.4）
```sh
# ✅ 用 -n 显式 activity（activity 名可 cmd package resolve-activity --brief <pkg> 取最后一行）
am start --display <id> -n <pkg>/<activity>
# ❌ -p <pkg> -a MAIN -c LAUNCHER 常报 unable to resolve Intent
# ⚠️ 目标已在运行（物理屏或 :script）时会 'delivered to currently running top-most instance'，
#    不会在虚拟屏新开 ⇒ 先 am force-stop <pkg> 再起（代价：物理屏上的同应用也会退）
```

### 虚拟屏的控件与画面

从 `vdstatus` 取实际 `displayId`。目标窗口只有出现在 `get_ui_layout.windows` 时才能通过 `windowId` 读取或操作。如果设备没有公开虚拟屏的无障碍窗口，可用 `vdshot` 截图，结合离线 OCR 或图色核对界面。

### 帧相关
- `vd_control({"op":"vdgrab","includeFrame":true})` 返回尺寸相关的字节数结果与 `frame`。用 `vdshot` 或为 `vdgrab` 加 `outPath` 可同时保存 JPEG。
- `frame` 包含 `frameId`、`epoch`、`sequence`、`displayId`、`source`、`disposition` 和 `cached`。HTTP `/shot` 通过 `X-VD-Frame-*` 与 `X-VD-Display-Id` 返回同一帧的描述。普通后台读取来自 `IMAGE_READER`，PiP 直通通常来自 `PIXEL_COPY`，外部 Surface 的 HTTP 截图读取已发布的缓存。
- `observedUptimeMs` 记录应用取得 ImageReader 帧或收到 PixelCopy 完成回调的单调时钟时间。可选的 `sourceTimestampNanos` 使用来源缓冲区时钟。验证一次点击后的页面变化时，检查截图像素或目标节点状态。
- **静态页面连续两次 `vdgrab` 字节完全相同是正常的**，不代表卡住；要看变化就 `vdtap`/`vdswipe` 一下再抓。
- 重应用（QQ 等）冷启动 8~10 秒，`am start` 后别急着抓帧。
- `screencap -d <id>` **对虚拟屏无效**（`Display Id is not valid`），只能靠 `vdgrab`。

### 已知限制
- **displayId 每次会变**（进程重建就换号），**绝对不要记死**，每次 `vdstatus` 取。
- 首次冷启动 Shizuku UserService 要 >45 秒；App 启动后会自动预热（`VdHost.prewarm`），之后 attach 只要 7~12ms。
- 每次 bump `UserServiceArgs.version` 会留一个孤儿 `:vd` 进程 + 一个孤儿 display；清理：`pkill -9 -f aijspro:vd`（Shizuku/root 身份）。
## ViewHost：脚本原生界面托管

从 dev-1749 开始，`viewhost_control` 的 `start → launch` 在引擎进程内创建托管界面，不为它新建系统任务。传可读的相对脚本路径及会话 ID，脚本须声明 UI 模式，例如 `"ui rhino";`、`"ui quickjs";`、`"ui nodejs";`。兼容字段 `launchBehind:true` 表示后台托管启动。普通 `run_script` 仍按前台启动，事后 `host` 不会改变它原来的任务。脚本主动跳转其他应用或需要系统 Activity 返回结果时，请用普通运行。

Rhino 和 QuickJS 在 `:script` 内托管。Node.js 需要 Android 8 及以上、Node 进程池和原生界面，必须经 `launch` 绑定。实际 View 留在对应 `:node24_N` 进程。其他应用、Flutter 主界面或未绑定的 Node 窗口不能由此接口托管。

- **Android 11 及以上**可在同一个 `sessionId` 下连续 `launch` 多个脚本。Rhino、QuickJS、Node.js 共用一个悬浮面板，点标签切换。Node 目标的 `backend=node24_shared_surface`。需要从 MCP 切换时，对已托管的 `targetId` 再发 `host`，无需重启或重复 `launch`。
- **Android 8 至 10** 的 Node 托管使用兼容后端 `node24_local_overlay`。同一时间只托管一个 Node 目标，不与 Rhino、QuickJS 混合展示。切换前先 `restore`。
- 用 `state` 或 `targets` 检查每个目标的 `hosted` 与 `selected`。已托管的其他标签仍可保留在会话中。用 `query`、`tap`、`setText`、`snap` 时明确传入该脚本的 `targetId`。同窗模式的 `resize` 和 `fit` 作用于共用面板。

启动后检查 `data.applied`、`data.hosted`，为每个脚本分别记录 `data.targetId` 和 `data.executionId`。`restore` 只还原界面，不停止脚本。传 `targetId` 还原指定目标，省略则还原本会话全部目标。脚本仍运行时可用同一 `targetId` 再 `host`。后台托管启动的源界面不出现在最近任务中。

- 从 dev-1781 起，点小窗 × 或直接调用 `close`，还原成功后会请求停止本会话通过 `launch` 启动且仍在托管的所有脚本。外部通过 `targets → host` 接入的脚本只还原。`data.stopRequestedCount` 是已发出的停止请求数，用 `get_execution` 逐个确认终态。
- 要让某个脚本继续运行，先用 `restore(targetId)` 单独还原它，再关闭会话。要单独结束运行，用 `stop_script` 传对应的 `executionId`。

推荐按以下顺序使用。示例参数是工具的扁平 arguments，不再套 `params`：

```json
{"name":"viewhost_control","arguments":{"action":"state"}}
{"name":"viewhost_control","arguments":{"action":"start"}}
{"name":"viewhost_control","arguments":{"action":"launch","sessionId":"start返回的sessionId","path":"界面测试/edited-Node.js","timeoutSeconds":20}}
{"name":"viewhost_control","arguments":{"action":"targets","sessionId":"同一sessionId"}}
{"name":"viewhost_control","arguments":{"action":"host","sessionId":"同一sessionId","targetId":"同一targetId"}}
{"name":"viewhost_control","arguments":{"action":"resize","sessionId":"同一sessionId","widthPx":720,"heightPx":0}}
{"name":"viewhost_control","arguments":{"action":"query","sessionId":"同一sessionId","targetId":"同一targetId"}}
{"name":"viewhost_control","arguments":{"action":"tap","sessionId":"同一sessionId","targetId":"同一targetId","text":"确定"}}
{"name":"viewhost_control","arguments":{"action":"setText","sessionId":"同一sessionId","targetId":"同一targetId","index":0,"value":"示例文本"}}
{"name":"viewhost_control","arguments":{"action":"snap","sessionId":"同一sessionId","targetId":"同一targetId"}}
{"name":"viewhost_control","arguments":{"action":"snap","sessionId":"同一sessionId","targetId":"同一targetId","whole":true}}
{"name":"viewhost_control","arguments":{"action":"close","sessionId":"同一sessionId"}}
```

- `state` 不自动启动；`start` 必须得到真实 ready。`created=false` 表示复用了现有会话。MCP 服务停止仅清理由本实例创建的会话，不使用“停止全部脚本”或关闭别人的原型服务。
- 同名 Activity 必须按 `targetId` 区分。`targets` 枚举当前进程的脚本界面和本会话明确托管的 Node 界面，服务默认不会自动搬走新界面，不更改其他窗口的可见性。
- dev-1747 起，`launch`、`host`、`resize`、`fit` 自动展开本地面板。点小方块也能直接展开。只读查询与 `snap` 保持手动折叠。再次 `host` 当前目标可原尺寸恢复，无需重新启动脚本。
- `state.winH=0` 表示自动高度。看 `window.mode`、`window.contentVisible` 和 `window.contentHeightPx` 判断共用面板是否展开及实际内容高度。折叠时内容高度为 0，其他窗口遮挡需另查。
- `launch` 托管的脚本弹窗按所属页面隔离并跟随缩放。默认 `snap` 保持目标原尺寸，有弹窗时截弹窗。`whole:true` 截当前展开小窗的顶栏、页面和窗内弹窗，不能用整窗像素直接调用 `tap`。目标未选中或已折叠时返回 `TARGET_NOT_VISIBLE`，不会自动切页或展开。Node 整窗需 Android 11 以上，旧版返回 `VIEWHOST_WHOLE_UNSUPPORTED`。
- `widthPx/heightPx` 是物理像素，`heightPx=0` 恢复自动高度。`fit` 的 `mode=scale` 等比，`mode=stretch` 独立轴拉伸；保留原内容自然尺寸，不触发页面响应式重排。最小浮窗尺寸规则仍生效，以返回的实际尺寸为准。
- `query` 最多返回 300 个节点及 `truncated`。dev-1782 起，三引擎保留未裁切的 `x/y/w/h/cx/cy`，`vis` 表示节点在当前目标视口内可见。`visibleBounds` 给出可见交集的 `left/top/right/bottom`，采用目标原始像素，右、下边界不包含在内。完全移出可见区域时为 `null`。该矩形不判断其他应用遮挡。
- `tap` 用 `text` 或 `x/y`，二者选一。部分可见时优先用文字，或取 `visibleBounds` 的中心。折叠、非当前标签先用 `host` 选中。离屏匹配不点击，滚动后请重新查询。
- `setText.index` 使用输入框的 `editIndex`，从 0 开始，包含离屏输入框，区别于节点序号 `i`。离屏返回 `NODE_NOT_VISIBLE`，禁用返回 `NODE_DISABLED`，不会改写其他输入框。密码框不回传明文。
- `snap` 必填目标，可选相对操作目录的 PNG `path`，不得覆盖现有文件；省略路径按现有产出归置器放默认项目，返回实际路径/organized。只画所选 View（最多800万像素），不是全屏抓帧，特殊 Surface 内容可能无法由 View.draw 获取。没有申请录屏或无障碍权限。
- `acceptedRevision` 只说明已接收，`appliedRevision` 说明 UI 队列和布局更新已完成，不等于首帧/FPS。`unknownOutcome=true`、超时、`applied=false` 时先读 state；不要直接重放 tap/setText。还原失败会保留恢复记录并明确报错，不能把 `ok=true` 一项当作关闭成功，要看 `active/closed/restored/applied`。
- 普通操作默认且最多 3 秒，含排队和回执。仅 `launch` 冷启动默认 15 秒，最多 30 秒。返回的 `requestId` 用于定位请求。失败的布局请求记录为 `failedRevision`，不会持续显示正在应用。
- `tap` 返回 `accepted=true, queued=true, applied=false` 代表已投递。用 `query` 回读文字或用 `targets` 确认窗口关闭，勿因尚未读到新文字重复点击。若窗口重建后仍可确认身份，沿用 ID 并重新 `host`。遇到 `TARGET_GONE` 应重新枚举。
- 正常退出用 `close`。若超时先查 `state`，已失效的会话会自动清理。仍然卡住时调用 `{"action":"reset","sessionId":"原会话ID"}`，再 `start` 获取新 ID。`inactive` 表示旧路由已关闭，`restored=false` 和 `unknownOutcome=true` 表示尚未确认旧视图还原。重置会尝试正常关闭，请另查脚本终态。
- 内置控制层仍使用 Rhino；原生 `ViewHostGeometry` 批量处理变换和子视图同步。没有把原型七个模块全部改写成 Java，也不据函数耗时宣称帧率提升。
- `OVERLAY_PERMISSION_REQUIRED`：用户在 Android 设置手动授予浮窗权限。`VERSION_MISMATCH`：先关闭原会话，再启动新资产版本。`SESSION_MISMATCH/OWNER_MISMATCH/TARGET_GONE`：重新读取状态/targets，禁止猜 ID。当前没有通用跨引擎 View 搬运，也没有独立 zoom API。

虚拟屏继续用 `vd_control`：`vdstatus` 查询已有内置屏，`vdstart/pip` 需要**外部 Shizuku** 已运行并由用户授权，尚未迁移到内置 ADB；没有授权不会自动申请或回退。预览通过原生 Surface，编码/上传走后台，触摸有序并按窗口租约隔离；`vdstop` 是显式停止整个内置虚拟屏，独立于 ViewHost `close` 不同。
