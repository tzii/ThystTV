package com.github.andreyasadchy.xtra.ui.multistream

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Intent
import android.media.AudioManager
import android.view.TextureView
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.model.ui.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [28])
class MultiStreamPlayerPoolTest {

    private val appContext get() = RuntimeEnvironment.getApplication()

    private fun stream(n: Int) = Stream(
        id = "s$n",
        channelId = "c$n",
        channelLogin = "chan$n",
        channelName = "Chan$n",
    )

    private class FakeSlotPlayer : MultiStreamSlotPlayer {
        override var volume: Float = 0f
        var attachedTexture: TextureView? = null
        var loadedUrls = mutableListOf<String>()
        var appliedCaps = mutableListOf<Pair<Int, VideoQuality?>>()
        var released = false
        var liveEdgeSeeks = 0

        override fun setTextureView(textureView: TextureView?) {
            attachedTexture = textureView
        }

        override fun clearTextureView(textureView: TextureView?) {
            if (attachedTexture === textureView) attachedTexture = null
        }

        override fun applyQualitySelection(capHeightPx: Int, overrideQuality: VideoQuality?) {
            appliedCaps.add(capHeightPx to overrideQuality)
        }

        override fun loadSource(url: String) {
            loadedUrls.add(url)
        }

        override fun seekToLiveEdgeAndPrepare() {
            liveEdgeSeeks++
        }

        override fun stopAndRelease() {
            released = true
        }
    }

    private class FakeFocusController : MultiStreamAudioFocusController {
        var requestCount = 0
        var abandonCount = 0
        var granted = true

        override fun requestFocus(listener: AudioManager.OnAudioFocusChangeListener): Boolean {
            requestCount++
            return granted
        }

        override fun abandonFocus(listener: AudioManager.OnAudioFocusChangeListener) {
            abandonCount++
        }
    }

    private fun buildPool(
        createdPlayers: MutableList<FakeSlotPlayer>,
        focusController: FakeFocusController = FakeFocusController(),
        requestAudioFocus: Boolean = true,
        handleNoisy: Boolean = true,
        onPermanentLoss: () -> Unit = {},
        onNoisy: () -> Unit = {},
        onRegisterNoisy: (BroadcastReceiver) -> Unit = {},
        onUnregisterNoisy: (BroadcastReceiver) -> Unit = {},
    ): MultiStreamPlayerPool {
        return MultiStreamPlayerPool(
            context = appContext,
            callbacks = object : MultiStreamPlayerPool.Callbacks {
                override fun onPlaybackStateChanged(slotIndex: Int, state: SlotPlaybackState) = Unit
                override fun onQualitiesAvailable(slotIndex: Int, qualities: List<VideoQuality>) = Unit
                override fun onEffectiveQualityChanged(slotIndex: Int, label: String?) = Unit
                override fun onVideoSizeChanged(slotIndex: Int, aspectRatio: Float) = Unit
                override fun onSlotError(slotIndex: Int, errorKind: SlotErrorKind, detail: String?) = Unit
                override fun onPermanentAudioFocusLost() = onPermanentLoss()
                override fun onAudioBecomingNoisy() = onNoisy()
            },
            playerFactory = { _, _ -> FakeSlotPlayer().also(createdPlayers::add) },
            audioFocusController = focusController,
            shouldRequestAudioFocus = { requestAudioFocus },
            shouldHandleNoisyAudio = { handleNoisy },
            masterVolumeProvider = { 0.8f },
            registerNoisyReceiver = onRegisterNoisy,
            unregisterNoisyReceiver = onUnregisterNoisy,
        )
    }

    @Test
    fun `transient audio focus loss and ducking restore cleanly on GAIN without permanent mute`() {
        val players = mutableListOf<FakeSlotPlayer>()
        val focus = FakeFocusController()
        var permanentLosses = 0
        val pool = buildPool(players, focus, onPermanentLoss = { permanentLosses++ })
        pool.start()

        val state = MultiStreamUiState(
            mode = MultiStreamMode.TWO,
            activeAudioSlotIndex = 0,
            slots = listOf(
                MultiStreamSlot(0, stream(1), SlotPlaybackState.PLAYING, resolvedPlaylistUrl = "https://u/1.m3u8", reloadToken = 1L),
                MultiStreamSlot(1, stream(2), SlotPlaybackState.PLAYING, resolvedPlaylistUrl = "https://u/2.m3u8", reloadToken = 2L),
                MultiStreamSlot(2),
                MultiStreamSlot(3),
            ),
        )
        val views = List(4) { TextureView(appContext) }
        pool.sync(state) { views[it] }

        assertEquals(0.8f, players[0].volume, 0.001f)
        assertEquals(0f, players[1].volume, 0.001f)
        assertEquals(1, focus.requestCount)
        assertEquals(0, focus.abandonCount)

        // Transient loss (call / assistant): silences hardware volume, keeps focus request alive, does NOT mute user state.
        pool.audioFocusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(0f, players[0].volume, 0.001f)
        assertEquals(0, permanentLosses)
        assertEquals(0, focus.abandonCount)

        // Subsequent sync during transient loss keeps focus alive and volume 0.
        pool.sync(state) { views[it] }
        assertEquals(0f, players[0].volume, 0.001f)
        assertEquals(0, focus.abandonCount)

        // GAIN restores full master volume automatically.
        pool.audioFocusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(0.8f, players[0].volume, 0.001f)
        assertEquals(0f, players[1].volume, 0.001f)

        // Ducking drops volume to 25% of master, then GAIN restores 100%.
        pool.audioFocusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(0.2f, players[0].volume, 0.001f)
        pool.audioFocusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(0.8f, players[0].volume, 0.001f)

        // Permanent loss abandons focus and notifies callback to mute user state.
        pool.audioFocusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(0f, players[0].volume, 0.001f)
        assertEquals(1, permanentLosses)
        assertEquals(1, focus.abandonCount)

        pool.releaseAll()
    }

    @Test
    fun `becoming noisy receiver mutes when enabled and unregisters on releaseAll`() {
        val players = mutableListOf<FakeSlotPlayer>()
        var registeredReceiver: BroadcastReceiver? = null
        var unregistered = false
        var noisyCalls = 0
        val pool = buildPool(
            createdPlayers = players,
            handleNoisy = true,
            onNoisy = { noisyCalls++ },
            onRegisterNoisy = { registeredReceiver = it },
            onUnregisterNoisy = { unregistered = true },
        )
        pool.start()
        assertNotNull(registeredReceiver)

        registeredReceiver!!.onReceive(appContext, Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        assertEquals(1, noisyCalls)

        pool.releaseAll()
        assertTrue(unregistered)
    }

    @Test
    fun `swapping tiles reuses existing live players and moves TextureViews without releasing`() {
        val players = mutableListOf<FakeSlotPlayer>()
        val pool = buildPool(players)
        pool.start()

        val s0 = MultiStreamSlot(0, stream(1), SlotPlaybackState.PLAYING, resolvedPlaylistUrl = "https://u/1.m3u8", reloadToken = 1L)
        val s1 = MultiStreamSlot(1, stream(2), SlotPlaybackState.PLAYING, resolvedPlaylistUrl = "https://u/2.m3u8", reloadToken = 2L)
        val views = List(4) { TextureView(appContext) }

        val initial = MultiStreamUiState(
            mode = MultiStreamMode.TWO,
            activeAudioSlotIndex = 0,
            slots = listOf(s0, s1, MultiStreamSlot(2), MultiStreamSlot(3)),
        )
        pool.sync(initial) { views[it] }
        assertEquals(2, players.size)
        assertSame(views[0], players[0].attachedTexture)
        assertSame(views[1], players[1].attachedTexture)
        assertEquals(0.8f, players[0].volume, 0.001f)
        assertEquals(0f, players[1].volume, 0.001f)

        // Swap slot 0 and slot 1 (activeAudioSlotIndex follows stream 1 to slot 1).
        val swapped = initial.copy(
            activeAudioSlotIndex = 1,
            slots = listOf(s1.copy(slotIndex = 0), s0.copy(slotIndex = 1), MultiStreamSlot(2), MultiStreamSlot(3)),
        )
        pool.sync(swapped) { views[it] }

        assertEquals("Swap must not create new ExoPlayers", 2, players.size)
        assertFalse(players[0].released)
        assertFalse(players[1].released)
        assertSame(views[1], players[0].attachedTexture)
        assertSame(views[0], players[1].attachedTexture)
        assertEquals("Audio stays on stream 1 after swap", 0.8f, players[0].volume, 0.001f)
        assertEquals(0f, players[1].volume, 0.001f)
        assertEquals(1, players[0].loadedUrls.size)
        assertEquals(1, players[1].loadedUrls.size)

        pool.releaseAll()
    }

    @Test
    fun `audio-only switches to discovered audio_only HLS rendition URL and detaches TextureView`() {
        val players = mutableListOf<FakeSlotPlayer>()
        val pool = buildPool(players)
        pool.start()

        val qualities = listOf(
            VideoQuality("720p60", "avc1", "https://u/720.m3u8", 3500, 720, 60f),
            VideoQuality("audio_only", "mp4a", "https://u/audio_only.m3u8", 128, null, null),
        )
        val views = List(4) { TextureView(appContext) }
        val videoState = MultiStreamUiState(
            mode = MultiStreamMode.TWO,
            activeAudioSlotIndex = 0,
            slots = listOf(
                MultiStreamSlot(
                    slotIndex = 0,
                    stream = stream(1),
                    playbackState = SlotPlaybackState.PLAYING,
                    resolvedPlaylistUrl = "https://u/master.m3u8",
                    availableQualities = qualities,
                    reloadToken = 1L,
                ),
                MultiStreamSlot(1),
                MultiStreamSlot(2),
                MultiStreamSlot(3),
            ),
        )
        pool.sync(videoState) { views[it] }
        assertEquals(listOf("https://u/master.m3u8"), players[0].loadedUrls)
        assertSame(views[0], players[0].attachedTexture)

        // Switch to audio-only -> switches directly to audio_only variant URL and detaches TextureView.
        val audioOnlyState = videoState.copy(
            slots = videoState.slots.toMutableList().apply {
                this[0] = this[0].copy(qualityCapHeightPx = MultiStreamQualityPolicy.CAP_AUDIO_ONLY)
            }
        )
        pool.sync(audioOnlyState) { views[it] }
        assertEquals(listOf("https://u/master.m3u8", "https://u/audio_only.m3u8"), players[0].loadedUrls)
        assertNull(players[0].attachedTexture)

        // Switch back to Auto -> restores master URL and reattaches TextureView.
        pool.sync(videoState) { views[it] }
        assertEquals("https://u/master.m3u8", players[0].loadedUrls.last())
        assertSame(views[0], players[0].attachedTexture)

        pool.releaseAll()
    }

    @Test
    fun `exact quality to Auto uncapped clears both max and min video size constraints`() {
        val exact1080 = VideoQuality("1080p60", "avc1", "https://u/1080", 6000, 1080, 60f)
        val pinned = MultiStreamPlayerPool.buildTrackSelectionParameters(
            current = TrackSelectionParameters.DEFAULT,
            capHeightPx = 1080,
            overrideQuality = exact1080,
        )
        assertTrue("Exact 1080p sets minVideoHeight", pinned.minVideoHeight >= 1064)
        assertTrue("Exact 1080p sets maxVideoHeight", pinned.maxVideoHeight <= 1096)

        val uncapped = MultiStreamPlayerPool.buildTrackSelectionParameters(
            current = pinned,
            capHeightPx = MultiStreamQualityPolicy.CAP_UNCAPPED,
            overrideQuality = null,
        )
        assertEquals("Auto uncapped must reset minVideoHeight to 0", 0, uncapped.minVideoHeight)
        assertEquals("Auto uncapped must clear maxVideoHeight", Int.MAX_VALUE, uncapped.maxVideoHeight)
        assertEquals(Int.MAX_VALUE, uncapped.maxVideoFrameRate)
    }
}
