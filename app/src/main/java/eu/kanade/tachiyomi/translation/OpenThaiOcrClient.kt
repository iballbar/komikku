package eu.kanade.tachiyomi.translation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Client for the owner's OpenThai2.2 OCR server (`ocr-server/server.py`).
 *
 * The configured URL is a base. A trailing `/` or `/ocr` is removed. Health is `GET {base}/health`
 * (8s). Recognition is `POST {base}/ocr` with `{"image":"data:image/jpeg;base64,..."}` (30s).
 * An optional `Authorization: Bearer` header is sent when a token is set.
 */
internal class OpenThaiOcrClient(
    private val http: OkHttpClient,
) {
    private val health = ConcurrentHashMap<String, HealthEntry>()

    /** Null when this process has not checked [base] yet. */
    fun cachedHealthy(base: String, token: String, now: Long = System.currentTimeMillis()): Boolean? {
        val normalized = ocrServerBase(base)
        val cached = health[normalized] ?: return null
        if (cached.tokenHash != token.hashCode() || now - cached.at >= HEALTH_CACHE_MS) return null
        return cached.ok
    }

    fun recognizer(base: String, token: String): SliceOcr {
        return SliceOcr { jpeg -> recognize(base, token, jpeg) }
    }

    suspend fun healthy(base: String, token: String, force: Boolean, now: Long = System.currentTimeMillis()): Boolean {
        val normalized = ocrServerBase(base)
        if (normalized.isEmpty()) return false
        val tokenHash = token.hashCode()
        if (!force) {
            val cached = health[normalized]
            if (cached != null && cached.tokenHash == tokenHash && now - cached.at < HEALTH_CACHE_MS) {
                return cached.ok
            }
        }
        val ok = try {
            val body = execute(
                url = "$normalized/health",
                method = "GET",
                token = token,
                payload = null,
                timeoutMs = HEALTH_TIMEOUT_MS,
            )
            Json.parseToJsonElement(body)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        health[normalized] = HealthEntry(tokenHash, ok, now)
        return ok
    }

    private suspend fun recognize(base: String, token: String, jpeg: ByteArray): List<OcrLine> {
        val normalized = ocrServerBase(base)
        val body = execute(
            url = "$normalized/ocr",
            method = "POST",
            token = token,
            payload = ocrImageJson(jpeg),
            timeoutMs = OCR_TIMEOUT_MS,
        )
        return parseOcrResponse(body)
    }

    private suspend fun execute(
        url: String,
        method: String,
        token: String,
        payload: String?,
        timeoutMs: Long,
    ): String = withContext(Dispatchers.IO) {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
        bearerHeader(token)?.let { builder.header("Authorization", it) }
        if (method == "GET") {
            builder.get()
        } else {
            builder.post((payload ?: "{}").toRequestBody(JSON))
        }
        val call = http.newCall(builder.build())
        call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
        coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) call.cancel()
        }
        call.execute().use { response ->
            val text = response.body.string()
            if (response.code !in 200..299) {
                throw TranslationFailure("HTTP ${response.code}", response.code)
            }
            text
        }
    }

    private data class HealthEntry(val tokenHash: Int, val ok: Boolean, val at: Long)

    private companion object {
        const val HEALTH_TIMEOUT_MS = 8_000L
        const val OCR_TIMEOUT_MS = 30_000L
        const val HEALTH_CACHE_MS = 15_000L
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
