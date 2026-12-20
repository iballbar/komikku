package eu.kanade.tachiyomi.translation

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import java.util.Locale
import java.util.UUID

// KMK -->
internal sealed interface SpeechResult {
    data object Success : SpeechResult
    data class VoiceMissing(val locale: Locale) : SpeechResult
    data object Failed : SpeechResult
}

internal data class Utterance(val text: String, val locale: Locale)

/** A region kept in the page's own language is voiced by its script, a translated one by the target language. */
internal fun utterance(region: TranslationRegion, targetLanguage: String): Utterance {
    val script = if (region.original) dominantScript(region.text) else targetScript(targetLanguage)
    return Utterance(region.text, speechLocale(script ?: PageScript.Unknown))
}
// KMK <--

internal class TranslationSpeech(context: Context) {
    private val initialized = CompletableDeferred<Boolean>()
    private val engine = TextToSpeech(context) { initialized.complete(it == TextToSpeech.SUCCESS) }
    // KMK -->
    private var pending: Pair<String, CompletableDeferred<Boolean>>? = null
    // KMK <--

    init {
        engine.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String) = Unit
                // KMK -->
                override fun onDone(utteranceId: String) = complete(utteranceId, true)
                // KMK <--

                @Deprecated("Deprecated in Android")
                // KMK -->
                override fun onError(utteranceId: String) = complete(utteranceId, false)
                override fun onError(utteranceId: String, errorCode: Int) = complete(utteranceId, false)
                override fun onStop(utteranceId: String, interrupted: Boolean) = complete(utteranceId, false)
                // KMK <--
            },
        )
    }

    @Synchronized
    private fun complete(id: String, success: Boolean) {
        pending?.takeIf { it.first == id }?.second?.complete(success)
    }

    // KMK -->
    suspend fun speak(
        regions: List<TranslationRegion>,
        targetLanguage: String,
        rate: () -> Float,
        direction: ReadingDirection = ReadingDirection.LeftToRight,
    ): SpeechResult {
        if (!initialized.await()) return SpeechResult.Failed
        for (region in readingOrder(regions, direction)) {
            val result = speakOne(region, targetLanguage, rate)
            if (result != SpeechResult.Success) return result
        }
        return SpeechResult.Success
    }

    suspend fun speakOne(region: TranslationRegion, targetLanguage: String, rate: () -> Float): SpeechResult {
        if (!initialized.await()) return SpeechResult.Failed
        val utterance = utterance(region, targetLanguage)
        if (engine.setLanguage(utterance.locale) < TextToSpeech.LANG_AVAILABLE) {
            return SpeechResult.VoiceMissing(utterance.locale)
        }
        val id = UUID.randomUUID().toString()
        val finished = CompletableDeferred<Boolean>()
        synchronized(this) { pending = id to finished }
        engine.setSpeechRate(rate())
        if (engine.speak(utterance.text, TextToSpeech.QUEUE_FLUSH, Bundle(), id) == TextToSpeech.ERROR) {
            synchronized(this) { if (pending?.first == id) pending = null }
            return SpeechResult.Failed
        }
        try {
            if (!finished.await()) return SpeechResult.Failed
        } finally {
            synchronized(this) { if (pending?.first == id) pending = null }
        }
        return SpeechResult.Success
    }
    // KMK <--

    fun stop() {
        engine.stop()
        synchronized(this) {
            // KMK -->
            pending?.second?.complete(false)
            // KMK <--
            pending = null
        }
    }

    fun shutdown() {
        stop()
        engine.shutdown()
    }
}
