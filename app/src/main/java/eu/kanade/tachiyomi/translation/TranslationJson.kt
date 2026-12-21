package eu.kanade.tachiyomi.translation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.util.Base64

internal const val TRANSLATION_PROMPT_VERSION = "1"

private val json = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

internal fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    return digest.joinToString("") { "%02x".format(it) }
}

internal fun sha256Hex(text: String): String = sha256Hex(text.toByteArray())

internal fun configFingerprint(
    model: String,
    language: String,
    prompt: String,
    ocrBase: String,
): String {
    return sha256Hex(
        // KMK -->
        listOf(TRANSLATION_PROMPT_VERSION, model.trim(), language.trim(), prompt.trim(), ocrBase)
            .joinToString("\u0000"),
        // KMK <--
    )
}

// KMK -->
internal fun recognizedFingerprint(ocrBase: String): String {
    return sha256Hex(listOf("recognized", RECOGNITION_VERSION, ocrBase).joinToString("\u0000"))
}

private const val RECOGNITION_VERSION = "1"
// KMK <--

/** Strips a trailing slash and a trailing `/ocr`, matching the userscript's `serverBase`. */
internal fun ocrServerBase(url: String): String {
    return url.trim().replace(Regex("/+$"), "").replace(Regex("/ocr$"), "")
}

// KMK -->
/** Strips a trailing slash and a pasted `/audio/speech`, leaving the OpenAI-style base such as `.../v1`. */
internal fun ttsServerBase(url: String): String {
    return url.trim().replace(Regex("/+$"), "").replace(Regex("/audio/speech$"), "")
}

internal fun ttsSpeechJson(model: String, input: String): String {
    return buildJsonObject {
        put("model", model)
        put("input", input)
    }.toString()
}
// KMK <--

internal fun chatCompletionsUrl(base: String): String {
    val trimmed = base.trim().replace(Regex("/+$"), "")
    return if (trimmed.endsWith("/chat/completions")) trimmed else "$trimmed/chat/completions"
}

internal fun bearerHeader(token: String): String? {
    val trimmed = token.trim()
    return if (trimmed.isEmpty()) null else "Bearer $trimmed"
}

internal fun ocrImageJson(jpeg: ByteArray): String {
    val encoded = Base64.getEncoder().encodeToString(jpeg)
    return buildJsonObject {
        put("image", "data:image/jpeg;base64,$encoded")
    }.toString()
}

internal fun chatRequestJson(
    model: String,
    system: String,
    user: String,
    images: List<ByteArray>,
    jsonMode: Boolean,
): String {
    return buildJsonObject {
        put("model", model)
        put("temperature", 0.2)
        put("max_tokens", 4096)
        if (jsonMode) {
            put("response_format", buildJsonObject { put("type", "json_object") })
        }
        put(
            "messages",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("role", "system")
                        put("content", system)
                    },
                )
                add(
                    buildJsonObject {
                        put("role", "user")
                        put(
                            "content",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("type", "text")
                                        put("text", user)
                                    },
                                )
                                images.forEach { jpeg ->
                                    val encoded = Base64.getEncoder().encodeToString(jpeg)
                                    add(
                                        buildJsonObject {
                                            put("type", "image_url")
                                            put(
                                                "image_url",
                                                buildJsonObject { put("url", "data:image/jpeg;base64,$encoded") },
                                            )
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            },
        )
    }.toString()
}

internal fun redactSecrets(text: String, secrets: List<String>): String {
    var out = text
    for (secret in secrets) {
        if (secret.length >= 6) out = out.replace(secret, "••••")
    }
    return out.take(180)
}

internal fun extractJsonObject(raw: String): String {
    var body = raw.trim()
    if (body.startsWith("```")) {
        body = body.removePrefix("```json").removePrefix("```JSON").removePrefix("```").trim()
        val fence = body.lastIndexOf("```")
        if (fence >= 0) body = body.substring(0, fence).trim()
    }
    val start = body.indexOf('{')
    val end = body.lastIndexOf('}')
    return if (start >= 0 && end > start) body.substring(start, end + 1) else body
}

internal fun assistantText(body: String): String {
    val root = json.parseToJsonElement(body).jsonObject
    val message = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject
        ?: return ""
    return when (val content = message["content"]) {
        is JsonPrimitive -> content.contentOrNull.orEmpty()
        is JsonArray -> content.mapNotNull { part ->
            part.jsonObject["text"]?.jsonPrimitive?.contentOrNull
        }.joinToString("\n")
        else -> ""
    }
}

/** OpenThai2.2 response: `{ "lines": [{ "text", "confidence", "box": [[x,y] x4] }] }`. */
internal fun parseOcrResponse(body: String): List<OcrLine> {
    val root = json.parseToJsonElement(extractJsonObject(body)).jsonObject
    val lines = root["lines"]?.jsonArray ?: return emptyList()
    return lines.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val text = obj.string("text") ?: return@mapNotNull null
        val confidence = obj.float("confidence") ?: 0.6f
        val box = obj["box"] as? JsonArray ?: return@mapNotNull null
        val points = box.mapNotNull { point ->
            val pair = point as? JsonArray ?: return@mapNotNull null
            val x = pair.getOrNull(0).floatOrNull() ?: return@mapNotNull null
            val y = pair.getOrNull(1).floatOrNull() ?: return@mapNotNull null
            x to y
        }
        if (points.isEmpty()) return@mapNotNull null
        OcrLine(
            text = text,
            confidence = confidence,
            x0 = points.minOf { it.first },
            y0 = points.minOf { it.second },
            x1 = points.maxOf { it.first },
            y1 = points.maxOf { it.second },
        )
    }
}

internal fun parseVisionRegions(body: String, imageWidth: Int, imageHeight: Int): List<TranslationRegion> {
    val root = json.parseToJsonElement(extractJsonObject(body))
    val array = when (root) {
        is JsonArray -> root
        is JsonObject -> root.array("regions")
            ?: root.array("texts")
            ?: root.array("boxes")
            ?: root.array("items")
            ?: return emptyList()
        else -> return emptyList()
    }
    return array.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val text = obj.string("text")
            ?: obj.string("translation")
            ?: obj.string("translated")
            ?: obj.string("translated_text")
            ?: obj.string("content")
            ?: return@mapNotNull null
        val box = readBox(obj) ?: return@mapNotNull null
        val normalized = normalizeBox(box, imageWidth, imageHeight) ?: return@mapNotNull null
        TranslationRegion(text.trim(), normalized[0], normalized[1], normalized[2], normalized[3])
    }.filter { it.text.isNotEmpty() && it.width > 0f && it.height > 0f }
}

internal fun parseIndexedTranslations(body: String, regionCount: Int): Map<Int, String> {
    val root = json.parseToJsonElement(extractJsonObject(body))
    val array = when (root) {
        is JsonArray -> root
        is JsonObject -> root.array("translations") ?: root.array("regions") ?: root.array("lines") ?: return emptyMap()
        else -> return emptyMap()
    }
    val raw = linkedMapOf<Int, String>()
    array.forEachIndexed { fallback, element ->
        val obj = element as? JsonObject ?: return@forEachIndexed
        val text = obj.string("text")
            ?: obj.string("translation")
            ?: obj.string("translated")
            ?: obj.string("translated_text")
            ?: return@forEachIndexed
        val index = obj.float("index")?.toInt() ?: fallback
        if (text.isNotBlank()) raw[index] = text.trim()
    }
    if (raw.isEmpty() || regionCount <= 0) return raw
    val keys = raw.keys
    val oneBased = 0 !in keys && keys.all { it in 1..regionCount }
    return if (oneBased) raw.mapKeys { it.key - 1 } else raw
}

/**
 * Two lines: a header with the chapter's [ChapterProgress], `{"done":12,"total":40}`, then the
 * chapter, `{"pages":{"<image sha256>":{"width","height","regions":[...]}},"images":["<sha256>",null]}`.
 * The header lets the chapter list read a file's progress without decompressing the pages.
 */
internal fun encodeChapter(chapter: CachedChapter): String {
    val progress = chapter.progress
    val header = buildJsonObject {
        put("done", progress.done)
        put("total", progress.total)
    }
    val body = buildJsonObject {
        put(
            "pages",
            buildJsonObject {
                chapter.pages.forEach { (imageSha256, page) -> put(imageSha256, encodePage(page)) }
            },
        )
        put("images", buildJsonArray { chapter.images.forEach { add(JsonPrimitive(it)) } })
    }
    return "$header\n$body"
}

/**
 * Null when [text] is not a whole chapter, so the caller can drop the file. A file written before
 * the header existed is one line without page positions, and still reads.
 */
internal fun decodeChapter(text: String): CachedChapter? {
    return try {
        val root = json.parseToJsonElement(text.substringAfter('\n')).jsonObject
        val pages = root["pages"] as? JsonObject ?: return null
        CachedChapter(
            pages = pages.mapValues { (_, page) -> decodePage(page as? JsonObject ?: return null) ?: return null },
            images = root.array("images").orEmpty().map { (it as? JsonPrimitive)?.contentOrNull },
        )
    } catch (_: Exception) {
        null
    }
}

/** Null for a line that is not a header, such as the single line of a file written before headers. */
internal fun decodeChapterHeader(line: String): ChapterProgress? {
    return try {
        val root = json.parseToJsonElement(line).jsonObject
        val done = root.float("done")?.toInt() ?: return null
        val total = root.float("total")?.toInt() ?: return null
        ChapterProgress(done, total)
    } catch (_: Exception) {
        null
    }
}

private fun encodePage(page: TranslationPage): JsonObject {
    return buildJsonObject {
        put("width", page.width)
        put("height", page.height)
        put(
            "regions",
            buildJsonArray {
                page.regions.forEach { region ->
                    add(
                        buildJsonObject {
                            put("text", region.text)
                            // KMK -->
                            put("original", region.original)
                            region.source?.let { put("source", it.name) }
                            // KMK <--
                            put("x", region.x)
                            put("y", region.y)
                            put("width", region.width)
                            put("height", region.height)
                        },
                    )
                }
            },
        )
    }
}

private fun decodePage(root: JsonObject): TranslationPage? {
    val width = root.float("width")?.toInt() ?: return null
    val height = root.float("height")?.toInt() ?: return null
    val regions = root.array("regions").orEmpty().mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val text = obj.string("text") ?: return@mapNotNull null
        TranslationRegion(
            text = text,
            x = obj.float("x") ?: return@mapNotNull null,
            y = obj.float("y") ?: return@mapNotNull null,
            width = obj.float("width") ?: return@mapNotNull null,
            height = obj.float("height") ?: return@mapNotNull null,
            // KMK -->
            original = obj["original"]?.jsonPrimitive?.contentOrNull == "true",
            source = PageScript.entries.firstOrNull { it.name == (obj["source"] as? JsonPrimitive)?.contentOrNull },
            // KMK <--
        )
    }
    return TranslationPage(width, height, regions)
}

private data class RawBox(val a: Float, val b: Float, val c: Float, val d: Float, val xyxy: Boolean)

private fun readBox(obj: JsonObject): RawBox? {
    val left = obj.float("left")
    val top = obj.float("top")
    val right = obj.float("right")
    val bottom = obj.float("bottom")
    if (left != null && top != null && right != null && bottom != null) {
        return RawBox(left, top, right, bottom, xyxy = true)
    }
    val x = obj.float("x")
    val y = obj.float("y")
    val width = obj.float("width") ?: obj.float("w")
    val height = obj.float("height") ?: obj.float("h")
    if (x != null && y != null && width != null && height != null) {
        return RawBox(x, y, width, height, xyxy = false)
    }
    val bbox = obj["bbox"] as? JsonArray ?: obj["box"] as? JsonArray ?: return null
    if (bbox.size < 4) return null
    val a = bbox[0].floatOrNull() ?: return null
    val b = bbox[1].floatOrNull() ?: return null
    val c = bbox[2].floatOrNull() ?: return null
    val d = bbox[3].floatOrNull() ?: return null
    return RawBox(a, b, c, d, xyxy = false)
}

private fun normalizeBox(box: RawBox, imageWidth: Int, imageHeight: Int): FloatArray? {
    val values = floatArrayOf(box.a, box.b, box.c, box.d)
    val max = values.max()
    val (scaleX, scaleY) = when {
        max <= 1.5f -> 1f to 1f
        max <= 100f -> 100f to 100f
        imageWidth > 0 && imageHeight > 0 -> imageWidth.toFloat() to imageHeight.toFloat()
        else -> 1000f to 1000f
    }
    var x = box.a / scaleX
    var y = box.b / scaleY
    var w = box.c / scaleX
    var h = box.d / scaleY
    val xyxy = box.xyxy || (scaleX == 1f && w > x && h > y && x + w > 1.05f) ||
        (scaleX != 1f && imageWidth > 0 && box.a + box.c > imageWidth * 1.02f)
    if (xyxy) {
        w -= x
        h -= y
    }
    x = x.coerceIn(0f, 1f)
    y = y.coerceIn(0f, 1f)
    w = w.coerceIn(0f, 1f - x)
    h = h.coerceIn(0f, 1f - y)
    if (w <= 0f || h <= 0f) return null
    return floatArrayOf(x, y, w, h)
}

private fun JsonObject.string(name: String): String? = this[name]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

private fun JsonObject.float(name: String): Float? = this[name].floatOrNull()

private fun JsonObject.array(name: String): JsonArray? = this[name] as? JsonArray

private fun JsonElement?.floatOrNull(): Float? {
    val primitive = this as? JsonPrimitive ?: return null
    return primitive.content.toFloatOrNull()
}
