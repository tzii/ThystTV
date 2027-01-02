package com.github.andreyasadchy.xtra.ui.multistream

import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.model.ui.Stream

/** Number of concurrent tiles shown in Multi-Stream mode. */
enum class MultiStreamMode(val maxSlots: Int) {
    TWO(2),
    FOUR(4),
}

/** How tiles share the available stage area. */
enum class MultiStreamLayoutStyle {
    /** Equal tiles: 2-split (stacked or side-by-side) or 2x2 grid. */
    GRID,
    /** 1 large primary tile + remaining smaller tiles in a strip. */
    FOCUS,
}

/** Orientation override for 2-stream GRID mode. */
enum class TwoStreamArrangement {
    /** Portrait stacks vertically; landscape/wide/TV places side by side. */
    AUTO,
    STACKED,
    SIDE_BY_SIDE,
}

enum class SlotPlaybackState {
    EMPTY,
    LOADING,
    BUFFERING,
    PLAYING,
    ERROR,
}

enum class SlotErrorKind {
    STREAM_RESOLVE_FAILED,
    OFFLINE,
    DECODER_INIT_FAILED,
    NETWORK_ERROR,
    PLAYBACK_ERROR,
}

data class MultiStreamSlot(
    val slotIndex: Int,
    val stream: Stream? = null,
    val playbackState: SlotPlaybackState = SlotPlaybackState.EMPTY,
    val errorKind: SlotErrorKind? = null,
    val errorDetail: String? = null,
    val resolvedPlaylistUrl: String? = null,
    /** Elapsed-realtime timestamp when [resolvedPlaylistUrl] was fetched (0 if unknown). */
    val resolvedAtElapsedMs: Long = 0L,
    /** One-way fallback to direct Twitch resolution when a custom stream proxy fails. */
    val bypassCustomProxy: Boolean = false,
    val availableQualities: List<VideoQuality> = emptyList(),
    /**
     * Quality height cap in pixels:
     * - `null`: use smart default cap from [MultiStreamQualityPolicy]
     * - [MultiStreamQualityPolicy.CAP_UNCAPPED] (0): Auto uncapped (highest available)
     * - [MultiStreamQualityPolicy.CAP_AUDIO_ONLY] (-1): Audio-only (video track disabled)
     * - positive height (e.g. 1080, 720, 480, 360, 160): cap video height to this many pixels
     */
    val qualityCapHeightPx: Int? = null,
    /** Optional specific variant picked by the viewer from the per-tile quality menu. */
    val userOverrideQuality: VideoQuality? = null,
    val effectiveQualityLabel: String? = null,
    val decoderFallbackStep: Int = 0,
    val autoNetworkRetries: Int = 0,
    val retryCount: Int = 0,
    val reloadToken: Long = 0L,
) {
    val isEmpty: Boolean get() = stream == null
    val isPopulated: Boolean get() = stream != null

    /** Stable identity for reusing an active ExoPlayer across swaps and 4->2 re-indexing. */
    val runtimeKey: String?
        get() = stream?.let { "${it.channelIdentityKey()}#$reloadToken" }
}

data class MultiStreamUiState(
    val mode: MultiStreamMode = MultiStreamMode.TWO,
    val layoutStyle: MultiStreamLayoutStyle = MultiStreamLayoutStyle.GRID,
    val twoStreamArrangement: TwoStreamArrangement = TwoStreamArrangement.AUTO,
    val slots: List<MultiStreamSlot> = List(MultiStreamMode.FOUR.maxSlots) { MultiStreamSlot(slotIndex = it) },
    val activeAudioSlotIndex: Int = 0,
    val focusedLargeSlotIndex: Int = 0,
    val isAllMuted: Boolean = false,
    val isChatVisible: Boolean = false,
    val overlayControlsVisible: Boolean = true,
    val swapSourceSlotIndex: Int? = null,
) {
    val visibleSlots: List<MultiStreamSlot>
        get() = slots.take(mode.maxSlots)

    val activeSlot: MultiStreamSlot?
        get() = visibleSlots.getOrNull(activeAudioSlotIndex)?.takeIf { it.isPopulated }

    val populatedVisibleCount: Int
        get() = visibleSlots.count { it.isPopulated }

    val hasEmptyVisibleSlot: Boolean
        get() = visibleSlots.any { it.isEmpty }

    fun isSlotAudible(slotIndex: Int): Boolean {
        if (isAllMuted) return false
        if (slotIndex !in 0 until mode.maxSlots) return false
        val slot = slots.getOrNull(slotIndex) ?: return false
        return slot.isPopulated && slotIndex == activeAudioSlotIndex
    }

    fun isSlotPrimaryLarge(slotIndex: Int): Boolean {
        if (slotIndex !in 0 until mode.maxSlots) return false
        return layoutStyle == MultiStreamLayoutStyle.FOCUS && slotIndex == focusedLargeSlotIndex
    }
}

sealed interface PickerLoadState {
    data object Idle : PickerLoadState
    data object Loading : PickerLoadState
    data class Loaded(val streams: List<Stream>) : PickerLoadState
    data class Error(val message: String?) : PickerLoadState
}

internal fun Stream.channelIdentityKey(): String {
    val id = channelId?.trim()?.takeIf { it.isNotEmpty() }
    if (id != null) return "id:$id"
    val login = channelLogin?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    if (login != null) return "login:$login"
    return "name:${channelName?.trim()?.lowercase().orEmpty()}"
}

internal fun Stream.sameChannelAs(other: Stream?): Boolean {
    if (other == null) return false
    if (!channelId.isNullOrBlank() && !other.channelId.isNullOrBlank()) {
        return channelId == other.channelId
    }
    if (!channelLogin.isNullOrBlank() && !other.channelLogin.isNullOrBlank()) {
        return channelLogin.equals(other.channelLogin, ignoreCase = true)
    }
    return false
}
