package eu.kanade.tachiyomi.translation

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class PageTranslationTest {
    @Test
    fun `a short page is one slice and a tall strip is overlapped`() {
        PageGeometry.buildSlices(1000) shouldBe listOf(PageGeometry.Slice(0, 0, 1000))
        PageGeometry.buildSlices(1200) shouldBe listOf(PageGeometry.Slice(0, 0, 1200))

        val slices = PageGeometry.buildSlices(2000)
        slices shouldBe listOf(
            PageGeometry.Slice(0, 0, 900),
            PageGeometry.Slice(1, 820, 1720),
            PageGeometry.Slice(2, 1640, 2000),
        )
        val owned = slices.indices.map { PageGeometry.ownedRange(slices, it) }
        owned.first() shouldBe (0 to 860)
        owned[1] shouldBe (860 to 1680)
        owned.last() shouldBe (1680 to 2000)
        PageGeometry.owns(slices, 0, 859.9f) shouldBe true
        PageGeometry.owns(slices, 0, 860f) shouldBe false
        PageGeometry.owns(slices, 2, 1680f) shouldBe true
    }

    @Test
    fun `ocr server base strips a trailing slash or ocr path`() {
        ocrServerBase("http://192.168.69.60:8765") shouldBe "http://192.168.69.60:8765"
        ocrServerBase("http://192.168.69.60:8765/") shouldBe "http://192.168.69.60:8765"
        ocrServerBase("http://192.168.69.60:8765/ocr") shouldBe "http://192.168.69.60:8765"
        ocrServerBase("http://192.168.69.60:8765/ocr/") shouldBe "http://192.168.69.60:8765"
        ocrServerBase("  http://192.168.69.60:8765/v1/recognize  ") shouldBe "http://192.168.69.60:8765/v1/recognize"
        chatCompletionsUrl("http://host:8001/v1/") shouldBe "http://host:8001/v1/chat/completions"
        chatCompletionsUrl("http://host:8001/v1/chat/completions") shouldBe "http://host:8001/v1/chat/completions"
        bearerHeader("") shouldBe null
        bearerHeader("  secret-token  ") shouldBe "Bearer secret-token"
    }

    @Test
    fun `ocr response boxes become axis-aligned rectangles`() {
        val body = """
            {"lines":[
              {"text":"สวัสดี","confidence":0.91,"box":[[10,20],[110,22],[108,60],[12,58]]},
              {"text":"","confidence":0.4,"box":[[0,0],[1,1]]},
              {"text":"no box","confidence":0.9}
            ]}
        """.trimIndent()
        val lines = parseOcrResponse(body)
        lines shouldHaveSize 1
        lines[0].text shouldBe "สวัสดี"
        lines[0].confidence shouldBe (0.91f plusOrMinus 0.001f)
        lines[0].x0 shouldBe 10f
        lines[0].y0 shouldBe 20f
        lines[0].x1 shouldBe 110f
        lines[0].y1 shouldBe 60f
    }

    @Test
    fun `nearby lines become one bubble and the slice offset is kept`() {
        val slices = PageGeometry.buildSlices(2000)
        val regions = layoutRecognizedPage(
            pageWidth = 1000,
            pageHeight = 2000,
            slices = slices,
            recognitions = listOf(
                SliceRecognition(
                    slice = slices[1],
                    scale = 2f,
                    lines = listOf(
                        OcrLine("こんにちは", 0.9f, 20f, 140f, 200f, 180f),
                        OcrLine("世界", 0.8f, 24f, 200f, 180f, 240f),
                        // Center falls in the previous slice's owned band, so this copy is dropped.
                        OcrLine("重複", 0.9f, 10f, 10f, 40f, 30f),
                    ),
                ),
            ),
        )
        val bubble = regions!!.single()
        bubble.text shouldBe "こんにちは 世界"
        // (20/2) / 1000 = 0.01, y = 820 + 140/2 = 890 -> 890/2000 = 0.445
        bubble.x shouldBe (0.01f plusOrMinus 0.0001f)
        bubble.y shouldBe (0.445f plusOrMinus 0.0001f)
    }

    @Test
    fun `unreadable ocr falls through so the vision model can take over`() {
        layoutRecognizedPage(
            pageWidth = 100,
            pageHeight = 100,
            slices = PageGeometry.buildSlices(100),
            recognitions = listOf(
                SliceRecognition(
                    slice = PageGeometry.Slice(0, 0, 100),
                    scale = 1f,
                    lines = listOf(OcrLine("***", 0.99f, 10f, 10f, 40f, 30f)),
                ),
            ),
        ) shouldBe null
    }

    @Test
    fun `lines group when they sit on top of each other`() {
        val merged = clusterLines(
            listOf(
                TextLine("one", 0.9f, 10f, 10f, 100f, 30f),
                TextLine("two", 0.8f, 12f, 32f, 90f, 52f),
                TextLine("far", 0.9f, 10f, 400f, 80f, 420f),
            ),
        )
        merged shouldHaveSize 2
        merged[0].text shouldBe "one two"
        merged[1].text shouldBe "far"
    }

    @Test
    fun `a line under a bubble does not join the side bubble it barely crosses`() {
        val merged = clusterLines(
            listOf(
                TextLine("above", 0.9f, 10f, 10f, 80f, 30f),
                TextLine("side", 0.9f, 90f, 28f, 160f, 48f),
                TextLine("below", 0.9f, 10f, 50f, 120f, 70f),
            ),
        )
        merged.map { it.text } shouldBe listOf("above below", "side")
    }

    @Test
    fun `thai source is kept when the target is thai`() {
        needsTranslation("สวัสดีครับ", "Thai") shouldBe false
        needsTranslation("สวัสดีครับ", "th") shouldBe false
        needsTranslation("こんにちは", "Thai") shouldBe true
        needsTranslation("안녕하세요", "Korean") shouldBe false
        needsTranslation("你好", "Chinese") shouldBe false
        needsTranslation("こんにちは", "Japanese") shouldBe false
        needsTranslation("Hello", "English") shouldBe false
        needsTranslation("Hello", "Thai") shouldBe true
        needsTranslation("???", "Thai") shouldBe true
    }

    @Test
    fun `vision and translation responses survive fences and either index base`() {
        val vision = parseVisionRegions(
            """
            ```json
            {"regions":[{"text":"สวัสดี","x":0.1,"y":0.2,"width":0.3,"height":0.1}]}
            ```
            """.trimIndent(),
            imageWidth = 1000,
            imageHeight = 1000,
        )
        vision.single().text shouldBe "สวัสดี"
        vision.single().x shouldBe (0.1f plusOrMinus 0.001f)

        val pixels = parseVisionRegions(
            """{"regions":[{"translation":"hi","x":100,"y":200,"width":300,"height":100}]}""",
            imageWidth = 1000,
            imageHeight = 1000,
        )
        pixels.single().x shouldBe (0.1f plusOrMinus 0.001f)
        pixels.single().y shouldBe (0.2f plusOrMinus 0.001f)
        pixels.single().width shouldBe (0.3f plusOrMinus 0.001f)

        parseIndexedTranslations(
            """{"translations":[{"index":1,"text":"one"},{"index":2,"text":"two"}]}""",
            regionCount = 2,
        ) shouldBe mapOf(0 to "one", 1 to "two")
    }

    @Test
    fun `chat body carries the image and not the api key`() {
        val body = chatRequestJson(
            model = "gpt-4o",
            system = "sys",
            user = "translate",
            images = listOf(byteArrayOf(1, 2, 3)),
            jsonMode = true,
        )
        body.shouldContain("gpt-4o")
        body.shouldContain("data:image/jpeg;base64,")
        body.shouldNotContain("super-secret-key")
        ocrImageJson(byteArrayOf(9, 9)).shouldContain("\"image\":\"data:image/jpeg;base64,")
        assistantText(
            """{"choices":[{"message":{"content":[{"type":"text","text":"{\"regions\":[]}"}]}}]}""",
        ).shouldContain("regions")
    }

    @Test
    fun `ocr boxes are translated and thai text skips the model`() = runBlocking<Unit> {
        val page = samplePage()
        var calls = 0
        val translator = PageTranslator(
            vision = VisionChat { request ->
                calls++
                if (request.user.contains("Bubbles:")) {
                    """{"translations":[{"index":0,"text":"สวัสดี"}]}"""
                } else {
                    """{"regions":[{"text":"vision","x":0.2,"y":0.2,"width":0.4,"height":0.1}]}"""
                }
            },
            ocr = SliceOcr {
                listOf(OcrLine("こんにちは", 0.95f, 10f, 20f, 200f, 80f))
            },
        )
        val config = sampleConfig(useOcr = true)
        val translated = translator.translate(page, config)
        translated.mode shouldBe PageTranslator.MODE_OCR
        translated.page.regions.single().text shouldBe "สวัสดี"
        translated.page.regions.single().x shouldBe (0.01f plusOrMinus 0.0001f)
        calls shouldBe 1

        calls = 0
        val thai = PageTranslator(
            vision = VisionChat {
                calls++
                "{}"
            },
            ocr = SliceOcr { listOf(OcrLine("สวัสดีครับ", 0.95f, 10f, 20f, 200f, 80f)) },
        )
        val kept = thai.translate(page, config.copy(language = "Thai"))
        kept.mode shouldBe PageTranslator.MODE_OCR
        kept.page.regions.single().text shouldBe "สวัสดีครับ"
        calls shouldBe 0
    }

    @Test
    fun `a down ocr server falls back to the vision model`() = runBlocking<Unit> {
        val translator = PageTranslator(
            vision = VisionChat {
                """{"regions":[{"text":"from-vision","x":0.25,"y":0.25,"width":0.2,"height":0.1}]}"""
            },
            ocr = SliceOcr { throw java.io.IOException("connection refused") },
        )
        val outcome = translator.translate(samplePage(), sampleConfig(useOcr = true))
        outcome.mode shouldBe PageTranslator.MODE_VISION
        outcome.page.regions.single().text shouldBe "from-vision"

        val empty = PageTranslator(
            vision = VisionChat {
                """{"regions":[{"text":"also-vision","x":0.25,"y":0.25,"width":0.2,"height":0.1}]}"""
            },
            ocr = SliceOcr { emptyList() },
        )
        empty.translate(samplePage(), sampleConfig(useOcr = true)).page.regions.single().text shouldBe "also-vision"
    }

    @Test
    fun `vision is required when ocr cannot translate and no endpoint is set`() = runBlocking {
        val translator = PageTranslator(
            vision = VisionChat { "{}" },
            ocr = SliceOcr { listOf(OcrLine("こんにちは", 0.95f, 10f, 20f, 200f, 80f)) },
        )
        shouldThrow<TranslationFailure> {
            translator.translate(samplePage(), sampleConfig(useOcr = true).copy(baseUrl = "", model = ""))
        }
        Unit
    }

    // KMK -->
    @Test
    fun `read English decision preserves Thai and translates unsupported scripts`() {
        needsTranslation("สวัสดี", "Thai", false) shouldBe false
        needsTranslation("Hello", "Thai", false) shouldBe true
        needsTranslation("Hello", "Thai", true) shouldBe false
        needsTranslation("こんにちは", "Thai", true) shouldBe true
        needsTranslation("???", "Thai", true) shouldBe true
    }

    @Test
    fun `speech locales match original scripts`() {
        speechLocale(PageScript.Thai).toLanguageTag() shouldBe "th-TH"
        speechLocale(PageScript.Latin).toLanguageTag() shouldBe "en-US"
        speechLocale(targetScript("Japanese")!!).toLanguageTag() shouldBe "ja-JP"
        speechLocale(targetScript("Korean")!!).toLanguageTag() shouldBe "ko-KR"
        speechLocale(targetScript("Chinese")!!).toLanguageTag() shouldBe "zh-CN"
        speechLocale(targetScript("unknown") ?: PageScript.Unknown).toLanguageTag() shouldBe "th-TH"
    }

    @Test
    fun `vision regions remain cacheable with English reading enabled`() = runBlocking<Unit> {
        val translator = PageTranslator(
            vision = VisionChat {
                """{"regions":[{"text":"translated","x":0.2,"y":0.2,"width":0.4,"height":0.1}]}"""
            },
        )
        val page = translator.translate(samplePage(), sampleConfig(useOcr = false)).page
        page.regions.size shouldBe 1
        page.regions.all { it.source == PageScript.Unknown } shouldBe true
        cachedPageValid(page, true) shouldBe true
    }

    @Test
    fun `English OCR skips or calls translation according to setting`() = runBlocking<Unit> {
        var calls = 0
        val translator = PageTranslator(
            vision = VisionChat {
                calls++
                """{"translations":[{"index":0,"text":"สวัสดี"}]}"""
            },
            ocr = SliceOcr { listOf(OcrLine("Hello", 0.95f, 10f, 20f, 200f, 80f)) },
        )
        val config = sampleConfig(useOcr = true)
        val original = translator.translate(samplePage(), config.copy(readEnglish = true))
        calls shouldBe 0
        original.page.regions.single().original shouldBe true
        val translated = translator.translate(samplePage(), config)
        calls shouldBe 1
        translated.page.regions.single().text shouldBe "สวัสดี"
        translated.page.regions.single().original shouldBe false
    }

    @Test
    fun `recognizing a page keeps every script as written and never asks the model`() = runBlocking<Unit> {
        var calls = 0
        val translator = PageTranslator(
            vision = VisionChat {
                calls++
                """{"translations":[{"index":0,"text":"สวัสดี"}]}"""
            },
            ocr = SliceOcr { listOf(OcrLine("こんにちは", 0.95f, 10f, 20f, 200f, 80f)) },
        )
        val region = translator.recognize(samplePage())?.regions?.single() ?: error("expected the OCR text")
        region.text shouldBe "こんにちは"
        region.original shouldBe true
        region.source shouldBe PageScript.Japanese
        calls shouldBe 0

        val blank = PageTranslator(vision = VisionChat { error("not asked") }, ocr = SliceOcr { emptyList() })
        blank.recognize(samplePage()) shouldBe null
    }
    // KMK <--

    private fun samplePage(): EncodedPage {
        val slice = PageGeometry.Slice(0, 0, 1000)
        return EncodedPage(
            sha256 = "abc",
            width = 1000,
            height = 1000,
            slices = listOf(EncodedSlice(byteArrayOf(1), slice, scale = 1f, outputWidth = 1000, outputHeight = 1000)),
        )
    }

    private fun sampleConfig(useOcr: Boolean) = TranslationConfig(
        baseUrl = "http://192.168.1.10:8001/v1",
        apiKey = "super-secret-key",
        model = "gpt-4o",
        language = "Thai",
        customPrompt = "",
        ocrBase = "http://192.168.69.60:8765",
        useOcr = useOcr,
    )
}
