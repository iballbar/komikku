package eu.kanade.tachiyomi.translation

import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class ConnectionCheckTest {
    @Test
    fun `a blank or schemeless url and a blank model fail before anything is sent`() {
        // Strict mock: any network call throws, and the result would no longer be the settings problem.
        val offline = mockk<OkHttpClient>()
        runBlocking {
            probeConnection(offline, baseUrl = "", apiKey = KEY, model = MODEL) shouldBe
                ConnectionCheck.Broken(ConnectionProblem.InvalidUrl)
            probeConnection(offline, baseUrl = "192.168.1.10:8001/v1", apiKey = KEY, model = MODEL) shouldBe
                ConnectionCheck.Broken(ConnectionProblem.InvalidUrl)
            probeConnection(offline, baseUrl = "http://192.168.1.10:8001/v1", apiKey = KEY, model = " ") shouldBe
                ConnectionCheck.Broken(ConnectionProblem.MissingModel)
        }
    }

    @Test
    fun `a chat answer passes and reading the drawn number means the setup works`() {
        classify(200, chat("OK")) shouldBe null
        classify(200, chat("The number is 47."), testNumber = 47) shouldBe null
        val parts = """{"choices":[{"message":{"content":[{"type":"text","text":"47"}]}}]}"""
        classify(200, parts, testNumber = 47) shouldBe null
    }

    @Test
    fun `a model that ignores or misreads the image cannot read images`() {
        classify(200, chat("I cannot see images."), testNumber = 47) shouldBe ConnectionProblem.NoVision(MODEL)
        classify(200, chat("147"), testNumber = 47) shouldBe ConnectionProblem.NoVision(MODEL)
    }

    @Test
    fun `refusing only the image request means the model cannot read images`() {
        val openAi = """{"error":{"message":"Invalid content type. image_url is only supported by certain models."}}"""
        classify(400, openAi, testNumber = 47) shouldBe ConnectionProblem.NoVision(MODEL)
        val openRouter = """{"error":{"message":"No endpoints found that support image input","code":404}}"""
        classify(404, openRouter, testNumber = 47) shouldBe ConnectionProblem.NoVision(MODEL)
        val llamaCpp = """{"error":{"code":500,"message":"image input is not supported by this server"}}"""
        classify(500, llamaCpp, testNumber = 47) shouldBe ConnectionProblem.NoVision(MODEL)
        val rateLimit = """{"error":{"message":"Rate limit reached"}}"""
        classify(429, rateLimit, testNumber = 47) shouldBe ConnectionProblem.ServerError(429, "Rate limit reached")
    }

    @Test
    fun `401 and 403 blame the api key`() {
        classify(401, """{"error":{"message":"Missing bearer token"}}""", apiKey = "") shouldBe
            ConnectionProblem.MissingKey
        classify(401, """{"error":{"message":"Incorrect API key provided"}}""") shouldBe
            ConnectionProblem.RejectedKey
        classify(403, "Forbidden") shouldBe ConnectionProblem.RejectedKey
    }

    @Test
    fun `an error that names the model means the server does not have it`() {
        val openAi = """{"error":{"message":"The model `gpt-5o` does not exist or you do not have access to it."}}"""
        classify(404, openAi, model = "gpt-5o") shouldBe ConnectionProblem.UnknownModel("gpt-5o")
        val ollama = """{"error":{"message":"model \"llava:7b\" not found, try pulling it first"}}"""
        classify(404, ollama, model = "llava:7b") shouldBe ConnectionProblem.UnknownModel("llava:7b")
        val liteLlm = """{"error":{"message":"Invalid model name passed in model=qwen-vl"}}"""
        classify(400, liteLlm, model = "qwen-vl") shouldBe ConnectionProblem.UnknownModel("qwen-vl")
        val parameter = """{"error":"Unsupported parameter: 'max_tokens' is not supported with this model."}"""
        classify(400, parameter, model = "o3") shouldBe ConnectionProblem.ServerError(
            400,
            "Unsupported parameter: 'max_tokens' is not supported with this model.",
        )
    }

    @Test
    fun `a url that is not an openai chat api is reported as such`() {
        classify(404, """{"detail":"Not Found"}""") shouldBe ConnectionProblem.NotChatApi
        classify(405, "") shouldBe ConnectionProblem.NotChatApi
        classify(200, "<!doctype html><html><body>Router admin</body></html>") shouldBe ConnectionProblem.NotChatApi
        classify(200, """{"status":"ok"}""") shouldBe ConnectionProblem.NotChatApi
        classify(502, "<html><body>502 Bad Gateway</body></html>") shouldBe ConnectionProblem.ServerError(502, "")
    }

    @Test
    fun `network failures say where the connection broke`() {
        failed(UnknownHostException("Unable to resolve host \"omniroute.lan\"")) shouldBe ConnectionProblem.UnknownHost
        val refused = ConnectException("Failed to connect to /192.168.1.10:8001")
        refused.initCause(ConnectException("Connection refused"))
        failed(refused) shouldBe ConnectionProblem.CantConnect
        failed(SocketTimeoutException("timeout")) shouldBe ConnectionProblem.TimedOut
        failed(SSLHandshakeException("Unable to parse TLS packet header")) shouldBe
            ConnectionProblem.SecureConnectionFailed
        failed(IOException("wrapped", UnknownHostException("omniroute.lan"))) shouldBe ConnectionProblem.UnknownHost
        failed(IOException("unexpected end of stream")) shouldBe
            ConnectionProblem.Unreachable("unexpected end of stream")
    }

    @Test
    fun `error details never carry the api key`() {
        classify(500, """{"error":{"message":"Upstream rejected $KEY"}}""") shouldBe
            ConnectionProblem.ServerError(500, "Upstream rejected ••••")
        failed(IOException("bad header for $KEY")) shouldBe ConnectionProblem.Unreachable("bad header for ••••")
    }

    private fun classify(
        status: Int,
        body: String,
        model: String = MODEL,
        apiKey: String = KEY,
        testNumber: Int? = null,
    ) = classifyChatReply(ChatReply.Answered(status, body), model, apiKey, testNumber)

    private fun failed(error: Exception) = classifyChatReply(ChatReply.Failed(error), MODEL, KEY, testNumber = null)

    private fun chat(content: String) = """{"choices":[{"message":{"role":"assistant","content":"$content"}}]}"""

    private companion object {
        const val KEY = "sk-test-secret-123456"
        const val MODEL = "gpt-4o"
    }
}
