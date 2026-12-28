package com.jdkshen.aijspro.vd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class VdFloatingLayoutTest {
    private val size = VdSize.resolve(720, 1591, 320, -1, -1, -1)
    private val normal = VdFloatingLayout.Placement()
    private fun layout(p: VdFloatingLayout.Placement) = VdFloatingLayout.fit(1080, 2100, 3f, size, p)

    @Test fun miniOnlyOwnsLowerCornersAndNeverStealsInteractiveBodyTaps() {
        val mini = layout(normal)
        assertEquals(-1, mini.previewCorner(22f, mini.height - 22f, 3f))
        assertEquals(1, mini.previewCorner(mini.width - 22f, mini.height - 22f, 3f))
        assertEquals(null, mini.previewCorner(mini.width / 2f, mini.height - 1f, 3f))
        assertEquals(null, mini.previewCorner(1f, 1f, 3f))
        val screen = layout(normal.zoom())
        assertEquals(null, screen.previewCorner(1f, screen.height - 2f, 3f))
    }

    @Test fun resizeTracksActualCornerIncludingToolbarOnReversal() {
        for (source in listOf(size, VdSize.resolve(1280, 720, 320, -1, -1, -1))) {
            fun frame(scale: Float) = VdFloatingLayout.fit(1080, 2238, 2.75f, source, normal.copy(scale = scale))
            val mini = frame(.28f)
            val floor = frame(.361f)
            val large = frame(.70f)
            for (side in -1..1) for (from in listOf(mini, large)) {
                val path = VdFloatingLayout.ResizeTrack(mini, floor, from, side)
                for (dest in listOf(large, floor, mini.interpolate(floor, .5f), mini, floor, large, from)) {
                    val width = path.widthAt((dest.width - from.width) * side.toFloat(), (dest.height - from.height).toFloat())
                    assertEquals(dest.width.toFloat(), width, 1.6f)
                }
            }
        }
    }

    @Test fun topCropPreservesContentAspectAndSourceCoordinates() {
        val phone = VdSize.resolve(1080, 2400, 440, -1, -1, -1)
        val medium = VdFloatingLayout.initial(2).zoom()
        val full = VdFloatingLayout.fit(1080, 2238, 2.75f, phone, medium, statusBarPx = 105)
        assertTrue(full.canCrop)
        assertEquals(0, full.contentTop)
        val cropped = VdFloatingLayout.fit(1080, 2238, 2.75f, phone, medium, cropTop = true, statusBarPx = 105)
        assertEquals(105, cropped.contentTop)
        assertEquals(full.contentWidth, cropped.contentWidth)
        assertTrue(cropped.contentHeight < full.contentHeight)
        val sourceH = phone.height - cropped.contentTop
        assertTrue(abs(cropped.contentHeight * phone.width - cropped.contentWidth * sourceH) <= sourceH)
        fun sourceY(y: Float) = cropped.contentTop + VdFloatingLayout.coordinate(y, cropped.contentHeight, sourceH)
        assertEquals(105, sourceY(0f))
        assertEquals(1252, sourceY(cropped.contentHeight * .5f))
        assertEquals(2399, sourceY(cropped.contentHeight.toFloat()))
        assertEquals(full, VdFloatingLayout.fit(1080, 2238, 2.75f, phone, medium, cropTop = false, statusBarPx = 105))
    }

    @Test fun topCropConvertsDensityAndLimitsOversizedInsets() {
        val scaled = VdSize.resolve(720, 1600, 320, -1, -1, -1)
        assertEquals(76, VdFloatingLayout.statusCrop(scaled, 2.75f, 105))
        assertEquals(48, VdFloatingLayout.statusCrop(scaled, 2.75f, 0))
        assertEquals(96, VdFloatingLayout.statusCrop(scaled, 2.75f, 800))
        val tiny = VdSize.resolve(80, 120, 320, -1, -1, -1)
        assertEquals(15, VdFloatingLayout.statusCrop(tiny, 2.75f, 105))
    }

    @Test fun compactCollapsedNarrowAndLandscapeViewsNeverLoseContent() {
        val large = VdFloatingLayout.initial(1).select("large")
        fun fitted(p: VdFloatingLayout.Placement, src: VdSize = size, width: Int = 1080) =
            VdFloatingLayout.fit(width, 2238, 2.75f, src, p, cropTop = true, statusBarPx = 105)
        val landscape = VdSize.resolve(1600, 720, 320, -1, -1, -1)
        for (view in listOf(fitted(large.minimize()), fitted(large.select("small")),
            fitted(large, landscape), fitted(large, width = 520))) {
            assertTrue(!view.canCrop)
            assertEquals(0, view.contentTop)
        }
        assertTrue(fitted(large.minimize().expand()).contentTop > 0)
    }

    @Test fun threePreviewsUseStableColumnsEvenWithKeyboardAndDifferentDisplaySizes() {
        val screens = listOf(size, VdSize.resolve(1080, 2400, 440, -1, -1, -1),
            VdSize.resolve(1920, 1080, 320, -1, -1, -1))
        for ((width, height, keyboard) in listOf(Triple(1080, 2238, 1260), Triple(800, 1440, 580),
            Triple(2238, 1080, 490), Triple(1080, 2238, 0))) {
            val placements = (1..3).map { VdFloatingLayout.initial(it) }
            for (compact in listOf(false, true)) {
                val views = placements.mapIndexed { index, placement ->
                    val mode = if (compact) placement.minimize() else placement
                    assertEquals(mode, mode.dock())
                    VdFloatingLayout.fit(width, height, 2.75f, screens[index], mode, keyboard)
                }
                for (view in views) {
                    assertTrue(view.x >= view.margin && view.x + view.width <= width - view.margin)
                    assertTrue(view.y >= view.margin)
                    assertTrue(view.y + view.height + view.margin <= if (keyboard > 0) keyboard else height)
                }
                for ((a, b) in views.zipWithNext()) assertTrue(a.x + a.width < b.x)
                assertTrue(abs(views[1].x * 2 + views[1].width - width) <= 1)
            }
        }
    }

    @Test fun centerStaysInPlaceAcrossButtonsAndWindowReattachmentUntilDragged() {
        val middle = VdFloatingLayout.initial(2)
        assertEquals(middle, middle.minimize().dock().expand())
        assertEquals(middle, middle.zoom().dock().zoom().dock().zoom().dock())
        assertTrue(layout(middle.zoom()).width > layout(middle).width)
        assertEquals(0f, layout(middle).move(middle, -50f, 12f).dock().horizontal, 0f)
        assertEquals(1f, layout(middle).move(middle, 50f, 12f).dock().horizontal, 0f)
        assertEquals(0f, VdFloatingLayout.initial(1).horizontal, 0f)
        assertEquals(1f, VdFloatingLayout.initial(3).horizontal, 0f)
    }

    @Test fun keyboardKeepsToolbarAndStopPanelReachableWithoutChangingTheSavedWindow() {
        val original = VdFloatingLayout.fit(1080, 2238, 2.75f, size, normal)
        val top = 1396 - 100
        val preview = original.aboveKeyboard(top, false)
        assertTrue(preview.y + preview.barHeight + preview.margin <= top)
        assertEquals(original.height, preview.height)
        val list = original.aboveKeyboard(top, true)
        assertTrue(list.y + list.height + list.margin <= top)
        assertEquals(original.contentHeight, list.contentHeight)
        assertEquals(original.contentWidth, list.contentWidth)
        assertEquals(original.x, list.x)
        assertEquals(original, original.aboveKeyboard(0, true))
        val pinned = layout(normal.copy(vertical = 0f))
        assertEquals(pinned, pinned.aboveKeyboard(top, true))
    }

    @Test fun keyboardListShorteningIsDetectedSoTheToolbarStaysAboveTheScreen() {
        val medium = VdFloatingLayout.fit(1080, 2247, 2.75f, size, normal.zoom())
        assertFalse(medium.screenOverlapsToolbar)
        assertEquals(medium.headerHeight, medium.screenTop)
        val list = medium.aboveKeyboard(1291, true)
        assertEquals(1247, list.height)
        assertEquals(1288, list.contentHeight)
        assertEquals(-41 - medium.footerHeight, list.screenTop)
        assertTrue(list.screenOverlapsToolbar)
        val large = VdFloatingLayout.fit(1080, 2247, 2.75f, size, normal.zoom().zoom())
            .aboveKeyboard(1291, true)
        assertEquals(-567 - large.footerHeight, large.screenTop)
        assertTrue(large.screenOverlapsToolbar)
        // The keyboard alone only moves the window without shrinking it, so nothing overlaps.
        assertFalse(medium.aboveKeyboard(1291, false).screenOverlapsToolbar)
        // When the whole window fits above the keyboard there is no overlap to correct.
        val roomy = medium.aboveKeyboard(2000, true)
        assertEquals(medium.contentHeight, roomy.contentHeight)
        assertEquals(medium.headerHeight, roomy.screenTop)
        assertFalse(roomy.screenOverlapsToolbar)
        // The collapsed icon has no toolbar to cover.
        assertFalse(layout(normal.minimize()).aboveKeyboard(480, true).screenOverlapsToolbar)
    }

    @Test fun dragAfterKeyboardAvoidanceUsesTheUnshortenedLayoutAsItsBasis() {
        fun k40(p: VdFloatingLayout.Placement) = VdFloatingLayout.fit(1080, 2247, 2.75f, size, p)
        // The keyboard may cover the body, but must leave the grab handle reachable.
        val active = normal.copy(scale = 389f / 1080f)
        val bottom = active.copy(vertical = 1f)
        val saved = k40(bottom)
        assertEquals(1271, saved.y)
        val shifted = saved.aboveKeyboard(1291, false)
        assertEquals(1175, shifted.y)
        assertEquals(saved, shifted.dragOrigin())
        // The old basis (the keyboard-shifted view) would have rewritten vertical to 0.9231.
        assertEquals(0.9231f, shifted.move(bottom, 1f, 0f).vertical, 0.0001f)
        assertEquals(bottom, shifted.dragOrigin().move(bottom, 1f, 0f))
        assertEquals(1271, k40(shifted.dragOrigin().move(bottom, 1f, 0f)).y)

        // With the list open the shortcut is ~956px; the saved position must survive it.
        val list = saved.aboveKeyboard(1291, true)
        assertEquals(315, list.y)
        assertEquals(saved, list.dragOrigin())
        assertEquals(315, k40(list.move(bottom, 1f, 0f)).y)
        assertEquals(1271, k40(list.dragOrigin().move(bottom, 1f, 0f)).y)

        // A real vertical drag is still measured against the stable travel range.
        val up = shifted.dragOrigin().move(bottom, 0f, -200f)
        assertEquals(1049f / 1249f, up.vertical, 0.0001f)
        assertEquals(1071, k40(up).aboveKeyboard(1291, false).y)
        // The default .93 position is only shifted 9px by the keyboard; it must not creep.
        val default = k40(active).aboveKeyboard(1291, false)
        assertEquals(1175, default.y)
        assertEquals(1184, k40(default.dragOrigin().move(active, 1f, 0f)).y)
    }

    @Test fun windowWiringRaisesAnOverlappedToolbarAndUsesTheUnshortenedDragOrigin() {
        val source = File("src/main/java/com/jdkshen/aijspro/vd/VdFloatingWindow.kt").readText()
        assertTrue("拖拽必须以 aboveKeyboard 之前的 layout 为基准",
            source.contains("origin = geometry?.dragOrigin()"))
        val screen = source.indexOf("root.addView(screen,")
        val panel = source.indexOf("root.addView(panel,")
        val toolbar = source.indexOf("root.addView(toolbar,")
        val menu = source.indexOf("root.addView(menuShade,")
        assertTrue("画面上方依次为任务面板、拖动条、菜单，键盘压缩后触摸不能落入画面",
            screen >= 0 && panel > screen && toolbar > panel && menu > toolbar)
    }

    @Test fun shortViewportClipsOnlyTheScrollingListAndKeepsTheIconReachable() {
        val large = layout(normal.zoom().zoom())
        val list = large.aboveKeyboard(480, true)
        assertEquals(480, list.y + list.height + list.margin)
        assertTrue(list.height > list.barHeight)
        assertEquals(large.contentHeight, list.contentHeight)
        assertEquals(large.width, list.width)
        val bubble = layout(normal.minimize()).aboveKeyboard(480, false)
        assertTrue(bubble.y + bubble.height + bubble.margin <= 480)
        assertEquals(bubble.width, bubble.height)
    }

    @Test fun remoteScaleAndIconAreIndependentLikeManualButtons() {
        val large = normal.select("large")
        val small = large.select("small")
        assertTrue(small.previewOnly && !small.collapsed && large.scale > small.scale)
        assertTrue(!large.select("medium").previewOnly)
        val icon = small.select("collapse")
        assertTrue(icon.collapsed)
        assertEquals(small, icon.select("expand"))
        assertEquals(large, large.select("collapse").select("expand"))
    }

    @Test fun initialDockAndZoomDoNotChangeVirtualResolution() {
        val small = layout(normal)
        assertEquals(302, small.width)
        assertEquals(1080 - small.margin, small.x + small.width)
        assertTrue(small.y > small.travelY * .9f)
        assertTrue(layout(normal.zoom()).width > small.width)
        assertTrue(layout(normal.zoom().zoom()).width > layout(normal.zoom()).width)
        val smallest = normal.zoom().zoom().zoom()
        assertEquals(normal, smallest)
        assertTrue(!smallest.collapsed && layout(smallest).barHeight == 0)
        val icon = normal.zoom().zoom().minimize()
        assertTrue(icon.collapsed)
        assertTrue(icon.previewOnly)
        assertEquals(156, layout(icon).width)
        assertEquals(layout(icon).width, layout(icon).height)
        assertEquals(layout(normal.zoom().zoom()), layout(icon.expand()))
        assertEquals(720, size.width)
        assertEquals(1591, size.height)
    }

    @Test fun smallestPresetIsReadOnlyUntilZoomedAndRelocksAfterCycling() {
        assertTrue(normal.previewOnly)
        val medium = normal.zoom()
        val large = medium.zoom()
        assertTrue(!medium.previewOnly)
        assertTrue(!large.previewOnly)
        assertTrue(large.zoom().previewOnly)
    }

    @Test fun dragDoesNotUnlockAndManualShrinkingLocksBelowPreviewScale() {
        val tiny = normal.copy(scale = .25f)
        assertTrue(tiny.previewOnly)
        assertTrue(layout(tiny).move(tiny, -120f, 75f).previewOnly)
        assertTrue(!tiny.zoom().previewOnly)
        assertTrue(!layout(normal.zoom()).move(normal.zoom(), 30f, -20f).previewOnly)
        assertTrue(normal.zoom().copy(scale = .36f).previewOnly)
    }

    @Test fun onlyMinimizeCreatesIconAndExpandPreservesOriginalSize() {
        val locked = normal.minimize()
        assertTrue(locked.previewOnly)
        assertEquals(normal, locked.expand())
        assertEquals(locked, locked.zoom())
        assertEquals(locked, locked.resize(520f, 1080, 2.75f))
        val custom = normal.copy(scale = .615f, horizontal = .2f, vertical = .85f)
        val icon = custom.minimize()
        assertTrue(icon.previewOnly && icon.collapsed)
        assertEquals(layout(custom).contentWidth, layout(icon).contentWidth)
        assertEquals(layout(custom).contentHeight, layout(icon).contentHeight)
        assertEquals(0, layout(icon).barHeight)
        assertEquals(custom, icon.expand())
        assertEquals(custom, icon.copy(collapsed = false))
        assertTrue(!icon.copy(collapsed = false).previewOnly)
    }

    @Test fun draggingIconIsIndependentOfScreenDimensionsAndPreservesDockOnRestore() {
        val icon = normal.minimize()
        val moved = layout(icon).move(icon, -10000f, -10000f)
        assertTrue(moved.collapsed)
        assertEquals(0f, moved.horizontal, 0f)
        assertEquals(0f, moved.vertical, 0f)
        for ((width, height) in listOf(1280 to 720, 720 to 1591, 88 to 144)) {
            val compact = VdFloatingLayout.fit(width, height, 3f, size, moved)
            assertEquals(compact.width, compact.height)
            assertTrue(compact.width <= 156 && compact.width <= minOf(width, height))
            assertEquals(compact.margin, compact.x)
            assertEquals(compact.margin, compact.y)
            val restored = VdFloatingLayout.fit(width, height, 3f, size, moved.expand())
            assertEquals(restored.margin, restored.x)
            assertEquals(restored.margin, restored.y)
        }
    }

    @Test fun releaseDocksToNearestEdgeWithoutChangingSizeOrHeight() {
        for (start in listOf(normal, normal.zoom(), normal.zoom().zoom(), normal.minimize())) {
            val original = layout(start)
            for (fraction in listOf(.1f, .49f, .51f, .9f)) {
                val dragged = original.move(start, (fraction - 1f) * original.travelX, -128f)
                val end = dragged.dock()
                val docked = layout(end)
                assertEquals(if (fraction < .5f) docked.margin else 1080 - docked.margin - docked.width, docked.x)
                assertEquals(layout(dragged).y, docked.y)
                assertEquals(original.width, docked.width)
                assertEquals(original.height, docked.height)
                assertEquals(start.previewOnly, end.previewOnly)
                assertEquals(start.collapsed, end.collapsed)
                assertEquals(end, end.dock())
            }
        }
    }

    @Test fun dragToMinimumLeavesLockedPreviewWithoutToolbarAndDoesNotCollapse() {
        for (start in listOf(normal, normal.zoom(), normal.zoom().zoom(), normal.copy(scale = .615f))) {
            val small = start.resize(-1080f, 1080, 2.75f)
            assertEquals(normal, small)
            assertTrue(small.previewOnly && !small.collapsed)
            assertTrue(layout(small).barHeight == 0)
            assertEquals(small, small.resize(-90f, 1080, 2.75f))
            assertEquals(normal.zoom(), small.zoom())
            assertEquals(small, small.minimize().expand())
        }
        assertTrue(!normal.zoom().resize(-180f, 1080, 2.75f).previewOnly)
        assertTrue(!normal.resize(150f, 1080, 2.75f).previewOnly)
    }

    @Test fun repeatedZoomCyclesKeepPositionAndNeverEnterIconMode() {
        val initial = normal.copy(horizontal = 0f, vertical = .22f)
        var current = initial
        repeat(12) {
            current = current.zoom()
            assertTrue(!current.collapsed)
            assertEquals(initial.horizontal, current.horizontal, 0f)
            assertEquals(initial.vertical, current.vertical, 0f)
            assertEquals(it % 3 == 2, current.previewOnly)
        }
        assertEquals(initial, current)
    }

    @Test fun narrowToolbarClampsAtItsActualMinimumAndDockFollowsRotation() {
        val start = normal.zoom()
        // On a 320dp screen the 124dp toolbar reaches its minimum at 38.75%.
        val compact = start.resize(-123f, 800, 2.5f)
        assertEquals(normal, compact)
        val largeEnough = start.resize(-120f, 800, 2.5f)
        assertTrue(!largeEnough.previewOnly)
        val left = compact.copy(horizontal = .28f, vertical = .22f).dock()
        val right = compact.copy(horizontal = .73f, vertical = .22f).dock()
        for ((width, height) in listOf(800 to 1440, 1440 to 800, 1440 to 562)) {
            for (p in listOf(left, left.minimize(), right, right.minimize())) {
                val f = VdFloatingLayout.fit(width, height, 2.5f, size, p)
                assertEquals(if (p.horizontal == 0f) f.margin else width - f.width - f.margin, f.x)
            }
        }
    }

    @Test fun dragAndRotateClampWindowAndKeepToolbarOnScreen() {
        val start = layout(normal)
        val topLeft = start.move(normal, -10000f, -10000f)
        assertEquals(start.margin, layout(topLeft).x)
        assertEquals(start.margin, layout(topLeft).y)
        val corner = start.move(normal, 10000f, 10000f)
        for ((width, height) in listOf(720 to 1591, 2010 to 970, 1280 to 560, 1024 to 2048)) {
            for (display in listOf(size, VdSize.resolve(2400, 1080, 440, -1, -1, -1))) {
                val f = VdFloatingLayout.fit(width, height, 3f, display, corner.zoom().zoom())
                assertEquals(width - f.margin, f.x + f.width)
                assertEquals(height - f.margin, f.y + f.height)
                assertTrue(f.x >= f.margin && f.y >= f.margin)
                assertTrue(f.contentHeight + f.barHeight == f.height && f.contentWidth <= f.width)
                assertTrue(f.width >= 124 * 3)
                assertTrue(abs(f.contentWidth * display.height - f.contentHeight * display.width)
                    <= maxOf(display.width, display.height))
            }
        }
    }

    @Test fun dragEitherBottomCornerKeepsTheOtherTopCornerFixedWithConsistentScale() {
        for (source in listOf(size, VdSize.resolve(1600, 720, 320, -1, -1, -1))) {
            val initial = normal.copy(scale = .72f, horizontal = .35f, vertical = .3f)
            fun fit(p: VdFloatingLayout.Placement) = VdFloatingLayout.fit(1080, 2238, 2.75f, source, p)
            val frame = fit(initial)
            for (side in -1..1) {
                val dx = -100f
                val dy = dx * frame.contentHeight / frame.contentWidth
                val distance = frame.resizeDelta(dx * side, dy, side)
                assertEquals(dx, distance, .01f)
                val next = initial.resize(distance, 1080, 2.75f)
                val resized = fit(frame.anchorResize(next, fit(next), side))
                assertEquals(frame.y, resized.y)
                assertEquals(frame.x + (1 - side) * 50, resized.x)
                assertEquals(frame.width - 100, resized.width)
                assertEquals(resized.headerHeight, resized.screenTop)
                assertEquals(resized.height, resized.headerHeight + resized.contentHeight + resized.footerHeight)
            }
        }
    }

    @Test fun animationFollowsPixelEdgesWithoutReversingOrJumpingAtTheToolbarThreshold() {
        val small = layout(normal.copy(horizontal = .1f, vertical = .21f))
        val active = layout(normal.select("large").copy(horizontal = .94f, vertical = .83f))
        for ((a, b) in listOf(small to active, active to small)) {
            assertEquals(a, a.interpolate(b, 0f))
            assertEquals(b, a.interpolate(b, 1f))
            var last = a
            for (tick in 1..25) {
                val frame = a.interpolate(b, tick / 25f)
                val old = listOf(last.x, last.y, last.width, last.height, last.barHeight)
                val next = listOf(frame.x, frame.y, frame.width, frame.height, frame.barHeight)
                val begin = listOf(a.x, a.y, a.width, a.height, a.barHeight)
                val end = listOf(b.x, b.y, b.width, b.height, b.barHeight)
                for (n in old.indices) {
                    val delta = next[n] - old[n]
                    assertTrue(delta * (end[n] - begin[n]) >= 0)
                    assertTrue(abs(delta) <= abs(end[n] - begin[n]) / 25 + 1)
                }
                assertEquals(frame.headerHeight, frame.screenTop)
                assertEquals(frame.height, frame.contentHeight + frame.barHeight)
                last = frame
            }
        }
    }

    @Test fun movingAFrameWithoutRefittingKeepsTheSameBoundsAsFullLayout() {
        val p = normal.copy(scale = .65f, horizontal = .35f, vertical = .2f)
        val current = layout(p)
        for (side in -1..1) {
            val target = p.resize(-74f, 1080, 3f)
            val frame = layout(target)
            val anchored = current.anchorResize(target, frame, side)
            assertEquals(layout(anchored), frame.at(anchored))
        }
    }

    @Test fun shrinkingLocksOnlyOnReleaseAndNeverCreatesAnEdgeTab() {
        val active = normal.select("large")
        val midGesture = active.resize(-860f, 1080, 3f, released = false)
        assertFalse(midGesture.previewOnly)
        val released = active.resize(-860f, 1080, 3f)
        assertTrue(released.previewOnly)
        assertFalse(released.tucked || released.collapsed)
        assertEquals(0, layout(released).barHeight)
        assertEquals(layout(released).height, layout(released).contentHeight)
        val short = VdFloatingLayout.fit(1080, 2100, 3f, size, released, imeTop = 620)
        assertTrue(short.height < layout(released).height)
        assertTrue(short.y + short.height + short.margin <= 620)
        assertEquals(short.height, short.contentHeight)
        assertTrue(abs(short.contentWidth * size.height - short.contentHeight * size.width) <= size.height)
    }

    @Test fun expandingFromAnyColumnAvoidsTwoMiniWindowsWithoutMovingThem() {
        val slots = (1..3).map { VdFloatingLayout.initial(it) }
        for (height in listOf(2100, 2238)) {
            fun fit(p: VdFloatingLayout.Placement) = VdFloatingLayout.fit(1080, height, 3f, size, p)
            val others = slots.map { fit(it) }
            for (i in slots.indices) {
                val active = slots[i].copy(scale = .54f)
                val windows = others - others[i]
                val target = fit(active).avoidWindows(active, windows)
                val shown = fit(target)
                val lowest = windows.maxOf { it.y + it.height }
                val limit = height - shown.margin - shown.height
                // 2100px is four pixels too short for the two rows: use every pixel available.
                assertTrue(shown.y >= minOf(lowest, limit))
                assertTrue(shown.y + shown.height <= height - shown.margin)
                assertEquals(active, fit(active).avoidWindows(active, emptyList()))
                assertEquals(others, slots.map { fit(it) })
            }
        }
    }

    @Test fun edgeTabRequiresAnExtraOutwardPushAndRestoresLivePreviewOnBothSides() {
        for (edge in listOf(0f, 1f)) {
            val p = normal.copy(horizontal = edge, vertical = .25f)
            val frame = layout(p)
            val sign = if (edge == 0f) -1f else 1f
            assertFalse(frame.pushedOut(40f * sign, 3f))
            assertTrue(frame.pushedOut(100f * sign, 3f))
            val tab = p.tuck()
            assertTrue(tab.collapsed && tab.previewOnly && tab.tucked)
            assertEquals(if (edge == 0f) 0 else 1080 - layout(tab).width, layout(tab).x)
            assertTrue(layout(tab).width < layout(p.minimize()).width)
            assertEquals(p, tab.expand())
            assertFalse(p.minimize().tucked)
        }
    }

    @Test fun mapTextureContentToBufferWithoutToolbarOrMarginOffset() {
        for (p in listOf(normal, normal.zoom(), normal.zoom().zoom())) {
            val f = layout(p)
            assertEquals(360, VdFloatingLayout.coordinate(f.contentWidth / 2f, f.contentWidth, size.width))
            assertEquals(795, VdFloatingLayout.coordinate(f.contentHeight / 2f, f.contentHeight, size.height))
            assertEquals(0, VdFloatingLayout.coordinate(-5f, f.contentWidth, size.width))
            assertEquals(1590, VdFloatingLayout.coordinate(f.contentHeight + 7f, f.contentHeight, size.height))
        }
    }
}
