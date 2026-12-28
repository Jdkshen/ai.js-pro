package com.jdkshen.aijspro.vd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** FLT-06: hide() must remember the docked placement, never a mid-drag horizontal value. */
class VdFloatingHidePlacementTest {
    @Test fun midDragPlacementIsDockedBeforeItIsRemembered() {
        val mid = VdFloatingLayout.Placement(scale = .54f, horizontal = .37f, vertical = .6f)
        val saved = VdFloatingPreview.savedPlacement(mid)
        assertEquals(0f, saved.horizontal)
        assertEquals(.6f, saved.vertical)
        assertEquals(1f, VdFloatingPreview.savedPlacement(mid.copy(horizontal = .51f)).horizontal)
        assertFalse("opening again always shows a preview",
            VdFloatingPreview.savedPlacement(mid.copy(collapsed = true)).collapsed)
    }

    @Test fun tiledAndAlreadyDockedPlacementsAreUnchanged() {
        val tiled = VdFloatingLayout.initial(2)
        assertEquals("a tiled window keeps its column", tiled, VdFloatingPreview.savedPlacement(tiled))
        val docked = VdFloatingLayout.Placement(scale = .54f, horizontal = 0f, vertical = .2f)
        assertEquals(docked, VdFloatingPreview.savedPlacement(docked))
        assertEquals(docked, VdFloatingPreview.savedPlacement(docked.copy(collapsed = true)))
    }

    @Test fun hideDismissesTheWindowBeforeItSavesTheDockedPlacement() {
        val source = locate("src/main/java/com/jdkshen/aijspro/vd/VdFloatingPreview.kt").readText()
        val hide = source.substringAfter("fun hide(reason: String = ", "")
            .substringBefore("fun receipt(")
        val dismiss = hide.indexOf("window.dismiss()")
        val save = hide.indexOf("placements[slot] = savedPlacement(window.placement)")
        assertTrue("hide must dismiss before saving", dismiss >= 0 && save > dismiss)
        assertFalse("hide no longer saves the pre-dismiss placement",
            hide.contains("placements[slot] = window.placement.copy(collapsed = false)"))
    }

    private fun locate(relative: String): File {
        val direct = File(relative)
        if (direct.isFile) return direct
        val fallback = File("apps/app/$relative")
        if (fallback.isFile) return fallback
        error("missing test input: $relative (cwd=${File("").absolutePath})")
    }
}
