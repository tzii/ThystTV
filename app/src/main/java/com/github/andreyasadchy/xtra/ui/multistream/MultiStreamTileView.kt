package com.github.andreyasadchy.xtra.ui.multistream

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.ViewMultiStreamTileBinding
import com.github.andreyasadchy.xtra.ui.player.PlayerPanelTheme
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.applyTvFocusOutline
import com.github.andreyasadchy.xtra.util.prefs
import kotlin.math.roundToInt

/**
 * Self-contained tile view for a single Multi-Stream slot (0..3).
 *
 * Renders the video canvas, active audio/focus border, auto-hiding overlay chrome, compact mode
 * for small phone 1+3 tiles, empty "+ Add stream" callout, loading spinner, and per-tile isolated
 * error overlay (including lower-quality fallback for hardware MediaCodec errors).
 */
@OptIn(UnstableApi::class)
class MultiStreamTileView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    interface Callbacks {
        fun onTileClicked(slotIndex: Int)
        fun onTileLongClicked(slotIndex: Int)
        fun onAddStreamClicked(slotIndex: Int)
        fun onAudioBadgeClicked(slotIndex: Int)
        fun onQualityClicked(slotIndex: Int)
        fun onFocusExpandClicked(slotIndex: Int)
        fun onSwapClicked(slotIndex: Int)
        fun onPromoteFullPlayerClicked(slotIndex: Int)
        fun onRemoveClicked(slotIndex: Int)
        fun onRetryClicked(slotIndex: Int, stepDownQuality: Boolean)
        fun onMoreActionsClicked(slotIndex: Int)
    }

    val binding: ViewMultiStreamTileBinding =
        ViewMultiStreamTileBinding.inflate(LayoutInflater.from(context), this)

    val textureView: TextureView get() = binding.tileTextureView

    private var slotIndex: Int = 0
    private var callbacks: Callbacks? = null
    private var lastCompact: Boolean? = null
    private var lastControlsVisible: Boolean = true
    private var lastPopulated: Boolean = false

    private val borderDrawable = GradientDrawable().apply {
        setColor(Color.TRANSPARENT)
    }

    init {
        setBackgroundColor(0xFF0E0D10.toInt())
        clipToPadding = false
        clipChildren = true
        binding.tileAspectFrame.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        binding.tileAspectFrame.setAspectRatio(16f / 9f)
        binding.tileBorderOverlay.background = borderDrawable
        isClickable = true
        isFocusable = true
    }

    fun configure(slotIndex: Int, isTv: Boolean, callbacks: Callbacks) {
        this.slotIndex = slotIndex
        this.callbacks = callbacks
        if (isTv) {
            applyTvFocusOutline()
            // Keep D-pad focus on the tile root so remote navigation moves cleanly tile-to-tile;
            // Menu / Long-press OK opens the full Tile Actions dialog.
            listOf(
                binding.tileEmptyContainer,
                binding.tileAudioBadge,
                binding.tileQualityChip,
                binding.tileBtnFocus,
                binding.tileBtnSwap,
                binding.tileBtnPromote,
                binding.tileBtnRemove,
                binding.tileBtnMore,
            ).forEach { it.isFocusable = false }
            listOf(
                binding.tileErrorRetry,
                binding.tileErrorLowerQuality,
                binding.tileErrorRemove,
            ).forEach { it.applyTvFocusOutline() }
        }
        setOnClickListener {
            if (lastPopulated) {
                callbacks.onTileClicked(slotIndex)
            } else {
                callbacks.onAddStreamClicked(slotIndex)
            }
        }
        setOnLongClickListener {
            callbacks.onTileLongClicked(slotIndex)
            true
        }
        binding.tileEmptyContainer.setOnClickListener { callbacks.onAddStreamClicked(slotIndex) }
        binding.tileAudioBadge.setOnClickListener { callbacks.onAudioBadgeClicked(slotIndex) }
        binding.tileQualityChip.setOnClickListener { callbacks.onQualityClicked(slotIndex) }
        binding.tileBtnFocus.setOnClickListener { callbacks.onFocusExpandClicked(slotIndex) }
        binding.tileBtnSwap.setOnClickListener { callbacks.onSwapClicked(slotIndex) }
        binding.tileBtnPromote.setOnClickListener { callbacks.onPromoteFullPlayerClicked(slotIndex) }
        binding.tileBtnRemove.setOnClickListener { callbacks.onRemoveClicked(slotIndex) }
        binding.tileBtnMore.setOnClickListener { callbacks.onMoreActionsClicked(slotIndex) }
        binding.tileErrorRetry.setOnClickListener { callbacks.onRetryClicked(slotIndex, stepDownQuality = false) }
        binding.tileErrorLowerQuality.setOnClickListener { callbacks.onRetryClicked(slotIndex, stepDownQuality = true) }
        binding.tileErrorRemove.setOnClickListener { callbacks.onRemoveClicked(slotIndex) }
    }

    fun setVideoAspectRatio(ratio: Float) {
        if (ratio.isFinite() && ratio > 0f) {
            binding.tileAspectFrame.setAspectRatio(ratio)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateCompactChrome(w, h)
    }

    fun bind(
        slot: MultiStreamSlot,
        state: MultiStreamUiState,
        effectiveCapHeightPx: Int,
        spoilerDisplay: MultiStreamSpoilerPolicy.MaskedStreamDisplay?,
        isTv: Boolean,
    ) {
        val density = resources.displayMetrics.density
        val gestureColors = PlayerPanelTheme.gestureFeedback(context)
        val isPopulated = slot.isPopulated
        val isActiveAudio = state.activeAudioSlotIndex == slot.slotIndex && isPopulated
        val isAudible = state.isSlotAudible(slot.slotIndex)
        val isPrimaryLarge = state.isSlotPrimaryLarge(slot.slotIndex)
        val isSwapSource = state.swapSourceSlotIndex == slot.slotIndex
        val isSwapTarget = state.swapSourceSlotIndex != null && state.swapSourceSlotIndex != slot.slotIndex

        lastPopulated = isPopulated
        lastControlsVisible = state.overlayControlsVisible

        // Border reflects active audio focus or swap-mode selection.
        val (strokeWidthDp, strokeColor) = when {
            isSwapSource -> 3f to Color.parseColor("#FFB74D")
            isSwapTarget -> 2f to ColorUtils.setAlphaComponent(gestureColors.accent, 0xB0)
            isActiveAudio -> 2.5f to gestureColors.accent
            else -> 1f to 0x33FFFFFF
        }
        borderDrawable.setStroke((strokeWidthDp * density).roundToInt().coerceAtLeast(1), strokeColor)
        binding.tileBorderOverlay.invalidate()

        // Layer visibility
        binding.tileEmptyContainer.isVisible = !isPopulated
        binding.tileAspectFrame.isVisible = isPopulated && slot.playbackState != SlotPlaybackState.ERROR &&
            effectiveCapHeightPx != MultiStreamQualityPolicy.CAP_AUDIO_ONLY
        binding.tileAudioOnlyPlaceholder.isVisible = isPopulated && slot.playbackState != SlotPlaybackState.ERROR &&
            effectiveCapHeightPx == MultiStreamQualityPolicy.CAP_AUDIO_ONLY
        binding.tileLoadingContainer.isVisible = isPopulated &&
            (slot.playbackState == SlotPlaybackState.LOADING || slot.playbackState == SlotPlaybackState.BUFFERING)
        binding.tileErrorContainer.isVisible = isPopulated && slot.playbackState == SlotPlaybackState.ERROR

        if (!isPopulated) {
            binding.tileTopOverlay.isVisible = false
            binding.tileBottomOverlay.isVisible = false
            binding.tileSwapBanner.isVisible = isSwapTarget
            binding.tileSwapBanner.text = context.getString(R.string.multi_stream_tap_to_swap_here)
            binding.tileEmptyHint.text = context.getString(R.string.multi_stream_add_stream)
            contentDescription = context.getString(R.string.multi_stream_slot_empty_cd, slot.slotIndex + 1)
            return
        }

        val channelName = spoilerDisplay?.channelName
            ?: slot.stream?.channelName
            ?: slot.stream?.channelLogin
            ?: ""

        binding.tileChannelName.text = channelName
        binding.tileAudioOnlyChannel.text = channelName
        binding.tileLoadingChannel.text = channelName

        // Live status + viewer count (masked if Spoiler Shielded)
        val truncate = context.prefs().getBoolean(C.UI_TRUNCATEVIEWCOUNT, true)
        val viewerCount = spoilerDisplay?.viewerCount
        binding.tileStatusBadge.text = if (viewerCount != null && viewerCount > 0) {
            TwitchApiHelper.formatCount(viewerCount, truncate)
        } else {
            context.getString(R.string.multi_stream_live_badge)
        }

        // Speaker / audio focus indicator
        binding.tileAudioBadge.setImageResource(
            if (isAudible) R.drawable.baseline_volume_up_black_24 else R.drawable.baseline_volume_off_black_24
        )
        binding.tileAudioBadge.imageTintList = ColorStateList.valueOf(
            if (isAudible) gestureColors.accent else 0xB3FFFFFF.toInt()
        )
        binding.tileAudioBadge.contentDescription = context.getString(
            if (isAudible) R.string.multi_stream_audio_active_cd else R.string.multi_stream_switch_audio_cd,
            channelName,
        )

        // Quality pill badge
        val qualityLabel = slot.effectiveQualityLabel
            ?: MultiStreamQualityPolicy.shortCapBadge(effectiveCapHeightPx)
        binding.tileQualityChip.text = qualityLabel
        binding.tileQualityChip.contentDescription = context.getString(
            R.string.multi_stream_quality_cd,
            channelName,
            qualityLabel,
        )

        // Swap banner
        binding.tileSwapBanner.isVisible = isSwapSource || isSwapTarget
        if (isSwapSource) {
            binding.tileSwapBanner.text = context.getString(R.string.multi_stream_swap_source_hint)
        } else if (isSwapTarget) {
            binding.tileSwapBanner.text = context.getString(R.string.multi_stream_tap_to_swap_here)
        }

        // Focus / expand icon reflects current role
        binding.tileBtnFocus.setImageResource(
            if (isPrimaryLarge) R.drawable.ic_multistream_grid_24 else R.drawable.ic_multistream_focus_24
        )
        binding.tileBtnFocus.contentDescription = context.getString(
            if (isPrimaryLarge) R.string.multi_stream_layout_grid else R.string.multi_stream_expand_focus,
        )

        // Error overlay text & decoder step-down button
        if (slot.playbackState == SlotPlaybackState.ERROR) {
            binding.tileErrorChannel.text = channelName
            val errorRes = when (slot.errorKind) {
                SlotErrorKind.DECODER_INIT_FAILED -> R.string.multi_stream_error_decoder
                SlotErrorKind.OFFLINE -> R.string.multi_stream_error_offline
                SlotErrorKind.NETWORK_ERROR -> R.string.multi_stream_error_network
                SlotErrorKind.STREAM_RESOLVE_FAILED -> R.string.multi_stream_error_resolve
                else -> R.string.multi_stream_error_playback
            }
            binding.tileErrorMessage.text = context.getString(errorRes)
            val showStepDown = slot.errorKind == SlotErrorKind.DECODER_INIT_FAILED &&
                effectiveCapHeightPx != MultiStreamQualityPolicy.CAP_AUDIO_ONLY
            binding.tileErrorLowerQuality.isVisible = showStepDown
            if (showStepDown) {
                val nextCap = MultiStreamQualityPolicy.nextLowerCap(effectiveCapHeightPx)
                val nextLabel = MultiStreamQualityPolicy.shortCapBadge(nextCap)
                binding.tileErrorLowerQuality.text = context.getString(R.string.multi_stream_try_lower_quality, nextLabel)
            }
        }

        // Overlay chrome visibility: always show top info while loading/error; auto-hide on video.
        val showOverlays = state.overlayControlsVisible ||
            slot.playbackState == SlotPlaybackState.LOADING ||
            slot.playbackState == SlotPlaybackState.ERROR ||
            isSwapSource ||
            isSwapTarget
        binding.tileTopOverlay.isVisible = showOverlays
        // On TV, tile child buttons stay non-focusable so D-pad moves cleanly tile-to-tile;
        // Menu / Long-press OK opens the full Tile Actions dialog!
        val showBottomActionBar = showOverlays && !isTv && slot.playbackState != SlotPlaybackState.ERROR
        binding.tileBottomOverlay.isVisible = showBottomActionBar
        updateCompactChrome(width, height)

        contentDescription = if (isAudible) {
            context.getString(R.string.multi_stream_tile_active_cd, channelName)
        } else {
            context.getString(R.string.multi_stream_tile_muted_cd, channelName)
        }
    }

    private fun updateCompactChrome(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val density = resources.displayMetrics.density
        val widthDp = w / density
        val heightDp = h / density
        // Small tiles (e.g. 3-up bottom strip on portrait phone) collapse bottom quick buttons
        // into a single More button + Remove so nothing clips or overlaps.
        val compact = widthDp < 220f || heightDp < 150f
        lastCompact = compact
        binding.tileStatusBadge.isVisible = widthDp >= 150f
        binding.tileQualityChip.isVisible = widthDp >= 180f
        binding.tileBtnFocus.isVisible = !compact
        binding.tileBtnSwap.isVisible = !compact
        binding.tileBtnPromote.isVisible = !compact
        binding.tileBtnMore.isVisible = compact
    }
}
