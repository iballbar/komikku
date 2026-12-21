package eu.kanade.tachiyomi.translation

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

class TranslationReadingTest {
    @Test
    fun `regions read across a row in the chosen direction and top to bottom`() {
        val left = TranslationRegion("left", 0.1f, 0.11f, 0.2f, 0.2f)
        val right = TranslationRegion("right", 0.7f, 0.1f, 0.2f, 0.2f)
        val bottom = TranslationRegion("bottom", 0.8f, 0.5f, 0.2f, 0.2f)
        readingOrder(listOf(left, bottom, right)).map { it.text } shouldBe listOf("left", "right", "bottom")
        readingOrder(listOf(left, bottom, right), ReadingDirection.RightToLeft).map { it.text } shouldBe
            listOf("right", "left", "bottom")
    }

    @Test
    fun `reading direction is stored separately for each manga`() {
        val preferences = TranslationPreferences(SharingStringStore())
        preferences.resolvedReadingDirection(10) shouldBe ReadingDirection.LeftToRight
        preferences.readingDirection(10).set(ReadingDirection.RightToLeft.stored)
        preferences.resolvedReadingDirection(10) shouldBe ReadingDirection.RightToLeft
        preferences.resolvedReadingDirection(11) shouldBe ReadingDirection.LeftToRight
        readingDirectionKey(10) shouldBe "kmk_translation_reading_direction_10"
    }

    @Test
    fun `a bubble below stays below when its box only nicks the one above`() {
        val upper = TranslationRegion("upper", 0.1f, 0.10f, 0.3f, 0.10f)
        val lower = TranslationRegion("lower", 0.55f, 0.18f, 0.3f, 0.10f)
        readingOrder(listOf(lower, upper)).map { it.text } shouldBe listOf("upper", "lower")
    }

    @Test
    fun `interval respects minimum text speed and cap`() {
        readingIntervalMillis(2_000, 0, 10) shouldBe 2_000
        readingIntervalMillis(2_000, 10, 10) shouldBe 2_000
        readingIntervalMillis(2_000, 100, 10) shouldBe 10_000
        readingIntervalMillis(2_000, 100, 20) shouldBe 5_000
        readingIntervalMillis(2_000, 10_000, 10) shouldBe 62_000
    }

    /** A set value is visible to the next [PreferenceStore.getString] call, as on device. */
    private class SharingStringStore(
        private val others: PreferenceStore = InMemoryPreferenceStore(),
    ) : PreferenceStore by others {
        private val values = mutableMapOf<String, String>()

        override fun getString(key: String, defaultValue: String): Preference<String> = Stored(key, defaultValue, values)

        override fun getAll(): Map<String, *> = values

        private class Stored(
            private val key: String,
            private val defaultValue: String,
            private val values: MutableMap<String, String>,
        ) : Preference<String> {
            override fun key() = key

            override fun get() = values[key] ?: defaultValue

            override fun set(value: String) {
                values[key] = value
            }

            override fun isSet() = key in values

            override fun delete() {
                values.remove(key)
            }

            override fun defaultValue() = defaultValue

            override fun changes(): Flow<String> = MutableStateFlow(get())

            override fun stateIn(scope: CoroutineScope): StateFlow<String> = MutableStateFlow(get())
        }
    }
}
