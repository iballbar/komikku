package eu.kanade.tachiyomi.translation

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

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

internal class TranslationSpeech(
    context: Context,
    // KMK -->
    onServerFallback: (TtsProblem) -> Unit,
    // KMK <--
) {
    private val initialized = CompletableDeferred<Boolean>()
    private val engine = TextToSpeech(context) { initialized.complete(it == TextToSpeech.SUCCESS) }
    // KMK -->
    private var pending: Pair<String, CompletableDeferred<Boolean>>? = null
    private val preferences: TranslationPreferences = Injekt.get()
    private val secrets: TranslationSecretStore = Injekt.get()
    private val serverVoice = ServerVoice(
        client = Injekt.get(),
        server = ::configuredServer,
        player = MediaAudioPlayer(),
        now = SystemClock::elapsedRealtime,
        onFallback = onServerFallback,
    )

    private fun configuredServer(): TtsServer? {
        val base = ttsServerBase(preferences.ttsServerUrl.get())
        if (base.isEmpty()) return null
        return TtsServer(base, secrets.ttsToken(), preferences.ttsModel.get().trim())
    }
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
        for (region in readingOrder(regions, direction)) {
            val result = speakOne(region, targetLanguage, rate)
            if (result != SpeechResult.Success) return result
        }
        return SpeechResult.Success
    }

    suspend fun speakOne(region: TranslationRegion, targetLanguage: String, rate: () -> Float): SpeechResult {
        if (serverVoice.speak(region.text, rate())) return SpeechResult.Success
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
        // KMK -->
        serverVoice.stop()
        // KMK <--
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

// KMK -->
/** Plays server audio from memory. MediaPlayer is created on the main thread so its callbacks have a Looper. */
private class MediaAudioPlayer : AudioPlayer {
    private var current: CancellableContinuation<Boolean>? = null
    private val main = Handler(Looper.getMainLooper())

    override suspend fun play(bytes: ByteArray, rate: Float): Boolean = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { continuation ->
            val player = MediaPlayer()
            var released = false
            fun release() {
                if (released) return
                released = true
                player.release()
            }
            current = continuation
            // Cancellation can run on any thread, and MediaPlayer is only touched on the main one.
            continuation.invokeOnCancellation { main.post { release() } }
            fun finish(played: Boolean) {
                if (released) return
                release()
                if (current === continuation) current = null
                if (continuation.isActive) continuation.resume(played)
            }
            try {
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                player.setDataSource(BytesDataSource(bytes))
                player.setOnCompletionListener { finish(true) }
                player.setOnErrorListener { _, _, _ ->
                    finish(false)
                    true
                }
                player.setOnPreparedListener {
                    if (released) return@setOnPreparedListener
                    try {
                        it.playbackParams = PlaybackParams().setSpeed(rate)
                        it.start()
                    } catch (_: Exception) {
                        finish(false)
                    }
                }
                player.prepareAsync()
            } catch (_: Exception) {
                finish(false)
            }
        }
    }

    /** Ends the bubble being played the way cancelling its coroutine would. */
    override fun stop() {
        current?.cancel()
        current = null
    }
}

private class BytesDataSource(private val bytes: ByteArray) : MediaDataSource() {
    override fun getSize(): Long = bytes.size.toLong()

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= bytes.size) return -1
        val count = minOf(size.toLong(), bytes.size - position).toInt()
        System.arraycopy(bytes, position.toInt(), buffer, offset, count)
        return count
    }

    override fun close() = Unit
}
// KMK <--
