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
    // KMK <--

    val enabled: Preference<Boolean> = preferenceStore.getBoolean("kmk_translation_enabled", false)

    val showOverlay: Preference<Boolean> = preferenceStore.getBoolean("kmk_translation_show_overlay", true)

    val baseUrl: Preference<String> = preferenceStore.getString("kmk_translation_base_url", "")

    val model: Preference<String> = preferenceStore.getString("kmk_translation_model", "")

    val targetLanguage: Preference<String> = preferenceStore.getString("kmk_translation_target_language", "Thai")

    val customPrompt: Preference<String> = preferenceStore.getString("kmk_translation_custom_prompt", "")

    val ocrServerUrl: Preference<String> = preferenceStore.getString("kmk_translation_ocr_url", "")

    fun isConfigured(): Boolean {
        val llm = baseUrl.get().isNotBlank() && model.get().isNotBlank()
        return llm || ocrServerUrl.get().isNotBlank()
    }

    fun fingerprint(): String {
        return configFingerprint(
            model = model.get(),
            language = targetLanguage.get(),
            prompt = customPrompt.get(),
            ocrBase = ocrServerBase(ocrServerUrl.get()),
            // KMK -->
            readEnglish = readEnglish.get(),
            // KMK <--
        )
    }

    fun fingerprintChanges(): Flow<String> {
        return combine(
            model.changes(),
            targetLanguage.changes(),
            customPrompt.changes(),
            ocrServerUrl.changes(),
            // KMK -->
            readEnglish.changes(),
        ) { model, language, prompt, ocrUrl, english ->
            configFingerprint(model, language, prompt, ocrServerBase(ocrUrl), english)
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
