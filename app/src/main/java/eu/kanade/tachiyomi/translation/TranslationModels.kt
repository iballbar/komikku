package eu.kanade.tachiyomi.translation

internal data class TranslationRegion(
    val text: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    // KMK -->
    val original: Boolean = false,
    val source: PageScript? = null,
    // KMK <--
)

internal data class TranslationPage(
    val width: Int,
    val height: Int,
    val regions: List<TranslationRegion>,
)

// KMK -->
internal fun cachedPageValid(page: TranslationPage, readEnglish: Boolean): Boolean = page.regions.all { region ->
    when (region.source) {
        null -> !readEnglish
        PageScript.Latin -> region.original == readEnglish
        else -> true
    }
}

/** What the reader asks of a page: its text in the target language, or the text as the page prints it. */
internal enum class PageText {
    Translated,
    Recognized,
}
// KMK <--

/** One OCR line. Box coordinates are pixels of the image that was submitted. */
internal data class OcrLine(
    val text: String,
    val confidence: Float,
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float,
)

internal data class TextLine(
    val text: String,
    val confidence: Float,
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float,
)

internal data class SliceRecognition(
    val slice: PageGeometry.Slice,
    val scale: Float,
    val lines: List<OcrLine>,
)

internal data class EncodedSlice(
    val jpeg: ByteArray,
    val slice: PageGeometry.Slice,
    val scale: Float,
    val outputWidth: Int,
    val outputHeight: Int,
)

internal data class EncodedPage(
    val sha256: String,
    val width: Int,
    val height: Int,
    val slices: List<EncodedSlice>,
)

internal data class TranslationConfig(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val language: String,
    val customPrompt: String,
    val ocrBase: String,
    val useOcr: Boolean,
    // KMK -->
    val readEnglish: Boolean = false,
    // KMK <--
) {
    val visionConfigured: Boolean
        get() = baseUrl.isNotBlank() && model.isNotBlank()
}

internal data class TranslateOutcome(
    val page: TranslationPage,
    val mode: String,
)

internal data class VisionRequest(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val system: String,
    val user: String,
    val images: List<ByteArray>,
)

internal fun interface VisionChat {
    suspend fun complete(request: VisionRequest): String
}

internal fun interface SliceOcr {
    suspend fun recognize(jpeg: ByteArray): List<OcrLine>
}

internal class TranslationFailure(
    message: String,
    val httpStatus: Int = 0,
) : Exception(message)
