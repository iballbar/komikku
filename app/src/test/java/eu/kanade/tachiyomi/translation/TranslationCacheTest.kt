package eu.kanade.tachiyomi.translation

import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.random.Random

class TranslationCacheTest {
    @TempDir
    lateinit var dir: File

    private var clock = 1_700_000_000_000L

    @Test
    fun `pages of a chapter share one gzip file that survives a restart`() {
        val cache = openCache()
        cache.put(key(chapterId = 1, image = "a"), PAGE_A)
        cache.put(key(chapterId = 1, image = "b"), PAGE_B)

        val file = dir.listFiles()!!.single()
        val stored = GZIPInputStream(file.inputStream()).bufferedReader().use { it.readText() }
        decodeChapter(stored)!!.pages.values.toSet() shouldBe setOf(PAGE_A, PAGE_B)

        val restarted = openCache()
        restarted.get(key(chapterId = 1, image = "a")) shouldBe PAGE_A
        restarted.get(key(chapterId = 1, image = "b")) shouldBe PAGE_B
        restarted.get(key(chapterId = 2, image = "a")) shouldBe null
        restarted.get(key(chapterId = 1, image = "a", language = "English")) shouldBe null
    }

    // KMK -->
    @Test
    fun `original regions survive cache and old entries default to translated`() {
        val original = PAGE_A.copy(regions = PAGE_A.regions.map { it.copy(original = true) })
        val chapter = CachedChapter(pages = mapOf("page" to original))
        val encoded = encodeChapter(chapter)
        decodeChapter(encoded) shouldBe chapter
        decodeChapter(encoded.replace("\"original\":true,", ""))!!.pages["page"] shouldBe PAGE_A
    }

    @Test
    fun `cached page validity follows source and English preference`() {
        val region = PAGE_A.regions.first()
        fun page(source: PageScript?, original: Boolean) =
            PAGE_A.copy(regions = listOf(region.copy(source = source, original = original)))
        cachedPageValid(page(PageScript.Thai, true), false) shouldBe true
        cachedPageValid(page(PageScript.Thai, true), true) shouldBe true
        cachedPageValid(page(PageScript.Latin, true), false) shouldBe false
        cachedPageValid(page(PageScript.Latin, true), true) shouldBe true
        cachedPageValid(page(PageScript.Latin, false), false) shouldBe true
        cachedPageValid(page(PageScript.Latin, false), true) shouldBe false
        cachedPageValid(page(null, false), false) shouldBe true
        cachedPageValid(page(null, false), true) shouldBe false
    }

    @Test
    fun `vision pages remain valid with either English setting`() {
        val page = PAGE_A.copy(regions = PAGE_A.regions.map { it.copy(source = PageScript.Unknown) })
        cachedPageValid(page, false) shouldBe true
        cachedPageValid(page, true) shouldBe true
    }

    @Test
    fun `source script survives cache and unknown source is ignored`() {
        val page = PAGE_A.copy(regions = PAGE_A.regions.map { it.copy(source = PageScript.Latin) })
        val encoded = encodeChapter(CachedChapter(pages = mapOf("page" to page)))
        decodeChapter(encoded)!!.pages["page"] shouldBe page
        decodeChapter(encoded.replace("\"source\":\"Latin\"", "\"source\":\"future\""))!!
            .pages["page"] shouldBe PAGE_A
    }
    // KMK <--

    @Test
    fun `the least recently used chapter goes once a hundred are kept`() {
        val cache = openCache()
        (1L..100L).forEach { cache.put(key(chapterId = it, image = "a"), PAGE_A) }
        // Reading chapter 1 again leaves chapter 2 as the least recently used.
        cache.get(key(chapterId = 1, image = "a")) shouldBe PAGE_A
        cache.put(key(chapterId = 101, image = "a"), PAGE_A)

        val restarted = openCache()
        restarted.usage().chapters shouldBe 100
        restarted.get(key(chapterId = 2, image = "a")) shouldBe null
        restarted.get(key(chapterId = 1, image = "a")) shouldBe PAGE_A
        restarted.get(key(chapterId = 3, image = "a")) shouldBe PAGE_A
        restarted.get(key(chapterId = 101, image = "a")) shouldBe PAGE_A
    }

    @Test
    fun `a chapter file that cannot be read is a miss and is deleted`() {
        openCache().put(key(chapterId = 1, image = "a"), PAGE_A)
        val file = dir.listFiles()!!.single()
        val valid = file.readBytes()

        file.writeText("not gzip")
        openCache().get(key(chapterId = 1, image = "a")) shouldBe null
        file.exists() shouldBe false

        file.writeBytes(valid.copyOf(valid.size / 2))
        openCache().get(key(chapterId = 1, image = "a")) shouldBe null
        file.exists() shouldBe false

        openCache().put(key(chapterId = 1, image = "b"), PAGE_B)
        openCache().get(key(chapterId = 1, image = "b")) shouldBe PAGE_B
    }

    @Test
    fun `removing a page keeps the rest of its chapter and the last one deletes the file`() {
        val cache = openCache()
        cache.put(key(chapterId = 1, image = "a"), PAGE_A)
        cache.put(key(chapterId = 1, image = "b"), PAGE_B)

        cache.remove(key(chapterId = 1, image = "a"))
        val restarted = openCache()
        restarted.get(key(chapterId = 1, image = "a")) shouldBe null
        restarted.get(key(chapterId = 1, image = "b")) shouldBe PAGE_B

        restarted.remove(key(chapterId = 1, image = "b"))
        restarted.get(key(chapterId = 1, image = "b")) shouldBe null
        dir.listFiles()!!.size shouldBe 0
    }

    @Test
    fun `pages translated in parallel all land in the chapter file`() {
        val cache = openCache()
        val images = (1..40).map { "page-$it" }
        runBlocking(Dispatchers.IO) {
            images.forEach { image -> launch { cache.put(key(chapterId = 1, image = image), PAGE_A) } }
        }

        val restarted = openCache()
        images.forEach { image -> restarted.get(key(chapterId = 1, image = image)) shouldBe PAGE_A }
        dir.listFiles()!!.size shouldBe 1
    }

    @Test
    fun `clearing deletes every chapter`() {
        val cache = openCache()
        cache.put(key(chapterId = 1, image = "a"), PAGE_A)
        cache.put(key(chapterId = 2, image = "a"), PAGE_A)
        cache.usage().chapters shouldBe 2
        cache.usage().bytes shouldBeGreaterThan 0L

        cache.clear()
        cache.usage() shouldBe TranslationCacheUsage(chapters = 0, bytes = 0)
        cache.get(key(chapterId = 1, image = "a")) shouldBe null
        openCache().get(key(chapterId = 2, image = "a")) shouldBe null
    }

    /** The sizes are in the test names, so the CI log shows them. */
    @TestFactory
    fun `a fifty page chapter of thai text measured as json and as gzip`(): List<DynamicTest> {
        // Words repeat like real dialogue. Random letters do not, so they bound the size from above.
        val sources = listOf<Pair<String, (Random) -> String>>(
            "word list" to ::dialogue,
            "random letters" to ::letters,
        )
        return sources.mapIndexed { index, (name, text) ->
            val random = Random(42)
            val pages = (1..50).associate { page -> sha256Hex("$name $page") to thaiPage(random, text) }
            val cache = TranslationCache(File(dir, "measure-$index"))
            pages.forEach { (image, page) -> cache.put(TranslationCacheKey(1L, FINGERPRINT, image), page) }

            val json = encodeChapter(CachedChapter(pages)).toByteArray().size.toLong()
            val gzip = cache.usage().bytes
            dynamicTest("$name: json $json B, gzip $gzip B, 100 chapters ${gzip * 100 / 1024} KiB") {
                gzip shouldBeLessThan json
            }
        }
    }

    private fun openCache(): TranslationCache {
        return TranslationCache(dir, now = { clock.also { clock += 1_000 } })
    }

    private fun key(chapterId: Long, image: String, language: String = "Thai"): TranslationCacheKey {
        val fingerprint = configFingerprint(model = "gpt-4o", language = language, prompt = "", ocrBase = "")
        return TranslationCacheKey(chapterId, fingerprint, sha256Hex(image))
    }

    private fun thaiPage(random: Random, text: (Random) -> String): TranslationPage {
        val regions = List(8) {
            TranslationRegion(
                text = text(random),
                x = random.nextFloat() * 0.7f,
                y = random.nextFloat() * 0.9f,
                width = 0.1f + random.nextFloat() * 0.2f,
                height = 0.03f + random.nextFloat() * 0.07f,
            )
        }
        return TranslationPage(width = 1080, height = 1528, regions = regions)
    }

    private fun dialogue(random: Random): String {
        return buildString {
            while (length < 40) append(THAI_WORDS[random.nextInt(THAI_WORDS.size)])
        }.take(40)
    }

    private fun letters(random: Random): String {
        return CharArray(40) { THAI_LETTERS[random.nextInt(THAI_LETTERS.length)] }.concatToString()
    }

    private companion object {
        val FINGERPRINT = configFingerprint(model = "gpt-4o", language = "Thai", prompt = "", ocrBase = "")
        val PAGE_A = TranslationPage(1000, 1400, listOf(TranslationRegion("สวัสดี", 0.1f, 0.2f, 0.3f, 0.05f)))
        val PAGE_B = TranslationPage(1000, 1400, listOf(TranslationRegion("ลาก่อน", 0.4f, 0.6f, 0.2f, 0.05f)))

        /** Common words in manga dialogue, plus a space between phrases. */
        val THAI_WORDS = listOf(
            "ฉัน เธอ นาย เรา พวกเขา ไม่ ได้ อะไร ทำไม ที่ไหน จะ ต้อง ไป มา แล้ว",
            "นะ ครับ ค่ะ ที่นี่ ตอนนี้ เดี๋ยว ก่อน อย่า หยุด ช่วย ด้วย รู้ เข้าใจ จริง เหรอ",
            "ใคร เป็น คน นั้น นี้ กับ แต่ ถ้า ว่า มี อยู่ ให้ กัน เลย สิ",
            "หรอก อีก ครั้ง พี่ น้อง ขอบคุณ ขอโทษ ระวัง เร็ว ตาย สู้ หนี บ้า เพื่อน",
        ).flatMap { it.split(' ') } + " "
        const val THAI_LETTERS = "กขคฆงจฉชซญดตถทธนบปผพฟภมยรลวศษสหอฮะาำิีึืุูเแโใไ่้๊๋ั็์"
    }
}
