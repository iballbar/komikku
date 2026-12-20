package eu.kanade.tachiyomi.translation

import kotlinx.coroutines.CancellationException

internal class PageTranslator(
    private val vision: VisionChat,
    private val ocr: SliceOcr? = null,
) {
    suspend fun translate(encoded: EncodedPage, config: TranslationConfig): TranslateOutcome {
        if (config.useOcr && ocr != null) {
            try {
                val page = translateFromOcr(encoded, config)
                if (page != null) return TranslateOutcome(page, MODE_OCR)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!config.visionConfigured) throw e
            }
        }
        if (!config.visionConfigured) {
            throw TranslationFailure("Translation endpoint is not configured")
        }
        return TranslateOutcome(translateFromVision(encoded, config), MODE_VISION)
    }

    // KMK -->
    /** The page's own text, one region per bubble. It never reaches the translation endpoint. */
    suspend fun recognize(encoded: EncodedPage): TranslationPage? {
        val regions = recognizeRegions(encoded) ?: return null
        return TranslationPage(
            encoded.width,
            encoded.height,
            regions.map { region -> region.copy(original = true, source = dominantScript(region.text)) },
        )
    }

    private suspend fun translateFromOcr(encoded: EncodedPage, config: TranslationConfig): TranslationPage? {
        val regions = recognizeRegions(encoded) ?: return null
        return TranslationPage(encoded.width, encoded.height, fillTranslations(regions, encoded, config))
    }

    private suspend fun recognizeRegions(encoded: EncodedPage): List<TranslationRegion>? {
        val client = ocr ?: throw TranslationFailure("OCR server is not available")
        // KMK <--
        val slices = encoded.slices.map { it.slice }
        val recognitions = encoded.slices.map { slice ->
            SliceRecognition(
                slice = slice.slice,
                scale = slice.scale,
                lines = client.recognize(slice.jpeg),
            )
        }
        // KMK -->
        return layoutRecognizedPage(encoded.width, encoded.height, slices, recognitions)
        // KMK <--
    }

    private suspend fun fillTranslations(
        regions: List<TranslationRegion>,
        encoded: EncodedPage,
        config: TranslationConfig,
    ): List<TranslationRegion> {
        // KMK -->
        val marked = regions.map { region ->
            region.copy(
                original = !needsTranslation(region.text, config.language, config.readEnglish),
                source = dominantScript(region.text),
            )
        }
        val pending = marked.mapIndexedNotNull { index, region ->
            if (!region.original) index to region else null
        }
        if (pending.isEmpty()) return marked
        // KMK <--
        if (!config.visionConfigured) throw TranslationFailure("Translation endpoint is not configured")
        val prompt = ocrUserPrompt(
            language = config.language,
            customPrompt = config.customPrompt,
            lines = pending.map { it.first to it.second.text },
        )
        val images = sampleImages(encoded.slices, limit = 3)
        val raw = complete(config, ocrSystemPrompt(), prompt, images, allowTextOnlyRetry = true)
        val translations = parseIndexedTranslations(raw, regions.size)
        // KMK -->
        return marked.mapIndexed { index, region ->
            // KMK <--
            val replacement = translations[index]
            if (replacement.isNullOrBlank()) region else region.copy(text = replacement)
        }
    }

    private suspend fun translateFromVision(encoded: EncodedPage, config: TranslationConfig): TranslationPage {
        val slices = encoded.slices.map { it.slice }
        val regions = encoded.slices.flatMap { slice ->
            val prompt = visionUserPrompt(config.language, config.customPrompt, slice.slice, encoded.height)
            val raw = complete(config, visionSystemPrompt(), prompt, listOf(slice.jpeg), allowTextOnlyRetry = false)
            val parsed = parseVisionRegions(raw, slice.outputWidth, slice.outputHeight)
            // KMK -->
            placeSliceRegions(encoded.width, encoded.height, slice.slice, slices, parsed)
                .map { it.copy(source = PageScript.Unknown) }
            // KMK <--
        }
        return TranslationPage(encoded.width, encoded.height, regions)
    }

    private suspend fun complete(
        config: TranslationConfig,
        system: String,
        user: String,
        images: List<ByteArray>,
        allowTextOnlyRetry: Boolean,
    ): String {
        val request = VisionRequest(
            baseUrl = config.baseUrl,
            apiKey = config.apiKey,
            model = config.model,
            system = system,
            user = user,
            images = images,
        )
        return try {
            vision.complete(request)
        } catch (e: TranslationFailure) {
            if (allowTextOnlyRetry && images.isNotEmpty() && e.httpStatus == 400) {
                vision.complete(request.copy(images = emptyList()))
            } else {
                throw e
            }
        }
    }

    private fun sampleImages(slices: List<EncodedSlice>, limit: Int): List<ByteArray> {
        if (slices.size <= limit) return slices.map { it.jpeg }
        val step = (slices.size - 1).toFloat() / (limit - 1).coerceAtLeast(1)
        return (0 until limit).map { index -> slices[(index * step).toInt()].jpeg }
    }

    companion object {
        const val MODE_OCR = "ocr"
        const val MODE_VISION = "vision"
    }
}
