package com.jdkshen.aijspro.vd

import kotlin.math.min
import kotlin.math.roundToInt

/** Placement belongs to the local window, not to the virtual display's buffer size. */
internal data class VdFloatingLayout(
    val x: Int, val y: Int, val width: Int, val height: Int,
    val contentWidth: Int, val contentHeight: Int, val barHeight: Int,
    val margin: Int, val travelX: Int, val travelY: Int,
    val canCrop: Boolean = false, val contentTop: Int = 0,
    /** The layout aboveKeyboard() shortened. Dragging must be measured from it, not from the clamp. */
    val keyboardBase: VdFloatingLayout? = null
) {
    data class Placement(
        val scale: Float = PREVIEW_SCALE,
        val horizontal: Float = 1f,
        val vertical: Float = .93f,
        val collapsed: Boolean = false,
        // A newly opened screen owns one column until the user drags it away.
        val tiled: Boolean = false,
        // Only an explicit push past an edge creates a tab. A resize never hides the picture.
        val tucked: Boolean = false
    ) {
        val previewOnly: Boolean get() = collapsed || scale <= LOCK_THRESHOLD

        // The icon is a separate presentation, not a fourth zoom preset.
        fun minimize() = copy(collapsed = true, tucked = false)

        fun tuck() = copy(collapsed = true, tucked = true, tiled = false).dock()

        fun expand() = copy(collapsed = false, tucked = false)

        fun select(mode: String): Placement = when (mode) {
            "collapse" -> minimize()
            "expand" -> expand()
            "small" -> if (collapsed) this else copy(scale = PREVIEW_SCALE)
            "medium" -> if (collapsed) this else copy(scale = MEDIUM_SCALE)
            "large" -> if (collapsed) this else copy(scale = .76f)
            else -> throw IllegalArgumentException("VD_INVALID_FLOAT_MODE")
        }

        fun zoom(): Placement = when {
            collapsed -> this
            scale < .52f -> copy(scale = MEDIUM_SCALE)
            scale < .74f -> copy(scale = .76f)
            else -> copy(scale = PREVIEW_SCALE)
        }

        // The travel range has the same margin at both ends. Its midpoint is
        // where the centre of the real window crosses the centre of the screen.
        fun dock() = if (tiled) this else copy(horizontal = if (horizontal < .5f) 0f else 1f)

        fun resizeFloor(edge: Int, density: Float) =
            maxOf(LOCK_THRESHOLD, (TOOLBAR_DP * density / edge.coerceAtLeast(1)).coerceAtMost(.48f))

        fun resize(distance: Float, edge: Int, density: Float, released: Boolean = true): Placement {
            if (collapsed) return this
            val span = edge.coerceAtLeast(1)
            val next = (scale + distance / span).coerceIn(PREVIEW_SCALE, MAX_SCALE)
            val threshold = resizeFloor(span, density)
            // Keep the original corner as touch owner until UP, even if the user reverses.
            return copy(scale = when {
                released && distance <= 0 && next <= threshold -> PREVIEW_SCALE
                !released -> maxOf(next, threshold.coerceAtLeast(LOCK_THRESHOLD + .001f))
                next <= LOCK_THRESHOLD -> PREVIEW_SCALE
                else -> next
            })
        }
    }

    /** Interpolate actual edges, not fractions of a travel range that itself
     * changes with scale. This also grows the header and footer continuously. */
    fun interpolate(to: VdFloatingLayout, fraction: Float): VdFloatingLayout {
        if (fraction <= 0f) return this
        if (fraction >= 1f) return to
        fun blend(start: Int, end: Int) = start + ((end - start) * fraction).roundToInt()
        val bars = blend(barHeight, to.barHeight)
        val w = blend(width, to.width)
        val h = blend(height, to.height)
        return copy(
            x = blend(x, to.x), y = blend(y, to.y), width = w, height = h,
            contentWidth = blend(contentWidth, to.contentWidth).coerceAtMost(w),
            contentHeight = (h - bars).coerceAtLeast(1), barHeight = bars,
            travelX = blend(travelX, to.travelX), travelY = blend(travelY, to.travelY),
            contentTop = blend(contentTop, to.contentTop), keyboardBase = null
        )
    }

    /** Convert motion along the window diagonal into a change of width. */
    fun resizeDelta(dx: Float, dy: Float, side: Int): Float {
        val slope = contentHeight.toFloat() / contentWidth.coerceAtLeast(1)
        return if (side == 0) dy / slope
            else (side * dx + slope * dy) / (1f + slope * slope)
    }

    /** A mini preview owns the full gesture, even after the toolbar appears under the finger. */
    fun previewCorner(localX: Float, localY: Float, density: Float): Int? {
        if (barHeight != 0 || localY < height - min(26f * density, height / 3f)) return null
        val reach = min(26f * density, width * .25f)
        return when {
            localX < reach -> -1
            localX >= width - reach -> 1
            else -> null
        }
    }

    /**
     * Project the entire gesture from DOWN. Between mini and the first interactive size,
     * part of the finger travel grows the header/footer instead of scaling the texture.
     * Both directions share the same path, so reversing never accumulates rounding error.
     */
    class ResizeTrack(
        val mini: VdFloatingLayout, val floor: VdFloatingLayout,
        private val from: VdFloatingLayout, private val side: Int
    ) {
        private val barWeight = from.resizeDelta(0f, 1f, side)
        private val full = floor.contentWidth + floor.barHeight * barWeight
        fun widthAt(dx: Float, dy: Float): Float {
            val projected = from.contentWidth + from.barHeight * barWeight + from.resizeDelta(dx, dy, side)
            if (projected >= full || full <= mini.contentWidth) return projected - floor.barHeight * barWeight
            val portion = ((projected - mini.contentWidth) / (full - mini.contentWidth)).coerceIn(0f, 1f)
            return mini.contentWidth + portion * (floor.contentWidth - mini.contentWidth)
        }
    }

    /** Anchor the opposite top corner (or top centre for the bottom handle). */
    fun anchorResize(next: Placement, resized: VdFloatingLayout, side: Int): Placement {
        val left = x + (width - resized.width) * (1 - side) * .5f
        fun fraction(at: Float, travel: Int, previous: Float) =
            if (travel == 0) previous else ((at - resized.margin) / travel).coerceIn(0f, 1f)
        return next.copy(horizontal = fraction(left, resized.travelX, next.horizontal),
            vertical = fraction(y.toFloat(), resized.travelY, next.vertical), tiled = false)
    }

    fun at(pos: Placement) = copy(
        x = margin + (pos.horizontal * travelX).roundToInt().coerceIn(0, travelX),
        y = margin + (pos.vertical * travelY).roundToInt().coerceIn(0, travelY)
    )

    /** Prefer the original position, then nearby gaps. Never move another slot. */
    fun avoidWindows(next: Placement, others: List<VdFloatingLayout>): Placement {
        if (others.isEmpty() || next.previewOnly) return next
        val left = margin
        val right = margin + travelX
        val bottom = margin + travelY
        val xs = mutableSetOf(x)
        val ys = mutableSetOf(y)
        others.forEach { w ->
            xs.add((w.x - width - margin).coerceIn(left, right))
            xs.add((w.x + w.width + margin).coerceIn(left, right))
            ys.add((w.y - height - margin).coerceIn(margin, bottom))
            ys.add((w.y + w.height + margin).coerceIn(margin, bottom))
        }
        var bestX = x
        var bestY = y
        var best = Long.MAX_VALUE
        for (px in xs) for (py in ys) {
            var score = (kotlin.math.abs(px - x) + kotlin.math.abs(py - y)).toLong()
            for (w in others) {
                val overlap = min(px + width, w.x + w.width) - maxOf(px, w.x)
                if (overlap <= 0) continue
                fun area(h: Int): Long = overlap.toLong() *
                    (min(py + h, w.y + w.height) - maxOf(py, w.y)).coerceAtLeast(0)
                score += area(height) + 100 * area(headerHeight * 3)
            }
            if (score < best) {
                best = score
                bestX = px
                bestY = py
            }
        }
        if (bestX == x && bestY == y) return next
        return move(next, (bestX - x).toFloat(), (bestY - y).toFloat())
    }

    fun pushedOut(dx: Float, density: Float): Boolean {
        val beyond = x - margin + dx
        val threshold = min(28f * density, width * .32f)
        return beyond < -threshold || beyond > travelX + threshold
    }

    /** Bottom-aligned screen top inside the window. It falls behind the toolbar after
     *  aboveKeyboard(listOpen = true) shortens the root without shrinking contentHeight. */
    val footerHeight: Int get() = barHeight * 12 / 34
    val headerHeight: Int get() = barHeight - footerHeight
    val screenTop: Int get() = height - footerHeight - contentHeight

    /** VdFloatingWindow must put the toolbar above the screen when this is true, so
     *  toolbar taps and drags never reach the guest. */
    val screenOverlapsToolbar: Boolean get() = headerHeight > 0 && screenTop < headerHeight

    /** Drag origin: keyboard avoidance only clamps the view and never rewrites placement. */
    fun dragOrigin(): VdFloatingLayout = keyboardBase ?: this

    fun move(start: Placement, dx: Float, dy: Float): Placement = start.copy(
        tiled = false,
        horizontal = if (travelX > 0) ((x - margin + dx) / travelX).coerceIn(0f, 1f) else start.horizontal,
        vertical = if (travelY > 0) ((y - margin + dy) / travelY).coerceIn(0f, 1f) else start.vertical
    )

    /** Only move the controls that need to be reachable. The keyboard must not change
     * the saved placement, virtual resolution or the TextureView behind the list. */
    fun aboveKeyboard(imeTop: Int, listOpen: Boolean): VdFloatingLayout {
        if (imeTop <= 0) return this
        val bottom = imeTop - margin
        val room = (bottom - margin).coerceAtLeast(1)
        val shownHeight = if (listOpen) min(height, room) else height
        val required = if (listOpen || barHeight == 0) shownHeight else barHeight
        val limit = (bottom - required).coerceAtLeast(margin)
        if (y <= limit && shownHeight == height) return this
        return copy(y = min(y, limit), height = shownHeight, keyboardBase = keyboardBase ?: this)
    }

    companion object {
        private const val PREVIEW_SCALE = .28f
        private const val LOCK_THRESHOLD = .36f
        const val MAX_SCALE = .96f
        private const val MEDIUM_SCALE = .54f
        private const val ICON_DP = 52
        private const val TOOLBAR_DP = 124
        private const val CROP_TOOLBAR_DP = 180

        /** Convert the phone's stable top inset to source pixels; never infer black bars from video pixels. */
        fun statusCrop(size: VdSize, density: Float, statusBarPx: Int): Int {
            val dp = if (statusBarPx > 0 && density > 0f) statusBarPx / density else 24f
            return min((dp.coerceAtMost(48f) * size.dpi / 160f).roundToInt(), size.height / 8)
        }

        /** Stable columns do not move existing windows when another screen opens or closes. */
        fun initial(slot: Int): Placement {
            require(slot in 1..3) { "VD_INVALID_SLOT" }
            return Placement(horizontal = (slot - 1) * .5f, vertical = 0f, tiled = true)
        }

        fun fit(screenW: Int, screenH: Int, density: Float, size: VdSize, place: Placement,
                imeTop: Int = 0, cropTop: Boolean = false, statusBarPx: Int = 0): VdFloatingLayout {
            val edge = min(screenW, screenH).coerceAtLeast(1)
            val margin = min((8 * density).roundToInt(), edge / 8)
            val availableW = (screenW - 2 * margin).coerceAtLeast(1)
            val compactTile = place.tiled && place.scale <= LOCK_THRESHOLD
            // No grab bar in a mini preview: fit the entire picture in the room above the IME.
            val bottom = if (place.previewOnly && imeTop > 0) min(imeTop, screenH) else screenH
            val availableH = (bottom - 2 * margin).coerceAtLeast(2)
            val mini = place.scale <= LOCK_THRESHOLD
            val bar = if (mini) 0 else (34 * density).roundToInt().coerceIn(1, availableH / 2)
            val column = ((availableW - 2 * margin) / 3).coerceAtLeast(1)
            val limit = if (compactTile) column else availableW
            val minBarWidth = if (mini) 1 else min((TOOLBAR_DP * density).roundToInt(), limit)
            val desired = (edge * place.scale).roundToInt().coerceIn(minBarWidth, limit)
            // A narrow/tall display can fit in landscape without shrinking its toolbar.
            // Test the original size so the button stays reachable after toggling either way.
            val fullScale = min(desired.toDouble() / size.width, (availableH - bar).toDouble() / size.height)
            val inset = statusCrop(size, density, statusBarPx)
            val canCrop = !place.previewOnly && size.height > size.width && inset > 0 &&
                (size.width * fullScale).roundToInt() >= (density * CROP_TOOLBAR_DP).roundToInt()
            val top = if (canCrop && cropTop) inset else 0
            val sourceHeight = size.height - top
            val factor = if (top == 0) fullScale
                else min(desired.toDouble() / size.width, (availableH - bar).toDouble() / sourceHeight)
            val contentW = (size.width * factor).roundToInt().coerceAtLeast(1)
            val contentH = (sourceHeight * factor).roundToInt().coerceAtLeast(1)
            // Keep the attached texture at its preview size behind the icon. Only
            // the local window and its touch region shrink, never the guest buffer.
            val iconLimit = if (place.tiled) column else availableW
            val icon = (ICON_DP * density).roundToInt().coerceIn(1, min(iconLimit, availableH))
            val w = when {
                place.tucked -> min(icon, (30 * density).roundToInt().coerceAtLeast(1))
                place.collapsed -> icon
                else -> contentW.coerceAtLeast(minBarWidth)
            }
            val h = if (place.collapsed) icon else contentH + bar
            val dx = availableW - w
            val dy = availableH - h
            return VdFloatingLayout(
                if (place.tucked) (if (place.horizontal < .5f) 0 else screenW - w)
                else margin + (place.horizontal * dx).roundToInt().coerceIn(0, dx),
                margin + (place.vertical * dy).roundToInt().coerceIn(0, dy),
                w, h, contentW, contentH, if (place.collapsed) 0 else bar, margin, dx, dy,
                canCrop, top
            )
        }

        fun coordinate(local: Float, extent: Int, buffer: Int): Int =
            (local * buffer / extent.coerceAtLeast(1)).toInt().coerceIn(0, buffer - 1)
    }
}
