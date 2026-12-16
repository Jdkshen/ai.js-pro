package com.jdkshen.aijspro.vm

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.math.BigInteger
import java.util.Base64

/** A single ADB transport to the Android guest. No ADB server or device discovery is used. */
internal class GuestAdb(
    private val input: InputStream,
    private val output: OutputStream,
    private val readTimeout: (Int) -> Unit,
    private var deadlineNanos: Long,
) {
    class AuthorizationRequired(requested: Boolean = true) : IOException(
        if (requested) "请在虚拟机画面中允许 USB 调试，然后重试。"
        else "客体尚未授权 ADB。诊断不会弹出授权请求，请先手动连接并在客体内确认。"
    )

    data class ShellResult(val exitCode: Int, val stdout: String, val stderr: String, val truncated: Boolean)

    private data class Packet(val command: String, val first: Int, val second: Int, val data: ByteArray)
    private var nextId = 1
    private var maxPayload = 4096
    private var checksumRequired = true

    fun renewDeadline(deadlineNanos: Long) {
        this.deadlineNanos = deadlineNanos
    }

    fun connect(identity: () -> KeyPair) = connect(requestAuthorization = true, identity)

    fun connect(requestAuthorization: Boolean, identity: () -> KeyPair) {
        send("CNXN", 0x01000001, PACKET_LIMIT, "host::features=shell_v2\u0000".toByteArray())
        var authorizationSent = false
        var keys: KeyPair? = null
        try {
            var reply = receive()
            if (reply.command == "AUTH") {
                val keyPair = identity()
                keys = keyPair
                protocol(reply.first == 1 && reply.data.size == 20)
                val signature = Signature.getInstance("NONEwithRSA").apply {
                    initSign(keyPair.private)
                    update(SHA1_DIGEST_INFO)
                    update(reply.data)
                }.sign()
                send("AUTH", 2, 0, signature)
                reply = receive()
            }
            if (reply.command == "AUTH") {
                protocol(reply.first == 1 && keys != null)
                // A diagnostic may sign a challenge with an existing key, but must
                // never send AUTH_RSAPUBLICKEY and bring up the approval dialog.
                if (!requestAuthorization) throw AuthorizationRequired(false)
                val key = adbPublicKey(checkNotNull(keys).public as RSAPublicKey)
                send("AUTH", 3, 0, "$key aijspro@android-vm\u0000".toByteArray())
                authorizationSent = true
                reply = receive()
                if (reply.command == "AUTH") throw AuthorizationRequired()
            }
            protocol(reply.command == "CNXN" && reply.second > 0)
            maxPayload = minOf(reply.second, PACKET_LIMIT)
            checksumRequired = reply.first < 0x01000001
            if (!reply.data.toString(Charsets.UTF_8).trimEnd('\u0000').substringAfter("features=", "")
                    .substringBefore(';').split(',').contains("shell_v2")) {
                throw IOException("客体 adbd 不支持 shell_v2。")
            }
        } catch (failure: IOException) {
            if (authorizationSent && (failure is SocketTimeoutException || failure is EOFException)) {
                throw AuthorizationRequired()
            }
            throw failure
        }
    }

    fun screenshot(): ByteArray {
        val bytes = stream("exec:screencap -p").use { it.readScreenshot() }
        return GuestPng.check(bytes)
    }

    fun shell(command: String): ShellResult =
        stream("shell,v2,raw:exec sh -c '${command.replace("'", "'\\''")}' </dev/null").use { channel ->
            val stdout = ByteArrayOutputStream()
            val stderr = ByteArrayOutputStream()
            var truncated = false
            val chunk = ByteArray(8192)
            var exitCode: Int? = null
            while (exitCode == null) {
                val header = buffer(channel.readExactly(5))
                val type = header.get().toInt() and 255
                var count = header.int
                protocol(count in 0..PACKET_LIMIT)
                when (type) {
                    1, 2 -> {
                        val target = if (type == 1) stdout else stderr
                        while (count > 0) {
                            val length = minOf(chunk.size, count)
                            channel.readFully(chunk, length)
                            val retained = minOf(length, OUTPUT_LIMIT - target.size())
                            target.write(chunk, 0, retained)
                            truncated = truncated || retained != length
                            count -= length
                        }
                    }
                    3 -> {
                        protocol(count == 1)
                        exitCode = channel.readExactly(1)[0].toInt() and 255
                    }
                    else -> throw IOException("客体返回了未知的 shell_v2 帧。")
                }
            }
            channel.finish()
            ShellResult(exitCode, stdout.toString("UTF-8"), stderr.toString("UTF-8"), truncated)
        }

    fun push(apk: InputStream, size: Long, guestPath: String) {
        sendFile(apk, size, guestPath, size)
    }

    /** SEND/RECV use bounded binary chunks; no shell or Base64 conversion of file contents. */
    fun sendFile(source: InputStream, expected: Long, guestPath: String, limit: Long): Long {
        require(limit >= 0 && expected in -1L..limit) { "文件大小超出传输限制。" }
        return stream("sync:").use { channel ->
            channel.send(syncFrame("SEND", "$guestPath,33152".toByteArray())) // 0100600
            // Reuse one data frame for the entire stream, including its header.
            val chunk = little(8 + SYNC_DATA_MAX).put("DATA".toByteArray())
            var total = 0L
            while (true) {
                val count = source.read(chunk.array(), 8, SYNC_DATA_MAX)
                if (count < 0) break
                if (count == 0) throw IOException("无法读取源文件。")
                if (count > limit - total) throw IOException("文件大小超出传输限制。")
                total += count
                if (expected >= 0 && total > expected) throw IOException("传输期间文件长度发生变化。")
                chunk.putInt(4, count)
                channel.send(chunk.array(), count + 8)
            }
            if (expected >= 0 && total != expected) throw IOException("传输期间文件长度发生变化。")
            channel.send(syncHeader("DONE", (System.currentTimeMillis() / 1000L).toInt()))
            val (tag, length) = channel.syncReply()
            protocol(tag == "OKAY" && length == 0)
            channel.finishSync()
            total
        }
    }

    fun receiveFile(guestPath: String, destination: OutputStream, expected: Long): Long =
        stream("sync:").use { channel ->
            channel.send(syncFrame("RECV", guestPath.toByteArray()))
            val chunk = ByteArray(SYNC_DATA_MAX)
            var total = 0L
            while (true) {
                val (tag, length) = channel.syncReply()
                if (tag == "DONE") break
                protocol(tag == "DATA" && length in 1..chunk.size)
                if (length > expected - total) throw IOException("传输期间客体文件长度发生变化。")
                channel.readFully(chunk, length)
                destination.write(chunk, 0, length)
                total += length
            }
            channel.finishSync()
            if (total != expected) throw IOException("客体文件未传输完整。")
            destination.flush()
            total
        }

    /** Consume the entire LIST response even when the caller has enough entries. */
    fun listFiles(guestPath: String, entry: (String, Boolean, Long) -> Unit) {
        stream("sync:").use { channel ->
            channel.send(syncFrame("LIST", guestPath.toByteArray()))
            while (true) {
                val (tag, mode) = channel.syncReply()
                protocol(tag == "DENT" || tag == "DONE")
                if (tag == "DONE") break
                val header = buffer(channel.readExactly(12))
                val size = header.int.toLong() and 0xffff_ffffL
                header.int // modification time
                val length = header.int
                protocol(length in 1..255)
                val bytes = channel.readExactly(length)
                val name = bytes.toString(Charsets.UTF_8)
                if (name == "." || name == ".." || !bytes.contentEquals(name.toByteArray())) continue
                when (mode and 0xf000) {
                    0x4000 -> entry(name, true, 0L)
                    0x8000 -> entry(name, false, size)
                }
            }
            channel.finishSync()
        }
    }

    private fun stream(name: String): Channel {
        val local = nextId++
        val address = "$name\u0000".toByteArray()
        if (address.size > maxPayload) throw IOException("客体命令超过 ADB 长度限制。")
        send("OPEN", local, 0, address)
        val reply = receiveForChannel(local)
        if (reply.command == "CLSE") throw IOException("客体拒绝打开 ADB 服务。")
        protocol(reply.command == "OKAY" && reply.second == local && reply.first != 0)
        return Channel(local, reply.first)
    }

    private inner class Channel(private val local: Int, private val remote: Int) : AutoCloseable {
        private var buffered = ByteArrayInputStream(ByteArray(0))
        private var closed = false

        fun send(data: ByteArray, length: Int = data.size) {
            var offset = 0
            while (offset < length) {
                val end = minOf(offset + maxPayload, length)
                val chunk = if (offset == 0 && end == data.size) data else data.copyOfRange(offset, end)
                this@GuestAdb.send("WRTE", local, remote, chunk)
                while (readPacket().command != "OKAY") {
                    // WRTE data arriving before our send acknowledgement stays buffered.
                }
                offset = end
            }
        }

        fun readExactly(size: Int): ByteArray = ByteArray(size).also { readFully(it, size) }

        fun syncReply(): Pair<String, Int> {
            val header = buffer(readExactly(8))
            val tag = ByteArray(4).also(header::get).toString(Charsets.US_ASCII)
            val value = header.int
            if (tag == "FAIL") {
                protocol(value in 0..4096)
                throw IOException("客体文件传输失败：${readExactly(value).toString(Charsets.UTF_8)}")
            }
            return tag to value
        }

        fun finishSync() {
            send(syncHeader("QUIT", 0))
            finish()
        }

        fun readFully(destination: ByteArray, size: Int) {
            var offset = 0
            while (offset < size) {
                val count = buffered.read(destination, offset, size - offset)
                if (count >= 0) offset += count else readPacket()
            }
        }

        fun finish() {
            try {
                while (!closed) readPacket()
            } catch (failure: EOFException) {
                if (!closed) throw failure
            }
        }

        fun readScreenshot(): ByteArray {
            val bytes = ByteArrayOutputStream()
            while (!closed) {
                try {
                    readPacket()
                } catch (failure: EOFException) {
                    if (!closed) throw failure
                }
                val chunk = buffered.readBytes()
                if (chunk.size > SCREENSHOT_LIMIT - bytes.size()) throw IOException("客体 PNG 截图超过大小限制。")
                bytes.write(chunk)
            }
            return bytes.toByteArray()
        }

        private fun readPacket(): Packet {
            val packet = receiveForChannel(local)
            protocol(packet.first == remote && packet.second == local)
            when (packet.command) {
                "OKAY" -> Unit
                "WRTE" -> {
                    val old = buffered.readBytes()
                    protocol(old.size + packet.data.size <= PACKET_LIMIT * 2)
                    buffered = ByteArrayInputStream(if (old.isEmpty()) packet.data else old + packet.data)
                    this@GuestAdb.send("OKAY", local, remote)
                }
                "CLSE" -> {
                    close()
                    throw EOFException("客体 ADB 流已关闭。")
                }
                else -> throw IOException("客体返回了未知的 ADB 流消息。")
            }
            return packet
        }

        override fun close() {
            if (closed) return
            closed = true
            this@GuestAdb.send("CLSE", local, remote)
        }
    }

    private fun receiveForChannel(local: Int): Packet {
        while (true) {
            val packet = receive()
            // Some guest adbd implementations acknowledge our CLSE after that stream has already closed.
            if (packet.command != "CLSE" || packet.second !in 1 until local) return packet
        }
    }

    private fun receive(): Packet {
        val header = buffer(readExactly(24))
        val command = header.int
        val first = header.int
        val second = header.int
        val length = header.int
        val expectedChecksum = header.int
        protocol(header.int == command.inv() && length in 0..PACKET_LIMIT)
        val data = readExactly(length)
        protocol(!checksumRequired || expectedChecksum == 0 || expectedChecksum == checksum(data))
        return Packet(little(4).putInt(command).array().toString(Charsets.US_ASCII), first, second, data)
    }

    private fun send(command: String, first: Int, second: Int, data: ByteArray = ByteArray(0)) {
        checkDeadline()
        val name = command.toByteArray(Charsets.US_ASCII)
        val header = little(24).put(name).putInt(first).putInt(second).putInt(data.size)
            .putInt(if (checksumRequired) checksum(data) else 0).putInt(buffer(name).int.inv())
        output.write(header.array())
        if (data.isNotEmpty()) output.write(data)
        output.flush()
    }

    private fun readExactly(size: Int): ByteArray = ByteArray(size).also { bytes ->
        var offset = 0
        while (offset < size) {
            readTimeout(checkDeadline())
            val count = try {
                input.read(bytes, offset, size - offset)
            } catch (failure: IOException) {
                // LocalSocket's native read can surface SO_RCVTIMEO as plain strerror(EAGAIN).
                // Normalize only here, before connect() decides whether AUTH was already sent.
                if (failure.javaClass != IOException::class.java ||
                    failure.message !in localReadTimeoutMessages) throw failure
                throw SocketTimeoutException("虚拟机 ADB 读取超时。").apply { initCause(failure) }
            }
            if (count < 0) throw EOFException("客体 Android 调试连接已断开。")
            offset += count
        }
    }

    private fun checkDeadline(): Int {
        val remaining = deadlineNanos - System.nanoTime()
        if (remaining <= 0) throw SocketTimeoutException("虚拟机 ADB 操作超时。")
        return (remaining / 1_000_000).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
    }

    private companion object {
        val localReadTimeoutMessages = setOf("Try again", "Resource temporarily unavailable", "EAGAIN")
        const val PACKET_LIMIT = 256 * 1024
        const val SYNC_DATA_MAX = 64 * 1024
        const val OUTPUT_LIMIT = 32 * 1024
        const val SCREENSHOT_LIMIT = 8 * 1024 * 1024
        val SHA1_DIGEST_INFO = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03,
            0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)

        fun checksum(bytes: ByteArray): Int = bytes.sumOf { it.toInt() and 255 }
        fun buffer(bytes: ByteArray): ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun little(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        fun protocol(condition: Boolean) { if (!condition) throw IOException("客体 ADB 协议响应无效。") }
        fun syncHeader(name: String, value: Int) = little(8).put(name.toByteArray()).putInt(value).array()
        fun syncFrame(name: String, data: ByteArray) = syncHeader(name, data.size) + data

        fun adbPublicKey(key: RSAPublicKey): String {
            val modulus = key.modulus
            val word = BigInteger.ONE.shiftLeft(32)
            val n0inv = modulus.mod(word).modInverse(word).negate().mod(word).toInt()
            val rr = BigInteger.ONE.shiftLeft(4096).mod(modulus)
            fun BigInteger.rsaBytes() = toByteArray().reversedArray().copyOf(256)
            val encoded = little(524).putInt(64).putInt(n0inv).put(modulus.rsaBytes()).put(rr.rsaBytes())
                .putInt(key.publicExponent.toInt()).array()
            return Base64.getEncoder().encodeToString(encoded)
        }
    }
}
