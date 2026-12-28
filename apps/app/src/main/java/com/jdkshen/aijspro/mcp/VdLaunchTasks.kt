package com.jdkshen.aijspro.mcp

/** Only reuse a task whose root component, Android user and display all match.
 * Display IDs are ephemeral. Never cache a task ID or select one by app name alone. */
internal object VdLaunchTasks {
    data class Plan(val reuse: Int? = null, val conflict: Boolean = false, val unavailable: Boolean = false,
                    val visible: Boolean = false)

    private val displayId = Regex("""\bdisplayId=(\d+)\b""")
    private val task = Regex("""^taskId=(\d+):\s+(\S+)\s+.*\buserId=(\d+)\b""")
    private val launchMode = Regex("""\blaunchMode=(\w+)""")

    private fun fullName(name: String): String {
        val pkg = name.substringBefore('/')
        val cls = name.substringAfter('/', "")
        return if (cls.startsWith('.')) "$pkg/$pkg$cls" else name
    }

    data class Placement(val taskId: Int, val display: Int)

    /** A successful am start only means the launch was accepted. For example a
     * permission prompt can take the entire task to another display. Keep an
     * exact user and package boundary, including apps with a splash activity. */
    fun placement(output: String, component: String, user: Int, display: Int): Placement? {
        val prefix = component.substringBefore('/') + "/"
        var screen: Int? = null
        var elsewhere: Placement? = null
        for (line in output.lineSequence().map(String::trim)) {
            if (line.startsWith("RootTask ") || line.startsWith("Stack ")) {
                screen = displayId.find(line)?.groupValues?.get(1)?.toIntOrNull()
                continue
            }
            val fields = task.find(line)?.groupValues ?: continue
            if (screen == null || fields[3].toIntOrNull() != user || !line.contains(" visible=true")) continue
            val top = line.substringAfter("topActivity=ComponentInfo{", "")
            if (!fields[2].startsWith(prefix) && !top.startsWith(prefix)) continue
            val id = fields[1].toIntOrNull()?.takeIf { it > 0 } ?: continue
            val found = Placement(id, screen)
            if (screen == display) return found
            elsewhere = found
        }
        return elsewhere
    }

    fun plan(output: String, component: String, user: Int, display: Int, strict: Boolean = false, plugin: Boolean = false,
             liveDisplays: Set<Int>? = null): Plan {
        val mode = launchMode.find(output)?.groupValues?.get(1)
        val single = mode in setOf("LAUNCH_SINGLE_TASK", "LAUNCH_SINGLE_INSTANCE", "2", "3")
        val expected = fullName(component)
        // A task on a display that no longer exists (left behind when a screen was stopped
        // or recreated after rotation) must not block opening the app on the live display.
        fun isLive(screen: Int) = liveDisplays == null || screen in liveDisplays
        var screen: Int? = null
        var other = false
        var seenDisplay = false
        var match: Plan? = null
        for (line in output.lineSequence().map(String::trim)) {
            if (line.startsWith("RootTask ") || line.startsWith("Stack ")) {
                screen = displayId.find(line)?.groupValues?.get(1)?.toIntOrNull()
                if (strict && screen == null) return Plan(unavailable = true)
                if (screen != null) seenDisplay = true
                continue
            }
            if (!line.startsWith("taskId=")) continue
            val fields = task.find(line)?.groupValues
            if (fields == null || screen == null) {
                if (strict) return Plan(unavailable = true)
                continue
            }
            if (fields[3].toIntOrNull() != user) continue
            // Never pull an external plugin task (including a splash or another entry)
            // from the user's physical display, even for a standard launchMode.
            if (plugin && screen != display) {
                val prefix = component.substringBefore('/') + "/"
                if (fields[2].startsWith(prefix) ||
                    line.substringAfter("topActivity=ComponentInfo{", "").startsWith(prefix)) {
                    if (isLive(screen)) return Plan(conflict = true)
                }
            }
            if (fullName(fields[2]) != expected) continue
            val id = fields[1].toIntOrNull()?.takeIf { it > 0 }
            if (id == null) {
                if (strict) return Plan(unavailable = true)
                continue
            }
            if (screen != display) {
                if (isLive(screen)) other = true
                continue
            }
            if (!strict) return Plan(reuse = id)
            // A task focus command has no --display argument. Never guess between
            // two matching document tasks, or use IDs from an incomplete snapshot.
            if (match != null) return Plan(unavailable = true)
            // On older releases visibility is per stack. A visible stack with
            // another app at its top still needs the requested task brought forward.
            val top = line.substringAfter("topActivity=ComponentInfo{", "")
            val shown = line.contains(" visible=true") &&
                (top.isEmpty() || top.startsWith(component.substringBefore('/') + "/"))
            match = Plan(reuse = id, visible = shown)
        }
        if (match != null) return match
        val safeToDuplicate = mode in setOf("LAUNCH_MULTIPLE", "LAUNCH_SINGLE_TOP", "0", "1")
        // Android ignores MULTIPLE_TASK for singleTask and singleInstance.
        return Plan(conflict = other && (single || strict && !safeToDuplicate),
            unavailable = (strict || single) && !seenDisplay)
    }

    /** Read again just before focus and verify the exact same task after it.
     * A failed focus must never be retried as MAIN, which can replace the current page. */
    enum class Resume { VISIBLE, CHANGED, UNAVAILABLE, UNSUPPORTED, UNCONFIRMED }

    fun resume(taskId: Int, read: () -> Plan, focus: (Int) -> Boolean): Resume {
        if (taskId <= 0) return Resume.CHANGED
        fun verify(): Resume? {
            val current = read()
            return when {
                current.unavailable -> Resume.UNAVAILABLE
                current.reuse != taskId || current.conflict -> Resume.CHANGED
                current.visible -> Resume.VISIBLE
                else -> null
            }
        }
        verify()?.let { return it }
        if (!focus(taskId)) return Resume.UNSUPPORTED
        // Some ROMs acknowledge the focus request before the stack becomes visible.
        repeat(3) { verify()?.let { return it } }
        return Resume.UNCONFIRMED
    }
}
