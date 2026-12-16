package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import com.reandroid.xml.XMLDocument
import java.io.File
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Read-only release comparison. Input files are immutable base.apk snapshots under the toolkit locks. */
internal object ToolkitApkVersions {
    private val areas = listOf("permissions", "signature", "entries", "resources", "methods")
    private val permissionTags = listOf("uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m", "permission")
    private val hex = "0123456789abcdef".toCharArray()

    private class Scan {
        val values = linkedMapOf<String, String>()
        var problem: String? = null
        private var chars = 0
        fun add(key: String, value: String) {
            ToolkitIo.ensureActive()
            chars += key.length + value.length
            require(key.length <= 2048 && chars <= 6 * 1024 * 1024 && values.size < 50_000) { "达到扫描条目或文本预算" }
            require(key !in values) { "存在同名项目，停止扫描以避免覆盖" }
            values[key] = value
        }
    }

    fun compare(before: File, after: File, args: JsonObject): JsonObject {
        val area = args.tString("area", "all")
        require(area == "all" || area in areas) { "area 可选 all、permissions、signature、entries、resources、methods" }
        val offset = args.tInt("offset", 0)
        val limit = args.tInt("limit", 10, 1, 40)
        val selected = if (area == "all") areas else listOf(area)
        val sections = JsonObject()
        val verification = if ("signature" in selected) listOf(before, after).map {
            ToolkitIo.ensureActive()
            ToolkitApkVerifier.inspect(it)
        } else emptyList()
        var complete = true
        for (part in selected) {
            val left = scan(before, part, verification.getOrNull(0))
            val right = scan(after, part, verification.getOrNull(1))
            val result = delta(left, right, offset, limit)
            if (!result.get("complete").asBoolean) complete = false
            sections.add(part, result)
        }
        return ToolkitIo.json(
            "before" to summary(before, args.tString("beforeWorkspaceId"), verification.getOrNull(0)),
            "after" to summary(after, args.tString("afterWorkspaceId"), verification.getOrNull(1)),
            "area" to area, "complete" to complete, "sections" to sections,
            "scope" to "原始 APK 快照。权限按 Manifest 声明，归档按大小、CRC32 与压缩方式，资源按名称和配置，方法按签名和方法文本 SHA-256。未测试可安装性或行为。",
            "warning" to if (complete) null else "部分区域扫描不完整，相关区域只报告双方均读取到的值变化，新增和删除数量未知。"
        )
    }

    private fun summary(file: File, id: String, report: JsonObject?): JsonObject {
        val result = ToolkitIo.json("workspaceId" to id, "sizeBytes" to file.length(),
            "sha256" to (report?.getAsJsonObject("file")?.get("sha256") ?: ToolkitIo.sha(file)))
        if (report != null) {
            val manifest = report.getAsJsonObject("manifest")
            for (key in listOf("package", "versionName", "versionCode", "minSdk", "targetSdk")) result.add(key, manifest.get(key))
            val signature = report.getAsJsonObject("signature")
            result.add("verificationStatus", signature.get("status"))
            result.add("verified", signature.get("verified"))
            val certs = signature.getAsJsonArray("certificates")
            result.add("certificateSha256", JsonArray().apply {
                certs.take(32).forEach { add(it.asJsonObject.get("sha256")) }
            })
            result.addProperty("certificatesTruncated", certs.size() > 32)
        }
        return result
    }

    private fun scan(file: File, area: String, report: JsonObject?): Scan {
        val scan = Scan()
        try {
            ZipFile(file).use { zip ->
                when (area) {
                    "permissions" -> permissions(scan, ToolkitIo.read(zip.getInputStream(
                        requireNotNull(zip.getEntry("AndroidManifest.xml")) { "缺少 AndroidManifest.xml" }), 4 * 1024 * 1024))
                    "entries" -> for (entry in zip.entries()) {
                        scan.add(entry.name, "size=${entry.size} crc32=${entry.crc.toString(16)} method=${entry.method}")
                    }
                    "signature" -> {
                        val result = requireNotNull(report).getAsJsonObject("signature")
                        val status = result.get("status").asString
                        scan.add("verificationStatus", status)
                        scan.add("verified", result.get("verified").toString())
                        for (cert in result.getAsJsonArray("certificates")) {
                            val item = cert.asJsonObject
                            scan.add(item.get("sha256").asString, item.getAsJsonArray("schemes").map { it.asString }.sorted().joinToString())
                        }
                        if (status != "valid") scan.problem = "验签未通过或不可用，请用 apk_verify 核对详细报告。"
                    }
                    "resources" -> resources(scan, zip)
                    "methods" -> methods(scan, zip)
                }
            }
        } catch (cancel: InterruptedIOException) {
            throw cancel
        } catch (error: Exception) {
            scan.problem = (error.message ?: error.javaClass.simpleName).take(240)
        } catch (error: LinkageError) {
            scan.problem = "解析组件不可用：" + error.javaClass.simpleName
        }
        return scan
    }

    private fun permissions(scan: Scan, bytes: ByteArray) {
        fun add(tag: String, name: String?, maxSdk: String?, flags: String?) {
            require(!name.isNullOrBlank() && !name.startsWith("@")) { "权限名缺失或未解析" }
            scan.add("$tag/$name", "maxSdkVersion=${maxSdk.orEmpty()} flags=${flags.orEmpty()}")
        }
        if (ToolkitResources.isBinaryXml(bytes)) {
            val root = ResXmlDocument().apply { readBytes(bytes.inputStream()) }.documentElement
            require(root != null && root.name == "manifest") { "清单根节点无效" }
            for (tag in permissionTags) for (element in root.listElements(tag)) {
                add(tag, element.searchAttributeByName("name")?.valueAsString,
                    element.searchAttributeByName("maxSdkVersion")?.valueAsString,
                    element.searchAttributeByName("usesPermissionFlags")?.valueAsString)
            }
        } else {
            val text = ToolkitIo.text(bytes)
            ToolkitResources.safeXml(text)
            val root = XMLDocument.load(text).documentElement
            require(root != null && root.name == "manifest") { "清单根节点无效" }
            for (element in root.childElementList.filter { it.name in permissionTags }) {
                val attrs = element.attributes.asSequence().associate { it.name.substringAfter(':') to it.valueAsString }
                add(element.name, attrs["name"], attrs["maxSdkVersion"], attrs["usesPermissionFlags"])
            }
        }
    }

    private fun resources(scan: Scan, zip: ZipFile) {
        val entry = zip.getEntry("resources.arsc") ?: return
        val resources = ToolkitResources(ToolkitIo.read(zip.getInputStream(entry), 24 * 1024 * 1024))
        for (resource in resources.table.getResources()) for (value in resource) {
            if (value.isNull) continue
            val variant = ToolkitResources.publicVariant(value.resConfig.qualifiers)
            val key = "${value.packageBlock.name}:${value.typeName}/${value.name}[$variant]"
            val content = if (value.isComplex) resources.xml(value)
                else value.valueAsString ?: value.resValue?.toString() ?: resources.xml(value)
            scan.add(key, content)
        }
    }

    private fun methods(scan: Scan, zip: ZipFile) {
        val digest = MessageDigest.getInstance("SHA-256")
        var remaining = 48L * 1024 * 1024
        for (entry in zip.entries().asSequence().filter { ToolkitApkTargets.isDex(it.name) }.sortedBy { it.name }) {
            require(entry.size in 1..remaining) { "DEX 解压预算为 48 MiB" }
            val bytes = ToolkitIo.read(zip.getInputStream(entry), remaining.toInt())
            remaining -= bytes.size
            val dex = ToolkitDex(bytes)
            for (definition in ToolkitDexSupport.dexFile(dex).classes) {
                ToolkitIo.ensureActive()
                val text = ToolkitDexSupport.renderClass(dex, definition)
                var signature: String? = null
                var count = 0
                for (line in text.lineSequence()) {
                    if (line.startsWith(".method ")) {
                        signature = definition.type + "->" + line.trimEnd().substringAfterLast(' ')
                        digest.reset()
                    }
                    if (signature != null) {
                        digest.update(line.toByteArray())
                        digest.update(10.toByte())
                        if (line.trimEnd() == ".end method") {
                            scan.add(signature, buildString(64) {
                                for (byte in digest.digest()) {
                                    append(hex[(byte.toInt() ushr 4) and 15])
                                    append(hex[byte.toInt() and 15])
                                }
                            })
                            signature = null
                            count++
                        }
                    }
                }
                require(count == definition.methods.count() && signature == null) { "方法解析不完整" }
            }
        }
    }

    private fun delta(before: Scan, after: Scan, offset: Int, limit: Int): JsonObject {
        val complete = before.problem == null && after.problem == null
        val a = before.values
        val b = after.values
        val items = arrayListOf<JsonObject>()
        var added = 0
        var removed = 0
        var changed = 0
        val keys = if (complete) a.keys + b.keys else a.keys.intersect(b.keys)
        for (key in keys.sorted()) {
            val old = a[key]
            val new = b[key]
            if (old == new) continue
            val kind = when {
                old == null -> { added++; "added" }
                new == null -> { removed++; "removed" }
                else -> { changed++; "changed" }
            }
            if (added + removed + changed > offset && items.size < limit) {
                items += ToolkitIo.json("key" to key, "kind" to kind,
                    "before" to old?.take(320), "after" to new?.take(320),
                    "valueTruncated" to ((old?.length ?: 0) > 320 || (new?.length ?: 0) > 320))
            }
        }
        val total = added + removed + changed
        return ToolkitIo.json("complete" to complete, "beforeScanned" to a.size, "afterScanned" to b.size,
            "beforeWarning" to before.problem, "afterWarning" to after.problem,
            "added" to added.takeIf { complete }, "removed" to removed.takeIf { complete }, "changed" to changed,
            "reported" to total, "offset" to offset, "items" to items,
            "nextOffset" to (offset + items.size).takeIf { it < total })
    }
}
