package eu.kanade.tachiyomi.translation

private const val MIN_CONFIDENCE = 0.35f
private const val MIN_BOX_PX = 2f

internal fun cleanOcrText(raw: String): String {
    return raw
        .replace("\uFEFF", "")
        .replace(Regex("[\\u200B-\\u200D]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
}

/**
 * Groups nearby OCR lines into speech-bubble clusters.
 * This is the userscript's `clusterLines`: a line joins the nearest cluster above it when the
 * vertical gap is about one line and the boxes overlap horizontally.
 */
internal fun clusterLines(lines: List<TextLine>): List<TextLine> {
    val sorted = lines.sortedWith(compareBy({ it.y0 }, { it.x0 }))
    val clusters = mutableListOf<Cluster>()
    for (line in sorted) {
        val height = maxOf(8f, line.y1 - line.y0)
        var best: Cluster? = null
        var bestOverlap = 0f
        var bestGap = Float.POSITIVE_INFINITY
        for (cluster in clusters) {
            val gap = line.y0 - cluster.y1
            if (gap < -height * 0.6f || gap > height * 1.3f) continue
            val overlap = minOf(cluster.x1, line.x1) - maxOf(cluster.x0, line.x0)
            val minWidth = minOf(cluster.x1 - cluster.x0, line.x1 - line.x0).takeIf { it > 0f } ?: 1f
            if (overlap / minWidth <= 0.25f) continue
            // The cluster added last is often a side bubble. Prefer the one this line actually covers.
            val closer = overlap > bestOverlap + 0.5f || (overlap >= bestOverlap - 0.5f && gap < bestGap)
            if (best == null || closer) {
                best = cluster
                bestOverlap = overlap
                bestGap = gap
            }
        }
        if (best != null) {
            best.texts += line.text
            best.confidences += line.confidence
            best.x0 = minOf(best.x0, line.x0)
            best.x1 = maxOf(best.x1, line.x1)
            best.y0 = minOf(best.y0, line.y0)
            best.y1 = maxOf(best.y1, line.y1)
        } else {
            clusters += Cluster(
                texts = mutableListOf(line.text),
                confidences = mutableListOf(line.confidence),
                x0 = line.x0,
                y0 = line.y0,
                x1 = line.x1,
                y1 = line.y1,
            )
        }
    }
    return clusters.map { cluster ->
        TextLine(
            text = cluster.texts.joinToString(" ").replace(Regex("\\s+"), " ").trim(),
            confidence = cluster.confidences.average().toFloat(),
            x0 = cluster.x0,
            y0 = cluster.y0,
            x1 = cluster.x1,
            y1 = cluster.y1,
        )
    }
}

/**
 * Maps each slice's pixel boxes back onto the full page, drops the overlap each slice does not own,
 * and groups the remaining lines into bubbles. Returns null when nothing readable was found, so the
 * caller can fall back to the vision model (the Thai OCR server often misses Japanese, Korean, and Chinese).
 */
internal fun layoutRecognizedPage(
    pageWidth: Int,
    pageHeight: Int,
    slices: List<PageGeometry.Slice>,
    recognitions: List<SliceRecognition>,
): List<TranslationRegion>? {
    if (pageWidth <= 0 || pageHeight <= 0) return null
    val kept = mutableListOf<TextLine>()
    for (recognition in recognitions) {
        val scale = recognition.scale.takeIf { it > 0f } ?: 1f
        val index = recognition.slice.index
        for (line in recognition.lines) {
            val text = cleanOcrText(line.text)
            if (text.isEmpty() || line.confidence < MIN_CONFIDENCE) continue
            if (!isReadableOcrText(text)) continue
            val x0 = line.x0 / scale
            val x1 = line.x1 / scale
            val y0 = recognition.slice.y0 + line.y0 / scale
            val y1 = recognition.slice.y0 + line.y1 / scale
            if (x1 - x0 < MIN_BOX_PX || y1 - y0 < MIN_BOX_PX) continue
            val centerY = (y0 + y1) / 2f
            if (!PageGeometry.owns(slices, index, centerY)) continue
            kept += TextLine(text, line.confidence, x0, y0, x1, y1)
        }
    }
    if (kept.isEmpty()) return null
    return clusterLines(kept).mapNotNull { bubble ->
        val x = (bubble.x0 / pageWidth).coerceIn(0f, 1f)
        val y = (bubble.y0 / pageHeight).coerceIn(0f, 1f)
        val right = (bubble.x1 / pageWidth).coerceIn(0f, 1f)
        val bottom = (bubble.y1 / pageHeight).coerceIn(0f, 1f)
        val width = right - x
        val height = bottom - y
        if (bubble.text.isBlank() || width < 0.005f || height < 0.005f) {
            null
        } else {
            TranslationRegion(bubble.text, x, y, width, height)
        }
    }.ifEmpty { null }
}

/** Places vision-model boxes, which are fractions of one slice, onto the full page. */
internal fun placeSliceRegions(
    pageWidth: Int,
    pageHeight: Int,
    slice: PageGeometry.Slice,
    slices: List<PageGeometry.Slice>,
    regions: List<TranslationRegion>,
): List<TranslationRegion> {
    if (pageWidth <= 0 || pageHeight <= 0 || slice.height <= 0) return emptyList()
    val sliceHeight = slice.height.toFloat()
    return regions.mapNotNull { region ->
        val text = region.text.trim()
        if (text.isEmpty()) return@mapNotNull null
        val y0 = slice.y0 + region.y * sliceHeight
        val y1 = slice.y0 + (region.y + region.height) * sliceHeight
        val center = (y0 + y1) / 2f
        if (!PageGeometry.owns(slices, slice.index, center)) return@mapNotNull null
        val x = region.x.coerceIn(0f, 1f)
        val width = region.width.coerceIn(0f, 1f - x)
        val y = (y0 / pageHeight).coerceIn(0f, 1f)
        val height = ((y1 - y0) / pageHeight).coerceIn(0f, 1f - y)
        if (width < 0.005f || height < 0.005f) null else region.copy(text = text, x = x, y = y, width = width, height = height)
    }
}

internal fun isReadableOcrText(text: String): Boolean {
    return text.any { it.isThaiLetter() || it.isKana() || it.isHangul() || it.isHan() || it.isLatinLetter() }
}

private class Cluster(
    val texts: MutableList<String>,
    val confidences: MutableList<Float>,
    var x0: Float,
    var y0: Float,
    var x1: Float,
    var y1: Float,
)
