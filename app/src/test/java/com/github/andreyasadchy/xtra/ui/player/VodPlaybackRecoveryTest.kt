package com.github.andreyasadchy.xtra.ui.player

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.gql.Error
import com.github.andreyasadchy.xtra.model.gql.video.VideoGamesResponse
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.PlayerRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.kotlin.wheneverBlocking
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.LooperMode
import java.io.IOException
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class VodPlaybackRecoveryTest {

    @Test
    fun briefOutageStoppingVodResumesAutomaticallyOnConnectivityReturn() {
        val h = Harness()
        // Connection drops and onNetworkLost() stops the VoD (STATE_IDLE, error = null, playWhenReady = true)
        h.online = false
        h.recovery.onConnectivityChanged(false)
        h.state = Player.STATE_IDLE
        h.error = null
        h.recovery.onEvents(h.player, mock())

        verify(h.player, never()).prepare()

        // Connection returns -> resumes VoD right where it left off without seeking to default position
        h.online = true
        h.recovery.onConnectivityChanged(true)
        verify(h.player, times(1)).prepare()
        verify(h.player, never()).seekToDefaultPosition()
    }

    @Test
    fun pausedVodIsNeverAutoResumedWhenConnectionReturnsOrErrorsOccur() {
        val h = Harness()
        h.playWhenReady = false
        h.online = false
        h.recovery.onConnectivityChanged(false)
        h.state = Player.STATE_IDLE
        h.online = true
        h.recovery.onConnectivityChanged(true)
        h.fail()
        h.advance(60_000)

        verify(h.player, never()).prepare()
    }

    @Test
    fun transientErrorRetriesWithBackoffAndPreservesPosition() {
        val h = Harness()
        h.fail()
        assertTrue(h.recovery.isRecovering)
        h.advance(999)
        verify(h.player, never()).prepare()
        h.advance(1)
        verify(h.player, times(1)).prepare()
        verify(h.player, never()).seekToDefaultPosition()
    }

    @Test
    fun transientErrorWhileOfflineWaitsForConnectivityThenResumesImmediatelyOnReturn() {
        val h = Harness()
        h.online = false
        h.recovery.onConnectivityChanged(false)
        h.fail()
        // Wait 10 seconds while still offline -> should not spam prepare()
        h.advance(10_000)
        verify(h.player, never()).prepare()

        // Connectivity returns -> immediate prepare()
        h.online = true
        h.recovery.onConnectivityChanged(true)
        verify(h.player, times(1)).prepare()
    }

    @Test
    fun tenValidatedReturnsCannotBypassTheRetryLimit() {
        val h = Harness()
        repeat(10) {
            h.online = false
            h.recovery.onConnectivityChanged(false)
            h.fail()
            h.online = true
            h.recovery.onConnectivityChanged(true)
        }
        h.advance(60_000)
        verify(h.player, times(5)).prepare()
        assertTrue(h.recovery.isExhausted)
        assertFalse(h.recovery.isRecovering)
    }

    @Test
    fun pollSeeingValidationBeforeTheCallbackOnlySpendsOneAttempt() {
        val h = Harness()
        h.online = false
        h.fail()
        h.advance(1_000)
        h.online = true
        h.advance(1_000)
        h.fail()
        h.recovery.onConnectivityChanged(true)
        h.advance(2_499)
        verify(h.player, times(1)).prepare()
        h.advance(1)
        verify(h.player, times(2)).prepare()
    }

    @Test
    fun cleanStopsAndDelayedRetriesShareTheBudgetUntilHealthyPlayback() {
        val h = Harness()
        repeat(10) {
            h.online = false
            h.state = Player.STATE_IDLE
            h.error = null
            h.recovery.onEvents(h.player, mock())
            h.online = true
            h.recovery.onConnectivityChanged(true)
            if (it == 0) {
                h.fail()
                h.advance(2_499)
                verify(h.player, times(1)).prepare()
                h.advance(1)
                verify(h.player, times(2)).prepare()
            }
        }
        verify(h.player, times(5)).prepare()
        assertTrue(h.recovery.isExhausted)

        h.state = Player.STATE_READY
        h.playing = true
        h.recovery.onEvents(h.player, mock())
        h.advance(30_000)
        h.playing = false
        h.fail()
        h.advance(1_000)
        verify(h.player, times(6)).prepare()
    }

    @Test
    fun permanentHttp403AndDecodingErrorsAreNeverRetried() {
        val h = Harness()
        val forbidden = HttpDataSource.InvalidResponseCodeException(
            403, "Forbidden", null, emptyMap(), DataSpec(android.net.Uri.parse("https://example.com/vod.m3u8")), ByteArray(0),
        )
        h.state = Player.STATE_IDLE
        h.error = PlaybackException("sub only", forbidden, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        h.recovery.onPlayerError(h.error!!)
        h.advance(60_000)

        h.online = false
        h.recovery.onConnectivityChanged(false)
        h.online = true
        h.recovery.onConnectivityChanged(true)
        h.advance(60_000)

        h.fail(PlaybackException.ERROR_CODE_DECODING_FAILED)
        h.advance(60_000)

        verify(h.player, never()).prepare()
    }

    @Test
    fun inactiveSourceAndCastAndEndedVodAreNeverRetried() {
        val h = Harness(active = false)
        h.fail()
        h.advance(60_000)
        verify(h.player, never()).prepare()

        h.recovery.startSource(true)
        h.remote = true
        h.fail()
        h.advance(60_000)
        verify(h.player, never()).prepare()

        h.remote = false
        h.state = Player.STATE_ENDED
        h.online = false
        h.recovery.onConnectivityChanged(false)
        h.online = true
        h.recovery.onConnectivityChanged(true)
        verify(h.player, never()).prepare()
    }

    @Test
    fun healthyPlaybackRestoresBudgetAndOutageReturnGrantsOneExtraEpisodeAfterExhaustion() {
        val h = Harness()
        for (delay in listOf(1_000L, 2_500L, 5_000L, 10_000L, 20_000L)) {
            h.fail()
            h.advance(delay)
        }
        verify(h.player, times(5)).prepare()
        // Exhausted: another transient failure without outage does not retry
        h.fail()
        h.advance(60_000)
        verify(h.player, times(5)).prepare()
        assertFalse(h.recovery.isRecovering)

        // Observed offline -> online grants one fresh recovery episode
        h.online = false
        h.recovery.onConnectivityChanged(false)
        h.online = true
        h.recovery.onConnectivityChanged(true)
        h.advance(1_000)
        verify(h.player, times(6)).prepare()

        // 30s of healthy playback restores budget
        h.state = Player.STATE_READY
        h.error = null
        h.playing = true
        h.recovery.onEvents(h.player, mock())
        h.advance(30_000)
        h.playing = false
        h.fail()
        h.advance(1_000)
        verify(h.player, times(7)).prepare()
    }

    @Test
    fun exhaustedAndPermanentErrorsTerminateWithoutResettingRetryBudget() {
        val h = Harness()
        for (delay in listOf(1_000L, 2_500L, 5_000L, 10_000L, 20_000L)) {
            h.fail()
            h.advance(delay)
        }
        assertTrue(h.recovery.isExhausted)
        assertFalse(h.recovery.isRecovering)
        verify(h.player, times(5)).prepare()

        // Once retries are exhausted, foreground must not schedule unbounded prepare() calls;
        // only show error (after one-time token fallback if eligible).
        assertEquals(
            VodForegroundErrorPolicy.Action.SHOW_ERROR_STOPPED,
            VodForegroundErrorPolicy.decide(responseCode = 500, skipAccessToken = 2, shouldRetryTokenFallback = false),
        )
        assertEquals(
            VodForegroundErrorPolicy.Action.SHOW_ERROR_STOPPED,
            VodForegroundErrorPolicy.decide(responseCode = 404, skipAccessToken = 2, shouldRetryTokenFallback = false),
        )
        assertEquals(
            VodForegroundErrorPolicy.Action.SHOW_SUBSCRIBERS_ONLY,
            VodForegroundErrorPolicy.decide(responseCode = 403, skipAccessToken = 2, shouldRetryTokenFallback = false),
        )
        // Decoder / non-HTTP permanent errors (responseCode == 0) never trigger token fallback or retries.
        assertEquals(
            VodForegroundErrorPolicy.Action.SHOW_ERROR_STOPPED,
            VodForegroundErrorPolicy.decide(responseCode = 0, skipAccessToken = 1, shouldRetryTokenFallback = true),
        )
        assertEquals(
            VodForegroundErrorPolicy.Action.SHOW_ERROR_STOPPED,
            VodForegroundErrorPolicy.decide(responseCode = 0, skipAccessToken = 2, shouldRetryTokenFallback = true),
        )

        // One-time access token fallback is preserved for HTTP errors when shouldRetryTokenFallback is true.
        assertEquals(
            VodForegroundErrorPolicy.Action.RETRY_WITH_TOKEN,
            VodForegroundErrorPolicy.decide(responseCode = 403, skipAccessToken = 1, shouldRetryTokenFallback = true),
        )
        assertEquals(
            VodForegroundErrorPolicy.Action.RETRY_WITHOUT_TOKEN,
            VodForegroundErrorPolicy.decide(responseCode = 403, skipAccessToken = 2, shouldRetryTokenFallback = true),
        )

        // Permanent 404 never schedules retries even if connectivity flaps afterwards.
        val notFound = HttpDataSource.InvalidResponseCodeException(
            404, "Not Found", null, emptyMap(), DataSpec(android.net.Uri.parse("https://example.com/vod.m3u8")), ByteArray(0),
        )
        h.state = Player.STATE_IDLE
        h.error = PlaybackException("not found", notFound, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        h.recovery.onPlayerError(h.error!!)
        h.online = false
        h.recovery.onConnectivityChanged(false)
        h.online = true
        h.recovery.onConnectivityChanged(true)
        h.advance(60_000)
        verify(h.player, times(5)).prepare()
    }

    @Test
    fun cleanStopWhileOfflineMarksOutageEvenIfServiceConnectivityCallbackLags() {
        val h = Harness()
        // Foreground onNetworkLost() stops player cleanly while networkAvailable() is already false,
        // before PlaybackService's ConnectivityManager callback delivers onConnectivityChanged(false).
        h.online = false
        h.state = Player.STATE_IDLE
        h.error = null
        h.recovery.onEvents(h.player, mock())

        h.online = true
        h.recovery.onConnectivityChanged(true)
        verify(h.player, times(1)).prepare()
    }

    @Test
    fun foregroundTokenFallbackGuardsPausedPlaybackStaleSourcesAndTerminalToastWording() {
        // Paused playback (playWhenReady = false) must never trigger token fallback that restarts playback.
        assertEquals(
            VodForegroundErrorPolicy.Action.SHOW_SUBSCRIBERS_ONLY,
            VodForegroundErrorPolicy.decide(
                responseCode = 403,
                skipAccessToken = 1,
                shouldRetryTokenFallback = true,
                playWhenReady = false,
                ownsSource = true,
            ),
        )
        assertEquals(
            VodForegroundErrorPolicy.Action.SHOW_ERROR_STOPPED,
            VodForegroundErrorPolicy.decide(
                responseCode = 500,
                skipAccessToken = 2,
                shouldRetryTokenFallback = true,
                playWhenReady = false,
                ownsSource = true,
            ),
        )

        // Stale or unowned sources are ignored completely (neither retrying nor showing a toast).
        assertEquals(
            VodForegroundErrorPolicy.Action.IGNORE,
            VodForegroundErrorPolicy.decide(
                responseCode = 403,
                skipAccessToken = 2,
                shouldRetryTokenFallback = true,
                playWhenReady = true,
                ownsSource = false,
            ),
        )
        assertNull(VodForegroundErrorPolicy.toastMessageRes(VodForegroundErrorPolicy.Action.IGNORE))
        assertNull(VodForegroundErrorPolicy.toastMessageRes(VodForegroundErrorPolicy.Action.RETRY_WITH_TOKEN))
        assertNull(VodForegroundErrorPolicy.toastMessageRes(VodForegroundErrorPolicy.Action.RETRY_WITHOUT_TOKEN))

        // Source ownership check verifies controller, video type, local route, MediaItem, and request IDs.
        assertTrue(
            VodForegroundErrorPolicy.ownsErrorSource(
                isCurrentController = true,
                isVideoType = true,
                isRemotePlayback = false,
                sameMediaItem = true,
                capturedRequest = "req-1",
                currentRequest = "req-1",
                serviceRequest = "req-1",
            ),
        )
        assertFalse(
            VodForegroundErrorPolicy.ownsErrorSource(
                isCurrentController = true,
                isVideoType = true,
                isRemotePlayback = false,
                sameMediaItem = false,
                capturedRequest = "req-1",
                currentRequest = "req-1",
                serviceRequest = "req-1",
            ),
        )
        assertFalse(
            VodForegroundErrorPolicy.ownsErrorSource(
                isCurrentController = true,
                isVideoType = true,
                isRemotePlayback = false,
                sameMediaItem = true,
                capturedRequest = "req-1",
                currentRequest = "req-2",
                serviceRequest = "req-1",
            ),
        )
        assertFalse(
            VodForegroundErrorPolicy.ownsErrorSource(
                isCurrentController = true,
                isVideoType = true,
                isRemotePlayback = false,
                sameMediaItem = true,
                capturedRequest = "req-1",
                currentRequest = "req-1",
                serviceRequest = "req-other",
            ),
        )
        assertFalse(
            VodForegroundErrorPolicy.ownsErrorSource(
                isCurrentController = true,
                isVideoType = true,
                isRemotePlayback = false,
                sameMediaItem = true,
                capturedRequest = null,
                currentRequest = null,
                serviceRequest = null,
            ),
        )

        // Terminal VoD error toast uses stopped wording and does NOT falsely claim to be retrying.
        val terminalRes = VodForegroundErrorPolicy.toastMessageRes(VodForegroundErrorPolicy.Action.SHOW_ERROR_STOPPED)
        assertEquals(R.string.player_error_stopped, terminalRes)
        val terminalText = RuntimeEnvironment.getApplication().getString(terminalRes!!)
        assertFalse(
            "Terminal VoD error toast must not falsely say retrying: '$terminalText'",
            terminalText.contains("retrying", ignoreCase = true),
        )
    }

    @Test
    fun delayedAsyncTokenFallbackIsDroppedAfterUserPauseOrStreamSwitch() {
        val scheduled = PendingVodTokenFallback(
            generation = 1L,
            videoId = "vod-123",
            sourceRequest = "req-1",
        )

        // Matching active local VoD still playing -> allowed to apply fallback.
        assertTrue(
            VodForegroundErrorPolicy.shouldApplyTokenFallback(
                pending = scheduled,
                currentGeneration = 1L,
                currentVideoId = "vod-123",
                currentSourceRequest = "req-1",
                isCurrentController = true,
                isVideoType = true,
                isRemotePlayback = false,
                playWhenReady = true,
                userPausedSinceScheduled = false,
            ),
        )

        // Delayed fallback arriving after user paused (playWhenReady = false) -> dropped without unpausing.
        assertFalse(
            VodForegroundErrorPolicy.shouldApplyTokenFallback(
                pending = scheduled,
                currentGeneration = 1L,
                currentVideoId = "vod-123",
                currentSourceRequest = "req-1",
                isCurrentController = true,
                isVideoType = true,
                isRemotePlayback = false,
                playWhenReady = false,
                userPausedSinceScheduled = false,
            ),
        )
        assertFalse(
            VodForegroundErrorPolicy.shouldApplyTokenFallback(
                pending = scheduled,
                currentGeneration = 2L,
                currentVideoId = "vod-123",
                currentSourceRequest = "req-1",
                isCurrentController = true,
                isVideoType = true,
                isRemotePlayback = false,
                playWhenReady = true,
                userPausedSinceScheduled = true,
            ),
        )

        // Delayed fallback arriving after stream/video switch -> dropped without hijacking playback.
        assertFalse(
            VodForegroundErrorPolicy.shouldApplyTokenFallback(
                pending = scheduled,
                currentGeneration = 1L,
                currentVideoId = "vod-999",
                currentSourceRequest = "req-1",
                isCurrentController = true,
                isVideoType = true,
                isRemotePlayback = false,
                playWhenReady = true,
                userPausedSinceScheduled = false,
            ),
        )
        assertFalse(
            VodForegroundErrorPolicy.shouldApplyTokenFallback(
                pending = scheduled,
                currentGeneration = 1L,
                currentVideoId = "vod-123",
                currentSourceRequest = "req-2",
                isCurrentController = true,
                isVideoType = true,
                isRemotePlayback = false,
                playWhenReady = true,
                userPausedSinceScheduled = false,
            ),
        )
        assertFalse(
            VodForegroundErrorPolicy.shouldApplyTokenFallback(
                pending = scheduled,
                currentGeneration = 2L,
                currentVideoId = "vod-123",
                currentSourceRequest = "req-1",
                isCurrentController = true,
                isVideoType = true,
                isRemotePlayback = false,
                playWhenReady = true,
                userPausedSinceScheduled = false,
            ),
        )

        // Delayed fallback arriving after closing player, switching to live/Cast, or empty sourceRequest -> dropped.
        assertFalse(
            VodForegroundErrorPolicy.shouldApplyTokenFallback(
                pending = scheduled,
                currentGeneration = 1L,
                currentVideoId = "vod-123",
                currentSourceRequest = "req-1",
                isCurrentController = false,
                isVideoType = true,
                isRemotePlayback = false,
                playWhenReady = true,
                userPausedSinceScheduled = false,
            ),
        )
        assertFalse(
            VodForegroundErrorPolicy.shouldApplyTokenFallback(
                pending = scheduled,
                currentGeneration = 1L,
                currentVideoId = "vod-123",
                currentSourceRequest = "req-1",
                isCurrentController = true,
                isVideoType = false,
                isRemotePlayback = false,
                playWhenReady = true,
                userPausedSinceScheduled = false,
            ),
        )
        assertFalse(
            VodForegroundErrorPolicy.shouldApplyTokenFallback(
                pending = scheduled,
                currentGeneration = 1L,
                currentVideoId = "vod-123",
                currentSourceRequest = "req-1",
                isCurrentController = true,
                isVideoType = true,
                isRemotePlayback = true,
                playWhenReady = true,
                userPausedSinceScheduled = false,
            ),
        )
        assertFalse(
            VodForegroundErrorPolicy.shouldApplyTokenFallback(
                pending = scheduled.copy(sourceRequest = null),
                currentGeneration = 1L,
                currentVideoId = "vod-123",
                currentSourceRequest = null,
                isCurrentController = true,
                isVideoType = true,
                isRemotePlayback = false,
                playWhenReady = true,
                userPausedSinceScheduled = false,
            ),
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun clearingPendingFallbackOnPausePreventsDelayedIntegrityCallbackFromResumingPlayback() {
        val testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        try {
            runTest(testDispatcher) {
                val playerRepository = mock<PlayerRepository>()
                wheneverBlocking {
                    playerRepository.loadVideoPlaylistUrl(anyOrNull(), any(), anyOrNull(), anyOrNull(), anyOrNull(), any())
                }.thenThrow(RuntimeException("failed integrity check"))

                val viewModel = PlayerViewModel(
                    graphQLRepository = mock(),
                    helixRepository = mock(),
                    localFollowsChannel = mock(),
                    shownNotificationsRepository = mock(),
                    notificationUsersRepository = mock(),
                    translateAllMessagesUsersRepository = mock(),
                    httpEngine = null,
                    cronetEngine = null,
                    cronetExecutor = mock(),
                    okHttpClient = OkHttpClient(),
                    playerRepository = playerRepository,
                    bookmarksRepository = mock(),
                    offlineRepository = mock(),
                )

                val scheduled = PendingVodTokenFallback(
                    generation = 1L,
                    videoId = "vod-123",
                    sourceRequest = "req-1",
                )

                // Token-fallback loadVideo fails integrity check and captures the fallback context.
                viewModel.loadVideo(
                    networkLibrary = "OkHttp",
                    gqlHeaders = emptyMap(),
                    videoId = "vod-123",
                    playerType = "channel_home_live",
                    supportedCodecs = "h264",
                    enableIntegrity = true,
                    tokenFallback = scheduled,
                )
                advanceUntilIdle()

                assertEquals("refreshVideo", viewModel.integrity.value)
                assertEquals(scheduled, viewModel.integrityVideoTokenFallback)
                assertTrue(viewModel.integrityVideoIsTokenFallback)

                // 1. User pauses before the delayed integrity callback arrives: activeVodTokenFallback
                // is cleared to null and generation/paused state are invalidated.
                val decisionAfterPause = VodForegroundErrorPolicy.resolveIntegrityCallback(
                    isTokenFallbackRequest = viewModel.integrityVideoIsTokenFallback,
                    capturedFallback = viewModel.integrityVideoTokenFallback,
                    activeFallback = null,
                    canApplyFallback = { fallback ->
                        VodForegroundErrorPolicy.shouldApplyTokenFallback(
                            pending = fallback,
                            currentGeneration = 2L,
                            currentVideoId = "vod-123",
                            currentSourceRequest = "req-1",
                            isCurrentController = true,
                            isVideoType = true,
                            isRemotePlayback = false,
                            playWhenReady = false,
                            userPausedSinceScheduled = true,
                        )
                    },
                )
                assertFalse(
                    "Delayed integrity callback must abort when pause cleared activeVodTokenFallback",
                    decisionAfterPause.shouldLoadVideo,
                )
                assertNull(decisionAfterPause.tokenFallback)

                // 2. Even if playback was still active when the integrity callback fired, the decision
                // must pass the captured non-null fallback into loadVideo so the videoResult guard
                // can never be bypassed with null if the user pauses while the reload is in flight.
                val decisionWhilePlaying = VodForegroundErrorPolicy.resolveIntegrityCallback(
                    isTokenFallbackRequest = viewModel.integrityVideoIsTokenFallback,
                    capturedFallback = viewModel.integrityVideoTokenFallback,
                    activeFallback = scheduled,
                    canApplyFallback = { fallback ->
                        VodForegroundErrorPolicy.shouldApplyTokenFallback(
                            pending = fallback,
                            currentGeneration = 1L,
                            currentVideoId = "vod-123",
                            currentSourceRequest = "req-1",
                            isCurrentController = true,
                            isVideoType = true,
                            isRemotePlayback = false,
                            playWhenReady = true,
                            userPausedSinceScheduled = false,
                        )
                    },
                )
                assertTrue(decisionWhilePlaying.shouldLoadVideo)
                assertEquals(scheduled, decisionWhilePlaying.tokenFallback)

                wheneverBlocking {
                    playerRepository.loadVideoPlaylistUrl(anyOrNull(), any(), anyOrNull(), anyOrNull(), anyOrNull(), any())
                }.thenReturn("https://example.com/vod-fallback.m3u8" to emptyList())

                viewModel.loadVideo(
                    networkLibrary = "OkHttp",
                    gqlHeaders = emptyMap(),
                    videoId = "vod-123",
                    playerType = "channel_home_live",
                    supportedCodecs = "h264",
                    enableIntegrity = true,
                    tokenFallback = decisionWhilePlaying.tokenFallback,
                )
                advanceUntilIdle()

                assertEquals("https://example.com/vod-fallback.m3u8", viewModel.videoResult.value)
                assertEquals(
                    "Reloaded videoResult must retain non-null tokenFallback so pause guard cannot be bypassed",
                    scheduled,
                    viewModel.videoResultTokenFallback,
                )

                // 3. Normal non-fallback integrity refresh (no token fallback scheduled) still proceeds.
                val nonFallbackDecision = VodForegroundErrorPolicy.resolveIntegrityCallback(
                    isTokenFallbackRequest = false,
                    capturedFallback = null,
                    activeFallback = null,
                    canApplyFallback = { false },
                )
                assertTrue(nonFallbackDecision.shouldLoadVideo)
                assertNull(nonFallbackDecision.tokenFallback)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun gamesListIntegrityRefreshBeforeTokenFallbackAndPauseAbortsInsteadOfReloading() {
        val testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        try {
            runTest(testDispatcher) {
                val graphQLRepository = mock<GraphQLRepository>()
                wheneverBlocking {
                    graphQLRepository.loadQueryVideoMoments(anyOrNull(), any(), anyOrNull())
                }.thenThrow(RuntimeException("query unavailable"))
                wheneverBlocking {
                    graphQLRepository.loadVideoGames(anyOrNull(), any(), anyOrNull())
                }.thenReturn(VideoGamesResponse(errors = listOf(Error(message = "failed integrity check"))))

                val viewModel = PlayerViewModel(
                    graphQLRepository = graphQLRepository,
                    helixRepository = mock(),
                    localFollowsChannel = mock(),
                    shownNotificationsRepository = mock(),
                    notificationUsersRepository = mock(),
                    translateAllMessagesUsersRepository = mock(),
                    httpEngine = null,
                    cronetEngine = null,
                    cronetExecutor = mock(),
                    okHttpClient = OkHttpClient(),
                    playerRepository = mock(),
                    bookmarksRepository = mock(),
                    offlineRepository = mock(),
                )

                // 1. Games-list request triggers "refreshVideo" BEFORE any token fallback starts.
                viewModel.loadGamesList(
                    videoId = "vod-123",
                    networkLibrary = "OkHttp",
                    gqlHeaders = emptyMap(),
                    enableIntegrity = true,
                )
                advanceUntilIdle()

                assertEquals("refreshVideo", viewModel.integrity.value)
                assertFalse(viewModel.integrityVideoIsTokenFallback)
                assertNull(viewModel.integrityVideoTokenFallback)
                assertTrue(viewModel.integrityVideoRefreshPending)
                val capturedPauseEpoch = viewModel.integrityVideoPauseEpoch

                // 2. A token fallback starts, then the user pauses (clearing activeVodTokenFallback
                // and advancing vodPauseEpoch). Even with (isTokenFallbackRequest=false,
                // capturedFallback=null, activeFallback=null), the delayed callback MUST abort.
                val scheduled = PendingVodTokenFallback(
                    generation = 1L,
                    videoId = "vod-123",
                    sourceRequest = "req-1",
                )
                viewModel.recordVodPause()
                val decisionAfterPause = VodForegroundErrorPolicy.resolveIntegrityCallback(
                    isTokenFallbackRequest = viewModel.integrityVideoIsTokenFallback,
                    capturedFallback = viewModel.integrityVideoTokenFallback,
                    activeFallback = null,
                    canApplyFallback = { false },
                    isPlaybackPaused = true,
                    capturedPauseEpoch = capturedPauseEpoch,
                    currentPauseEpoch = viewModel.vodPauseEpoch,
                )
                assertFalse(
                    "Delayed games-list refreshVideo callback must abort after pause instead of unpausing playback",
                    decisionAfterPause.shouldLoadVideo,
                )
                assertNull(decisionAfterPause.tokenFallback)

                // Even if playback is later unpaused, the stale pre-pause refreshVideo still aborts.
                val decisionAfterPauseThenResume = VodForegroundErrorPolicy.resolveIntegrityCallback(
                    isTokenFallbackRequest = false,
                    capturedFallback = null,
                    activeFallback = null,
                    canApplyFallback = { false },
                    isPlaybackPaused = false,
                    capturedPauseEpoch = capturedPauseEpoch,
                    currentPauseEpoch = viewModel.vodPauseEpoch,
                )
                assertFalse(
                    "Stale refreshVideo from before user pause must remain aborted when pause epoch advanced",
                    decisionAfterPauseThenResume.shouldLoadVideo,
                )
                assertNull(decisionAfterPauseThenResume.tokenFallback)

                // 3. Binding a token fallback that started while refreshVideo was pending also guards
                // against non-pause invalidation (e.g. source change clearing activeFallback to null).
                viewModel.bindPendingVideoIntegrityToTokenFallback(scheduled)
                assertTrue(viewModel.integrityVideoIsTokenFallback)
                assertEquals(scheduled, viewModel.integrityVideoTokenFallback)
                val decisionAfterSourceChange = VodForegroundErrorPolicy.resolveIntegrityCallback(
                    isTokenFallbackRequest = viewModel.integrityVideoIsTokenFallback,
                    capturedFallback = viewModel.integrityVideoTokenFallback,
                    activeFallback = null,
                    canApplyFallback = { false },
                    isPlaybackPaused = false,
                    capturedPauseEpoch = capturedPauseEpoch,
                    currentPauseEpoch = capturedPauseEpoch,
                )
                assertFalse(
                    "Pending refreshVideo bound to a cleared token fallback must abort",
                    decisionAfterSourceChange.shouldLoadVideo,
                )
                assertNull(decisionAfterSourceChange.tokenFallback)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private class Harness(active: Boolean = true) {
        val player = mock<Player>()
        var item: MediaItem? = MediaItem.fromUri("https://example.com/vod.m3u8")
        var state = Player.STATE_READY
        var error: PlaybackException? = null
        var playWhenReady = true
        var playing = false
        var remote = false
        var online = true
        val recovery: VodPlaybackRecovery

        init {
            whenever(player.currentMediaItem).thenAnswer { item }
            whenever(player.playbackState).thenAnswer { state }
            whenever(player.playerError).thenAnswer { error }
            whenever(player.playWhenReady).thenAnswer { playWhenReady }
            whenever(player.isPlaying).thenAnswer { playing }
            whenever(player.deviceInfo).thenAnswer {
                DeviceInfo.Builder(if (remote) DeviceInfo.PLAYBACK_TYPE_REMOTE else DeviceInfo.PLAYBACK_TYPE_LOCAL).build()
            }
            recovery = VodPlaybackRecovery(player, Handler(Looper.getMainLooper())) { online }
            recovery.startSource(active)
        }

        fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

        fun fail(code: Int = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) {
            state = Player.STATE_IDLE
            error = PlaybackException("network", IOException(), code)
            recovery.onPlayerError(error!!)
        }
    }
}
