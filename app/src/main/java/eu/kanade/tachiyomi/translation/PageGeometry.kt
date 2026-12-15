package eu.kanade.tachiyomi.translation

/**
 * Tall-page slicing from the owner's comic-reader userscript: 900px slices, 80px overlap,
 * pages taller than 1200px, and a tail shorter than 250px absorbed into the previous slice.
 */
internal object PageGeometry {
    const val SLICE_HEIGHT = 900
    const val SLICE_OVERLAP = 80
    const val TALL_THRESHOLD = 1200
    const val MIN_TAIL = 250

    private const val TARGET_WIDTH = 1400f
    private const val MIN_SCALE = 0.6f
    private const val MAX_SCALE = 1.5f
    private const val MAX_PIXELS = 5.5e6f

    data class Slice(
        val index: Int,
        val y0: Int,
        val y1: Int,
    ) {
        val height: Int get() = (y1 - y0).coerceAtLeast(0)
    }

    fun buildSlices(height: Int): List<Slice> {
        if (height <= 0) return emptyList()
        if (height <= TALL_THRESHOLD) return listOf(Slice(0, 0, height))
        val out = ArrayList<Slice>()
        val step = SLICE_HEIGHT - SLICE_OVERLAP
        var y0 = 0
        while (true) {
            var y1 = minOf(height, y0 + SLICE_HEIGHT)
            val tail = height - y1
            if (tail > 0 && tail < MIN_TAIL) y1 = height
            out += Slice(out.size, y0, y1)
            if (y1 >= height) break
            y0 += step
        }
        return out
    }

    /** Half-open pixel range [start, end) this slice owns, so overlapping text is kept once. */
    fun ownedRange(slices: List<Slice>, index: Int): Pair<Int, Int> {
        val slice = slices[index]
        val half = SLICE_OVERLAP / 2
        val start = if (index > 0) slice.y0 + half else slice.y0
        val end = if (index < slices.lastIndex) slice.y1 - half else slice.y1
        return start to end
    }

    fun owns(slices: List<Slice>, index: Int, centerY: Float): Boolean {
        val (start, end) = ownedRange(slices, index)
        return centerY >= start && centerY < end
    }

    /**
     * Width is pulled toward 1400px and clamped to 0.6..1.5. The slice stays under 5.5 million pixels,
     * matching the userscript's server path.
     */
    fun sliceScale(srcWidth: Int, sliceHeight: Int): Float {
        if (srcWidth <= 0 || sliceHeight <= 0) return 1f
        var up = (TARGET_WIDTH / srcWidth).coerceIn(MIN_SCALE, MAX_SCALE)
        while (srcWidth * up * sliceHeight * up > MAX_PIXELS && up > 1f) {
            up -= 0.1f
        }
        return up
    }
}
