package com.jdkshen.aijspro.vd

import android.hardware.display.DisplayManager
import android.view.Display
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.stardust.app.GlobalAppContext

/**
 * System names are only a candidate signal. Ownership is backed by ids our own service reported
 * active while the display was listed, so another app's same-name display is never a residual.
 */
internal object VdSystemDisplays {
    data class Screen(val id: Int, val name: String, val width: Int, val height: Int)
    data class Check(val residuals: List<Screen>, val error: String? = null,
                     val presentIds: Set<Int> = emptySet()) {
        val verified get() = error == null
        fun json() = JsonObject().apply {
            addProperty("verified", verified)
            error?.let { addProperty("error", it) }
            add("residuals", JsonArray().also { items ->
                residuals.forEach { screen -> items.add(JsonObject().apply {
                    addProperty("displayId", screen.id)
                    addProperty("name", screen.name)
                    addProperty("width", screen.width)
                    addProperty("height", screen.height)
                }) }
            })
        }

        fun stopError(slot: Int, id: Int): String? = when {
            !verified -> error
            id > 0 && presentIds.contains(id) -> "VD_STOP_UNCONFIRMED：系统仍列出虚拟屏 $id"
            id <= 0 && residuals.any { it.name == name(slot) } ->
                "VD_RESIDUAL_DISPLAYS：系统仍有同名虚拟屏，请检查旧服务"
            else -> null
        }
    }

    private fun name(slot: Int) = if (slot == 1) "vd2" else "vd2-$slot"
    private val names = (1..IVdVirtualDisplay.MAX_SCREENS).map(::name).toSet()

    private const val PREFERENCES = "vd_system_displays"
    private const val OWNED_KEY = "owned_display_ids_v1"
    private val lock = Any()
    private var cachedOwned: Set<Int>? = null

    private fun owned(): Set<Int> = synchronized(lock) {
        cachedOwned?.let { return it }
        val loaded = runCatching {
            GlobalAppContext.get().getSharedPreferences(PREFERENCES, android.content.Context.MODE_PRIVATE)
                .getStringSet(OWNED_KEY, emptySet()).orEmpty()
                .mapNotNull { it.toIntOrNull() }.filter { it > 0 }.toSet()
        }.getOrDefault(emptySet())
        cachedOwned = loaded
        loaded
    }

    /**
     * SEC-05 ownership evidence: a display id counts as ours only after our own service reported
     * it active for the matching slot, and only while Android still lists that id. A same-name
     * display that predates or bypasses that observation is baseline/foreign, not a residual.
     * The evidence survives process restarts through SharedPreferences so legacy cleanup still
     * recognises a genuinely orphaned display after an APK replacement.
     */
    internal fun ownership(current: Set<Int>, active: Map<Int, Int>, system: List<Screen>): Set<Int> {
        // An incomplete system listing must never erase ownership evidence.
        if (system.none { it.id == Display.DEFAULT_DISPLAY }) return current
        val listed = system.filter { it.id > 0 && it.name in names }.associate { it.id to it.name }
        val recorded = active.filter { (slot, id) -> listed[id] == name(slot) }.values
        return (current.filter { it in listed.keys } + recorded).toSet()
    }

    private fun remember(active: Map<Int, Int>, system: List<Screen>): Set<Int> = synchronized(lock) {
        val before = owned()
        val after = ownership(before, active, system)
        if (after == before) return after
        cachedOwned = after
        runCatching {
            GlobalAppContext.get().getSharedPreferences(PREFERENCES, android.content.Context.MODE_PRIVATE)
                .edit().putStringSet(OWNED_KEY, after.map { it.toString() }.toSet()).apply()
        }
        after
    }

    /** @param owned limits residuals to ids our service was seen owning; null keeps all candidates. */
    fun reconcile(active: Map<Int, Int>, system: List<Screen>, owned: Set<Int>? = null): Check {
        if (system.none { it.id == Display.DEFAULT_DISPLAY })
            return Check(emptyList(), "VD_SYSTEM_CHECK_FAILED：未读取到主显示设备")
        val candidates = system.filter { it.id > 0 && it.name in names }
        val missing = active.any { (slot, id) -> candidates.none { it.id == id && it.name == name(slot) } }
        return Check(candidates.filterNot { it.id in active.values }
                .filter { owned == null || it.id in owned }.sortedBy { it.id },
            if (missing) "VD_SYSTEM_CHECK_FAILED：服务与系统屏号不一致，请刷新" else null,
            system.map { it.id }.toSet())
    }

    fun read(active: Map<Int, Int>): Check = try {
        val manager = checkNotNull(GlobalAppContext.get().getSystemService(DisplayManager::class.java))
        val system = manager.displays.filter { it.isValid }.map { display ->
            val mode = if (display.name in names) display.mode else null
            Screen(display.displayId, display.name, mode?.physicalWidth ?: 0, mode?.physicalHeight ?: 0)
        }
        reconcile(active, system, remember(active, system))
    } catch (e: Exception) {
        Check(emptyList(), "VD_SYSTEM_CHECK_FAILED：" + e.javaClass.simpleName)
    }

    /** Wait only for the exact display retired by this operation, never for other live slots. */
    fun confirmRemoval(id: Int, active: Map<Int, Int>): Check {
        var result = read(active)
        if (id <= 0) return result
        val deadline = android.os.SystemClock.elapsedRealtime() + 1000L
        while (result.verified && result.presentIds.contains(id) &&
                android.os.SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(40)
            result = read(active)
        }
        return result
    }
}
