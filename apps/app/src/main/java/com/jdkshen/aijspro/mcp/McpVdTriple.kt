package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.Gson
import com.jdkshen.aijspro.vd.IVdVirtualDisplay
import com.jdkshen.aijspro.vd.VdFloatingPreview
import com.jdkshen.aijspro.vd.VdHost
import com.jdkshen.aijspro.vd.VdPipActivity
import com.jdkshen.aijspro.vd.VdScriptLauncher
import com.jdkshen.aijspro.vd.VdScriptTasks
import com.jdkshen.aijspro.vd.VdSize
import com.stardust.app.GlobalAppContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

/** One batch for both the Flutter screen picker and MCP. Never stop or resize a live display. */
internal object McpVdTriple {
    private val slots = 1..IVdVirtualDisplay.MAX_SCREENS
    private val active = AtomicBoolean()
    private val sizeKeys = setOf("slot", "w", "h", "dpi")
    data class Plan(val mode: String, val path: String?, val sizes: Map<Int, VdSize>, val gameSlots: Set<Int>)

    private fun invalid(reason: String): Nothing = throw McpToolArgException(reason)
    private fun JsonElement?.text() = this?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
    private fun JsonElement?.integer(): Int? = this?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
        ?.asString?.takeIf { it.length in 1..64 }?.let { runCatching { it.toBigDecimal().intValueExact() }.getOrNull() }

    internal fun parse(args: JsonObject): Plan {
        val mode = args["mode"].text()
        if (mode != "show" && mode != "run") invalid("vdtriple 需要 mode=show 或 run")
        val allowed = if (mode == "run") setOf("op", "mode", "path", "sizes") else setOf("op", "mode", "sizes")
        if (!allowed.containsAll(args.keySet())) invalid("vdtriple $mode 仅接受 ${allowed.joinToString()}")
        val path = if (mode == "run") args["path"].text()?.takeIf { it.isNotBlank() && '\u0000' !in it }
            ?: invalid("请指定要在三屏运行的脚本或项目 path") else null
        val sizes = mutableMapOf<Int, VdSize>()
        val gameSlots = mutableSetOf<Int>()
        args["sizes"]?.let { list ->
            if (!list.isJsonArray || list.asJsonArray.size() > slots.last) invalid("sizes 应为最多三项的数组")
            for (item in list.asJsonArray) {
                val row = item.takeIf { it.isJsonObject }?.asJsonObject ?: invalid("sizes 每项需要包含 slot")
                val slot = row["slot"].integer() ?: invalid("slot 必须为整数")
                if (slot !in slots || slot in sizes || slot in gameSlots) invalid("slot 必须为 1～3，且不可重复")
                if (row.has("refreshRate")) {
                    if (row["refreshRate"].integer() != IVdVirtualDisplay.GAME_REFRESH_RATE)
                        invalid("refreshRate 只支持整数 30")
                    gameSlots.add(slot)
                    if (row.size() == 2) continue // game profile, automatic phone geometry
                }
                if (row.keySet() - "refreshRate" != sizeKeys || sizeKeys.any { row[it].integer() == null })
                    invalid("自定义尺寸需同时提供 slot、w、h、dpi 四个整数")
                val dim = McpVdPipOptions.parse(row)
                sizes[slot] = VdSize.resolve(dim.width, dim.height, dim.dpi, -1, -1, -1)
            }
        }
        return Plan(mode, path, sizes, gameSlots)
    }

    private fun fail(code: String, reason: String) =
        ToolkitIo.json("ok" to false, "code" to code, "error" to reason)

    fun fromMcp(args: JsonObject, root: File?, run: ((JsonObject) -> JsonObject)?): JsonObject {
        val plan = parse(args)
        plan.path?.let { path ->
            if (root == null || run == null) invalid("请从 MCP 任务会话选择操作目录中的脚本")
            val file = McpVdScript.scriptFile(root, path)
            McpVdScript.ensureContained(if (file.isDirectory) file else root, ManualViewHost.resolve(file))
        }
        return submit(plan, null) { id ->
            // Reuse the normal session, path checks, execution IDs, launch and stop receipts.
            checkNotNull(run)(ToolkitIo.json("op" to "vdscript", "path" to plan.path, "displayId" to id))
        }
    }

    fun fromPhone(context: android.content.Context, request: JSONObject): JSONObject {
        val args = Gson().fromJson(request.toString(), JsonObject::class.java)
        val ids = args.remove("expected")?.takeIf { it.isJsonArray }?.asJsonArray?.map {
            it.integer()?.takeIf { id -> id == -1 || id > 0 } ?: invalid("请刷新三屏状态")
        } ?: invalid("缺少三屏状态")
        val plan = parse(args)
        plan.path?.let { path ->
            require(File(path).isAbsolute) { "请选择本地脚本或项目" }
            ManualViewHost.resolve(File(path))
        }
        val result = submit(plan, ids) { id ->
            val launch = VdScriptLauncher.run(context, request, id)
            // Phone-side executionId is the engine runId, not an MCP session handle.
            Gson().fromJson(launch.toString(), JsonObject::class.java).apply {
                remove("executionId")?.let { add("runId", it) }
            }
        }
        return JSONObject(result.toString())
    }

    private fun submit(plan: Plan, expected: List<Int>?, launch: (Int) -> JsonObject): JsonObject {
        if (!active.compareAndSet(false, true)) return fail("VD_TRIPLE_BUSY", "已有三屏操作正在进行")
        try {
            if (!VdFloatingPreview.available(GlobalAppContext.get()))
                return fail("VD_OVERLAY_PERMISSION_REQUIRED", "请先开启悬浮窗权限或回到虚拟屏页面")
            if (VdPipActivity.previewDisplayId() != null)
                return fail("VD_SYSTEM_PIP_ACTIVE", "请先关闭系统画中画，再打开三窗")
            // A single connection attempt serves all slots, including a cold start.
            VdHost.prepareStart()?.let { return fail(it.substringBefore('：'), it) }
            return execute(plan, expected, ::invoke, { VdScriptTasks.list(it).isNotEmpty() }, launch)
        } finally {
            active.set(false)
        }
    }

    // A slot that was empty when the user chose a script may now belong to another request.
    // Keep that last check and creation under the same lock as normal start/stop calls.
    private fun invoke(args: JsonObject): JsonObject {
        if (args["op"].asString != "vdstart") return McpVdTool.call(args)
        return McpVdTool.withDisplayLifecycle {
            val current = McpVdTool.call(ToolkitIo.json("op" to "vdstatus", "slot" to args["slot"]))
            if (current.has("error")) current
            else if (current["displayId"].integer() != -1) fail("VD_DISPLAY_CHANGED", "该屏已被其他请求启动，请刷新")
            else McpVdTool.call(args)
        }
    }

    private fun JsonObject.liveId() = this["displayId"].integer()?.takeIf { it > 0 }
    private fun JsonObject.geometry() = VdSize.resolve(get("width").asInt, get("height").asInt, get("dpi").asInt, -1,-1,-1)

    internal fun execute(plan: Plan, expected: List<Int>?, call: (JsonObject) -> JsonObject,
                         busy: (Int) -> Boolean, launch: (Int) -> JsonObject): JsonObject {
        val inventory = call(ToolkitIo.json("op" to "vdlist"))
        if (inventory["ok"]?.asBoolean != true) return inventory
        val screens = inventory["screens"]?.takeIf { it.isJsonArray }?.asJsonArray
        if (screens == null || screens.size() != slots.last || screens.any {
                !it.isJsonObject || it.asJsonObject["slot"].integer() !in slots
            }) return fail("VD_INVALID_STATE", "未确认三屏状态，请刷新")
        val before = screens.associate { it.asJsonObject["slot"].asInt to it.asJsonObject }
        if (before.keys != slots.toSet() || before.values.any {
                it["active"]?.asBoolean != (it.liveId() != null) || it.liveId() == null && it["displayId"].integer() != -1
            }) return fail("VD_INVALID_STATE", "未确认三屏状态，请刷新")
        val ids = slots.map { before.getValue(it).liveId() ?: -1 }
        if (expected != null && expected != ids)
            return fail("VD_DISPLAY_CHANGED", "选稿期间虚拟屏已变化，请刷新后重试")
        if (ids.filter { it > 0 }.groupingBy { it }.eachCount().any { it.value > 1 })
            return fail("VD_DISPLAY_CHANGED", "虚拟屏编号重复，请刷新后重试")
        if (plan.gameSlots.isNotEmpty() && inventory["refreshRateSupported"]?.asBoolean != true)
            return fail("VD_REFRESH_RATE_UNSUPPORTED", "游戏节能刷新率需要 Android 14 或更高版本")
        for (slot in plan.gameSlots) {
            val existing = before.getValue(slot)
            if (existing.liveId() != null && existing["requestedRefreshRate"].integer() != IVdVirtualDisplay.GAME_REFRESH_RATE)
                return fail("VD_EXISTS_REFRESH_RATE_MISMATCH", "屏 $slot 已运行，切换刷新率需手动停止后重新创建")
        }
        for ((slot, size) in plan.sizes) {
            val existing = before.getValue(slot)
            if (existing.liveId() != null && existing.geometry() != size)
                return fail("VD_EXISTS_SIZE_MISMATCH", "屏 $slot 已运行，尺寸不同。请保留原尺寸，或手动停止该屏后重试")
        }

        val rows = JsonArray()
        val seen = mutableSetOf<Int>()
        for (slot in slots) {
            val row = ToolkitIo.json("slot" to slot, "ok" to false)
            rows.add(row)
            fun reject(code: String, message: String) {
                row.addProperty("code", code)
                row.addProperty("error", message.take(280))
            }
            fun rejected(result: JsonObject, code: String, message: String): Boolean {
                if (result["ok"]?.asBoolean == true) return false
                reject(result["code"].text() ?: code, result["error"].text() ?: message)
                return true
            }
            try {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val prior = before.getValue(slot)
                val screen = if (prior.liveId() != null) prior else call(ToolkitIo.json(
                    "op" to "vdstart", "slot" to slot
                ).apply {
                    if (slot in plan.gameSlots) addProperty("refreshRate", IVdVirtualDisplay.GAME_REFRESH_RATE)
                    plan.sizes[slot]?.let { size ->
                        addProperty("w", size.width)
                        addProperty("h", size.height)
                        addProperty("dpi", size.dpi)
                    }
                })
                if (screen !== prior && rejected(screen, "VD_START_FAILED", "虚拟屏未启动")) continue
                val id = screen.liveId()
                if (id == null || screen["slot"].integer() != slot || !seen.add(id)) {
                    reject("VD_DISPLAY_CHANGED", "屏号已变化，请刷新")
                    continue
                }
                for (key in listOf("displayId","width","height","dpi","refreshRate","requestedRefreshRate","previewTargetFps"))
                    screen[key]?.let { row.add(key, it) }
                if (plan.mode == "run" && (busy(id) || McpVdScriptGate.busy(id))) {
                    reject("VD_SCRIPT_BUSY", "已有脚本运行，已跳过")
                    continue
                }
                val tile = call(ToolkitIo.json("op" to "vdfloat", "slot" to slot, "displayId" to id, "mode" to "tile"))
                if (rejected(tile, "VD_FLOAT_FAILED", "小窗未显示")) continue
                if (tile.liveId() != id || tile["tiled"]?.asBoolean != true) {
                    reject("VD_DISPLAY_CHANGED", "未确认本屏小窗")
                    continue
                }
                row.addProperty("tiled", true)
                if (plan.mode == "run") {
                    // The last busy check, the live-screen check and the reservation share the
                    // display lifecycle lock with vdscript admission. Either the other script has
                    // already submitted (busy is true) or its admission sees this reservation.
                    val reserved = McpVdTool.withDisplayLifecycle {
                        val live = call(ToolkitIo.json("op" to "vdstatus", "slot" to slot))
                        when {
                            live["ok"]?.asBoolean != true || live.liveId() != id -> {
                                reject("VD_DISPLAY_CHANGED", "该屏已被其他请求启动，请刷新")
                                null
                            }
                            busy(id) || McpVdScriptGate.busy(id) -> {
                                reject("VD_SCRIPT_BUSY", "已有脚本运行，已跳过")
                                null
                            }
                            else -> McpVdScriptGate.reserve(id) ?: run {
                                reject("VD_SCRIPT_BUSY", "已有脚本正在启动，已跳过")
                                null
                            }
                        }
                    }
                    if (reserved == null) continue
                    // Wait for each attach, not for script exit. The three UI loops are independent.
                    val receipt = try {
                        launch(id)
                    } finally {
                        McpVdTool.withDisplayLifecycle { McpVdScriptGate.release(reserved) }
                    }
                    for (key in listOf("executionId","runId","engine","status","stopRequested","executionStatus"))
                        receipt[key]?.let { row.add(key, it) }
                    if (rejected(receipt, "VD_SCRIPT_LAUNCH_FAILED", "脚本未启动")) continue
                    if (receipt.liveId() != id || receipt["status"].text() !in setOf("ATTACHED","STARTED","COMPLETED")
                        || receipt["runId"].text().isNullOrBlank()) {
                        reject("VD_SCRIPT_UNCONFIRMED", "未确认本屏脚本，请刷新任务")
                        continue
                    }
                }
                row.addProperty("ok", true)
            } catch (e: Exception) {
                if (e is InterruptedException) Thread.currentThread().interrupt()
                reject((e as? ToolkitException)?.code ?: "VD_TRIPLE_FAILED", e.message ?: "三屏操作已中断")
            }
        }
        val count = rows.count { it.asJsonObject["ok"].asBoolean }
        return ToolkitIo.json("op" to "vdtriple", "ok" to (count == slots.last),
            "count" to count, "mode" to plan.mode, "screens" to rows).apply {
            if (count < slots.last) {
                val codes = rows.mapNotNull { it.asJsonObject["code"].text() }.distinct()
                addProperty("code", if (count == 0 && codes.size == 1) codes.first() else "VD_TRIPLE_PARTIAL")
                addProperty("error", "已完成 $count/3 屏，请查看每屏结果")
            }
        }
    }
}
