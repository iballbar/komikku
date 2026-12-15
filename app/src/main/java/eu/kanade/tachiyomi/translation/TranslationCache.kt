package eu.kanade.tachiyomi.translation

import java.io.File

internal class TranslationCache(
    private val directory: File,
    private val memoryEntries: Int = 48,
    private val maxFiles: Int = 400,
) {
    private val memory = object : LinkedHashMap<String, TranslationPage>(memoryEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TranslationPage>?): Boolean {
            return size > memoryEntries
        }
    }

    @Synchronized
    fun get(key: String): TranslationPage? {
        if (!isSafeKey(key)) return null
        memory[key]?.let { return it }
        val file = File(directory, key)
        if (!file.isFile) return null
        val page = decodePage(runCatching { file.readText() }.getOrNull().orEmpty())
        if (page == null) {
            file.delete()
            return null
        }
        memory[key] = page
        return page
    }

    @Synchronized
    fun put(key: String, page: TranslationPage) {
        if (!isSafeKey(key)) return
        memory[key] = page
        if (!directory.exists() && !directory.mkdirs()) return
        File(directory, key).writeText(encodePage(page))
        trimLocked()
    }

    private fun trimLocked() {
        val files = directory.listFiles()?.filter { it.isFile }.orEmpty()
        if (files.size <= maxFiles) return
        files.sortedBy { it.lastModified() }
            .take(files.size - maxFiles)
            .forEach { file ->
                memory.remove(file.name)
                file.delete()
            }
    }

    private fun isSafeKey(key: String): Boolean = KEY.matches(key)

    private companion object {
        val KEY = Regex("[0-9a-f]{32,64}")
    }
}
