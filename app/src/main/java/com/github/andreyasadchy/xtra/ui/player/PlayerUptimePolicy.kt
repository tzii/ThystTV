package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.model.ui.Stream

internal object PlayerUptimePolicy {
    const val RETURN_REFRESH_MIN_INTERVAL_MS = 30_000L

    /**
     * Twitch's GraphQL stream query still returns a user row with null stream fields after a
     * broadcast ends, while Helix returns no stream row. Treat both shapes as offline.
     */
    fun isStreamOffline(stream: Stream?): Boolean =
        stream == null || (stream.id.isNullOrBlank() && stream.createdAt.isNullOrBlank())

    /**
     * A fragment restart replays the last [Stream] from StateFlow. Keep the ended latch intact
     * until a newer fetch or stream-up event clears [streamOffline].
     */
    fun shouldApplyLiveStream(streamOffline: Boolean, stream: Stream?): Boolean =
        !streamOffline && !isStreamOffline(stream)

    fun shouldRefreshOnReturn(
        lastFetchElapsedMs: Long,
        nowElapsedMs: Long,
    ): Boolean = lastFetchElapsedMs <= 0L || nowElapsedMs - lastFetchElapsedMs >= RETURN_REFRESH_MIN_INTERVAL_MS

    fun isLatestRequest(requestId: Long, latestRequestId: Long): Boolean =
        requestId == latestRequestId
}
