package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerHoldSpeedControllerTest {

    @Test
    fun stateMachine_activatesAt2xAndRestoresPreviousSpeedOnRelease() {
        val controller = PlayerHoldSpeedController()
        assertEquals(PlayerHoldSpeedController.State.IDLE, controller.state)

        assertTrue(controller.onTouchDown(200f, 300f, eligible = true))
        assertTrue(controller.isPending)

        // Small finger jitter within touch slop stays pending
        assertFalse(controller.onTouchMove(205f, 304f, touchSlopPx = 24f))
        assertTrue(controller.isPending)

        // Hold threshold elapsed -> activates 2x, remembers 1.25x
        assertEquals(2f, controller.activate(eligible = true, currentSpeed = 1.25f))
        assertTrue(controller.isActive)
        assertEquals(1.25f, controller.previousSpeed)

        // Release -> returns previous speed and resets to IDLE
        assertEquals(1.25f, controller.end(restoreSpeed = true))
        assertEquals(PlayerHoldSpeedController.State.IDLE, controller.state)
        assertNull(controller.end(restoreSpeed = true))
    }

    @Test
    fun stateMachine_cancelsPendingWhenFingerMovesPastTouchSlop() {
        val controller = PlayerHoldSpeedController()
        assertTrue(controller.onTouchDown(100f, 100f, eligible = true))

        assertTrue(controller.onTouchMove(140f, 100f, touchSlopPx = 24f))
        assertEquals(PlayerHoldSpeedController.State.IDLE, controller.state)
        assertNull(controller.activate(eligible = true, currentSpeed = 1f))
    }

    @Test
    fun stateMachine_endWithoutRestoreSkipsReturningPriorSpeed() {
        val controller = PlayerHoldSpeedController()
        controller.onTouchDown(100f, 100f, eligible = true)
        assertEquals(2f, controller.activate(eligible = true, currentSpeed = 1.5f))
        // Live-edge catch-up takes over: should not restore 1.5x
        assertNull(controller.end(restoreSpeed = false))
        assertEquals(PlayerHoldSpeedController.State.IDLE, controller.state)
    }

    @Test
    fun canActivate_allowsSeekableMobilePlaybackAndBlocksLiveTvCastPipPausedOrControls() {
        // Allowed: mobile maximized VOD, clip, offline video, and behind-live DVR
        assertTrue(
            PlayerHoldSpeedController.canActivate(
                isTv = false, isMaximized = true, isRemotePlayback = false, isInPipMode = false,
                prefEnabled = true, videoType = PlayerFragment.VIDEO, isLiveRewind = false, isPlaying = true,
            )
        )
        assertTrue(
            PlayerHoldSpeedController.canActivate(
                isTv = false, isMaximized = true, isRemotePlayback = false, isInPipMode = false,
                prefEnabled = true, videoType = PlayerFragment.CLIP, isLiveRewind = false, isPlaying = true,
            )
        )
        assertTrue(
            PlayerHoldSpeedController.canActivate(
                isTv = false, isMaximized = true, isRemotePlayback = false, isInPipMode = false,
                prefEnabled = true, videoType = PlayerFragment.OFFLINE_VIDEO, isLiveRewind = false, isPlaying = true,
            )
        )
        assertTrue(
            PlayerHoldSpeedController.canActivate(
                isTv = false, isMaximized = true, isRemotePlayback = false, isInPipMode = false,
                prefEnabled = true, videoType = PlayerFragment.VIDEO, isLiveRewind = true, isPlaying = true,
            )
        )

        // Blocked: live stream at edge
        assertFalse(
            PlayerHoldSpeedController.canActivate(
                isTv = false, isMaximized = true, isRemotePlayback = false, isInPipMode = false,
                prefEnabled = true, videoType = PlayerFragment.STREAM, isLiveRewind = false, isPlaying = true,
            )
        )
        // Blocked: TV, minimized, Cast, PiP, pref off, paused
        assertFalse(PlayerHoldSpeedController.canActivate(true, true, false, false, true, PlayerFragment.VIDEO, false, true))
        assertFalse(PlayerHoldSpeedController.canActivate(false, false, false, false, true, PlayerFragment.VIDEO, false, true))
        assertFalse(PlayerHoldSpeedController.canActivate(false, true, true, false, true, PlayerFragment.VIDEO, false, true))
        assertFalse(PlayerHoldSpeedController.canActivate(false, true, false, true, true, PlayerFragment.VIDEO, false, true))
        assertFalse(PlayerHoldSpeedController.canActivate(false, true, false, false, false, PlayerFragment.VIDEO, false, true))
        assertFalse(PlayerHoldSpeedController.canActivate(false, true, false, false, true, PlayerFragment.VIDEO, false, false))
        // Blocked: edge zone, side edge, open popup, inside interactive control
        assertFalse(PlayerHoldSpeedController.canActivate(false, true, false, false, true, PlayerFragment.VIDEO, false, true, isEdgeSwipe = true))
        assertFalse(PlayerHoldSpeedController.canActivate(false, true, false, false, true, PlayerFragment.VIDEO, false, true, isSideEdgeSwipe = true))
        assertFalse(PlayerHoldSpeedController.canActivate(false, true, false, false, true, PlayerFragment.VIDEO, false, true, hasOpenPopup = true))
        assertFalse(PlayerHoldSpeedController.canActivate(false, true, false, false, true, PlayerFragment.VIDEO, false, true, insideInteractiveControl = true))
    }

    @Test
    fun gestureArbiter_holdSpeedClaimsOnlyWhenIdleAndBlocksCompetingGestures() {
        val arbiter = PlayerGestureArbiter(scaleClaimDeadzone = 0.02f)
        arbiter.onSequenceStarted()
        assertTrue(arbiter.tryClaimHoldSpeed())
        assertEquals(PlayerGestureArbiter.Owner.HOLD_SPEED_2X, arbiter.owner)
        // Once hold-2x owns the sequence, neither single-finger swipes nor pinch can steal it
        assertFalse(arbiter.tryClaimSingleFinger(PlayerGestureArbiter.Owner.SEEK))
        assertFalse(arbiter.onPointerAdded(2))

        // Conversely, once pinch candidate or swipe owns the sequence, hold-2x is denied
        arbiter.onSequenceStarted()
        assertTrue(arbiter.onPointerAdded(2))
        assertFalse(arbiter.tryClaimHoldSpeed())

        arbiter.onSequenceStarted()
        assertTrue(arbiter.tryClaimSingleFinger(PlayerGestureArbiter.Owner.BRIGHTNESS))
        assertFalse(arbiter.tryClaimHoldSpeed())
    }
}
