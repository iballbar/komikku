package eu.kanade.tachiyomi.translation

internal enum class PageScript {
    Thai,
    Japanese,
    Korean,
    Chinese,
    Latin,
    Unknown,
}

internal fun Char.isThaiLetter(): Boolean {
    return this in '\u0E01'..'\u0E3A' || this in '\u0E40'..'\u0E4E'
}

internal fun Char.isKana(): Boolean {
    return this in '\u3040'..'\u30FF' || this in '\u31F0'..'\u31FF'
}

internal fun Char.isHangul(): Boolean {
    return this in '\uAC00'..'\uD7A3' || this in '\u1100'..'\u11FF'
}

internal fun Char.isHan(): Boolean {
    return this in '\u4E00'..'\u9FFF'
}

internal fun Char.isLatinLetter(): Boolean {
    return this in 'A'..'Z' || this in 'a'..'z'
}

internal fun dominantScript(text: String): PageScript {
    var thai = 0
    var kana = 0
    var hangul = 0
    var han = 0
    var latin = 0
    for (ch in text) {
        when {
            ch.isThaiLetter() -> thai++
            ch.isKana() -> kana++
            ch.isHangul() -> hangul++
            ch.isHan() -> han++
            ch.isLatinLetter() -> latin++
        }
    }
    // Kana marks the line as Japanese even when most of the characters are kanji.
    if (kana > 0 && kana + han >= thai && kana + han >= hangul && kana + han >= latin) {
        return PageScript.Japanese
    }
    val ranked = listOf(
        PageScript.Thai to thai,
        PageScript.Korean to hangul,
        PageScript.Chinese to han,
        PageScript.Latin to latin,
    )
    val best = ranked.maxBy { it.second }
    return if (best.second == 0) PageScript.Unknown else best.first
}

internal fun targetScript(language: String): PageScript? {
    return when (language.trim().lowercase()) {
        "thai", "th", "tha", "ไทย" -> PageScript.Thai
        "japanese", "ja", "jp", "日本語" -> PageScript.Japanese
        "korean", "ko", "kr", "한국어" -> PageScript.Korean
        "chinese", "zh", "cn", "中文", "simplified chinese", "traditional chinese" -> PageScript.Chinese
        "english", "en" -> PageScript.Latin
        else -> null
    }
}

/**
 * True when this bubble still needs the model. A bubble already written in the target language
 * is shown as-is, which is the useful case for a Thai page when the target is Thai.
 */
// KMK -->
internal fun needsTranslation(text: String, targetLanguage: String, readEnglish: Boolean = false): Boolean {
    val source = dominantScript(text)
    if (source == PageScript.Unknown) return true
    if (readEnglish && source == PageScript.Latin) return false
    return source != targetScript(targetLanguage)
}

internal fun speechLocale(script: PageScript): java.util.Locale = when (script) {
    PageScript.Latin -> java.util.Locale.forLanguageTag("en-US")
    PageScript.Japanese -> java.util.Locale.forLanguageTag("ja-JP")
    PageScript.Korean -> java.util.Locale.forLanguageTag("ko-KR")
    PageScript.Chinese -> java.util.Locale.forLanguageTag("zh-CN")
    else -> java.util.Locale.forLanguageTag("th-TH")
}
// KMK <--
