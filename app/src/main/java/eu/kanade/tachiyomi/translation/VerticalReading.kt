package eu.kanade.tachiyomi.translation

import kotlin.math.roundToInt
import kotlin.math.roundToLong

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

internal fun stripBubbles(
    pages: List<StripPage>,
    direction: ReadingDirection = ReadingDirection.LeftToRight,
): List<StripBubble> =
    pages.takeWhile { it.regions != null }.flatMap { page -> page.bubbles(direction) }

// KMK -->
private fun StripPage.bubbles(direction: ReadingDirection): List<StripBubble> =
    readingOrder(regions.orEmpty(), direction).mapIndexed { index, region ->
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
    direction: ReadingDirection = ReadingDirection.LeftToRight,
): StripStep {
    val anchor = (viewportHeight * anchorFraction).roundToInt()
    for (page in pages) {
        if (page.regions == null) {
            return StripStep.WaitFor(page.key, (page.top - anchor).coerceAtLeast(0))
        }
        // KMK -->
        for (bubble in page.bubbles(direction)) {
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

// KMK -->
internal const val DEFAULT_SPEECH_PACE = 70f
internal const val DEFAULT_SCREEN_MILLIS = 6000L
internal const val MIN_SCROLL_MILLIS = 600L
private const val MIN_SPEECH_PACE = 20f
private const val MAX_SPEECH_PACE = 400f
private const val PACE_WEIGHT = 0.3f

internal data class PacedScroll(val distance: Int, val durationMillis: Long)

/** Estimated speaking time in milliseconds, with [pace] in milliseconds per character at 1.0x. */
internal fun estimateSpeechMillis(chars: Int, pace: Float, rate: Float): Long =
    (chars * pace / rate.coerceAtLeast(0.1f)).roundToLong()

/** Moves the running pace toward the pace of one finished utterance. */
internal fun updateSpeechPace(pace: Float, chars: Int, elapsedMillis: Long, rate: Float): Float {
    if (chars <= 0 || elapsedMillis <= 0) return pace
    val sample = (elapsedMillis * rate.coerceAtLeast(0.1f) / chars).coerceIn(MIN_SPEECH_PACE, MAX_SPEECH_PACE)
    return pace + (sample - pace) * PACE_WEIGHT
}

/** Milliseconds to scroll one screen height without speech: the auto-scroll interval when it is on. */
internal fun stripScreenMillis(autoScroll: Boolean, intervalSeconds: Float): Long =
    if (autoScroll && intervalSeconds > 0) (intervalSeconds * 1000).roundToLong() else DEFAULT_SCREEN_MILLIS

internal fun pacedMillis(durationMillis: Long): Long = durationMillis.coerceAtLeast(MIN_SCROLL_MILLIS)

/** Time to scroll [distance] at one screen height per [screenMillis]. */
internal fun steadyScrollMillis(distance: Int, viewportHeight: Int, screenMillis: Long): Long =
    pacedMillis(distance.toLong() * screenMillis / viewportHeight.coerceAtLeast(1))

/** One screen at a time. A jump to a bubble that is not laid out yet stalls the recycler. */
internal fun approachDistance(scrollBy: Int, viewportHeight: Int): Int {
    if (scrollBy <= 0 || viewportHeight <= 0) return 0
    return minOf(scrollBy, viewportHeight)
}

/** Pixels to move on one frame so [distance] takes [durationMillis]. */
internal fun frameScrollStep(distance: Int, durationMillis: Long, frameMillis: Long = 16L): Int {
    if (distance <= 0 || durationMillis <= 0 || frameMillis <= 0) return 0
    return (distance.toLong() * frameMillis / durationMillis).toInt().coerceAtLeast(1)
}

/** Keep moving through a gap. Read-aloud is already the thing driving the scroll. */
internal fun keepScrollingPastGap(menuVisible: Boolean, canScrollDown: Boolean): Boolean =
    !menuVisible && canScrollDown

/**
 * Scroll to run while [current] is spoken: bring the [following] bubble to the anchor by the time
 * speech ends, keeping all of [current] on screen.
 */
internal fun scrollWhileSpeaking(
    current: StripBubble,
    following: StripStep,
    viewportHeight: Int,
    speechMillis: Long,
    screenMillis: Long,
    anchorFraction: Float = 1f / 3,
): PacedScroll {
    val anchor = (viewportHeight * anchorFraction).roundToInt()
    val wanted = when (following) {
        is StripStep.Speak -> following.bubble.top - anchor
        is StripStep.WaitFor -> following.scrollBy
        StripStep.End -> (viewportHeight.toLong() * speechMillis / screenMillis.coerceAtLeast(1)).toInt()
    }
    val distance = wanted.coerceAtMost(current.top - viewportHeight / 20).coerceAtLeast(0)
    return PacedScroll(distance, if (distance == 0) 0 else pacedMillis(speechMillis))
}
// KMK <--
