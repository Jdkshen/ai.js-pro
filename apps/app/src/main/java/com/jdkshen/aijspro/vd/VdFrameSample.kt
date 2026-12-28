package com.jdkshen.aijspro.vd

import com.google.gson.JsonObject
import com.stardust.autojs.runtime.api.ShizukuShell
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
import kotlin.math.round

/** On demand only. Presentation of an app layer and of our preview are separate clocks. */
internal object VdFrameSample {
    private val busy = AtomicBoolean()
    private val display = Regex("""\bdisplayId=(\d+)\b""")
    private val visible = Regex("""^taskId=(\d+): .*\bvisible=true\b.*\btopActivity=ComponentInfo\{([a-zA-Z0-9_.]+)/[a-zA-Z0-9_.$]+\}""")
    private val whitespace = Regex("""\s+""")
    private val state = Regex("""^RequestedLayerState\{(.+)#(\d+) parentId=(\d+)\b""")
    // Reject unknown output formats and arbitrary layer titles before constructing a command.
    private val surface = Regex("""^[0-9a-fA-F]+ SurfaceView\[([a-zA-Z0-9_.]+)/[a-zA-Z0-9_.$]+\]\(BLAST\)$""")
    private val window = Regex("""^VRI-([a-zA-Z0-9_.]+)/[a-zA-Z0-9_.$]+$""")
    private const val TASKS = "am stack list | grep -E '^[[:space:]]*(RootTask |Stack |taskId=)'"
    private const val LAYERS = "dumpsys SurfaceFlinger --list"
    private const val MAX_BYTES = 128 * 1024

    data class Task(val id: Int, val pkg: String)
    data class Layer(val name: String, val type: String)
    data class Sample(val fps: Double, val frames: Int, val spanMs: Long, val p95Ms: Double)

    fun taskFor(tasks: String, id: Int): Task? {
        if (id <= 0) return null
        var onScreen = false
        val tasksHere = mutableSetOf<Task>()
        for (line in tasks.lineSequence().map { it.trim() }) {
            if (line.startsWith("RootTask ") || line.startsWith("Stack ")) {
                onScreen = display.find(line)?.groupValues?.get(1)?.toIntOrNull() == id
            } else if (onScreen && line.startsWith("taskId=") && line.contains("visible=true")) {
                val found = visible.find(line)?.groupValues ?: return null
                tasksHere.add(Task(found[1].toIntOrNull() ?: return null, found[2]))
            }
        }
        return tasksHere.singleOrNull()
    }

    fun layerFor(dump: String, task: Task): Layer? {
        val nodes = mutableMapOf<String, Pair<String, String>>()
        for (line in dump.lineSequence()) {
            val fields = state.find(line.trim())?.groupValues ?: continue
            if (nodes.put(fields[2], fields[1] to fields[3]) != null) return null
        }
        val root = nodes.filterValues { it.first == "Task=" + task.id }.keys.singleOrNull() ?: return null
        val matches = mutableListOf<Layer>()
        for ((id, node) in nodes) {
            val (title, parent) = node
            val type = when (task.pkg) {
                surface.matchEntire(title)?.groupValues?.get(1) -> "SurfaceView"
                window.matchEntire(title)?.groupValues?.get(1) -> "Window"
                else -> continue
            }
            var next = parent
            for (depth in 1..32) {
                if (next == root) {
                    matches.add(Layer("$title#$id", type))
                    break
                }
                next = nodes[next]?.second ?: break
            }
        }
        val surfaces = matches.filter { it.type == "SurfaceView" }
        return surfaces.ifEmpty { matches }.singleOrNull()
    }

    // SurfaceFlinger --latency has a period header, then desired/actual/ready timestamps.
    // Ignore pending fences, never use the physical refresh period as a measured frame rate.
    fun measure(latency: String, now: Long): Sample? {
        val times = mutableListOf<Long>()
        for (line in latency.lineSequence()) {
            val row = line.trim().split(whitespace)
            if (row.size != 3) continue
            val stamp = row[1].toLongOrNull() ?: continue
            if (stamp <= 0 || stamp == Long.MAX_VALUE || now - stamp !in 0L..2_500_000_000L) continue
            if (times.isNotEmpty() && stamp < times.last()) return null
            if (times.lastOrNull() != stamp) times.add(stamp)
        }
        if (times.size < 8 || now - times.last() > 300_000_000L) return null
        val span = times.last() - times.first()
        if (span < 350_000_000L) return null
        val gaps = times.zipWithNext { a, b -> b - a }.sorted()
        val fps = gaps.size * 1e9 / span
        if (fps > 480) return null
        val p95 = gaps[ceil(gaps.size * .95).toInt() - 1]
        return Sample(round(fps * 10) / 10, times.size, span / 1_000_000, round(p95 / 1e5) / 10)
    }

    fun read(id: Int, slot: Int?): JsonObject {
        fun error(code: String, message: String) = JsonObject().apply {
            addProperty("ok", false)
            addProperty("code", code)
            addProperty("error", message)
        }
        fun changed() = error("VD_DISPLAY_CHANGED", "目标屏或前台应用已变更，请刷新后重试")
        fun current() = VdHost.statusForDisplay(id).takeIf {
            it["ok"]?.asBoolean == true && (slot == null || it["slot"]?.asInt == slot)
        }
        if (!busy.compareAndSet(false, true)) return error("VD_FPS_BUSY", "正在检测帧率，请稍后重试")
        try {
            val screen = current() ?: return changed()
            val start = System.nanoTime()
            fun query(cmd: String): String {
                val remaining = 4000 - ((System.nanoTime() - start) / 1_000_000).toInt()
                check(remaining > 0)
                val r = ShizukuShell.execute(cmd, remaining.coerceAtMost(1600), MAX_BYTES)
                check(r.code == 0 && r.error.isBlank() && r.output.toByteArray().size < MAX_BYTES)
                return r.output
            }
            val task = taskFor(query(TASKS), id)
                ?: return error("VD_FPS_TASK", "请在此虚拟屏内显示一个应用后重试")
            val layer = layerFor(query(LAYERS), task)
                ?: return error("VD_FPS_LAYER", "系统未提供可单独核对的应用图层")
            val raw = query("dumpsys SurfaceFlinger --latency '" + layer.name + "'")
            val sample = measure(raw, System.nanoTime())
                ?: return error("VD_FPS_IDLE", "近期有效帧不足，请在画面连续变化时重试")
            if (task != taskFor(query(TASKS), id) || layer != layerFor(query(LAYERS), task) || current() == null) return changed()
            return JsonObject().apply {
                addProperty("ok", true)
                addProperty("op", "vdfps")
                addProperty("slot", screen["slot"].asInt)
                addProperty("displayId", id)
                addProperty("package", task.pkg)
                addProperty("source", layer.type)
                addProperty("appLayerFps", sample.fps)
                addProperty("frameCount", sample.frames)
                addProperty("spanMs", sample.spanMs)
                addProperty("frameIntervalP95Ms", sample.p95Ms)
                VdFloatingPreview.measuredFps(id)?.let { addProperty("previewFps", it) }
            }
        } catch (_: Exception) {
            return error("VD_FPS_UNAVAILABLE", "系统暂未提供帧率数据，请检查服务连接后重试")
        } finally {
            busy.set(false)
        }
    }
}
