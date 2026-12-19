package eu.kanade.tachiyomi.translation

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import kotlin.math.max
import kotlin.math.min

internal data class TranslationOverlayState(
    val regions: List<TranslationRegion> = emptyList(),
    val badge: Badge = Badge.Hidden,
    val onRetry: (() -> Unit)? = null,
) {
    enum class Badge { Hidden, Loading, Error }

    companion object {
        val Hidden = TranslationOverlayState()
    }
}

internal fun PageTranslationState.toOverlay(
    showText: Boolean,
    enabled: Boolean,
    onRetry: () -> Unit,
): TranslationOverlayState {
    if (!enabled) return TranslationOverlayState.Hidden
    val badge = when (this) {
        is PageTranslationState.Loading -> TranslationOverlayState.Badge.Loading
        PageTranslationState.Failed -> TranslationOverlayState.Badge.Error
        else -> TranslationOverlayState.Badge.Hidden
    }
    val regions = when {
        !showText -> emptyList()
        this is PageTranslationState.Ready -> page.regions
        this is PageTranslationState.Loading -> previous?.regions.orEmpty()
        else -> emptyList()
    }
    // KMK -->
    val translated = regions.filterNot { it.original }
    if (translated.isEmpty() && badge == TranslationOverlayState.Badge.Hidden) {
        return TranslationOverlayState.Hidden
    }
    return TranslationOverlayState(translated, badge, onRetry)
    // KMK <--
}

/**
 * Draws translated bubbles in the image's coordinate space and a small loading or error badge.
 * Touches pass through to the page, except a tap on the error badge, so paging and auto scroll
 * keep working.
 */
internal class TranslationOverlayView(context: Context) : View(context) {
    var imageView: SubsamplingScaleImageView? = null

    private var state = TranslationOverlayState.Hidden
    private val density = resources.displayMetrics.density
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2FFFFFF.toInt() }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = 0x33000000
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        typeface = android.graphics.Typeface.SANS_SERIF
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC1A1A1A.toInt() }
    private val badgeStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.WHITE
    }
    private val badgeRect = RectF()
    private var sweep = 0f

    init {
        isClickable = false
        isFocusable = false
        setWillNotDraw(false)
    }

    fun render(next: TranslationOverlayState) {
        state = next
        visibility = if (next.regions.isEmpty() && next.badge == TranslationOverlayState.Badge.Hidden) GONE else VISIBLE
        imageView = imageView
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val image = imageView
        if (image != null && image.isReady && state.regions.isNotEmpty() && image.sWidth > 0 && image.sHeight > 0) {
            val offsetX = image.left - left
            val offsetY = image.top - top
            for (region in state.regions) {
                val leftPx = region.x * image.sWidth
                val topPx = region.y * image.sHeight
                val rightPx = (region.x + region.width) * image.sWidth
                val bottomPx = (region.y + region.height) * image.sHeight
                val topLeft = image.sourceToViewCoord(leftPx, topPx) ?: continue
                val bottomRight = image.sourceToViewCoord(rightPx, bottomPx) ?: continue
                val rect = RectF(
                    topLeft.x + offsetX,
                    topLeft.y + offsetY,
                    bottomRight.x + offsetX,
                    bottomRight.y + offsetY,
                )
                if (rect.width() < 4f || rect.height() < 4f) continue
                drawBubble(canvas, rect, region.text)
            }
        }
        if (state.badge != TranslationOverlayState.Badge.Hidden) drawBadge(canvas)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (state.badge != TranslationOverlayState.Badge.Error || !badgeRect.contains(event.x, event.y)) {
            return false
        }
        if (event.action == MotionEvent.ACTION_UP) state.onRetry?.invoke()
        return true
    }

    private fun drawBubble(canvas: Canvas, raw: RectF, text: String) {
        val pad = 3f * density
        val rect = RectF(raw)
        rect.inset(-rect.width() * 0.04f, -rect.height() * 0.06f)
        rect.left = rect.left.coerceAtLeast(0f)
        rect.top = rect.top.coerceAtLeast(0f)
        rect.right = rect.right.coerceAtMost(width.toFloat())
        rect.bottom = rect.bottom.coerceAtMost(height.toFloat())
        if (rect.width() <= pad * 2 || rect.height() <= pad * 2) return
        val radius = 4f * density
        canvas.drawRoundRect(rect, radius, radius, boxPaint)
        canvas.drawRoundRect(rect, radius, radius, strokePaint)
        val innerWidth = max(1, (rect.width() - pad * 2).toInt())
        var size = min(rect.height() * 0.42f, 16f * density).coerceAtLeast(9f * density)
        var layout = makeLayout(text, innerWidth, size)
        while (layout.height > rect.height() - pad * 2 && size > 8f * density) {
            size -= density
            layout = makeLayout(text, innerWidth, size)
        }
        canvas.save()
        canvas.clipRect(rect)
        canvas.translate(rect.left + pad, rect.top + max(pad, (rect.height() - layout.height) / 2f))
        layout.draw(canvas)
        canvas.restore()
    }

    private fun makeLayout(text: String, width: Int, size: Float): StaticLayout {
        textPaint.textSize = size
        return StaticLayout.Builder.obtain(text, 0, text.length, textPaint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .setMaxLines(8)
            .build()
    }

    private fun drawBadge(canvas: Canvas) {
        val size = 22f * density
        val margin = 8f * density
        val isRtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val leftEdge = if (isRtl) margin else width - margin - size
        badgeRect.set(leftEdge, margin, leftEdge + size, margin + size)
        canvas.drawOval(badgeRect, badgePaint)
        val cx = badgeRect.centerX()
        val cy = badgeRect.centerY()
        val radius = size * 0.28f
        if (state.badge == TranslationOverlayState.Badge.Loading) {
            canvas.drawArc(
                cx - radius,
                cy - radius,
                cx + radius,
                cy + radius,
                sweep,
                270f,
                false,
                badgeStroke,
            )
            sweep = (sweep + 8f) % 360f
            postInvalidateOnAnimation()
        } else {
            badgeStroke.strokeWidth = 2.2f * density
            canvas.drawLine(cx, cy - radius, cx, cy + radius * 0.15f, badgeStroke)
            canvas.drawCircle(cx, cy + radius * 0.72f, density, badgeStroke)
        }
    }
}
