package com.github.andreyasadchy.xtra.ui.multistream

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.http.HttpEngine
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.viewModels
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.window.layout.WindowMetricsCalculator
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.ActivityMultiStreamBinding
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.chat.ChatFragment
import com.github.andreyasadchy.xtra.ui.main.MainViewModel
import com.github.andreyasadchy.xtra.ui.player.PlayerPanelTheme
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.applyTheme
import com.github.andreyasadchy.xtra.util.applyTvFocusOutline
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.util.isTelevision
import com.github.andreyasadchy.xtra.util.prefs
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.chromium.net.CronetEngine
import java.util.concurrent.ExecutorService
import javax.inject.Inject
import kotlin.math.roundToInt

/**
 * Full-screen 2-Stream and 4-Stream Multi-Stream Split View activity.
 *
 * Designed for complete isolation from the single-stream player lifecycle, PiP, and Cast:
 * - Supports portrait phone, landscape phone, unfolded foldables (e.g. HONOR Magic V5), tablets,
 *   and Android TV with full D-pad remote control.
 * - Preserves all slot state across rotation, fold/unfold, and process death via
 *   [MultiStreamViewModel] + `SavedStateHandle` + `configChanges`.
 * - Releases all Media3 players, surfaces, audio focus, becoming-noisy receiver, and chat
 *   connections cleanly on stop/destroy/exit.
 */
@OptIn(UnstableApi::class)
@AndroidEntryPoint
class MultiStreamActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INITIAL_STREAM = "extra_initial_stream"
        const val EXTRA_AUTO_OPEN_PICKER = "extra_auto_open_picker"
        const val EXTRA_PROMOTE_STREAM = "extra_promote_stream"
        private const val OVERLAY_AUTO_HIDE_MS = 4_500L
        private const val CHAT_FRAGMENT_TAG = "multi_stream_active_chat"

        fun createIntent(
            context: Context,
            initialStream: Stream? = null,
            autoOpenPicker: Boolean = true,
        ): Intent = Intent(context, MultiStreamActivity::class.java).apply {
            initialStream?.let { putExtra(EXTRA_INITIAL_STREAM, it) }
            putExtra(EXTRA_AUTO_OPEN_PICKER, autoOpenPicker)
        }
    }

    @Inject @JvmField var httpEngine: Lazy<HttpEngine>? = null
    @Inject @JvmField var cronetEngine: Lazy<CronetEngine>? = null
    @Inject lateinit var cronetExecutor: ExecutorService
    @Inject lateinit var okHttpClient: OkHttpClient

    private lateinit var binding: ActivityMultiStreamBinding
    private val viewModel: MultiStreamViewModel by viewModels()
    // Kept updated so embedded ChatFragment (BaseNetworkFragment) observes network transitions.
    private val mainViewModel: MainViewModel by viewModels()

    private lateinit var playerPool: MultiStreamPlayerPool
    private val tileViews = ArrayList<MultiStreamTileView>(MultiStreamMode.FOUR.maxSlots)

    private var activePicker: MultiStreamPickerDialog? = null
    private var activeModalDialog: AlertDialog? = null
    private var attachedChatChannelKey: String? = null
    private var autoPickerConsumed = false
    private var networkCallbackRegistered = false
    private var lastKnownNetworkAvailable: Boolean? = null

    private val overlayHandler = Handler(Looper.getMainLooper())
    private val hideOverlaysRunnable = Runnable {
        val state = viewModel.uiState.value
        val hasOpenDialog = activePicker != null || activeModalDialog?.isShowing == true
        val topBarHasFocus = currentFocus?.let { isDescendantOf(it, binding.multiStreamTopBar) } == true
        if (topBarHasFocus) {
            // Never yank focus out from under a TV/keyboard user navigating the top bar.
            bumpOverlayAutoHide()
            return@Runnable
        }
        if (!hasOpenDialog && state.populatedVisibleCount > 0 && state.swapSourceSlotIndex == null) {
            viewModel.setOverlayControlsVisible(false)
        }
    }

    private val connectivityCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = updateNetworkAvailability()
        override fun onLost(network: Network) = updateNetworkAvailability()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = updateNetworkAvailability()
    }

    private val tileCallbacks = object : MultiStreamTileView.Callbacks {
        override fun onTileClicked(slotIndex: Int) {
            val state = viewModel.uiState.value
            val swapSource = state.swapSourceSlotIndex
            if (swapSource != null) {
                viewModel.beginSwap(slotIndex)
                bumpOverlayAutoHide()
                return
            }
            val slot = state.slots.getOrNull(slotIndex) ?: return
            if (slot.isEmpty) {
                openStreamPicker(slotIndex)
                return
            }
            if (isTelevision() && slot.playbackState == SlotPlaybackState.ERROR) {
                if (tileViews.getOrNull(slotIndex)?.focusPrimaryErrorAction() == true) {
                    bumpOverlayAutoHide()
                    return
                }
            }
            if (state.activeAudioSlotIndex != slotIndex || state.isAllMuted) {
                viewModel.selectAudioSlot(slotIndex)
                viewModel.setOverlayControlsVisible(true)
                bumpOverlayAutoHide()
            } else {
                val nextVisible = !state.overlayControlsVisible
                viewModel.setOverlayControlsVisible(nextVisible)
                if (nextVisible) bumpOverlayAutoHide() else overlayHandler.removeCallbacks(hideOverlaysRunnable)
            }
        }

        override fun onTileLongClicked(slotIndex: Int) {
            showTileActionsDialog(slotIndex)
        }

        override fun onAddStreamClicked(slotIndex: Int) {
            if (viewModel.uiState.value.swapSourceSlotIndex != null) {
                viewModel.beginSwap(slotIndex)
                bumpOverlayAutoHide()
                return
            }
            openStreamPicker(slotIndex)
        }

        override fun onAudioBadgeClicked(slotIndex: Int) {
            val state = viewModel.uiState.value
            if (state.activeAudioSlotIndex == slotIndex && !state.isAllMuted) {
                viewModel.toggleMuteAll()
            } else {
                viewModel.selectAudioSlot(slotIndex)
            }
            bumpOverlayAutoHide()
        }

        override fun onQualityClicked(slotIndex: Int) {
            showQualityDialog(slotIndex)
        }

        override fun onFocusExpandClicked(slotIndex: Int) {
            val state = viewModel.uiState.value
            if (state.isSlotPrimaryLarge(slotIndex)) {
                viewModel.setLayoutStyle(MultiStreamLayoutStyle.GRID)
            } else {
                viewModel.focusLargeSlot(slotIndex)
            }
            bumpOverlayAutoHide()
        }

        override fun onSwapClicked(slotIndex: Int) {
            val state = viewModel.uiState.value
            if (state.mode == MultiStreamMode.TWO) {
                viewModel.swapSlots(0, 1)
            } else {
                viewModel.beginSwap(slotIndex)
                if (viewModel.uiState.value.swapSourceSlotIndex != null) {
                    Toast.makeText(
                        this@MultiStreamActivity,
                        R.string.multi_stream_swap_toast,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            bumpOverlayAutoHide()
        }

        override fun onPromoteFullPlayerClicked(slotIndex: Int) {
            val stream = viewModel.uiState.value.slots.getOrNull(slotIndex)?.stream ?: return
            promoteToSinglePlayer(stream)
        }

        override fun onRemoveClicked(slotIndex: Int) {
            viewModel.removeSlot(slotIndex)
            bumpOverlayAutoHide()
        }

        override fun onRetryClicked(slotIndex: Int, stepDownQuality: Boolean) {
            viewModel.retrySlot(slotIndex, stepDownQuality = stepDownQuality)
            bumpOverlayAutoHide()
        }

        override fun onMoreActionsClicked(slotIndex: Int) {
            showTileActionsDialog(slotIndex)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyTheme()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityMultiStreamBinding.inflate(layoutInflater)
        setContentView(binding.root)

        autoPickerConsumed = savedInstanceState?.getBoolean("auto_picker_consumed", false) == true

        val initialStream: Stream? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_INITIAL_STREAM, Stream::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_INITIAL_STREAM)
        }
        val savedPlayerVolumeZero = prefs().getInt(C.PLAYER_VOLUME, 100) <= 0
        viewModel.initialize(initialStream, startMuted = savedPlayerVolumeZero)

        playerPool = MultiStreamPlayerPool(
            context = this,
            httpEngine = httpEngine,
            cronetEngine = cronetEngine,
            cronetExecutor = cronetExecutor,
            okHttpClient = okHttpClient,
            callbacks = object : MultiStreamPlayerPool.Callbacks {
                override fun onPlaybackStateChanged(slotIndex: Int, state: SlotPlaybackState) {
                    viewModel.onSlotPlaybackStateChanged(slotIndex, state)
                }

                override fun onQualitiesAvailable(slotIndex: Int, qualities: List<com.github.andreyasadchy.xtra.model.VideoQuality>) {
                    viewModel.onSlotQualitiesAvailable(slotIndex, qualities)
                }

                override fun onEffectiveQualityChanged(slotIndex: Int, label: String?) {
                    viewModel.onSlotEffectiveQualityChanged(slotIndex, label)
                }

                override fun onVideoSizeChanged(slotIndex: Int, aspectRatio: Float) {
                    tileViews.getOrNull(slotIndex)?.setVideoAspectRatio(aspectRatio)
                }

                override fun onSlotError(slotIndex: Int, errorKind: SlotErrorKind, detail: String?) {
                    viewModel.onSlotError(slotIndex, errorKind, detail)
                }

                override fun onPermanentAudioFocusLost() {
                    runOnUiThread { viewModel.setAllMuted(true) }
                }

                override fun onAudioBecomingNoisy() {
                    runOnUiThread { viewModel.setAllMuted(true) }
                }
            },
        )

        setupTiles()
        setupTopBar()
        setupInsets()
        setupBackNavigation()
        registerConnectivityObserver()
        observeUiState()

        if (!autoPickerConsumed && intent.getBooleanExtra(EXTRA_AUTO_OPEN_PICKER, true)) {
            autoPickerConsumed = true
            binding.root.post {
                if (!isFinishing && !isDestroyed) {
                    val firstEmpty = viewModel.uiState.value.visibleSlots
                        .indexOfFirst { it.isEmpty }
                        .takeIf { it >= 0 }
                    if (firstEmpty != null) {
                        openStreamPicker(firstEmpty)
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("auto_picker_consumed", autoPickerConsumed)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        playerPool.start()
        viewModel.refreshStaleUrlsIfNeeded()
        playerPool.sync(viewModel.uiState.value) { index -> tileViews.getOrNull(index)?.textureView }
        applySystemBarsForCurrentPosture()
        if (viewModel.uiState.value.overlayControlsVisible) {
            bumpOverlayAutoHide()
        }
    }

    override fun onStop() {
        overlayHandler.removeCallbacks(hideOverlaysRunnable)
        // Release all concurrent Media3 players, becoming-noisy receiver, & audio focus cleanly.
        playerPool.releaseAll()
        super.onStop()
    }

    override fun onDestroy() {
        overlayHandler.removeCallbacks(hideOverlaysRunnable)
        activePicker?.dismiss()
        activeModalDialog?.dismiss()
        playerPool.releaseAll()
        unregisterConnectivityObserver()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applySystemBarsForCurrentPosture()
        updateAdaptiveChatAndStageLayout(viewModel.uiState.value, newConfig)
        binding.multiStreamBody.post {
            updateAdaptiveChatAndStageLayout(viewModel.uiState.value)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isTelevision() && event.action == KeyEvent.ACTION_DOWN) {
            bumpOverlayAutoHide()
            val state = viewModel.uiState.value
            val focused = currentFocus
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && event.repeatCount == 0) {
                val tileIdx = focusedTileIndex()
                if (tileIdx != null &&
                    focused === tileViews.getOrNull(tileIdx) &&
                    binding.multiStreamStage.isTopRowSlot(tileIdx)
                ) {
                    if (!binding.multiStreamTopBar.isVisible) {
                        viewModel.setOverlayControlsVisible(true)
                        binding.multiStreamTopBar.isVisible = true
                    }
                    if (!binding.multiStreamModeTwo.requestFocus()) {
                        binding.multiStreamModeTwo.post { binding.multiStreamModeTwo.requestFocus() }
                    }
                    return true
                }
            }
            val chatFocused = focused != null && isDescendantOf(focused, binding.multiStreamChatPane)
            // Back routes through onBackPressedDispatcher (not handled here) so ChatFragment's
            // emote-menu callback runs before MultiStreamActivity closes chat or exits.
            val action = MultiStreamTvPolicy.handleKeyDown(
                keyCode = event.keyCode,
                repeatCount = event.repeatCount,
                isSwapActive = state.swapSourceSlotIndex != null,
                isChatVisible = state.isChatVisible,
                isChatFocused = chatFocused,
            )
            when (action) {
                MultiStreamTvPolicy.RemoteAction.OPEN_TILE_MENU -> {
                    val targetSlot = focusedTileIndex() ?: state.activeAudioSlotIndex
                    showTileActionsDialog(targetSlot)
                    return true
                }
                MultiStreamTvPolicy.RemoteAction.TOGGLE_OVERLAYS -> {
                    val next = !state.overlayControlsVisible
                    viewModel.setOverlayControlsVisible(next)
                    if (next) bumpOverlayAutoHide() else overlayHandler.removeCallbacks(hideOverlaysRunnable)
                    return true
                }
                MultiStreamTvPolicy.RemoteAction.TOGGLE_MUTE_ALL -> {
                    viewModel.toggleMuteAll()
                    return true
                }
                else -> Unit
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun setupTiles() {
        val isTv = isTelevision()
        binding.multiStreamStage.removeAllViews()
        tileViews.clear()
        for (index in 0 until MultiStreamMode.FOUR.maxSlots) {
            val tile = MultiStreamTileView(this).apply {
                id = View.generateViewId()
                configure(index, isTv, tileCallbacks)
            }
            tileViews.add(tile)
            binding.multiStreamStage.addView(tile)
        }
        if (isTv) {
            tileViews.firstOrNull()?.post { tileViews.firstOrNull()?.requestFocus() }
        }
    }

    private fun setupTopBar() {
        val isTv = isTelevision()
        binding.multiStreamBack.setOnClickListener { finish() }
        binding.multiStreamModeTwo.setOnClickListener {
            viewModel.setMode(MultiStreamMode.TWO)
            bumpOverlayAutoHide()
        }
        binding.multiStreamModeFour.setOnClickListener {
            viewModel.setMode(MultiStreamMode.FOUR)
            bumpOverlayAutoHide()
        }
        binding.multiStreamLayoutToggle.setOnClickListener {
            val state = viewModel.uiState.value
            if (state.mode == MultiStreamMode.FOUR) {
                viewModel.toggleLayoutStyle()
            } else {
                if (state.layoutStyle == MultiStreamLayoutStyle.FOCUS) {
                    viewModel.setLayoutStyle(MultiStreamLayoutStyle.GRID)
                } else {
                    val isCurrentlyWide = stableWindowSizeDp().let { (w, h) ->
                        MultiStreamLayoutPolicy.isWideFormFactor(w, h, isTelevision())
                    }
                    viewModel.cycleTwoStreamArrangement(isCurrentlyWide)
                }
            }
            bumpOverlayAutoHide()
        }
        binding.multiStreamLayoutToggle.setOnLongClickListener {
            viewModel.toggleLayoutStyle()
            bumpOverlayAutoHide()
            true
        }
        binding.multiStreamMuteAll.setOnClickListener {
            viewModel.toggleMuteAll()
            bumpOverlayAutoHide()
        }
        binding.multiStreamChatToggle.setOnClickListener {
            viewModel.toggleChatVisible()
            bumpOverlayAutoHide()
        }
        binding.multiStreamAddStream.setOnClickListener {
            val state = viewModel.uiState.value
            val emptySlot = state.visibleSlots.indexOfFirst { it.isEmpty }.takeIf { it >= 0 }
            openStreamPicker(emptySlot)
        }
        binding.multiStreamChatClose.setOnClickListener {
            viewModel.setChatVisible(false)
        }

        binding.multiStreamBody.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if ((right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)) {
                updateAdaptiveChatAndStageLayout(viewModel.uiState.value)
            }
        }

        if (isTv) {
            binding.multiStreamStage.topBarFocusTargetId = binding.multiStreamModeTwo.id
            val firstTileId = tileViews.firstOrNull()?.id ?: View.NO_ID
            listOf(
                binding.multiStreamBack,
                binding.multiStreamModeTwo,
                binding.multiStreamModeFour,
                binding.multiStreamLayoutToggle,
                binding.multiStreamMuteAll,
                binding.multiStreamChatToggle,
                binding.multiStreamAddStream,
            ).forEach {
                it.applyTvFocusOutline()
                it.nextFocusDownId = firstTileId
            }
            binding.multiStreamChatClose.applyTvFocusOutline()
        }
    }

    private fun setupInsets() {
        val ignoreCutouts = prefs().getBoolean(C.UI_DRAW_BEHIND_CUTOUTS, false)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, windowInsets ->
            val mask = if (ignoreCutouts) {
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            } else {
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout()
            }
            val insets = windowInsets.getInsets(mask)
            view.updatePadding(
                left = insets.left,
                top = insets.top,
                right = insets.right,
                bottom = insets.bottom,
            )
            windowInsets
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val state = viewModel.uiState.value
                val chatFocused = currentFocus?.let { isDescendantOf(it, binding.multiStreamChatPane) } == true
                when (
                    MultiStreamTvPolicy.handleKeyDown(
                        keyCode = KeyEvent.KEYCODE_BACK,
                        repeatCount = 0,
                        isSwapActive = state.swapSourceSlotIndex != null,
                        isChatVisible = state.isChatVisible,
                        isChatFocused = isTelevision() && chatFocused,
                    )
                ) {
                    MultiStreamTvPolicy.RemoteAction.CANCEL_SWAP -> viewModel.cancelSwap()
                    MultiStreamTvPolicy.RemoteAction.CLOSE_CHAT_AND_FOCUS_TILE -> {
                        viewModel.setChatVisible(false)
                        tileViews.getOrNull(state.activeAudioSlotIndex)?.requestFocus()
                    }
                    else -> finish()
                }
            }
        })
    }

    private fun observeUiState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    renderState(state)
                }
            }
        }
    }

    private fun renderState(state: MultiStreamUiState) {
        val gestureColors = PlayerPanelTheme.gestureFeedback(this)
        val isTv = isTelevision()

        val showBar = state.overlayControlsVisible || state.populatedVisibleCount == 0 || state.swapSourceSlotIndex != null
        binding.multiStreamTopBar.isVisible = showBar

        val isCompactBar = stableWindowSizeDp().first < 420
        binding.multiStreamTitle.text = if (isCompactBar) {
            "${state.populatedVisibleCount}/${state.mode.maxSlots}"
        } else {
            getString(
                R.string.multi_stream_title_count,
                state.populatedVisibleCount,
                state.mode.maxSlots,
            )
        }

        styleModePill(binding.multiStreamModeTwo, state.mode == MultiStreamMode.TWO, gestureColors.accent, gestureColors.onAccent)
        styleModePill(binding.multiStreamModeFour, state.mode == MultiStreamMode.FOUR, gestureColors.accent, gestureColors.onAccent)

        binding.multiStreamLayoutToggle.setImageResource(
            if (state.layoutStyle == MultiStreamLayoutStyle.FOCUS) R.drawable.ic_multistream_grid_24
            else R.drawable.ic_multistream_focus_24
        )
        binding.multiStreamLayoutToggle.contentDescription = getString(
            when {
                state.mode == MultiStreamMode.FOUR && state.layoutStyle == MultiStreamLayoutStyle.GRID ->
                    R.string.multi_stream_layout_focus
                state.mode == MultiStreamMode.FOUR ->
                    R.string.multi_stream_layout_grid
                else ->
                    R.string.multi_stream_toggle_split_orientation
            }
        )

        binding.multiStreamMuteAll.setImageResource(
            if (state.isAllMuted) R.drawable.baseline_volume_off_black_24 else R.drawable.baseline_volume_up_black_24
        )
        binding.multiStreamMuteAll.imageTintList = ColorStateList.valueOf(
            if (state.isAllMuted) 0xFFFF8A80.toInt() else 0xFFFFFFFF.toInt()
        )
        binding.multiStreamMuteAll.contentDescription = getString(
            if (state.isAllMuted) R.string.multi_stream_unmute else R.string.multi_stream_mute_all
        )

        binding.multiStreamChatToggle.imageTintList = ColorStateList.valueOf(
            if (state.isChatVisible) gestureColors.accent else 0xFFFFFFFF.toInt()
        )
        binding.multiStreamChatToggle.contentDescription = getString(
            if (state.isChatVisible) R.string.hide_chat else R.string.show_chat
        )
        binding.multiStreamChatToggle.isVisible = !prefs().getBoolean(C.CHAT_DISABLE, false)
        binding.multiStreamAddStream.isVisible = state.mode == MultiStreamMode.TWO || state.hasEmptyVisibleSlot

        val (winW, winH) = stableWindowSizeDp()
        binding.multiStreamStage.preferWide = MultiStreamLayoutPolicy.isWideFormFactor(winW, winH, isTv)
        binding.multiStreamStage.mode = state.mode
        binding.multiStreamStage.layoutStyle = state.layoutStyle
        binding.multiStreamStage.twoStreamArrangement = state.twoStreamArrangement
        binding.multiStreamStage.focusedLargeSlotIndex = state.focusedLargeSlotIndex

        val appPrefs = prefs()
        val topBarInsetPx = if (showBar) {
            binding.multiStreamTopBar.height.takeIf { it > 0 }
                ?: (48 * resources.displayMetrics.density).roundToInt()
        } else 0
        binding.multiStreamStage.topBarInsetPx = topBarInsetPx
        for (index in 0 until MultiStreamMode.FOUR.maxSlots) {
            val slot = state.slots[index]
            val cap = viewModel.effectiveCapForSlot(index)
            val spoiler = slot.stream?.let { MultiStreamSpoilerPolicy.maskStream(it, appPrefs) }
            tileViews[index].bind(
                slot = slot,
                state = state,
                effectiveCapHeightPx = cap,
                spoilerDisplay = spoiler,
                isTv = isTv,
            )
        }

        updateAdaptiveChatAndStageLayout(state)
        syncActiveChatFragment(state)

        playerPool.sync(state) { index -> tileViews.getOrNull(index)?.textureView }
    }

    private fun styleModePill(view: android.widget.TextView, selected: Boolean, accent: Int, onAccent: Int) {
        view.backgroundTintList = ColorStateList.valueOf(if (selected) accent else 0x26FFFFFF)
        view.setTextColor(if (selected) onAccent else 0xCCFFFFFF.toInt())
    }

    /** Returns the unshrunk window width & height in dp (unaffected by IME keyboard insets). */
    private fun stableWindowSizeDp(config: Configuration = resources.configuration): Pair<Int, Int> {
        val cfgW = config.screenWidthDp
        val cfgH = config.screenHeightDp
        if (cfgW > 0 && cfgH > 0) {
            return cfgW to cfgH
        }
        val density = resources.displayMetrics.density.coerceAtLeast(0.5f)
        val bounds = runCatching {
            WindowMetricsCalculator.getOrCreate().computeCurrentWindowMetrics(this).bounds
        }.getOrNull()
        val widthDp = bounds?.width()?.takeIf { it > 0 }?.let { (it / density).roundToInt() } ?: cfgW
        val heightDp = bounds?.height()?.takeIf { it > 0 }?.let { (it / density).roundToInt() } ?: cfgH
        return widthDp to heightDp
    }

    private fun updateAdaptiveChatAndStageLayout(
        state: MultiStreamUiState,
        config: Configuration = resources.configuration,
    ) {
        val isTv = isTelevision()
        val (winW, winH) = stableWindowSizeDp(config)
        binding.multiStreamStage.preferWide = MultiStreamLayoutPolicy.isWideFormFactor(winW, winH, isTv)
        binding.multiStreamTitle.text = if (winW < 420) {
            "${state.populatedVisibleCount}/${state.mode.maxSlots}"
        } else {
            getString(
                R.string.multi_stream_title_count,
                state.populatedVisibleCount,
                state.mode.maxSlots,
            )
        }

        val body = binding.multiStreamBody
        val width = body.width
        val height = body.height
        val hasActive = state.activeSlot != null
        val chatAllowed = !prefs().getBoolean(C.CHAT_DISABLE, false)
        val placement = MultiStreamLayoutPolicy.computeChatPlacement(
            containerWidthPx = width,
            containerHeightPx = height,
            density = resources.displayMetrics.density,
            isTv = isTv,
            isChatVisible = state.isChatVisible && chatAllowed,
            hasActiveStream = hasActive,
            windowWidthDp = winW,
            windowHeightDp = winH,
        )

        val targetOrientation = when (placement.dockMode) {
            MultiStreamLayoutPolicy.ChatDockMode.SIDE_PANE -> LinearLayout.HORIZONTAL
            else -> LinearLayout.VERTICAL
        }
        if (body.orientation != targetOrientation) {
            body.orientation = targetOrientation
        }

        val showChat = placement.dockMode != MultiStreamLayoutPolicy.ChatDockMode.NONE
        binding.multiStreamChatPane.isVisible = showChat

        if (width <= 0 || height <= 0) return

        val stageLp = binding.multiStreamStageWrapper.layoutParams as LinearLayout.LayoutParams
        val chatLp = binding.multiStreamChatPane.layoutParams as LinearLayout.LayoutParams

        if (showChat) {
            if (placement.dockMode == MultiStreamLayoutPolicy.ChatDockMode.SIDE_PANE) {
                stageLp.width = 0
                stageLp.height = ViewGroup.LayoutParams.MATCH_PARENT
                stageLp.weight = 1f
                chatLp.width = placement.chatWidthPx
                chatLp.height = ViewGroup.LayoutParams.MATCH_PARENT
                chatLp.weight = 0f
            } else {
                stageLp.width = ViewGroup.LayoutParams.MATCH_PARENT
                stageLp.height = 0
                stageLp.weight = 1f
                chatLp.width = ViewGroup.LayoutParams.MATCH_PARENT
                chatLp.height = placement.chatHeightPx
                chatLp.weight = 0f
            }
        } else {
            stageLp.width = ViewGroup.LayoutParams.MATCH_PARENT
            stageLp.height = ViewGroup.LayoutParams.MATCH_PARENT
            stageLp.weight = 1f
        }
        binding.multiStreamStageWrapper.layoutParams = stageLp
        binding.multiStreamChatPane.layoutParams = chatLp
    }

    private fun syncActiveChatFragment(state: MultiStreamUiState) {
        if (supportFragmentManager.isStateSaved) return
        val chatDisabled = prefs().getBoolean(C.CHAT_DISABLE, false)
        val activeStream = state.activeSlot?.stream
        if (!state.isChatVisible || chatDisabled || activeStream == null) {
            // Always check FragmentManager unconditionally so a restored ChatFragment after
            // process death is removed even when attachedChatChannelKey is null.
            supportFragmentManager.findFragmentByTag(CHAT_FRAGMENT_TAG)?.let { existing ->
                supportFragmentManager.beginTransaction().remove(existing).commitAllowingStateLoss()
            }
            attachedChatChannelKey = null
            return
        }

        val channelName = activeStream.channelName ?: activeStream.channelLogin.orEmpty()
        binding.multiStreamChatHeaderTitle.text = getString(R.string.multi_stream_chat_header, channelName)

        val key = activeStream.channelIdentityKey()
        if (attachedChatChannelKey == key && supportFragmentManager.findFragmentByTag(CHAT_FRAGMENT_TAG) != null) {
            return
        }
        attachedChatChannelKey = key
        val chatFragment = ChatFragment.newInstance(
            channelId = activeStream.channelId,
            channelLogin = activeStream.channelLogin,
            channelName = activeStream.channelName,
            streamId = activeStream.id,
        )
        supportFragmentManager.beginTransaction()
            .replace(R.id.multiStreamChatContainer, chatFragment, CHAT_FRAGMENT_TAG)
            .commitAllowingStateLoss()
    }

    private fun openStreamPicker(targetSlotIndex: Int?) {
        overlayHandler.removeCallbacks(hideOverlaysRunnable)
        activePicker?.dismiss()
        val picker = MultiStreamPickerDialog(
            context = this,
            lifecycleOwner = this,
            viewModel = viewModel,
            targetSlotIndex = targetSlotIndex,
            onStreamPicked = { stream, slotIdx ->
                if (slotIdx != null) {
                    viewModel.setSlotStream(slotIdx, stream)
                } else {
                    viewModel.addStream(stream, expandToFourIfFull = true)
                }
            },
            onDismissed = {
                activePicker = null
                bumpOverlayAutoHide()
            },
        )
        activePicker = picker
        picker.show()
    }

    private fun showQualityDialog(slotIndex: Int) {
        val state = viewModel.uiState.value
        val slot = state.slots.getOrNull(slotIndex) ?: return
        if (slot.isEmpty) return

        overlayHandler.removeCallbacks(hideOverlaysRunnable)
        val smartCap = MultiStreamQualityPolicy.smartDefaultCapHeightPx(
            mode = state.mode,
            layoutStyle = state.layoutStyle,
            isPrimaryLarge = state.isSlotPrimaryLarge(slotIndex),
            isActiveAudio = slotIndex == state.activeAudioSlotIndex,
            decoderFallbackStep = 0,
        )
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        var checkedIndex = 0

        labels.add(getString(R.string.multi_stream_quality_smart, MultiStreamQualityPolicy.localizedCapBadge(this, smartCap)))
        actions.add { viewModel.setSlotQualityCap(slotIndex, null) }
        if (slot.qualityCapHeightPx == null && slot.userOverrideQuality == null) checkedIndex = 0

        labels.add(getString(R.string.multi_stream_quality_auto_uncapped))
        actions.add { viewModel.setSlotQualityCap(slotIndex, MultiStreamQualityPolicy.CAP_UNCAPPED) }
        if (slot.qualityCapHeightPx == MultiStreamQualityPolicy.CAP_UNCAPPED && slot.userOverrideQuality == null) {
            checkedIndex = labels.lastIndex
        }

        val discoveredVideo = slot.availableQualities.filter {
            !it.name.equals("auto", ignoreCase = true) &&
                !it.name.equals("audio_only", ignoreCase = true) &&
                !it.name.equals("chat_only", ignoreCase = true)
        }
        if (discoveredVideo.isNotEmpty()) {
            for (quality in discoveredVideo) {
                val label = quality.name ?: continue
                labels.add(label)
                actions.add { viewModel.setSlotQualityOverride(slotIndex, quality) }
                if (slot.userOverrideQuality == quality) {
                    checkedIndex = labels.lastIndex
                }
            }
        } else {
            for (preset in listOf(
                MultiStreamQualityPolicy.CAP_1080P,
                MultiStreamQualityPolicy.CAP_720P,
                MultiStreamQualityPolicy.CAP_480P,
                MultiStreamQualityPolicy.CAP_360P,
                MultiStreamQualityPolicy.CAP_160P,
            )) {
                labels.add(getString(R.string.multi_stream_quality_cap_max, preset))
                actions.add { viewModel.setSlotQualityCap(slotIndex, preset) }
                if (slot.qualityCapHeightPx == preset && slot.userOverrideQuality == null) {
                    checkedIndex = labels.lastIndex
                }
            }
        }

        labels.add(getString(R.string.audio_only))
        actions.add { viewModel.setSlotQualityCap(slotIndex, MultiStreamQualityPolicy.CAP_AUDIO_ONLY) }
        if (slot.qualityCapHeightPx == MultiStreamQualityPolicy.CAP_AUDIO_ONLY) {
            checkedIndex = labels.lastIndex
        }

        val channelName = slot.stream?.channelName ?: slot.stream?.channelLogin.orEmpty()
        activeModalDialog?.dismiss()
        activeModalDialog = getAlertDialogBuilder()
            .setTitle(getString(R.string.multi_stream_quality_title, channelName))
            .setSingleChoiceItems(labels.toTypedArray(), checkedIndex) { dialog, which ->
                actions.getOrNull(which)?.invoke()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { bumpOverlayAutoHide() }
            .show()
    }

    private fun showTileActionsDialog(slotIndex: Int) {
        val state = viewModel.uiState.value
        val slot = state.slots.getOrNull(slotIndex) ?: return
        if (slot.isEmpty) {
            openStreamPicker(slotIndex)
            return
        }

        overlayHandler.removeCallbacks(hideOverlaysRunnable)
        val channelName = slot.stream?.channelName ?: slot.stream?.channelLogin.orEmpty()
        val items = ArrayList<Pair<String, () -> Unit>>()

        if (slot.errorKind == SlotErrorKind.DECODER_INIT_FAILED) {
            val currentCap = viewModel.effectiveCapForSlot(slotIndex)
            if (currentCap != MultiStreamQualityPolicy.CAP_AUDIO_ONLY) {
                val nextCap = MultiStreamQualityPolicy.nextLowerCap(currentCap, slot.availableQualities)
                val nextLabel = MultiStreamQualityPolicy.localizedCapBadge(this, nextCap)
                items.add(getString(R.string.multi_stream_try_lower_quality, nextLabel) to {
                    viewModel.retrySlot(slotIndex, stepDownQuality = true)
                })
            }
        }
        if (state.activeAudioSlotIndex != slotIndex || state.isAllMuted) {
            items.add(getString(R.string.multi_stream_action_focus_audio) to { viewModel.selectAudioSlot(slotIndex) })
        }
        if (state.isSlotPrimaryLarge(slotIndex)) {
            items.add(getString(R.string.multi_stream_layout_grid) to { viewModel.setLayoutStyle(MultiStreamLayoutStyle.GRID) })
        } else {
            items.add(getString(R.string.multi_stream_expand_focus) to { viewModel.focusLargeSlot(slotIndex) })
        }
        items.add(getString(R.string.select_quality) to { showQualityDialog(slotIndex) })
        items.add(getString(R.string.multi_stream_action_replace) to { openStreamPicker(slotIndex) })
        items.add(getString(R.string.multi_stream_action_swap) to { showSwapTargetDialog(slotIndex) })
        items.add(getString(R.string.multi_stream_action_promote) to {
            slot.stream?.let(::promoteToSinglePlayer)
        })
        items.add(getString(R.string.multi_stream_action_reload) to {
            viewModel.retrySlot(slotIndex, forceReResolve = true)
        })
        items.add(getString(R.string.multi_stream_action_remove) to { viewModel.removeSlot(slotIndex) })

        activeModalDialog?.dismiss()
        activeModalDialog = getAlertDialogBuilder()
            .setTitle(channelName)
            .setItems(items.map { it.first }.toTypedArray()) { _, which ->
                items.getOrNull(which)?.second?.invoke()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { bumpOverlayAutoHide() }
            .show()
    }

    private fun showSwapTargetDialog(sourceIndex: Int) {
        val state = viewModel.uiState.value
        if (state.mode == MultiStreamMode.TWO) {
            viewModel.swapSlots(0, 1)
            return
        }
        val targets = (0 until state.mode.maxSlots).filter { it != sourceIndex }
        val labels = targets.map { idx ->
            val targetName = state.slots[idx].stream?.channelName
                ?: state.slots[idx].stream?.channelLogin
                ?: getString(R.string.multi_stream_slot_empty_label)
            getString(R.string.multi_stream_swap_with_slot, idx + 1, targetName)
        }.toTypedArray()

        activeModalDialog?.dismiss()
        activeModalDialog = getAlertDialogBuilder()
            .setTitle(R.string.multi_stream_action_swap)
            .setItems(labels) { _, which ->
                targets.getOrNull(which)?.let { target -> viewModel.swapSlots(sourceIndex, target) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { bumpOverlayAutoHide() }
            .show()
    }

    private fun promoteToSinglePlayer(stream: Stream) {
        overlayHandler.removeCallbacks(hideOverlaysRunnable)
        playerPool.releaseAll()
        setResult(RESULT_OK, Intent().putExtra(EXTRA_PROMOTE_STREAM, stream))
        finish()
    }

    private fun bumpOverlayAutoHide() {
        overlayHandler.removeCallbacks(hideOverlaysRunnable)
        overlayHandler.postDelayed(hideOverlaysRunnable, OVERLAY_AUTO_HIDE_MS)
    }

    private fun applySystemBarsForCurrentPosture() {
        val controller = WindowCompat.getInsetsController(window, binding.root)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        val hideBars = isTelevision() || resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (hideBars) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun registerConnectivityObserver() {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        updateNetworkAvailability()
        try {
            cm.registerNetworkCallback(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build(),
                connectivityCallback,
            )
            networkCallbackRegistered = true
        } catch (_: Exception) {
            networkCallbackRegistered = false
        }
    }

    private fun unregisterConnectivityObserver() {
        if (!networkCallbackRegistered) return
        networkCallbackRegistered = false
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        runCatching { cm.unregisterNetworkCallback(connectivityCallback) }
    }

    private fun updateNetworkAvailability() {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val available = caps != null &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val wasOffline = lastKnownNetworkAvailable == false
        lastKnownNetworkAvailable = available
        mainViewModel.isNetworkAvailable.value = available
        if (available && wasOffline) {
            runOnUiThread { viewModel.onNetworkRestored() }
        }
    }

    private fun focusedTileIndex(): Int? {
        val focused = currentFocus ?: return null
        return tileViews.indexOfFirst { tile -> focused === tile || isDescendantOf(focused, tile) }
            .takeIf { it >= 0 }
    }

    private fun isDescendantOf(view: View, ancestor: View): Boolean {
        var current: View? = view
        while (current != null) {
            if (current === ancestor) return true
            current = current.parent as? View
        }
        return false
    }
}
