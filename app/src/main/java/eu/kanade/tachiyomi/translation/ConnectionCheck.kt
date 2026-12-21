package eu.kanade.tachiyomi.translation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** What Test connection found. */
internal sealed interface ConnectionCheck {
    data class Works(val model: String, val millis: Long) : ConnectionCheck
    data class Broken(val problem: ConnectionProblem) : ConnectionCheck
}

internal sealed interface ConnectionProblem {
    data object InvalidUrl : ConnectionProblem
    data object MissingModel : ConnectionProblem
    data object UnknownHost : ConnectionProblem
    data object CantConnect : ConnectionProblem
    data object TimedOut : ConnectionProblem
    data object SecureConnectionFailed : ConnectionProblem
    data class Unreachable(val detail: String) : ConnectionProblem
    data object NotChatApi : ConnectionProblem
    data object MissingKey : ConnectionProblem
    data object RejectedKey : ConnectionProblem
    data class UnknownModel(val model: String) : ConnectionProblem
    data class NoVision(val model: String) : ConnectionProblem
    data class ServerError(val status: Int, val detail: String) : ConnectionProblem
}

/** One test request's outcome: the HTTP answer, or the exception that stopped it. */
internal sealed interface ChatReply {
    data class Answered(val status: Int, val body: String) : ChatReply
    data class Failed(val error: Exception) : ChatReply
}

/**
 * Sends a text-only request, then one with a drawn number, to the chat endpoint the reader uses.
 * The text request proves the URL, key and model, so a failure on the second one is the image.
 */
internal suspend fun probeConnection(
    http: OkHttpClient,
    baseUrl: String,
    apiKey: String,
    model: String,
): ConnectionCheck {
    val url = chatCompletionsUrl(baseUrl).toHttpUrlOrNull()
        ?: return ConnectionCheck.Broken(ConnectionProblem.InvalidUrl)
    if (model.isBlank()) return ConnectionCheck.Broken(ConnectionProblem.MissingModel)
    val started = System.nanoTime()
    val text = ask(http, url, apiKey, model, CHECK_TEXT, images = emptyList())
    classifyChatReply(text, model, apiKey, testNumber = null)?.let { return ConnectionCheck.Broken(it) }
    val number = (12..98).random()
    val read = ask(http, url, apiKey, model, CHECK_IMAGE, images = listOf(drawTestNumber(number)))
    classifyChatReply(read, model, apiKey, testNumber = number)?.let { return ConnectionCheck.Broken(it) }
    return ConnectionCheck.Works(model, (System.nanoTime() - started) / 1_000_000)
}

/**
 * Names what broke in one test request, or returns null when it passed. [testNumber] is the number
 * drawn in the test image, or null for the text-only request.
 */
internal fun classifyChatReply(
    reply: ChatReply,
    model: String,
    apiKey: String,
    testNumber: Int?,
): ConnectionProblem? {
    val (status, body) = when (reply) {
        is ChatReply.Failed -> return networkProblem(reply.error, apiKey)
        is ChatReply.Answered -> reply
    }
    val html = body.trimStart().startsWith("<")
    val namesModel = model.isNotBlank() && body.contains(model, ignoreCase = true)
    val keyProblem = if (apiKey.isBlank()) ConnectionProblem.MissingKey else ConnectionProblem.RejectedKey
    // The text request already passed, so refusing the same request with an image is about the image.
    val refusedImage = testNumber != null && status != 429 && (status in 400..499 || (!html && mentionsImages(body)))
    return when {
        status in 200..299 -> when {
            html || !isChatCompletion(body) -> ConnectionProblem.NotChatApi
            testNumber == null || readsNumber(body, testNumber) -> null
            else -> ConnectionProblem.NoVision(model)
        }
        status == 401 || (status == 403 && !namesModel) -> keyProblem
        refusedImage -> ConnectionProblem.NoVision(model)
        namesModel && status in 400..499 -> ConnectionProblem.UnknownModel(model)
        status == 404 || status == 405 || (html && status < 500) -> ConnectionProblem.NotChatApi
        else -> ConnectionProblem.ServerError(status, if (html) "" else errorDetail(body, apiKey))
    }
}

private fun networkProblem(error: Exception, apiKey: String): ConnectionProblem {
    val causes = generateSequence<Throwable>(error) { it.cause }
    val known = causes.firstNotNullOfOrNull { cause ->
        when (cause) {
            is UnknownHostException -> ConnectionProblem.UnknownHost
            is InterruptedIOException -> ConnectionProblem.TimedOut
            is SSLException -> ConnectionProblem.SecureConnectionFailed
            is ConnectException, is NoRouteToHostException -> ConnectionProblem.CantConnect
            else -> null
        }
    }
    val detail = error.message ?: error.javaClass.simpleName
    return known ?: ConnectionProblem.Unreachable(redactSecrets(detail, listOf(apiKey)))
}

private fun isChatCompletion(body: String): Boolean {
    val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject
    return root?.get("choices") is JsonArray
}

private fun readsNumber(body: String, number: Int): Boolean {
    val answer = runCatching { assistantText(body) }.getOrDefault("")
    return Regex("(?<!\\d)$number(?!\\d)").containsMatchIn(answer)
}

private fun mentionsImages(body: String): Boolean {
    return imageWords.any { body.contains(it, ignoreCase = true) }
}

// KMK -->
internal fun errorDetail(body: String, apiKey: String): String {
    // KMK <--
    val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject
    val error = root?.get("error")
    val message = (error as? JsonObject)?.text("message")
        ?: (error as? JsonPrimitive)?.contentOrNull
        ?: root?.text("message")
        ?: root?.text("detail")
        ?: body
    return redactSecrets(message.trim(), listOf(apiKey))
}

private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

private suspend fun ask(
    http: OkHttpClient,
    url: HttpUrl,
    apiKey: String,
    model: String,
    prompt: String,
    images: List<ByteArray>,
): ChatReply = withContext(Dispatchers.IO) {
    val payload = chatRequestJson(model, CHECK_SYSTEM, prompt, images, jsonMode = false)
    val builder = Request.Builder()
        .url(url)
        .header("Accept", "application/json")
        .post(payload.toRequestBody(jsonType))
    bearerHeader(apiKey)?.let { builder.header("Authorization", it) }
    val call = http.newCall(builder.build())
    call.timeout().timeout(CHECK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    coroutineContext[Job]?.invokeOnCompletion { cause ->
        if (cause is CancellationException) call.cancel()
    }
    try {
        call.execute().use { response -> ChatReply.Answered(response.code, response.body.string()) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ChatReply.Failed(e)
    }
}

/** A white JPEG with [number] in large black digits. */
private fun drawTestNumber(number: Int): ByteArray {
    val bitmap = Bitmap.createBitmap(TEST_IMAGE_WIDTH, TEST_IMAGE_HEIGHT, Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = TEST_IMAGE_HEIGHT * 0.75f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        val baseline = TEST_IMAGE_HEIGHT / 2f - (paint.descent() + paint.ascent()) / 2f
        canvas.drawText(number.toString(), TEST_IMAGE_WIDTH / 2f, baseline, paint)
        return ByteArrayOutputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, stream)
            stream.toByteArray()
        }
    } finally {
        bitmap.recycle()
    }
}

private const val CHECK_TIMEOUT_MS = 90_000L
private const val TEST_IMAGE_WIDTH = 256
private const val TEST_IMAGE_HEIGHT = 128
private const val CHECK_SYSTEM = "You are a connection test. Answer in as few words as you can."
private const val CHECK_TEXT = "Reply with OK."
private const val CHECK_IMAGE = "What number is written in the image? Reply with the digits only."
private val jsonType = "application/json; charset=utf-8".toMediaType()
private val imageWords = listOf("image", "vision", "multimodal")
