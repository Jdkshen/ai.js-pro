package com.jdkshen.aijspro.mcp

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Opt-in, on an idle device with Shizuku already authorized. Pass vdPaths as comma-separated
 * workspace paths to finite test scripts. The listener exists only for this test. The display
 * remains available even if vdStartIfMissing=true created it, for follow-up UI verification.
 */
class VdLoopbackDeviceTest {
    private val options = InstrumentationRegistry.getArguments()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
    private val tools by lazy { McpTools(context) {} }
    private val pending = AtomicReference<JsonObject?>()
    private val server = McpHttpServer(
        "127.0.0.1", 0, UUID.randomUUID().toString(),
        coreHandler = { request ->
            // Other apps can reach loopback. Admit only the exact, single-use local test request.
            val expected = pending.get()
            if (expected != null && request == expected && pending.compareAndSet(expected, null))
                tools.handle(request, McpDiscoveryProfile.CORE)
            else null
        },
        handler = { null }
    )

    private fun rpc(method: String, params: JsonObject): JsonObject {
        val id = UUID.randomUUID().toString()
        val request = ToolkitIo.json("jsonrpc" to "2.0", "id" to id, "method" to method, "params" to params)
        val bytes = request.toString().toByteArray(Charsets.UTF_8)
        val conn = URL("http://127.0.0.1:${server.localPort}/mcp/core")
            .openConnection(Proxy.NO_PROXY) as HttpURLConnection
        check(pending.compareAndSet(null, request))
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 3000
            conn.readTimeout = 45000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json, text/event-stream")
            conn.setRequestProperty("MCP-Protocol-Version", "2025-06-18")
            conn.outputStream.use { it.write(bytes) }
            check(conn.responseCode == 200) { "$method HTTP ${conn.responseCode}" }
            val reply = conn.inputStream.bufferedReader(Charsets.UTF_8).use { JsonParser().parse(it).asJsonObject }
            check(reply["jsonrpc"]?.asString == "2.0" && reply["id"]?.asString == id && !reply.has("error")) {
                "$method RPC error: ${reply["error"].toString().take(280)}"
            }
            return checkNotNull(reply.getAsJsonObject("result"))
        } finally {
            pending.compareAndSet(request, null)
            conn.disconnect()
        }
    }

    private fun call(name: String, vararg args: Pair<String, Any>): JsonObject {
        val result = rpc("tools/call", ToolkitIo.json("name" to name, "arguments" to ToolkitIo.json(*args)))
        val data = result.getAsJsonObject("structuredContent")
        check(data != null && result["isError"]?.asBoolean != true) {
            "$name failed: " + (data ?: result).toString().take(480)
        }
        return data
    }

    private fun status() = call("vd_control", "op" to "vdstatus")

    @Test fun scriptsOverCoreHttp() {
        val raw = options.getString("vdPaths").orEmpty()
        assumeTrue(raw.isNotBlank())
        val paths = raw.split(',').map { it.trim() }
        require(paths.none { it.isEmpty() })
        check(!McpService.running) { "Close the normal MCP service before this isolated test" }
        val deadline = SystemClock.elapsedRealtime() + 8000
        while (!rikka.shizuku.Shizuku.pingBinder() && SystemClock.elapsedRealtime() < deadline)
            SystemClock.sleep(80)
        check(rikka.shizuku.Shizuku.pingBinder()) { "Shizuku unavailable" }
        try {
            server.start()
            val hello = rpc("initialize", ToolkitIo.json("protocolVersion" to "2025-06-18",
                "clientInfo" to ToolkitIo.json("name" to "vd-loopback-test", "version" to "1"),
                "capabilities" to JsonObject()))
            check(hello.getAsJsonObject("toolFilter")["profile"].asString == "core")
            var screen = status()
            if (screen["displayId"]?.asInt == -1 && options.getString("vdStartIfMissing") == "true") {
                check(call("vd_control", "op" to "vdstart")["ok"].asBoolean)
                screen = status()
            }
            val floating = screen["floating"].asBoolean
            val collapsed = screen["collapsed"].asBoolean
            val previewOnly = screen["previewOnly"].asBoolean
            check(!collapsed || (floating && previewOnly))
            check(floating || !previewOnly)
            val display = screen["displayId"]?.asInt ?: -1
            check(display > 0 && screen["ok"].asBoolean) { "Requires an active display: ${screen.toString().take(280)}" }
            Log.i(TAG, "POST /mcp/core display=$display scripts=${paths.size}")
            val ids = mutableSetOf<String>()
            for (path in paths) {
                val start = call("vd_control", "op" to "vdscript", "displayId" to display, "path" to path)
                val id = start["executionId"].asString
                val engine = start["engine"].asString
                check(start["ok"].asBoolean && start["status"].asString in setOf("STARTED", "ATTACHED", "COMPLETED"))
                check(start["displayId"].asInt == display && id.isNotBlank() && ids.add(id))
                val done = call("wait_execution", "executionId" to id, "timeoutSeconds" to 30)
                val record = call("get_execution", "executionId" to id, "includeLogs" to true,
                    "logLimit" to 64, "maxLogChars" to 8192)
                for (reply in listOf(done, record)) {
                    check(reply["executionId"].asString == id && reply["displayId"].asInt == display &&
                        reply["runId"] == start["runId"] && reply["engine"].asString == engine)
                    check(reply["status"].asString == "SUCCEEDED" && reply["timedOut"]?.asBoolean != true) {
                        "$engine $id ${reply["status"]} ${reply["error"].toString().take(450)}"
                    }
                }
                val logs = checkNotNull(record.getAsJsonArray("logs"))
                val lines = logs.map { row ->
                    val obj = row.asJsonObject
                    (obj["content"] ?: obj["text"])?.asString.orEmpty()
                }
                val marker = options.getString("vdLogMarker").orEmpty()
                if (marker.isNotBlank()) {
                    val line = checkNotNull(lines.firstOrNull { it.contains(marker) }) {
                        "$engine missing expected log marker (${logs.size()} rows)"
                    }
                    Log.i(TAG, "$engine ${line.take(700)}")
                }
                check(status()["displayId"].asInt == display)
                Log.i(TAG, "$engine executionId=$id display=$display SUCCEEDED logs=${logs.size()}")
            }
        } finally {
            server.stop()
            tools.stopRuns()
            check(server.localPort == -1 && !server.acceptLoopAlive && !McpService.running)
            Log.i(TAG, "Loopback stopped. MCP service off.")
        }
    }

    private companion object { const val TAG = "VdLoopbackQA" }
}
