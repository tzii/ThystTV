package com.github.andreyasadchy.xtra.ui.player.vodheatmap

import com.github.andreyasadchy.xtra.ui.chat.ChatDisplayFilter
import kotlin.math.roundToInt

/** A moment when chat was far busier than usual for this recording. */
internal data class ChatPeak(
    val positionMs: Long,
    val seekMs: Long,
    val messages: Int,
    /** Compared with the busiest moment listed, 1 to 100. */
    val intensityPercent: Int,
    val sender: String?,
    val sample: String?,
)

/** Turns [VodChatActivity] into the seek-bar curve and the list of highlights. Pure, so unit-testable. */
internal object VodHeatmap {
    /** Chat reacts a few seconds after the moment itself. */
    const val LEAD_IN_MS = 8_000L

    /** Shorter recordings have no shape worth drawing. */
    const val MIN_DURATION_MS = 30_000L
    const val MAX_BUCKETS = 160
    const val MAX_PEAKS = 10
    private const val MIN_BUCKET_MS = 5_000L
    private const val WINDOW_SECONDS = 10
    private const val MIN_PEAK_MESSAGES = 5
    private const val MIN_PEAK_RATIO = 1.5

    /**
     * Activity from 0 to 1 for equal parts of the recording, or [Float.NaN] where chat hasn't
     * loaded. Null when there is nothing to draw.
     */
    fun levels(activity: VodChatActivity, durationMs: Long): FloatArray? {
        if (durationMs < MIN_DURATION_MS) return null
        val buckets = (durationMs / MIN_BUCKET_MS).coerceIn(1, MAX_BUCKETS.toLong()).toInt()
        val counts = IntArray(buckets)
        val loaded = BooleanArray(buckets)
        for (second in 0 until seconds(durationMs)) {
            val bucket = (second * 1000L * buckets / durationMs).toInt().coerceAtMost(buckets - 1)
            counts[bucket] += activity.count(second)
            if (activity.isLoaded(second)) loaded[bucket] = true
        }
        // A light blur, so one busy bucket reads as a hill and not as a spike.
        val smooth = FloatArray(buckets) { i ->
            if (!loaded[i]) return@FloatArray Float.NaN
            val before = if (i > 0 && loaded[i - 1]) counts[i - 1] else counts[i]
            val after = if (i < buckets - 1 && loaded[i + 1]) counts[i + 1] else counts[i]
            (before + 2 * counts[i] + after) / 4f
        }
        val max = smooth.filterNot(Float::isNaN).maxOrNull() ?: return null
        if (max <= 0f) return null
        return FloatArray(buckets) { smooth[it] / max }
    }

    /** The busiest separate moments, in the order they happen. Empty when chat stays even. */
    fun peaks(activity: VodChatActivity, durationMs: Long, filter: ChatDisplayFilter): List<ChatPeak> {
        if (durationMs < MIN_DURATION_MS) return emptyList()
        val seconds = seconds(durationMs)
        val before = IntArray(seconds + 1)
        var loadedSeconds = 0
        for (second in 0 until seconds) {
            before[second + 1] = before[second] + activity.count(second)
            if (activity.isLoaded(second)) loadedSeconds++
        }
        if (loadedSeconds == 0) return emptyList()
        val windows = IntArray(seconds - WINDOW_SECONDS + 1) { before[it + WINDOW_SECONDS] - before[it] }
        val usual = before[seconds].toDouble() / loadedSeconds * WINDOW_SECONDS
        val threshold = maxOf(MIN_PEAK_MESSAGES.toDouble(), usual * MIN_PEAK_RATIO)
        val apart = (seconds / 40).coerceIn(30, 180)
        val chosen = mutableListOf<Int>()
        // Only the top of a hill counts. Its slopes can be above the threshold too.
        val tops = windows.indices.filter { windows[it] >= threshold && isTop(windows, it, apart / 2) }
        for (top in tops.sortedByDescending { windows[it] }) {
            if (chosen.size == MAX_PEAKS) break
            if (chosen.none { kotlin.math.abs(it - top) < apart }) chosen += top
        }
        val busiest = chosen.maxOfOrNull { windows[it] } ?: return emptyList()
        return chosen.sorted().map { start ->
            val end = start + WINDOW_SECONDS
            var weighted = 0L
            for (second in start until end) weighted += second.toLong() * activity.count(second)
            val positionMs = weighted / windows[start] * 1000
            val sample = activity.sample(start, end - 1, filter)
            ChatPeak(
                positionMs = positionMs,
                seekMs = seekTarget(positionMs, durationMs),
                messages = windows[start],
                intensityPercent = (windows[start] * 100f / busiest).roundToInt().coerceIn(1, 100),
                sender = sample?.sender,
                sample = sample?.text,
            )
        }
    }

    fun seekTarget(peakMs: Long, durationMs: Long): Long =
        (peakMs - LEAD_IN_MS).coerceIn(0L, durationMs.coerceAtLeast(0L))

    private fun seconds(durationMs: Long): Int =
        ((durationMs + 999) / 1000).coerceAtMost(VodChatActivity.MAX_SECONDS.toLong()).toInt()

    /** The first of equally busy windows wins, so a plateau is one top. */
    private fun isTop(windows: IntArray, index: Int, reach: Int): Boolean {
        for (other in maxOf(0, index - reach)..minOf(windows.lastIndex, index + reach)) {
            if (windows[other] > windows[index] || (other < index && windows[other] == windows[index])) return false
        }
        return true
    }
}
