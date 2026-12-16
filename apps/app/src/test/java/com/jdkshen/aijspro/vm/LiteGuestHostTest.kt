package com.jdkshen.aijspro.vm

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiteGuestHostTest {
    @Test fun legacyCountIsReadOnlyAndOnlyCountsCommittedCompleteImages() {
        val root = Files.createTempDirectory("legacy-vm").toFile()
        try {
            assertEquals(0, LegacyGuestInventory.count(root.resolve("missing")))
            assertFalse(root.resolve("missing").exists())
            fun make(id: String, committed: Boolean): File {
                val dir = root.resolve(id)
                assertTrue(dir.mkdir())
                listOf("efi_vars.fd", "vda.qcow2", "vdb.qcow2").forEach {
                    dir.resolve(it).writeText(it)
                }
                if (committed) dir.resolve("instance.name").writeText(id)
                return dir
            }
            make("image000", false)
            make("image001", true)
            make("image002", false)
            make("image003", true).resolve("vda.qcow2").delete()
            make("discard-image004", true)
            root.resolve("image").writeText("image000")
            fun snapshot() = root.walk().filter(File::isFile).associate { it.path to it.readText() }
            val before = snapshot()
            assertEquals(2, LegacyGuestInventory.count(root))
            assertEquals(before, snapshot())
        } finally { root.deleteRecursively() }
    }

    @Test fun guardedActionsNeverFallBackToAnotherSession() {
        val first = JSONObject().put("instanceId", "i1").put("sessionId", "s1")
        val token = AndroidGuestVm.Target.from(first)
        assertEquals(token, AndroidGuestVm.Target.from(first, "i1", "s1"))
        val next = JSONObject().put("instanceId", "i1").put("sessionId", "s2")
        assertNotEquals(token, AndroidGuestVm.Target.from(next))
        assertThrows(IllegalStateException::class.java) { AndroidGuestVm.Target.from(next, "i1", "s1") }
        assertThrows(IllegalStateException::class.java) { AndroidGuestVm.Target.from(first, "i2") }
        for (bad in listOf("", JSONObject.NULL, 4)) {
            assertThrows(IllegalStateException::class.java) { AndroidGuestVm.Target.from(first.put("sessionId", bad)) }
        }
        assertEquals("s1", token.args().getString("sessionId"))
    }

    @Test fun unpackPreservesTypesAcrossFlutterAndMcp() {
        val status = JSONObject("""{"instances":[{"id":"i1","selected":true,"bytes":4294967296}],"error":null}""")
        val fields = AndroidGuestVm.fields(status)
        val instance = (fields["instances"] as List<*>).single() as Map<*, *>
        assertEquals("i1", instance["id"])
        assertEquals(true, instance["selected"])
        assertEquals(4294967296L, instance["bytes"])
        assertTrue(fields.containsKey("error"))
        assertNull(fields["error"])
    }

    @Test fun runtimeComponentIsPinnedToTheHostAndOnlyUsesTheConfiguredLanSource() {
        val sha = "f463d869674d64c8c0f6fbb57344c0cab0f7be4450a43eb007a6923861df3f51"
        val meta = JSONObject().put("version", 5).put("size", 4659438).put("sha256", sha)
        val pin = LiteDownloads.runtimePin(meta)
        assertEquals("AIjsPro-AndroidLite-5.zip", pin.name)
        assertEquals("http://192.168.10.2:8000/android-lite/${pin.name}",
            LiteDownloads.urlFor("http://192.168.10.2:8000/components/components.json?private=1", pin.name))
        for (bad in listOf("https://example.org/update.json", "http://a:b@192.168.0.1/update.json"))
            assertEquals("", LiteDownloads.urlFor(bad, pin.name))
        pin.verify(4659438L, sha)
        assertThrows(IllegalStateException::class.java) { pin.verify(4659437L, sha) }
        assertThrows(IllegalStateException::class.java) { pin.verify(4659438L, "0".repeat(64)) }
        for ((key, bad) in listOf("size" to 0, "size" to 0.5, "version" to 4, "sha256" to "bad"))
            assertThrows(IllegalStateException::class.java) {
                LiteDownloads.runtimePin(JSONObject(meta.toString()).put(key, bad))
            }
    }

    @Test fun previewCacheRequiresAMatchingSequenceAndAnExistingImage() {
        val high = 4_294_967_298L
        assertEquals(high, AndroidGuestVm.previewSequence(-1, false, high, true))
        assertEquals(high, AndroidGuestVm.previewSequence(high, true, high, false))
        assertEquals(0L, AndroidGuestVm.previewSequence(0L, true, 0L, false))
        for ((unchanged, seq, png) in listOf(
            Triple(null, null, false), Triple(null, null, true), Triple(true, -1L, false), Triple(true, high, true),
            Triple(true, high + 1L, false), Triple(false, high, false), Triple("false", high, true)
        )) {
            assertThrows(IOException::class.java) { AndroidGuestVm.previewSequence(high, unchanged, seq, png) }
        }
        assertThrows(IllegalArgumentException::class.java) { AndroidGuestVm.previewSequence(-2, false, high, true) }
    }

    @Test fun transferNamesAndSizesAreBoundedAndNeverReplaceAFileSilently() {
        assertEquals("任务.txt", LiteGuestFiles.leaf("任务.txt"))
        assertEquals(180, LiteGuestFiles.leaf("文".repeat(60)).toByteArray().size)
        for (name in listOf("", "文".repeat(61), "/tmp/a", "..", ".hidden", "a\\b",
                "../b", "a ", "b\u202E.exe", "\u0000c", "a:b", "a>b", "a*")) {
            assertThrows(IllegalArgumentException::class.java) { LiteGuestFiles.leaf(name) }
        }
        val source = ByteArray(70001) { it.toByte() }
        val target = java.io.ByteArrayOutputStream()
        LiteGuestFiles.copyExact(source.inputStream(), target, source.size.toLong())
        assertArrayEquals(source, target.toByteArray())
        LiteGuestFiles.copyExact(byteArrayOf().inputStream(), target, 0L)
        for (size in listOf(-1L, LiteGuestFiles.MAX_BYTES + 1)) {
            assertThrows(IllegalArgumentException::class.java) { LiteGuestFiles.copyExact(source.inputStream(), target, size) }
        }
        for (size in listOf(0L, 70000L, 70002L)) {
            target.reset()
            assertThrows(IOException::class.java) { LiteGuestFiles.copyExact(source.inputStream(), target, size) }
            assertTrue(target.size() <= size)
        }
    }

    @Test fun fileOperationsRejectPendingBootPausedAndReplacedGuests() {
        val target = AndroidGuestVm.Target("i", "s")
        fun verify(status: JSONObject, storage: Boolean = true) = LiteGuestFiles.requireActive(status, target, storage)
        val current = target.args().put("state", "RUNNING").put("bootCompleted", true)
        verify(current)
        verify(current.put("storageReady", false), false)
        assertThrows(IllegalStateException::class.java) { verify(current) }
        verify(current.put("storageReady", true))
        for ((field, value) in listOf("instanceId" to "other", "sessionId" to "new",
            "state" to "PAUSED", "state" to "STOPPED", "state" to "STARTING",
            "bootCompleted" to "true", "bootCompleted" to false)) {
            val status = JSONObject(current.toString()).put(field, value)
            assertThrows(IllegalStateException::class.java) { verify(status) }
        }
    }

    @Test fun rejectsTruncatedOrWrongImageFormat() {
        val png = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=")
        assertArrayEquals(png, GuestPng.read(png.inputStream()))
        for (bad in listOf(byteArrayOf(), png.copyOf(20), png.copyOf(png.size - 1),
                png.clone().apply { this[0] = 0 }, png.clone().apply { this[16] = 16 })) {
            assertThrows(IOException::class.java) { GuestPng.read(bad.inputStream()) }
        }
    }
}
