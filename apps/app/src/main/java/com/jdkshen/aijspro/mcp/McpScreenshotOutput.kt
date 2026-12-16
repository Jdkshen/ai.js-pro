package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.io.OutputStream

/** Selects the wire representation before the capture or any writes. */
internal object McpScreenshotOutput {
    private const val MAX_IMAGE_BYTES = 16 * 1024 * 1024

    data class Plan(
        val name: String?,
        val image: Boolean,
        val dataUri: Boolean,
    ) {
        val inline get() = image || dataUri

        /** Inline clients can only decode images. Raw pixels are a file-only representation. */
        fun responseFormat(effective: String, explicitFormat: Boolean, fileFormat: String?): String {
            if (fileFormat != null && (!inline || (!explicitFormat && fileFormat != "raw"))) return fileFormat
            return if (effective == "jpeg") "jpg" else effective
        }
    }

    fun select(
        output: JsonElement?,
        legacyDataUri: Boolean,
        hasSavePath: Boolean,
        hasSaveFormat: Boolean,
        compact: Boolean,
    ): Plan {
        val mode = if (output == null) {
            if (!compact) return Plan(null, !hasSavePath || legacyDataUri, legacyDataUri)
            when {
                hasSavePath -> "file"
                legacyDataUri -> "dataUri"
                else -> "image"
            }
        } else {
            if (!output.isJsonPrimitive || !output.asJsonPrimitive.isString) {
                throw McpToolArgException("output 必须是 image、dataUri 或 file")
            }
            output.asString
        }
        return when (mode) {
            "file" -> {
                if (!hasSavePath) throw McpToolArgException("output=file 需要 savePath")
                Plan(mode, image = false, dataUri = false)
            }
            "image", "dataUri" -> {
                if (output != null && (hasSavePath || hasSaveFormat)) {
                    throw McpToolArgException("指定 savePath 或 saveFormat 时，请使用 output=file")
                }
                Plan(mode, image = mode == "image", dataUri = mode == "dataUri")
            }
            else -> throw McpToolArgException("output 必须是 image、dataUri 或 file")
        }
    }

    fun checkSize(size: Long) {
        if (size > MAX_IMAGE_BYTES) throw McpToolArgException("截图过大，请使用 jpg 或 maxWidth 缩小尺寸")
    }

    /** Stops a large capture before it can grow the inline buffer or overwrite a destination. */
    class LimitedStream(private val target: OutputStream) : OutputStream() {
        var size = 0
            private set

        override fun write(value: Int) {
            checkSize(size.toLong() + 1)
            target.write(value)
            size++
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            checkSize(size.toLong() + length)
            target.write(bytes, offset, length)
            size += length
        }
    }

    fun response(
        plan: Plan,
        metadata: JsonObject,
        organized: JsonObject?,
        mimeType: String,
        encoded: String?,
    ): JsonObject {
        if (plan.name != null) metadata.addProperty("output", plan.name)
        if (plan.dataUri) metadata.addProperty("dataUri", "data:$mimeType;base64,${checkNotNull(encoded)}")
        return JsonObject().apply {
            if (organized != null) add("organized", organized)
            add("structuredContent", metadata)
            add("content", JsonArray().apply {
                if (plan.image) add(JsonObject().apply {
                    addProperty("type", "image")
                    addProperty("data", checkNotNull(encoded))
                    addProperty("mimeType", mimeType)
                })
                add(JsonObject().apply {
                    addProperty("type", "text")
                    // Full clients might still parse the original metadata from the text block.
                    addProperty("text", if (plan.name == null && !plan.dataUri) metadata.toString()
                        else "截图完成。截图信息见 structuredContent。")
                })
            })
        }
    }
}
