package com.github.andreyasadchy.xtra.ui.player

import android.app.Application
import android.media.MediaPlayer
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentPlayerBinding
import com.github.andreyasadchy.xtra.model.VideoQuality
import okhttp3.OkHttpClient
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.util.ReflectionHelpers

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

    private fun checkSwitch(from: String, to: String, playing: Boolean, shouldStart: Boolean) {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.BaseDarkTheme)
        val vm = PlayerViewModel(mock(), mock(), mock(), mock(), mock(), mock(), null, null, mock(), OkHttpClient(), mock(), mock(), mock())
        vm.quality = VideoQuality(from)
        val player: MediaPlayer = mock()
        val service: MediaPlayerService = mock()
        whenever(service.player).thenReturn(player)
        whenever(player.isPlaying).thenReturn(playing)
        whenever(player.currentPosition).thenReturn(42000)
        val fragment = Mockito.mock(MediaPlayerFragment::class.java,
            Mockito.withSettings().useConstructor().defaultAnswer(Mockito.CALLS_REAL_METHODS))
        doReturn(context).whenever(fragment).context
        ReflectionHelpers.setField(fragment, "viewModel\$delegate", lazyOf(vm))
        ReflectionHelpers.setField(fragment, "playbackService", service)
        ReflectionHelpers.setField(fragment, "_binding", FragmentPlayerBinding.inflate(LayoutInflater.from(context)))

        fragment.changeQuality(VideoQuality(to, url = "https://example.test/$to.m3u8"))

        verify(service).startOnPrepared = shouldStart
        if (from == "chat_only") verify(player, never()).currentPosition
        verify(service).seekPosition = if (from == "chat_only") null else 42000L
        verify(player).prepareAsync()
    }
}
