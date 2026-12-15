package eu.kanade.tachiyomi.translation

import android.content.res.Resources
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.domain.chapter.model.Chapter
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class PageTranslationControllerTest {
    @TempDir
    lateinit var cacheDir: File

    private val visionCalls = AtomicInteger()

    @Volatile
    private var visionAnswer = "first"

    @BeforeEach
    fun stubDisplay() {
        // ImageUtil reads the display size when it loads, and Resources is only a stub in unit tests.
        mockkStatic(Resources::class)
        every { Resources.getSystem() } returns mockk(relaxed = true)
    }

    @AfterEach
    fun unstubDisplay() {
        unmockkStatic(Resources::class)
    }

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

    private fun controller(ocrUrl: String): PageTranslationController {
        val store = InMemoryPreferenceStore(
            sequenceOf<InMemoryPreference<*>>(
                InMemoryPreference("kmk_translation_enabled", true, false),
                InMemoryPreference("kmk_translation_base_url", "http://192.168.1.10:8001/v1", ""),
                InMemoryPreference("kmk_translation_model", "gpt-4o", ""),
                InMemoryPreference("kmk_translation_ocr_url", ocrUrl, ""),
            ),
        )
        val secrets = mockk<TranslationSecretStore> {
            every { apiKey() } returns "sk-test"
            every { ocrToken() } returns ""
        }
        // The real encoder decodes with android.graphics, which unit tests cannot run.
        val encoder = mockk<PageImageEncoder> { every { encode(any()) } returns encodedPage() }
        val http = ocrServerWithoutText()
        return PageTranslationController(
            preferences = TranslationPreferences(store),
            secrets = secrets,
            cache = TranslationCache(cacheDir),
            http = http,
            encoder = encoder,
            vision = VisionChat {
                visionCalls.incrementAndGet()
                """{"regions":[{"text":"$visionAnswer","x":0.1,"y":0.1,"width":0.3,"height":0.1}]}"""
            },
            ocrHttp = OpenThaiOcrClient(http),
        )
    }

    /** Answers the health check, then finds no text, so the page falls back to the vision model. */
    private fun ocrServerWithoutText(): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val body = if (request.url.encodedPath == "/health") "{}" else """{"lines":[]}"""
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
    }
}
