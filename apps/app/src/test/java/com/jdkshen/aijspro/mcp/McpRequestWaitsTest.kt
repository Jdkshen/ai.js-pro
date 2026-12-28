package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P0-02 T2：mayBlock 分类表。
 *
 * 7 个漏网的同步长调用（timeout 最长 1800s / 600000ms）必须走 2 槽 wait 池；
 * 既有 always + 参数规则（8 项判定）保持不变；background 缺省（默认 true）的后台 job
 * 和普通调用不得被「只要带 timeout 就全路由」误伤。
 */
class McpRequestWaitsTest {
    private data class Call(val label: String, val name: String, val args: String)

    private fun request(call: Call): JsonObject = JsonParser().parse(
        """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"${call.name}","arguments":${call.args}}}"""
    ).asJsonObject

    private fun mayBlock(call: Call): Boolean = McpRequestWaits.mayBlock(request(call))

    private fun assertWaits(calls: List<Call>) {
        for (call in calls) assertTrue("${call.label} 应走 WAIT-SLOT（2 槽 wait 池）", mayBlock(call))
    }

    private fun assertOrdinary(calls: List<Call>) {
        for (call in calls) assertFalse("${call.label} 不应占 WAIT-SLOT", mayBlock(call))
    }

    /** 草稿列出的 7 个 payload（viewhost_control 额外给一个 schema 合法的 action）+ 同族同类补全。 */
    @Test fun blockingToolkitAndSessionCallsRouteToWaitPool() {
        assertWaits(listOf(
            Call("apk_decompile_class background=false timeoutSeconds=1800", "apk_decompile_class",
                """{"background":false,"timeoutSeconds":1800,"path":"a.apk"}"""),
            Call("apk_decode_project background=false timeoutSeconds=1800", "apk_decode_project",
                """{"background":false,"timeoutSeconds":1800,"path":"a.apk"}"""),
            Call("native_decompile background=false timeoutSeconds=600", "native_decompile",
                """{"background":false,"timeoutSeconds":600,"path":"a.so"}"""),
            Call("native_session_query timeoutSeconds=600", "native_session_query",
                """{"sessionId":"s","command":"pdg @ main","timeoutSeconds":600}"""),
            Call("native_resident_command timeoutMillis=600000", "native_resident_command",
                """{"sessionId":"s","command":"pd","timeoutMillis":600000}"""),
            Call("frida_eval background=false durationMs=10000", "frida_eval",
                """{"background":false,"endpoint":"127.0.0.1:27042","pid":123,"script":"1","durationMs":10000}"""),
            Call("viewhost_control timeoutSeconds=30 (draft payload)", "viewhost_control",
                """{"action":"wait","sessionId":"s","timeoutSeconds":30}"""),
            Call("viewhost_control query timeoutSeconds=30 (valid action)", "viewhost_control",
                """{"action":"query","sessionId":"s","targetId":"t","timeoutSeconds":30}""")
        ))
        assertWaits(listOf(
            Call("native_resident_batch timeoutMillis=600000", "native_resident_batch",
                """{"sessionId":"s","commands":["pd"],"timeoutMillis":600000}"""),
            Call("apk_decompile_method background=false", "apk_decompile_method",
                """{"background":false,"timeoutSeconds":600,"path":"a.apk"}""")
        ))
    }

    @Test fun testRunDefaultsToWaitingButCanSubmitAsynchronously() {
        for (name in listOf("run_test", "runTest")) {
            assertWaits(listOf(Call("default", name, """{"source":"1"}"""),
                Call("explicit", name, """{"source":"1","wait":true}""")))
            assertOrdinary(listOf(Call("async", name, """{"code":"1","wait":false}""")))
        }
    }

    /** 既有 always / 参数规则的 8 项判定逐项固化（含反例）。 */
    @Test fun existingWaitSlotClassificationsStayUnchanged() {
        assertWaits(listOf(
            Call("wait_execution timeoutSeconds=600", "wait_execution",
                """{"executionId":"mcp-x-1","timeoutSeconds":600}"""),
            Call("run_script wait=true timeoutSeconds=600", "run_script",
                """{"source":"1","wait":true,"timeoutSeconds":600}"""),
            Call("terminal_exec waitMillis=10000", "terminal_exec",
                """{"command":"sleep 9","waitMillis":10000}"""),
            Call("terminal_read waitMillis=10000", "terminal_read",
                """{"jobId":"j","waitMillis":10000}"""),
            Call("apk_job_status waitMillis=10000", "apk_job_status",
                """{"jobId":"j","waitMillis":10000}"""),
            Call("ui_wait", "ui_wait", """{"text":"x","timeout":5}"""),
            Call("call_engine_api timeoutSeconds=600", "call_engine_api",
                """{"engine":"quickjs","name":"x","timeoutSeconds":600}"""),
            Call("list_engine_api (always)", "list_engine_api", """{"engine":"quickjs"}"""),
            Call("probe_engine_api (always)", "probe_engine_api", """{"engine":"quickjs"}"""),
            Call("engine_api_diff (always)", "engine_api_diff", """{}""")
        ))
        assertOrdinary(listOf(
            Call("run_script wait omitted (defaults false)", "run_script", """{"source":"1"}"""),
            Call("run_script wait=false", "run_script", """{"source":"1","wait":false}"""),
            Call("run_script timeoutSeconds only (no wait)", "run_script",
                """{"source":"1","timeoutSeconds":600}"""),
            Call("terminal_exec waitMillis=0", "terminal_exec",
                """{"command":"echo 1","waitMillis":0}"""),
            Call("terminal_read waitMillis=0", "terminal_read", """{"jobId":"j","waitMillis":0}"""),
            Call("apk_job_status without waitMillis", "apk_job_status", """{"jobId":"j"}""")
        ))
    }

    /**
     * 不要一把全路由：带 timeoutSeconds/timeoutMillis 但默认走后台 job 的调用保持普通 worker。
     * background 缺省 = true → 立刻返回 jobId；若按 timeout 参数一刀切会把 wait 槽打满。
     */
    @Test fun backgroundJobsAndTimeoutBearingCallsStayOffTheWaitPool() {
        assertOrdinary(listOf(
            Call("apk_decode_project background omitted (default true) timeoutSeconds=1800", "apk_decode_project",
                """{"path":"a.apk","timeoutSeconds":1800}"""),
            Call("apk_decompile_class background omitted (default true) timeoutSeconds=1800", "apk_decompile_class",
                """{"path":"a.apk","timeoutSeconds":1800}"""),
            Call("native_decompile background=true timeoutSeconds=600", "native_decompile",
                """{"background":true,"path":"a.so","timeoutSeconds":600}"""),
            Call("frida_eval background omitted (default true) durationMs=10000", "frida_eval",
                """{"endpoint":"127.0.0.1:27042","pid":123,"script":"1","durationMs":10000}"""),
            Call("native_functions timeoutSeconds=120 (background job default)", "native_functions",
                """{"path":"a.so","timeoutSeconds":120}"""),
            Call("native_analysis_status", "native_analysis_status", """{"sessionId":"s"}"""),
            Call("native_session_list", "native_session_list", """{}"""),
            Call("get_status", "get_status", """{}""")
        ))
    }

    /** 只有显式布尔 false 的 background 才算同步；非 tools/call 或残缺参数不得抛异常。 */
    @Test fun malformedOrNonToolCallRequestsAreNeverWaitBlocking() {
        val malformed = listOf(
            """{"jsonrpc":"2.0","id":1,"method":"ping"}""",
            """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""",
            """{"jsonrpc":"2.0","id":1,"method":"tools/call"}""",
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"run_script"}}""",
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"run_script","arguments":"x"}}""",
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":123}}""",
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":[]}"""
        )
        for (raw in malformed) {
            assertFalse(raw, McpRequestWaits.mayBlock(JsonParser().parse(raw).asJsonObject))
        }
        assertOrdinary(listOf(
            Call("background=\"false\" string is not boolean", "apk_decode_project",
                """{"background":"false","path":"a.apk"}"""),
            Call("background=0 number is not boolean", "apk_decode_project",
                """{"background":0,"path":"a.apk"}""")
        ))
    }
}
