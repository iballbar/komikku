package eu.kanade.tachiyomi.translation

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import logcat.LogPriority
import okhttp3.OkHttpClient
import okio.Buffer
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal sealed interface PageTranslationState {
    data object Idle : PageTranslationState
    data class Loading(val previous: TranslationPage? = null) : PageTranslationState
    data class Ready(
        val page: TranslationPage,
        val fingerprint: String,
        val mode: String,
    ) : PageTranslationState
    data object Failed : PageTranslationState
}

internal enum class OcrServerStatus {
    NotSet,
    Checking,
    Ready,
    Unreachable,
}

/**
 * Translates the page on screen and the next few behind it. Network and OCR failures stay on the
 * page badge; they are not thrown to the reader.
 */
internal class PageTranslationController(
    private val preferences: TranslationPreferences,
    private val secrets: TranslationSecretStore,
    private val cache: TranslationCache,
    private val http: OkHttpClient = defaultClient(),
    private val encoder: PageImageEncoder = PageImageEncoder(),
    private val vision: VisionChat = OpenAiVisionClient(http),
    private val ocrHttp: OpenThaiOcrClient = OpenThaiOcrClient(http),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val permits = Semaphore(2)
    private val states = ConcurrentHashMap<String, MutableStateFlow<PageTranslationState>>()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val ocrStatusFlow = MutableStateFlow(OcrServerStatus.NotSet)
    private var lastPage: ReaderPage? = null
    private var activeKeys: Set<String> = emptySet()

    val ocrStatus: StateFlow<OcrServerStatus> = ocrStatusFlow.asStateFlow()

    init {
        scope.launch {
            preferences.enabled.changes().collect { enabled ->
                val page = lastPage ?: return@collect
                if (enabled) onPageSelected(page) else cancelOutside(emptySet())
            }
        }
    }

    fun state(page: ReaderPage): StateFlow<PageTranslationState> {
        return states.getOrPut(pageKey(page)) { MutableStateFlow(PageTranslationState.Idle) }
    }

    fun refreshOcrStatus() {
        scope.launch { publishOcrStatus(force = true) }
    }

    /** Tests the saved endpoint, key and model, and refreshes [ocrStatus] alongside. */
    suspend fun checkConnection(): ConnectionCheck {
        refreshOcrStatus()
        return probeConnection(
            http = http,
            baseUrl = preferences.baseUrl.get(),
            apiKey = secrets.apiKey(),
            model = preferences.model.get().trim(),
        )
    }

    fun onPageSelected(page: ReaderPage) {
        val chapter = page.boundChapter() ?: return
        if (page is InsertPage) return
        lastPage = page
        if (!preferences.enabled.get()) return
        val pages = chapter.pages ?: return
        val index = pages.indexOf(page).takeIf { it >= 0 }
            ?: pages.indexOfFirst { it.index == page.index }.takeIf { it >= 0 }
            ?: return
        val window = pages.subList(index, minOf(pages.size, index + PREFETCH_COUNT))
            .filter { it !is InsertPage }
        val keys = window.map { pageKey(it) }.toSet()
        activeKeys = keys
        cancelOutside(keys)
        window.forEach { enqueue(it) }
    }

    fun retry(page: ReaderPage) {
        val key = pageKey(page)
        jobs[key]?.cancel()
        update(key, PageTranslationState.Idle)
        enqueue(page)
    }

    private fun enqueue(page: ReaderPage) {
        val key = pageKey(page)
        if (jobs[key]?.isActive == true) return
        val ready = states[key]?.value as? PageTranslationState.Ready
        if (ready != null && ready.fingerprint == preferences.fingerprint() && ready.mode == expectedMode()) {
            return
        }
        val previous = states[key]?.value as? PageTranslationState.Ready
        val job = scope.launch {
            update(key, PageTranslationState.Loading(previous?.page))
            try {
                translate(page, key)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isActive) throw CancellationException(e.message, e)
                logcat(LogPriority.WARN) { "Page translation failed: ${e.message?.take(180) ?: e.javaClass.simpleName}" }
                update(key, PageTranslationState.Failed)
            }
        }
        job.invokeOnCompletion { cause ->
            val current = states[key]?.value
            if (cause is CancellationException && current is PageTranslationState.Loading) {
                update(key, previous ?: PageTranslationState.Idle)
            }
        }
        jobs[key] = job
    }

    private suspend fun translate(page: ReaderPage, key: String) {
        val open = awaitImage(page) ?: run {
            if (states[key]?.value is PageTranslationState.Loading) update(key, PageTranslationState.Idle)
            return
        }
        val bytes = open().use { it.readBytes() }
        if (bytes.size > MAX_IMAGE_BYTES) {
            update(key, PageTranslationState.Failed)
            return
        }
        if (ImageUtil.isAnimatedAndSupported(Buffer().write(bytes))) {
            update(key, PageTranslationState.Idle)
            return
        }
        val sha = sha256Hex(bytes)
        val ocrBase = ocrServerBase(preferences.ocrServerUrl.get())
        val token = if (ocrBase.isNotEmpty()) secrets.ocrToken() else ""
        val useOcr = ocrBase.isNotEmpty() && ocrHttp.healthy(ocrBase, token, force = false)
        if (ocrBase.isNotEmpty()) {
            ocrStatusFlow.value = if (useOcr) OcrServerStatus.Ready else OcrServerStatus.Unreachable
        }
        val fingerprint = preferences.fingerprint()
        val modeHint = if (useOcr) PageTranslator.MODE_OCR else PageTranslator.MODE_VISION
        val existing = states[key]?.value
        if (existing is PageTranslationState.Ready && existing.fingerprint == fingerprint && existing.mode == modeHint) {
            update(key, existing)
            return
        }
        val config = preferences.toConfig(useOcr = useOcr, apiKey = secrets.apiKey())
        if (!config.useOcr && !config.visionConfigured) {
            update(key, PageTranslationState.Failed)
            return
        }
        val cached = cache.get(translationCacheKey(sha, fingerprint, modeHint))
        if (cached != null) {
            update(key, PageTranslationState.Ready(cached, fingerprint, modeHint))
            return
        }
        val encoded = encoder.encode(bytes)
        val outcome = permits.withPermit {
            PageTranslator(
                vision = vision,
                ocr = if (useOcr) ocrHttp.recognizer(ocrBase, token) else null,
            ).translate(encoded, config)
        }
        cache.put(translationCacheKey(sha, fingerprint, outcome.mode), outcome.page)
        update(key, PageTranslationState.Ready(outcome.page, fingerprint, outcome.mode))
    }

    private suspend fun awaitImage(page: ReaderPage): (() -> java.io.InputStream)? {
        if (page.status == Page.State.Ready && page.stream != null) return page.stream
        val result = page.statusFlow.first { it == Page.State.Ready || it is Page.State.Error }
        if (result is Page.State.Error) return null
        return page.stream
    }

    private suspend fun publishOcrStatus(force: Boolean) {
        val base = ocrServerBase(preferences.ocrServerUrl.get())
        if (base.isEmpty()) {
            ocrStatusFlow.value = OcrServerStatus.NotSet
            return
        }
        ocrStatusFlow.value = OcrServerStatus.Checking
        val ok = ocrHttp.healthy(base, secrets.ocrToken(), force = force)
        ocrStatusFlow.value = if (ok) OcrServerStatus.Ready else OcrServerStatus.Unreachable
    }

    private fun cancelOutside(keys: Set<String>) {
        jobs.forEach { (key, job) ->
            if (key !in keys) job.cancel()
        }
    }

    private fun expectedMode(): String {
        val base = ocrServerBase(preferences.ocrServerUrl.get())
        if (base.isEmpty()) return PageTranslator.MODE_VISION
        val known = ocrHttp.cachedHealthy(base, secrets.ocrToken()) ?: return ""
        return if (known) PageTranslator.MODE_OCR else PageTranslator.MODE_VISION
    }

    private fun update(key: String, value: PageTranslationState) {
        states.getOrPut(key) { MutableStateFlow(PageTranslationState.Idle) }.value = value
    }

    private fun pageKey(page: ReaderPage): String {
        val chapterId = page.boundChapter()?.chapter?.id ?: 0L
        return "$chapterId:${page.index}:${page.url}:${page.imageUrl.orEmpty()}"
    }

    private companion object {
        const val PREFETCH_COUNT = 4
        const val MAX_IMAGE_BYTES = 64 * 1024 * 1024

        fun defaultClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(180, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
    }
}
