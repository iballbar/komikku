package eu.kanade.tachiyomi.translation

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
)

internal data class TranslationCacheUsage(val chapters: Int, val bytes: Long)

/** A chapter's translated pages by image hash. */
private typealias ChapterPages = Map<String, TranslationPage>

/**
 * Translated pages on disk. Each chapter and settings fingerprint gets one gzip file that holds
 * all of its translated pages, so a chapter takes one filesystem block instead of one per page.
 * The [maxChapters] most recently used files are kept, ordered by their modification time.
 *
 * Pages of one chapter are translated in parallel and land in the same file, so one lock covers
 * every read and write. A write goes to a temporary file that replaces the chapter file, and a
 * file that cannot be read is deleted and counts as a miss.
 */
internal class TranslationCache(
    private val directory: File,
    private val maxChapters: Int = 100,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val recent = object : LinkedHashMap<String, ChapterPages>(MEMORY_CHAPTERS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ChapterPages>?): Boolean {
            return size > MEMORY_CHAPTERS
        }
    }

    @Synchronized
    fun get(key: TranslationCacheKey): TranslationPage? {
        return chapterLocked(fileName(key))[key.imageSha256]
    }

    @Synchronized
    fun put(key: TranslationCacheKey, page: TranslationPage) {
        val name = fileName(key)
        writeLocked(name, chapterLocked(name) + (key.imageSha256 to page))
        trimLocked(keep = name)
    }

    /** Rewrites the chapter file without the page, and deletes the file when no page is left. */
    @Synchronized
    fun remove(key: TranslationCacheKey) {
        val name = fileName(key)
        val pages = chapterLocked(name)
        if (key.imageSha256 !in pages) return
        val rest = pages - key.imageSha256
        if (rest.isNotEmpty()) {
            writeLocked(name, rest)
            return
        }
        recent.remove(name)
        File(directory, name).delete()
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
    }

    /** Every lookup counts as a use, so it moves the chapter to the end of the eviction order. */
    private fun chapterLocked(name: String): ChapterPages {
        val file = File(directory, name)
        val pages = recent[name] ?: read(file) ?: return emptyMap()
        recent[name] = pages
        file.setLastModified(now())
        return pages
    }

    private fun read(file: File): ChapterPages? {
        if (!file.isFile) return null
        val pages = try {
            file.inputStream().use { decodeChapter(GZIPInputStream(it).bufferedReader().readText()) }
        } catch (_: IOException) {
            null
        }
        if (pages == null) file.delete()
        return pages
    }

    private fun writeLocked(name: String, pages: ChapterPages) {
        recent[name] = pages
        val file = File(directory, name)
        val temp = File(directory, name + TEMP_SUFFIX)
        try {
            directory.mkdirs()
            val body = encodeChapter(pages)
            temp.outputStream().use { GZIPOutputStream(it).bufferedWriter().use { writer -> writer.write(body) } }
            if (!temp.renameTo(file)) throw IOException("rename failed")
            file.setLastModified(now())
        } catch (e: IOException) {
            temp.delete()
            logcat(LogPriority.WARN) { "Couldn't save page translations: ${e.message}" }
        }
    }

    private fun trimLocked(keep: String) {
        // Writes hold the lock until their temporary file is renamed, so one left now is from a crash.
        directory.listFiles { file -> file.name.endsWith(TEMP_SUFFIX) }?.forEach { it.delete() }
        val files = chapterFiles()
        if (files.size <= maxChapters) return
        files.filter { it.name != keep }
            .sortedBy { it.lastModified() }
            .take(files.size - maxChapters)
            .forEach { file ->
                recent.remove(file.name)
                file.delete()
            }
    }

    private fun chapterFiles(): List<File> {
        return directory.listFiles { file -> file.name.endsWith(CHAPTER_SUFFIX) }?.toList().orEmpty()
    }

    private fun fileName(key: TranslationCacheKey): String {
        return "${key.chapterId}-${key.fingerprint}$CHAPTER_SUFFIX"
    }

    private companion object {
        const val MEMORY_CHAPTERS = 3
        const val CHAPTER_SUFFIX = ".json.gz"
        const val TEMP_SUFFIX = ".tmp"
    }
}
