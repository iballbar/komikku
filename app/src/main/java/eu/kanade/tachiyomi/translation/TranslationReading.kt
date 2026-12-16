package eu.kanade.tachiyomi.translation

import kotlin.math.ceil

internal fun readingOrder(regions: List<TranslationRegion>): List<TranslationRegion> {
    val remaining = regions.filter { it.text.isNotBlank() }.sortedBy { it.y }.toMutableList()
    val result = mutableListOf<TranslationRegion>()
    while (remaining.isNotEmpty()) {
        val top = remaining.first()
        val row = remaining.filter { it.y < top.y + top.height && it.y + it.height > top.y }
        result.addAll(row.sortedByDescending { it.x + it.width })
        remaining.removeAll(row.toSet())
    }
    return result
}

internal fun readingIntervalMillis(baseMillis: Long, textLength: Int, charactersPerSecond: Int): Long {
    require(baseMillis >= 0 && textLength >= 0 && charactersPerSecond > 0)
    val readingMillis = ceil(textLength.toDouble() * 1_000 / charactersPerSecond).toLong()
    return maxOf(baseMillis, minOf(readingMillis, baseMillis + 60_000))
}
