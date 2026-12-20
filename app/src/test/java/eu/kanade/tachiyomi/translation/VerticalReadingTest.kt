package eu.kanade.tachiyomi.translation

import io.kotest.matchers.floats.plusOrMinus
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
        stripBubbles(pages).map { it.region.text } shouldBe listOf("left", "right", "lower", "next")
        stripBubbles(pages, ReadingDirection.RightToLeft).map { it.region.text } shouldBe
            listOf("right", "left", "lower", "next")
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

    // KMK -->
    private fun bubble(top: Int, bottom: Int) = StripBubble("page", 0, region("text", 0f, 0f), top, bottom)

    private fun speak(top: Int) = StripStep.Speak(bubble(top, top + 100), 0)

    @Test
    fun `speaking scroll brings the next bubble to the anchor over the speech time`() {
        scrollWhileSpeaking(bubble(500, 600), speak(700), 900, 2000, 6000) shouldBe PacedScroll(400, 2000)
    }

    @Test
    fun `speaking scroll keeps the spoken bubble on screen`() {
        scrollWhileSpeaking(bubble(300, 400), speak(800), 900, 2000, 6000) shouldBe PacedScroll(255, 2000)
        scrollWhileSpeaking(bubble(-50, 200), speak(800), 900, 2000, 6000) shouldBe PacedScroll(0, 0)
    }

    @Test
    fun `speaking scroll holds when the next bubble is already at the anchor`() {
        scrollWhileSpeaking(bubble(300, 400), speak(300), 900, 2000, 6000) shouldBe PacedScroll(0, 0)
        scrollWhileSpeaking(bubble(300, 400), speak(250), 900, 2000, 6000) shouldBe PacedScroll(0, 0)
    }

    @Test
    fun `speaking the last bubble moves at the steady pace`() {
        scrollWhileSpeaking(bubble(400, 600), StripStep.End, 900, 2000, 6000) shouldBe PacedScroll(300, 2000)
    }

    @Test
    fun `speaking scroll moves toward a page still translating`() {
        scrollWhileSpeaking(bubble(600, 700), StripStep.WaitFor("next", 450), 900, 2000, 6000) shouldBe
            PacedScroll(450, 2000)
    }

    @Test
    fun `short speech scrolls no faster than the minimum duration`() {
        scrollWhileSpeaking(bubble(300, 600), speak(500), 900, 200, 6000) shouldBe PacedScroll(200, 600)
    }

    @Test
    fun `speech estimate scales with length and rate`() {
        estimateSpeechMillis(20, 70f, 1f) shouldBe 1400L
        estimateSpeechMillis(20, 70f, 2f) shouldBe 700L
        estimateSpeechMillis(20, 70f, 0.5f) shouldBe 2800L
    }

    @Test
    fun `speech pace learns from finished utterances`() {
        updateSpeechPace(70f, 10, 1000, 1f) shouldBe (79f plusOrMinus 0.001f)
        updateSpeechPace(70f, 10, 500, 2f) shouldBe (79f plusOrMinus 0.001f)
        updateSpeechPace(79f, 10, 1000, 1f) shouldBe (85.3f plusOrMinus 0.001f)
    }

    @Test
    fun `speech pace ignores empty utterances and clamps outliers`() {
        updateSpeechPace(70f, 0, 1000, 1f) shouldBe 70f
        updateSpeechPace(70f, 10, 0, 1f) shouldBe 70f
        updateSpeechPace(70f, 10, 60000, 1f) shouldBe (169f plusOrMinus 0.001f)
    }

    @Test
    fun `a far bubble is approached one screen at a time`() {
        approachDistance(2400, 800) shouldBe 800
        approachDistance(300, 800) shouldBe 300
        approachDistance(0, 800) shouldBe 0
        approachDistance(400, 0) shouldBe 0
    }

    @Test
    fun `a frame step keeps the pace and never freezes a real distance`() {
        frameScrollStep(800, 6000) shouldBe 2
        frameScrollStep(1000, 1000, frameMillis = 100) shouldBe 100
        frameScrollStep(30, 6000) shouldBe 1
        frameScrollStep(0, 6000) shouldBe 0
        frameScrollStep(800, 0) shouldBe 0
    }

    @Test
    fun `a gap keeps scrolling until the strip cannot move`() {
        keepScrollingPastGap(menuVisible = false, canScrollDown = true) shouldBe true
        keepScrollingPastGap(menuVisible = true, canScrollDown = true) shouldBe false
        keepScrollingPastGap(menuVisible = false, canScrollDown = false) shouldBe false
    }

    @Test
    fun `steady scroll follows the screen pace with a minimum duration`() {
        steadyScrollMillis(450, 900, 6000) shouldBe 3000L
        steadyScrollMillis(30, 900, 6000) shouldBe 600L
    }

    @Test
    fun `screen pace uses the auto scroll interval only when auto scroll is on`() {
        stripScreenMillis(true, 3f) shouldBe 3000L
        stripScreenMillis(false, 3f) shouldBe 6000L
        stripScreenMillis(true, -1f) shouldBe 6000L
    }
    // KMK <--
}
