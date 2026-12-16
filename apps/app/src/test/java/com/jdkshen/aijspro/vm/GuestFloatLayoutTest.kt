package com.jdkshen.aijspro.vm

import com.jdkshen.aijspro.vm.GuestFloatLayout.Point
import com.jdkshen.aijspro.vm.GuestFloatLayout.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GuestFloatLayoutTest {
    @Test fun resizeStillChangesTallGuestInLandscape() {
        val area = Size(760, 360)
        val screen = Size(1080, 2400)
        val small = GuestFloatLayout.preset(area, 44, screen, false)
        val large = GuestFloatLayout.preset(area, 44, screen, true)
        assertTrue(small.image.width < large.image.width && small.image.height < large.image.height)
        assertTrue(large.outer.height <= area.height)
    }

    @Test fun landscapeFrameKeepsRatioAndReservesToolbar() {
        val bounds = GuestFloatLayout.fit(Size(360, 760), 240, 44, Size(800, 600))
        assertEquals(Size(240, 180), bounds.image)
        assertEquals(Size(240, 224), bounds.outer)
    }

    @Test fun veryTallImageFitsUnderFullWidthToolbarOnRotation() {
        val bounds = GuestFloatLayout.fit(Size(760, 360), 700, 44, Size(1080, 2400))
        assertEquals(Size(142, 316), bounds.image)
        assertEquals(Size(220, 360), bounds.outer)
    }

    @Test fun mapActualImagePixelsEvenWithDownsampledBitmap() {
        val guest = Size(1080, 2400)
        val image = Size(270, 600)
        assertEquals(Point(540, 1200), GuestFloatLayout.hit(image, guest, 135f, 300f))
        assertEquals(Point(1079, 2399), GuestFloatLayout.hit(image, guest, 269.99f, 599.99f))
        assertNull(GuestFloatLayout.hit(image, guest, -1f, 0f))
        assertNull(GuestFloatLayout.hit(image, guest, 270f, 4f))
        assertNull(GuestFloatLayout.hit(image, guest, 1f, 600f))
        assertNull(GuestFloatLayout.hit(image, guest, Float.NaN, 10f))
    }

    @Test fun dragAndResizeNeverStrandButtonsOffScreen() {
        for (area in listOf(Size(160, 256), Size(1080, 2200), Size(2000, 800))) {
            for (src in listOf(Size(800, 600), Size(400, 4096), Size(1440, 3200))) {
                for (requested in listOf(32, 260, 4000)) {
                    val box = GuestFloatLayout.fit(area, requested, 48, src)
                    assertTrue(box.outer.width <= area.width && box.outer.height <= area.height)
                    assertTrue(box.image.width <= box.outer.width && box.image.height == box.outer.height - 48)
                    assertTrue(abs(box.image.width * src.height - box.image.height * src.width) <=
                        maxOf(src.width, src.height))
                    val point = GuestFloatLayout.clamp(area, box.outer, 4000, -40)
                    assertEquals(Point(area.width - box.outer.width, 0), point)
                }
            }
        }
    }
}
