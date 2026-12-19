package eu.kanade.tachiyomi.translation

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TranslationReadingTest {
    @Test
    fun `regions read right to left within rows and top to bottom`() {
        val left = TranslationRegion("left", 0.1f, 0.11f, 0.2f, 0.2f)
        val right = TranslationRegion("right", 0.7f, 0.1f, 0.2f, 0.2f)
        val bottom = TranslationRegion("bottom", 0.8f, 0.5f, 0.2f, 0.2f)
        readingOrder(listOf(left, bottom, right)).map { it.text } shouldBe listOf("right", "left", "bottom")
    }

    @Test
    fun `interval respects minimum text speed and cap`() {
        readingIntervalMillis(2_000, 0, 10) shouldBe 2_000
        readingIntervalMillis(2_000, 10, 10) shouldBe 2_000
        readingIntervalMillis(2_000, 100, 10) shouldBe 10_000
        readingIntervalMillis(2_000, 100, 20) shouldBe 5_000
        readingIntervalMillis(2_000, 10_000, 10) shouldBe 62_000
    }
}
