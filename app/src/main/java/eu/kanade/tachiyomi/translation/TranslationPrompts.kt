package eu.kanade.tachiyomi.translation

internal fun visionSystemPrompt(): String = "You translate manga. Reply with JSON only."

internal fun visionUserPrompt(
    language: String,
    customPrompt: String,
    slice: PageGeometry.Slice,
    pageHeight: Int,
): String {
    val where = if (slice.y0 == 0 && slice.y1 == pageHeight) {
        "This is the full page."
    } else {
        "This image is one vertical slice of a taller page, from y=${slice.y0} to y=${slice.y1} of $pageHeight pixels. " +
            "Coordinates are fractions of this slice."
    }
    return buildString {
        append("Translate this manga image into ")
        append(language.ifBlank { "Thai" })
        append(". Read the whole image and translate every speech bubble, caption, and meaningful sound effect. ")
        append("Group all of the text that belongs to one bubble into one region. ")
        append("Skip watermarks and page numbers unless they are part of the story. ")
        append("If the text is already in ")
        append(language.ifBlank { "Thai" })
        append(", copy it. ")
        append(where)
        append("\n\nReturn JSON only:\n")
        append("""{"regions":[{"text":"...","x":0.0,"y":0.0,"width":0.0,"height":0.0}]}""")
        append("\n\nx, y, width, and height are fractions of this image from the top-left, between 0 and 1. ")
        append("The box should cover the bubble. If there is no text, return {\"regions\":[]}.")
        appendExtra(customPrompt)
    }
}

internal fun ocrSystemPrompt(): String = "You translate manga speech bubbles. Reply with JSON only."

internal fun ocrUserPrompt(
    language: String,
    customPrompt: String,
    lines: List<Pair<Int, String>>,
): String {
    return buildString {
        append("The lines below were read from one manga page, one speech bubble each, from top to bottom. ")
        append("Translate each bubble into ")
        append(language.ifBlank { "Thai" })
        append(". Use the attached images only as context so the dialogue reads naturally. ")
        append("Do not merge, drop, or renumber bubbles. ")
        append("If a bubble is already in ")
        append(language.ifBlank { "Thai" })
        append(", copy it.\n\nReturn JSON only:\n")
        append("""{"translations":[{"index":0,"text":"..."}]}""")
        append("\n\nBubbles:\n")
        lines.forEach { (index, text) ->
            append(index)
            append(". ")
            append(text.replace("\n", " "))
            append('\n')
        }
        appendExtra(customPrompt)
    }
}

private fun StringBuilder.appendExtra(customPrompt: String) {
    if (customPrompt.isBlank()) return
    append("\n\nExtra instructions:\n")
    append(customPrompt.trim())
}
