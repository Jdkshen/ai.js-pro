package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * Pure view of a caller-supplied observation; never probes, extracts a CLI or changes PATH.
 * Shape: {backend,checkedAt,source,projectRoot,commands:{name:{available,path,source,status}},
 * embeddedEngines:{nodejs:{available,source}}}. Only JSON booleans establish availability.
 */
internal class ToolkitShellLive(private val live: JsonObject?) {
    val backend: String = live.string("backend")?.takeIf { it == "app" || it == "shizuku" } ?: "unknown"
    private val commands = live.obj("commands")
    private val nodeEngine = live.obj("embeddedEngines").obj("nodejs")
    val embeddedNodeAvailable: Boolean? = nodeEngine.bool("available")

    fun available(name: String): Boolean? =
        if (backend == "unknown") null else commands.obj(name).bool("available")

    fun commandNames(): List<String> = commands?.keySet()?.filter { it.matches(Regex("[a-zA-Z0-9_.+-]{1,64}")) } ?: emptyList()

    fun executable(name: String): String = commands.obj(name).string("path")
        ?.takeIf { available(name) == true && it.isNotBlank() && '\u0000' !in it } ?: name

    fun scriptPath(path: String): String {
        if (path.startsWith('/')) return path
        val root = live.string("projectRoot")?.takeIf { it.startsWith('/') && '\u0000' !in it }
        return if (root == null) path else root.trimEnd('/') + "/" + path
    }

    fun supportsEmbeddedFile(script: String): Boolean = script.endsWith(".js", ignoreCase = true)

    fun metadata(): JsonObject = ToolkitIo.json(
        "backend" to backend,
        "source" to live.string("source"),
        "checkedAt" to live?.get("checkedAt")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber },
        "projectRoot" to live.string("projectRoot"),
        "queryError" to live?.get("queryError")?.deepCopy(),
        "note" to live?.get("note")?.deepCopy(),
        "scope" to "selected-backend-path-cli",
        "executionVerified" to false,
    )

    fun engines(): JsonObject = ToolkitIo.json("nodejs" to ToolkitIo.json(
        "available" to embeddedNodeAvailable,
        "source" to nodeEngine.string("source"),
        "scope" to "embedded-engine",
        "impliesPathCli" to false,
        "executionVerified" to (nodeEngine.bool("executionVerified") == true),
    ))

    fun applyObservation(entry: JsonObject, historicalSource: String?) {
        val name = entry.get("name").asString
        val observation = commands.obj(name)
        val availability = available(name)
        entry.add("historical", if (historicalSource == null) null else ToolkitIo.json(
            "source" to historicalSource,
            "available" to entry.get("available").deepCopy(),
            "status" to entry.get("status").deepCopy(),
            "unsupported" to entry.get("unsupported").deepCopy(),
            "notes" to entry.get("notes").deepCopy(),
            "appliesToCurrentDevice" to false,
        ))
        entry.add("available", ToolkitIo.json("value" to availability).get("value"))
        entry.addProperty("status", when (availability) { true -> "available"; false -> "unavailable"; null -> "unknown" })
        entry.addProperty("backend", backend)
        entry.addProperty("scope", "path-cli")
        entry.add("path", ToolkitIo.json("value" to observation.string("path")).get("value"))
        entry.add("probeSource", ToolkitIo.json("value" to observation.string("source")).get("value"))
        entry.add("observationStatus", ToolkitIo.json("value" to observation.string("status")).get("value"))
        // command -v does not verify BusyBox options. Historical option gaps stay historical.
        val unsupported = observation?.get("unsupported")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.filter { it.isJsonPrimitive && it.asJsonPrimitive.isString } ?: emptyList()
        val currentUnsupported = JsonArray().apply { unsupported.forEach { add(it.deepCopy()) } }
        entry.add("unsupported", currentUnsupported)
        entry.add("unsupportedOptions", currentUnsupported.deepCopy())
        entry.add("notes", JsonArray().apply {
            add("当前值仅对应 $backend 后端；历史记录不代表本机，PATH 定位也不代表选项或运行已验证。")
            if (name == "node") {
                add("内嵌 Node 引擎与 node CLI 独立；CLI argv[2] 才是首个脚本参数，嵌入路线需另行适配。")
            }
        })
    }

    fun nodeAlternative(hint: String, script: String? = null, cliArgs: List<String> = emptyList()): JsonObject {
        val path = script?.let(::scriptPath)
        if (available("node") == true) {
            return ToolkitIo.json(
                "kind" to if (path == null) "shell_template" else "shell",
                "backend" to backend,
                "command" to if (path == null) null else (listOf(executable("node"), path) + cliArgs).joinToString(" ", transform = ::quote),
                "requiresScriptPath" to (path == null),
                "hint" to hint,
                "source" to "selected-backend-cli-observation",
            )
        }
        if (embeddedNodeAvailable == true && path != null && supportsEmbeddedFile(path)) {
            return ToolkitIo.json(
                "kind" to "mcp_tool",
                "tool" to "run_script",
                "args" to ToolkitIo.json("engine" to "nodejs", "file" to path),
                "hint" to hint,
                "requiresAdaptation" to true,
                "cliArgsNotForwarded" to cliArgs.isNotEmpty(),
                "scope" to "embedded-engine",
            )
        }
        return ToolkitIo.json(
            "kind" to "mcp_tool",
            "tool" to "tool_schema",
            "args" to ToolkitIo.json("tool" to "run_script"),
            "hint" to if (path != null && !supportsEmbeddedFile(path)) {
                "$hint；MCP 的 file 入口仅接受 .js（不区分大小写）；.mjs/.cjs/无后缀的 CLI 模块语义不能靠改后缀或临时 .js 暗中替换，需显式适配。"
            } else "$hint；先核对内嵌 Node 引擎，不能据此推断 node CLI 已可用。",
            "requiresAdaptation" to (path != null && !supportsEmbeddedFile(path)),
            "scriptPath" to path,
            "embeddedNodeAvailable" to embeddedNodeAvailable,
            "cliAvailable" to available("node"),
        )
    }

    fun writePlan(script: String): JsonObject {
        val path = scriptPath(script)
        return ToolkitIo.json(
            "kind" to "mcp_tool_template",
            "tool" to "file_edit_text",
            "path" to path,
            "recommended" to false,
            "executable" to false,
            "requiresInput" to listOf("edits[0].writeText"),
            "when" to "file_stat confirms targetVersion=missing; fill the complete script content first",
            "argumentsTemplate" to ToolkitIo.json(
                "path" to path, "targetVersion" to "missing", "encoding" to "utf-8", "organize" to false,
                "edits" to listOf(ToolkitIo.json("mode" to "write_target", "writeText" to "")),
            ),
            "inspectFirst" to ToolkitIo.json("tool" to "file_stat", "args" to ToolkitIo.json("path" to path)),
            "existingFile" to ToolkitIo.json(
                "tool" to "file_read_text", "args" to ToolkitIo.json("path" to path),
                "next" to "Use its actual encoding and targetVersion in file_edit_text; missing is only for creation",
            ),
            "note" to "这是待补脚本正文的创建模板，不会写文件；已有文件先读版本，禁止用 missing 覆盖。",
        )
    }

    private fun quote(value: String): String =
        if (value.isNotEmpty() && value.matches(Regex("[a-zA-Z0-9_./:@%+=,-]+"))) value else "'" + value.replace("'", "'\\''") + "'"
}

private fun JsonObject?.obj(key: String): JsonObject? = this?.get(key)?.takeIf { it.isJsonObject }?.asJsonObject
private fun JsonObject?.string(key: String): String? = this?.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
private fun JsonObject?.bool(key: String): Boolean? = this?.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
