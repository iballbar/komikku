package eu.kanade.tachiyomi.translation

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Identifies a cached page by its chapter, the settings fingerprint and the page image. The
 * pipeline that answered is left out: OCR server reachability is not a setting, and both
 * pipelines produce the same [TranslationPage].
 */
internal data class TranslationCacheKey(
    val chapterId: Long,
    val fingerprint: String,
    val imageSha256: String,
) {
    val chapter: ChapterCacheId
        get() = ChapterCacheId(chapterId, fingerprint)
}

/** One chapter file: a chapter's translations under one settings fingerprint. */
internal data class ChapterCacheId(val chapterId: Long, val fingerprint: String)

/** Where a page sits in its chapter: its index and how many pages the chapter has. */
internal data class PagePosition(val index: Int, val count: Int)

/** How many of a chapter's pages are translated. [total] is 0 until a page is stored with its position. */
internal data class ChapterProgress(val done: Int, val total: Int) {
    val complete: Boolean
        get() = total > 0 && done >= total
}

/**
 * A chapter file's content: the translated pages by image hash, and the image hash of each page
 * of the chapter by page index, null for a page not seen yet. Two pages that show the same image
 * share one translation.
 */
internal data class CachedChapter(
    val pages: Map<String, TranslationPage> = emptyMap(),
    val images: List<String?> = emptyList(),
) {
    val progress: ChapterProgress
        get() = ChapterProgress(done = images.count { it != null && it in pages }, total = images.size)

    fun withPage(imageSha256: String, page: TranslationPage, position: PagePosition?): CachedChapter {
        val placed = if (position == null || position.index !in 0..<position.count) {
            images
        } else {
            List(position.count) { index -> if (index == position.index) imageSha256 else images.getOrNull(index) }
        }
        return CachedChapter(pages + (imageSha256 to page), placed)
    }
}

internal data class TranslationCacheUsage(val chapters: Int, val bytes: Long)

/**
 * Translated pages on disk. Each chapter and settings fingerprint gets one gzip file that holds
 * all of its translated pages, so a chapter takes one filesystem block instead of one per page.
 * The [maxChapters] most recently used files are kept, ordered by their modification time.
 *
 * Pages of one chapter are translated in parallel and land in the same file, so one lock covers
 * every read and write. A write goes to a temporary file that replaces the chapter file, and a
 * file that cannot be read is deleted and counts as a miss.
 *
 * A file starts with a one-line header that holds the chapter's [ChapterProgress], so
 * [progressChanges] reads each file's first line once and then follows the writes.
 */
internal class TranslationCache(
    private val directory: File,
    private val maxChapters: Int = 100,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val recent = object : LinkedHashMap<ChapterCacheId, CachedChapter>(MEMORY_CHAPTERS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ChapterCacheId, CachedChapter>?): Boolean {
            return size > MEMORY_CHAPTERS
        }
    }

    /** Null until the headers on disk are read. */
    private val index = MutableStateFlow<Map<ChapterCacheId, ChapterProgress>?>(null)

    @Synchronized
    fun get(key: TranslationCacheKey): TranslationPage? {
        return chapterLocked(key.chapter).pages[key.imageSha256]
    }

    /**
     * Stores the page and, when [position] is known, records that this page of the chapter shows
     * the image. Writes nothing when both are already stored.
     */
    @Synchronized
    fun put(key: TranslationCacheKey, page: TranslationPage, position: PagePosition? = null) {
        val id = key.chapter
        val current = chapterLocked(id)
        val updated = current.withPage(key.imageSha256, page, position)
        if (updated == current) return
        writeLocked(id, updated)
        trimLocked(keep = id)
    }

    /** Rewrites the chapter file without the page, and deletes the file when no page is left. */
    @Synchronized
    fun remove(key: TranslationCacheKey) {
        val id = key.chapter
        val chapter = chapterLocked(id)
        if (key.imageSha256 !in chapter.pages) return
        val rest = chapter.copy(pages = chapter.pages - key.imageSha256)
        if (rest.pages.isNotEmpty()) {
            writeLocked(id, rest)
            return
        }
        deleteLocked(id)
    }

    @Synchronized
    fun progress(id: ChapterCacheId): ChapterProgress? = indexLocked()[id]

    /** The progress of every chapter on disk, under every fingerprint. */
    fun progressChanges(): Flow<Map<ChapterCacheId, ChapterProgress>> {
        return index
            .onStart { synchronized(this@TranslationCache) { indexLocked() } }
            .filterNotNull()
            .flowOn(Dispatchers.IO)
    }

    @Synchronized
    fun usage(): TranslationCacheUsage {
        val files = chapterFiles()
        return TranslationCacheUsage(chapters = files.size, bytes = files.sumOf { it.length() })
    }

    @Synchronized
    fun clear() {
        recent.clear()
        directory.deleteRecursively()
        if (index.value != null) index.value = emptyMap()
    }

    /** Every lookup counts as a use, so it moves the chapter to the end of the eviction order. */
    private fun chapterLocked(id: ChapterCacheId): CachedChapter {
        val file = File(directory, fileName(id))
        val chapter = recent[id] ?: read(id, file) ?: return CachedChapter()
        recent[id] = chapter
        file.setLastModified(now())
        return chapter
    }

    private fun read(id: ChapterCacheId, file: File): CachedChapter? {
        if (!file.isFile) return null
        val chapter = try {
            file.inputStream().use { decodeChapter(GZIPInputStream(it).bufferedReader().readText()) }
        } catch (_: IOException) {
            null
        }
        if (chapter == null) deleteLocked(id)
        return chapter
    }

    private fun writeLocked(id: ChapterCacheId, chapter: CachedChapter) {
        recent[id] = chapter
        val name = fileName(id)
        val file = File(directory, name)
        val temp = File(directory, name + TEMP_SUFFIX)
        try {
            directory.mkdirs()
            val body = encodeChapter(chapter)
            temp.outputStream().use { GZIPOutputStream(it).bufferedWriter().use { writer -> writer.write(body) } }
            if (!temp.renameTo(file)) throw IOException("rename failed")
            file.setLastModified(now())
            publishLocked(id, chapter.progress)
        } catch (e: IOException) {
            temp.delete()
            logcat(LogPriority.WARN) { "Couldn't save page translations: ${e.message}" }
        }
    }

    private fun deleteLocked(id: ChapterCacheId) {
        recent.remove(id)
        File(directory, fileName(id)).delete()
        publishLocked(id, null)
    }

    private fun trimLocked(keep: ChapterCacheId) {
        // Writes hold the lock until their temporary file is renamed, so one left now is from a crash.
        directory.listFiles { file -> file.name.endsWith(TEMP_SUFFIX) }?.forEach { it.delete() }
        val files = chapterFiles()
        if (files.size <= maxChapters) return
        val kept = fileName(keep)
        files.filter { it.name != kept }
            .sortedBy { it.lastModified() }
            .take(files.size - maxChapters)
            .forEach { file ->
                val id = chapterCacheId(file.name)
                if (id != null) deleteLocked(id) else file.delete()
            }
    }

    private fun indexLocked(): Map<ChapterCacheId, ChapterProgress> {
        index.value?.let { return it }
        val scanned = chapterFiles().mapNotNull { file ->
            val id = chapterCacheId(file.name) ?: return@mapNotNull null
            readHeader(file)?.let { id to it }
        }.toMap()
        index.value = scanned
        return scanned
    }

    /** Null for a file that cannot be read, or one written before files had a header. */
    private fun readHeader(file: File): ChapterProgress? {
        return try {
            file.inputStream().use { GZIPInputStream(it).bufferedReader().readLine() }?.let(::decodeChapterHeader)
        } catch (_: IOException) {
            null
        }
    }

    /** Nothing to follow until the headers are read, and that read sees the files written before it. */
    private fun publishLocked(id: ChapterCacheId, progress: ChapterProgress?) {
        val current = index.value ?: return
        index.value = if (progress == null) current - id else current + (id to progress)
    }

    private fun chapterFiles(): List<File> {
        return directory.listFiles { file -> file.name.endsWith(CHAPTER_SUFFIX) }?.toList().orEmpty()
    }

    private fun fileName(id: ChapterCacheId): String {
        return "${id.chapterId}-${id.fingerprint}$CHAPTER_SUFFIX"
    }

    private fun chapterCacheId(fileName: String): ChapterCacheId? {
        val stem = fileName.removeSuffix(CHAPTER_SUFFIX)
        val chapterId = stem.substringBefore('-').toLongOrNull() ?: return null
        val fingerprint = stem.substringAfter('-', missingDelimiterValue = "").ifEmpty { return null }
        return ChapterCacheId(chapterId, fingerprint)
    }

    private companion object {
        const val MEMORY_CHAPTERS = 3
        const val CHAPTER_SUFFIX = ".json.gz"
        const val TEMP_SUFFIX = ".tmp"
    }
}
