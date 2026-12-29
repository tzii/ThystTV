package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPipDismissAndLifecycleTest {

    // --- PiP dismiss behavior ---

    @Test
    fun pipDismiss_closesPlayerOnMobileWhenScreenOnAndPipBackgroundAudioDisabled() {
        assertTrue(
            PlayerPipPolicy.shouldCloseOnPipDismiss(
                isTv = false,
                isInPipMode = true,
                isInteractive = true,
                isChangingConfigurations = false,
                isRemotePlayback = false,
                keepAudioOnPipClosed = false,
            )
        )
    }

    @Test
    fun pipDismiss_preservesPlayerWhenBackgroundAudioOnPipClosedEnabled() {
        assertFalse(
            PlayerPipPolicy.shouldCloseOnPipDismiss(
                isTv = false,
                isInPipMode = true,
                isInteractive = true,
                isChangingConfigurations = false,
                isRemotePlayback = false,
                keepAudioOnPipClosed = true,
            )
        )
    }

    @Test
    fun pipDismiss_exemptsExplicitAudioOnlyFromPipEvenWhenPipBackgroundAudioDisabled() {
        assertFalse(
            PlayerPipPolicy.shouldCloseOnPipDismiss(
                isTv = false,
                isInPipMode = true,
                isInteractive = true,
                isChangingConfigurations = false,
                isRemotePlayback = false,
                keepAudioOnPipClosed = false,
                explicitAudioOnlyFromPip = true,
            )
        )
    }

    @Test
    fun pipDismiss_preservesPlayerWhenScreenLockedOrCastingOrRotatingOrNotInPipOrTv() {
        // Screen locked while in PiP (handled by player_background_audio_pip_locked)
        assertFalse(PlayerPipPolicy.shouldCloseOnPipDismiss(false, true, false, false, false, false))
        // Active Cast session
        assertFalse(PlayerPipPolicy.shouldCloseOnPipDismiss(false, true, true, false, true, false))
        // Configuration change
        assertFalse(PlayerPipPolicy.shouldCloseOnPipDismiss(false, true, true, true, false, false))
        // Normal app backgrounding (not in PiP)
        assertFalse(PlayerPipPolicy.shouldCloseOnPipDismiss(false, false, true, false, false, false))
        // Android TV
        assertFalse(PlayerPipPolicy.shouldCloseOnPipDismiss(true, true, true, false, false, false))
    }

    // --- Stale paused stream restore guard ---

    @Test
    fun staleRestore_dropsResurrectedFragmentAfterProcessKillOrSwipeFromRecents() {
        assertTrue(
            PlayerLifecyclePolicy.shouldDropRestoredPlayerFragment(
                isTv = false,
                hasLiveService = false,
                isCastActive = false,
                isViewModelPlayerOpen = false,
                isNotificationLaunch = false,
            )
        )
    }

    @Test
    fun staleRestore_keepsFragmentWhenServiceLiveOrCastOrConfigChangeOrNotificationOrTv() {
        // Background audio / PiP / Don't keep activities with live service
        assertFalse(PlayerLifecyclePolicy.shouldDropRestoredPlayerFragment(false, true, false, false, false))
        // Active Cast session
        assertFalse(PlayerLifecyclePolicy.shouldDropRestoredPlayerFragment(false, false, true, false, false))
        // Configuration change (MainViewModel survived with open player)
        assertFalse(PlayerLifecyclePolicy.shouldDropRestoredPlayerFragment(false, false, false, true, false))
        // Active playback notification tap
        assertFalse(PlayerLifecyclePolicy.shouldDropRestoredPlayerFragment(false, false, false, false, true))
        // Android TV
        assertFalse(PlayerLifecyclePolicy.shouldDropRestoredPlayerFragment(true, false, false, false, false))
    }

    @Test
    fun taskRemovedGuard_dropsOrphanedFragmentOnlyWhenNoLiveServiceOrCast() {
        assertTrue(
            PlayerLifecyclePolicy.shouldDropTaskRemovedPlayerFragment(
                isTv = false,
                hasFragment = true,
                taskRemoved = true,
                hasLiveService = false,
                isCastActive = false,
            )
        )
        assertFalse(PlayerLifecyclePolicy.shouldDropTaskRemovedPlayerFragment(false, false, true, false, false))
        assertFalse(PlayerLifecyclePolicy.shouldDropTaskRemovedPlayerFragment(false, true, false, false, false))
        assertFalse(PlayerLifecyclePolicy.shouldDropTaskRemovedPlayerFragment(false, true, true, true, false))
        assertFalse(PlayerLifecyclePolicy.shouldDropTaskRemovedPlayerFragment(false, true, true, false, true))
        assertFalse(PlayerLifecyclePolicy.shouldDropTaskRemovedPlayerFragment(true, true, true, false, false))
    }

    @Test
    fun playbackSessionOwner_tracksAndConsumesTaskRemovedFlag() {
        PlaybackSessionOwner.clearTaskRemoved()
        assertFalse(PlaybackSessionOwner.wasTaskRemoved)

        PlaybackSessionOwner.markTaskRemoved()
        assertTrue(PlaybackSessionOwner.wasTaskRemoved)
        // While a live service exists, consuming doesn't clear it prematurely
        assertTrue(PlaybackSessionOwner.consumeTaskRemovedIfStale(hasLiveService = true))
        assertTrue(PlaybackSessionOwner.wasTaskRemoved)
        // Once stale (no live service), consuming returns true and resets the flag
        assertTrue(PlaybackSessionOwner.consumeTaskRemovedIfStale(hasLiveService = false))
        assertFalse(PlaybackSessionOwner.wasTaskRemoved)
    }
}
