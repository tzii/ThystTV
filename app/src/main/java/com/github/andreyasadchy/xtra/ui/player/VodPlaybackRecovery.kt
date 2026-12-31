package com.github.andreyasadchy.xtra.ui.player

import android.os.Handler
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.github.andreyasadchy.xtra.R

/**
 * Bounded reconnect recovery for online VoD and clip playback (foreground, PiP, and background).
 *
 * Unlike [LivePlaybackRecovery], this preserves the viewer's exact VoD playback position and
 * never seeks to the default/live position. It resumes automatically when:
 * - a transient network error stops playback (waiting for validated connectivity without
 *   spamming retries while offline), or
 * - connectivity returns after a brief connection loss stopped an actively playing VoD.
 *
 * Paused playback, permanent errors (e.g. 403/404/decoding), Cast sessions, offline files,
 * local DVR replays, and live streams are never touched.
 */
@OptIn(UnstableApi::class)
internal class VodPlaybackRecovery(
    private val player: Player,
    private val handler: Handler,
    private val networkAvailable: () -> Boolean,
) : Player.Listener {
    private var active = false
    private var disposed = false
    private var owner: MediaItem? = null
    private var attempts = 0
    private var retry: Runnable? = null
    private var healthy: Runnable? = null
    private var offlineObserved = false
    private var networkResumeUsed = false

    val isActiveSource get() = active
    val isRecovering get() = retry != null
    val isExhausted get() = active && attempts >= DELAYS.size && retry == null

    init {
        player.addListener(this)
    }

    /** Called when a source starts or closes; [onlineVodOrClip] is true only for network VoDs/clips. */
    fun startSource(onlineVodOrClip: Boolean) {
        cancelCallbacks()
        active = onlineVodOrClip
        owner = null
        attempts = 0
        offlineObserved = !networkAvailable()
        networkResumeUsed = false
    }

    /** Rearm recovery after an explicit user retry/prepare on a failed VoD. */
    fun onExplicitPrepare() {
        if (disposed || !active || player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) return
        if (player.playbackState != Player.STATE_IDLE) return
        cancelCallbacks()
        attempts = 0
        networkResumeUsed = false
    }

    /**
     * When connectivity returns after an observed outage, resume a VoD that was stopped by
     * network loss (e.g. `onNetworkLost()` calling `stop()`) or stalled in a transient error,
     * while playback intent (`playWhenReady`) is still true.
     */
    fun onConnectivityChanged(available: Boolean) {
        if (disposed) return
        val returned = offlineObserved && available
        offlineObserved = !available
        if (!returned || !active || !eligible()) return
        val item = player.currentMediaItem ?: return
        if (owner != null && !sameSource(owner, item)) return
        if (player.playbackState != Player.STATE_IDLE) return
        val error = player.playerError
        if (error != null && !LivePlaybackRecovery.isTransient(error)) return
        if (attempts >= DELAYS.size) {
            // Only a first outage after exhausting online retries can open a fresh episode.
            if (networkResumeUsed || error == null) return
            networkResumeUsed = true
            attempts = 0
            schedule()
            return
        }
        // A clean stop and an expedited error retry both spend the next attempt.
        cancelRetry()
        prepareForRecovery(networkReturn = true)
    }

    override fun onPlayerError(error: PlaybackException) {
        cancelHealthy()
        if (eligible() && LivePlaybackRecovery.isTransient(error)) {
            if (!networkAvailable()) offlineObserved = true
            schedule()
        } else {
            cancelRetry()
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (!sameSource(owner, player.currentMediaItem)) {
            cancelCallbacks()
            owner = player.currentMediaItem
            // A quality change can replace the URI of the same VoD. PlaybackService calls
            // startSource for actual source changes, including reopening the same ID.
        }
        if (!eligible()) {
            cancelCallbacks()
            return
        }
        if (player.playbackState == Player.STATE_ENDED) {
            cancelCallbacks()
            return
        }
        if (player.playbackState == Player.STATE_IDLE && player.playerError == null) {
            // Stopped cleanly (for example by onNetworkLost() when offline): cancel any pending error
            // retry, keep ownership so onConnectivityChanged(true) can resume if offline was observed.
            if (!networkAvailable()) offlineObserved = true
            cancelRetry()
            cancelHealthy()
            return
        }
        if (player.isPlaying) {
            cancelRetry()
            if (healthy == null && attempts > 0) {
                healthy = Runnable {
                    healthy = null
                    if (eligible() && player.isPlaying) {
                        attempts = 0
                        networkResumeUsed = false
                    }
                }.also { handler.postDelayed(it, HEALTHY_MS) }
            }
        } else {
            cancelHealthy()
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady) cancelRetry()
    }

    override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) {
        if (deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) cancelCallbacks()
    }

    private fun eligible(): Boolean = !disposed &&
        active &&
        player.playWhenReady &&
        player.currentMediaItem != null &&
        player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE

    private fun prepareForRecovery(networkReturn: Boolean) {
        owner = player.currentMediaItem
        if (networkReturn) {
            networkResumeUsed = true
            offlineObserved = false
        }
        attempts++
        player.prepare()
    }

    private fun schedule() {
        if (retry != null || attempts >= DELAYS.size) return
        owner = player.currentMediaItem
        val item = owner
        val deadline = SystemClock.uptimeMillis() + NETWORK_WAIT_MS
        val task = object : Runnable {
            override fun run() {
                if (retry !== this) return
                if (!eligible() || !sameSource(player.currentMediaItem, item)) {
                    cancelRetry()
                    return
                }
                if (!networkAvailable()) {
                    offlineObserved = true
                    if (SystemClock.uptimeMillis() >= deadline) {
                        cancelRetry()
                    } else {
                        handler.postDelayed(this, NETWORK_POLL_MS)
                    }
                    return
                }
                retry = null
                if (player.playbackState == Player.STATE_IDLE &&
                    player.playerError?.let { LivePlaybackRecovery.isTransient(it) } == true
                ) {
                    // The poll can see validation before the connectivity callback.
                    prepareForRecovery(networkReturn = offlineObserved)
                }
            }
        }
        retry = task
        handler.postDelayed(task, DELAYS[attempts])
    }

    fun dispose() {
        disposed = true
        cancelCallbacks()
        player.removeListener(this)
    }

    private fun cancelRetry() {
        retry?.let(handler::removeCallbacks)
        retry = null
    }

    private fun cancelHealthy() {
        healthy?.let(handler::removeCallbacks)
        healthy = null
    }

    private fun cancelCallbacks() {
        cancelRetry()
        cancelHealthy()
    }

    private fun sameSource(first: MediaItem?, second: MediaItem?) = first === second ||
        (first != null && second != null && first.mediaId == second.mediaId &&
            first.localConfiguration?.uri == second.localConfiguration?.uri)

    companion object {
        private val DELAYS = longArrayOf(1_000, 2_500, 5_000, 10_000, 20_000)
        private const val HEALTHY_MS = 30_000L
        private const val NETWORK_WAIT_MS = 60_000L
        private const val NETWORK_POLL_MS = 1_000L
    }
}

data class PendingVodTokenFallback(
    val generation: Long,
    val videoId: String?,
    val sourceRequest: String?,
)

internal data class VodIntegrityCallbackDecision(
    val shouldLoadVideo: Boolean,
    val tokenFallback: PendingVodTokenFallback?,
)

/**
 * Foreground VoD error action once [VodPlaybackRecovery] is not actively recovering the error
 * (either because the error is permanent or bounded retries were exhausted).
 *
 * Preserves the one-time access-token fallback only while playback is active (`playWhenReady`)
 * and the error belongs to the current active source, and never schedules unbounded `prepare()` loops.
 */
internal object VodForegroundErrorPolicy {
    enum class Action {
        IGNORE,
        RETRY_WITH_TOKEN,
        RETRY_WITHOUT_TOKEN,
        SHOW_SUBSCRIBERS_ONLY,
        SHOW_ERROR_STOPPED,
    }

    fun ownsErrorSource(
        isCurrentController: Boolean,
        isVideoType: Boolean,
        isRemotePlayback: Boolean,
        sameMediaItem: Boolean,
        capturedRequest: String?,
        currentRequest: String?,
        serviceRequest: String?,
    ): Boolean = isCurrentController &&
        isVideoType &&
        !isRemotePlayback &&
        sameMediaItem &&
        !capturedRequest.isNullOrBlank() &&
        capturedRequest == currentRequest &&
        serviceRequest == capturedRequest

    fun shouldApplyTokenFallback(
        pending: PendingVodTokenFallback,
        currentGeneration: Long,
        currentVideoId: String?,
        currentSourceRequest: String?,
        isCurrentController: Boolean,
        isVideoType: Boolean,
        isRemotePlayback: Boolean,
        playWhenReady: Boolean,
        userPausedSinceScheduled: Boolean,
    ): Boolean = pending.generation == currentGeneration &&
        pending.videoId == currentVideoId &&
        !pending.sourceRequest.isNullOrBlank() &&
        pending.sourceRequest == currentSourceRequest &&
        isCurrentController &&
        isVideoType &&
        !isRemotePlayback &&
        playWhenReady &&
        !userPausedSinceScheduled

    /**
     * Resolves a delayed integrity dialog callback for `"refreshVideo"`.
     *
     * If playback is currently paused or was paused after the integrity refresh was queued
     * ([currentPauseEpoch] != [capturedPauseEpoch]), the delayed callback must abort instead of
     * issuing an unguarded `loadVideo` that could cancel a guarded request or resume playback.
     *
     * When the integrity-gated load originated as a VoD token fallback (or a fallback is active),
     * a pause or source change clears [activeFallback] to `null`. Passing `null` into `loadVideo`
     * would bypass the non-null fallback guard when `videoResult` completes, so invalidated or
     * cleared token-fallback callbacks must abort cleanly and valid ones must carry the captured
     * non-null [PendingVodTokenFallback] forward.
     */
    fun resolveIntegrityCallback(
        isTokenFallbackRequest: Boolean,
        capturedFallback: PendingVodTokenFallback?,
        activeFallback: PendingVodTokenFallback?,
        canApplyFallback: (PendingVodTokenFallback) -> Boolean,
        isPlaybackPaused: Boolean = false,
        capturedPauseEpoch: Long = 0L,
        currentPauseEpoch: Long = capturedPauseEpoch,
    ): VodIntegrityCallbackDecision {
        if (isPlaybackPaused || currentPauseEpoch != capturedPauseEpoch) {
            return VodIntegrityCallbackDecision(shouldLoadVideo = false, tokenFallback = null)
        }
        val fallback = capturedFallback ?: activeFallback
        if (isTokenFallbackRequest || fallback != null) {
            if (fallback == null || activeFallback != fallback || !canApplyFallback(fallback)) {
                return VodIntegrityCallbackDecision(shouldLoadVideo = false, tokenFallback = null)
            }
            return VodIntegrityCallbackDecision(shouldLoadVideo = true, tokenFallback = fallback)
        }
        return VodIntegrityCallbackDecision(shouldLoadVideo = true, tokenFallback = null)
    }

    fun decide(
        responseCode: Int,
        skipAccessToken: Int,
        shouldRetryTokenFallback: Boolean,
        playWhenReady: Boolean = true,
        ownsSource: Boolean = true,
    ): Action {
        if (!ownsSource) return Action.IGNORE
        return when {
            playWhenReady && skipAccessToken == 1 && shouldRetryTokenFallback && responseCode != 0 -> Action.RETRY_WITH_TOKEN
            playWhenReady && skipAccessToken == 2 && shouldRetryTokenFallback && responseCode != 0 -> Action.RETRY_WITHOUT_TOKEN
            responseCode == 403 -> Action.SHOW_SUBSCRIBERS_ONLY
            else -> Action.SHOW_ERROR_STOPPED
        }
    }

    @StringRes
    fun toastMessageRes(action: Action): Int? = when (action) {
        Action.SHOW_SUBSCRIBERS_ONLY -> R.string.video_subscribers_only
        Action.SHOW_ERROR_STOPPED -> R.string.player_error_stopped
        Action.IGNORE,
        Action.RETRY_WITH_TOKEN,
        Action.RETRY_WITHOUT_TOKEN,
        -> null
    }
}
