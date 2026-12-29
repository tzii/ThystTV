package com.github.andreyasadchy.xtra.ui.player

import kotlin.math.hypot

/**
 * Pure state machine and eligibility rules for YouTube-style "hold anywhere on video for 2× speed".
 *
 * - Activates only on mobile/tablet maximized local playback of seekable media (VODs, clips,
 *   offline downloads, and behind-live rewind/DVR streams) while actively playing.
 * - Cancels cleanly before activation if the finger moves beyond touch slop or a second finger
 *   lands, so swipe gestures, minimize drags, and pinch-to-zoom remain unaffected.
 * - Remembers the speed active before the hold and restores it on release (or skips restoring
 *   when live-edge catch-up takes over).
 */
internal class PlayerHoldSpeedController(
    private val holdSpeed: Float = HOLD_2X_SPEED,
) {
    enum class State {
        IDLE,
        PENDING,
        ACTIVE,
    }

    var state: State = State.IDLE
        private set

    var previousSpeed: Float = 1f
        private set

    var downX: Float = 0f
        private set

    var downY: Float = 0f
        private set

    val isPending: Boolean get() = state == State.PENDING
    val isActive: Boolean get() = state == State.ACTIVE

    /** Begins waiting for the hold threshold after a qualifying touch-down. */
    fun onTouchDown(x: Float, y: Float, eligible: Boolean): Boolean {
        state = if (eligible) State.PENDING else State.IDLE
        downX = x
        downY = y
        return state == State.PENDING
    }

    /**
     * Cancels a pending hold if the pointer moves beyond [touchSlopPx].
     * Returns true when a pending hold was cancelled.
     */
    fun onTouchMove(x: Float, y: Float, touchSlopPx: Float): Boolean {
        if (state != State.PENDING) return false
        if (hypot((x - downX).toDouble(), (y - downY).toDouble()) > touchSlopPx) {
            state = State.IDLE
            return true
        }
        return false
    }

    /**
     * Attempts to enter active 2× playback once [HOLD_DELAY_MS] elapses.
     * Returns the target speed ([holdSpeed]) when activated, or null otherwise.
     */
    fun activate(eligible: Boolean, currentSpeed: Float?): Float? {
        if (state != State.PENDING || !eligible) {
            if (state == State.PENDING) state = State.IDLE
            return null
        }
        previousSpeed = currentSpeed?.takeIf { it > 0f } ?: 1f
        state = State.ACTIVE
        return holdSpeed
    }

    /**
     * Ends an active or pending hold (on finger lift, cancel, second finger, pause, PiP, minimize,
     * live-edge catch-up, or teardown).
     * Returns the speed to restore if an active hold ended with [restoreSpeed] == true, else null.
     */
    fun end(restoreSpeed: Boolean = true): Float? {
        val wasActive = state == State.ACTIVE
        state = State.IDLE
        return if (wasActive && restoreSpeed) previousSpeed else null
    }

    companion object {
        const val HOLD_DELAY_MS = 320L
        const val HOLD_2X_SPEED = 2f

        fun canActivate(
            isTv: Boolean,
            isMaximized: Boolean,
            isRemotePlayback: Boolean,
            isInPipMode: Boolean,
            prefEnabled: Boolean,
            videoType: String?,
            isLiveRewind: Boolean,
            isPlaying: Boolean,
            isEdgeSwipe: Boolean = false,
            isSideEdgeSwipe: Boolean = false,
            hasOpenPopup: Boolean = false,
            insideInteractiveControl: Boolean = false,
        ): Boolean {
            if (isTv || !isMaximized || isRemotePlayback || isInPipMode || !prefEnabled || !isPlaying) {
                return false
            }
            if (isEdgeSwipe || isSideEdgeSwipe || hasOpenPopup || insideInteractiveControl) {
                return false
            }
            val isSeekableMedia = when (videoType) {
                PlayerFragment.VIDEO,
                PlayerFragment.CLIP,
                PlayerFragment.OFFLINE_VIDEO -> true
                PlayerFragment.STREAM -> isLiveRewind
                else -> false
            }
            return isSeekableMedia
        }
    }
}
