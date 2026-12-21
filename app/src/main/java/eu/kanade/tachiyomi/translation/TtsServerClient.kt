package eu.kanade.tachiyomi.translation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Why the TTS server did not voice a bubble. */
internal sealed interface TtsProblem {
    data object Unreachable : TtsProblem
    data object RejectedToken : TtsProblem
    data class Http(val status: Int, val detail: String) : TtsProblem
    data object NotAudio : TtsProblem
}

internal sealed interface TtsReply {
    class Audio(val bytes: ByteArray) : TtsReply
    data class Failed(val problem: TtsProblem) : TtsReply
}

/** A configured server, read for each bubble so a settings change applies to the next one. */
internal data class TtsServer(val base: String, val token: String, val model: String)

/** Plays one bubble's audio and returns false when it could not be played. */
internal interface AudioPlayer {
    suspend fun play(bytes: ByteArray, rate: Float): Boolean

    fun stop()
}

/**
 * Client for an OpenAI-style speech server. The configured URL is a base such as `.../v1`.
 * Speech is `POST {base}/audio/speech` with `{"model":...,"input":...}` (30s), and any 2xx body is
 * the audio. Health is `GET {base}/models` answering JSON (8s, cached 15s).
 */
internal class TtsServerClient(
    private val http: OkHttpClient,
) {
    private val health = ConcurrentHashMap<String, HealthEntry>()

    suspend fun healthy(base: String, token: String, force: Boolean, now: Long = System.currentTimeMillis()): Boolean {
        val normalized = ttsServerBase(base)
        if (normalized.isEmpty()) return false
        val tokenHash = token.hashCode()
        if (!force) {
            val cached = health[normalized]
            if (cached != null && cached.tokenHash == tokenHash && now - cached.at < HEALTH_CACHE_MS) {
                return cached.ok
            }
        }
        val ok = when (val reply = send(get("$normalized/models", token), HEALTH_TIMEOUT_MS)) {
            is Sent.Answered ->
                reply.status in 200..299 &&
                    runCatching { Json.parseToJsonElement(reply.body.decodeToString()) }.isSuccess
            Sent.Unreachable -> false
        }
        health[normalized] = HealthEntry(tokenHash, ok, now)
        return ok
    }

    suspend fun synthesize(base: String, token: String, model: String, text: String): TtsReply {
        val request = Request.Builder()
            .url("${ttsServerBase(base)}/audio/speech")
            .header("Accept", "audio/*")
            .authorized(token)
            .post(ttsSpeechJson(model, text).toByteArray().toRequestBody(JSON))
            .build()
        val reply = when (val sent = send(request, SPEECH_TIMEOUT_MS)) {
            Sent.Unreachable -> return TtsReply.Failed(TtsProblem.Unreachable)
            is Sent.Answered -> sent
        }
        val problem = when (reply.status) {
            in 200..299 -> if (reply.body.isEmpty()) TtsProblem.NotAudio else return TtsReply.Audio(reply.body)
            401, 403 -> TtsProblem.RejectedToken
            else -> TtsProblem.Http(reply.status, serverDetail(reply.body, token))
        }
        return TtsReply.Failed(problem)
    }

    private fun get(url: String, token: String): Request {
        return Request.Builder().url(url).header("Accept", "application/json").authorized(token).get().build()
    }

    private fun Request.Builder.authorized(token: String): Request.Builder {
        bearerHeader(token)?.let { header("Authorization", it) }
        return this
    }

    private suspend fun send(request: Request, timeoutMs: Long): Sent = withContext(Dispatchers.IO) {
        try {
            val call = http.newCall(request)
            call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
            coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) call.cancel()
            }
            call.execute().use { response -> Sent.Answered(response.code, response.body.bytes()) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A cancelled call fails with an IOException, which is the caller stopping, not the server.
            coroutineContext.ensureActive()
            Sent.Unreachable
        }
    }

    private fun serverDetail(body: ByteArray, token: String): String {
        val text = body.decodeToString()
        return if (text.trimStart().startsWith("<")) "" else errorDetail(text, token)
    }

    private sealed interface Sent {
        class Answered(val status: Int, val body: ByteArray) : Sent
        data object Unreachable : Sent
    }

    private data class HealthEntry(val tokenHash: Int, val ok: Boolean, val at: Long)

    private companion object {
        const val HEALTH_TIMEOUT_MS = 8_000L
        const val SPEECH_TIMEOUT_MS = 30_000L
        const val HEALTH_CACHE_MS = 15_000L
        val JSON = "application/json".toMediaType()
    }
}

/**
 * Speaks bubbles through the TTS server while one is configured. After a failure the server is
 * skipped for [RETRY_AFTER_MS], and [onFallback] reports only the first failure of a streak.
 */
internal class ServerVoice(
    private val client: TtsServerClient,
    private val server: () -> TtsServer?,
    private val player: AudioPlayer,
    private val now: () -> Long,
    private val onFallback: (TtsProblem) -> Unit,
) {
    /** When the server last failed, or null while it works. */
    private var failedAt: Long? = null

    /** Returns false when the phone's voice has to read the bubble. */
    suspend fun speak(text: String, rate: Float): Boolean {
        val target = server() ?: return false
        val since = failedAt
        if (since != null && now() - since < RETRY_AFTER_MS) return false
        val problem = when (val reply = client.synthesize(target.base, target.token, target.model, text)) {
            is TtsReply.Audio -> if (player.play(reply.bytes, rate)) null else TtsProblem.NotAudio
            is TtsReply.Failed -> reply.problem
        }
        if (problem == null) {
            failedAt = null
            return true
        }
        if (since == null) onFallback(problem)
        failedAt = now()
        return false
    }

    fun stop() = player.stop()

    companion object {
        const val RETRY_AFTER_MS = 30_000L
    }
}
