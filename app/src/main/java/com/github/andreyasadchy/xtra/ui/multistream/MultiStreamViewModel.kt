package com.github.andreyasadchy.xtra.ui.multistream

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.model.ui.Stream
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Configuration-change-surviving state holder for 2-stream and 4-stream Multi-Stream Split View.
 *
 * Core invariants enforced here:
 * - Single active audio slot at a time (or all muted via [MultiStreamUiState.isAllMuted]).
 * - No duplicate channel decoders across visible slots (assigning an already-loaded channel swaps
 *   or focuses it instead of spawning a second ExoPlayer for the same broadcaster).
 * - Shrinking from 4-stream to 2-stream retains the active audio slot (and focused slot) in slots
 *   0..1 and clears slots 2..3 so their decoders are released immediately.
 * - Per-slot error & decoder fallback state transitions stay isolated from sibling tiles.
 */
@HiltViewModel
class MultiStreamViewModel internal constructor(
    private val resolver: MultiStreamStreamResolver,
) : ViewModel() {

    @Inject
    constructor(
        defaultResolver: DefaultMultiStreamStreamResolver,
    ) : this(defaultResolver as MultiStreamStreamResolver)

    private val _uiState = MutableStateFlow(MultiStreamUiState())
    val uiState: StateFlow<MultiStreamUiState> = _uiState.asStateFlow()

    private val _followedLiveState = MutableStateFlow<PickerLoadState>(PickerLoadState.Idle)
    val followedLiveState: StateFlow<PickerLoadState> = _followedLiveState.asStateFlow()

    private val _popularLiveState = MutableStateFlow<PickerLoadState>(PickerLoadState.Idle)
    val popularLiveState: StateFlow<PickerLoadState> = _popularLiveState.asStateFlow()

    private val _searchState = MutableStateFlow<PickerLoadState>(PickerLoadState.Idle)
    val searchState: StateFlow<PickerLoadState> = _searchState.asStateFlow()

    private val resolveJobs = arrayOfNulls<Job>(MultiStreamMode.FOUR.maxSlots)
    private var searchJob: Job? = null
    private var pickerLoadJob: Job? = null
    private var initialized = false
    private var nextReloadToken = 1L

    /**
     * Initializes the session once (idempotent across activity recreation / config changes).
     */
    fun initialize(initialStream: Stream?, initialMode: MultiStreamMode = MultiStreamMode.TWO) {
        if (initialized) return
        initialized = true
        _uiState.update { it.copy(mode = initialMode) }
        if (initialStream != null && !initialStream.channelLogin.isNullOrBlank()) {
            setSlotStream(0, initialStream)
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
            _uiState.update { state ->
                state.copy(
                    mode = MultiStreamMode.FOUR,
                    swapSourceSlotIndex = null,
                )
            }
            return
        }

        // Shrinking FOUR -> TWO: preserve the active audio stream + one companion stream.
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

        // Cancel any in-flight resolution jobs for indices that are being reassigned/cleared,
        // and re-resolve if a kept slot was still loading in slot 2 or 3.
        val movedLoadingSlots = mutableListOf<Pair<Int, Stream>>()
        val newSlots = List(MultiStreamMode.FOUR.maxSlots) { index ->
            val keptSlot = kept.getOrNull(index)
            if (keptSlot != null) {
                if (keptSlot.slotIndex != index && keptSlot.resolvedPlaylistUrl == null && keptSlot.stream != null) {
                    movedLoadingSlots.add(index to keptSlot.stream)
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

        _uiState.update { state ->
            state.copy(
                mode = MultiStreamMode.TWO,
                slots = newSlots,
                activeAudioSlotIndex = newActiveIndex,
                focusedLargeSlotIndex = newLargeIndex,
                swapSourceSlotIndex = null,
            )
        }
        for ((index, stream) in movedLoadingSlots) {
            resolveSlotPlaylist(index, stream)
        }
    }

    fun toggleMode() {
        val next = if (_uiState.value.mode == MultiStreamMode.TWO) MultiStreamMode.FOUR else MultiStreamMode.TWO
        setMode(next)
    }

    fun setLayoutStyle(style: MultiStreamLayoutStyle) {
        _uiState.update { state ->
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
        _uiState.update { it.copy(twoStreamArrangement = arrangement) }
    }

    fun cycleTwoStreamArrangement(currentlyWide: Boolean) {
        val current = _uiState.value
        val next = when (current.twoStreamArrangement) {
            TwoStreamArrangement.AUTO -> if (currentlyWide) TwoStreamArrangement.STACKED else TwoStreamArrangement.SIDE_BY_SIDE
            TwoStreamArrangement.SIDE_BY_SIDE -> TwoStreamArrangement.STACKED
            TwoStreamArrangement.STACKED -> TwoStreamArrangement.SIDE_BY_SIDE
        }
        _uiState.update {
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
        val token = nextReloadToken++
        val hadPopulatedBefore = state.populatedVisibleCount > 0
        val newSlot = MultiStreamSlot(
            slotIndex = slotIndex,
            stream = stream,
            playbackState = SlotPlaybackState.LOADING,
            errorKind = null,
            errorDetail = null,
            resolvedPlaylistUrl = null,
            availableQualities = emptyList(),
            qualityCapHeightPx = null,
            userOverrideQuality = null,
            effectiveQualityLabel = null,
            decoderFallbackStep = 0,
            retryCount = 0,
            reloadToken = token,
        )
        _uiState.update { current ->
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
        resolveSlotPlaylist(slotIndex, stream)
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
        _uiState.update { current ->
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
     * Swaps two visible slots while keeping audio focus and primary-large focus attached to the
     * same stream so rearranging tiles never unexpectedly switches audio.
     */
    fun swapSlots(indexA: Int, indexB: Int) {
        val state = _uiState.value
        val max = state.mode.maxSlots
        if (indexA !in 0 until max || indexB !in 0 until max || indexA == indexB) {
            _uiState.update { it.copy(swapSourceSlotIndex = null) }
            return
        }
        val slotA = state.slots[indexA]
        val slotB = state.slots[indexB]
        val jobA = resolveJobs[indexA]
        val jobB = resolveJobs[indexB]
        // Cancel in-flight resolve jobs tied to old indices and re-trigger at swapped indices.
        val needsResolveA = jobA?.isActive == true && slotA.resolvedPlaylistUrl == null && slotA.stream != null
        val needsResolveB = jobB?.isActive == true && slotB.resolvedPlaylistUrl == null && slotB.stream != null
        if (needsResolveA) cancelResolveJob(indexA)
        if (needsResolveB) cancelResolveJob(indexB)

        _uiState.update { current ->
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
        if (needsResolveA) resolveSlotPlaylist(indexB, slotA.stream)
        if (needsResolveB) resolveSlotPlaylist(indexA, slotB.stream)
    }

    fun beginSwap(slotIndex: Int) {
        val state = _uiState.value
        if (slotIndex !in 0 until state.mode.maxSlots) return
        val existingSource = state.swapSourceSlotIndex
        if (existingSource == null) {
            _uiState.update { it.copy(swapSourceSlotIndex = slotIndex) }
        } else if (existingSource == slotIndex) {
            _uiState.update { it.copy(swapSourceSlotIndex = null) }
        } else {
            swapSlots(existingSource, slotIndex)
        }
    }

    fun cancelSwap() {
        _uiState.update { it.copy(swapSourceSlotIndex = null) }
    }

    /**
     * Switches audio & chat focus to [slotIndex]. Enforces the single-active-audio invariant and
     * clears mute-all so selecting a tile makes it immediately audible.
     */
    fun selectAudioSlot(slotIndex: Int) {
        val state = _uiState.value
        if (slotIndex !in 0 until state.mode.maxSlots) return
        if (state.slots[slotIndex].isEmpty) return
        _uiState.update {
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
        _uiState.update {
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
        _uiState.update { it.copy(isAllMuted = !it.isAllMuted) }
    }

    fun setAllMuted(muted: Boolean) {
        _uiState.update { it.copy(isAllMuted = muted) }
    }

    fun toggleChatVisible() {
        _uiState.update { it.copy(isChatVisible = !it.isChatVisible) }
    }

    fun setChatVisible(visible: Boolean) {
        _uiState.update { it.copy(isChatVisible = visible) }
    }

    fun setOverlayControlsVisible(visible: Boolean) {
        _uiState.update { it.copy(overlayControlsVisible = visible) }
    }

    fun setSlotQualityCap(slotIndex: Int, capHeightPx: Int?) {
        if (slotIndex !in 0 until MultiStreamMode.FOUR.maxSlots) return
        _uiState.update { current ->
            val slot = current.slots[slotIndex]
            if (slot.isEmpty) return@update current
            val updated = current.slots.toMutableList()
            updated[slotIndex] = slot.copy(
                qualityCapHeightPx = capHeightPx,
                userOverrideQuality = null,
                decoderFallbackStep = 0,
            )
            current.copy(slots = updated)
        }
    }

    fun setSlotQualityOverride(slotIndex: Int, quality: VideoQuality?) {
        if (slotIndex !in 0 until MultiStreamMode.FOUR.maxSlots) return
        _uiState.update { current ->
            val slot = current.slots[slotIndex]
            if (slot.isEmpty) return@update current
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
    }

    fun onSlotPlaybackStateChanged(slotIndex: Int, playbackState: SlotPlaybackState) {
        if (slotIndex !in 0 until MultiStreamMode.FOUR.maxSlots) return
        _uiState.update { current ->
            val slot = current.slots[slotIndex]
            if (slot.isEmpty) return@update current
            val updated = current.slots.toMutableList()
            updated[slotIndex] = slot.copy(
                playbackState = playbackState,
                errorKind = if (playbackState == SlotPlaybackState.PLAYING) null else slot.errorKind,
                errorDetail = if (playbackState == SlotPlaybackState.PLAYING) null else slot.errorDetail,
            )
            current.copy(slots = updated)
        }
    }

    fun onSlotQualitiesAvailable(slotIndex: Int, qualities: List<VideoQuality>) {
        if (slotIndex !in 0 until MultiStreamMode.FOUR.maxSlots) return
        _uiState.update { current ->
            val slot = current.slots[slotIndex]
            if (slot.isEmpty) return@update current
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
     */
    fun onSlotError(slotIndex: Int, errorKind: SlotErrorKind, detail: String? = null) {
        if (slotIndex !in 0 until MultiStreamMode.FOUR.maxSlots) return
        _uiState.update { current ->
            val slot = current.slots[slotIndex]
            if (slot.isEmpty) return@update current
            val updated = current.slots.toMutableList()
            updated[slotIndex] = slot.copy(
                playbackState = SlotPlaybackState.ERROR,
                errorKind = errorKind,
                errorDetail = detail,
            )
            current.copy(slots = updated)
        }
    }

    /**
     * Retries playback for [slotIndex]. When [stepDownQuality] is true (e.g. after a MediaCodec
     * initialization error), steps down the quality cap before reloading so hardware decoders
     * recover cleanly.
     */
    fun retrySlot(slotIndex: Int, stepDownQuality: Boolean = false) {
        val current = _uiState.value
        val slot = current.slots.getOrNull(slotIndex) ?: return
        val stream = slot.stream ?: return
        val token = nextReloadToken++

        val nextStep = if (stepDownQuality) slot.decoderFallbackStep + 1 else slot.decoderFallbackStep
        val shouldReResolve = slot.resolvedPlaylistUrl.isNullOrBlank() ||
            slot.errorKind == SlotErrorKind.STREAM_RESOLVE_FAILED ||
            slot.errorKind == SlotErrorKind.OFFLINE ||
            slot.errorKind == SlotErrorKind.NETWORK_ERROR

        _uiState.update { state ->
            val updated = state.slots.toMutableList()
            updated[slotIndex] = slot.copy(
                playbackState = SlotPlaybackState.LOADING,
                errorKind = null,
                errorDetail = null,
                resolvedPlaylistUrl = if (shouldReResolve) null else slot.resolvedPlaylistUrl,
                decoderFallbackStep = nextStep,
                retryCount = slot.retryCount + 1,
                reloadToken = token,
            )
            state.copy(slots = updated)
        }

        if (shouldReResolve) {
            resolveSlotPlaylist(slotIndex, stream)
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
        if (!forceRefresh && _followedLiveState.value is PickerLoadState.Loaded) return
        pickerLoadJob?.cancel()
        pickerLoadJob = viewModelScope.launch {
            _followedLiveState.value = PickerLoadState.Loading
            _popularLiveState.value = PickerLoadState.Loading

            val followedResult = resolver.loadFollowedLiveStreams()
            _followedLiveState.value = followedResult.fold(
                onSuccess = { PickerLoadState.Loaded(it) },
                onFailure = { PickerLoadState.Error(it.message) },
            )

            val popularResult = resolver.loadPopularLiveStreams()
            _popularLiveState.value = popularResult.fold(
                onSuccess = { PickerLoadState.Loaded(it) },
                onFailure = { PickerLoadState.Error(it.message) },
            )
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
            val result = resolver.searchLiveStreams(trimmed)
            _searchState.value = result.fold(
                onSuccess = { PickerLoadState.Loaded(it) },
                onFailure = { PickerLoadState.Error(it.message) },
            )
        }
    }

    private fun resolveSlotPlaylist(slotIndex: Int, stream: Stream) {
        val login = stream.channelLogin?.trim().orEmpty()
        if (login.isEmpty()) {
            onSlotError(slotIndex, SlotErrorKind.STREAM_RESOLVE_FAILED, "Missing channel login")
            return
        }
        cancelResolveJob(slotIndex)
        resolveJobs[slotIndex] = viewModelScope.launch {
            try {
                val result = resolver.resolveLivePlaylistUrl(login)
                // Verify the slot still holds the same channel before applying.
                val currentSlot = _uiState.value.slots.getOrNull(slotIndex)
                if (currentSlot?.stream?.sameChannelAs(stream) != true) return@launch
                result.fold(
                    onSuccess = { url ->
                        _uiState.update { state ->
                            val latest = state.slots[slotIndex]
                            if (latest.stream?.sameChannelAs(stream) != true) return@update state
                            val updated = state.slots.toMutableList()
                            updated[slotIndex] = latest.copy(
                                resolvedPlaylistUrl = url,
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

    private fun cancelResolveJob(slotIndex: Int) {
        if (slotIndex in resolveJobs.indices) {
            resolveJobs[slotIndex]?.cancel()
            resolveJobs[slotIndex] = null
        }
    }

    private fun firstPopulatedVisibleIndex(slots: List<MultiStreamSlot>, mode: MultiStreamMode): Int? {
        return (0 until mode.maxSlots).firstOrNull { slots[it].isPopulated }
    }

    override fun onCleared() {
        super.onCleared()
        for (i in resolveJobs.indices) {
            cancelResolveJob(i)
        }
        searchJob?.cancel()
        pickerLoadJob?.cancel()
    }
}
