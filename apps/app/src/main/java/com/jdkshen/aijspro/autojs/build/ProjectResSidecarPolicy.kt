package com.jdkshen.aijspro.autojs.build

import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale

/** Validates compiled project resources against the resource table shipped in the standalone APK. */
object ProjectResSidecarPolicy {

    const val SIDECAR_NAME = "project-res.json"
    const val APK_NAME = "project-res.apk"

    enum class Action { KEEP, DROP }

    data class Decision(val action: Action, val reason: String, val expectedDigest: String?, val actualDigest: String?)
    data class HostTableRename(val originalPackage: String, val templateDigest: String, val renamedDigest: String)

    /**
     * Only rewrite the fixed-size package name in a single 0x7f table. All resource IDs,
     * offsets, and values stay byte-for-byte identical.
     */
    @JvmStatic
    fun renameHostTable(data: ByteArray, packageName: String): HostTableRename? {
        val newName = packageName.toByteArray(Charsets.UTF_16LE)
        if (newName.isEmpty() || newName.size > 254 || '\u0000' in packageName || data.size < 12) return null
        val table = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val headerSize = table.getShort(2).toInt() and 0xffff
        if (table.getShort(0).toInt() != 0x0002 || headerSize !in 12..data.size ||
            table.getInt(4) != data.size || table.getInt(8) != 1) return null
        var offset = headerSize
        var nameOffset = -1
        while (offset < data.size) {
            if (data.size - offset < 8) return null
            val chunkHeader = table.getShort(offset + 2).toInt() and 0xffff
            val chunkSize = table.getInt(offset + 4)
            if (chunkHeader < 8 || chunkSize < chunkHeader || chunkSize > data.size - offset) return null
            if (table.getShort(offset).toInt() == 0x0200) {
                if (nameOffset >= 0 || chunkHeader < 268 || table.getInt(offset + 8) != 0x7f) return null
                nameOffset = offset + 12
            }
            offset += chunkSize
        }
        if (nameOffset < 0) return null
        var end = nameOffset
        while (end < nameOffset + 256 && (data[end] != 0.toByte() || data[end + 1] != 0.toByte())) end += 2
        if (end == nameOffset) return null
        val original = String(data, nameOffset, end - nameOffset, Charsets.UTF_16LE)
        val originalDigest = digest(data)
        data.fill(0, nameOffset, nameOffset + 256)
        newName.copyInto(data, nameOffset)
        return HostTableRename(original, originalDigest, digest(data))
    }

    @JvmStatic
    fun rebasedSidecar(
        text: String?, templateDigest: String?, finalDigest: String?, rename: HostTableRename?
    ): String? {
        if (text == null || rename == null || templateDigest != rename.templateDigest ||
            finalDigest != rename.renamedDigest || templateDigest == finalDigest) return null
        return try {
            val json = JSONObject(text)
            val expected = json.opt("appResourcesSha256") as? String ?: return null
            if (!expected.equals(templateDigest, ignoreCase = true)) return null
            json.put("appResourcesSha256", finalDigest).toString()
        } catch (_: org.json.JSONException) {
            null
        }
    }

    // 从 sidecar 文本里取「宿主 resources.arsc 的 sha256」。生成器写的是这个语义，但键名历史上变过，
    // 所以按「键名含 sha256 且含 arsc/resources」的宽容规则取，取不到就是未知（⇒ KEEP）。
    @JvmStatic
    fun extractHostDigest(sidecarText: String?): String? {
        if (sidecarText.isNullOrBlank()) return null
        val keyed = Regex("\"([A-Za-z0-9_]*sha256[A-Za-z0-9_]*)\"\\s*:\\s*\"([0-9a-fA-F]{64})\"")
            .findAll(sidecarText)
            .firstOrNull { match ->
                val key = match.groupValues[1].lowercase(Locale.ROOT)
                key.contains("arsc") || key.contains("resource") || key.contains("host")
            }
        if (keyed != null) return keyed.groupValues[2].lowercase(Locale.ROOT)
        // 兜底：只有 64 位 hex 也能用（sidecar 很小，且只记这一个摘要）
        return Regex("\"([0-9a-fA-F]{64})\"").find(sidecarText)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
    }

    @JvmStatic
    fun sha256(file: File?): String? = try {
        if (file == null || !file.isFile) null else digest(file.readBytes())
    } catch (error: Throwable) {
        null
    }

    private fun digest(data: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(data)
        val out = StringBuilder(hash.size * 2)
        forEachHex(hash, out)
        return out.toString()
    }

    private fun forEachHex(hash: ByteArray, out: StringBuilder) {
        for (byte in hash) {
            val value = byte.toInt() and 0xff
            out.append(Character.forDigit(value shr 4, 16)).append(Character.forDigit(value and 0xf, 16))
        }
    }

    /**
     * 摘要直接比较版：actual 由调用方取（打包端用 CompiledProjectResources.hostResourcesSha256OrNull
     * 于**宿主 APK**，即运行期同一算法；本类不再自己算宿主摘要，避免第二份派生）。
     */
    @JvmStatic
    fun decide(expectedDigest: String?, actualDigest: String?): Decision {
        if (expectedDigest.isNullOrBlank()) {
            return Decision(Action.KEEP, "sidecar 里没有可用的宿主摘要 ⇒ 判不出来，保持原样", null, null)
        }
        if (actualDigest.isNullOrBlank()) {
            return Decision(Action.KEEP, "取不到产物宿主摘要 ⇒ 判不出来，保持原样", expectedDigest, null)
        }
        return if (expectedDigest.equals(actualDigest, ignoreCase = true)) {
            Decision(Action.KEEP, "摘要一致（" + actualDigest.take(12) + "…）⇒ 原样保留", expectedDigest, actualDigest)
        } else {
            Decision(
                Action.DROP,
                "样例资源包是按别的宿主编的（期望 " + expectedDigest.take(12) + "… / 产物宿主 " + actualDigest.take(12) + "…）⇒ 丢掉该 apk+json",
                expectedDigest, actualDigest
            )
        }
    }

    /**
     * @param sidecar  样例的 project-res.json（可空：缺 sidecar ⇒ 判不出来 ⇒ KEEP）
     * @param hostArsc 产物宿主的 resources.arsc（打包工作区里那份；可空 ⇒ KEEP）
     */
    @JvmStatic
    fun decide(sidecar: File?, hostArsc: File?): Decision {
        val expected = try {
            extractHostDigest(sidecar?.takeIf { it.isFile }?.readText())
        } catch (error: Throwable) {
            null
        }
        if (expected == null) {
            return Decision(Action.KEEP, "sidecar 里没有可用的宿主摘要 ⇒ 判不出来，保持原样", null, null)
        }
        val actual = sha256(hostArsc)
        if (actual == null) {
            return Decision(Action.KEEP, "读不到产物宿主的 resources.arsc ⇒ 判不出来，保持原样", expected, null)
        }
        return if (expected.equals(actual, ignoreCase = true)) {
            Decision(Action.KEEP, "摘要一致（"+ actual.substring(0, 12) + "…）⇒ 原样保留", expected, actual)
        } else {
            Decision(
                Action.DROP,
                "样例资源包是按别的宿主编的（期望 " + expected.substring(0, 12) + "… / 产物宿主 " + actual.substring(0, 12) + "…）⇒ 丢掉该 apk+json",
                expected, actual
            )
        }
    }

    /** 在样例目录里找同名的 sidecar/apk。 */
    @JvmStatic
    fun apkFor(sidecar: File?): File? = sidecar?.let { File(it.parentFile, APK_NAME) }
}
