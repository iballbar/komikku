package eu.kanade.tachiyomi.translation

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.chapter.model.Chapter
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class ChapterPreTranslatorTest {
    @TempDir
    lateinit var cacheDir: File

    private val store = FlowPreferenceStore(
        mapOf(
            "kmk_translation_base_url" to "http://192.168.1.10:8001/v1",
            "kmk_translation_model" to "gpt-4o",
        ),
    )
    private val preferences = TranslationPreferences(store)
    private val visionCalls = AtomicInteger()

    @Test
    fun `a chapter is translated once every page is cached under the current settings`() {
        runBlocking {
            val cache = TranslationCache(cacheDir)
            val fingerprint = preferences.fingerprint()
            cache.put(TranslationCacheKey(7L, fingerprint, "a"), PAGE, PagePosition(0, 2))
            stateOf(preTranslator(cache), 7L) shouldBe ChapterTranslationState.Partial(done = 1, total = 2)

            cache.put(TranslationCacheKey(7L, fingerprint, "b"), PAGE, PagePosition(1, 2))
            stateOf(preTranslator(cache), 7L) shouldBe ChapterTranslationState.Translated

            // A restart reads the progress back from the file headers.
            val translator = preTranslator(TranslationCache(cacheDir))
            stateOf(translator, 7L) shouldBe ChapterTranslationState.Translated

            // The pages were translated with another model, so they no longer count.
            preferences.model.set("gpt-4o-mini")
            stateOf(translator, 7L) shouldBe ChapterTranslationState.None

            preferences.model.set("gpt-4o")
            stateOf(translator, 7L) shouldBe ChapterTranslationState.Translated
        }
    }

    @Test
    fun `a page stored without its position counts for nothing`() {
        runBlocking {
            val cache = TranslationCache(cacheDir)
            cache.put(TranslationCacheKey(7L, preferences.fingerprint(), "a"), PAGE)

            stateOf(preTranslator(cache), 7L) shouldBe ChapterTranslationState.None
        }
    }

    @Test
    fun `the reader serves a pre-translated page without asking the model`() {
        runBlocking {
            val cache = TranslationCache(cacheDir)
            val chapter = Chapter.create().copy(id = 7L)
            val images = FakeChapterImages(mapOf(7L to IMAGES))
            val translator = preTranslator(cache, images = images)

            translator.enqueue(listOf(chapter))
            withTimeout(10_000) { translator.states().first { it[7L] == ChapterTranslationState.Translated } }
            visionCalls.get() shouldBe IMAGES.size
            translator.queue.value shouldBe emptyMap()

            // Pre-translating doesn't need the reader's switch, but the reader only translates with it on.
            preferences.enabled.set(true)
            // Opening the chapter builds a new controller over the same cache.
            val page = readerPage(chapterId = 7L, index = 1, bytes = IMAGES[1])
            val reader = controller(cache)
            reader.onPageSelected(page)
            val state = withTimeout(10_000) {
                reader.state(page).first { it is PageTranslationState.Ready || it is PageTranslationState.Failed }
            }
            val ready = state.shouldBeInstanceOf<PageTranslationState.Ready>()
            ready.page.regions.single().text shouldBe "สวัสดี"
            visionCalls.get() shouldBe IMAGES.size
        }
    }

    @Test
    fun `cancelling stops the running chapter and drops the queued one`() {
        runBlocking {
            // Both permits end up in requests that never answer.
            val started = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val stoppedCalls = AtomicInteger()
            val vision = VisionChat {
                if (visionCalls.incrementAndGet() == 2) started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    if (stoppedCalls.incrementAndGet() == 2) stopped.complete(Unit)
                }
            }
            val images = FakeChapterImages(mapOf(7L to IMAGES, 8L to IMAGES))
            val translator = preTranslator(TranslationCache(cacheDir), images = images, vision = vision)

            translator.enqueue(listOf(Chapter.create().copy(id = 7L)))
            withTimeout(10_000) { started.await() }
            translator.enqueue(listOf(Chapter.create().copy(id = 8L)))
            val states = withTimeout(10_000) {
                translator.states().first { it[8L] == ChapterTranslationState.Queued }
            }
            states[7L].shouldBeInstanceOf<ChapterTranslationState.Running>()

            // Chapter 8 goes first, so it can't take the lane that chapter 7 gives up.
            translator.cancel(listOf(8L, 7L))
            withTimeout(10_000) { stopped.await() }
            translator.queue.value shouldBe emptyMap()
            translator.states().first() shouldBe emptyMap()
            images.opened shouldBe listOf(7L)
            visionCalls.get() shouldBe 2
        }
    }

    private suspend fun stateOf(translator: ChapterPreTranslator, chapterId: Long): ChapterTranslationState {
        val states = withTimeout(10_000) { translator.states().first() }
        return states[chapterId] ?: ChapterTranslationState.None
    }

    private fun preTranslator(
        cache: TranslationCache,
        images: ChapterImages = FakeChapterImages(emptyMap()),
        vision: VisionChat = answering(),
    ): ChapterPreTranslator {
        return ChapterPreTranslator(
            controller = controller(cache, vision),
            cache = cache,
            preferences = preferences,
            images = images,
        )
    }

    private fun controller(cache: TranslationCache, vision: VisionChat = answering()): PageTranslationController {
        val secrets = mockk<TranslationSecretStore> {
            every { apiKey() } returns "sk-test"
            every { ocrToken() } returns ""
        }
        // The real encoder decodes with android.graphics, which unit tests cannot run.
        val encoder = mockk<PageImageEncoder> {
            every { isAnimated(any()) } returns false
            every { encode(any()) } returns encodedPage()
        }
        return PageTranslationController(
            preferences = preferences,
            secrets = secrets,
            cache = cache,
            encoder = encoder,
            vision = vision,
        )
    }

    private fun answering(): VisionChat {
        return VisionChat {
            visionCalls.incrementAndGet()
            """{"regions":[{"text":"สวัสดี","x":0.1,"y":0.1,"width":0.3,"height":0.1}]}"""
        }
    }

    private fun readerPage(chapterId: Long, index: Int, bytes: ByteArray): ReaderPage {
        val chapter = ReaderChapter(Chapter.create().copy(id = chapterId))
        val pages = IMAGES.indices.map { ReaderPage(index = it, url = "https://example.org/$chapterId/$it") }
        val page = pages[index]
        page.stream = { bytes.inputStream() }
        page.status = Page.State.Ready
        pages.forEach { it.chapter = chapter }
        chapter.state = ReaderChapter.State.Loaded(pages)
        return page
    }

    private fun encodedPage(): EncodedPage {
        val slice = PageGeometry.Slice(0, 0, 1000)
        return EncodedPage(
            sha256 = "unused",
            width = 1000,
            height = 1000,
            slices = listOf(EncodedSlice(byteArrayOf(1), slice, scale = 1f, outputWidth = 1000, outputHeight = 1000)),
        )
    }

    /** Chapters already on disk, with the chapters whose pages were opened. */
    private class FakeChapterImages(private val chapters: Map<Long, List<ByteArray>>) : ChapterImages {
        val opened = CopyOnWriteArrayList<Long>()

        override suspend fun awaitDownloaded(chapter: Chapter) {}

        override suspend fun <T> read(chapter: Chapter, block: suspend (List<PageImage>) -> T): T {
            opened += chapter.id
            val pages = chapters.getValue(chapter.id).mapIndexed { index, bytes ->
                PageImage(index) { bytes.inputStream() }
            }
            return block(pages)
        }
    }

    /** Unlike InMemoryPreferenceStore, a set value is seen by every reader and by [Preference.changes]. */
    private class FlowPreferenceStore(private val initial: Map<String, Any>) : PreferenceStore {
        private val preferences = ConcurrentHashMap<String, Preference<*>>()

        override fun getString(key: String, defaultValue: String) = preference(key, defaultValue)

        override fun getLong(key: String, defaultValue: Long) = preference(key, defaultValue)

        override fun getInt(key: String, defaultValue: Int) = preference(key, defaultValue)

        override fun getFloat(key: String, defaultValue: Float) = preference(key, defaultValue)

        override fun getBoolean(key: String, defaultValue: Boolean) = preference(key, defaultValue)

        override fun getStringSet(key: String, defaultValue: Set<String>) = preference(key, defaultValue)

        override fun <T> getObjectFromString(
            key: String,
            defaultValue: T,
            serializer: (T) -> String,
            deserializer: (String) -> T,
        ) = preference(key, defaultValue)

        override fun <T> getObjectFromInt(
            key: String,
            defaultValue: T,
            serializer: (T) -> Int,
            deserializer: (Int) -> T,
        ) = preference(key, defaultValue)

        override fun getAll(): Map<String, *> = preferences.mapValues { it.value.get() }

        @Suppress("UNCHECKED_CAST")
        private fun <T> preference(key: String, defaultValue: T): Preference<T> {
            return preferences.getOrPut(key) {
                FlowPreference(key, initial[key] as T? ?: defaultValue, defaultValue)
            } as Preference<T>
        }
    }

    private class FlowPreference<T>(
        private val key: String,
        initial: T,
        private val defaultValue: T,
    ) : Preference<T> {
        private val value = MutableStateFlow(initial)

        override fun key(): String = key

        override fun get(): T = value.value

        override fun set(value: T) {
            this.value.value = value
        }

        override fun isSet(): Boolean = true

        override fun delete() {
            value.value = defaultValue
        }

        override fun defaultValue(): T = defaultValue

        override fun changes(): Flow<T> = value

        override fun stateIn(scope: CoroutineScope): StateFlow<T> = value
    }

    private companion object {
        val PAGE = TranslationPage(1000, 1000, listOf(TranslationRegion("สวัสดี", 0.1f, 0.1f, 0.3f, 0.1f)))
        val IMAGES = listOf(byteArrayOf(1), byteArrayOf(2), byteArrayOf(3))
    }
}
