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
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import javax.crypto.Cipher

class GuestAdbTest {
    private fun timedOutLocalSocket(prefix: ByteArray, error: IOException = IOException("Try again")) =
        GuestAdb(object : ByteArrayInputStream(prefix) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (available() == 0) throw error
                return super.read(b, off, len)
            }
        }, ByteArrayOutputStream(), {}, System.nanoTime() + TimeUnit.SECONDS.toNanos(10))

    @Test fun localSocketTimeoutAfterPublicKeyStillNeedsAuthorization() {
        val auth = frame("AUTH", 1, 0, ByteArray(20))
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        assertThrows(GuestAdb.AuthorizationRequired::class.java) {
            timedOutLocalSocket(auth + auth).connect { pair }
        }
    }

    @Test fun shellReadsFragmentedStdoutStderrAndRealExitCode() {
        val shell = shellFrame(1, "output".toByteArray()) +
            shellFrame(2, "error".toByteArray()) + shellFrame(3, byteArrayOf(7))
        val guest = banner() + frame("OKAY", 4, 1) + frame("WRTE", 4, 1, shell.copyOfRange(0, 3)) +
            frame("WRTE", 4, 1, shell.copyOfRange(3, shell.size)) + frame("CLSE", 4, 1)
        val (adb, output) = transport(guest)
        adb.connect { error("This guest did not request a key") }
        val result = adb.shell("printf '%s' output")
        assertEquals(7, result.exitCode)
        assertEquals("output", result.stdout)
        assertEquals("error", result.stderr)
        assertFalse(result.truncated)
        val host = output.toByteArray().toString(Charsets.UTF_8)
        assertTrue(host.contains("shell,v2,raw:exec sh -c 'printf '\\''%s'\\'' output' </dev/null"))
        assertTrue(host.contains("CLSE"))
    }

    @Test fun authenticationSignsTheGuestChallengeAndDoesNotNeedHostAdb() {
        val challenge = ByteArray(20) { it.toByte() }
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val (adb, output) = transport(frame("AUTH", 1, 0, challenge) + banner())
        adb.connect { pair }
        val bytes = ByteBuffer.wrap(output.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
        bytes.position(12)
        val connectionLength = bytes.int
        bytes.position(24 + connectionLength)
        val command = ByteArray(4).also(bytes::get)
        assertEquals("AUTH", command.toString(Charsets.US_ASCII))
        assertEquals(2, bytes.int)
        bytes.int
        assertEquals(256, bytes.int)
        bytes.position(bytes.position() + 8)
        val signature = ByteArray(256).also(bytes::get)
        val signed = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply {
            init(Cipher.DECRYPT_MODE, pair.public)
        }.doFinal(signature)
        assertEquals(35, signed.size)
        assertTrue(challenge.contentEquals(signed.copyOfRange(15, 35)))
    }

    @Test fun probeNeverRequestsAuthorizationFromTheGuest() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val challenge = frame("AUTH", 1, 0, ByteArray(20))
        // An already-authorized key can still answer the challenge.
        transport(challenge + banner()).first.connect(requestAuthorization = false) { pair }
        val (adb, output) = transport(challenge + challenge)
        assertThrows(GuestAdb.AuthorizationRequired::class.java) {
            adb.connect(requestAuthorization = false) { pair }
        }
        val bytes = ByteBuffer.wrap(output.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
        bytes.position(24 + bytes.getInt(12))
        val auth = bytes.position()
        assertEquals("AUTH", String(ByteArray(4).also(bytes::get), Charsets.US_ASCII))
        assertEquals(2, bytes.int)
        assertEquals(bytes.limit(), auth + 24 + bytes.getInt(auth + 12))
    }

    @Test fun uploadUsesGuestSyncAndCanOpenShellAfterwards() {
        val syncReply = frame("OKAY", 9, 1) + frame("OKAY", 9, 1) + frame("OKAY", 9, 1) +
            frame("OKAY", 9, 1) + frame("WRTE", 9, 1, "OKAY\u0000\u0000\u0000\u0000".toByteArray()) +
            frame("OKAY", 9, 1) + frame("CLSE", 9, 1)
        val shellReply = frame("OKAY", 10, 2) + frame("WRTE", 10, 2, shellFrame(3, byteArrayOf(0))) + frame("CLSE", 10, 2)
        val (adb, output) = transport(banner() + syncReply + shellReply)
        adb.connect { error("No authentication") }
        adb.push(ByteArrayInputStream(byteArrayOf(9, 8, 7)), 3, "/data/local/tmp/test.apk")
        assertEquals(0, adb.shell("pm install /data/local/tmp/test.apk").exitCode)
        val host = output.toByteArray().toString(Charsets.UTF_8)
        assertTrue(host.contains("SEND"))
        assertTrue(host.contains("/data/local/tmp/test.apk,33152"))
        assertTrue(host.contains("DATA\u0003\u0000\u0000\u0000\u0009\u0008\u0007"))
    }

    @Test fun lateCloseFromPreviousStreamDoesNotCancelTheNextShell() {
        val done = shellFrame(3, byteArrayOf(0))
        val guest = banner() + frame("OKAY", 4, 1) + frame("WRTE", 4, 1, done) + frame("CLSE", 4, 1) +
            frame("CLSE", 0, 1) + frame("OKAY", 5, 2) + frame("CLSE", 0, 1) +
            frame("WRTE", 5, 2, shellFrame(1, "active".toByteArray()) + done) + frame("CLSE", 5, 2)
        val (adb, _) = transport(guest)
        adb.connect { error("No authentication") }
        assertEquals(0, adb.shell("true").exitCode)
        assertEquals("active", adb.shell("echo active").stdout)
    }

    @Test fun screenshotPreservesFragmentedRawPng() {
        val png = onePixelPng()
        val (adb, output) = screenshotTransport(
            png.copyOfRange(0, 3),
            png.copyOfRange(3, 19),
            png.copyOfRange(19, png.size),
        )

        assertArrayEquals(png, adb.screenshot())
        assertTrue(output.toByteArray().toString(Charsets.UTF_8).contains("exec:screencap -p\u0000"))
    }

    @Test fun screenshotRejectsInvalidOrIncompletePng() {
        val png = onePixelPng()
        val invalid = png.copyOf().apply { this[0] = 0 }
        val truncated = png.copyOf(png.size - 1)
        val invalidDimensions = png.copyOf().apply { ByteBuffer.wrap(this).putInt(16, 0) }
        for (bad in listOf(invalid, truncated, invalidDimensions)) {
            val (adb, _) = screenshotTransport(bad)
            val failure = assertThrows(IOException::class.java) { adb.screenshot() }
            assertTrue(failure.message.orEmpty().contains("PNG"))
        }
    }

    @Test fun screenshotRejectsPngAboveTheOutputLimit() {
        val png = onePixelPng()
        val data = ByteArray(8 * 1024 * 1024)
        val type = "vpAg".toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply {
            update(type)
            update(data)
        }
        // An ancillary chunk before IEND leaves both ends of the PNG valid.
        val oversized = ByteBuffer.allocate(png.size + data.size + 12)
            .put(png, 0, png.size - 12)
            .putInt(data.size)
            .put(type)
            .put(data)
            .putInt(crc.value.toInt())
            .put(png, png.size - 12, 12)
            .array()
        val (adb, _) = screenshotTransport(oversized)

        val failure = assertThrows(IOException::class.java) { adb.screenshot() }
        assertTrue(failure.message.orEmpty().contains("PNG"))
    }

    private fun screenshotTransport(vararg pngFragments: ByteArray): Pair<GuestAdb, ByteArrayOutputStream> {
        val wire = ByteArrayOutputStream()
        wire.write(banner(version = 0x01000000))
        wire.write(frame("OKAY", 4, 1))
        for (fragment in pngFragments) {
            for (offset in fragment.indices step 4096) {
                wire.write(frame("WRTE", 4, 1, fragment.copyOfRange(offset, minOf(offset + 4096, fragment.size))))
            }
        }
        wire.write(frame("CLSE", 4, 1))
        return transport(wire.toByteArray()).also { (adb, _) -> adb.connect { error("No authentication") } }
    }

    private fun onePixelPng(): ByteArray = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGOY/J+3AQAF6AIg4QQRkgAAAABJRU5ErkJggg==",
    )

    private fun transport(messages: ByteArray): Pair<GuestAdb, ByteArrayOutputStream> {
        val output = ByteArrayOutputStream()
        return GuestAdb(ByteArrayInputStream(messages), output, {},
            System.nanoTime() + TimeUnit.SECONDS.toNanos(10)) to output
    }

    private fun banner(version: Int = 0x01000001) = frame("CNXN", version, 4096, "device::features=shell_v2,cmd\u0000".toByteArray())

    private fun frame(type: String, first: Int, second: Int, data: ByteArray = ByteArray(0)): ByteArray {
        val tag = type.toByteArray()
        return ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN).put(tag)
            .putInt(first).putInt(second).putInt(data.size).putInt(data.sumOf { it.toInt() and 255 })
            .putInt(ByteBuffer.wrap(tag).order(ByteOrder.LITTLE_ENDIAN).int.inv()).put(data).array()
    }

    private fun shellFrame(type: Int, data: ByteArray) = ByteBuffer.allocate(5 + data.size)
        .order(ByteOrder.LITTLE_ENDIAN).put(type.toByte()).putInt(data.size).put(data).array()
}
