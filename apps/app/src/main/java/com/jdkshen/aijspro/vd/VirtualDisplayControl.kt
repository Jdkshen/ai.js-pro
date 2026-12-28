package com.jdkshen.aijspro.vd

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.util.Base64
import com.google.gson.JsonObject
import com.jdkshen.aijspro.mcp.McpVdTool
import com.jdkshen.aijspro.mcp.McpVdTriple
import com.stardust.autojs.runtime.api.ShizukuShell
import com.stardust.autojs.runtime.api.shizuku.InternalAdbBroker
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Phone controls run on their own channel worker, without a running MCP server. */
object VirtualDisplayControl {
    @JvmStatic
    fun handle(context: Context, args: JSONObject): JSONObject {
        val op = args.optString("op")
        if (op == "apps") return apps(context)
        if (op == "appIcon") return appIcon(context, args.optString("packageName"))
        val slot = if (args.has("slot")) args.opt("slot") as? Int else 1
        if (slot == null || slot !in 1..IVdVirtualDisplay.MAX_SCREENS)
            return state(null, false, "VD_INVALID_SLOT")

        val internal = InternalAdbBroker.isSelected(context)
        val externalRunning = !internal && ShizukuShell.isExternalAvailable()
        var local = if (internal) InternalAdbBroker.status(context) else null
        val onDemand = local?.optBoolean("backendOnDemand") == true
        val connectionError = if (internal && onDemand && op in setOf("start", "triple", "gameFps") &&
            local?.optBoolean("active") != true) {
            val error = VdHost.prepareStart()
            local = InternalAdbBroker.status(context)
            error
        } else null
        val running = if (internal) local?.optBoolean("active") == true else externalRunning
        var authorized = running && (internal || ShizukuShell.hasExternalPermission())
        if (op == "authorize" && running && !authorized && !internal) {
            authorized = ShizukuShell.requestPermission(25_000) && ShizukuShell.hasExternalPermission()
        }
        val maintenance = op == "inspectLegacy" || op == "cleanup"
        val reason = when {
            connectionError != null -> connectionError
            authorized -> ""
            onDemand && (op == "status" || maintenance) -> ""
            internal && local?.optBoolean("starting") == true -> "正在启动内置 ADB，连接后请刷新"
            internal -> "请在连接设置中用终端启动内置 ADB，或通过无线调试配对并启动"
            !running -> "请启动外部 Shizuku，或在连接设置中启动内置 ADB"
            else -> "尚未获得授权，请在 Shizuku 中允许 AI.js Pro"
        }
        if (op == "sampleFps") {
            if (!authorized) return JSONObject().put("ok", false).put("error", reason)
            return JSONObject(VdFrameSample.read(args.opt("displayId") as? Int ?: -1, slot).toString())
        }
        if (op == "gameFps") {
            if (!authorized) return JSONObject().put("ok", false).put("error", reason)
            val pkg = args.optString("package")
            val info = entries(context, pkg).firstOrNull()?.activityInfo?.applicationInfo
            if (info == null || !VdGameLimit.eligible(info)) {
                return JSONObject().put("ok", false).put("error", "系统未将此应用识别为可设置帧率的游戏")
            }
            return VdGameLimit.handle(context, info, args.optString("action"))
        }
        if (op == "triple") {
            if (!authorized) return state(null, false, reason)
            return McpVdTriple.fromPhone(context, args)
        }
        if (op == "thumbnail") {
            if (!authorized) return state(null, false, reason)
            return VdThumbnail.read(slot, args.opt("displayId") as? Int ?: -1)
        }
        var snapshot: JsonObject? = null
        val result = if (maintenance && (authorized || onDemand && !running)) {
            withDisplayInventory {
                try {
                    val legacy = VdLegacyServices.handle(args)
                    state(null, false, null).put("legacyServices", legacy)
                } catch (e: Exception) {
                    state(null, false, e.message ?: "旧服务状态无法核验，请刷新")
                }
            }.also { snapshot = it.second }.first
        } else if (!authorized) {
            withDisplayInventory { state(null, false, reason.takeUnless { op == "status" }) }
                .also { snapshot = it.second }.first
        } else {
            // Resolve the component from the current user's actual launcher list. Never accept
            // shell arguments, user IDs or arbitrary explicit Activity names from the channel.
            val component = if (op == "launch") launcher(context, args.optString("packageName")) else null
            // Script callbacks may use the VD provider before onStart/attachment. Do not wait
            // for another process under the lifecycle monitor. Validate the id on both sides.
            val expected = args.opt("displayId") as? Int
            val execute = {
                var currentId: Int? = expected
                runControl(args, component, Process.myUid() / 100000,
                    call = { command ->
                        val response = when (command["op"].asString) {
                            "vdmulti" -> VdHost.withTarget(slot, expected) { McpVdTool.resumeOrLaunch(command) }
                            else -> McpVdTool.call(command)
                        }
                        if (command["op"].asString == "vdstatus" || command["op"].asString == "vdstart")
                            currentId = response["displayId"]?.asInt
                        response
                    },
                    preview = { currentId?.let { id ->
                        VdFloatingPreview.isPreviewActive(id) ||
                            VdPipActivity.previewDisplayId() == id && VdPipActivity.isPreviewActive()
                    } == true },
                    launchScript = { id -> VdScriptLauncher.run(context, args, id) },
                    stopScript = { id, run -> VdScriptTasks.request(id, run) },
                    openFloating = if (VdFloatingPreview.available(context) && !VdPipActivity.isPreviewActive()) {
                        { screen ->
                            val id = screen["displayId"].asInt
                            VdFloatingPreview.open(context.applicationContext, id,
                                screen["width"].asInt, screen["height"].asInt, screen["dpi"].asInt)
                        }
                    } else null)
            }
            if (op == "script") {
                // L-05：脚本启动不能放进 lifecycle 锁（脚本回调会重入 VD provider），
                // 所以返回前在同一把锁里取 inventory 快照，再按槽位行回填 state 字段。
                val reply = execute()
                val inventory = McpVdTool.withDisplayLifecycle { VdHost.listScreens() }
                snapshot = inventory
                alignScriptResultWithInventory(reply, inventory, slot, { id -> previewActive(id) })
                reply
            } else {
                // L-05：execute 与 inventory 同一 lifecycle 临界区（锁可重入），
                // active/displayId 与 screens/systemCheck 必然来自同一时刻。
                withDisplayInventory(execute = execute).also { snapshot = it.second }.first
            }
        }
        if (result.optBoolean("active")) {
            result.put("scripts", JSONArray().apply {
                VdScriptTasks.list(result.optInt("displayId", -1)).forEach { put(it.json()) }
            })
        }
        // The explicit migration check can establish a new connection.
        val connected = if (maintenance && internal) InternalAdbBroker.status(context).optBoolean("active") else running
        val displayId = result.optInt("displayId", -1)
        val floating = VdFloatingPreview.isPreviewActive(displayId)
        val inventory = snapshot ?: McpVdTool.withDisplayLifecycle { VdHost.listScreens() }
        result.put("systemCheck", JSONObject(inventory["systemCheck"].toString()))
        if (inventory.has("screens")) result.put("screens", JSONArray(inventory["screens"].toString()))
        return result.put("slot", slot)
            .put("phone", JSONObject((inventory["phone"] ?: VdHost.phoneGeometry()).toString()))
            .put("refreshRateSupported", Build.VERSION.SDK_INT >= 34)
            .put("backend", if (internal) "internal-adb" else "shizuku")
            .put("backendRunning", connected).put("backendAuthorized", if (internal) connected else authorized)
            .put("backendOnDemand", onDemand)
            .put("idleTimeoutMs", com.stardust.autojs.runtime.api.shizuku.ShellIdleGate.TIMEOUT_MS)
            .put("backendError", inventory["error"]?.asString ?: reason)
            .put("shizukuRunning", externalRunning).put("shizukuAuthorized", !internal && authorized)
            .put("floatingAvailable", VdFloatingPreview.available(context))
            .put("floating", floating)
            .put("collapsed", floating && VdFloatingPreview.isCollapsed(displayId))
    }

    private fun entries(context: Context, pkg: String? = null): List<ResolveInfo> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
        @Suppress("DEPRECATION")
        return context.packageManager.queryIntentActivities(intent, 0).filter {
            val activity = it.activityInfo
            // queryIntentActivities(flag=0) already drops effectively disabled components.
            // Do not check ActivityInfo.enabled here: for an activity-alias that is the manifest
            // default. 欢乐斗地主 8.057.016 ships MainAliasDefault enabled and MainAliasFestival
            // enabled=false, then enables Festival via PackageManager; the enabled Festival alias
            // is returned by the query but would be dropped by the manifest flag (manual app
            // picker showed no match for hlddz on that device).
            activity != null && activity.exported && activity.applicationInfo.enabled &&
                activity.packageName != context.packageName &&
                (activity.permission.isNullOrEmpty() || context.checkSelfPermission(activity.permission) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED)
        }
    }

    private fun apps(context: Context): JSONObject {
        val packages = entries(context).distinctBy { it.activityInfo.packageName }
        val apps = JSONArray()
        val pm = context.packageManager
        // Only resolve each distinct name once per listing, including missing and
        // non-runtime entries. Never cache grant state across a return from Settings.
        val labels = mutableMapOf<String, String>()
        for (info in packages) {
            val pkg = info.activityInfo.packageName
            val label = runCatching { info.loadLabel(pm).toString().trim() }
                .getOrNull().orEmpty().ifBlank { pkg }
            @Suppress("DEPRECATION")
            val details = try {
                pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS)
            } catch (_: PackageManager.NameNotFoundException) {
                continue // Uninstalled while the list was being built.
            } catch (_: SecurityException) {
                continue
            }
            val pending = pendingLabels(details.requestedPermissions.orEmpty(), details.requestedPermissionsFlags,
                Build.VERSION.SDK_INT, info.activityInfo.applicationInfo.targetSdkVersion) { name ->
                labels.getOrPut(name) { permissionLabel(pm, name) }
            }
            // No drawable work during enumeration. A changed launcher alias, APK or
            // theme must also invalidate the corresponding Flutter ImageCache entry.
            val iconKey = "${info.activityInfo.name}:${info.iconResource}:${details.lastUpdateTime}"
            apps.put(JSONObject().put("packageName", pkg).put("label", label)
                .put("iconKey", iconKey)
                .put("game", VdGameLimit.eligible(info.activityInfo.applicationInfo))
                .put("pendingPermissions", JSONArray(pending))
                .put("orientation", orientationName(info.activityInfo.screenOrientation)))
        }
        return JSONObject().put("ok", true).put("apps", apps)
    }

    /** Called only for rows near the viewport on the catalog worker. Match the
     * launcher alias (which can have its own icon), not just the application. */
    private fun appIcon(context: Context, pkg: String): JSONObject {
        val reply = JSONObject().put("ok", false)
        if (pkg.isBlank()) return reply
        try {
            val info = entries(context, pkg).firstOrNull { it.activityInfo.packageName == pkg }
                ?: return reply
            val drawable = info.loadIcon(context.packageManager)?.mutate() ?: return reply
            val edge = 112
            val bitmap = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
            try {
                val width = drawable.intrinsicWidth.coerceAtLeast(1)
                val height = drawable.intrinsicHeight.coerceAtLeast(1)
                val scale = edge.toFloat() / maxOf(width, height)
                val dx = ((edge - width * scale) / 2).toInt()
                val dy = ((edge - height * scale) / 2).toInt()
                drawable.setBounds(dx, dy, edge - dx, edge - dy)
                drawable.draw(Canvas(bitmap))
                val png = ByteArrayOutputStream()
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, png)) return reply
                return reply.put("png", Base64.encodeToString(png.toByteArray(), Base64.NO_WRAP))
                    .put("ok", true)
            } finally {
                bitmap.recycle()
            }
        } catch (_: RuntimeException) {
            return reply // The row may have been uninstalled while it was queued.
        }
    }

    /** Orientation class declared by the launcher activity; unknown stays unspecified. */
    private fun orientationName(screenOrientation: Int): String = when (screenOrientation) {
        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE -> "landscape"
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
        ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
        ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT -> "portrait"
        else -> "unspecified"
    }

    @Suppress("DEPRECATION")
    private fun permissionLabel(pm: PackageManager, name: String): String {
        val info = try {
            pm.getPermissionInfo(name, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return ""
        } catch (_: SecurityException) {
            return ""
        }
        if ((info.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE) != PermissionInfo.PROTECTION_DANGEROUS)
            return ""
        return runCatching { info.loadLabel(pm)?.toString()?.trim() }.getOrNull()
            ?.takeUnless { it.isBlank() || it == name } ?: name.substringAfterLast('.')
    }

    internal fun pendingLabels(names: Array<out String>, flags: IntArray?, sdk: Int, target: Int,
                               label: (String) -> String): List<String> {
        if (target < 23 || flags == null) return emptyList()
        val pending = linkedSetOf<String>()
        for ((index, name) in names.withIndex()) {
            val state = flags.getOrNull(index) ?: continue
            if (state and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0) continue
            if (name == "android.permission.WRITE_EXTERNAL_STORAGE" && sdk >= 30 && target >= 30) continue
            if (name == "android.permission.READ_EXTERNAL_STORAGE" && sdk >= 33 && target >= 33) continue
            if (name == "android.permission.PROCESS_OUTGOING_CALLS" && sdk >= 29 && target >= 29) continue
            label(name).takeIf { it.isNotBlank() }?.let { pending.add(it) }
        }
        return pending.toList()
    }

    @JvmStatic
    fun settingsIntent(context: Context, pkg: String): Intent {
        require(launcher(context, pkg) != null) { "应用已移除或不可启动，请刷新列表" }
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))
    }

    internal fun launcher(context: Context, pkg: String, entry: ComponentName? = null): String? {
        if (pkg.isBlank()) return null
        val activity = entries(context, pkg).firstOrNull {
            it.activityInfo.packageName == pkg && (entry == null || entry == ComponentName(pkg, it.activityInfo.name))
        }?.activityInfo ?: return null
        return ComponentName(pkg, activity.name).flattenToShortString()
    }

    private fun JSONObject.putRates(row: JsonObject?, active: Boolean) {
        put("requestedRefreshRate", if (active) row?.get("requestedRefreshRate")?.asInt ?: 0 else 0)
        remove("previewFps")
        if (active && row?.get("previewTargetFps")?.asInt == IVdVirtualDisplay.GAME_REFRESH_RATE) {
            row["displayId"]?.asInt?.let { id ->
                VdFloatingPreview.measuredFps(id)?.let { put("previewFps", it) }
            }
        }
        put("previewTargetFps", if (active) row?.get("previewTargetFps")?.asInt ?: 0 else 0)
        put("refreshRate", if (active) row?.get("refreshRate")?.asDouble ?: -1 else -1)
    }

    private fun state(status: JsonObject?, preview: Boolean, error: String?): JSONObject {
        val active = status?.get("ok")?.asBoolean == true && (status.get("displayId")?.asInt ?: -1) > 0
        return JSONObject().apply {
            put("ok", error == null)
            if (error != null) put("error", error)
            put("active", active)
            put("previewActive", active && preview)
            put("trustedDisplay", active && status?.get("trustedDisplay")?.asBoolean == true)
            put("focusIsolated", active && status?.get("focusIsolated")?.asBoolean == true)
            putRates(status, active)
            for (key in listOf("displayId", "width", "height", "dpi")) {
                put(key, if (active) status?.get(key)?.asInt ?: -1 else -1)
            }
        }
    }

    /**
     * L-05：在同一 lifecycle 临界区里执行操作并抓取 inventory 快照。
     * [VdHost.listScreens] 与 [McpVdTool.call] 使用同一把 lifecycle 锁（synchronized 可重入），
     * 因此 active/displayId 与 screens/systemCheck 来自同一时刻，中间不会插入别的 VD 变更。
     */
    internal fun <T> withDisplayInventory(
        inventory: () -> JsonObject = { VdHost.listScreens() },
        execute: () -> T,
    ): Pair<T, JsonObject> = McpVdTool.withDisplayLifecycle {
        val result = execute()
        result to inventory()
    }

    private fun previewActive(id: Int): Boolean = id > 0 && (
        VdFloatingPreview.isPreviewActive(id) ||
            VdPipActivity.previewDisplayId() == id && VdPipActivity.isPreviewActive())

    /**
     * L-05：script 的 execute 在锁外跑，after 状态与锁内 inventory 可能跨时刻。
     * 用 inventory 槽位行（与 screens/systemCheck 同一快照）回填 state 字段；若与 execute
     * 声称的状态不一致且原结果成功，则标为“虚拟屏已变化”，不能把旧 active 当真。
     */
    internal fun alignScriptResultWithInventory(
        result: JSONObject,
        inventory: JsonObject,
        slot: Int,
        preview: (Int) -> Boolean,
    ): JSONObject {
        val rows = inventory.getAsJsonArray("screens") ?: return result
        val row = rows.mapNotNull { it as? JsonObject }.firstOrNull { it["slot"]?.asInt == slot } ?: return result
        val active = row["active"]?.asBoolean == true && (row["displayId"]?.asInt ?: -1) > 0
        val id = if (active) row["displayId"].asInt else -1
        val changed = result.optBoolean("active", false) != active || result.optInt("displayId", -1) != id
        result.put("active", active)
        result.putRates(row, active)
        result.put("displayId", id)
        for (key in listOf("width", "height", "dpi")) result.put(key, if (active) row[key]?.asInt ?: -1 else -1)
        result.put("trustedDisplay", active && row["trustedDisplay"]?.asBoolean == true)
        result.put("focusIsolated", active && row["focusIsolated"]?.asBoolean == true)
        result.put("previewActive", active && preview(id))
        if (changed && result.optBoolean("ok")) {
            result.put("ok", false)
            result.put("error", "虚拟屏已变化，请刷新后重试")
        }
        return result
    }

    /** Display mutations share the MCP lifecycle monitor. Script startup checks its target before and after. */
    internal fun runControl(
        args: JSONObject, component: String?, user: Int, call: (JsonObject) -> JsonObject,
        preview: () -> Boolean,
        launchScript: ((Int) -> JSONObject)? = null,
        openFloating: ((JsonObject) -> JsonObject)? = null,
        stopScript: ((Int, String) -> String?)? = null,
    ): JSONObject {
        val slot = if (args.has("slot")) args.opt("slot") as? Int else 1
        if (slot == null || slot !in 1..IVdVirtualDisplay.MAX_SCREENS) return state(null, false, "VD_INVALID_SLOT")
        fun request(operation: String) = JsonObject().apply {
            addProperty("op", operation)
            addProperty("slot", slot)
        }
        fun status() = call(request("vdstatus"))
        fun error(reply: JsonObject) = reply.get("error")?.asString?.takeIf { it.isNotBlank() }
            ?: reply.get("shellError")?.asString?.let { "应用启动失败，" + it.take(240) }
            ?: reply.get("code")?.asString ?: "虚拟屏操作失败，请刷新后重试"
        // A stopped display is a valid state. Don't confuse a missing/broken binder with it.
        fun unavailable(reply: JsonObject) = reply.get("ok")?.asBoolean != true &&
            (reply.has("error") || reply.get("displayId")?.asInt != -1)

        val op = args.optString("op")
        val before = status()
        fun reply(reason: String? = null) = state(before, preview(), reason)
        if (unavailable(before)) return reply(error(before))
        if (op == "status" || op == "authorize") return reply()
        if (op !in setOf("start", "stop", "launch", "preview", "script", "stopScript")) return reply("未知的虚拟屏操作")
        val expected = args.opt("displayId") as? Int
        if (op != "start" && (expected == null || expected <= 0 ||
                before.get("ok")?.asBoolean != true || before.get("displayId")?.asInt != expected)) {
            return reply("虚拟屏已变化，请刷新后重试")
        }
        if (op == "stopScript") {
            val run = args.opt("runId") as? String
            if (run.isNullOrBlank() || stopScript == null) return reply("请选择本屏运行中的脚本")
            val failure = stopScript(requireNotNull(expected), run)
            return reply(failure).put("stopRequested", failure == null)
        }
        if (op == "script") {
            val launch = launchScript ?: return reply("当前版本不支持虚拟屏脚本")
            if (args.optString("path").isBlank()) return reply("请选择脚本")
            val result = launch(requireNotNull(expected))
            val after = status()
            val reason = when {
                !result.optBoolean("ok") -> result.optString("error").ifBlank { "未确认脚本启动" }
                result.optString("status") !in setOf("STARTED", "COMPLETED", "ATTACHED") -> "未确认脚本启动"
                result.has("ui") && result.optBoolean("ui") != (result.optString("status") == "ATTACHED") ->
                    "脚本执行状态不匹配"
                unavailable(after) -> error(after)
                after.get("ok")?.asBoolean != true || after.get("displayId")?.asInt != expected ||
                    result.optInt("displayId", -1) != expected -> "虚拟屏已变化，请刷新后重试"
                else -> null
            }
            return state(after, preview(), reason).apply {
                for (key in listOf("executionId", "engine", "status", "ui")) {
                    if (result.has(key)) put(key, result.get(key))
                }
            }
        }
        val command = when (op) {
            "start" -> request("vdstart").apply {
                if (args.has("refreshRate")) {
                    val rate = args.opt("refreshRate") as? Int
                    if (rate != IVdVirtualDisplay.GAME_REFRESH_RATE) return reply("游戏节能刷新率仅支持 30 Hz")
                    addProperty("refreshRate", rate)
                }
                val keys = listOf("w", "h", "dpi")
                if (keys.any { args.has(it) }) {
                    val dimensions = keys.map { args.opt(it) as? Int ?: return reply("请填写宽度、高度和 DPI") }
                    val (w, h, dpi) = dimensions
                    if (w !in 1..VdSize.MAX_EDGE || h !in 1..VdSize.MAX_EDGE ||
                        w.toLong() * h > VdSize.MAX_PIXELS || dpi !in 1..VdSize.DPI_MAX) return reply("请检查分辨率和 DPI")
                    keys.forEachIndexed { index, key -> addProperty(key, dimensions[index]) }
                }
            }
            "stop" -> request("vdstop")
            "launch" -> {
                if (component == null) return reply("未找到可启动的应用，请重新选择")
                request("vdmulti").apply {
                    addProperty("user", user)
                    addProperty("display", expected)
                    addProperty("component", component)
                    addProperty("action", Intent.ACTION_MAIN)
                }
            }
            else -> {
                val on = args.opt("on") as? Boolean ?: return reply("请选择显示或隐藏小窗")
                request("pip").apply {
                    addProperty("on", on)
                    addProperty("fullscreen", args.opt("enterPip") == false)
                }
            }
        }
        // The phone and MCP reuse one interactive preview. Full-screen still needs an Activity.
        val outcome = if (op == "preview" && command.get("on").asBoolean &&
            !command.get("fullscreen").asBoolean && openFloating != null) {
            openFloating(before)
        } else call(command)
        val after = if (op == "start" && outcome.get("ok")?.asBoolean == true) outcome else status()
        val visible = preview()
        val failure = when {
            outcome.get("ok")?.asBoolean != true -> error(outcome)
            unavailable(after) -> error(after)
            op == "stop" -> if (after.get("ok")?.asBoolean == true) "虚拟屏仍在运行，请刷新确认" else null
            after.get("ok")?.asBoolean != true || op != "start" && after.get("displayId")?.asInt != expected ->
                "虚拟屏已变化，请刷新后重试"
            op == "preview" && visible != args.getBoolean("on") -> "小窗状态已变化，请刷新确认"
            else -> null
        }
        return state(after, visible, failure)
    }
}
