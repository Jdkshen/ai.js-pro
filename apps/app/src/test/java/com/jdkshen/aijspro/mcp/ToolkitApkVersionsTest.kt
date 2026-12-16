package com.jdkshen.aijspro.mcp

import com.google.gson.JsonObject
import com.android.apksig.ApkSigner
import com.jdkshen.aijspro.autojs.build.sign.KeyStoreGenerator
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ToolkitApkVersionsTest {
    @get:Rule val temp = TemporaryFolder()

    private fun fixture(version: Int, corrupt: Boolean = false, signed: Boolean = false): String {
        val id = ToolkitIo.fresh()
        val dir = temp.newFolder(id)
        File(dir, "workspace.json").writeText(ToolkitIo.json("workspaceId" to id).toString())
        val resources = TableBlock().apply {
            newPackage(0x7f, "com.example.release").getOrCreate("", "string", "title")
                .setValueAsString("版本$version")
            refreshFull()
        }
        val permission = if (version == 1) "INTERNET" else "ACCESS_NETWORK_STATE"
        val manifest = """<manifest xmlns:android="http://schemas.android.com/apk/res/android"
            package="com.example.release" android:versionCode="$version">
            <uses-permission android:name="android.permission.$permission" />
            <application />
            </manifest>""".trimIndent()
        val dex = ToolkitDexFixtures.assemble(dir, "sample", """
            .class public Lrelease/Version;
            .super Ljava/lang/Object;
            .method public static current()I
                .registers 1
                const/4 v0, 0x$version
                return v0
            .end method
        """.trimIndent())
        val apk = File(dir, "base.apk")
        val source = if (signed) File(dir, "unsigned.apk") else apk
        ZipOutputStream(source.outputStream()).use { out ->
            fun put(name: String, bytes: ByteArray) {
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
            val bytes = if (signed) ResXmlDocument().let { xml ->
                val root = xml.newElement("manifest")
                root.getOrCreateAttribute("package", 0).setValueAsString("com.example.release")
                root.getOrCreateNamespace("http://schemas.android.com/apk/res/android", "android")
                root.newElement("uses-sdk").getOrCreateAndroidAttribute("minSdkVersion", 0x0101020c).apply {
                    setType(0x10.toByte()); data = 24
                }
                root.newElement("uses-permission").getOrCreateAndroidAttribute("name", 0x01010003)
                    .setValueAsString("android.permission.$permission")
                root.newElement("application")
                xml.refreshFull()
                xml.bytes
            } else manifest.toByteArray()
            put("AndroidManifest.xml", bytes)
            put("assets/$version.txt", "v$version".toByteArray())
            put("classes.dex", if (corrupt) byteArrayOf(1, 2, 3) else dex)
            put("resources.arsc", if (corrupt) byteArrayOf(1, 2, 3) else resources.bytes)
        }
        if (signed) {
            val key = KeyStoreGenerator.generate("release-$version", "test", "CN")
            val config = ApkSigner.SignerConfig.Builder("release-$version", key.privateKey, key.certificateChain.toList()).build()
            ApkSigner.Builder(listOf(config)).setInputApk(source).setOutputApk(apk)
                .setV1SigningEnabled(false).setV2SigningEnabled(true).setV3SigningEnabled(true)
                .setMinSdkVersion(24).build().sign()
        }
        return id
    }

    private fun compare(before: String, after: String, area: String = "all", offset: Int = 0): JsonObject =
        McpApkToolkit(temp.root, temp.root, JsonObject()).call("apk_compare_versions",
            ToolkitIo.json("beforeWorkspaceId" to before, "afterWorkspaceId" to after,
                "area" to area, "limit" to 1, "offset" to offset)).getAsJsonObject("data")

    @Test fun reportsKnownChangesInIndependentSnapshotsAndPagesEachSection() {
        val first = fixture(1)
        val second = fixture(2)
        val beforeHash = ToolkitIo.sha(File(temp.root, "$first/base.apk"))
        val report = compare(first, second)
        val sections = report.getAsJsonObject("sections")
        assertFalse(report.getAsJsonObject("before").get("verified").asBoolean)
        assertFalse(sections.getAsJsonObject("signature").get("complete").asBoolean)
        val permissions = sections.getAsJsonObject("permissions")
        assertEquals(1, permissions.get("added").asInt)
        assertEquals(1, permissions.get("removed").asInt)
        assertEquals(1, permissions.get("nextOffset").asInt)
        val next = compare(first, second, "permissions", 1).getAsJsonObject("sections").getAsJsonObject("permissions")
        assertEquals("removed", next.getAsJsonArray("items")[0].asJsonObject.get("kind").asString)
        assertTrue(next.get("nextOffset").isJsonNull)
        assertEquals(1, sections.getAsJsonObject("entries").get("removed").asInt)
        for (area in listOf("methods", "resources")) {
            val detail = sections.getAsJsonObject(area)
            assertTrue(detail.toString(), detail.get("complete").asBoolean)
            assertEquals(detail.toString(), 1, detail.get("changed").asInt)
        }
        assertEquals(beforeHash, ToolkitIo.sha(File(temp.root, "$first/base.apk")))
    }

    @Test fun unreadableTablesAndDexNeverImplyRemoval() {
        val sections = compare(fixture(1), fixture(2, corrupt = true)).getAsJsonObject("sections")
        for (area in listOf("methods", "resources")) {
            val detail = sections.getAsJsonObject(area)
            assertFalse(detail.get("complete").asBoolean)
            assertTrue(detail.get("removed").isJsonNull)
            assertTrue(detail.get("added").isJsonNull)
            assertEquals(0, detail.getAsJsonArray("items").size())
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun sameWorkspaceDoesNotRepresentTwoReleases() {
        val id = ToolkitIo.fresh()
        compare(id, id)
    }

    @Test fun binaryManifestAndTwoDifferentRealTestCertificates() {
        val report = compare(fixture(1, signed = true), fixture(2, signed = true))
        val before = report.getAsJsonObject("before")
        val after = report.getAsJsonObject("after")
        assertTrue(before.toString(), before.get("verified").asBoolean)
        assertTrue(after.toString(), after.get("verified").asBoolean)
        assertNotEquals(before.get("certificateSha256"), after.get("certificateSha256"))
        val sections = report.getAsJsonObject("sections")
        for (area in listOf("permissions", "signature")) {
            val delta = sections.getAsJsonObject(area)
            assertTrue(delta.toString(), delta.get("complete").asBoolean)
            assertEquals(1, delta.get("added").asInt)
            assertEquals(1, delta.get("removed").asInt)
        }
    }
}
