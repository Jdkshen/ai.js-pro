package com.jdkshen.aijspro.vm

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

/** Validate both screenshot transports before passing bytes to Flutter or a decoder. */
internal object GuestPng {
    private const val LIMIT = 16 * 1024 * 1024
    private val PNG_HEADER = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    private val PNG_END = byteArrayOf(0, 0, 0, 0, 0x49, 0x45, 0x4e, 0x44, 0xae.toByte(), 0x42, 0x60, 0x82.toByte())

    fun read(input: InputStream): ByteArray = check(readBounded(input, LIMIT))

    internal fun readBounded(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            if (count > limit - out.size()) throw IOException("客体画面超过大小限制。")
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    fun check(bytes: ByteArray): ByteArray {
        if (bytes.size < 45 ||
            !bytes.copyOfRange(0, PNG_HEADER.size).contentEquals(PNG_HEADER) ||
            !bytes.copyOfRange(bytes.size - PNG_END.size, bytes.size).contentEquals(PNG_END)) {
            throw IOException("客体未返回完整的 PNG 截图。")
        }
        val header = ByteBuffer.wrap(bytes, 8, 16)
        val chunkLength = header.int
        val chunkType = header.int
        val width = header.int
        val height = header.int
        if (chunkLength != 13 || chunkType != 0x49484452 || width <= 0 || height <= 0 || width.toLong() * height > 32_000_000) {
            throw IOException("客体截图尺寸或 PNG 头异常。")
        }
        return bytes
    }
}
