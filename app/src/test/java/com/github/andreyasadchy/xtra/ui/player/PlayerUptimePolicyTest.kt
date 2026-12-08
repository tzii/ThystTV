package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.model.ui.Stream
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerUptimePolicyTest {

    @Test fun `treats null or empty stream row as offline`() {
        assertTrue(PlayerUptimePolicy.isStreamOffline(null))
        assertTrue(PlayerUptimePolicy.isStreamOffline(Stream(channelLogin = "demo")))
        assertTrue(PlayerUptimePolicy.isStreamOffline(Stream(id = "", createdAt = " ")))
    }

    @Test fun `treats stream with id or start timestamp as live`() {
        assertFalse(PlayerUptimePolicy.isStreamOffline(Stream(id = "12345")))
        assertFalse(PlayerUptimePolicy.isStreamOffline(Stream(createdAt = "2026-12-07T20:00:00Z")))
    }

    @Test fun `replayed live stream does not clear offline latch`() {
        val live = Stream(id = "12345", createdAt = "2026-12-07T20:00:00Z")
        assertFalse(PlayerUptimePolicy.shouldApplyLiveStream(streamOffline = true, stream = live))
        assertTrue(PlayerUptimePolicy.shouldApplyLiveStream(streamOffline = false, stream = live))
        assertFalse(PlayerUptimePolicy.shouldApplyLiveStream(streamOffline = false, stream = Stream(channelLogin = "demo")))
    }

    @Test fun `refreshes on return only after cooldown`() {
        assertTrue(PlayerUptimePolicy.shouldRefreshOnReturn(lastFetchElapsedMs = 0L, nowElapsedMs = 1_000L))
        assertFalse(PlayerUptimePolicy.shouldRefreshOnReturn(lastFetchElapsedMs = 10_000L, nowElapsedMs = 39_999L))
        assertTrue(PlayerUptimePolicy.shouldRefreshOnReturn(lastFetchElapsedMs = 10_000L, nowElapsedMs = 40_000L))
    }

    @Test fun `drops stale overlapping stream info responses`() {
        assertFalse(PlayerUptimePolicy.isLatestRequest(requestId = 1L, latestRequestId = 2L))
        assertTrue(PlayerUptimePolicy.isLatestRequest(requestId = 2L, latestRequestId = 2L))
    }
}
