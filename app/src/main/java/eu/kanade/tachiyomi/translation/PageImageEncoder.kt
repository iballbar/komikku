package eu.kanade.tachiyomi.translation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import okio.Buffer
import tachiyomi.core.common.util.system.ImageUtil
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

internal class PageImageEncoder {
    fun isAnimated(bytes: ByteArray): Boolean = ImageUtil.isAnimatedAndSupported(Buffer().write(bytes))

    fun encode(bytes: ByteArray): EncodedPage {
        val sha = sha256Hex(bytes)
        val regionDecoder = decoder(bytes)
        if (regionDecoder != null) {
            try {
                return encode(regionDecoder, sha)
            } finally {
                regionDecoder.recycle()
            }
        }
        return encodeFallback(bytes, sha)
    }

    private fun encode(decoder: BitmapRegionDecoder, sha: String): EncodedPage {
        val width = decoder.width
        val height = decoder.height
        if (width <= 0 || height <= 0) throw TranslationFailure("Couldn't read the page image")
        val slices = PageGeometry.buildSlices(height)
        val encoded = slices.map { slice -> encodeSlice(decoder, width, slice) }
        return EncodedPage(sha, width, height, encoded)
    }

    private fun encodeSlice(decoder: BitmapRegionDecoder, pageWidth: Int, slice: PageGeometry.Slice): EncodedSlice {
        val scale = PageGeometry.sliceScale(pageWidth, slice.height)
        val outW = max(1, (pageWidth * scale).roundToInt())
        val outH = max(1, (slice.height * scale).roundToInt())
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inSampleSize = sampleSize(pageWidth, slice.height, outW, outH)
        }
        val decoded = decoder.decodeRegion(Rect(0, slice.y0, pageWidth, slice.y1), options)
            ?: throw TranslationFailure("Couldn't read a page slice")
        val jpeg = toJpeg(decoded, outW, outH)
        return EncodedSlice(jpeg, slice, scale, outW, outH)
    }

    private fun encodeFallback(bytes: ByteArray, sha: String): EncodedPage {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) throw TranslationFailure("Couldn't read the page image")
        val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw TranslationFailure("Couldn't read the page image")
        try {
            val slices = PageGeometry.buildSlices(height)
            val encoded = slices.map { slice ->
                val scale = PageGeometry.sliceScale(width, slice.height)
                val outW = max(1, (width * scale).roundToInt())
                val outH = max(1, (slice.height * scale).roundToInt())
                val cropped = Bitmap.createBitmap(full, 0, slice.y0, width, slice.height)
                val jpeg = toJpeg(cropped, outW, outH)
                if (cropped !== full) cropped.recycle()
                EncodedSlice(jpeg, slice, scale, outW, outH)
            }
            return EncodedPage(sha, width, height, encoded)
        } finally {
            full.recycle()
        }
    }

    private fun toJpeg(decoded: Bitmap, outW: Int, outH: Int): ByteArray {
        val scaled = if (decoded.width == outW && decoded.height == outH) {
            decoded
        } else {
            Bitmap.createScaledBitmap(decoded, outW, outH, true).also { created ->
                if (created !== decoded) decoded.recycle()
            }
        }
        val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(scaled, 0f, 0f, null)
        if (scaled !== output) scaled.recycle()
        return ByteArrayOutputStream().use { stream ->
            if (!output.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)) {
                output.recycle()
                throw TranslationFailure("Couldn't encode the page")
            }
            output.recycle()
            stream.toByteArray()
        }
    }

    private fun sampleSize(srcW: Int, srcH: Int, outW: Int, outH: Int): Int {
        var sample = 1
        while (srcW / (sample * 2) >= outW && srcH / (sample * 2) >= outH && sample < 32) {
            sample *= 2
        }
        return sample
    }

    @Suppress("DEPRECATION")
    private fun decoder(bytes: ByteArray): BitmapRegionDecoder? {
        return try {
            BitmapRegionDecoder.newInstance(ByteArrayInputStream(bytes), false)
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        const val JPEG_QUALITY = 90
    }
}
