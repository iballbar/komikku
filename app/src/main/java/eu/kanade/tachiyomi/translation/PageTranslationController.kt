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
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal sealed interface PageTranslationState {
    data object Idle : PageTranslationState
    data class Loading(val previous: TranslationPage? = null) : PageTranslationState
    data class Ready(val page: TranslationPage, val fingerprint: String) : PageTranslationState
    data object Failed : PageTranslationState
}

/** What became of one page image. */
internal sealed interface ImageTranslation {
    data class Translated(val page: TranslationPage, val fingerprint: String) : ImageTranslation

    /** An animated image, which gets no overlay. */
    data object Animated : ImageTranslation

    /** Too large to send, or no endpoint or OCR server is set. */
    data object Unusable : ImageTranslation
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
        // KMK -->
        scope.launch {
            preferences.readerFingerprintChanges().collect { fingerprint ->
                val running = jobs.entries.map { it.key to it.value }
                running.forEach { (_, job) -> job.cancel() }
                running.forEach { (key, job) ->
                    job.join()
                    jobs.remove(key, job)
                }
                states.values.forEach { state ->
                    val ready = state.value as? PageTranslationState.Ready
                    if (ready?.fingerprint != fingerprint) state.value = PageTranslationState.Idle
                }
                lastPage?.let(::onPageSelected)
            }
        }
        scope.launch {
            preferences.readEnglish.changes().collect {
                val running = jobs.entries.filter { it.value.isActive }.map { it.key to it.value }
                running.forEach { (_, job) -> job.cancel() }
                running.forEach { (key, job) ->
                    job.join()
                    jobs.remove(key, job)
                }
                lastPage?.let(::onPageSelected)
            }
        }
        // KMK <--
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

    /** Drops the page's cached translation and asks again. */
    fun retry(page: ReaderPage) {
        val key = pageKey(page)
        jobs[key]?.cancel()
        update(key, PageTranslationState.Idle)
        enqueue(page, dropCached = true)
    }

    private fun enqueue(page: ReaderPage, dropCached: Boolean = false) {
        val key = pageKey(page)
        if (jobs[key]?.isActive == true) return
        val ready = states[key]?.value as? PageTranslationState.Ready
        // KMK -->
        val text = preferences.pageText()
        if (ready != null && ready.fingerprint == preferences.fingerprint(text) && usable(ready.page, text)) {
            return
        }
        // KMK <--
        val previous = states[key]?.value as? PageTranslationState.Ready
        val job = scope.launch {
            update(key, PageTranslationState.Loading(previous?.page))
            try {
                translate(page, key, dropCached)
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

    private suspend fun translate(page: ReaderPage, key: String, dropCached: Boolean) {
        val open = awaitImage(page) ?: run {
            if (states[key]?.value is PageTranslationState.Loading) update(key, PageTranslationState.Idle)
            return
        }
        val bytes = open().use { it.readBytes() }
        // KMK -->
        val outcome = translateImage(chapterId(page), position(page), bytes, dropCached, preferences.pageText())
        val state = when (outcome) {
            // KMK <--
            is ImageTranslation.Translated -> PageTranslationState.Ready(outcome.page, outcome.fingerprint)
            ImageTranslation.Animated -> PageTranslationState.Idle
            ImageTranslation.Unusable -> PageTranslationState.Failed
        }
        update(key, state)
    }

    /**
     * Translates one page image of a chapter, or serves it from the cache, and records the page's
     * [position] in the chapter so the chapter list can count translated pages. The reader and
     * pre-translation both come here, so they share the cache and the two request permits.
     * Pre-translation always asks for [PageText.Translated]. A [PageText.Recognized] page is cached
     * under its own fingerprint and is never sent to the translation endpoint.
     */
    suspend fun translateImage(
        chapterId: Long,
        position: PagePosition?,
        bytes: ByteArray,
        dropCached: Boolean = false,
        // KMK -->
        text: PageText = PageText.Translated,
        // KMK <--
    ): ImageTranslation {
        if (bytes.size > MAX_IMAGE_BYTES) return ImageTranslation.Unusable
        if (encoder.isAnimated(bytes)) return ImageTranslation.Animated
        // KMK -->
        val fingerprint = preferences.fingerprint(text)
        // KMK <--
        val cacheKey = TranslationCacheKey(chapterId, fingerprint, sha256Hex(bytes))
        if (dropCached) cache.remove(cacheKey)
        val cached = cache.get(cacheKey)
        // KMK -->
        if (cached != null && usable(cached, text)) {
            // KMK <--
            cache.put(cacheKey, cached, position)
            return ImageTranslation.Translated(cached, fingerprint)
        }
        val ocrBase = ocrServerBase(preferences.ocrServerUrl.get())
        val token = if (ocrBase.isNotEmpty()) secrets.ocrToken() else ""
        val useOcr = ocrBase.isNotEmpty() && ocrHttp.healthy(ocrBase, token, force = false)
        if (ocrBase.isNotEmpty()) {
            ocrStatusFlow.value = if (useOcr) OcrServerStatus.Ready else OcrServerStatus.Unreachable
        }
        val config = preferences.toConfig(useOcr = useOcr, apiKey = secrets.apiKey())
        // KMK -->
        val readable = when (text) {
            PageText.Translated -> config.useOcr || config.visionConfigured
            PageText.Recognized -> useOcr
        }
        if (!readable) return ImageTranslation.Unusable
        val encoded = encoder.encode(bytes)
        val page = permits.withPermit {
            val translator = PageTranslator(
                vision = vision,
                ocr = if (useOcr) ocrHttp.recognizer(ocrBase, token) else null,
            )
            when (text) {
                PageText.Translated -> translator.translate(encoded, config).page
                PageText.Recognized -> translator.recognize(encoded)
            }
        } ?: return ImageTranslation.Unusable
        cache.put(cacheKey, page, position)
        return ImageTranslation.Translated(page, fingerprint)
        // KMK <--
    }

    // KMK -->
    private fun usable(page: TranslationPage, text: PageText): Boolean = when (text) {
        PageText.Translated -> cachedPageValid(page, preferences.readEnglish.get())
        PageText.Recognized -> true
    }
    // KMK <--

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

    private fun update(key: String, value: PageTranslationState) {
        states.getOrPut(key) { MutableStateFlow(PageTranslationState.Idle) }.value = value
    }

    private fun pageKey(page: ReaderPage): String {
        return "${chapterId(page)}:${page.index}:${page.url}:${page.imageUrl.orEmpty()}"
    }

    private fun chapterId(page: ReaderPage): Long = page.boundChapter()?.chapter?.id ?: 0L

    /** Null once the reader has let go of the chapter's pages. */
    private fun position(page: ReaderPage): PagePosition? {
        val pages = page.boundChapter()?.pages ?: return null
        return PagePosition(page.index, pages.count { it !is InsertPage })
    }

    // KMK -->
    companion object {
        private const val PREFETCH_COUNT = 4
        private const val MAX_IMAGE_BYTES = 64 * 1024 * 1024

        internal fun defaultClient(): OkHttpClient {
            // KMK <--
            return OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(180, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
    }
}
