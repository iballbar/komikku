package eu.kanade.tachiyomi.translation

import kotlin.math.roundToInt

// KMK -->
internal fun stripRegions(state: PageTranslationState): List<TranslationRegion>? = when (state) {
    is PageTranslationState.Ready -> state.page.regions
    is PageTranslationState.Loading -> null
    PageTranslationState.Idle, PageTranslationState.Failed -> emptyList()
}
// KMK <--

internal data class StripPage(
    val key: String,
    val top: Int,
    val height: Int,
    val regions: List<TranslationRegion>?,
)

internal data class StripBubble(
    val pageKey: String,
    // KMK -->
    val index: Int,
    // KMK <--
    val region: TranslationRegion,
    val top: Int,
    val bottom: Int,
)

internal fun stripBubbles(pages: List<StripPage>): List<StripBubble> =
    pages.takeWhile { it.regions != null }.flatMap { page -> page.bubbles() }

// KMK -->
private fun StripPage.bubbles(): List<StripBubble> = readingOrder(regions.orEmpty()).mapIndexed { index, region ->
    StripBubble(
        pageKey = key,
        index = index,
        // KMK <--
        region = region,
        top = top + (region.y * height).roundToInt(),
        bottom = top + ((region.y + region.height) * height).roundToInt(),
    )
}

internal sealed interface StripStep {
    data class Speak(val bubble: StripBubble, val scrollBy: Int) : StripStep
    data class WaitFor(val pageKey: String, val scrollBy: Int) : StripStep
    data object End : StripStep
}

internal fun nextStripStep(
    pages: List<StripPage>,
    viewportHeight: Int,
    spoken: Set<Pair<String, Int>>,
    anchorFraction: Float = 1f / 3,
): StripStep {
    val anchor = (viewportHeight * anchorFraction).roundToInt()
    for (page in pages) {
        if (page.regions == null) {
            return StripStep.WaitFor(page.key, (page.top - anchor).coerceAtLeast(0))
        }
        // KMK -->
        for (bubble in page.bubbles()) {
            if (page.key to bubble.index in spoken || bubble.bottom <= 0) continue
            // KMK <--
            val scrollBy = when {
                bubble.top >= 0 && bubble.bottom <= viewportHeight -> 0
                bubble.bottom - bubble.top > viewportHeight -> bubble.top.coerceAtLeast(0)
                else -> (bubble.top - anchor).coerceAtLeast(0)
            }
            return StripStep.Speak(bubble, scrollBy)
        }
    }
    return StripStep.End
}
