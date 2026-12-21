package eu.kanade.tachiyomi.translation

import kotlin.math.ceil

// KMK -->
/** Horizontal order of bubbles that share a row. Top to bottom does not change. */
internal enum class ReadingDirection(val stored: String) {
    LeftToRight("ltr"),
    RightToLeft("rtl"),
    ;

    companion object {
        fun fromStored(value: String): ReadingDirection = entries.find { it.stored == value } ?: LeftToRight
    }
}

/** One stored value per manga. An unset manga stays [ReadingDirection.LeftToRight]. */
internal fun readingDirectionKey(mangaId: Long) = "kmk_translation_reading_direction_$mangaId"
// KMK <--

internal fun readingOrder(
    regions: List<TranslationRegion>,
    direction: ReadingDirection = ReadingDirection.LeftToRight,
): List<TranslationRegion> {
    val remaining = regions.filter { it.text.isNotBlank() }.sortedBy { it.y }.toMutableList()
    val result = mutableListOf<TranslationRegion>()
    while (remaining.isNotEmpty()) {
        val top = remaining.first()
        // KMK -->
        // A loose OCR box can overlap the next bubble by a few pixels. That is the next row.
        val row = remaining.filter { overlapsRow(top, it) }
        val across = when (direction) {
            ReadingDirection.LeftToRight -> row.sortedBy { it.x }
            ReadingDirection.RightToLeft -> row.sortedByDescending { it.x + it.width }
        }
        // KMK <--
        result.addAll(across)
        remaining.removeAll(row.toSet())
    }
    return result
}

// KMK -->
private fun overlapsRow(anchor: TranslationRegion, other: TranslationRegion): Boolean {
    val overlap = minOf(anchor.y + anchor.height, other.y + other.height) - maxOf(anchor.y, other.y)
    if (overlap <= 0f) return false
    val shorter = minOf(anchor.height, other.height)
    return shorter <= 0f || overlap >= shorter * 0.5f
}
// KMK <--

internal fun readingIntervalMillis(baseMillis: Long, textLength: Int, charactersPerSecond: Int): Long {
    require(baseMillis >= 0 && textLength >= 0 && charactersPerSecond > 0)
    val readingMillis = ceil(textLength.toDouble() * 1_000 / charactersPerSecond).toLong()
    return maxOf(baseMillis, minOf(readingMillis, baseMillis + 60_000))
}
