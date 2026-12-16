package eu.kanade.tachiyomi.translation

import android.app.Application
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.reader.loader.ChapterLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.flow.first
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException

/**
 * Chapter pages from the app's downloads. A chapter that isn't downloaded goes to the downloader
 * first, and its pages are then read with the reader's [ChapterLoader], so they are the same bytes
 * the reader hashes when it looks up the cache.
 */
internal class DownloadedChapterImages(
    private val context: Application = Injekt.get(),
    private val downloadManager: DownloadManager = Injekt.get(),
    private val downloadProvider: DownloadProvider = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val readerPreferences: ReaderPreferences = Injekt.get(),
) : ChapterImages {
    override suspend fun awaitDownloaded(chapter: Chapter) {
        val (manga, source) = owner(chapter)
        if (source is LocalSource || isDownloaded(chapter, manga)) return
        // The downloader skips a chapter that is queued already, and drops one from its queue once it is saved.
        downloadManager.downloadChapters(manga, listOf(chapter))
        downloadManager.queueState.first { queue -> queue.none { it.chapter.id == chapter.id } }
        if (!isDownloaded(chapter, manga)) throw IOException("The download of chapter ${chapter.id} was cancelled")
    }

    override suspend fun <T> read(chapter: Chapter, block: suspend (List<PageImage>) -> T): T {
        val (manga, source) = owner(chapter)
        val readerChapter = ReaderChapter(chapter)
        try {
            ChapterLoader(
                context = context,
                downloadManager = downloadManager,
                downloadProvider = downloadProvider,
                manga = manga,
                source = source,
                sourceManager = sourceManager,
                readerPrefs = readerPreferences,
                mergedReferences = emptyList(),
                mergedManga = null,
            ).loadChapter(readerChapter)
            if (readerChapter.pageLoader?.isLocal != true) {
                throw IOException("Chapter ${chapter.id} is not on this device")
            }
            val pages = readerChapter.pages.orEmpty().map { page ->
                PageImage(page.index) {
                    page.stream?.invoke() ?: throw IOException("Page ${page.index + 1} has no image")
                }
            }
            return block(pages)
        } finally {
            readerChapter.pageLoader?.recycle()
        }
    }

    /** A merged entry's chapter belongs to the entry it came from, and that entry's download folder. */
    private suspend fun owner(chapter: Chapter): Pair<Manga, Source> {
        val manga = getManga.await(chapter.mangaId) ?: throw IOException("No entry for chapter ${chapter.id}")
        return manga to sourceManager.getOrStub(manga.source)
    }

    private fun isDownloaded(chapter: Chapter, manga: Manga): Boolean {
        return downloadManager.isChapterDownloaded(
            chapterName = chapter.name,
            chapterScanlator = chapter.scanlator,
            chapterUrl = chapter.url,
            mangaTitle = manga.ogTitle,
            sourceId = manga.source,
            skipCache = true,
        )
    }
}
