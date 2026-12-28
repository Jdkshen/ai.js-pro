# MCP 轻量连接、工具发现与分段读取

日常运行脚本、读文档、查日志或查看设备时，把现有 MCP 地址的结尾改为 `/mcp/core`，IP 和端口使用手机实际值。

```text
http://192.168.10.4:8765/mcp/core
http://127.0.0.1:8765/mcp/core
```

同一聊天保留一个地址即可，避免重复加载工具目录。换地址后重连并刷新工具列表。轻量入口默认只公布常用工具的规范名和完整参数，包含工具参数查询、分段读取和任务轮询。需要发现更多工具时可以切换到 `/mcp`。用 `tool_schema` 可查询已知工具名及完整参数。两个入口共用任务和权限，`/mcp` 保留全量工具目录及兼容返回。

## 工具发现

```json
{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{"detail":"summary","category":"device"}}
```

`detail=summary` 返回短描述和发现元数据，调用工具前用 `tool_schema({"tool":"get_ui_layout"})` 读取真实参数。不要根据精简模式的空 object schema 猜参数。省略 detail 或指定 full 返回完整参数；原有 groups、tier=core 继续有效。category 使用响应 availableGroups 中的组 ID。

每项提供 aliasOf；canonical 为 null，别名为真实目标。get_status.toolCatalog 给 advertisedCount、canonicalCount、aliasCount、acceptedAliasCount 和分类双计数。sinceBuild 只记录有证据的新接口，其余为 null，不能据此推断旧工具是本次新增。没有修改或补造旧更新记录。

## 节点读取

```json
{"maxNodes":160,"maxBytes":32768,"attrs":["class","text","content-desc","resource-id","bounds","clickable"]}
```

`/mcp/core` 的 `get_ui_layout` 默认遍历最多 80 个节点，`nodes` 数组的 JSON 预算为 24 KiB。节点、窗口和诊断在 `structuredContent`。`truncated=true` 时只取得了部分节点。可按需调大 `maxNodes` 和 `maxBytes`，或用 `ui_find` 按文字、控件 ID 等直接找目标。轻量地址的 `ui_find` 默认最多返回 10 个匹配。

省略的属性表示未输出，不能据此猜状态。`fullAttributes:true` 恢复全部节点属性。`includeXml:true` 另带已遍历节点的原始 XML，XML 与窗口诊断不计入 `maxBytes`。完整地址 `/mcp` 默认仍遍历 3,000 个节点。

`classes:["android.widget.Button"]` 按完整类名过滤，保留匹配节点的祖先以维持父子引用；classMatch 标记真正匹配项。scannedNodeCount 是过滤前读取量，nodeCount 是输出量；maxNodes 约束遍历总数，不代表匹配数量。没有匹配时仍可能 readable=true；这表示源树可读。读取仍受深度、时间与节点预算限制，truncated 时不能当完整树。

## 脚本任务列表

`/mcp/core` 的 `list_executions` 默认取最新 20 条任务摘要，`limit` 可设为 1 至 50。任务列表在 `structuredContent.data.items`。按 `executionId` 调用 `get_execution` 读取结果、错误详情和日志。

使用 `offset` 可跳到当前列表的指定位置。连续翻页时将返回的 `nextCursor` 传回 `list_executions` 的 `cursor`，并省略 `offset`。新启动的任务不会挤动游标位置。服务重启后请从第一页重新读取。

## 脚本日志增量读取

轻量地址用 `get_execution`、`wait_execution` 查询状态。`run_script` 传 `wait:true` 时也可返回结果或错误。这三种调用默认省略日志，要取日志传 `includeLogs:true`。

```json
{"name":"get_execution","arguments":{"executionId":"运行时返回的 ID","includeLogs":true,"logLimit":30,"maxLogChars":8192}}
```

下一次将 `nextAfterLogId` 作为 `afterLogId` 传入同一个任务。有 `hasMoreLogs=true` 时还可续读当前保留的日志。`oldestLogId` 为当前最早保留的日志编号，`truncatedLogRows` 标记正文被截短的日志。任务日志页默认最多 30 条和总计 8,192 个 UTF-16 码元，显式上限为 300 条和 65,536 个码元。

全局日志 `read_apk_logs` 使用 `afterId`、`limit` 和 `maxChars`，把响应的 `nextAfterId` 用作下次的 `afterId`。轻量地址默认最多 30 条和总计 8,192 个 UTF-16 码元。老地址 `/mcp` 未使用新参数时保留原日志行为。

## 在轻量连接中写代码

dev-1849 起可直接发现 `skills_list`、`skill_read` 和工作区暂存入口。用 `skill_read {"source":"builtin","name":"aijs-code-edit"}` 读取小样例。工程代码先 `workspace_open`，再 `workspace_read`。调用 `workspace_edit_file` 时分别用 `expectedStagedRevision`、`expectedFileRevision` 传回暂存版本、文件版本。审阅 `workspace_diff` 后用 `workspace_request_apply` 确认应用。

例如在第 2 行前插入代码，传 `mode=insert_before_line`、`startLine=2` 和 `writeText`。已有唯一标记时也可用 `insert_after_match` 和 `matchText`。直接写原文件用 `file_edit_text` 的 `edits` 数组，先读 `file_read_text` 的编码和版本。插入行号从 1 开始，读取分页起点从 0 开始。

## 读取大文本

- 调用 `learn_aijspro_skill` 取 MCP 说明目录。传 `{"section":"截屏"}` 这类参数只读相关章节。
- 三引擎 API 用 `search_api_docs` 定位，再用 `read_api_doc` 按 `id` 与 `indexSha256` 读取。可传 `section` 或用 `nextOffset` 续读。轻量地址默认 `maxChars=4000`、`includeExamples=false`，需要完整页的示例时可显式传 `includeExamples:true`。
- `read_script` 和 `read_sample` 的轻量地址默认每页 8,192 字节。按返回的 `nextOffset` 续读或显式调整 `maxBytes`。
- APK 后台任务先用 `apk_job_status` 等到终态，再用 `apk_job_result` 传入 `jobId`。轻量地址默认每页最多 8,192 个 UTF-16 码元。正文在 `structuredContent.data.content`，`hasMore=true` 时把 `nextOffset` 传作下一页的 `offset`。完整结果可用 `apk_job_export` 落盘。
- `apk_read_text` 和 `file_read_text` 在轻量地址默认每页最多 8,192 个 Unicode 码点，正文在 `structuredContent.data.text`。APK 用 `nextOffset` 续读，普通文本按返回的 `nextActions` 续读。以上三个工具都可显式传 `maxChars`。

轻量地址对原本有长正文镜像的结果保留一份完整的 `structuredContent`，并在 `content[0].text` 给简短摘要。只支持读取文本兼容字段的客户端可继续用 `/mcp`。

## 编辑已有文件

file_edit_text、file_write_bytes 对已存在的目标保留原路径，版本校验与写入锁使用同一最终路径。新产出仍按默认项目归置，organize:false 可显式关闭。成功返回 resolvedPath；版本冲突或写入错误在 error.details 中给 requestedPath、resolvedPath、organized、targetVersion，不会改成写入另一份同名文档。

## 终端短等候

```json
{"command":"printf 'ready\\n'","waitMillis":1000}
```

`terminal_exec` 的 `waitMillis` 默认 0，范围 0 到 10,000 毫秒。短等候到有输出、进程终止或时间到后返回。按 `nextOffset` 调用 `terminal_read` 继续读取。轻量地址默认每页 8,192 个 UTF-16 码元，可显式指定 `maxChars`，完整地址默认每页 16,384 个码元。用 `processActive`、`hasMore`、`status` 与 `exitCode` 确认任务结果。

文件形态组件的五个 MCP 工具与批量找色 API 见 [API_REFERENCE.md](API_REFERENCE.md)。
