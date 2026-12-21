package eu.kanade.tachiyomi.translation

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

internal class TranslationPreferences(
    private val preferenceStore: PreferenceStore,
) {
    // KMK -->
    val textAwareScroll = preferenceStore.getBoolean("kmk_translation_text_aware_scroll", false)
    val speechRate = preferenceStore.getInt("kmk_translation_speech_rate", 10)
    val readingSpeed = preferenceStore.getInt("kmk_translation_reading_speed", 15)
    val readEnglish = preferenceStore.getBoolean("kmk_translation_read_english", false)
    val readRecognized = preferenceStore.getBoolean("kmk_translation_read_recognized", false)

    fun pageText(): PageText = if (readRecognized.get()) PageText.Recognized else PageText.Translated

    fun readingDirection(mangaId: Long): Preference<String> =
        preferenceStore.getString(readingDirectionKey(mangaId), ReadingDirection.LeftToRight.stored)

    fun resolvedReadingDirection(mangaId: Long): ReadingDirection =
        ReadingDirection.fromStored(readingDirection(mangaId).get())
    // KMK <--

    val enabled: Preference<Boolean> = preferenceStore.getBoolean("kmk_translation_enabled", false)

    val showOverlay: Preference<Boolean> = preferenceStore.getBoolean("kmk_translation_show_overlay", true)

    val baseUrl: Preference<String> = preferenceStore.getString("kmk_translation_base_url", "")

    val model: Preference<String> = preferenceStore.getString("kmk_translation_model", "")

    val targetLanguage: Preference<String> = preferenceStore.getString("kmk_translation_target_language", "Thai")

    val customPrompt: Preference<String> = preferenceStore.getString("kmk_translation_custom_prompt", "")

    val ocrServerUrl: Preference<String> = preferenceStore.getString("kmk_translation_ocr_url", "")

    // KMK -->
    val ttsServerUrl: Preference<String> = preferenceStore.getString("kmk_translation_tts_url", "")

    val ttsModel: Preference<String> = preferenceStore.getString("kmk_translation_tts_model", "")
    // KMK <--

    fun isConfigured(): Boolean {
        val llm = baseUrl.get().isNotBlank() && model.get().isNotBlank()
        return llm || ocrServerUrl.get().isNotBlank()
    }

    // KMK -->
    fun fingerprint(text: PageText): String = when (text) {
        PageText.Translated -> fingerprint()
        PageText.Recognized -> recognizedFingerprint(ocrServerBase(ocrServerUrl.get()))
    }

    /** The fingerprint of what the reader shows, which follows [readRecognized]. */
    fun readerFingerprintChanges(): Flow<String> {
        return combine(
            fingerprintChanges(),
            ocrServerUrl.changes(),
            readRecognized.changes(),
        ) { translated, ocrUrl, recognized ->
            if (recognized) recognizedFingerprint(ocrServerBase(ocrUrl)) else translated
        }.distinctUntilChanged()
    }
    // KMK <--

    fun fingerprint(): String {
        return configFingerprint(
            model = model.get(),
            language = targetLanguage.get(),
            prompt = customPrompt.get(),
            ocrBase = ocrServerBase(ocrServerUrl.get()),
        )
    }

    fun fingerprintChanges(): Flow<String> {
        return combine(
            model.changes(),
            targetLanguage.changes(),
            customPrompt.changes(),
            ocrServerUrl.changes(),
            // KMK -->
        ) { model, language, prompt, ocrUrl ->
            configFingerprint(model, language, prompt, ocrServerBase(ocrUrl))
            // KMK <--
        }.distinctUntilChanged()
    }

    fun toConfig(useOcr: Boolean, apiKey: String): TranslationConfig {
        return TranslationConfig(
            baseUrl = baseUrl.get().trim(),
            apiKey = apiKey,
            model = model.get().trim(),
            language = targetLanguage.get().trim().ifBlank { "Thai" },
            customPrompt = customPrompt.get(),
            ocrBase = ocrServerBase(ocrServerUrl.get()),
            useOcr = useOcr,
            // KMK -->
            readEnglish = readEnglish.get(),
            // KMK <--
        )
    }
}
