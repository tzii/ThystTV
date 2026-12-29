package com.github.andreyasadchy.xtra.repository

/** Lets one watched-minute report through per minute for a viewer and stream, whoever sends it. */
internal class MinuteWatchedGate(private val minGapMs: Long = MIN_GAP_MS) {
    private var lastKey: Pair<String?, String?>? = null
    private var lastReportMs = 0L

    @Synchronized
    fun tryReport(userId: String?, streamId: String?, nowMs: Long): Boolean {
        val key = userId to streamId
        if (key == lastKey && nowMs - lastReportMs < minGapMs) return false
        lastKey = key
        lastReportMs = nowMs
        return true
    }

    companion object {
        /** Below the senders' 60 s interval, so a slightly early tick still counts. */
        const val MIN_GAP_MS = 50_000L
    }
}
