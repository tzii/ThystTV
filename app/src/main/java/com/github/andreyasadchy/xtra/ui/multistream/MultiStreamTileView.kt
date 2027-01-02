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
 * for small phone 1+3 tiles and compact error layouts (including at 200% font scale), empty
 * "+ Add stream" callout, loading spinner, and per-tile isolated error overlay.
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
    private var lastPopulated: Boolean = false
    private var lastIsError: Boolean = false
    private var lastShowStepDown: Boolean = false
    private var lastMeasuredWidthPx: Int = 0
    private var lastMeasuredHeightPx: Int = 0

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
            // pressing OK on an error tile enters its Retry/Lower Quality actions, and Menu /
            // Long-press OK opens the full Tile Actions dialog.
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
                binding.tileErrorMore,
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
        binding.tileErrorMore.setOnClickListener { callbacks.onMoreActionsClicked(slotIndex) }
    }

    /** Moves focus into the tile's primary visible error action (used for Android TV OK on error tiles). */
    fun focusPrimaryErrorAction(): Boolean {
        if (!binding.tileErrorContainer.isVisible) return false
        val target = when {
            binding.tileErrorLowerQuality.isVisible -> binding.tileErrorLowerQuality
            binding.tileErrorRetry.isVisible -> binding.tileErrorRetry
            binding.tileErrorMore.isVisible -> binding.tileErrorMore
            else -> null
        } ?: return false
        return target.requestFocus()
    }

    fun setVideoAspectRatio(ratio: Float) {
        if (ratio.isFinite() && ratio > 0f) {
            binding.tileAspectFrame.setAspectRatio(ratio)
        }
    }

    /** Offsets the top scrim below the overlaid activity top bar on top-row tiles without resizing video. */
    fun setTopBarInsetPx(insetPx: Int) {
        val lp = binding.tileTopOverlay.layoutParams as FrameLayout.LayoutParams
        val target = insetPx.coerceAtLeast(0)
        if (lp.topMargin != target) {
            lp.topMargin = target
            binding.tileTopOverlay.layoutParams = lp
        }
    }

    /**
     * Applies this tile's exact target size and top-bar clearance BEFORE the measure/layout pass
     * runs so compact button visibilities and top-bar margins always take effect in the same frame.
     */
    fun applyLayoutGeometry(widthPx: Int, heightPx: Int, topBarInsetPx: Int) {
        lastMeasuredWidthPx = widthPx
        lastMeasuredHeightPx = heightPx
        val lp = binding.tileTopOverlay.layoutParams as FrameLayout.LayoutParams
        val targetMargin = topBarInsetPx.coerceAtLeast(0)
        if (lp.topMargin != targetMargin) {
            lp.topMargin = targetMargin
        }
        updateCompactChrome(widthPx, heightPx)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (w > 0 && h > 0) {
            lastMeasuredWidthPx = w
            lastMeasuredHeightPx = h
            updateCompactChrome(w, h)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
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
        lastIsError = isPopulated && slot.playbackState == SlotPlaybackState.ERROR

        val (strokeWidthDp, strokeColor) = when {
            isSwapSource -> 3f to Color.parseColor("#FFB74D")
            isSwapTarget -> 2f to ColorUtils.setAlphaComponent(gestureColors.accent, 0xB0)
            isActiveAudio -> 2.5f to gestureColors.accent
            else -> 1f to 0x33FFFFFF
        }
        borderDrawable.setStroke((strokeWidthDp * density).roundToInt().coerceAtLeast(1), strokeColor)
        binding.tileBorderOverlay.invalidate()

        // Layer visibility
        val isLoading = isPopulated &&
            (slot.playbackState == SlotPlaybackState.LOADING || slot.playbackState == SlotPlaybackState.BUFFERING)
        binding.tileEmptyContainer.isVisible = !isPopulated
        binding.tileAspectFrame.isVisible = isPopulated && !lastIsError &&
            effectiveCapHeightPx != MultiStreamQualityPolicy.CAP_AUDIO_ONLY
        binding.tileAudioOnlyPlaceholder.isVisible = isPopulated && !lastIsError && !isLoading &&
            effectiveCapHeightPx == MultiStreamQualityPolicy.CAP_AUDIO_ONLY
        binding.tileLoadingContainer.isVisible = isLoading
        binding.tileErrorContainer.isVisible = lastIsError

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

        val truncate = context.prefs().getBoolean(C.UI_TRUNCATEVIEWCOUNT, true)
        val viewerCount = spoilerDisplay?.viewerCount
        binding.tileStatusBadge.text = if (viewerCount != null && viewerCount > 0) {
            TwitchApiHelper.formatCount(viewerCount, truncate)
        } else {
            context.getString(R.string.multi_stream_live_badge)
        }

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

        val qualityLabel = slot.effectiveQualityLabel
            ?: MultiStreamQualityPolicy.localizedCapBadge(context, effectiveCapHeightPx)
        binding.tileQualityChip.text = qualityLabel
        binding.tileQualityChip.contentDescription = context.getString(
            R.string.multi_stream_quality_cd,
            channelName,
            qualityLabel,
        )

        binding.tileSwapBanner.isVisible = isSwapSource || isSwapTarget
        if (isSwapSource) {
            binding.tileSwapBanner.text = context.getString(R.string.multi_stream_swap_source_hint)
        } else if (isSwapTarget) {
            binding.tileSwapBanner.text = context.getString(R.string.multi_stream_tap_to_swap_here)
        }

        binding.tileBtnFocus.setImageResource(
            if (isPrimaryLarge) R.drawable.ic_multistream_grid_24 else R.drawable.ic_multistream_focus_24
        )
        binding.tileBtnFocus.contentDescription = context.getString(
            if (isPrimaryLarge) R.string.multi_stream_layout_grid else R.string.multi_stream_expand_focus,
        )

        if (lastIsError) {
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
            lastShowStepDown = showStepDown
            if (showStepDown) {
                val nextCap = MultiStreamQualityPolicy.nextLowerCap(effectiveCapHeightPx, slot.availableQualities)
                val nextLabel = MultiStreamQualityPolicy.localizedCapBadge(context, nextCap)
                binding.tileErrorLowerQuality.text = context.getString(R.string.multi_stream_try_lower_quality, nextLabel)
            }
        } else {
            lastShowStepDown = false
        }

        val showOverlays = state.overlayControlsVisible ||
            slot.playbackState == SlotPlaybackState.LOADING ||
            lastIsError ||
            isSwapSource ||
            isSwapTarget
        binding.tileTopOverlay.isVisible = showOverlays
        val showBottomActionBar = showOverlays && !isTv && !lastIsError
        binding.tileBottomOverlay.isVisible = showBottomActionBar
        updateCompactChrome(
            lastMeasuredWidthPx.takeIf { it > 0 } ?: width,
            lastMeasuredHeightPx.takeIf { it > 0 } ?: height,
        )

        contentDescription = if (isAudible) {
            context.getString(R.string.multi_stream_tile_active_cd, channelName)
        } else {
            context.getString(R.string.multi_stream_tile_muted_cd, channelName)
        }
    }

    private fun updateCompactChrome(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val density = resources.displayMetrics.density
        val fontScale = resources.configuration.fontScale.coerceAtLeast(1f)
        val widthDp = w / density
        val heightDp = h / density
        val compactControls = widthDp < 220f || heightDp < 150f
        binding.tileStatusBadge.isVisible = widthDp >= 150f
        binding.tileQualityChip.isVisible = widthDp >= 180f
        binding.tileBtnFocus.isVisible = !compactControls
        binding.tileBtnSwap.isVisible = !compactControls
        binding.tileBtnPromote.isVisible = !compactControls
        binding.tileBtnMore.isVisible = compactControls

        // Compact error layout prevents button clipping on narrow 1+3 phone strips, short 360dp
        // landscape 4-up tiles, or 200% font scale.
        val compactError = widthDp < 210f || heightDp < (175f * fontScale.coerceAtMost(1.5f))
        binding.tileErrorMessage.maxLines = if (compactError) 2 else 3
        binding.tileErrorRemove.isVisible = !compactError
        binding.tileErrorMore.isVisible = compactError
        binding.tileErrorLowerQuality.isVisible = lastShowStepDown && !compactError
    }
}
