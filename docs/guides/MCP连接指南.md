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
| 查引擎和状态 | `list_engines`、`get_status` |
| 查 API 文档 | `search_api_docs` 搜索后，用结果中的 `id` 和 `indexSha256` 调用 `read_api_doc`。可按章节读取 |
| 找示例 | `list_samples`、`read_sample` |
| 运行与停止脚本 | `run_script`、`list_executions`、`stop_script`；`run_script` 的 path/file 仅支持 `.js` 文件；`stop_script` 的 `STOPPING` 只是已受理，用 `get_execution`/`wait_execution` 确认终态 |
| 查日志 | `read_apk_logs`、`get_mcp_log` |
| 下载编译工具链 | 连接 `/mcp`，使用 `apk_component_install`，按 `jobId` 查任务 |

工具参数以当前服务的 `tools/list` 为准。轻量连接和日志、源码、布局的分段读取见[轻量连接指南](MCP_COMPACT_DISCOVERY.md)。完整使用说明与常见问题见[随 APK 提供的 MCP 指南](../../apps/app/src/main/assets/mcp/AIjs-MCP-Guide.md)。

## 用 MCP 下载编译工具链

连接手机完整地址 `http://<手机 IP>:8765/mcp`。先调用 `apk_component_status {}` 查看已安装版本，再用下表中的 ID 安装需要的组件。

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
