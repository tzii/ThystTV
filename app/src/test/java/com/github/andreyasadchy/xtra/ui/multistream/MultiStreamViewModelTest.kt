package com.github.andreyasadchy.xtra.ui.multistream

import androidx.lifecycle.SavedStateHandle
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.model.ui.Stream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MultiStreamViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var fakeResolver: FakeMultiStreamResolver
    private lateinit var viewModel: MultiStreamViewModel
    private var fakeClockMs = 1_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakeClockMs = 1_000L
        fakeResolver = FakeMultiStreamResolver()
        viewModel = MultiStreamViewModel(fakeResolver, SavedStateHandle()) { fakeClockMs }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun sampleStream(n: Int) = Stream(
        id = "stream-$n",
        channelId = "chan-$n",
        channelLogin = "streamer$n",
        channelName = "Streamer$n",
        gameName = "Game $n",
        title = "Live Title $n",
        viewerCount = 1000 * n,
    )

    private fun assertSingleActiveAudioInvariant(state: MultiStreamUiState) {
        val audibleCount = state.visibleSlots.count { state.isSlotAudible(it.slotIndex) }
        assertTrue("At most one visible slot may be audible, was $audibleCount", audibleCount <= 1)
        if (state.isAllMuted) {
            assertEquals(0, audibleCount)
        } else if (state.populatedVisibleCount > 0) {
            assertEquals(1, audibleCount)
            assertTrue(state.slots[state.activeAudioSlotIndex].isPopulated)
        }
    }

    @Test
    fun `initialize places initial stream in slot 0 and is idempotent across config changes`() = runTest {
        val s1 = sampleStream(1)
        val s2 = sampleStream(2)

        viewModel.initialize(s1)
        advanceUntilIdle()
        assertEquals("streamer1", viewModel.uiState.value.slots[0].stream?.channelLogin)
        assertEquals("https://usher.test/streamer1.m3u8", viewModel.uiState.value.slots[0].resolvedPlaylistUrl)
        assertEquals(1, fakeResolver.resolveCalls["streamer1"])

        // Simulated activity recreation calling initialize() again must not wipe or re-resolve.
        viewModel.initialize(s2)
        advanceUntilIdle()
        assertEquals("streamer1", viewModel.uiState.value.slots[0].stream?.channelLogin)
        assertEquals(1, fakeResolver.resolveCalls["streamer1"])
        assertSingleActiveAudioInvariant(viewModel.uiState.value)
    }

    @Test
    fun `add replace swap and remove slots maintain audio focus and prevent duplicate channels`() = runTest {
        val s1 = sampleStream(1)
        val s2 = sampleStream(2)
        val s3 = sampleStream(3)

        viewModel.setSlotStream(0, s1)
        viewModel.setSlotStream(1, s2)
        advanceUntilIdle()

        assertEquals(0, viewModel.uiState.value.activeAudioSlotIndex)
        assertTrue(viewModel.uiState.value.isSlotAudible(0))
        assertFalse(viewModel.uiState.value.isSlotAudible(1))
        assertSingleActiveAudioInvariant(viewModel.uiState.value)

        // Assigning already-open s1 into slot 1 swaps rather than creating duplicate decoder.
        viewModel.setSlotStream(1, s1)
        advanceUntilIdle()
        assertEquals("streamer2", viewModel.uiState.value.slots[0].stream?.channelLogin)
        assertEquals("streamer1", viewModel.uiState.value.slots[1].stream?.channelLogin)
        assertEquals(1, viewModel.uiState.value.activeAudioSlotIndex)
        assertSingleActiveAudioInvariant(viewModel.uiState.value)

        // Explicit swap keeps audio focus attached to streamer1 (moving from slot 1 -> slot 0).
        viewModel.swapSlots(0, 1)
        assertEquals("streamer1", viewModel.uiState.value.slots[0].stream?.channelLogin)
        assertEquals("streamer2", viewModel.uiState.value.slots[1].stream?.channelLogin)
        assertEquals(0, viewModel.uiState.value.activeAudioSlotIndex)
        assertSingleActiveAudioInvariant(viewModel.uiState.value)

        // Replace slot 1 with s3 keeps audio on slot 0.
        viewModel.setSlotStream(1, s3)
        advanceUntilIdle()
        assertEquals("streamer3", viewModel.uiState.value.slots[1].stream?.channelLogin)
        assertEquals(0, viewModel.uiState.value.activeAudioSlotIndex)
        assertSingleActiveAudioInvariant(viewModel.uiState.value)

        // Removing the active audio slot (0) transfers audio focus cleanly to remaining slot 1.
        viewModel.removeSlot(0)
        assertTrue(viewModel.uiState.value.slots[0].isEmpty)
        assertEquals(1, viewModel.uiState.value.activeAudioSlotIndex)
        assertTrue(viewModel.uiState.value.isSlotAudible(1))
        assertSingleActiveAudioInvariant(viewModel.uiState.value)

        // Removing the last remaining slot resets cleanly to empty state.
        viewModel.removeSlot(1)
        assertEquals(0, viewModel.uiState.value.populatedVisibleCount)
        assertFalse(viewModel.uiState.value.isSlotAudible(0))
        assertSingleActiveAudioInvariant(viewModel.uiState.value)
    }

    @Test
    fun `switching between 2-stream and 4-stream preserves active and focused slots and clears hidden slots`() = runTest {
        viewModel.setMode(MultiStreamMode.FOUR)
        val s1 = sampleStream(1)
        val s2 = sampleStream(2)
        val s3 = sampleStream(3)
        val s4 = sampleStream(4)
        viewModel.setSlotStream(0, s1)
        viewModel.setSlotStream(1, s2)
        viewModel.setSlotStream(2, s3)
        viewModel.setSlotStream(3, s4)
        advanceUntilIdle()

        // Focus slot 3 as large and switch audio to slot 2.
        viewModel.focusLargeSlot(3)
        viewModel.selectAudioSlot(2)
        assertEquals(MultiStreamLayoutStyle.FOCUS, viewModel.uiState.value.layoutStyle)
        assertEquals(2, viewModel.uiState.value.activeAudioSlotIndex)
        assertEquals(3, viewModel.uiState.value.focusedLargeSlotIndex)
        assertSingleActiveAudioInvariant(viewModel.uiState.value)

        // Shrinking FOUR -> TWO retains active audio (s3) and large (s4) in slots 0..1 and clears 2..3!
        viewModel.setMode(MultiStreamMode.TWO)
        advanceUntilIdle()
        val shrunk = viewModel.uiState.value
        assertEquals(MultiStreamMode.TWO, shrunk.mode)
        assertEquals("streamer3", shrunk.slots[0].stream?.channelLogin)
        assertEquals("streamer4", shrunk.slots[1].stream?.channelLogin)
        assertTrue("Slot 2 must be cleared to release decoder", shrunk.slots[2].isEmpty)
        assertTrue("Slot 3 must be cleared to release decoder", shrunk.slots[3].isEmpty)
        assertEquals(0, shrunk.activeAudioSlotIndex)
        assertEquals(1, shrunk.focusedLargeSlotIndex)
        assertSingleActiveAudioInvariant(shrunk)
    }

    @Test
    fun `addStream automatically upgrades 2-stream to 4-stream when full`() = runTest {
        viewModel.addStream(sampleStream(1))
        viewModel.addStream(sampleStream(2))
        assertEquals(MultiStreamMode.TWO, viewModel.uiState.value.mode)

        val assigned = viewModel.addStream(sampleStream(3), expandToFourIfFull = true)
        advanceUntilIdle()
        assertEquals(2, assigned)
        assertEquals(MultiStreamMode.FOUR, viewModel.uiState.value.mode)
        assertEquals("streamer3", viewModel.uiState.value.slots[2].stream?.channelLogin)
        assertSingleActiveAudioInvariant(viewModel.uiState.value)
    }

    @Test
    fun `single active audio invariant holds through mute-all and tile switches`() = runTest {
        viewModel.setMode(MultiStreamMode.FOUR)
        repeat(4) { viewModel.setSlotStream(it, sampleStream(it + 1)) }
        advanceUntilIdle()

        viewModel.selectAudioSlot(2)
        assertTrue(viewModel.uiState.value.isSlotAudible(2))
        assertSingleActiveAudioInvariant(viewModel.uiState.value)

        viewModel.toggleMuteAll()
        assertTrue(viewModel.uiState.value.isAllMuted)
        assertSingleActiveAudioInvariant(viewModel.uiState.value)

        // Selecting another tile while muted-all unmutes that tile only.
        viewModel.selectAudioSlot(3)
        assertFalse(viewModel.uiState.value.isAllMuted)
        assertTrue(viewModel.uiState.value.isSlotAudible(3))
        assertFalse(viewModel.uiState.value.isSlotAudible(2))
        assertSingleActiveAudioInvariant(viewModel.uiState.value)
    }

    @Test
    fun `smart quality caps adapt to slot count focus layout and user overrides`() = runTest {
        viewModel.setSlotStream(0, sampleStream(1))
        viewModel.setSlotStream(1, sampleStream(2))
        advanceUntilIdle()

        // 2-stream GRID defaults to 720p for both tiles.
        assertEquals(MultiStreamQualityPolicy.CAP_720P, viewModel.effectiveCapForSlot(0))
        assertEquals(MultiStreamQualityPolicy.CAP_720P, viewModel.effectiveCapForSlot(1))

        // 4-stream GRID defaults to 480p on active audio tile, 360p on muted tiles.
        viewModel.setMode(MultiStreamMode.FOUR)
        viewModel.setSlotStream(2, sampleStream(3))
        viewModel.setSlotStream(3, sampleStream(4))
        advanceUntilIdle()
        assertEquals(MultiStreamQualityPolicy.CAP_480P, viewModel.effectiveCapForSlot(0))
        assertEquals(MultiStreamQualityPolicy.CAP_360P, viewModel.effectiveCapForSlot(1))
        assertEquals(MultiStreamQualityPolicy.CAP_360P, viewModel.effectiveCapForSlot(2))
        assertEquals(MultiStreamQualityPolicy.CAP_360P, viewModel.effectiveCapForSlot(3))

        // 4-stream FOCUS gives 720p to the primary large tile and 360p to the 3 small tiles.
        viewModel.focusLargeSlot(2)
        assertEquals(MultiStreamQualityPolicy.CAP_720P, viewModel.effectiveCapForSlot(2))
        assertEquals(MultiStreamQualityPolicy.CAP_360P, viewModel.effectiveCapForSlot(0))
        assertEquals(MultiStreamQualityPolicy.CAP_360P, viewModel.effectiveCapForSlot(1))

        // User override per tile wins over smart defaults.
        viewModel.setSlotQualityOverride(1, VideoQuality("1080p60", "avc1", "https://u/1080", 6000, 1080, 60f))
        assertEquals(1080, viewModel.effectiveCapForSlot(1))

        // Returning to smart cap restores 360p for that small tile.
        viewModel.setSlotQualityCap(1, null)
        assertEquals(MultiStreamQualityPolicy.CAP_360P, viewModel.effectiveCapForSlot(1))
    }

    @Test
    fun `decoder error isolates single tile and lower-quality retry steps down cap without touching siblings`() = runTest {
        viewModel.setMode(MultiStreamMode.FOUR)
        repeat(4) { i ->
            viewModel.setSlotStream(i, sampleStream(i + 1))
        }
        advanceUntilIdle()
        repeat(4) { i ->
            viewModel.onSlotPlaybackStateChanged(i, SlotPlaybackState.PLAYING)
        }

        val beforeToken = viewModel.uiState.value.slots[2].reloadToken
        viewModel.onSlotError(2, SlotErrorKind.DECODER_INIT_FAILED, "ERROR_CODE_DECODER_INIT_FAILED")

        // Sibling tiles 0, 1, 3 must remain untouched and PLAYING.
        assertEquals(SlotPlaybackState.PLAYING, viewModel.uiState.value.slots[0].playbackState)
        assertEquals(SlotPlaybackState.PLAYING, viewModel.uiState.value.slots[1].playbackState)
        assertEquals(SlotPlaybackState.ERROR, viewModel.uiState.value.slots[2].playbackState)
        assertEquals(SlotErrorKind.DECODER_INIT_FAILED, viewModel.uiState.value.slots[2].errorKind)
        assertEquals(SlotPlaybackState.PLAYING, viewModel.uiState.value.slots[3].playbackState)

        // Retry with stepDownQuality lowers 360p -> 160p and increments reload token without losing URL.
        viewModel.retrySlot(2, stepDownQuality = true)
        val retried = viewModel.uiState.value.slots[2]
        assertEquals(SlotPlaybackState.LOADING, retried.playbackState)
        assertNull(retried.errorKind)
        assertEquals(1, retried.decoderFallbackStep)
        assertEquals(1, retried.retryCount)
        assertNotEquals(beforeToken, retried.reloadToken)
        assertEquals(MultiStreamQualityPolicy.CAP_160P, viewModel.effectiveCapForSlot(2))

        // Stepping down once more reaches audio-only (zero video decoders).
        viewModel.retrySlot(2, stepDownQuality = true)
        assertEquals(MultiStreamQualityPolicy.CAP_AUDIO_ONLY, viewModel.effectiveCapForSlot(2))
    }

    @Test
    fun `resolve failure retries playlist fetch cleanly`() = runTest {
        fakeResolver.failNextResolveFor.add("streamer1")
        viewModel.setSlotStream(0, sampleStream(1))
        advanceUntilIdle()

        assertEquals(SlotPlaybackState.ERROR, viewModel.uiState.value.slots[0].playbackState)
        assertEquals(SlotErrorKind.STREAM_RESOLVE_FAILED, viewModel.uiState.value.slots[0].errorKind)
        assertNull(viewModel.uiState.value.slots[0].resolvedPlaylistUrl)

        // Retry re-resolves and succeeds.
        viewModel.retrySlot(0)
        advanceUntilIdle()
        assertEquals(SlotPlaybackState.BUFFERING, viewModel.uiState.value.slots[0].playbackState)
        assertEquals("https://usher.test/streamer1.m3u8", viewModel.uiState.value.slots[0].resolvedPlaylistUrl)
    }

    @Test
    fun `picker loads followed and popular streams and searches live channels`() = runTest {
        fakeResolver.followedStreams = listOf(sampleStream(1), sampleStream(2))
        fakeResolver.popularStreams = listOf(sampleStream(3))
        fakeResolver.searchStreams = listOf(sampleStream(4))

        viewModel.loadPickerStreams()
        advanceUntilIdle()
        assertEquals(2, (viewModel.followedLiveState.value as PickerLoadState.Loaded).streams.size)
        assertEquals(1, (viewModel.popularLiveState.value as PickerLoadState.Loaded).streams.size)

        viewModel.searchLiveStreams("streamer4", debounceMs = 100L)
        advanceUntilIdle()
        val results = (viewModel.searchState.value as PickerLoadState.Loaded).streams
        assertEquals(1, results.size)
        assertEquals("streamer4", results[0].channelLogin)

        viewModel.searchLiveStreams("")
        assertEquals(PickerLoadState.Idle, viewModel.searchState.value)
    }

    @Test
    fun `stale playlist URLs refresh after 12 minutes and custom proxy falls back on retry`() = runTest {
        viewModel.setSlotStream(0, sampleStream(1))
        advanceUntilIdle()
        assertEquals(1, fakeResolver.resolveCalls["streamer1"])
        assertEquals(false, fakeResolver.lastBypassProxy["streamer1"])

        // Within 12 minutes, refreshStaleUrlsIfNeeded is a no-op.
        fakeClockMs += 5 * 60_000L
        viewModel.refreshStaleUrlsIfNeeded()
        advanceUntilIdle()
        assertEquals(1, fakeResolver.resolveCalls["streamer1"])

        // After 12+ minutes (before Twitch ~20m token expiry), URL is re-resolved with a new reloadToken.
        val tokenBefore = viewModel.uiState.value.slots[0].reloadToken
        fakeClockMs += 10 * 60_000L
        viewModel.refreshStaleUrlsIfNeeded()
        advanceUntilIdle()
        assertEquals(2, fakeResolver.resolveCalls["streamer1"])
        assertNotEquals(tokenBefore, viewModel.uiState.value.slots[0].reloadToken)

        // Network/playback error retry sets bypassCustomProxy = true (one-way fallback).
        viewModel.onSlotError(0, SlotErrorKind.PLAYBACK_ERROR, "proxy 403")
        viewModel.retrySlot(0)
        advanceUntilIdle()
        assertEquals(true, fakeResolver.lastBypassProxy["streamer1"])
    }

    @Test
    fun `bounded auto network recovery retries 3 times then recovers on validated network return`() = runTest {
        viewModel.setSlotStream(0, sampleStream(1))
        advanceUntilIdle()
        assertEquals(1, fakeResolver.resolveCalls["streamer1"])

        // 3 transient network errors trigger bounded automatic retries.
        repeat(MultiStreamViewModel.MAX_AUTO_NETWORK_RETRIES) {
            viewModel.onSlotError(0, SlotErrorKind.NETWORK_ERROR, "timeout")
            assertEquals(SlotPlaybackState.LOADING, viewModel.uiState.value.slots[0].playbackState)
            advanceUntilIdle()
        }
        assertEquals(1 + MultiStreamViewModel.MAX_AUTO_NETWORK_RETRIES, fakeResolver.resolveCalls["streamer1"])

        // 4th network error enters terminal ERROR state without looping forever.
        viewModel.onSlotError(0, SlotErrorKind.NETWORK_ERROR, "still offline")
        assertEquals(SlotPlaybackState.ERROR, viewModel.uiState.value.slots[0].playbackState)
        advanceTimeBy(30_000L)
        assertEquals(1 + MultiStreamViewModel.MAX_AUTO_NETWORK_RETRIES, fakeResolver.resolveCalls["streamer1"])

        // Validated connectivity returning re-resolves and recovers automatically.
        viewModel.onNetworkRestored()
        advanceUntilIdle()
        assertEquals(2 + MultiStreamViewModel.MAX_AUTO_NETWORK_RETRIES, fakeResolver.resolveCalls["streamer1"])
        assertEquals(SlotPlaybackState.BUFFERING, viewModel.uiState.value.slots[0].playbackState)
    }

    @Test
    fun `SavedStateHandle restores mode slots audio and chat visibility across process death`() = runTest {
        val handle = SavedStateHandle()
        val vm1 = MultiStreamViewModel(fakeResolver, handle) { fakeClockMs }
        vm1.initialize(sampleStream(1))
        vm1.setMode(MultiStreamMode.FOUR)
        vm1.setSlotStream(1, sampleStream(2))
        vm1.setSlotStream(2, sampleStream(3))
        vm1.selectAudioSlot(2)
        vm1.setChatVisible(true)
        vm1.setSlotQualityCap(1, MultiStreamQualityPolicy.CAP_480P)
        advanceUntilIdle()

        // Simulate process death: brand new ViewModel instance with the same SavedStateHandle.
        val vm2 = MultiStreamViewModel(fakeResolver, handle) { fakeClockMs }
        vm2.initialize(sampleStream(1))
        advanceUntilIdle()

        val restored = vm2.uiState.value
        assertEquals(MultiStreamMode.FOUR, restored.mode)
        assertEquals("streamer1", restored.slots[0].stream?.channelLogin)
        assertEquals("streamer2", restored.slots[1].stream?.channelLogin)
        assertEquals("streamer3", restored.slots[2].stream?.channelLogin)
        assertEquals(2, restored.activeAudioSlotIndex)
        assertTrue(restored.isChatVisible)
        assertEquals(MultiStreamQualityPolicy.CAP_480P, restored.slots[1].qualityCapHeightPx)
    }

    @Test
    fun `swap mid-resolve and cancelled search never produce stale state`() = runTest {
        val gate1 = CompletableDeferred<Result<String>>()
        fakeResolver.pendingResolves["streamer1"] = gate1
        viewModel.setSlotStream(0, sampleStream(1))
        viewModel.setSlotStream(1, sampleStream(2))

        // Swap slot 0 <-> slot 1 while streamer1 is actually suspended mid-resolve on gate1.
        testDispatcher.scheduler.runCurrent()
        viewModel.swapSlots(0, 1)
        gate1.complete(Result.success("https://usher.test/streamer1-stale.m3u8"))
        advanceUntilIdle()

        assertEquals("streamer2", viewModel.uiState.value.slots[0].stream?.channelLogin)
        assertEquals("streamer1", viewModel.uiState.value.slots[1].stream?.channelLogin)
        assertEquals("https://usher.test/streamer1.m3u8", viewModel.uiState.value.slots[1].resolvedPlaylistUrl)

        // Cancelled search must not overwrite a newer search query with an error.
        val searchGate = CompletableDeferred<Result<List<Stream>>>()
        fakeResolver.pendingSearches["old"] = searchGate
        fakeResolver.searchStreams = listOf(sampleStream(4))

        viewModel.searchLiveStreams("old", debounceMs = 0L)
        advanceTimeBy(10L)
        viewModel.searchLiveStreams("new", debounceMs = 100L)
        searchGate.complete(Result.failure(RuntimeException("cancelled error")))
        advanceUntilIdle()

        val loaded = viewModel.searchState.value as PickerLoadState.Loaded
        assertEquals("streamer4", loaded.streams.single().channelLogin)
    }

    @Test
    fun `source-only channel step-down jumps straight to audio-only and quality change retries failed tile`() = runTest {
        viewModel.setSlotStream(0, sampleStream(1))
        advanceUntilIdle()
        viewModel.onSlotQualitiesAvailable(
            0,
            listOf(
                VideoQuality("1080p60", "avc1", "https://u/1080", 6000, 1080, 60f),
                VideoQuality("audio_only", "mp4a", "https://u/audio", 128, null, null),
            ),
        )
        viewModel.onSlotError(0, SlotErrorKind.DECODER_INIT_FAILED, "codec limit")
        // Next lower cap on a source-only (1080p-only) channel skips directly to Audio-only.
        val nextCap = MultiStreamQualityPolicy.nextLowerCap(720, viewModel.uiState.value.slots[0].availableQualities)
        assertEquals(MultiStreamQualityPolicy.CAP_AUDIO_ONLY, nextCap)

        // Manually changing quality on a failed tile triggers an automatic retry.
        viewModel.setSlotQualityCap(0, MultiStreamQualityPolicy.CAP_AUDIO_ONLY)
        assertEquals(SlotPlaybackState.LOADING, viewModel.uiState.value.slots[0].playbackState)
    }

    @Test
    fun `audio-only media playlist quality update does not overwrite discovered video and audio URLs`() = runTest {
        viewModel.setSlotStream(0, sampleStream(1))
        advanceUntilIdle()
        val masterQualities = listOf(
            VideoQuality("auto"),
            VideoQuality("720p60", "avc1", "https://u/720", 3000, 720, 60f),
            VideoQuality("360p", "avc1", "https://u/360", 800, 360, 30f),
            VideoQuality("audio_only", "mp4a", "https://u/audio.m3u8", 128, null, null),
        )
        viewModel.onSlotQualitiesAvailable(0, masterQualities)
        viewModel.setSlotQualityCap(0, MultiStreamQualityPolicy.CAP_AUDIO_ONLY)

        // Switching to the direct audio_only HLS media playlist produces a synthetic list with no
        // video renditions and no audio_only URL; it must NOT replace masterQualities (which would
        // trigger an infinite master <-> audio_only reload loop).
        viewModel.onSlotQualitiesAvailable(0, listOf(VideoQuality("auto"), VideoQuality("audio_only")))

        val retained = viewModel.uiState.value.slots[0].availableQualities
        assertEquals(masterQualities, retained)
        assertEquals(
            "https://u/audio.m3u8",
            MultiStreamQualityPolicy.pickBestMatchingQuality(retained, MultiStreamQualityPolicy.CAP_AUDIO_ONLY)?.url,
        )
    }

    private class FakeMultiStreamResolver : MultiStreamStreamResolver {
        val resolveCalls = mutableMapOf<String, Int>()
        val lastBypassProxy = mutableMapOf<String, Boolean>()
        val failNextResolveFor = mutableSetOf<String>()
        val pendingResolves = mutableMapOf<String, CompletableDeferred<Result<String>>>()
        val pendingSearches = mutableMapOf<String, CompletableDeferred<Result<List<Stream>>>>()
        var followedStreams: List<Stream> = emptyList()
        var popularStreams: List<Stream> = emptyList()
        var searchStreams: List<Stream> = emptyList()

        override suspend fun resolveLivePlaylistUrl(channelLogin: String, bypassCustomProxy: Boolean): Result<String> {
            resolveCalls[channelLogin] = (resolveCalls[channelLogin] ?: 0) + 1
            lastBypassProxy[channelLogin] = bypassCustomProxy
            pendingResolves.remove(channelLogin)?.let { return it.await() }
            if (failNextResolveFor.remove(channelLogin)) {
                return Result.failure(RuntimeException("network error"))
            }
            return Result.success("https://usher.test/$channelLogin.m3u8")
        }

        override suspend fun loadFollowedLiveStreams(): Result<List<Stream>> = Result.success(followedStreams)
        override suspend fun loadPopularLiveStreams(): Result<List<Stream>> = Result.success(popularStreams)
        override suspend fun searchLiveStreams(query: String): Result<List<Stream>> {
            pendingSearches.remove(query)?.let { return it.await() }
            return Result.success(searchStreams)
        }
    }
}
