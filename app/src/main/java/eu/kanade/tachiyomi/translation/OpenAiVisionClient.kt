package eu.kanade.tachiyomi.translation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * OpenAI-compatible chat client. The API key is sent only as an Authorization header and is removed
 * from any error text. Request and response bodies are not logged.
 */
internal class OpenAiVisionClient(
    private val http: OkHttpClient,
) : VisionChat {
    override suspend fun complete(request: VisionRequest): String {
        val secrets = listOf(request.apiKey)
        val first = post(request, jsonMode = true, secrets = secrets)
        if (first.status != 400) return first.requireText(secrets)
        return post(request, jsonMode = false, secrets = secrets).requireText(secrets)
    }

    private suspend fun post(request: VisionRequest, jsonMode: Boolean, secrets: List<String>): HttpResult {
        val payload = chatRequestJson(
            model = request.model,
            system = request.system,
            user = request.user,
            images = request.images,
            jsonMode = jsonMode,
        )
        return execute(chatCompletionsUrl(request.baseUrl), request.apiKey, payload, secrets)
    }

    private suspend fun execute(url: String, apiKey: String, payload: String, secrets: List<String>): HttpResult =
        withContext(Dispatchers.IO) {
            val builder = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody(JSON))
            bearerHeader(apiKey)?.let { builder.header("Authorization", it) }
            val call = http.newCall(builder.build())
            call.timeout().timeout(VISION_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) call.cancel()
            }
            try {
                call.execute().use { response ->
                    HttpResult(response.code, response.body.string())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw TranslationFailure(redactSecrets(e.message ?: "Can't reach the translation server", secrets))
            }
        }

    private fun HttpResult.requireText(secrets: List<String>): String {
        if (status !in 200..299) {
            throw TranslationFailure("HTTP $status", status)
        }
        val text = runCatching { assistantText(body) }.getOrDefault("")
        if (text.isBlank()) throw TranslationFailure(redactSecrets("Empty model response", secrets))
        return text
    }

    private data class HttpResult(val status: Int, val body: String)

    private companion object {
        const val VISION_TIMEOUT_MS = 180_000L
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
