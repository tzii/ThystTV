package com.github.andreyasadchy.xtra.ui.danmaku

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.DisplayMetrics
import android.util.TypedValue
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Measures and rasterizes [DanmakuMessage] lines with a crisp dark outline halo for legibility
 * over arbitrary video backgrounds.
 *
 * Pre-rendering each active comment once into a tightly-sized [Bitmap] (bounded by
 * [DanmakuCommentBitmapBudget]) allows [DanmakuOverlayView.onDraw] to render scrolling lines
 * with a single GPU-accelerated `drawBitmap` call per comment and zero per-frame text shaping.
 */
internal class DanmakuRasterizer(
    private val displayMetrics: DisplayMetrics,
) {
    private val density: Float get() = displayMetrics.density
    data class Metrics(
        val textSizePx: Float,
        val strokeWidthPx: Float,
        val emoteHeightPx: Int,
        val emoteSpacingPx: Float,
        val paddingPx: Float,
        val lineHeightPx: Float,
        val laneHeightPx: Float,
        val baselineOffsetPx: Float,
    )

    data class MeasuredComment(
        val widthPx: Float,
        val heightPx: Float,
    )

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.DEFAULT_BOLD
        style = Paint.Style.FILL
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = OUTLINE_COLOR
        typeface = Typeface.DEFAULT_BOLD
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private val emotePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val emoteDstRect = RectF()

    var metrics: Metrics = computeMetrics(DanmakuTextSize.MEDIUM, viewportHeightPx = 1080, shortScreenSidePx = 1080)
        private set

    fun updateStyle(textSize: DanmakuTextSize, viewportHeightPx: Int, shortScreenSidePx: Int) {
        metrics = computeMetrics(textSize, viewportHeightPx, shortScreenSidePx)
        fillPaint.textSize = metrics.textSizePx
        strokePaint.textSize = metrics.textSizePx
        strokePaint.strokeWidth = metrics.strokeWidthPx
    }

    fun measure(message: DanmakuMessage, emoteCache: DanmakuEmoteCache): MeasuredComment {
        val m = metrics
        var width = m.paddingPx * 2f
        val prefix = message.authorPrefix
        if (!prefix.isNullOrEmpty()) {
            width += fillPaint.measureText(prefix)
        }
        for (segment in message.segments) {
            width += when (segment) {
                is DanmakuSegment.Text -> fillPaint.measureText(segment.text)
                is DanmakuSegment.Emote -> {
                    val bmp = emoteCache.get(segment.ref.key)
                    if (bmp != null) {
                        bmp.width.toFloat() + m.emoteSpacingPx * 2f
                    } else {
                        // Once admitted, the lane uses this width for both clearance and exit time.
                        // Reserve the widest possible late image, including its two margins.
                        max(
                            fillPaint.measureText(segment.fallbackText),
                            DanmakuEmoteLoader.maxEmoteWidthPx(m.emoteHeightPx) + m.emoteSpacingPx * 2f,
                        )
                    }
                }
            }
        }
        val clampedWidth = width.coerceIn(1f, MAX_BITMAP_WIDTH_PX.toFloat())
        return MeasuredComment(widthPx = clampedWidth, heightPx = m.lineHeightPx)
    }

    /**
     * Attempts to rasterize [message] into an [ARGB_8888] bitmap while honoring [budget].
     * Returns null if the bitmap would exceed [budget] or allocation fails (caller can draw directly).
     */
    fun rasterize(
        message: DanmakuMessage,
        measured: MeasuredComment,
        emoteCache: DanmakuEmoteCache,
        budget: DanmakuCommentBitmapBudget,
    ): Bitmap? {
        val widthPx = ceil(measured.widthPx).toInt().coerceIn(1, MAX_BITMAP_WIDTH_PX)
        val heightPx = ceil(measured.heightPx).toInt().coerceIn(1, MAX_BITMAP_HEIGHT_PX)
        val byteCount = widthPx * heightPx * BYTES_PER_PIXEL
        if (!budget.tryAcquire(byteCount)) return null

        val bitmap = try {
            createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            budget.release(byteCount)
            return null
        }

        val canvas = Canvas(bitmap)
        drawContent(canvas, message, x = 0f, y = 0f, alpha = 255, emoteCache = emoteCache)
        return bitmap
    }

    /** Direct fallback draw onto the View's Canvas when bitmap budget is temporarily full. */
    fun drawDirect(
        canvas: Canvas,
        message: DanmakuMessage,
        x: Float,
        y: Float,
        alpha: Int,
        emoteCache: DanmakuEmoteCache,
    ) {
        drawContent(canvas, message, x, y, alpha, emoteCache)
    }

    private fun drawContent(
        canvas: Canvas,
        message: DanmakuMessage,
        x: Float,
        y: Float,
        alpha: Int,
        emoteCache: DanmakuEmoteCache,
    ) {
        val m = metrics
        var cursorX = x + m.paddingPx
        val baselineY = y + m.baselineOffsetPx
        val maxRight = x + MAX_BITMAP_WIDTH_PX - m.paddingPx

        val strokeAlpha = ((OUTLINE_ALPHA * alpha) + 127) / 255
        strokePaint.alpha = strokeAlpha

        val prefix = message.authorPrefix
        if (!prefix.isNullOrEmpty() && cursorX < maxRight) {
            val authorColor = resolveReadableOverlayColor(message.authorColorHex)
            fillPaint.color = authorColor
            fillPaint.alpha = alpha
            canvas.drawText(prefix, cursorX, baselineY, strokePaint)
            canvas.drawText(prefix, cursorX, baselineY, fillPaint)
            cursorX += fillPaint.measureText(prefix)
        }

        fillPaint.color = Color.WHITE
        fillPaint.alpha = alpha
        emotePaint.alpha = alpha

        for (segment in message.segments) {
            if (cursorX >= maxRight) break
            when (segment) {
                is DanmakuSegment.Text -> {
                    canvas.drawText(segment.text, cursorX, baselineY, strokePaint)
                    canvas.drawText(segment.text, cursorX, baselineY, fillPaint)
                    cursorX += fillPaint.measureText(segment.text)
                }
                is DanmakuSegment.Emote -> {
                    val bmp = emoteCache.get(segment.ref.key)
                    if (bmp != null) {
                        cursorX += m.emoteSpacingPx
                        val emoteTop = y + (m.lineHeightPx - bmp.height) * 0.5f
                        emoteDstRect.set(cursorX, emoteTop, cursorX + bmp.width, emoteTop + bmp.height)
                        canvas.drawBitmap(bmp, null, emoteDstRect, emotePaint)
                        cursorX += bmp.width + m.emoteSpacingPx
                    } else {
                        canvas.drawText(segment.fallbackText, cursorX, baselineY, strokePaint)
                        canvas.drawText(segment.fallbackText, cursorX, baselineY, fillPaint)
                        cursorX += fillPaint.measureText(segment.fallbackText)
                    }
                }
            }
        }
    }

    private fun computeMetrics(
        textSize: DanmakuTextSize,
        viewportHeightPx: Int,
        shortScreenSidePx: Int,
    ): Metrics {
        val scale = if (viewportHeightPx > 0 && shortScreenSidePx > 0) {
            (viewportHeightPx.toFloat() / shortScreenSidePx.toFloat()).coerceIn(MIN_VIEWPORT_TEXT_SCALE, 1.0f)
        } else {
            1.0f
        }
        val baseTextPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, textSize.baseSp, displayMetrics)
        val textSizePx = (baseTextPx * scale).coerceAtLeast(12f * density)
        val strokeWidthPx = (textSizePx * STROKE_RATIO).coerceIn(2f * density, 5f * density)
        val probe = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            this.textSize = textSizePx
        }
        val fm = probe.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val emoteHeightPx = (textHeight * EMOTE_HEIGHT_RATIO).roundToInt().coerceAtLeast(16)
        val paddingPx = ceil(strokeWidthPx).coerceAtLeast(2f * density)
        val contentHeight = max(textHeight, emoteHeightPx.toFloat())
        val lineHeightPx = ceil(contentHeight + paddingPx * 2f)
        val laneSpacingPx = max(4f * density, textSizePx * LANE_SPACING_RATIO)
        val laneHeightPx = ceil(lineHeightPx + laneSpacingPx)
        val baselineOffsetPx = paddingPx + (contentHeight - textHeight) * 0.5f - fm.ascent
        return Metrics(
            textSizePx = textSizePx,
            strokeWidthPx = strokeWidthPx,
            emoteHeightPx = emoteHeightPx,
            emoteSpacingPx = 2f * density,
            paddingPx = paddingPx,
            lineHeightPx = lineHeightPx,
            laneHeightPx = laneHeightPx,
            baselineOffsetPx = baselineOffsetPx,
        )
    }

    companion object {
        const val MAX_BITMAP_WIDTH_PX = 2048
        const val MAX_BITMAP_HEIGHT_PX = 256
        private const val BYTES_PER_PIXEL = 4
        private const val OUTLINE_ALPHA = 0xE6
        private const val OUTLINE_COLOR = (OUTLINE_ALPHA shl 24) or 0x000000
        private const val STROKE_RATIO = 0.16f
        private const val EMOTE_HEIGHT_RATIO = 1.15f
        private const val LANE_SPACING_RATIO = 0.28f
        private const val MIN_VIEWPORT_TEXT_SCALE = 0.68f

        /** Ensures optional author prefix colors stay legible over dark video overlays. */
        fun resolveReadableOverlayColor(colorHex: String?): Int {
            if (colorHex.isNullOrBlank()) return DEFAULT_AUTHOR_COLOR
            val parsed = try {
                colorHex.toColorInt()
            } catch (_: IllegalArgumentException) {
                return DEFAULT_AUTHOR_COLOR
            }
            val hsl = FloatArray(3)
            ColorUtils.colorToHSL(parsed, hsl)
            if (hsl[2] < 0.68f) {
                hsl[2] = 0.68f
                hsl[1] = min(hsl[1], 0.85f)
            }
            return ColorUtils.HSLToColor(hsl)
        }

        private const val DEFAULT_AUTHOR_COLOR = 0xFFD8E6FF.toInt()
    }
}
