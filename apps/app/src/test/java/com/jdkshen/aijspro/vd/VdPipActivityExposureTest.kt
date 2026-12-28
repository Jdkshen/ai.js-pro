package com.jdkshen.aijspro.vd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** SEC-02: VdPipActivity must not be reachable from other apps (exported=false). */
class VdPipActivityExposureTest {
    private val android = "http://schemas.android.com/apk/res/android"

    private fun locate(relative: String): File {
        val direct = File(relative)
        if (direct.isFile) return direct
        val fallback = File("apps/app/$relative")
        if (fallback.isFile) return fallback
        error("missing test input: $relative (cwd=${File("").absolutePath})")
    }

    private fun sourceSetManifests(): List<File> {
        val main = locate("src/main/AndroidManifest.xml")
        val src = main.parentFile.parentFile
        return src.listFiles { child -> child.isDirectory && File(child, "AndroidManifest.xml").isFile }
            ?.map { File(it, "AndroidManifest.xml") }
            ?.sortedBy { it.path }
            ?: emptyList()
    }

    private fun activities(file: File): List<Element> {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        val nodes = factory.newDocumentBuilder().parse(file).getElementsByTagName("activity")
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun name(activity: Element) = activity.getAttributeNS(android, "name")

    @Test fun notificationPreviewUsesAPrivateOpaqueTaskWithNoDirectDisplayControls() {
        val activity = activities(locate("src/main/AndroidManifest.xml"))
            .single { name(it).endsWith(".vd.VdPreviewActivity") }
        assertEquals("false", activity.getAttributeNS(android, "exported"))
        assertEquals("true", activity.getAttributeNS(android, "excludeFromRecents"))
        assertEquals("singleTask", activity.getAttributeNS(android, "launchMode"))
        assertTrue(activity.getAttributeNS(android, "taskAffinity").endsWith(".vdpreview"))
        assertEquals("@style/AppTheme", activity.getAttributeNS(android, "theme"))
        assertEquals(0, activity.getElementsByTagName("intent-filter").length)
        val folder = "src/main/java/com/jdkshen/aijspro/vd"
        val host = locate("$folder/VdPreviewActivity.kt").readText()
        assertTrue(host.contains("VdFloatingPreview.hostVisible(viewport)"))
        assertTrue(host.contains("VdFloatingPreview.hostStopped(viewport)"))
        assertTrue(host.contains("VdFloatingPreview.focusSlot(slot)"))
        assertFalse(host.contains("VdHost."))
        assertFalse(host.contains("TYPE_APPLICATION_OVERLAY"))
        val service = locate("$folder/VdKeepAliveService.kt").readText()
        assertTrue(service.contains("Intent(this, VdPreviewActivity::class.java)"))
        assertTrue(service.contains("PendingIntent.FLAG_IMMUTABLE"))
        assertTrue(service.contains(".setContentIntent(preview)"))
        assertTrue(service.contains(".setGroup(CHANNEL)"))
        assertFalse(service.contains("startActivity("))
    }

    @Test fun previewActivityIsPrivateAndKeepsPictureInPicture() {
        val activity = activities(locate("src/main/AndroidManifest.xml"))
            .single { name(it).endsWith(".vd.VdPipActivity") }
        assertEquals("false", activity.getAttributeNS(android, "exported"))
        assertEquals("true", activity.getAttributeNS(android, "supportsPictureInPicture"))
        assertEquals("singleTask", activity.getAttributeNS(android, "launchMode"))
        assertTrue(activity.getElementsByTagName("intent-filter").length == 0)
    }

    @Test fun noOverlayManifestReExportsThePreviewActivity() {
        val main = locate("src/main/AndroidManifest.xml").canonicalFile
        var mainDeclarations = 0
        for (file in sourceSetManifests()) {
            for (activity in activities(file)) {
                if (!name(activity).endsWith("VdPipActivity")) continue
                assertNotEquals("overlay re-exports VdPipActivity: " + file,
                    "true", activity.getAttributeNS(android, "exported"))
                if (file.canonicalFile == main) mainDeclarations++
            }
        }
        assertEquals("main manifest must declare VdPipActivity exactly once", 1, mainDeclarations)
    }

    @Test fun activityHasNoDirectStartPathOrShellLaunchBranch() {
        val source = locate("src/main/java/com/jdkshen/aijspro/vd/VdPipActivity.kt").readText()
        assertFalse(source.contains("Direct shell launches do not own a display"))
        assertFalse(source.contains("VdHost.startSized(w, h, dpi, false)"))
        val onCreate = source.substringAfter("override fun onCreate(", "")
            .substringBefore("private fun acceptIntent(")
        assertTrue("onCreate must reject launches without a pending request token",
            onCreate.contains("if (!matchesPending(intent))"))
    }
}
