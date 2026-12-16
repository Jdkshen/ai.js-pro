package com.jdkshen.aijspro.mcp

import com.jdkshen.aijspro.vm.GuestAdb
import com.jdkshen.aijspro.vm.GuestHardware
import com.jdkshen.aijspro.vm.GuestTransfer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.file.Files

class McpAndroidVmControlTest {
    @Test fun memoryControlsNeedAnExplicitInstanceAndExecutionPermission() {
        val cap = McpGuestControls.capabilities("internal")
        val boot = cap["bootOptions"] as Map<*, *>
        assertFalse((boot["defaults"] as Map<*, *>).containsKey("virtualCpus"))
        for (op in listOf("pause", "resume")) {
            val args = ToolkitIo.json("instanceId" to "current")
            assertTrue(op in (cap["requiresExecution"] as List<*>))
            McpGuestControls.validate(args, op, "internal")
            assertThrows(McpToolArgException::class.java) { McpGuestControls.validate(args, op, "vmos") }
            for (bad in listOf(ToolkitIo.json(), ToolkitIo.json("instanceId" to " "),
                    ToolkitIo.json("instanceId" to "current", "resolution" to "phone"))) {
                assertThrows(McpToolArgException::class.java) { McpGuestControls.validate(bad, op, "internal") }
            }
        }
    }

    @Test fun registeredActionsAgreeWithBothCapabilitySets() {
        val properties = McpToolSchema.androidVmSchema().getAsJsonObject("properties")
        val registered = properties.getAsJsonObject("action").getAsJsonArray("enum").map { it.asString }
        for (backend in listOf("internal","vmos")) {
            val cap = McpGuestControls.capabilities(backend)
            val actions = cap["actions"] as Map<*,*>
            val excluded = if (backend == "internal") McpGuestControls.vmosOnly else McpGuestControls.internalOnly
            assertEquals(registered.toSet() - excluded.toSet(), actions.keys)
            actions.values.forEach { params ->
                (params as Map<*,*>).values.forEach { keys ->
                    (keys as List<*>).forEach { assertTrue(properties.has(it as String)) }
                }
            }
            assertTrue("diagnose" in (cap["requiresExecution"] as List<*>))
            assertFalse("status" in (cap["requiresExecution"] as List<*>))
        }
    }

    @Test fun phoneOptionRequiresInternalStartAndMatchesSchema() {
        val names = McpToolSchema.androidVmSchema().getAsJsonObject("properties")
            .getAsJsonObject("resolution").getAsJsonArray("enum").map { it.asString }
        val options = McpGuestControls.capabilities("internal")["bootOptions"] as Map<*, *>
        assertEquals(options["resolution"], names)
        assertTrue("phone" in names)
        val args = ToolkitIo.json("resolution" to "phone")
        McpGuestControls.validate(args, "start", "internal")
        assertThrows(McpToolArgException::class.java) { McpGuestControls.validate(args, "status", "internal") }
        assertThrows(McpToolArgException::class.java) { McpGuestControls.validate(args, "start", "vmos") }
        assertThrows(McpToolArgException::class.java) {
            McpGuestControls.validate(ToolkitIo.json("resolution" to "1080x2248"), "start", "internal")
        }
    }

    @Test fun phoneSizeIsReadOnceAndRefreshedAfterStop() {
        var reads = 0
        val boot = GuestHardware.resolve(3072, "phone") { reads++; 1080 to 2248 }
        assertEquals(1080, boot.width)
        assertEquals(2248, boot.height)
        assertEquals(440, boot.density(440))
        assertEquals("1080x2248", boot.resolution)
        assertEquals("phone", boot.mode)
        assertSame(boot, GuestHardware.resolve(null, null, boot) { reads++; null })
        assertSame(boot, GuestHardware.resolve(null, "phone", boot) { reads++; 2248 to 1080 })
        assertThrows(IllegalStateException::class.java) { GuestHardware.resolve(null, "800x600", boot) }
        assertEquals(1, reads)
        val rotated = GuestHardware.resolve(null, "phone") { 2248 to 1080 }
        assertEquals("2248x1080", rotated.resolution)
        assertEquals("1080x2400", GuestHardware.resolve(null, "phone") { 1080 to 2400 }.resolution)
    }

    @Test fun invalidPhoneDoesNotSilentlyFallBackOrBreakPresets() {
        assertThrows(IllegalStateException::class.java) { GuestHardware.resolve(null, "phone") }
        for (size in listOf(239 to 1080, 1080 to 239, 0 to 1080, 1080 to -2, 5000 to 700, Int.MAX_VALUE to 1, 3500 to 3500)) {
            assertThrows(IllegalStateException::class.java) { GuestHardware.resolve(null, "phone") { size } }
        }
        assertEquals("720x1280", GuestHardware.resolve(null, null) { error("unexpected display read") }.resolution)
        assertTrue(GuestHardware.frameFits(3000, 3000))
        assertFalse(GuestHardware.frameFits(3001, 3000))
    }

    @Test fun rejectMisplacedOptionsBeforeGuestAccess() {
        fun check(op: String, vararg pairs: Pair<String, Any?>) =
            McpGuestControls.validate(ToolkitIo.json(*pairs), op, "internal")
        check("start", "memoryMiB" to 3072, "resolution" to "720x1280")
        check("float", "show" to false)
        check("create", "name" to "测试实例")
        for (mode in listOf("phone", "zh-CN", "image")) check("create", "name" to "临时", "localeMode" to mode)
        for (bad in listOf("ZH", "", "auto", true, 1)) {
            assertThrows(McpToolArgException::class.java) { check("create", "name" to "临时", "localeMode" to bad) }
        }
        assertThrows(McpToolArgException::class.java) { check("start", "localeMode" to "image") }
        check("download_rom")
        McpGuestControls.validate(ToolkitIo.json("name" to "log.txt", "path" to "qa.txt"), "pull", "vmos")
        McpGuestControls.validate(ToolkitIo.json("directory" to "", "limit" to 100), "files", "vmos")
        assertThrows(McpToolArgException::class.java) { check("create", "name" to "A".repeat(41)) }
        assertThrows(McpToolArgException::class.java) { check("shell", "command" to "id") }
        assertThrows(McpToolArgException::class.java) { check("pull", "name" to "log.txt", "path" to "qa.txt") }
        assertThrows(McpToolArgException::class.java) { check("remove", "instanceId" to "id") }
        check("install_runtime")
        for (k in listOf("path", "url", "name", "directory", "instanceId"))
            assertThrows(McpToolArgException::class.java) { check("install_runtime", k to "override") }
        assertThrows(McpToolArgException::class.java) {
            McpGuestControls.validate(ToolkitIo.json(), "install_runtime", "vmos")
        }
        for (bad in listOf(0, 1, 5120, 2048.5, "3072", null))
            assertThrows(McpToolArgException::class.java) { check("start","memoryMiB" to bad) }
        for (bad in listOf("root" to true, "port" to 5555, "resolution" to "90000x10", "name" to null))
            assertThrows(McpToolArgException::class.java) { check("start",bad) }
        assertThrows(McpToolArgException::class.java) { McpGuestControls.validate(ToolkitIo.json("limit" to 101), "files", "vmos") }
        assertThrows(McpToolArgException::class.java) { check("select") }
        assertThrows(McpToolArgException::class.java) { check("float","show" to "true") }
        assertThrows(McpToolArgException::class.java) { check("diagnose","command" to "id") }
        assertThrows(McpToolArgException::class.java) { McpGuestControls.validate(ToolkitIo.json("path" to "a"), "pull", "vmos") }
        assertThrows(McpToolArgException::class.java) { McpGuestControls.validate(ToolkitIo.json(),"stop","vmos") }
    }

    @Test fun internalFilesNeedPinnedSessionAndHaveNoDirectoryOrShellOverride() {
        val cap = McpGuestControls.capabilities("internal")
        val actions = cap["actions"] as Map<*, *>
        assertEquals("/sdcard/Download/AIjsPro", cap["fileRoot"])
        assertEquals(5, cap["runtimeMinVersion"])
        assertEquals(false, cap["runtimeIncluded"])
        assertEquals("zip", cap["runtimeFormat"])
        assertTrue("install_runtime" in (cap["requiresExecution"] as List<*>))
        assertEquals("internal_provider", cap["transport"])
        assertFalse("install_runtime" in (cap["manualActions"] as List<*>))
        assertEquals(5, cap["runtimeLatestVersion"])
        val pin = arrayOf("instanceId" to "i", "sessionId" to "s")
        fun validate(op: String, vararg pairs: Pair<String, Any?>) =
            McpGuestControls.validate(ToolkitIo.json(*pairs), op, "internal")
        for (op in listOf("files", "push", "pull", "install_apk")) {
            val arguments = buildList<Pair<String, Any?>> {
                if (op != "files") add("path" to "test.apk")
                if (op == "pull") add("name" to "test.apk")
            }.toTypedArray()
            val required = (actions[op] as Map<*, *>)["required"] as List<*>
            assertTrue(required.containsAll(listOf("instanceId", "sessionId")))
            assertTrue(op in (cap["requiresExecution"] as List<*>))
            validate(op, *arguments, *pin)
            for (key in pin) assertThrows(McpToolArgException::class.java) { validate(op, *arguments, key) }
            for (bad in listOf("directory" to "x", "command" to "id", "overwrite" to true))
                assertThrows(McpToolArgException::class.java) { validate(op, *arguments, *pin, bad) }
        }
        assertThrows(McpToolArgException::class.java) { validate("push", *pin, "path" to "ok", "name" to "../x") }
        validate("files", *pin, "offset" to 19999, "limit" to 200)
        for (bad in listOf("offset" to 20001, "limit" to 201, "offset" to 1.5))
            assertThrows(McpToolArgException::class.java) { validate("files", *pin, bad) }
        val boot = cap["bootOptions"] as Map<*, *>
        val modes = listOf("auto", "software", "gfxstream")
        assertEquals(modes, boot["graphics"])
        for (mode in modes) validate("start", "graphics" to mode)
        assertThrows(McpToolArgException::class.java) { validate("start", "graphics" to "wrong") }
        assertThrows(McpToolArgException::class.java) { validate("status", "graphics" to "auto") }
    }

    @Test fun guestLaunchUsesSafeDefaultsAndRejectsHotChanges() {
        assertEquals("720x1280", GuestHardware.resolve(null,null).resolution)
        val config=GuestHardware.resolve(3072,"720x1280")
        assertEquals(320, config.density(440))
        assertEquals(config,GuestHardware.resolve(null,null,config))
        assertThrows(IllegalStateException::class.java) { GuestHardware.resolve(4096,null,config) }
        assertThrows(IllegalArgumentException::class.java) { GuestHardware.resolve(1,null) }
        assertThrows(IllegalArgumentException::class.java) { GuestHardware.resolve(null,"800x600,other") }
    }

    @Test fun staleSessionGuardIsOnlyAcceptedForLiveRuntimeCommands() {
        val identity = arrayOf("instanceId" to "i12345678", "sessionId" to "s1")
        val tap = ToolkitIo.json("x" to 2, "y" to 5, *identity)
        McpGuestControls.validate(tap, "tap", "internal")
        McpGuestControls.validate(ToolkitIo.json(*identity), "screenshot", "internal")
        McpGuestControls.validate(ToolkitIo.json("show" to false, *identity), "float", "internal")
        assertThrows(McpToolArgException::class.java) { McpGuestControls.validate(tap, "tap", "vmos") }
        assertThrows(McpToolArgException::class.java) {
            McpGuestControls.validate(ToolkitIo.json(*identity), "start", "internal")
        }
        assertThrows(McpToolArgException::class.java) {
            McpGuestControls.validate(ToolkitIo.json("sessionId" to ""), "screenshot", "internal")
        }
    }

    @Test fun pullCannotOverwriteOrPublishPartialFiles() {
        val base = Files.createTempDirectory("guest-pull").toFile()
        try {
            val target = base.resolve("new")
            assertThrows(IOException::class.java) {
                McpGuestControls.receive(target) { it.write(7); throw IOException("test") }
            }
            assertTrue(base.listFiles()!!.isEmpty())
            McpGuestControls.receive(target) { it.write(42) }
            assertThrows(IOException::class.java) { McpGuestControls.receive(target) { it.write(0) } }
            assertArrayEquals(byteArrayOf(42),target.readBytes())
        } finally { base.deleteRecursively() }
    }

    @Test fun diagnosticsHaveABoundedTailAndAlwaysReportTruncation() {
        val full = "a".repeat(4096) + "failed"
        val tail = McpAndroidVm.diagnosticSummary(mapOf("log" to full, "instanceId" to "i1"))
        assertEquals("i1", tail["instanceId"])
        assertEquals(full.takeLast(4096), tail["log"])
        assertEquals(true, tail["truncated"])
        assertEquals(false, McpAndroidVm.diagnosticSummary(mapOf("log" to "OK"))["truncated"])
        assertThrows(IOException::class.java) { McpAndroidVm.diagnosticSummary(emptyMap()) }
    }

    @Test fun settingsMustNotConfuseLaunchRequestAndConfirmation() {
        fun ok(output: String, err: String = "", code: Int = 0) =
            GuestTransfer.confirmedSettings(GuestAdb.ShellResult(code, output, err, false))
        assertTrue(ok("Starting: Intent {}\nStatus: ok\nActivity: com.android.settings/.Settings"))
        assertFalse(ok("Starting: Intent {}"))
        assertFalse(ok("Status: ok", "Error: unable to resolve Intent"))
        assertFalse(ok("Status: timeout"))
        assertFalse(ok("Status: ok", code = 1))
    }
}

