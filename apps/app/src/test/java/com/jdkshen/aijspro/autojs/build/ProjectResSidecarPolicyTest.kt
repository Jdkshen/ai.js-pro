package com.jdkshen.aijspro.autojs.build

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** task-131 批次 A：样例资源包与产物宿主的摘要判定（摘不出来就 KEEP，确定不同才 DROP）。 */
class ProjectResSidecarPolicyTest {
    @get:Rule val temp = TemporaryFolder()

    private fun sidecar(name: String, body: String): File {
        val dir = temp.newFolder(name)
        val file = File(dir, ProjectResSidecarPolicy.SIDECAR_NAME)
        file.writeText(body)
        return file
    }

    private fun arsc(name: String, body: String): File {
        val file = File(temp.newFolder(name), "resources.arsc")
        file.writeBytes(body.toByteArray())
        return file
    }

    @Test fun extractsDigestTolerantly() {
        val digest = "a".repeat(64)
        assertEquals(digest, ProjectResSidecarPolicy.extractHostDigest("{\"appResourcesSha256\":\"" + digest + "\"}"))
        assertEquals(digest, ProjectResSidecarPolicy.extractHostDigest("{\"hostResourcesArscSha256\":\"" + digest + "\"}"))
        assertEquals(digest, ProjectResSidecarPolicy.extractHostDigest("{\"whatever\":\"" + digest + "\"}"))
        assertNull(ProjectResSidecarPolicy.extractHostDigest("{\"versionCode\":3}"))
        assertNull(ProjectResSidecarPolicy.extractHostDigest(null))
        assertNull(ProjectResSidecarPolicy.extractHostDigest(""))
    }

    @Test fun equalDigestKeepsEverything() {
        val arsc = arsc("host-ok", "arsc-bytes")
        val digest = ProjectResSidecarPolicy.sha256(arsc)!!
        val sidecar = sidecar("keep", "{\"appResourcesSha256\":\"" + digest + "\"}")
        val decision = ProjectResSidecarPolicy.decide(sidecar, arsc)
        assertEquals(ProjectResSidecarPolicy.Action.KEEP, decision.action)
        assertEquals(digest, decision.expectedDigest)
    }

    @Test fun differentDigestDropsThePair() {
        val arsc = arsc("host-new", "arsc-bytes-v2")
        val sidecar = sidecar("drop", "{\"appResourcesSha256\":\"" + "b".repeat(64) + "\"}")
        val decision = ProjectResSidecarPolicy.decide(sidecar, arsc)
        assertEquals(ProjectResSidecarPolicy.Action.DROP, decision.action)
        assertEquals(ProjectResSidecarPolicy.APK_NAME, ProjectResSidecarPolicy.apkFor(sidecar)!!.name)
    }

    private fun resourceTable(id: Int = 0x7f): ByteArray {
        val table = ByteBuffer.allocate(304).order(ByteOrder.LITTLE_ENDIAN)
        table.putShort(0x0002).putShort(12).putInt(304).putInt(1)
        table.putShort(0x0200).putShort(284).putInt(292).putInt(id)
        table.put("com.jdkshen.aijspro.inrt".toByteArray(Charsets.UTF_16LE))
        table.putInt(300, 0x7f01005a)
        return table.array()
    }

    @Test fun preservesPackLinkedToExactTemplateAfterNameOnlyRewrite() {
        val table = resourceTable()
        val original = table.copyOf()
        val renamed = ProjectResSidecarPolicy.renameHostTable(table, "com.example.chess")!!
        assertEquals("com.jdkshen.aijspro.inrt", renamed.originalPackage)
        assertArrayEquals(original.copyOfRange(0, 24), table.copyOfRange(0, 24))
        assertArrayEquals(original.copyOfRange(280, original.size), table.copyOfRange(280, table.size))
        assertNotEquals(renamed.templateDigest, renamed.renamedDigest)

        val sidecar = """{"appResourcesSha256":"${renamed.templateDigest}","resourcePackageName":"com.jdkshen.aijspro.inrt.feature","compiler":"android-aapt2"}"""
        val result = ProjectResSidecarPolicy.rebasedSidecar(sidecar, renamed.templateDigest, renamed.renamedDigest, renamed)!!
        val output = JSONObject(result)
        assertEquals(renamed.renamedDigest, output.getString("appResourcesSha256"))
        assertEquals("com.jdkshen.aijspro.inrt.feature", output.getString("resourcePackageName"))
        assertEquals("android-aapt2", output.getString("compiler"))
    }

    @Test fun rejectsOtherSourceTablesLaterChangesAndLegacyDigestGuess() {
        val renamed = ProjectResSidecarPolicy.renameHostTable(resourceTable(), "com.example.chess")!!
        val exact = """{"appResourcesSha256":"${renamed.templateDigest}"}"""
        val unknown = """{"hostResourcesArscSha256":"${renamed.templateDigest}"}"""
        val wrong = "e".repeat(64)
        assertNull(ProjectResSidecarPolicy.rebasedSidecar(exact, wrong, renamed.renamedDigest, renamed))
        assertNull(ProjectResSidecarPolicy.rebasedSidecar(exact, renamed.templateDigest, wrong, renamed))
        assertNull(ProjectResSidecarPolicy.rebasedSidecar(unknown, renamed.templateDigest, renamed.renamedDigest, renamed))
        assertNull(ProjectResSidecarPolicy.rebasedSidecar(exact.replace(renamed.templateDigest, wrong),
            renamed.templateDigest, renamed.renamedDigest, renamed))
        assertNull(ProjectResSidecarPolicy.renameHostTable(resourceTable(0x7e), "com.example.chess"))
        assertNull(ProjectResSidecarPolicy.renameHostTable(resourceTable().copyOf(260), "com.example.chess"))
    }

    @Test fun customTemplateNeverWritesTruncatedNameOrInvalidPackageHeader() {
        val table = resourceTable(0x7e)
        val original = table.copyOf()
        assertFalse(ApkBuilder.rewriteFirstResourcePackage(table, "a".repeat(128)))
        assertArrayEquals(original, table)
        assertFalse(ApkBuilder.rewriteFirstResourcePackage(table.copyOf(290), "com.test"))
        val broken = original.copyOf().apply { this[14] = 8; this[15] = 0 }
        assertFalse(ApkBuilder.rewriteFirstResourcePackage(broken, "com.test"))
        assertTrue(ApkBuilder.rewriteFirstResourcePackage(table, "com.test"))
        assertEquals("com.test", String(table, 24, 16, Charsets.UTF_16LE))
    }

    @Test fun unknownNeverDrops() {
        val arsc = arsc("host-any", "x")
        assertEquals(ProjectResSidecarPolicy.Action.KEEP,
            ProjectResSidecarPolicy.decide(sidecar("no-digest", "{\"versionCode\":1}"), arsc).action)
        assertEquals(ProjectResSidecarPolicy.Action.KEEP,
            ProjectResSidecarPolicy.decide(null, arsc).action)
        val digest = "c".repeat(64)
        val withDigest = sidecar("no-arsc", "{\"appResourcesSha256\":\"" + digest + "\"}")
        assertEquals(ProjectResSidecarPolicy.Action.KEEP,
            ProjectResSidecarPolicy.decide(withDigest, null).action)
        assertEquals(ProjectResSidecarPolicy.Action.KEEP,
            ProjectResSidecarPolicy.decide(withDigest, File(temp.root, "missing.arsc")).action)
    }
}
