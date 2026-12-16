package com.jdkshen.aijspro.vm

import kotlin.math.roundToInt

/** The toolbar has a minimum width, but the image inside it is never stretched. */
internal object GuestFloatLayout {
    data class Size(val width: Int, val height: Int)
    data class Point(val x: Int, val y: Int)
    data class Bounds(val outer: Size, val image: Size)

    // Cap both dimensions: on a landscape phone a tall guest is height-limited.
    fun preset(area: Size, bar: Int, guest: Size, expanded: Boolean): Bounds {
        val fraction = if (expanded) .94 else .62
        val height = bar + ((area.height - bar) * fraction).roundToInt().coerceAtLeast(1)
        return fit(Size(area.width, height), (area.width * fraction).roundToInt(), bar, guest)
    }

    fun fit(area: Size, preferredWidth: Int, bar: Int, guest: Size): Bounds {
        require(area.width > 0 && area.height > bar && guest.width > 0 && guest.height > 0)
        val minimum = (bar * 5).coerceAtMost(area.width)
        val desired = preferredWidth.coerceIn(minimum, area.width)
        val scale = minOf(desired.toDouble() / guest.width, (area.height - bar).toDouble() / guest.height)
        val width = (guest.width * scale).roundToInt().coerceIn(1, desired)
        val height = (guest.height * scale).roundToInt().coerceIn(1, area.height - bar)
        return Bounds(Size(maxOf(minimum, width), bar + height), Size(width, height))
    }

    fun clamp(area: Size, window: Size, x: Int, y: Int) = Point(
        x.coerceIn(0, maxOf(0, area.width - window.width)),
        y.coerceIn(0, maxOf(0, area.height - window.height)),
    )

    // Coordinates are relative to the fitted image, not the host, toolbar or letterbox.
    fun hit(image: Size, guest: Size, x: Float, y: Float): Point? {
        if (x < 0 || y < 0 || x >= image.width || y >= image.height ||
            !x.isFinite() || !y.isFinite() || guest.width <= 0 || guest.height <= 0) return null
        return Point(
            (x.toDouble() * guest.width / image.width).toInt().coerceAtMost(guest.width - 1),
            (y.toDouble() * guest.height / image.height).toInt().coerceAtMost(guest.height - 1),
        )
    }
}
