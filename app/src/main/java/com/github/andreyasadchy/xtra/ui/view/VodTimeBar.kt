package com.github.andreyasadchy.xtra.ui.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.TimeBar
import com.github.andreyasadchy.xtra.model.MutedSegment

/** Player seek bar that also marks the muted parts of a VoD in red and draws how busy its chat was. */
@OptIn(UnstableApi::class)
class VodTimeBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : DefaultTimeBar(context, attrs) {

    private val density = resources.displayMetrics.density
    private val mutedPaint = Paint().apply { color = MUTED_COLOR }
    private var mutedSegments = emptyList<MutedSegment>()
    private val activityPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val activityPath = Path()
    private var activityPathWidth = -1
    private var chatActivity: FloatArray? = null

    /** 0 while the length is unknown. */
    var durationMs = 0L
        private set
    var onDurationChanged: (() -> Unit)? = null
    private var positionMs = 0L
    private var scrubPositionMs: Long? = null

    init {
        addListener(
            object : TimeBar.OnScrubListener {
                override fun onScrubStart(timeBar: TimeBar, position: Long) {
                    scrubPositionMs = position
                }

                override fun onScrubMove(timeBar: TimeBar, position: Long) {
                    scrubPositionMs = position
                }

                override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                    scrubPositionMs = null
                }
            }
        )
    }

    fun setMutedSegments(segments: List<MutedSegment>) {
        if (mutedSegments == segments) return
        mutedSegments = segments
        invalidate()
    }

    /**
     * Draws a low curve above the track from values of 0 to 1 for equal parts of the video, with a
     * gap where a value is NaN. Null removes it.
     */
    fun setChatActivity(levels: FloatArray?) {
        if (chatActivity.contentEquals(levels)) return
        chatActivity = levels
        activityPathWidth = -1
        invalidate()
    }

    override fun setDuration(duration: Long) {
        val known = if (duration == C.TIME_UNSET) 0 else duration
        val changed = durationMs != known
        durationMs = known
        super.setDuration(duration)
        if (changed) onDurationChanged?.invoke()
    }

    override fun setPosition(position: Long) {
        positionMs = position
        super.setPosition(position)
    }

    override fun onDraw(canvas: Canvas) {
        // Under the track and scrubber, so it never hides the position, buffer or muted parts.
        drawChatActivity(canvas)
        super.onDraw(canvas)
        if (mutedSegments.isEmpty() || durationMs <= 0) return
        // Same track as DefaultTimeBar with its default sizes, which the player layout uses.
        val inset = DEFAULT_SCRUBBER_DRAGGED_SIZE_DP / 2 * density
        val barLeft = paddingLeft + inset
        val barRight = width - paddingRight - inset
        if (barRight <= barLeft) return
        val barHeight = DEFAULT_BAR_HEIGHT_DP * density
        val top = (height - barHeight) / 2
        // The base class has already drawn the scrubber, so leave a gap instead of covering it.
        val scrubberSize = if (scrubPositionMs != null || isFocused) DEFAULT_SCRUBBER_DRAGGED_SIZE_DP else DEFAULT_SCRUBBER_ENABLED_SIZE_DP
        val scrubberRadius = scrubberSize / 2 * density
        val scrubberFraction = ((scrubPositionMs ?: positionMs).toFloat() / durationMs).coerceIn(0f, 1f)
        val scrubberX = barLeft + (barRight - barLeft) * scrubberFraction
        for (segment in mutedSegments) {
            val (left, right) = markBounds(segment, durationMs, barLeft, barRight, MIN_MARK_DP * density) ?: continue
            val beforeScrubber = minOf(right, scrubberX - scrubberRadius)
            if (beforeScrubber > left) canvas.drawRect(left, top, beforeScrubber, top + barHeight, mutedPaint)
            val afterScrubber = maxOf(left, scrubberX + scrubberRadius)
            if (right > afterScrubber) canvas.drawRect(afterScrubber, top, right, top + barHeight, mutedPaint)
        }
    }

    private fun drawChatActivity(canvas: Canvas) {
        val levels = chatActivity ?: return
        if (durationMs <= 0) return
        val inset = DEFAULT_SCRUBBER_DRAGGED_SIZE_DP / 2 * density
        val barLeft = paddingLeft + inset
        val barRight = width - paddingRight - inset
        // The view is as tall as its touch target, which leaves room above the track.
        val baseline = (height - DEFAULT_BAR_HEIGHT_DP * density) / 2 - ACTIVITY_GAP_DP * density
        val top = paddingTop.toFloat()
        if (barRight <= barLeft || baseline <= top) return
        if (activityPathWidth != width) {
            activityPathWidth = width
            activityPath.rewind()
            activityPath.addActivity(levels, barLeft, barRight, top, baseline)
        }
        val played = barLeft + (barRight - barLeft) * ((scrubPositionMs ?: positionMs).toFloat() / durationMs).coerceIn(0f, 1f)
        drawChatActivity(canvas, ACTIVITY_PLAYED_COLOR, barLeft, played, top, baseline)
        drawChatActivity(canvas, ACTIVITY_COLOR, played, barRight, top, baseline)
    }

    private fun drawChatActivity(canvas: Canvas, color: Int, left: Float, right: Float, top: Float, baseline: Float) {
        if (right <= left) return
        activityPaint.color = color
        canvas.save()
        canvas.clipRect(left, top, right, baseline)
        canvas.drawPath(activityPath, activityPaint)
        canvas.restore()
    }

    private fun Path.addActivity(levels: FloatArray, left: Float, right: Float, top: Float, baseline: Float) {
        val step = (right - left) / levels.size
        // Quiet chat still gets a hairline, which sets it apart from chat that hasn't loaded.
        fun y(level: Float) = baseline - maxOf((baseline - top) * level, ACTIVITY_MIN_HEIGHT_DP * density)
        var start = 0
        while (start < levels.size) {
            if (levels[start].isNaN()) {
                start++
                continue
            }
            var end = start
            while (end + 1 < levels.size && !levels[end + 1].isNaN()) end++
            moveTo(left + step * start, baseline)
            lineTo(left + step * start, y(levels[start]))
            var x = left + step * (start + 0.5f)
            lineTo(x, y(levels[start]))
            for (i in start + 1..end) {
                val nextX = left + step * (i + 0.5f)
                val middle = (x + nextX) / 2
                cubicTo(middle, y(levels[i - 1]), middle, y(levels[i]), nextX, y(levels[i]))
                x = nextX
            }
            lineTo(left + step * (end + 1), y(levels[end]))
            lineTo(left + step * (end + 1), baseline)
            close()
            start = end + 1
        }
    }

    companion object {
        /** White over the player's dark scrim in both app themes, like the track itself. */
        private const val ACTIVITY_COLOR = 0x59FFFFFF
        private const val ACTIVITY_PLAYED_COLOR = 0x99FFFFFF.toInt()
        private const val ACTIVITY_GAP_DP = 1f
        private const val ACTIVITY_MIN_HEIGHT_DP = 1f
        const val MUTED_COLOR = 0xFFFF3B30.toInt()
        private const val MIN_MARK_DP = 2

        /** Left and right edge of a mark on the bar, or null when it starts after the end of the video. */
        fun markBounds(segment: MutedSegment, durationMs: Long, barLeft: Float, barRight: Float, minWidth: Float): Pair<Float, Float>? {
            if (durationMs <= 0 || segment.startMs >= durationMs) return null
            val barWidth = barRight - barLeft
            val left = barLeft + barWidth * (segment.startMs.toFloat() / durationMs)
            val right = barLeft + barWidth * (segment.endMs.toFloat() / durationMs).coerceAtMost(1f)
            if (right - left >= minWidth) return left to right
            val start = left.coerceAtMost(barRight - minWidth).coerceAtLeast(barLeft)
            return start to (start + minWidth).coerceAtMost(barRight)
        }
    }
}
