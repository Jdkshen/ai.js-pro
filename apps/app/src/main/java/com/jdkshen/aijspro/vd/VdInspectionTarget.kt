package com.jdkshen.aijspro.vd

/** Project guest pixels onto the preview, leaving the original script and snapshot bounds intact. */
data class VdInspectionTarget(
    val slot: Int, val displayId: Int, val width: Int, val height: Int, val top: Int,
    val left: Int, val y: Int, val right: Int, val bottom: Int
) {
    init {
        require(slot in 1..3 && displayId > 0 && width > 0 && height > 0 && top in 0 until height)
        require(right > left && bottom > y)
    }

    // Round up to invert floor(local * source / extent) used by the touch path.
    private fun edge(value: Int, start: Int, end: Int, origin: Int, limit: Int): Int {
        val delta = value.coerceIn(start, end) - start
        return origin + ((delta.toLong() * (limit - origin) + end - start - 1) / (end - start)).toInt()
    }

    fun xEdge(value: Int) = edge(value, 0, width, left, right)
    fun yEdge(value: Int) = edge(value, top, height, y, bottom)

    fun encode() = intArrayOf(slot, displayId, width, height, top, left, y, right, bottom)
    companion object {
        @JvmStatic fun decode(values: IntArray): VdInspectionTarget {
            require(values.size == 9)
            return VdInspectionTarget(values[0], values[1], values[2], values[3], values[4],
                values[5], values[6], values[7], values[8])
        }
    }
}
