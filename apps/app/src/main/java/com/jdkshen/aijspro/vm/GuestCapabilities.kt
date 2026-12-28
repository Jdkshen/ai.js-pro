package com.jdkshen.aijspro.vm

/**
 * Static backend contracts shared by android_vm and the Flutter status bridge.
 * Actions describe protocol support, never permission, readiness, or a live session.
 * Local-only controls are flags, not additional MCP actions.
 */
internal object GuestCapabilities {
    val required = mapOf(
        "tap" to listOf("x", "y"), "swipe" to listOf("x", "y", "endX", "endY"),
        "key" to listOf("key"), "shell" to listOf("command"), "install_apk" to listOf("path"),
        "create" to listOf("name"), "select" to listOf("instanceId"), "rename" to listOf("instanceId", "name"),
        "pause" to listOf("instanceId"), "resume" to listOf("instanceId"),
        "float" to listOf("show"), "push" to listOf("path"), "pull" to listOf("path", "name"),
    )
    private val optional = mapOf(
        "create" to listOf("localeMode"),
        "start" to listOf("memoryMiB", "resolution", "instanceId", "graphics"),
        "files" to listOf("directory", "offset", "limit"),
        "push" to listOf("directory", "name"), "pull" to listOf("directory"),
    )
    val transfers = listOf("install_apk", "files", "push", "pull")
    val identity = listOf("instanceId", "sessionId")
    val scoped = listOf("screenshot", "float", "key", "tap", "swipe", "stop", "pause", "resume") + transfers
    fun needed(action: String, backend: String) = required[action].orEmpty() +
        if (backend == "internal" && action in transfers) identity else emptyList()
    fun allowedOptions(action: String, backend: String): List<String> {
        if (backend == "vmos" && action in connectionScoped)
            return optional[action].orEmpty() + "connectionId"
        if (backend == "internal" && action in transfers) return optional[action].orEmpty() - "directory"
        if (backend == "internal" && action in scoped)
            return identity - required[action].orEmpty().toSet()
        return optional[action].orEmpty()
    }
    val readOnly = setOf("status", "capabilities", "screenshot")
    val internalOnly = listOf("start", "stop", "pause", "resume", "create", "select", "rename", "install_runtime", "download_rom")
    val vmosOnly = listOf("shell", "cast_settings", "display_settings")
    private val shared = listOf("status", "capabilities", "diagnose", "screenshot", "tap", "swipe", "key", "float") + transfers
    val actions = shared + internalOnly + vmosOnly
    val connectionScoped = (shared + vmosOnly) - setOf("status", "capabilities")
    val keys = listOf("back", "home", "power", "volume_up", "volume_down", "enter")

    private val byBackend = mapOf(
        "internal" to (shared + internalOnly),
        "vmos" to (shared + vmosOnly)
    )

    fun supported(backend: String): List<String> = byBackend[backend]
        ?: throw IllegalArgumentException("未知的客体类型")

    private val summaries = byBackend.mapValues { (backend, actions) ->
        val internal = backend == "internal"
        mapOf(
            "supportedActions" to actions,
            "sessionPinned" to internal,
            "connectionPinSupported" to !internal,
            "incrementalPreview" to internal,
            "guestAppManagement" to internal,
            "manualConnection" to !internal,
            "imageImport" to internal,
            "instanceRemoval" to internal,
            "guestHealth" to internal
        )
    }

    /** Small enough to include with every status, including boot and reconnect replies. */
    fun status(backend: String, raw: Map<String, Any?>): Map<String, Any?> {
        val summary = summaries.getValue(backend)
        require(!(raw["state"] as? String).isNullOrBlank()) { "虚拟机状态缺失" }
        return raw + mapOf(
            "backend" to backend,
            "active" to (raw["active"] == true),
            "screenAvailable" to (raw["screenAvailable"] == true),
            "controlTransport" to if (backend == "internal") "internal_provider" else "adb",
            "capabilities" to summary
        )
    }

    fun capabilities(backend: String): Map<String, Any> {
        val internal = backend == "internal"
        val supported = supported(backend)
        val common = mapOf(
            "actions" to supported.associateWith { op ->
                mapOf("required" to needed(op, backend), "optional" to allowedOptions(op, backend)) },
            "keys" to keys, "requiresExecution" to (supported - readOnly),
            "hideWindowRequiresAdb" to false, "canSelectAdbPort" to false,
            "inputUnits" to "guest_screenshot_pixels"
        )
        return (summaries.getValue(backend) - "supportedActions") + common + if (internal) mapOf(
            "createOptions" to mapOf("localeMode" to GuestHardware.initialLocales, "defaultLocaleMode" to "phone"),
            "healthSignals" to listOf("bootCompleted", "servicesReady", "screenAvailable", "health", "ueventConfigBytes"),
            "bootOptions" to mapOf("memoryMiB" to GuestHardware.memoryOptions,
                "resolution" to GuestHardware.resolutions, "graphics" to GuestHardware.graphicsOptions, "pauseScope" to "live_process_memory_only",
                "defaults" to mapOf("graphics" to "auto", "memoryMiB" to GuestHardware.DEFAULT_MEMORY, "resolution" to GuestHardware.DEFAULT_DISPLAY)),
            "transport" to "internal_provider", "requiresAdb" to emptyList<String>(),
            "rootControl" to "unsupported", "runtimeMinVersion" to AndroidGuestVm.MIN_RUNTIME_VERSION,
            "runtimeLatestVersion" to AndroidGuestVm.RUNTIME_VERSION, "runtimeIncluded" to false, "runtimeFormat" to "zip",
            "fileRoot" to LiteGuestFiles.ROOT, "subdirectories" to false, "overwrite" to false,
            "maxFileMiB" to 512, "maxApkMiB" to 512, "maxListed" to LiteGuestFiles.MAX_OFFSET,
            "requiresRunningSession" to transfers, "maxPageSize" to LiteGuestFiles.MAX_LIMIT,
            "manualActions" to listOf("import_rom", "delete_instance")
        ) else mapOf(
            "transport" to "app_selected_vmos_adb", "requiresAdb" to (supported - setOf("status", "capabilities")),
            "rootControl" to "detect_only", "fileRoot" to "/sdcard/Download", "maxFileMiB" to 2048,
            "maxApkMiB" to 512, "maxListed" to 500, "manualActions" to listOf("guest_debug_authorization")
        )
    }
}
