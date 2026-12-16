package eu.kanade.tachiyomi.translation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

/** What the chapter list shows about a chapter's translations under the current settings. */
sealed interface ChapterTranslationState {
    data object None : ChapterTranslationState

    /** Waiting for its download or for the chapter ahead of it. */
    data object Queued : ChapterTranslationState

    data class Running(val done: Int, val total: Int) : ChapterTranslationState

    /** Some pages are translated and nothing is translating the rest. */
    data class Partial(val done: Int, val total: Int) : ChapterTranslationState

    data object Translated : ChapterTranslationState

    /** Translating it would add pages: none or only some of them are translated. */
    fun canStart(): Boolean = this == None || this is Partial

    /** It waits or translates, so it can be cancelled. */
    fun canStop(): Boolean = this == Queued || this is Running
}

internal enum class PreTranslationPhase {
    Queued,
    Running,
}

/** A chapter the user asked to translate ahead of reading, until it finishes or is cancelled. */
internal data class PreTranslation(val chapter: Chapter, val phase: PreTranslationPhase, val job: Job)

/** A page image of a chapter on disk, by its index in the chapter. */
internal class PageImage(val index: Int, val open: () -> InputStream)

/** Reads chapters from disk the way the reader opens a downloaded chapter. */
internal interface ChapterImages {
    /** Returns once [chapter] is on disk, queueing it with the downloader first when it isn't. */
    suspend fun awaitDownloaded(chapter: Chapter)

    /** Opens the chapter's pages for as long as [block] runs. */
    suspend fun <T> read(chapter: Chapter, block: suspend (List<PageImage>) -> T): T
}

/**
 * Translates whole chapters before they are opened. A chapter waits for its download outside the
 * lane, then chapters take turns in the order their downloads finish. Pages go through
 * [PageTranslationController.translateImage], so they land in the reader's cache and share its
 * two request permits.
 */
internal class ChapterPreTranslator(
    private val controller: PageTranslationController,
    private val cache: TranslationCache,
    private val preferences: TranslationPreferences,
    private val images: ChapterImages,
    private val onQueued: () -> Unit = {},
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val pending = MutableStateFlow<Map<Long, PreTranslation>>(emptyMap())
    private val lane = Mutex()

    /** The chapters waiting or translating, by chapter id. */
    val queue: StateFlow<Map<Long, PreTranslation>> = pending.asStateFlow()

    /** Every chapter with something to show, by chapter id. A chapter that is missing shows nothing. */
    fun states(): Flow<Map<Long, ChapterTranslationState>> {
        return combine(
            cache.progressChanges(),
            preferences.fingerprintChanges(),
            pending,
        ) { progress, fingerprint, queue ->
            chapterTranslationStates(progress, fingerprint, queue.mapValues { it.value.phase })
        }
    }

    /** Queues the chapters that aren't queued yet. One already translated is skipped when its turn comes. */
    fun enqueue(chapters: List<Chapter>) {
        val added = chapters.distinctBy { it.id }.filter(::submit)
        if (added.isNotEmpty()) onQueued()
    }

    /** Stops the chapters. Pages translated so far stay in the cache. */
    fun cancel(chapterIds: Collection<Long>) {
        val ids = chapterIds.toSet()
        val before = pending.getAndUpdate { it - ids }
        before.filterKeys { it in ids }.values.forEach { it.job.cancel() }
    }

    /**
     * Adds the chapter unless it is queued already. It joins the queue before it starts, so a
     * chapter that ends at once still leaves the queue.
     */
    private fun submit(chapter: Chapter): Boolean {
        val job = scope.launch(start = CoroutineStart.LAZY) { run(chapter) }
        val entry = PreTranslation(chapter, PreTranslationPhase.Queued, job)
        val queued = pending.updateAndGet { if (chapter.id in it) it else it + (chapter.id to entry) }
        if (queued[chapter.id] !== entry) {
            job.cancel()
            return false
        }
        job.invokeOnCompletion {
            // A cancelled chapter left the queue already, and may be queued again by now.
            pending.update { if (it[chapter.id]?.job === job) it - chapter.id else it }
        }
        job.start()
        return true
    }

    private suspend fun run(chapter: Chapter) {
        val self = currentCoroutineContext().job
        try {
            if (cache.progress(ChapterCacheId(chapter.id, preferences.fingerprint()))?.complete == true) return
            images.awaitDownloaded(chapter)
            lane.withLock {
                pending.update { queue ->
                    val entry = queue[chapter.id]?.takeIf { it.job === self } ?: return@update queue
                    queue + (chapter.id to entry.copy(phase = PreTranslationPhase.Running))
                }
                images.read(chapter) { pages -> translatePages(chapter.id, pages) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN) { "Couldn't translate chapter ${chapter.id}: ${e.describe()}" }
        }
    }

    /** As many pages at a time as the controller has permits, so the next page is ready when one frees up. */
    private suspend fun translatePages(chapterId: Long, pages: List<PageImage>) = coroutineScope {
        val next = AtomicInteger()
        repeat(PAGE_WORKERS) {
            launch {
                while (true) {
                    val page = pages.getOrNull(next.getAndIncrement()) ?: break
                    translatePage(chapterId, page, PagePosition(page.index, pages.size))
                }
            }
        }
    }

    private suspend fun translatePage(chapterId: Long, page: PageImage, position: PagePosition) {
        try {
            val bytes = page.open().use { it.readBytes() }
            controller.translateImage(chapterId, position, bytes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The chapter stays partial, and translating it again picks up the pages that failed.
            val number = page.index + 1
            logcat(LogPriority.WARN) { "Couldn't translate page $number of chapter $chapterId: ${e.describe()}" }
        }
    }

    private fun Exception.describe(): String = message?.take(180) ?: javaClass.simpleName

    private companion object {
        const val PAGE_WORKERS = 2
    }
}

/**
 * The chapter list's view of the cache: a chapter is translated when every page is stored under
 * the current [fingerprint], so a settings change hides marks made under the old settings.
 */
internal fun chapterTranslationStates(
    progress: Map<ChapterCacheId, ChapterProgress>,
    fingerprint: String,
    queue: Map<Long, PreTranslationPhase>,
): Map<Long, ChapterTranslationState> {
    val current = progress.entries
        .filter { (id) -> id.fingerprint == fingerprint }
        .associate { (id, value) -> id.chapterId to value }
    return (current.keys + queue.keys)
        .associateWith { chapterId -> chapterTranslationState(current[chapterId], queue[chapterId]) }
        .filterValues { it != ChapterTranslationState.None }
}

internal fun chapterTranslationState(progress: ChapterProgress?, phase: PreTranslationPhase?): ChapterTranslationState {
    val done = progress?.done ?: 0
    val total = progress?.total ?: 0
    return when {
        phase == PreTranslationPhase.Running -> ChapterTranslationState.Running(done, total)
        phase == PreTranslationPhase.Queued -> ChapterTranslationState.Queued
        progress?.complete == true -> ChapterTranslationState.Translated
        done > 0 && total > 0 -> ChapterTranslationState.Partial(done, total)
        else -> ChapterTranslationState.None
    }
}
