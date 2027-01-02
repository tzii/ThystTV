package com.github.andreyasadchy.xtra.ui.multistream

import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.player.shouldReplaceCurrentQualities
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Configuration-change- and process-death-surviving state holder for 2-stream and 4-stream
 * Multi-Stream Split View.
 *
 * Core invariants enforced here:
 * - Single active audio slot at a time (or all muted via [MultiStreamUiState.isAllMuted]).
 * - No duplicate channel decoders across visible slots (assigning an already-loaded channel swaps
 *   or focuses it instead of spawning a second ExoPlayer for the same broadcaster).
 * - Shrinking from 4-stream to 2-stream retains the active audio slot (and focused slot) in slots
 *   0..1 and clears slots 2..3 so their decoders are released immediately.
 * - Signed Twitch playlist URLs older than [PLAYLIST_URL_MAX_AGE_MS] are re-resolved automatically
 *   on resume/retry so long sessions or background returns never fail on expired tokens.
 * - Bounded per-slot automatic network recovery + validated-connectivity restoration.
 */
@HiltViewModel
class MultiStreamViewModel internal constructor(
    private val resolver: MultiStreamStreamResolver,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
) : ViewModel() {

    @Inject
    constructor(
        defaultResolver: DefaultMultiStreamStreamResolver,
        savedStateHandle: SavedStateHandle,
    ) : this(
        resolver = defaultResolver,
        savedStateHandle = savedStateHandle,
        clockMs = { SystemClock.elapsedRealtime() },
    )

    private val _uiState = MutableStateFlow(MultiStreamUiState())
    val uiState: StateFlow<MultiStreamUiState> = _uiState.asStateFlow()

    private val _followedLiveState = MutableStateFlow<PickerLoadState>(PickerLoadState.Idle)
    val followedLiveState: StateFlow<PickerLoadState> = _followedLiveState.asStateFlow()

    private val _popularLiveState = MutableStateFlow<PickerLoadState>(PickerLoadState.Idle)
    val popularLiveState: StateFlow<PickerLoadState> = _popularLiveState.asStateFlow()

    private val _searchState = MutableStateFlow<PickerLoadState>(PickerLoadState.Idle)
    val searchState: StateFlow<PickerLoadState> = _searchState.asStateFlow()

    private val resolveJobs = arrayOfNulls<Job>(MultiStreamMode.FOUR.maxSlots)
    private val autoRetryJobs = arrayOfNulls<Job>(MultiStreamMode.FOUR.maxSlots)
    private var searchJob: Job? = null
    private var pickerLoadJob: Job? = null
    private var pickerLoadedAtMs: Long = 0L
    private var initialized = false
    private var nextReloadToken = 1L

    /**
     * Initializes the session once (idempotent across activity recreation / config changes, and
     * restores saved slots/mode/layout across process death via [SavedStateHandle]).
     */
    fun initialize(
        initialStream: Stream?,
        initialMode: MultiStreamMode = MultiStreamMode.TWO,
        startMuted: Boolean = false,
    ) {
        if (initialized) return
        initialized = true
        if (restoreFromSavedState()) {
            return
        }
        updateState {
            it.copy(
                mode = initialMode,
                isAllMuted = startMuted,
            )
        }
        if (initialStream != null && !initialStream.channelLogin.isNullOrBlank()) {
            setSlotStream(0, initialStream)
        }
    }

    /**
     * Refreshes any populated visible slot whose signed playlist URL is missing or older than
     * [maxAgeMs] (e.g. when returning from screen-off or backgrounding after a long pause).
     */
    fun refreshStaleUrlsIfNeeded(maxAgeMs: Long = PLAYLIST_URL_MAX_AGE_MS) {
        val now = clockMs()
        val state = _uiState.value
        for (index in 0 until state.mode.maxSlots) {
            val slot = state.slots[index]
            val stream = slot.stream ?: continue
            if (slot.playbackState == SlotPlaybackState.ERROR) continue
            val isStale = slot.resolvedPlaylistUrl.isNullOrBlank() ||
                slot.resolvedAtElapsedMs <= 0L ||
                (now - slot.resolvedAtElapsedMs) >= maxAgeMs
            if (isStale && resolveJobs[index]?.isActive != true) {
                val token = nextReloadToken++
                updateState { current ->
                    val latest = current.slots[index]
                    if (latest.stream?.sameChannelAs(stream) != true) return@updateState current
                    val updated = current.slots.toMutableList()
                    updated[index] = latest.copy(
                        playbackState = SlotPlaybackState.LOADING,
                        resolvedPlaylistUrl = null,
                        resolvedAtElapsedMs = 0L,
                        reloadToken = token,
                    )
                    current.copy(slots = updated)
                }
                resolveSlotPlaylist(index, stream, bypassCustomProxy = slot.bypassCustomProxy)
            }
        }
    }

    /**
     * Called when Android reports validated connectivity returning after an offline period:
     * re-resolves and retries any visible slot currently stuck in a network or resolve error.
     */
    fun onNetworkRestored() {
        val state = _uiState.value
        for (index in 0 until state.mode.maxSlots) {
            val slot = state.slots[index]
            if (slot.isPopulated &&
                slot.playbackState == SlotPlaybackState.ERROR &&
                (slot.errorKind == SlotErrorKind.NETWORK_ERROR || slot.errorKind == SlotErrorKind.STREAM_RESOLVE_FAILED)
            ) {
                cancelAutoRetryJob(index)
                updateState { current ->
                    val latest = current.slots[index]
                    val updated = current.slots.toMutableList()
                    updated[index] = latest.copy(autoNetworkRetries = 0)
                    current.copy(slots = updated)
                }
                retrySlot(index, stepDownQuality = false, forceReResolve = true)
            }
        }
    }

    /**
     * Switches between 2-stream and 4-stream mode.
     *
     * When moving from 4-stream down to 2-stream, keeps the currently active audio slot (and
     * focused large slot if different, else the first other populated slot) inside slots 0..1 and
     * clears slots 2..3 so no hidden players keep decoding in the background.
     */
    fun setMode(newMode: MultiStreamMode) {
        val current = _uiState.value
        if (current.mode == newMode) return

        if (newMode == MultiStreamMode.FOUR) {
            updateState { state ->
                state.copy(
                    mode = MultiStreamMode.FOUR,
                    swapSourceSlotIndex = null,
                )
            }
            return
        }

        // Shrinking FOUR -> TWO: preserve the active audio stream + one companion stream.
        for (i in 0 until MultiStreamMode.FOUR.maxSlots) {
            cancelAutoRetryJob(i)
        }
        cancelResolveJob(2)
        cancelResolveJob(3)
        val populated = current.slots.filter { it.isPopulated }
        val activeSlot = current.slots.getOrNull(current.activeAudioSlotIndex)?.takeIf { it.isPopulated }
        val largeSlot = current.slots.getOrNull(current.focusedLargeSlotIndex)?.takeIf { it.isPopulated }

        val kept = ArrayList<MultiStreamSlot>(2)
        if (activeSlot != null) kept.add(activeSlot)
        if (largeSlot != null && largeSlot.slotIndex != activeSlot?.slotIndex) kept.add(largeSlot)
        for (slot in populated) {
            if (kept.size >= 2) break
            if (kept.none { it.slotIndex == slot.slotIndex }) {
                kept.add(slot)
            }
        }

        val movedLoadingSlots = mutableListOf<Triple<Int, Stream, Boolean>>()
        val newSlots = List(MultiStreamMode.FOUR.maxSlots) { index ->
            val keptSlot = kept.getOrNull(index)
            if (keptSlot != null) {
                if (keptSlot.slotIndex != index) {
                    cancelResolveJob(keptSlot.slotIndex)
                    if (keptSlot.resolvedPlaylistUrl == null && keptSlot.stream != null) {
                        movedLoadingSlots.add(Triple(index, keptSlot.stream, keptSlot.bypassCustomProxy))
                    }
                }
                keptSlot.copy(slotIndex = index)
            } else {
                MultiStreamSlot(slotIndex = index)
            }
        }
        val newActiveIndex = if (activeSlot != null) {
            kept.indexOfFirst { it.slotIndex == activeSlot.slotIndex }.coerceAtLeast(0)
        } else 0
        val newLargeIndex = if (largeSlot != null) {
            kept.indexOfFirst { it.slotIndex == largeSlot.slotIndex }.takeIf { it >= 0 } ?: newActiveIndex
        } else newActiveIndex

        updateState { state ->
            state.copy(
                mode = MultiStreamMode.TWO,
                slots = newSlots,
                activeAudioSlotIndex = newActiveIndex,
                focusedLargeSlotIndex = newLargeIndex,
                swapSourceSlotIndex = null,
            )
        }
        for ((index, stream, bypassProxy) in movedLoadingSlots) {
            resolveSlotPlaylist(index, stream, bypassCustomProxy = bypassProxy)
        }
    }

    fun toggleMode() {
        val next = if (_uiState.value.mode == MultiStreamMode.TWO) MultiStreamMode.FOUR else MultiStreamMode.TWO
        setMode(next)
    }

    fun setLayoutStyle(style: MultiStreamLayoutStyle) {
        updateState { state ->
            val large = state.focusedLargeSlotIndex.coerceIn(0, state.mode.maxSlots - 1)
            val resolvedLarge = if (state.slots[large].isPopulated) {
                large
            } else {
                firstPopulatedVisibleIndex(state.slots, state.mode) ?: 0
            }
            state.copy(
                layoutStyle = style,
                focusedLargeSlotIndex = resolvedLarge,
            )
        }
    }

    fun toggleLayoutStyle() {
        val next = if (_uiState.value.layoutStyle == MultiStreamLayoutStyle.GRID) {
            MultiStreamLayoutStyle.FOCUS
        } else {
            MultiStreamLayoutStyle.GRID
        }
        setLayoutStyle(next)
    }

    fun setTwoStreamArrangement(arrangement: TwoStreamArrangement) {
        updateState { it.copy(twoStreamArrangement = arrangement) }
    }

    fun cycleTwoStreamArrangement(currentlyWide: Boolean) {
        val current = _uiState.value
        val next = when (current.twoStreamArrangement) {
            TwoStreamArrangement.AUTO -> if (currentlyWide) TwoStreamArrangement.STACKED else TwoStreamArrangement.SIDE_BY_SIDE
            TwoStreamArrangement.SIDE_BY_SIDE -> TwoStreamArrangement.STACKED
            TwoStreamArrangement.STACKED -> TwoStreamArrangement.SIDE_BY_SIDE
        }
        updateState {
            it.copy(
                layoutStyle = MultiStreamLayoutStyle.GRID,
                twoStreamArrangement = next,
            )
        }
    }

    /**
     * Places [stream] into [slotIndex]. If the same channel is already open in another visible
     * slot, swaps the two slots (preserving playback) instead of opening a duplicate decoder.
     */
    fun setSlotStream(slotIndex: Int, stream: Stream) {
        val state = _uiState.value
        if (slotIndex !in 0 until state.mode.maxSlots) return
        val login = stream.channelLogin?.trim()
        if (login.isNullOrEmpty()) return

        val existingIndex = state.visibleSlots.indexOfFirst { it.stream?.sameChannelAs(stream) == true }
        if (existingIndex >= 0) {
            if (existingIndex == slotIndex) {
                selectAudioSlot(slotIndex)
                return
            }
            swapSlots(existingIndex, slotIndex)
            selectAudioSlot(slotIndex)
            return
        }

        cancelResolveJob(slotIndex)
        cancelAutoRetryJob(slotIndex)
        val token = nextReloadToken++
        val hadPopulatedBefore = state.populatedVisibleCount > 0
        val newSlot = MultiStreamSlot(
            slotIndex = slotIndex,
            stream = stream,
            playbackState = SlotPlaybackState.LOADING,
            errorKind = null,
            errorDetail = null,
            resolvedPlaylistUrl = null,
            resolvedAtElapsedMs = 0L,
            bypassCustomProxy = false,
            availableQualities = emptyList(),
            qualityCapHeightPx = null,
            userOverrideQuality = null,
            effectiveQualityLabel = null,
            decoderFallbackStep = 0,
            autoNetworkRetries = 0,
            retryCount = 0,
            reloadToken = token,
        )
        updateState { current ->
            val updatedSlots = current.slots.toMutableList().apply { this[slotIndex] = newSlot }
            val activeIdx = if (!hadPopulatedBefore || current.slots[current.activeAudioSlotIndex].isEmpty) {
                slotIndex
            } else {
                current.activeAudioSlotIndex
            }
            val largeIdx = if (!hadPopulatedBefore || current.slots[current.focusedLargeSlotIndex].isEmpty) {
                slotIndex
            } else {
                current.focusedLargeSlotIndex
            }
            current.copy(
                slots = updatedSlots,
                activeAudioSlotIndex = activeIdx,
                focusedLargeSlotIndex = largeIdx,
                swapSourceSlotIndex = null,
            )
        }
        resolveSlotPlaylist(slotIndex, stream, bypassCustomProxy = false)
    }

    /**
     * Adds [stream] to the first empty visible slot. If [expandToFourIfFull] is true and 2-stream
     * mode is full, automatically upgrades to 4-stream mode and places the stream in slot 2.
     */
    fun addStream(stream: Stream, expandToFourIfFull: Boolean = true): Int? {
        val state = _uiState.value
        val existing = state.visibleSlots.indexOfFirst { it.stream?.sameChannelAs(stream) == true }
        if (existing >= 0) {
            selectAudioSlot(existing)
            return existing
        }
        val emptyIndex = state.visibleSlots.indexOfFirst { it.isEmpty }
        if (emptyIndex >= 0) {
            setSlotStream(emptyIndex, stream)
            return emptyIndex
        }
        if (expandToFourIfFull && state.mode == MultiStreamMode.TWO) {
            setMode(MultiStreamMode.FOUR)
            setSlotStream(2, stream)
            return 2
        }
        return null
    }

    /**
     * Removes the stream in [slotIndex], leaving an "+ Add stream" tile in place and moving audio
     * and focus cleanly to another populated slot if available.
     */
    fun removeSlot(slotIndex: Int) {
        val state = _uiState.value
        if (slotIndex !in 0 until state.mode.maxSlots) return
        cancelResolveJob(slotIndex)
        cancelAutoRetryJob(slotIndex)
        updateState { current ->
            val updatedSlots = current.slots.toMutableList().apply {
                this[slotIndex] = MultiStreamSlot(slotIndex = slotIndex)
            }
            val nextPopulated = firstPopulatedVisibleIndex(updatedSlots, current.mode)
            val newActive = when {
                current.activeAudioSlotIndex != slotIndex &&
                    updatedSlots.getOrNull(current.activeAudioSlotIndex)?.isPopulated == true -> current.activeAudioSlotIndex
                nextPopulated != null -> nextPopulated
                else -> 0
            }
            val newLarge = when {
                current.focusedLargeSlotIndex != slotIndex &&
                    updatedSlots.getOrNull(current.focusedLargeSlotIndex)?.isPopulated == true -> current.focusedLargeSlotIndex
                nextPopulated != null -> nextPopulated
                else -> 0
            }
            current.copy(
                slots = updatedSlots,
                activeAudioSlotIndex = newActive,
                focusedLargeSlotIndex = newLarge,
                swapSourceSlotIndex = if (current.swapSourceSlotIndex == slotIndex) null else current.swapSourceSlotIndex,
            )
        }
    }

    /**
     * Swaps two visible slots while keeping audio focus, primary-large focus, and live players
     * attached to the same streams (preserving playback without rebuffering).
     */
    fun swapSlots(indexA: Int, indexB: Int) {
        val state = _uiState.value
        val max = state.mode.maxSlots
        if (indexA !in 0 until max || indexB !in 0 until max || indexA == indexB) {
            updateState { it.copy(swapSourceSlotIndex = null) }
            return
        }
        val slotA = state.slots[indexA]
        val slotB = state.slots[indexB]
        val jobA = resolveJobs[indexA]
        val jobB = resolveJobs[indexB]
        cancelAutoRetryJob(indexA)
        cancelAutoRetryJob(indexB)
        val needsResolveA = jobA?.isActive == true && slotA.resolvedPlaylistUrl == null && slotA.stream != null
        val needsResolveB = jobB?.isActive == true && slotB.resolvedPlaylistUrl == null && slotB.stream != null
        if (needsResolveA) cancelResolveJob(indexA)
        if (needsResolveB) cancelResolveJob(indexB)

        updateState { current ->
            val updatedSlots = current.slots.toMutableList()
            updatedSlots[indexA] = slotB.copy(slotIndex = indexA)
            updatedSlots[indexB] = slotA.copy(slotIndex = indexB)
            val newActive = when (current.activeAudioSlotIndex) {
                indexA -> indexB
                indexB -> indexA
                else -> current.activeAudioSlotIndex
            }
            val newLarge = when (current.focusedLargeSlotIndex) {
                indexA -> indexB
                indexB -> indexA
                else -> current.focusedLargeSlotIndex
            }
            current.copy(
                slots = updatedSlots,
                activeAudioSlotIndex = newActive,
                focusedLargeSlotIndex = newLarge,
                swapSourceSlotIndex = null,
            )
        }
        if (needsResolveA) resolveSlotPlaylist(indexB, slotA.stream, bypassCustomProxy = slotA.bypassCustomProxy)
        if (needsResolveB) resolveSlotPlaylist(indexA, slotB.stream, bypassCustomProxy = slotB.bypassCustomProxy)
    }

    fun beginSwap(slotIndex: Int) {
        val state = _uiState.value
        if (slotIndex !in 0 until state.mode.maxSlots) return
        val existingSource = state.swapSourceSlotIndex
        if (existingSource == null) {
            updateState { it.copy(swapSourceSlotIndex = slotIndex) }
        } else if (existingSource == slotIndex) {
            updateState { it.copy(swapSourceSlotIndex = null) }
        } else {
            swapSlots(existingSource, slotIndex)
        }
    }

    fun cancelSwap() {
        updateState { it.copy(swapSourceSlotIndex = null) }
    }

    /**
     * Switches audio & chat focus to [slotIndex]. Enforces the single-active-audio invariant and
     * clears mute-all so selecting a tile makes it immediately audible.
     */
    fun selectAudioSlot(slotIndex: Int) {
        val state = _uiState.value
        if (slotIndex !in 0 until state.mode.maxSlots) return
        if (state.slots[slotIndex].isEmpty) return
        updateState {
            it.copy(
                activeAudioSlotIndex = slotIndex,
                isAllMuted = false,
            )
        }
    }

    /**
     * Expands [slotIndex] into the primary large position in FOCUS layout and gives it audio focus.
     */
    fun focusLargeSlot(slotIndex: Int) {
        val state = _uiState.value
        if (slotIndex !in 0 until state.mode.maxSlots) return
        if (state.slots[slotIndex].isEmpty) return
        updateState {
            it.copy(
                layoutStyle = MultiStreamLayoutStyle.FOCUS,
                focusedLargeSlotIndex = slotIndex,
                activeAudioSlotIndex = slotIndex,
                isAllMuted = false,
                swapSourceSlotIndex = null,
            )
        }
    }

    fun toggleMuteAll() {
        updateState { it.copy(isAllMuted = !it.isAllMuted) }
    }

    fun setAllMuted(muted: Boolean) {
        updateState { it.copy(isAllMuted = muted) }
    }

    fun toggleChatVisible() {
        updateState { it.copy(isChatVisible = !it.isChatVisible) }
    }

    fun setChatVisible(visible: Boolean) {
        updateState { it.copy(isChatVisible = visible) }
    }

    fun setOverlayControlsVisible(visible: Boolean) {
        _uiState.update { it.copy(overlayControlsVisible = visible) }
    }

    fun setSlotQualityCap(slotIndex: Int, capHeightPx: Int?) {
        if (slotIndex !in 0 until MultiStreamMode.FOUR.maxSlots) return
        val wasError = _uiState.value.slots[slotIndex].playbackState == SlotPlaybackState.ERROR
        updateState { current ->
            val slot = current.slots[slotIndex]
            if (slot.isEmpty) return@updateState current
            val updated = current.slots.toMutableList()
            updated[slotIndex] = slot.copy(
                qualityCapHeightPx = capHeightPx,
                userOverrideQuality = null,
                decoderFallbackStep = 0,
            )
            current.copy(slots = updated)
        }
        if (wasError) {
            retrySlot(slotIndex)
        }
    }

    fun setSlotQualityOverride(slotIndex: Int, quality: VideoQuality?) {
        if (slotIndex !in 0 until MultiStreamMode.FOUR.maxSlots) return
        val wasError = _uiState.value.slots[slotIndex].playbackState == SlotPlaybackState.ERROR
        updateState { current ->
            val slot = current.slots[slotIndex]
            if (slot.isEmpty) return@updateState current
            val capFromQuality = when {
                quality == null -> null
                quality.name.equals("auto", ignoreCase = true) -> MultiStreamQualityPolicy.CAP_UNCAPPED
                quality.name.equals("audio_only", ignoreCase = true) -> MultiStreamQualityPolicy.CAP_AUDIO_ONLY
                quality.resolution != null && quality.resolution > 0 -> quality.resolution
                else -> MultiStreamQualityPolicy.CAP_UNCAPPED
            }
            val updated = current.slots.toMutableList()
            updated[slotIndex] = slot.copy(
                qualityCapHeightPx = capFromQuality,
                userOverrideQuality = quality,
                decoderFallbackStep = 0,
            )
            current.copy(slots = updated)
        }
        if (wasError) {
            retrySlot(slotIndex)
        }
    }

    fun onSlotPlaybackStateChanged(slotIndex: Int, playbackState: SlotPlaybackState) {
        if (slotIndex !in 0 until MultiStreamMode.FOUR.maxSlots) return
        if (playbackState == SlotPlaybackState.PLAYING) {
            cancelAutoRetryJob(slotIndex)
        }
        _uiState.update { current ->
            val slot = current.slots[slotIndex]
            if (slot.isEmpty) return@update current
            val updated = current.slots.toMutableList()
            updated[slotIndex] = slot.copy(
                playbackState = playbackState,
                errorKind = if (playbackState == SlotPlaybackState.PLAYING) null else slot.errorKind,
                errorDetail = if (playbackState == SlotPlaybackState.PLAYING) null else slot.errorDetail,
                autoNetworkRetries = if (playbackState == SlotPlaybackState.PLAYING) 0 else slot.autoNetworkRetries,
            )
            current.copy(slots = updated)
        }
    }

    fun onSlotQualitiesAvailable(slotIndex: Int, qualities: List<VideoQuality>) {
        if (slotIndex !in 0 until MultiStreamMode.FOUR.maxSlots) return
        _uiState.update { current ->
            val slot = current.slots[slotIndex]
            if (slot.isEmpty) return@update current
            if (!qualities.shouldReplaceCurrentQualities(slot.availableQualities)) {
                return@update current
            }
            val updated = current.slots.toMutableList()
            updated[slotIndex] = slot.copy(availableQualities = qualities)
            current.copy(slots = updated)
        }
    }

    fun onSlotEffectiveQualityChanged(slotIndex: Int, label: String?) {
        if (slotIndex !in 0 until MultiStreamMode.FOUR.maxSlots) return
        _uiState.update { current ->
            val slot = current.slots[slotIndex]
            if (slot.isEmpty || slot.effectiveQualityLabel == label) return@update current
            val updated = current.slots.toMutableList()
            updated[slotIndex] = slot.copy(effectiveQualityLabel = label)
            current.copy(slots = updated)
        }
    }

    /**
     * Records an error on [slotIndex] ONLY, leaving all sibling tiles completely unaffected.
     * Transient [SlotErrorKind.NETWORK_ERROR] triggers bounded automatic recovery up to
     * [MAX_AUTO_NETWORK_RETRIES] attempts.
     */
    fun onSlotError(slotIndex: Int, errorKind: SlotErrorKind, detail: String? = null) {
        if (slotIndex !in 0 until MultiStreamMode.FOUR.maxSlots) return
        val slot = _uiState.value.slots[slotIndex]
        if (slot.isEmpty) return

        val shouldAutoRecover = errorKind == SlotErrorKind.NETWORK_ERROR &&
            slot.autoNetworkRetries < MAX_AUTO_NETWORK_RETRIES

        _uiState.update { current ->
            val latest = current.slots[slotIndex]
            if (latest.isEmpty) return@update current
            val updated = current.slots.toMutableList()
            updated[slotIndex] = latest.copy(
                playbackState = if (shouldAutoRecover) SlotPlaybackState.LOADING else SlotPlaybackState.ERROR,
                errorKind = errorKind,
                errorDetail = detail,
                autoNetworkRetries = if (shouldAutoRecover) latest.autoNetworkRetries + 1 else latest.autoNetworkRetries,
            )
            current.copy(slots = updated)
        }

        if (shouldAutoRecover) {
            val attemptIndex = slot.autoNetworkRetries.coerceIn(0, NETWORK_RETRY_BACKOFFS_MS.lastIndex)
            val delayMs = NETWORK_RETRY_BACKOFFS_MS[attemptIndex]
            val expectedStream = slot.stream ?: return
            cancelAutoRetryJob(slotIndex)
            autoRetryJobs[slotIndex] = viewModelScope.launch {
                delay(delayMs)
                val latest = _uiState.value.slots.getOrNull(slotIndex) ?: return@launch
                if (latest.stream?.sameChannelAs(expectedStream) != true) return@launch
                retrySlot(slotIndex, stepDownQuality = false, forceReResolve = true)
            }
        }
    }

    /**
     * Retries playback for [slotIndex].
     * - When [stepDownQuality] is true, steps down the quality cap (skipping straight to
     *   Audio-only on source-only channels without lower transcodes).
     * - Re-resolves the Twitch playlist URL whenever [forceReResolve] is true, the URL is stale
     *   (>= [PLAYLIST_URL_MAX_AGE_MS]), or the failure was resolve/offline/network.
     * - Falls back off custom stream proxies on error retry.
     */
    fun retrySlot(
        slotIndex: Int,
        stepDownQuality: Boolean = false,
        forceReResolve: Boolean = false,
    ) {
        val current = _uiState.value
        val slot = current.slots.getOrNull(slotIndex) ?: return
        val stream = slot.stream ?: return
        cancelAutoRetryJob(slotIndex)
        val token = nextReloadToken++

        val now = clockMs()
        val urlIsStale = slot.resolvedPlaylistUrl.isNullOrBlank() ||
            slot.resolvedAtElapsedMs <= 0L ||
            (now - slot.resolvedAtElapsedMs) >= PLAYLIST_URL_MAX_AGE_MS
        val shouldFallbackFromProxy = !slot.bypassCustomProxy &&
            (slot.errorKind == SlotErrorKind.NETWORK_ERROR ||
                slot.errorKind == SlotErrorKind.OFFLINE ||
                slot.errorKind == SlotErrorKind.PLAYBACK_ERROR)
        val nextBypassProxy = slot.bypassCustomProxy || shouldFallbackFromProxy

        val shouldReResolve = forceReResolve ||
            urlIsStale ||
            shouldFallbackFromProxy ||
            slot.errorKind == SlotErrorKind.STREAM_RESOLVE_FAILED ||
            slot.errorKind == SlotErrorKind.OFFLINE ||
            slot.errorKind == SlotErrorKind.NETWORK_ERROR

        val nextStep = if (stepDownQuality) slot.decoderFallbackStep + 1 else slot.decoderFallbackStep

        updateState { state ->
            val updated = state.slots.toMutableList()
            updated[slotIndex] = slot.copy(
                playbackState = SlotPlaybackState.LOADING,
                errorKind = null,
                errorDetail = null,
                resolvedPlaylistUrl = if (shouldReResolve) null else slot.resolvedPlaylistUrl,
                resolvedAtElapsedMs = if (shouldReResolve) 0L else slot.resolvedAtElapsedMs,
                bypassCustomProxy = nextBypassProxy,
                decoderFallbackStep = nextStep,
                retryCount = slot.retryCount + 1,
                reloadToken = token,
            )
            state.copy(slots = updated)
        }

        if (shouldReResolve) {
            resolveSlotPlaylist(slotIndex, stream, bypassCustomProxy = nextBypassProxy)
        }
    }

    fun effectiveCapForSlot(slotIndex: Int): Int {
        val state = _uiState.value
        val slot = state.slots.getOrNull(slotIndex) ?: return MultiStreamQualityPolicy.CAP_480P
        return MultiStreamQualityPolicy.effectiveCapHeightPx(
            slot = slot,
            mode = state.mode,
            layoutStyle = state.layoutStyle,
            isPrimaryLarge = state.isSlotPrimaryLarge(slotIndex),
            isActiveAudio = slotIndex == state.activeAudioSlotIndex,
        )
    }

    fun loadPickerStreams(forceRefresh: Boolean = false) {
        val now = clockMs()
        val isFresh = pickerLoadedAtMs > 0L && (now - pickerLoadedAtMs) < PICKER_STALE_MS
        val bothLoaded = _followedLiveState.value is PickerLoadState.Loaded &&
            _popularLiveState.value is PickerLoadState.Loaded
        if (!forceRefresh && isFresh && bothLoaded) return

        pickerLoadJob?.cancel()
        pickerLoadJob = viewModelScope.launch {
            _followedLiveState.value = PickerLoadState.Loading
            _popularLiveState.value = PickerLoadState.Loading

            val followedResult = resolver.loadFollowedLiveStreams()
            currentCoroutineContext().ensureActive()
            _followedLiveState.value = followedResult.fold(
                onSuccess = { PickerLoadState.Loaded(it) },
                onFailure = { PickerLoadState.Error(it.message) },
            )

            val popularResult = resolver.loadPopularLiveStreams()
            currentCoroutineContext().ensureActive()
            _popularLiveState.value = popularResult.fold(
                onSuccess = { PickerLoadState.Loaded(it) },
                onFailure = { PickerLoadState.Error(it.message) },
            )

            if (followedResult.isSuccess && popularResult.isSuccess) {
                pickerLoadedAtMs = clockMs()
            }
        }
    }

    fun searchLiveStreams(query: String, debounceMs: Long = 280L) {
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _searchState.value = PickerLoadState.Idle
            return
        }
        searchJob = viewModelScope.launch {
            _searchState.value = PickerLoadState.Loading
            if (debounceMs > 0L) delay(debounceMs)
            currentCoroutineContext().ensureActive()
            val result = resolver.searchLiveStreams(trimmed)
            currentCoroutineContext().ensureActive()
            _searchState.value = result.fold(
                onSuccess = { PickerLoadState.Loaded(it) },
                onFailure = { PickerLoadState.Error(it.message) },
            )
        }
    }

    private fun resolveSlotPlaylist(slotIndex: Int, stream: Stream, bypassCustomProxy: Boolean) {
        val login = stream.channelLogin?.trim().orEmpty()
        if (login.isEmpty()) {
            onSlotError(slotIndex, SlotErrorKind.STREAM_RESOLVE_FAILED, "Missing channel login")
            return
        }
        cancelResolveJob(slotIndex)
        resolveJobs[slotIndex] = viewModelScope.launch {
            try {
                val result = resolver.resolveLivePlaylistUrl(login, bypassCustomProxy = bypassCustomProxy)
                currentCoroutineContext().ensureActive()
                val currentSlot = _uiState.value.slots.getOrNull(slotIndex)
                if (currentSlot?.stream?.sameChannelAs(stream) != true) return@launch
                result.fold(
                    onSuccess = { url ->
                        val resolvedAt = clockMs()
                        _uiState.update { state ->
                            val latest = state.slots[slotIndex]
                            if (latest.stream?.sameChannelAs(stream) != true) return@update state
                            val updated = state.slots.toMutableList()
                            updated[slotIndex] = latest.copy(
                                resolvedPlaylistUrl = url,
                                resolvedAtElapsedMs = resolvedAt,
                                playbackState = SlotPlaybackState.BUFFERING,
                                errorKind = null,
                                errorDetail = null,
                            )
                            state.copy(slots = updated)
                        }
                    },
                    onFailure = { error ->
                        onSlotError(slotIndex, SlotErrorKind.STREAM_RESOLVE_FAILED, error.message)
                    },
                )
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    private fun updateState(transform: (MultiStreamUiState) -> MultiStreamUiState) {
        _uiState.update(transform)
        persistToSavedState(_uiState.value)
    }

    private fun persistToSavedState(state: MultiStreamUiState) {
        savedStateHandle[STATE_HAS_SAVED] = true
        savedStateHandle[STATE_MODE] = state.mode.name
        savedStateHandle[STATE_LAYOUT] = state.layoutStyle.name
        savedStateHandle[STATE_ARRANGEMENT] = state.twoStreamArrangement.name
        savedStateHandle[STATE_ACTIVE_AUDIO] = state.activeAudioSlotIndex
        savedStateHandle[STATE_FOCUSED_LARGE] = state.focusedLargeSlotIndex
        savedStateHandle[STATE_ALL_MUTED] = state.isAllMuted
        savedStateHandle[STATE_CHAT_VISIBLE] = state.isChatVisible
        for (i in 0 until MultiStreamMode.FOUR.maxSlots) {
            savedStateHandle["$STATE_SLOT_STREAM_PREFIX$i"] = state.slots[i].stream
            savedStateHandle["$STATE_SLOT_CAP_PREFIX$i"] = state.slots[i].qualityCapHeightPx
        }
    }

    private fun restoreFromSavedState(): Boolean {
        if (savedStateHandle.get<Boolean>(STATE_HAS_SAVED) != true) return false
        val mode = savedStateHandle.get<String>(STATE_MODE)
            ?.let { runCatching { MultiStreamMode.valueOf(it) }.getOrNull() }
            ?: MultiStreamMode.TWO
        val layout = savedStateHandle.get<String>(STATE_LAYOUT)
            ?.let { runCatching { MultiStreamLayoutStyle.valueOf(it) }.getOrNull() }
            ?: MultiStreamLayoutStyle.GRID
        val arrangement = savedStateHandle.get<String>(STATE_ARRANGEMENT)
            ?.let { runCatching { TwoStreamArrangement.valueOf(it) }.getOrNull() }
            ?: TwoStreamArrangement.AUTO
        val activeAudio = (savedStateHandle.get<Int>(STATE_ACTIVE_AUDIO) ?: 0).coerceIn(0, mode.maxSlots - 1)
        val focusedLarge = (savedStateHandle.get<Int>(STATE_FOCUSED_LARGE) ?: 0).coerceIn(0, mode.maxSlots - 1)
        val allMuted = savedStateHandle.get<Boolean>(STATE_ALL_MUTED) ?: false
        val chatVisible = savedStateHandle.get<Boolean>(STATE_CHAT_VISIBLE) ?: false

        val toResolve = mutableListOf<Pair<Int, Stream>>()
        val restoredSlots = List(MultiStreamMode.FOUR.maxSlots) { index ->
            val stream = if (index < mode.maxSlots) {
                savedStateHandle.get<Stream>("$STATE_SLOT_STREAM_PREFIX$index")
            } else null
            val cap = savedStateHandle.get<Int?>("$STATE_SLOT_CAP_PREFIX$index")
            if (stream != null && !stream.channelLogin.isNullOrBlank()) {
                toResolve.add(index to stream)
                MultiStreamSlot(
                    slotIndex = index,
                    stream = stream,
                    playbackState = SlotPlaybackState.LOADING,
                    qualityCapHeightPx = cap,
                    reloadToken = nextReloadToken++,
                )
            } else {
                MultiStreamSlot(slotIndex = index)
            }
        }
        _uiState.value = MultiStreamUiState(
            mode = mode,
            layoutStyle = layout,
            twoStreamArrangement = arrangement,
            slots = restoredSlots,
            activeAudioSlotIndex = activeAudio,
            focusedLargeSlotIndex = focusedLarge,
            isAllMuted = allMuted,
            isChatVisible = chatVisible,
        )
        for ((index, stream) in toResolve) {
            resolveSlotPlaylist(index, stream, bypassCustomProxy = false)
        }
        return true
    }

    private fun cancelResolveJob(slotIndex: Int) {
        if (slotIndex in resolveJobs.indices) {
            resolveJobs[slotIndex]?.cancel()
            resolveJobs[slotIndex] = null
        }
    }

    private fun cancelAutoRetryJob(slotIndex: Int) {
        if (slotIndex in autoRetryJobs.indices) {
            autoRetryJobs[slotIndex]?.cancel()
            autoRetryJobs[slotIndex] = null
        }
    }

    private fun firstPopulatedVisibleIndex(slots: List<MultiStreamSlot>, mode: MultiStreamMode): Int? {
        return (0 until mode.maxSlots).firstOrNull { slots[it].isPopulated }
    }

    override fun onCleared() {
        super.onCleared()
        for (i in resolveJobs.indices) {
            cancelResolveJob(i)
            cancelAutoRetryJob(i)
        }
        searchJob?.cancel()
        pickerLoadJob?.cancel()
    }

    companion object {
        /** Re-resolve Twitch signed playlist URLs before their ~20-minute token expires. */
        const val PLAYLIST_URL_MAX_AGE_MS = 12 * 60_000L

        /** Refresh picker live channel lists when older than 60 seconds. */
        const val PICKER_STALE_MS = 60_000L

        /** Bounded per-slot automatic network retries matching LivePlaybackRecovery discipline. */
        const val MAX_AUTO_NETWORK_RETRIES = 3
        internal val NETWORK_RETRY_BACKOFFS_MS = longArrayOf(1_500L, 3_500L, 7_000L)

        private const val STATE_HAS_SAVED = "ms_has_saved"
        private const val STATE_MODE = "ms_mode"
        private const val STATE_LAYOUT = "ms_layout"
        private const val STATE_ARRANGEMENT = "ms_arrangement"
        private const val STATE_ACTIVE_AUDIO = "ms_active_audio"
        private const val STATE_FOCUSED_LARGE = "ms_focused_large"
        private const val STATE_ALL_MUTED = "ms_all_muted"
        private const val STATE_CHAT_VISIBLE = "ms_chat_visible"
        private const val STATE_SLOT_STREAM_PREFIX = "ms_slot_stream_"
        private const val STATE_SLOT_CAP_PREFIX = "ms_slot_cap_"
    }
}
