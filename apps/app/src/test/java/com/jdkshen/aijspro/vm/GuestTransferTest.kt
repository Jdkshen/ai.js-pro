package com.jdkshen.aijspro.vm

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.concurrent.TimeUnit

class GuestTransferTest {
    @Test fun invalidPathsLimitsAndTraversalNeverOpenAnAdbChannel() {
        val link = FakeGuest()
        val transfer = GuestTransfer(link)
        for (part in listOf(".", "..", "a/b", "/storage", "a\\b", "bad\nname", "a\u0000", "字".repeat(86))) {
            assertThrows(IllegalArgumentException::class.java) {
                transfer.pull("", part, ByteArrayOutputStream())
            }
        }
        for (folder in listOf("../x", "/tmp", "a//b", "a/.", "a/", "a/../b", "a/".repeat(17) + "b")) {
            assertThrows(IllegalArgumentException::class.java) { transfer.list(folder) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            transfer.install(byteArrayOf(1).inputStream(), 512L * 1024 * 1024 + 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            transfer.push("", "x", byteArrayOf().inputStream(), -2)
        }
        assertTrue(link.timeouts.isEmpty())
    }

    @Test fun listConsumesAllRecordsSortsDirectoriesFirstAndSkipsLinksAndInvalidNames() {
        val names = dent(".", 0x4000) + dent("文件.txt", 0x8000, 217) + dent("应用", 0x4000) +
            dent("link", 0xa000) + dent("bad\nfile", 0x8000) + dent("..", 0x4000) + endList()
        val link = FakeGuest().shell().sync(names).shell(code = 41)
        val transfer = GuestTransfer(link)
        val result = transfer.list("音乐/我的歌")
        assertEquals(listOf(
            mapOf("name" to "应用", "directory" to true, "size" to 0L),
            mapOf("name" to "文件.txt", "directory" to false, "size" to 217L),
        ), result["entries"])
        assertEquals(false, result["truncated"])
        assertTrue(link.sent.contains("/sdcard/Download/音乐/我的歌"))
        assertEquals(emptyList<Any>(), transfer.list("")["entries"])
    }

    @Test fun listIsBoundedAndFinishesSyncBeforeNextCommand() {
        val directory = ByteArrayOutputStream().apply {
            repeat(503) { write(dent("file-$it", 0x8000)) }
            write(endList())
        }
        val transfer = GuestTransfer(FakeGuest().shell().sync(directory.toByteArray()).shell(code = 41))
        val list = transfer.list("")
        assertEquals(500, (list["entries"] as List<*>).size)
        assertEquals(true, list["truncated"])
        assertEquals(emptyList<Any>(), transfer.list("")["entries"])
    }

    @Test fun receiveStreamsFragmentedBinaryFramesAndRejectsMalformedLengthAndTruncation() {
        val original = ByteArray(65536) { it.toByte() }
        val link = FakeGuest().shell("65539\n").sync(
            syncFrame("DATA", original.size) + original + syncFrame("DATA", 3) + byteArrayOf(0, 2, -1) +
                syncFrame("DONE", 0))
        val output = ByteArrayOutputStream()
        val result = GuestTransfer(link).pull("", "歌曲.raw", output)
        assertEquals(65539L, result["bytes"])
        assertArrayEquals(original + byteArrayOf(0, 2, -1), output.toByteArray())
        assertTrue(link.sent.contains("RECV"))
        for (bad in listOf(syncFrame("DATA", -1), syncFrame("DATA", 65537),
            syncFrame("DONE", 0), syncFrame("DATA", 2) + byteArrayOf(1, 2))) {
            val guest = FakeGuest().shell("1").sync(bad)
            assertThrows(IOException::class.java) { GuestTransfer(guest).pull("", "x", ByteArrayOutputStream()) }
        }
    }

    @Test fun hostUploadsUseATemporaryNameAndNoClobberEvenOnLateCollision() {
        val link = FakeGuest().shell().push().shell()
        val result = GuestTransfer(link).push("a'b", "-a.txt", byteArrayOf(1, 2, 3).inputStream(), -1)
        assertEquals(3L, result["bytes"])
        assertTrue(link.sent.contains("/sdcard/Download/a'b/.aijs-"))
        assertTrue(link.sent.contains("mv -n "))
        assertTrue(link.sent.contains("./-a.txt"))
        assertFalse(link.sent.contains("rm -f"))
        val conflict = FakeGuest().shell().push().shell(code = 44).shell()
        val problem = assertThrows(IllegalArgumentException::class.java) {
            GuestTransfer(conflict).push("", "old", byteArrayOf(5).inputStream(), 1)
        }
        assertTrue(problem.message.orEmpty().contains("同名"))
        assertTrue(conflict.sent.contains("rm -f"))
        assertFalse(conflict.sent.contains("rm -f ./old"))
        assertEquals(listOf(300L, 8L), conflict.timeouts)
    }

    @Test fun installationUsesPmExitAndOutputBeforeClaimingSuccessAndAlwaysCleansUp() {
        for ((code, message) in listOf(0 to "Success\n", 1 to "Success\n", 0 to "Failure [BAD_APK]")) {
            val link = FakeGuest().push().shell(message, code).shell()
            val input = byteArrayOf(1, 2, 3).inputStream()
            if (code == 0 && message.startsWith("Success")) {
                assertEquals(true, GuestTransfer(link).install(input, 3)["installed"])
            } else {
                assertThrows(IllegalArgumentException::class.java) { GuestTransfer(link).install(input, 3) }
            }
            assertEquals(1, Regex("pm install -r ").findAll(link.sent).count())
            assertTrue(link.sent.contains("rm -f"))
            assertEquals(listOf(300L, 8L), link.timeouts)
        }
    }

    @Test fun fullAndFinalShortChunksAreSubmittedAtTheirExactLengths() {
        // OPEN, SEND, 17 transport packets for a full DATA, 1 short DATA, DONE.
        val link = FakeGuest().sync(syncFrame("OKAY", 0), 21).shell("Success").shell()
        val source = ByteArray(65536) { 65 } + "XYZ".toByteArray()
        val result = GuestTransfer(link).install(source.inputStream(), -1)
        assertEquals(65539L, result["bytes"])
        val body = ByteBuffer.wrap(link.sentWrites()).order(LITTLE_ENDIAN)
        assertEquals("SEND", ByteArray(4).also(body::get).toString(Charsets.US_ASCII))
        val length = body.int
        body.position(body.position() + length)
        for (count in listOf(65536, 3)) {
            assertEquals("DATA", ByteArray(4).also(body::get).toString(Charsets.US_ASCII))
            assertEquals(count, body.int)
            val offset = if (count == 3) 65536 else 0
            assertArrayEquals(source.copyOfRange(offset, offset + count), ByteArray(count).also(body::get))
        }
        assertEquals("DONE", ByteArray(4).also(body::get).toString(Charsets.US_ASCII))
    }

    @Test fun incompleteSourceNeverInstallsAndUsesFreshCleanupDeadline() {
        val link = FakeGuest().unfinishedPush().shell()
        assertThrows(IOException::class.java) {
            GuestTransfer(link).install(byteArrayOf(1, 2, 3).inputStream(), 4)
        }
        assertFalse(link.sent.contains("pm install"))
        assertTrue(link.sent.contains("rm -f"))
    }

    @Test fun failedCleanupDoesNotTurnASuccessfulInstallIntoARetry() {
        val link = FakeGuest().push().shell("Success").shell(code = 1)
        val result = GuestTransfer(link).install(byteArrayOf(7).inputStream(), -1)
        assertEquals(true, result["installed"])
        assertTrue(result.containsKey("cleanupWarning"))
    }

    @Test fun readFailureNeverReturnsBytesOrPublishesAPartialResponse() {
        val guest = FakeGuest().shell("3").sync(syncFrame("FAIL", 6) + "denied".toByteArray())
        val out = ByteArrayOutputStream()
        val problem = assertThrows(IOException::class.java) { GuestTransfer(guest).pull("", "x", out) }
        assertTrue(problem.message.orEmpty().contains("denied"))
        assertEquals(0, out.size())
    }

    private fun syncFrame(tag: String, value: Int) = ByteBuffer.allocate(8).order(LITTLE_ENDIAN)
        .put(tag.toByteArray()).putInt(value).array()

    private fun endList() = syncFrame("DONE", 0) + ByteArray(12)

    private fun dent(name: String, type: Int, size: Int = 0): ByteArray {
        val bytes = name.toByteArray()
        return syncFrame("DENT", type) + ByteBuffer.allocate(12).order(LITTLE_ENDIAN)
            .putInt(size).putInt(0).putInt(bytes.size).array() + bytes
    }

    /** Real ADB frame parser against a scripted guest, including fragmented replies. */
    private inner class FakeGuest : GuestTransfer.Connection {
        val timeouts = mutableListOf<Long>()
        private val wire = ByteArrayOutputStream()
        private val host = ByteArrayOutputStream()
        val sent get() = host.toString("UTF-8")
        private var stream = 0

        fun sentWrites(): ByteArray {
            val bytes = ByteBuffer.wrap(host.toByteArray()).order(LITTLE_ENDIAN)
            val result = ByteArrayOutputStream()
            while (bytes.hasRemaining()) {
                val cmd = ByteArray(4).also(bytes::get).toString(Charsets.US_ASCII)
                bytes.position(bytes.position() + 8)
                val length = bytes.int
                bytes.position(bytes.position() + 8)
                val data = ByteArray(length).also(bytes::get)
                if (cmd == "WRTE") result.write(data)
            }
            return result.toByteArray()
        }
        private val adb by lazy {
            GuestAdb(ByteArrayInputStream(wire.toByteArray()), host, {},
                System.nanoTime() + TimeUnit.SECONDS.toNanos(15)).also { it.connect { error("no AUTH") } }
        }

        init { packet("CNXN", "device::features=shell_v2\u0000".toByteArray()) }

        override fun <T> use(seconds: Long, task: (GuestAdb) -> T): T {
            timeouts.add(seconds)
            return task(adb)
        }

        private fun packet(tag: String, data: ByteArray = byteArrayOf()) {
            val cmd = ByteBuffer.wrap(tag.toByteArray()).order(LITTLE_ENDIAN).int
            wire.write(ByteBuffer.allocate(24).order(LITTLE_ENDIAN)
                .putInt(cmd).putInt(if (stream == 0) 0x01000001 else 9)
                .putInt(if (stream == 0) 4096 else stream).putInt(data.size)
                .putInt(0).putInt(cmd.inv()).array())
            wire.write(data)
        }

        fun shell(text: String = "", code: Int = 0) = apply {
            stream++
            packet("OKAY")
            val stdout = text.toByteArray()
            val response = ByteBuffer.allocate(11 + stdout.size).order(LITTLE_ENDIAN)
                .put(1).putInt(stdout.size).put(stdout).put(3).putInt(1).put(code.toByte()).array()
            packet("WRTE", response)
            packet("CLSE")
        }

        fun unfinishedPush() = apply {
            stream++
            repeat(3) { packet("OKAY") } // OPEN, SEND, DATA
        }

        fun push() = sync(syncFrame("OKAY", 0), 4)

        fun sync(data: ByteArray, acknowledgements: Int = 2) = apply {
            stream++
            repeat(acknowledgements) { packet("OKAY") }
            for (offset in data.indices step 1199) {
                packet("WRTE", data.copyOfRange(offset, minOf(data.size, offset + 1199)))
            }
            packet("OKAY")
            packet("CLSE")
        }
    }
}
