package com.github.andreyasadchy.xtra.ui.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Pure gating rules for player-owned Channel Points collection (bonus chest claims and
 * watch-time reporting when chat's Hermes connection is inactive or unavailable).
 */
internal object ChannelPointsPolicy {
    fun shouldCollect(
        collectPointsPref: Boolean,
        hasGqlToken: Boolean,
    ): Boolean = collectPointsPref && hasGqlToken

    /**
     * True when chat's own Hermes PubSub socket is already reporting `minute-watched` for this
     * viewer so the player watcher should not duplicate it.
     */
    fun chatHandlesMinuteWatched(
        inBackground: Boolean,
        keepChatOpenInBackground: Boolean,
        chatDisabled: Boolean,
        pubSubEnabled: Boolean,
        chatActive: Boolean,
        hasWebTokenOrIntegrity: Boolean,
    ): Boolean {
        if (chatDisabled || !pubSubEnabled || !chatActive || !hasWebTokenOrIntegrity) return false
        if (inBackground && !keepChatOpenInBackground) return false
        return true
    }

    fun shouldSendMinuteWatched(
        collectPointsPref: Boolean,
        hasGqlToken: Boolean,
        userId: String?,
        streamId: String?,
        chatHandlesMinuteWatched: Boolean,
    ): Boolean = shouldCollect(collectPointsPref, hasGqlToken) &&
        !userId.isNullOrBlank() &&
        !streamId.isNullOrBlank() &&
        !chatHandlesMinuteWatched
}

/**
 * Collects Channel Points bonus chests (and watch-time minutes when chat isn't collecting them)
 * while a live stream is playing — including when chat is hidden/collapsed in fullscreen,
 * disabled, disconnected, in PiP/background audio, or on Android TV without a web token.
 */
internal class ChannelPointsWatcher(
    private val scope: CoroutineScope,
    private val intervalMs: Long = INTERVAL_MS,
    private val isEnabled: () -> Boolean,
    private val isWatching: (channelLogin: String) -> Boolean,
    private val shouldSendMinuteWatched: () -> Boolean,
    private val getUserId: () -> String?,
    private val getStreamId: () -> String?,
    private val sendMinuteWatched: suspend (userId: String, streamId: String, channelId: String, channelLogin: String) -> Unit,
    private val fetchAvailableClaimId: suspend (channelLogin: String) -> String?,
    private val claimBonus: suspend (channelId: String, claimId: String) -> Boolean,
    private val onBonusClaimed: () -> Unit,
) {
    private var job: Job? = null
    private var watchedChannelId: String? = null
    private var lastClaimedId: String? = null

    /** Starts watching [channelId] / [channelLogin]; replaces any previous channel. */
    fun start(channelId: String, channelLogin: String) {
        if (channelId.isBlank() || channelLogin.isBlank()) return
        if (watchedChannelId == channelId && job?.isActive == true) return
        stop()
        if (!isEnabled()) return
        watchedChannelId = channelId
        job = scope.launch {
            while (isActive) {
                delay(intervalMs)
                if (!isEnabled() || !isWatching(channelLogin)) continue
                runTick(channelId, channelLogin)
            }
        }
    }

    /** Executes a single watch-time + bonus-chest claim cycle. */
    internal suspend fun runTick(channelId: String, channelLogin: String) {
        if (shouldSendMinuteWatched()) {
            val userId = getUserId()
            val streamId = getStreamId()
            if (!userId.isNullOrBlank() && !streamId.isNullOrBlank()) {
                try {
                    sendMinuteWatched(userId, streamId, channelId, channelLogin)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                }
            }
        }
        val claimId = try {
            fetchAvailableClaimId(channelLogin)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
        if (!claimId.isNullOrBlank() && claimId != lastClaimedId) {
            val claimed = try {
                claimBonus(channelId, claimId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                false
            }
            if (claimed) {
                lastClaimedId = claimId
                onBonusClaimed()
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        watchedChannelId = null
        lastClaimedId = null
    }

    companion object {
        const val INTERVAL_MS = 60_000L
    }
}
