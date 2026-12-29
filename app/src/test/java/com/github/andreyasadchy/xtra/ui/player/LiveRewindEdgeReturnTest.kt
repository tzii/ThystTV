package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveRewindEdgeReturnTest {

    @Test
    fun dvrForwardStep_returnsToLiveWhenReachingEdgeOfRecording() {
        val duration = 3_600_000L // 1h growing recording
        // 30s behind -> +10s lands at -20s -> stays in DVR
        assertFalse(LiveRewind.shouldReturnToLiveFromForwardStep(true, duration - 30_000L, 10_000L, duration, isLocalReplay = false))
        // 18s behind -> +10s lands at -8s (within 10s edge) -> returns to live
        assertTrue(LiveRewind.shouldReturnToLiveFromForwardStep(true, duration - 18_000L, 10_000L, duration, isLocalReplay = false))
        // 5s behind -> +10s passes end -> returns to live
        assertTrue(LiveRewind.shouldReturnToLiveFromForwardStep(true, duration - 5_000L, 10_000L, duration, isLocalReplay = false))
        // Regular VOD (not live rewind) -> never switches
        assertFalse(LiveRewind.shouldReturnToLiveFromForwardStep(false, duration - 5_000L, 10_000L, duration, isLocalReplay = false))
        // Invalid duration/position -> never switches
        assertFalse(LiveRewind.shouldReturnToLiveFromForwardStep(true, 10_000L, 10_000L, 0L, isLocalReplay = false))
        assertFalse(LiveRewind.shouldReturnToLiveFromForwardStep(true, null, 10_000L, duration, isLocalReplay = false))
    }

    @Test
    fun dvrForwardStep_respectsTighterEdgeOnShortLocalDvrReplay() {
        val duration = 30_000L // 30s local DVR replay
        // At 0s -> +10s lands at 10s (-20s) -> stays
        assertFalse(LiveRewind.shouldReturnToLiveFromForwardStep(true, 0L, 10_000L, duration, isLocalReplay = true))
        // At 10s -> +10s lands at 20s (-10s) -> stays (5s slack for local replay)
        assertFalse(LiveRewind.shouldReturnToLiveFromForwardStep(true, 10_000L, 10_000L, duration, isLocalReplay = true))
        // At 16s -> +10s lands at 26s (-4s <= 5s slack) -> returns to live
        assertTrue(LiveRewind.shouldReturnToLiveFromForwardStep(true, 16_000L, 10_000L, duration, isLocalReplay = true))
    }

    @Test
    fun dvrSeekbarScrub_returnsToLiveOnlyWhenLandingNearEdge() {
        val duration = 1_800_000L
        assertFalse(LiveRewind.shouldReturnToLiveFromSeek(true, duration - 30_000L, duration, isLocalReplay = false))
        assertTrue(LiveRewind.shouldReturnToLiveFromSeek(true, duration - 8_000L, duration, isLocalReplay = false))
        assertFalse(LiveRewind.shouldReturnToLiveFromSeek(false, duration - 2_000L, duration, isLocalReplay = false))
        assertFalse(LiveRewind.shouldReturnToLiveFromSeek(true, -1L, duration, isLocalReplay = false))
    }

    @Test
    fun hold2xSpeedCatchUp_detectsEdgeBeforeEnd() {
        val duration = 600_000L
        assertFalse(LiveRewind.shouldResetSpeedAtLiveEdge(true, 2f, duration - 10_000L, duration))
        assertTrue(LiveRewind.shouldResetSpeedAtLiveEdge(true, 2f, duration - 4_000L, duration))
    }
}
