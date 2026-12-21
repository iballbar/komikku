package eu.kanade.tachiyomi.translation

import com.sun.net.httpserver.HttpServer
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class TtsServerTest {
    private val server = FakeTtsServer()
    private val client = TtsServerClient(OkHttpClient())
    private val player = RecordingPlayer()
    private val fallbacks = mutableListOf<TtsProblem>()
    private var clock = 1_000_000L
    private var phoneVoiceCalls = 0

    @AfterEach
    fun stopServer() = server.stop()

    @Test
    fun `a stored server voices a Thai bubble and the phone voice stays silent`() = runBlocking<Unit> {
        val wav = sineWav()
        server.reply = { Reply(200, "audio/wav", wav) }
        val preferences = TranslationPreferences(InMemoryPreferenceStore())
        preferences.ttsServerUrl.set("${server.url}/v1/")
        preferences.ttsModel.set("juti-tts-balance-dec")

        preferences.ttsServerUrl.get() shouldBe "${server.url}/v1/"
        ttsServerBase(preferences.ttsServerUrl.get()) shouldBe "${server.url}/v1"
        ttsServerBase("${server.url}/v1/audio/speech") shouldBe "${server.url}/v1"
        println(
            "stored kmk_translation_tts_url=${preferences.ttsServerUrl.get()} " +
                "kmk_translation_tts_model=${preferences.ttsModel.get()}",
        )

        val bubble = TranslationRegion("สวัสดีครับ ยินดีต้อนรับ", 0.1f, 0.1f, 0.3f, 0.1f, original = true)
        val voice = voice {
            TtsServer(ttsServerBase(preferences.ttsServerUrl.get()), "t0k3n", preferences.ttsModel.get())
        }
        speak(voice, bubble.text, rate = 1.5f)

        val request = server.requests.single()
        request.method shouldBe "POST"
        request.path shouldBe "/v1/audio/speech"
        request.authorization shouldBe "Bearer t0k3n"
        request.contentType shouldBe "application/json"
        request.accept shouldBe "audio/*"
        request.body shouldBe """{"model":"juti-tts-balance-dec","input":"สวัสดีครับ ยินดีต้อนรับ"}"""
        println(
            "request: ${request.method} ${request.path} headers Authorization=${request.authorization} " +
                "Content-Type=${request.contentType} Accept=${request.accept} body=${request.body}",
        )

        val played = player.played.single()
        played.first.contentEquals(wav) shouldBe true
        played.second shouldBe 1.5f
        println("audio played: ${describeWav(played.first)}, rate=${played.second}")
        phoneVoiceCalls shouldBe 0
        fallbacks shouldBe emptyList()
        println("phone voice calls=$phoneVoiceCalls fallbacks=${fallbacks.size}")
    }

    @Test
    fun `a failing server hands bubbles to the phone voice and is retried after 30 seconds`() = runBlocking<Unit> {
        server.reply = { Reply(500, "application/json", """{"detail":"model not loaded"}""".toByteArray()) }
        val voice = voice { TtsServer("${server.url}/v1", "", "m") }

        speak(voice, "one")
        phoneVoiceCalls shouldBe 1
        fallbacks shouldBe listOf(TtsProblem.Http(500, "model not loaded"))
        server.requests.size shouldBe 1

        clock += ServerVoice.RETRY_AFTER_MS - 1
        speak(voice, "two")
        phoneVoiceCalls shouldBe 2
        server.requests.size shouldBe 1
        fallbacks.size shouldBe 1

        clock += 1
        speak(voice, "three")
        phoneVoiceCalls shouldBe 3
        server.requests.size shouldBe 2
        fallbacks.size shouldBe 1

        clock += ServerVoice.RETRY_AFTER_MS
        server.reply = { Reply(200, "audio/wav", sineWav()) }
        speak(voice, "four")
        phoneVoiceCalls shouldBe 3

        server.reply = { Reply(503, "text/html", "<html>down</html>".toByteArray()) }
        speak(voice, "five")
        fallbacks shouldBe listOf(TtsProblem.Http(500, "model not loaded"), TtsProblem.Http(503, ""))
        println("fallbacks=$fallbacks phone voice calls=$phoneVoiceCalls requests=${server.requests.size}")
    }

    @Test
    fun `changed settings are tried at once and their failure is reported`() = runBlocking<Unit> {
        server.reply = { Reply(500, "application/json", """{"detail":"model not loaded"}""".toByteArray()) }
        var target = TtsServer("${server.url}/v1", "", "wrong-model")
        val voice = voice { target }

        speak(voice, "one")
        target = target.copy(token = "t0k3n")
        server.reply = { Reply(401, "application/json", "{}".toByteArray()) }
        speak(voice, "two")
        server.requests.size shouldBe 2
        fallbacks shouldBe listOf(TtsProblem.Http(500, "model not loaded"), TtsProblem.RejectedToken)

        target = target.copy(model = "m")
        server.reply = { Reply(200, "audio/wav", sineWav()) }
        speak(voice, "three")
        server.requests.size shouldBe 3
        phoneVoiceCalls shouldBe 2
    }

    @Test
    fun `a url without scheme or a token with a line break falls back instead of throwing`() = runBlocking<Unit> {
        server.reply = { Reply(200, "application/json", "{}".toByteArray()) }
        val settings = listOf("localhost:${server.url.substringAfterLast(':')}/v1" to "", "${server.url}/v1" to "t0k\n3n")
        for ((base, token) in settings) {
            client.healthy(base, token, force = true) shouldBe false
            client.synthesize(base, token, "m", "one") shouldBe TtsReply.Failed(TtsProblem.Unreachable)
        }
        speak(voice { TtsServer("localhost:8766/v1", "", "m") }, "two")

        server.requests shouldBe emptyList()
        fallbacks shouldBe listOf(TtsProblem.Unreachable)
        phoneVoiceCalls shouldBe 1
    }

    @Test
    fun `an unreachable server or rejected token falls back with its cause`() = runBlocking<Unit> {
        val closedPort = ServerSocket(0).use { it.localPort }
        speak(voice { TtsServer("http://127.0.0.1:$closedPort/v1", "", "m") }, "one")
        server.reply = { Reply(401, "application/json", """{"error":{"message":"bad token"}}""".toByteArray()) }
        speak(voice { TtsServer("${server.url}/v1", "wrong", "m") }, "two")
        server.reply = { Reply(200, "audio/wav", ByteArray(0)) }
        speak(voice { TtsServer("${server.url}/v1", "", "m") }, "three")

        fallbacks shouldBe listOf(TtsProblem.Unreachable, TtsProblem.RejectedToken, TtsProblem.NotAudio)
        phoneVoiceCalls shouldBe 3
    }

    @Test
    fun `audio the player cannot play counts as not audio`() = runBlocking<Unit> {
        server.reply = { Reply(200, "audio/mpeg", "not really audio".toByteArray()) }
        player.accepts = false
        speak(voice { TtsServer("${server.url}/v1", "", "m") }, "one")

        fallbacks shouldBe listOf(TtsProblem.NotAudio)
        phoneVoiceCalls shouldBe 1
    }

    @Test
    fun `an empty url sends nothing and uses the phone voice`() = runBlocking<Unit> {
        val preferences = TranslationPreferences(InMemoryPreferenceStore())
        val voice = voice {
            ttsServerBase(preferences.ttsServerUrl.get()).takeIf { it.isNotEmpty() }?.let { TtsServer(it, "", "m") }
        }
        speak(voice, "one")

        server.requests shouldBe emptyList()
        phoneVoiceCalls shouldBe 1
        fallbacks shouldBe emptyList()
    }

    @Test
    fun `health is ready only when models answers json`() = runBlocking<Unit> {
        server.reply = { Reply(200, "application/json", """{"data":[{"id":"juti-tts-balance-dec"}]}""".toByteArray()) }
        client.healthy("${server.url}/v1/", "t0k3n", force = true) shouldBe true
        server.requests.last().let { "${it.method} ${it.path} ${it.authorization}" } shouldBe
            "GET /v1/models Bearer t0k3n"
        server.reply = { Reply(404, "application/json", """{"detail":"Not Found"}""".toByteArray()) }
        client.healthy("${server.url}/v1", "", force = true) shouldBe false
        println("health: GET /v1/models 200 json -> ready, 404 -> unreachable")
    }

    private fun voice(target: () -> TtsServer?) = ServerVoice(client, target, player, { clock }, { fallbacks += it })

    /** What TranslationSpeech.speakOne does: the phone voice reads whatever the server did not. */
    private suspend fun speak(voice: ServerVoice, text: String, rate: Float = 1f) {
        if (!voice.speak(text, rate)) phoneVoiceCalls++
    }

    private class RecordingPlayer : AudioPlayer {
        val played = mutableListOf<Pair<ByteArray, Float>>()
        var accepts = true

        override suspend fun play(bytes: ByteArray, rate: Float): Boolean {
            played += bytes to rate
            return accepts
        }

        override fun stop() = Unit
    }

    private class Reply(val status: Int, val contentType: String, val body: ByteArray)

    private class Recorded(
        val method: String,
        val path: String,
        val authorization: String?,
        val contentType: String?,
        val accept: String?,
        val body: String,
    )

    private class FakeTtsServer {
        private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url = "http://127.0.0.1:${http.address.port}"
        val requests = mutableListOf<Recorded>()

        @Volatile
        var reply: () -> Reply = { Reply(404, "text/plain", ByteArray(0)) }

        init {
            http.createContext("/") { exchange ->
                val headers = exchange.requestHeaders
                synchronized(requests) {
                    requests += Recorded(
                        method = exchange.requestMethod,
                        path = exchange.requestURI.path,
                        authorization = headers.getFirst("Authorization"),
                        contentType = headers.getFirst("Content-Type"),
                        accept = headers.getFirst("Accept"),
                        body = exchange.requestBody.readBytes().decodeToString(),
                    )
                }
                val answer = reply()
                exchange.responseHeaders.add("Content-Type", answer.contentType)
                exchange.sendResponseHeaders(answer.status, if (answer.body.isEmpty()) -1 else answer.body.size.toLong())
                exchange.responseBody.use { it.write(answer.body) }
            }
            http.start()
        }

        fun stop() = http.stop(0)
    }

    private companion object {
        const val SAMPLE_RATE = 16_000

        /** Half a second of a 440 Hz tone as 16-bit PCM mono WAV. */
        fun sineWav(): ByteArray {
            val samples = SAMPLE_RATE / 2
            val data = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN)
            repeat(samples) { i ->
                data.putShort((sin(2 * PI * 440 * i / SAMPLE_RATE) * 0.3 * Short.MAX_VALUE).roundToInt().toShort())
            }
            return ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray())
                putInt(36 + samples * 2)
                put("WAVE".toByteArray())
                put("fmt ".toByteArray())
                putInt(16)
                putShort(1)
                putShort(1)
                putInt(SAMPLE_RATE)
                putInt(SAMPLE_RATE * 2)
                putShort(2)
                putShort(16)
                put("data".toByteArray())
                putInt(samples * 2)
                put(data.array())
            }.array()
        }

        fun describeWav(bytes: ByteArray): String {
            val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val riff = bytes.copyOfRange(0, 4).decodeToString() + "/" + bytes.copyOfRange(8, 12).decodeToString()
            val channels = header.getShort(22).toInt()
            val rate = header.getInt(24)
            val bits = header.getShort(34).toInt()
            val dataBytes = header.getInt(40)
            val millis = dataBytes * 1000L / (rate * channels * bits / 8)
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val layout = if (channels == 1) "mono" else "$channels channels"
            return "${bytes.size} bytes, $riff, $rate Hz, $layout, $bits-bit, $millis ms, sha256=$sha"
        }
    }
}
