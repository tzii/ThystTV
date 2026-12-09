package com.github.andreyasadchy.xtra.ui.player

import android.app.Application
import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [28])
class VodResumePolicyTest {

    @Test fun `eligibility survives recreation even after explicit offset flags are cleared`() {
        val args = Bundle()
        val eligibleExplicitOffset = VodResumePolicy.resolveAndPersistEligibility(
            arguments = args,
            isOnlineVod = true,
            isLiveRewind = false,
            useVideoPositions = true,
            ignoreSavedPosition = true,
            explicitOffsetMs = 120_000L,
            videoId = "123456789",
        )
        assertFalse(eligibleExplicitOffset)
        // Simulate recreation where startPlayer() already reset ignoreSavedPosition & offset.
        val afterRecreation = VodResumePolicy.resolveAndPersistEligibility(
            arguments = args,
            isOnlineVod = true,
            isLiveRewind = false,
            useVideoPositions = true,
            ignoreSavedPosition = false,
            explicitOffsetMs = -1L,
            videoId = "123456789",
        )
        assertFalse(afterRecreation)
        assertFalse(VodResumePolicy.isEligible(args))
    }

    @Test fun `eligibility rejects live rewind, non-numeric id, and disabled positions`() {
        assertFalse(
            VodResumePolicy.resolveAndPersistEligibility(
                Bundle(), isOnlineVod = true, isLiveRewind = true,
                useVideoPositions = true, ignoreSavedPosition = false, explicitOffsetMs = -1L, videoId = "123",
            )
        )
        assertFalse(
            VodResumePolicy.resolveAndPersistEligibility(
                Bundle(), isOnlineVod = true, isLiveRewind = false,
                useVideoPositions = false, ignoreSavedPosition = false, explicitOffsetMs = -1L, videoId = "123",
            )
        )
        assertFalse(
            VodResumePolicy.resolveAndPersistEligibility(
                Bundle(), isOnlineVod = true, isLiveRewind = false,
                useVideoPositions = true, ignoreSavedPosition = false, explicitOffsetMs = -1L, videoId = "abc",
            )
        )
        val validArgs = Bundle()
        assertTrue(
            VodResumePolicy.resolveAndPersistEligibility(
                validArgs, isOnlineVod = true, isLiveRewind = false,
                useVideoPositions = true, ignoreSavedPosition = false, explicitOffsetMs = -1L, videoId = "987654",
            )
        )
        assertTrue(VodResumePolicy.isEligible(validArgs))
    }

    @Test fun `prompt enforces 15s forward deadband, null unwatched, spoiler hide, and completion cap`() {
        // Unwatched null never prompts
        assertNull(VodResumePolicy.promptTargetMs(null, 0L, 600_000L, isProcessing = false, spoilerHidden = false, promptAlreadyHandled = false))
        // Within 15s deadband does not prompt
        assertNull(VodResumePolicy.promptTargetMs(14L, 0L, 600_000L, isProcessing = false, spoilerHidden = false, promptAlreadyHandled = false))
        assertNull(VodResumePolicy.promptTargetMs(114L, 100_000L, 600_000L, isProcessing = false, spoilerHidden = false, promptAlreadyHandled = false))
        // At or beyond 15s prompts
        assertEquals(115_000L, VodResumePolicy.promptTargetMs(115L, 100_000L, 600_000L, isProcessing = false, spoilerHidden = false, promptAlreadyHandled = false))
        // Spoiler Shield hides completely
        assertNull(VodResumePolicy.promptTargetMs(300L, 0L, 600_000L, isProcessing = false, spoilerHidden = true, promptAlreadyHandled = false))
        // Already handled never re-prompts
        assertNull(VodResumePolicy.promptTargetMs(300L, 0L, 600_000L, isProcessing = false, spoilerHidden = false, promptAlreadyHandled = true))
        // Completed VoD (remote >= duration) does not prompt when final thumbnail
        assertNull(VodResumePolicy.promptTargetMs(600L, 0L, 600_000L, isProcessing = false, spoilerHidden = false, promptAlreadyHandled = false))
        // Still-processing VoD ignores stale advertised duration
        assertEquals(650_000L, VodResumePolicy.promptTargetMs(650L, 0L, 600_000L, isProcessing = true, spoilerHidden = false, promptAlreadyHandled = false))
    }

    @Test fun `near-end clamp caps finished VoDs at duration minus 15s and disables clamp on processing VoDs`() {
        assertEquals(585L, VodResumePolicy.normalizeWriteSeconds(595_000L, 600_000L, isProcessing = false))
        assertEquals(500L, VodResumePolicy.normalizeWriteSeconds(500_000L, 600_000L, isProcessing = false))
        assertEquals(595L, VodResumePolicy.normalizeWriteSeconds(595_000L, 600_000L, isProcessing = true))
        assertTrue(VodResumePolicy.isProcessingVoD("https://vod-secure.twitch.tv/_404/404_processing_320x180.png"))
        assertTrue(VodResumePolicy.isProcessingVoD(null))
        assertFalse(VodResumePolicy.isProcessingVoD("https://static-cdn.jtvnw.net/cf_vods/thumb.jpg"))
    }

    @Test fun `unified baseline rule blocks writes below remote baseline and never throttles close after pause`() {
        // Read not settled -> blocked
        assertFalse(
            VodResumePolicy.shouldDispatchWrite(
                readSettled = false, targetSeconds = 200L, remoteBaselineSeconds = null,
                trigger = VodResumeWriteTrigger.CLOSE_OR_STOP, lastPauseWriteMs = 0L, nowMs = 10_000L,
            )
        )
        // Below remote baseline (after dismiss, timeout, or Spoiler Shield) -> blocked
        assertFalse(
            VodResumePolicy.shouldDispatchWrite(
                readSettled = true, targetSeconds = 120L, remoteBaselineSeconds = 300L,
                trigger = VodResumeWriteTrigger.CLOSE_OR_STOP, lastPauseWriteMs = 0L, nowMs = 10_000L,
            )
        )
        // Within 10s delta of baseline -> blocked
        assertFalse(
            VodResumePolicy.shouldDispatchWrite(
                readSettled = true, targetSeconds = 309L, remoteBaselineSeconds = 300L,
                trigger = VodResumeWriteTrigger.CLOSE_OR_STOP, lastPauseWriteMs = 0L, nowMs = 10_000L,
            )
        )
        // Pause write within 15s of previous pause write -> throttled
        assertFalse(
            VodResumePolicy.shouldDispatchWrite(
                readSettled = true, targetSeconds = 350L, remoteBaselineSeconds = 300L,
                trigger = VodResumeWriteTrigger.USER_PAUSE, lastPauseWriteMs = 50_000L, nowMs = 55_000L,
            )
        )
        // Close write 5s after pause write -> NOT throttled!
        assertTrue(
            VodResumePolicy.shouldDispatchWrite(
                readSettled = true, targetSeconds = 350L, remoteBaselineSeconds = 300L,
                trigger = VodResumeWriteTrigger.CLOSE_OR_STOP, lastPauseWriteMs = 50_000L, nowMs = 55_000L,
            )
        )
    }

    @Test fun `read success is scoped to the exact account ID`() {
        val args = Bundle()
        assertFalse(VodResumePolicy.isReadSucceededFor(args, "42"))
        VodResumePolicy.markReadSucceeded(args, "42")
        assertTrue(VodResumePolicy.isReadSucceededFor(args, "42"))
        assertFalse(VodResumePolicy.isReadSucceededFor(args, "99"))
    }
}
