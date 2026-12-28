# AI.js Pro 大文件传输

从 dev-1824 起，[连接手机](MCP连接指南.md)后就能请 AI 传文件，无需下载电脑端助手或安装 Python。

> 把电脑上的 `C:\libs\libdemo.so` 上传到手机操作目录的 `libdemo.so`。同名文件不要覆盖，传完核对大小和 SHA-256。

电脑上的 AI 客户端需要能读写本地文件，并能用系统 curl 或本地 HTTP 接口直连手机。只有 MCP 工具调用权限时，手机无法自行读取电脑文件。手机的 `terminal_exec` 也无法访问电脑路径。文件正文只在两端之间传输，禁止把二进制、Base64 或十六进制正文输出到终端或对话。

## 找到内置指南和传输地址

升级后重新连接并刷新工具列表。`/mcp/core` 和 `/mcp` 的 `initialize` 响应都在 `instructions` 中提示调用 `file_transfer_guide {}`。上传用 `file_upload`，下载用 `file_download`，查进度、提交或取消用 `file_resume`。手机相对路径以当前 MCP 操作目录为根，父目录需已存在。

创建会话或查询进度后，将返回的 `structuredContent.data` 对象赋给 `$data`，活动会话直接返回同源 `streamUrl`。只能使用与当前 MCP 同源的地址，不跟随重定向。字段还有 `transferId`、`streamPath`、`offset`、`size` 和 `sha256`。下面用 PowerShell 举例。把示例地址换成实际 MCP 地址，每个会话单独生成 `$url`。

```powershell
$mcp = [uri]'http://192.168.10.4:8765/mcp/core'
if ($data.transferId -cnotmatch '^[0-9a-f]{64}$' -or
    $data.streamPath -cne "/mcp/transfer/$($data.transferId)/content") { throw '请核对传输会话' }
$url = $mcp.GetLeftPart([System.UriPartial]::Authority) + $data.streamPath
```

只保留当前连接的协议、主机和端口，再接相对路径 `/mcp/transfer/<id>/content`。不要额外拼接 `/mcp/core` 或 `/mcp`，不要跟随重定向。手机默认使用明文 HTTP，请在可信网络临时开启，用完关闭，勿公开会话 ID 或传输地址。

## 上传到手机

先在电脑上取得源文件的字节数和整文件摘要。

```powershell
$src = 'C:\libs\libdemo.so'
(Get-Item -LiteralPath $src).Length
(Get-FileHash -LiteralPath $src -Algorithm SHA256).Hash.ToLowerInvariant()
```

调用 `file_upload`，传手机端 `path`、数字 `size` 和十六进制 `sha256`。新建文件默认 `targetVersion="missing"`。只在已授权覆盖时传入 `file_stat` 返回的旧 `targetVersion`。

用会话的 `offset` 决定从哪里开始上传。若 `offset == size`，直接进入提交步骤，空文件也一样。

```powershell
if ($data.offset -lt $data.size) {
    if ($data.offset -eq 0) {
        curl.exe -q --globoff -fSs --noproxy '*' -H 'Expect:' -T "$src" "$url"
    } else {
        curl.exe -q --globoff -fSs --noproxy '*' -H 'Expect:' -C $data.offset -T "$src" "$url"
    }
    if ($LASTEXITCODE -ne 0) { throw '上传中断，请查询进度后续传' }
}
```

中断或收到 `OFFSET_MISMATCH` 时，调用 `file_resume {"transferId":"<id>","action":"status"}`，用手机最新确认的字节数续传。上传的 `-C` 必须用数字。保持源文件不变。

**PUT 成功后仍须调用 `file_resume {"transferId":"<id>","action":"finish"}`。** 手机核对整文件摘要和目标旧版本，提交成功后返回 `complete=true`。

## 下载到电脑

调用 `file_download {"path":"libdemo.so"}`。可用 `targetVersion` 指定源文件摘要，重试同一请求时可复用 `requestId`。用本次响应生成 `$url`，给每个会话单独分配一个同目录临时文件。

```powershell
$dst = 'C:\libs\downloaded.so'
$part = "$dst.$($data.transferId).part"
if (Test-Path -LiteralPath $dst) { throw '目标已存在，请换一个文件名' }
if (!(Test-Path -LiteralPath $part) -or (Get-Item -LiteralPath $part).Length -lt $data.size) {
    curl.exe -q --globoff -fSs --noproxy '*' -C - -o "$part" "$url"
    if ($LASTEXITCODE -ne 0) { throw '下载中断，请保留临时文件' }
}
```

中断后用原会话和同一个临时文件重试。`-C -` 按本地文件长度续传，下载进度以本地落盘字节数为准。临时文件已达到 `size` 时跳过 GET，直接在电脑上校验。

```powershell
if ((Get-Item -LiteralPath $part).Length -ne $data.size -or
    (Get-FileHash -LiteralPath $part -Algorithm SHA256).Hash -ne $data.sha256) {
    throw '大小或 SHA-256 不符，停止提交'
}
```

校验通过后调用 `file_resume {"transferId":"<id>","action":"finish"}`。手机复核源文件未变，返回 `complete=true` 后再执行 `[System.IO.File]::Move($part, $dst)`，同名目标已存在时会保留临时文件。只向用户报告结果、大小和摘要。

## 取消和兼容旧版

- 放弃未完成会话用 `file_resume {"transferId":"<id>","action":"cancel"}`。会话闲置 24 小时后过期。源文件变化、目标版本冲突或摘要不符时，停止提交，核对文件后再重新发起。
- dev-1823 起仍可选用 [tools/mcp_transfer.py](../../tools/mcp_transfer.py)（Python 3.9+，仅标准库）。在仓库根目录执行以下命令，中断后保留进度和临时文件，重跑原命令续传。仅在明确允许覆盖时加 `--overwrite`。可用 `--stop-after 8388608` 测试暂停，或在原命令末尾加 `--cancel` 取消。

```powershell
python tools/mcp_transfer.py --url http://192.168.10.4:8765/mcp/core upload "C:\libs\libdemo.so" "libdemo.so"
python tools/mcp_transfer.py --url http://192.168.10.4:8765/mcp/core download "libdemo.so" "C:\libs\downloaded.so"
```

自建客户端可继续使用同源分块接口 `endpoint`。每块最多 `chunkSize`（1 MiB）。`PUT {endpoint}?offset=N` 发送原始字节，带 `Content-Type: application/octet-stream`、`Content-Length` 和 `X-Chunk-SHA256`，按应答偏移继续。`GET {endpoint}?offset=N&length=K` 按剩余长度取块，核对长度和 `X-Chunk-SHA256` 后再写盘。整文件校验和 `finish` 步骤同上。
