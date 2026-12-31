package com.github.andreyasadchy.xtra.ui.player

import android.app.Application
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentPlayerBinding
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.util.C as Prefs
import com.github.andreyasadchy.xtra.util.prefs
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.SettableFuture
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [28])
class MediaPlayerQualityChangeTest {
    @Test fun `leaving stopped chat only starts video or audio without seeking the stopped player`() {
        checkSwitch("chat_only", "720p", playing = false, shouldStart = true)
        checkSwitch("chat_only", "audio_only", playing = false, shouldStart = true)
    }

    @Test fun `normal quality switches preserve both pause state and position`() {
        checkSwitch("480p", "720p", playing = false, shouldStart = false)
        checkSwitch("480p", "audio_only", playing = false, shouldStart = false)
        checkSwitch("audio_only", "720p", playing = true, shouldStart = true)
    }

    private val master = MediaItem.Builder().setMediaId("video:42").setUri("https://example.test/master.m3u8").build()
    private val auto = VideoQuality("auto")
    private val hd = VideoQuality("720p", url = "https://example.test/hd.m3u8")
    private val audio = VideoQuality("audio_only", url = "https://example.test/audio.m3u8")

    private fun vodController(item: MediaItem = master) = mock<MediaController>().also { controller ->
        whenever(controller.applicationLooper).thenReturn(Looper.getMainLooper())
        whenever(controller.deviceInfo).thenReturn(DeviceInfo.UNKNOWN)
        whenever(controller.isConnected).thenReturn(true)
        whenever(controller.currentMediaItem).thenReturn(item)
        whenever(controller.currentTracks).thenReturn(Tracks.EMPTY)
        whenever(controller.trackSelectionParameters).thenReturn(TrackSelectionParameters.Builder().build())
        whenever(controller.playbackState).thenReturn(Player.STATE_IDLE)
    }

    private fun vodScreen(controller: MediaController, retained: PlayerViewModel? = null): Pair<Media3Fragment, PlayerViewModel> {
        val fragment = spy(Media3Fragment().apply { arguments = Bundle.EMPTY })
        val vm = bindPlayer(fragment, retained).first
        doReturn(true).whenever(fragment).isAdded
        doNothing().whenever(fragment).changePlayerMode()
        doNothing().whenever(fragment).setQualityText()
        ReflectionHelpers.setField(fragment, "videoType", PlayerFragment.VIDEO)
        ReflectionHelpers.setField(fragment, "acceptedStart", true)
        ReflectionHelpers.setField(fragment, "sourceRequest", "video-42")
        ReflectionHelpers.setField(fragment, "controllerFuture", Futures.immediateFuture(controller))
        if (retained == null) {
            vm.qualities = listOf(auto, hd, audio)
            vm.quality = auto
            fragment.requireContext().prefs().edit().putString(Prefs.PLAYER_DEFAULTQUALITY, "auto")
                .putString(Prefs.PLAYER_DEFAULT_CELLULAR_QUALITY, "720p")
                .putBoolean(Prefs.PLAYER_USE_BACKGROUND_AUDIO_TRACK, true).commit()
        }
        return fragment to vm
    }

    private fun Media3Fragment.restoreQuality() {
        ReflectionHelpers.callInstanceMethod<Unit>(this, "restorePlaybackQuality")
    }

    @Test fun `idle mobile preset survives Home and recreation until this VoD is ready`() {
        val (fragment, vm) = vodScreen(vodController())
        fragment.reapplyNetworkDefaultQuality(PlayerQualityNetworkProfile.CELLULAR)
        fragment.onStop()
        assertEquals(PlayerQualityNetworkProfile.CELLULAR, vm.deferredNetworkProfile)
        assertEquals(auto, vm.quality)

        val controller = vodController()
        val (recreated, _) = vodScreen(controller, vm)
        recreated.restoreQuality()
        assertEquals(auto, vm.quality)
        whenever(controller.playbackState).thenReturn(Player.STATE_READY)
        recreated.restoreQuality()
        assertEquals(hd, vm.quality)
        assertNull(vm.deferredNetworkProfile)
        verify(controller, never()).prepare()
    }

    @Test fun `network changes without a controller use the latest preset on already ready reconnect`() {
        val (fragment, vm) = vodScreen(vodController())
        fragment.onStop()
        fragment.reapplyNetworkDefaultQuality(PlayerQualityNetworkProfile.CELLULAR)
        assertEquals(auto, vm.quality)
        assertEquals(PlayerQualityNetworkProfile.CELLULAR, vm.deferredNetworkProfile)
        fragment.reapplyNetworkDefaultQuality(PlayerQualityNetworkProfile.WIFI)
        assertEquals(PlayerQualityNetworkProfile.WIFI, vm.deferredNetworkProfile)

        val controller = vodController()
        whenever(controller.playbackState).thenReturn(Player.STATE_READY)
        whenever(controller.isConnected).thenReturn(false)
        ReflectionHelpers.setField(fragment, "controllerFuture", Futures.immediateFuture(controller))
        fragment.reapplyNetworkDefaultQuality(PlayerQualityNetworkProfile.CELLULAR)
        assertEquals(auto, vm.quality)
        whenever(controller.isConnected).thenReturn(true)
        ReflectionHelpers.setField(fragment, "acceptedStart", false)
        fragment.restoreQuality()
        assertEquals(auto, vm.quality)
        ReflectionHelpers.callInstanceMethod<Unit>(fragment, "acceptSourceStart")
        assertEquals(hd, vm.quality)
        assertNull(vm.deferredNetworkProfile)
    }

    @Test fun `a different source never consumes the stopped source mobile preset`() {
        val controller = vodController()
        val (fragment, vm) = vodScreen(controller)
        fragment.reapplyNetworkDefaultQuality(PlayerQualityNetworkProfile.CELLULAR)
        assertEquals(PlayerQualityNetworkProfile.CELLULAR, vm.deferredNetworkProfile)
        whenever(controller.sendCustomCommand(any(), any())).thenReturn(SettableFuture.create<SessionResult>())
        val newSource = SessionCommand(PlaybackService.START_VIDEO, Bundle().apply {
            putLong(PlaybackService.VIDEO_ID, 43L)
        })
        Media3Fragment::class.java.getDeclaredMethod("sendSourceCommand", SessionCommand::class.java).apply {
            isAccessible = true
        }.invoke(fragment, newSource)
        assertNull(vm.deferredNetworkProfile)
        fragment.onStop()
    }

    @Test fun `Home during a transient error keeps the original retry and its backoff`() {
        val controller = vodController()
        whenever(controller.playWhenReady).thenReturn(true)
        val (fragment, _) = vodScreen(controller)
        val failure = PlaybackException("offline", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        val servicePlayer = mock<Player>()
        whenever(servicePlayer.deviceInfo).thenReturn(DeviceInfo.UNKNOWN)
        whenever(servicePlayer.playbackState).thenReturn(Player.STATE_IDLE)
        whenever(servicePlayer.playWhenReady).thenReturn(true)
        whenever(servicePlayer.currentMediaItem).thenReturn(master)
        whenever(servicePlayer.playerError).thenReturn(failure)
        val recovery = VodPlaybackRecovery(servicePlayer, Handler(Looper.getMainLooper())) { true }
        doAnswer {
            whenever(servicePlayer.currentMediaItem).thenReturn(it.getArgument<MediaItem>(0))
            recovery.onEvents(servicePlayer, mock())
            null
        }.whenever(controller).setMediaItem(any(), any<Long>())
        recovery.startSource(true)
        recovery.onPlayerError(failure)
        val clock = shadowOf(Looper.getMainLooper())
        clock.idleFor(Duration.ofMillis(500))
        fragment.onStop()
        verify(controller, never()).setMediaItem(any(), any<Long>())
        verify(controller, never()).prepare()
        assertTrue(recovery.isRecovering)
        clock.idleFor(Duration.ofMillis(500))
        verify(servicePlayer).prepare()
        recovery.onPlayerError(failure)
        clock.idleFor(Duration.ofMillis(2499))
        verify(servicePlayer).prepare()
        clock.idleFor(Duration.ofMillis(1))
        verify(servicePlayer, times(2)).prepare()
        recovery.dispose()
    }

    @Test fun `foreground waits for the failing background audio track to recover before restoring video`() {
        val controller = vodController()
        whenever(controller.playWhenReady).thenReturn(true)
        whenever(controller.playbackState).thenReturn(Player.STATE_READY)
        val (fragment, vm) = vodScreen(controller)
        fragment.onStop()
        val swapped = argumentCaptor<MediaItem>()
        verify(controller).setMediaItem(swapped.capture(), eq(0L))
        assertEquals(audio.url, swapped.firstValue.localConfiguration?.uri.toString())
        assertTrue(vm.restoreQuality)

        val reconnected = vodController(swapped.firstValue)
        ReflectionHelpers.setField(fragment, "controllerFuture", Futures.immediateFuture(reconnected))
        fragment.restoreQuality()
        verify(reconnected, never()).setMediaItem(any(), any<Long>())
        assertTrue(vm.restoreQuality)
        whenever(reconnected.playbackState).thenReturn(Player.STATE_READY)
        fragment.restoreQuality()
        verify(reconnected).setMediaItem(eq(master), eq(0L))
        verify(reconnected, never()).prepare()
        assertFalse(vm.restoreQuality)
        assertEquals(auto, vm.quality)
    }

    @Test fun `network quality cannot rearm exhausted VoD recovery through a controller prepare`() {
        val controller = vodController()
        val (fragment, vm) = vodScreen(controller)
        val servicePlayer = mock<Player>()
        whenever(servicePlayer.deviceInfo).thenReturn(DeviceInfo.UNKNOWN)
        whenever(servicePlayer.playbackState).thenReturn(Player.STATE_IDLE)
        whenever(servicePlayer.playWhenReady).thenReturn(true)
        whenever(servicePlayer.currentMediaItem).thenReturn(master)
        val failure = PlaybackException("offline", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        whenever(servicePlayer.playerError).thenReturn(failure)
        val recovery = VodPlaybackRecovery(servicePlayer, Handler(Looper.getMainLooper())) { true }
        val service = mock<PlaybackService>(defaultAnswer = Mockito.CALLS_REAL_METHODS)
        ReflectionHelpers.setField(service, "vodRecovery", recovery)
        doAnswer { service.onControllerPrepare(); null }.whenever(controller).prepare()
        recovery.startSource(true)
        repeat(5) {
            recovery.onPlayerError(failure)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(21))
        }
        assertTrue(recovery.isExhausted)

        val prefs = fragment.requireContext().prefs()
        fragment.reapplyNetworkDefaultQuality(PlayerQualityNetworkProfile.CELLULAR)
        assertEquals(auto, vm.quality)
        // The controller can still report READY while the service is already idle.
        whenever(controller.playbackState).thenReturn(Player.STATE_READY)
        fragment.reapplyNetworkDefaultQuality(PlayerQualityNetworkProfile.CELLULAR)
        assertEquals(hd, vm.quality)
        fragment.reapplyNetworkDefaultQuality(PlayerQualityNetworkProfile.WIFI)
        assertEquals(auto, vm.quality)
        prefs.edit().putString(Prefs.PLAYER_DEFAULT_CELLULAR_QUALITY, "audio_only").commit()
        fragment.reapplyNetworkDefaultQuality(PlayerQualityNetworkProfile.CELLULAR)
        assertEquals(audio, vm.quality)
        whenever(servicePlayer.currentMediaItem).thenReturn(master.buildUpon().setUri(audio.url).build())
        recovery.onEvents(servicePlayer, mock())
        verify(controller, never()).prepare()
        assertTrue(recovery.isExhausted)

        // The viewer's retry still traverses the actual service prepare handler.
        controller.prepare()
        assertFalse(recovery.isExhausted)
        recovery.dispose()
    }

    @Test fun `Media3 quality changes keep video disabled until TV wake`() {
        val fragment = spy(Media3Fragment())
        val controller = mock<MediaController>()
        whenever(controller.deviceInfo).thenReturn(DeviceInfo.UNKNOWN)
        ReflectionHelpers.setField(fragment, "controllerFuture", Futures.immediateFuture(controller))
        checkScreenOffQualityChanges(fragment, controller)
    }

    @Test fun `ExoPlayer quality changes keep video disabled until TV wake`() {
        val fragment = spy(ExoPlayerFragment())
        val player = mock<ExoPlayer>()
        val service = mock<ExoPlayerService>()
        whenever(service.player).thenReturn(player)
        ReflectionHelpers.setField(fragment, "playbackService", service)
        checkScreenOffQualityChanges(fragment, player)
    }

    private fun bindPlayer(fragment: PlayerFragment, retained: PlayerViewModel? = null): Pair<PlayerViewModel, FragmentPlayerBinding> {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.BaseDarkTheme)
        val binding = FragmentPlayerBinding.inflate(LayoutInflater.from(context))
        val vm = retained ?: PlayerViewModel(mock(), mock(), mock(), mock(), mock(), mock(), null, null, mock(), OkHttpClient(), mock(), mock(), mock())
        doReturn(context).whenever(fragment).context
        doReturn(binding.root).whenever(fragment).view
        ReflectionHelpers.setField(fragment, "viewModel\$delegate", lazyOf(vm))
        ReflectionHelpers.setField(fragment, "_binding", binding)
        return vm to binding
    }

    private fun checkScreenOffQualityChanges(fragment: PlayerFragment, player: Player) {
        val (vm, binding) = bindPlayer(fragment)
        whenever(player.currentMediaItem).thenReturn(MediaItem.fromUri("https://example.test/master.m3u8"))
        whenever(player.currentTracks).thenReturn(Tracks.EMPTY)
        var tracks = TrackSelectionParameters.Builder().build()
        whenever(player.trackSelectionParameters).thenAnswer { tracks }
        doAnswer { tracks = it.getArgument(0); null }.whenever(player).trackSelectionParameters = any()

        fun assertSuppressed() {
            assertTrue(C.TRACK_TYPE_VIDEO in tracks.disabledTrackTypes)
            assertEquals(View.GONE, binding.playerSurface.visibility)
        }

        val auto = VideoQuality("auto")
        val hd = VideoQuality("720p", url = "https://example.test/hd.m3u8")
        vm.qualities = listOf(auto, hd)
        fragment.setTvScreenOffVideoDisabled(true)
        fragment.changeQuality(VideoQuality("audio_only"))
        assertSuppressed()
        fragment.changeQuality(auto)
        assertSuppressed()
        fragment.changeQuality(hd)
        assertSuppressed()
        vm.qualities = listOf(hd)
        fragment.changeQuality(hd)
        assertSuppressed()
        fragment.setTvScreenOffVideoDisabled(false)
        assertFalse(C.TRACK_TYPE_VIDEO in tracks.disabledTrackTypes)
        assertEquals(View.VISIBLE, binding.playerSurface.visibility)
        assertEquals(hd, vm.quality)

        fragment.setTvScreenOffVideoDisabled(true)
        fragment.changeQuality(VideoQuality("audio_only"))
        fragment.setTvScreenOffVideoDisabled(false)
        assertSuppressed()
    }

    @Test fun `platform player cannot reattach a display on a quality change during TV screen off`() {
        val player = mock<MediaPlayer>()
        val service = mock<MediaPlayerService>()
        whenever(service.player).thenReturn(player)
        val fragment = spy(MediaPlayerFragment())
        val (_, binding) = bindPlayer(fragment)
        ReflectionHelpers.setField(fragment, "playbackService", service)
        ReflectionHelpers.setField(fragment, "surfaceCreated", true)
        fragment.setTvScreenOffVideoDisabled(true)
        fragment.changeQuality(VideoQuality("720p", url = "https://example.test/hd.m3u8"))
        verify(player, never()).setDisplay(binding.playerSurface.holder)
        assertEquals(View.GONE, binding.playerSurface.visibility)
        fragment.setTvScreenOffVideoDisabled(false)
        verify(player).setDisplay(binding.playerSurface.holder)
        assertEquals(View.VISIBLE, binding.playerSurface.visibility)
    }

    private fun checkSwitch(from: String, to: String, playing: Boolean, shouldStart: Boolean) {
        val player: MediaPlayer = mock()
        val service: MediaPlayerService = mock()
        whenever(service.player).thenReturn(player)
        whenever(player.isPlaying).thenReturn(playing)
        whenever(player.currentPosition).thenReturn(42000)
        val fragment = Mockito.mock(MediaPlayerFragment::class.java,
            Mockito.withSettings().useConstructor().defaultAnswer(Mockito.CALLS_REAL_METHODS))
        val (vm, _) = bindPlayer(fragment)
        vm.quality = VideoQuality(from)
        ReflectionHelpers.setField(fragment, "playbackService", service)

        fragment.changeQuality(VideoQuality(to, url = "https://example.test/$to.m3u8"))

        verify(service).startOnPrepared = shouldStart
        if (from == "chat_only") verify(player, never()).currentPosition
        verify(service).seekPosition = if (from == "chat_only") null else 42000L
        verify(player).prepareAsync()
    }
}
