package com.github.andreyasadchy.xtra.ui.player

import android.graphics.Rect
import android.util.Rational

internal object PlayerPipPolicy {
    data class ChatEligibility(
        val enabled: Boolean,
        val live: Boolean,
        val portrait: Boolean,
        val maximized: Boolean,
        val chatShown: Boolean,
        val chatReady: Boolean,
        val local: Boolean,
        val television: Boolean,
        val floating: Boolean,
        val splitAtHinge: Boolean,
    ) {
        fun canShow() = enabled && live && portrait && maximized && chatShown &&
            chatReady && local && !television && !floating && !splitAtHinge
    }

    data class Presentation(val aspectRatio: Rational, val source: Rect, val chat: Boolean)

    /** Window in which a PiP exit while paused/stopping still counts as a PiP dismissal in onStop(). */
    const val PIP_EXIT_STOP_WINDOW_MS = 1_500L

    /**
     * Mobile: close the player completely when the user dismisses Picture-in-Picture (screen on,
     * not casting, not rotating, and "Background audio when PiP is closed" disabled) so reopening
     * the app never leaves a stale paused stream behind.
     */
    fun shouldCloseOnPipDismiss(
        isTv: Boolean,
        isInPipMode: Boolean,
        isInteractive: Boolean,
        isChangingConfigurations: Boolean,
        isRemotePlayback: Boolean,
        keepAudioOnPipClosed: Boolean,
        explicitAudioOnlyFromPip: Boolean = false,
    ): Boolean = !isTv &&
        isInPipMode &&
        isInteractive &&
        !isChangingConfigurations &&
        !isRemotePlayback &&
        !keepAudioOnPipClosed &&
        !explicitAudioOnlyFromPip

    fun presentation(video: Rect, content: Rect, chat: Boolean): Presentation? {
        val source = Rect(if (chat) content else video)
        if (source.width() <= 0 || source.height() <= 0) return null
        val ratio = if (chat) {
            source.bottom = minOf(source.bottom, source.top + (source.width().toLong() * 16 / 9).toInt())
            Rational(9, 16)
        } else {
            // Reset a prior chat request as well as preserving legacy video-only PiP.
            Rational(16, 9)
        }
        return Presentation(ratio, source, chat)
    }
}
