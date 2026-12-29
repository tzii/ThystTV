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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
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
