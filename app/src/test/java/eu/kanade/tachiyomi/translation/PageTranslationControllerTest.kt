package eu.kanade.tachiyomi.translation

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.domain.chapter.model.Chapter
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class PageTranslationControllerTest {
    @TempDir
    lateinit var cacheDir: File

    private val visionCalls = AtomicInteger()

    @Volatile
    private var visionAnswer = "first"

    @Test
    fun `a page the ocr server could not read is served from the cache on the next visit`() {
        runBlocking {
            val page = chapterPage()
            translated(controller(ocrUrl = OCR_URL), page) shouldBe "first"
            visionCalls.get() shouldBe 1

            // Reopening the reader builds a new controller over the same cache, and the OCR server is still up.
            translated(controller(ocrUrl = OCR_URL), page) shouldBe "first"
            visionCalls.get() shouldBe 1
        }
    }

    @Test
    fun `retry asks the model again and its answer replaces the cached page`() {
        runBlocking {
            val page = chapterPage()
            val controller = controller(ocrUrl = "")
            translated(controller, page) shouldBe "first"

            visionAnswer = "second"
            controller.retry(page)
            awaitText(controller, page) shouldBe "second"
            visionCalls.get() shouldBe 2

            translated(controller(ocrUrl = ""), page) shouldBe "second"
            visionCalls.get() shouldBe 2
        }
    }

    // KMK -->
    @Test
    fun `the page's own text is spoken and the translation endpoint is never asked`() {
        runBlocking {
            val store = store(OCR_URL, readRecognized = true)
            val controller = controller(store, ocrServer(OCR_LINE))
            val page = chapterPage()
            controller.onPageSelected(page)
            val region = withTimeout(10_000) {
                controller.state(page).first { it is PageTranslationState.Ready || it is PageTranslationState.Failed }
            }.shouldBeInstanceOf<PageTranslationState.Ready>().page.regions.single()
            val preferences = TranslationPreferences(store)
            val spoken = utterance(region, preferences.targetLanguage.get())

            println(
                "stored kmk_translation_read_recognized=${preferences.readRecognized.get()}" +
                    " | OCR text=$OCR_TEXT" +
                    " | spoken text=${spoken.text} (${spoken.locale.toLanguageTag()})" +
                    " | target language=${preferences.targetLanguage.get()}" +
                    " | translation requests=${visionCalls.get()}",
            )
            preferences.readRecognized.get() shouldBe true
            spoken shouldBe Utterance(OCR_TEXT, Locale.forLanguageTag("ja-JP"))
            visionCalls.get() shouldBe 0
        }
    }

    @Test
    fun `pre-translation still translates while the page's own text is read, each in its own cache entry`() {
        runBlocking {
            val store = store(OCR_URL, readRecognized = true)
            val controller = controller(store, ocrServer(OCR_LINE))
            val page = chapterPage()
            translated(controller, page) shouldBe OCR_TEXT
            visionCalls.get() shouldBe 0

            val pre = controller.translateImage(7L, null, ByteArray(0))
            pre.shouldBeInstanceOf<ImageTranslation.Translated>().page.regions.single().text shouldBe "สวัสดี"
            visionCalls.get() shouldBe 1

            translated(controller(store, ocrServer(OCR_LINE)), page) shouldBe OCR_TEXT
            controller.translateImage(7L, null, ByteArray(0))
            visionCalls.get() shouldBe 1

            val preferences = TranslationPreferences(store)
            val whileOn = preferences.fingerprint()
            preferences.fingerprint(PageText.Recognized) shouldNotBe whileOn
            preferences.readRecognized.set(false)
            preferences.fingerprint() shouldBe whileOn
            preferences.fingerprint(preferences.pageText()) shouldBe whileOn
        }
    }

    @Test
    fun `without an ocr server the page's own text is unavailable and nothing is translated instead`() {
        runBlocking {
            val controller = controller(store(ocrUrl = "", readRecognized = true), ocrServer(OCR_LINE))
            val page = chapterPage()
            controller.onPageSelected(page)
            withTimeout(10_000) {
                controller.state(page).first { it is PageTranslationState.Ready || it is PageTranslationState.Failed }
            } shouldBe PageTranslationState.Failed
            visionCalls.get() shouldBe 0
        }
    }

    @Test
    fun `unreadable text is not stored and nothing is sent for translation`() {
        runBlocking {
            val line = """{"text":"***","confidence":0.99,"box":[[10,10],[40,10],[40,30],[10,30]]}"""
            val controller = controller(store(OCR_URL, readRecognized = true), ocrServer(line))
            val page = chapterPage()
            controller.onPageSelected(page)
            withTimeout(10_000) {
                controller.state(page).first { it is PageTranslationState.Ready || it is PageTranslationState.Failed }
            } shouldBe PageTranslationState.Failed
            visionCalls.get() shouldBe 0
            controller.onPageSelected(page)
            withTimeout(10_000) {
                controller.state(page).first { it is PageTranslationState.Ready || it is PageTranslationState.Failed }
            } shouldBe PageTranslationState.Failed
            visionCalls.get() shouldBe 0
        }
    }
    // KMK <--

    private suspend fun translated(controller: PageTranslationController, page: ReaderPage): String {
        controller.onPageSelected(page)
        return awaitText(controller, page)
    }

    private suspend fun awaitText(controller: PageTranslationController, page: ReaderPage): String {
        val state = withTimeout(10_000) {
            controller.state(page).first { it is PageTranslationState.Ready || it is PageTranslationState.Failed }
        }
        return state.shouldBeInstanceOf<PageTranslationState.Ready>().page.regions.single().text
    }

    // KMK -->
    private fun controller(ocrUrl: String) = controller(store(ocrUrl), ocrServer(lines = ""))

    private fun store(ocrUrl: String, readRecognized: Boolean = false) = InMemoryPreferenceStore(
        sequenceOf<InMemoryPreference<*>>(
            InMemoryPreference("kmk_translation_enabled", true, false),
            InMemoryPreference("kmk_translation_base_url", "http://192.168.1.10:8001/v1", ""),
            InMemoryPreference("kmk_translation_model", "gpt-4o", ""),
            InMemoryPreference("kmk_translation_ocr_url", ocrUrl, ""),
            InMemoryPreference("kmk_translation_read_recognized", readRecognized, false),
        ),
    )

    private fun controller(store: InMemoryPreferenceStore, http: OkHttpClient): PageTranslationController {
        // KMK <--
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
            preferences = TranslationPreferences(store),
            secrets = secrets,
            cache = TranslationCache(cacheDir),
            http = http,
            encoder = encoder,
            // KMK -->
            vision = VisionChat { request ->
                visionCalls.incrementAndGet()
                if (request.system == ocrSystemPrompt()) {
                    """{"translations":[{"index":0,"text":"สวัสดี"}]}"""
                } else {
                    """{"regions":[{"text":"$visionAnswer","x":0.1,"y":0.1,"width":0.3,"height":0.1}]}"""
                }
            },
            // KMK <--
            ocrHttp = OpenThaiOcrClient(http),
        )
    }

    /** Answers the health check, then finds [lines]. With none, the page falls back to the vision model. */
    private fun ocrServer(lines: String): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val body = if (request.url.encodedPath == "/health") "{}" else """{"lines":[$lines]}"""
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
    }

    private fun chapterPage(): ReaderPage {
        val chapter = ReaderChapter(Chapter.create().copy(id = 7L))
        val page = ReaderPage(index = 0, url = "https://example.org/7/1", imageUrl = "https://example.org/7/1.jpg")
        // An empty image keeps ImageUtil away from the native decoder, which unit tests cannot load.
        page.stream = { ByteArrayInputStream(ByteArray(0)) }
        page.status = Page.State.Ready
        page.chapter = chapter
        chapter.state = ReaderChapter.State.Loaded(listOf(page))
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

    private companion object {
        const val OCR_URL = "http://192.168.69.60:8765"

        // KMK -->
        const val OCR_TEXT = "こんにちは"
        const val OCR_LINE = """{"text":"$OCR_TEXT","confidence":0.95,"box":[[10,20],[200,20],[200,80],[10,80]]}"""
        // KMK <--
    }
}
