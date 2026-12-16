package eu.kanade.tachiyomi.translation

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class VerticalReadingTest {
    private fun region(text: String, x: Float, y: Float, height: Float = 0.1f) =
        TranslationRegion(text, x, y, 0.2f, height)

    // KMK -->
    @Test
    fun `strip regions wait only for loading pages`() {
        val regions = listOf(region("text", 0f, 0.1f))
        val page = TranslationPage(100, 100, regions)
        stripRegions(PageTranslationState.Ready(page, "fingerprint")) shouldBe regions
        stripRegions(PageTranslationState.Loading()) shouldBe null
        stripRegions(PageTranslationState.Idle) shouldBe emptyList()
        stripRegions(PageTranslationState.Failed) shouldBe emptyList()
    }
    // KMK <--

    @Test
    fun `orders bubbles across pages and right to left within rows`() {
        val left = region("left", 0.1f, 0.1f)
        val right = region("right", 0.7f, 0.1f)
        val lower = region("lower", 0.2f, 0.5f)
        val next = region("next", 0.3f, 0.1f)
        val pages = listOf(
            StripPage("one", 0, 1000, listOf(left, lower, right)),
            StripPage("two", 1000, 1000, listOf(next)),
        )
        stripBubbles(pages).map { it.region.text } shouldBe listOf("right", "left", "lower", "next")
        stripBubbles(pages).map { it.top } shouldBe listOf(100, 100, 500, 1100)
        // KMK -->
        stripBubbles(pages).map { it.index } shouldBe listOf(0, 1, 2, 0)
        // KMK <--
    }

    @Test
    fun `visible bubble requires no scroll`() {
        val page = StripPage("one", 0, 600, listOf(region("one", 0f, 0.5f)))
        (nextStripStep(listOf(page), 600, emptySet()) as StripStep.Speak).scrollBy shouldBe 0
    }

    @Test
    fun `bubble below viewport moves to one third`() {
        val page = StripPage("one", 600, 600, listOf(region("one", 0f, 0.5f)))
        (nextStripStep(listOf(page), 600, emptySet()) as StripStep.Speak).scrollBy shouldBe 700
    }

    @Test
    fun `bubble taller than viewport aligns at top`() {
        val page = StripPage("one", 700, 1000, listOf(region("one", 0f, 0.1f, 0.8f)))
        (nextStripStep(listOf(page), 600, emptySet()) as StripStep.Speak).scrollBy shouldBe 800
    }

    @Test
    fun `bubbles above viewport are skipped`() {
        val page = StripPage("one", -500, 1000, listOf(region("past", 0f, 0.1f), region("visible", 0f, 0.6f)))
        (nextStripStep(listOf(page), 600, emptySet()) as StripStep.Speak).bubble.region.text shouldBe "visible"
    }

    @Test
    fun `spoken bubbles are skipped by page and reading index`() {
        val page = StripPage("one", 0, 1000, listOf(region("first", 0f, 0.1f), region("second", 0f, 0.3f)))
        (nextStripStep(listOf(page), 600, setOf("one" to 0)) as StripStep.Speak).bubble.region.text shouldBe "second"
    }

    @Test
    fun `unready page blocks later bubbles`() {
        val pages = listOf(
            StripPage("one", 0, 600, listOf(region("first", 0f, 0.1f))),
            StripPage("waiting", 900, 600, null),
            StripPage("later", 1500, 600, listOf(region("later", 0f, 0.1f))),
        )
        stripBubbles(pages).map { it.region.text } shouldBe listOf("first")
        nextStripStep(pages, 600, setOf("one" to 0)) shouldBe StripStep.WaitFor("waiting", 700)
    }

    @Test
    fun `empty strip ends`() {
        nextStripStep(emptyList(), 600, emptySet()) shouldBe StripStep.End
    }
}
