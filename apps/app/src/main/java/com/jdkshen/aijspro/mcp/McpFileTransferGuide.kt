package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject

/** Static local command templates only. No shell, local path, URL or credentials come from arguments. */
internal object McpFileTransferGuide {
    const val HINT = "电脑与手机传大文件先调用 file_transfer_guide({})。本地 curl 直传，免装助手。file_upload/file_download 建会话，file_resume 收尾。文件内容不进对话。"
    private val platforms = listOf("generic", "powershell", "posix")

    fun schema() = ToolkitIo.json(
        "type" to "object", "additionalProperties" to false,
        "properties" to ToolkitIo.json("platform" to ToolkitIo.json(
            "type" to "string", "enum" to platforms, "default" to "generic"
        ))
    )

    fun read(args: JsonObject): JsonObject {
        require(args.keySet().all { it == "platform" }) { "仅接受 platform，勿传本地路径或文件内容" }
        val raw = args["platform"]
        require(raw == null || raw.isJsonPrimitive && raw.asJsonPrimitive.isString && raw.asString in platforms) {
            "platform 必须为 generic、powershell 或 posix"
        }
        val platform = raw?.asString ?: "generic"
        val curl = if (platform == "powershell") "curl.exe" else "curl"
        val check = when (platform) {
            "powershell" -> "(Get-Item -LiteralPath \$FILE).Length; (Get-FileHash -LiteralPath \$FILE -Algorithm SHA256).Hash.ToLowerInvariant()"
            "posix" -> "wc -c < \"\$FILE\"; sha256sum < \"\$FILE\" || shasum -a 256 < \"\$FILE\""
            else -> "PowerShell 用 Get-Item、Get-FileHash，POSIX 用 wc -c、sha256sum 或 shasum -a 256。"
        }
        return ToolkitIo.json(
            "platform" to platform,
            "local" to "需获准使用电脑文件和本地终端。PowerShell 用 curl.exe。path 只填手机路径，勿传电脑路径、文件内容或 Base64。",
            "url" to "\$URL 仅用 MCP 同源 streamUrl，或以 <scheme>://<host>:<port>（去掉 /mcp 或 /mcp/core）拼接 streamPath。沿用所需认证，不跟随重定向或输出凭据。",
            "sizeAndSha256" to check,
            "upload" to ToolkitIo.json(
                "start" to "\$FILE 为本地源文件绝对路径。先算 size 和 sha256，再调 file_upload({path,size,sha256})。",
                "put" to "$curl -q --globoff -fSs --noproxy '*' -H 'Expect:' -T \"\$FILE\" \"\$URL\"",
                "resume" to "首次也看 offset。中断后用 file_resume({transferId}) 重查。0<offset<size 时在 -T 前加 -C 数字偏移，offset=size 跳过 PUT。"
            ),
            "download" to ToolkitIo.json(
                "start" to "file_download({path}) 后将 \$FILE 设为本会话独有的绝对路径 <目标>.<transferId>.part。",
                "get" to "$curl -q --globoff -fSs --noproxy '*' -C - -o \"\$FILE\" \"\$URL\"",
                "verify" to "中断重跑，已有完整长度则跳过 GET。本地核对 size、sha256 均相符才可 finish，成功后改名，勿覆盖。"
            ),
            "finish" to "双向都须调用 file_resume({transferId,action:'finish'})，确认 complete=true。校验失败用 action:'cancel' 后新建会话重传。"
        )
    }

    /** Text-only clients need the stream metadata even when the device path is very long. */
    fun statusText(data: JsonObject): String = JsonObject().apply {
        for (key in listOf("transferId", "direction", "state", "complete", "size", "sha256", "offset", "streamPath", "streamUrl")) {
            data[key]?.let { add(key, it) }
        }
    }.toString()
}
