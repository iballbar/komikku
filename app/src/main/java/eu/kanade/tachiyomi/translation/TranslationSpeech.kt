package eu.kanade.tachiyomi.translation

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import java.util.Locale
import java.util.UUID

internal class TranslationSpeech(context: Context) {
    private val initialized = CompletableDeferred<Boolean>()
    private val engine = TextToSpeech(context) { initialized.complete(it == TextToSpeech.SUCCESS) }
    private var pending: Pair<String, CompletableDeferred<Unit>>? = null

    init {
        engine.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String) = Unit
                override fun onDone(utteranceId: String) = complete(utteranceId)

                @Deprecated("Deprecated in Android")
                override fun onError(utteranceId: String) = complete(utteranceId)
                override fun onError(utteranceId: String, errorCode: Int) = complete(utteranceId)
                override fun onStop(utteranceId: String, interrupted: Boolean) = complete(utteranceId)
            },
        )
    }

    @Synchronized
    private fun complete(id: String) {
        pending?.takeIf { it.first == id }?.second?.complete(Unit)
    }

    suspend fun speak(regions: List<TranslationRegion>, rate: () -> Float): Boolean {
        if (!initialized.await() || engine.setLanguage(Locale.forLanguageTag("th-TH")) < TextToSpeech.LANG_AVAILABLE) {
            return false
        }
        for (region in readingOrder(regions)) {
            val id = UUID.randomUUID().toString()
            val finished = CompletableDeferred<Unit>()
            synchronized(this) { pending = id to finished }
            engine.setSpeechRate(rate())
            if (engine.speak(region.text, TextToSpeech.QUEUE_FLUSH, Bundle(), id) == TextToSpeech.ERROR) return false
            try {
                finished.await()
            } finally {
                synchronized(this) { if (pending?.first == id) pending = null }
            }
        }
        return true
    }

    fun stop() {
        engine.stop()
        synchronized(this) {
            pending?.second?.complete(Unit)
            pending = null
        }
    }

    fun shutdown() {
        stop()
        engine.shutdown()
    }
}
