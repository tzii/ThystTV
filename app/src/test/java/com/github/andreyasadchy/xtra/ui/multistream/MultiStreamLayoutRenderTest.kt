package com.github.andreyasadchy.xtra.ui.multistream

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.ActivityMultiStreamBinding
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.UiTestRender
import com.github.andreyasadchy.xtra.ui.common.ProtectedChannel
import com.github.andreyasadchy.xtra.ui.common.SpoilerShieldRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [28], qualifiers = "w360dp-h800dp-mdpi")
class MultiStreamLayoutRenderTest {

    private val baseContext: Context
        get() = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.BaseDarkTheme)

    private fun sampleStream(n: Int, name: String, viewers: Int = 4200 * n) = Stream(
        id = "s$n",
        channelId = "c$n",
        channelLogin = name.lowercase(Locale.US),
        channelName = name,
        gameName = "Game $n",
        title = "Live Stream $n",
        viewerCount = viewers,
    )

    private fun inflateAndPopulate(
        context: Context,
        state: MultiStreamUiState,
        widthPx: Int,
        heightPx: Int,
        isTv: Boolean = false,
        spoilerRules: SpoilerShieldRules = SpoilerShieldRules(),
    ): ActivityMultiStreamBinding {
        val binding = ActivityMultiStreamBinding.inflate(LayoutInflater.from(context))
        val tiles = List(MultiStreamMode.FOUR.maxSlots) { index ->
            MultiStreamTileView(context).apply {
                id = View.generateViewId()
                configure(index, isTv, noopCallbacks)
            }
        }
        tiles.forEach { binding.multiStreamStage.addView(it) }

        val gestureColors = com.github.andreyasadchy.xtra.ui.player.PlayerPanelTheme.gestureFeedback(context)
        val widthDp = (widthPx / context.resources.displayMetrics.density).toInt()
        binding.multiStreamTitle.text = if (widthDp < 420) {
            "${state.populatedVisibleCount}/${state.mode.maxSlots}"
        } else {
            context.getString(
                R.string.multi_stream_title_count,
                state.populatedVisibleCount,
                state.mode.maxSlots,
            )
        }
        binding.multiStreamModeTwo.backgroundTintList = android.content.res.ColorStateList.valueOf(
            if (state.mode == MultiStreamMode.TWO) gestureColors.accent else 0x26FFFFFF
        )
        binding.multiStreamModeTwo.setTextColor(
            if (state.mode == MultiStreamMode.TWO) gestureColors.onAccent else 0xCCFFFFFF.toInt()
        )
        binding.multiStreamModeFour.backgroundTintList = android.content.res.ColorStateList.valueOf(
            if (state.mode == MultiStreamMode.FOUR) gestureColors.accent else 0x26FFFFFF
        )
        binding.multiStreamModeFour.setTextColor(
            if (state.mode == MultiStreamMode.FOUR) gestureColors.onAccent else 0xCCFFFFFF.toInt()
        )
        binding.multiStreamStage.mode = state.mode
        binding.multiStreamStage.layoutStyle = state.layoutStyle
        binding.multiStreamStage.twoStreamArrangement = state.twoStreamArrangement
        binding.multiStreamStage.focusedLargeSlotIndex = state.focusedLargeSlotIndex

        val placement = MultiStreamLayoutPolicy.computeChatPlacement(
            containerWidthPx = widthPx,
            containerHeightPx = heightPx,
            density = context.resources.displayMetrics.density,
            isTv = isTv,
            isChatVisible = state.isChatVisible,
            hasActiveStream = state.activeSlot != null,
        )
        val showChat = placement.dockMode != MultiStreamLayoutPolicy.ChatDockMode.NONE
        binding.multiStreamBody.orientation =
            if (placement.dockMode == MultiStreamLayoutPolicy.ChatDockMode.SIDE_PANE) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        binding.multiStreamChatPane.visibility = if (showChat) View.VISIBLE else View.GONE
        val stageLp = binding.multiStreamStageWrapper.layoutParams as LinearLayout.LayoutParams
        val chatLp = binding.multiStreamChatPane.layoutParams as LinearLayout.LayoutParams
        if (showChat) {
            binding.multiStreamChatHeaderTitle.text = context.getString(
                R.string.multi_stream_chat_header,
                state.activeSlot?.stream?.channelName.orEmpty(),
            )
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
        }
        binding.multiStreamStageWrapper.layoutParams = stageLp
        binding.multiStreamChatPane.layoutParams = chatLp

        val topBarInsetPx = (48 * context.resources.displayMetrics.density).toInt()
        binding.multiStreamStage.topBarInsetPx = topBarInsetPx
        if (isTv) {
            binding.multiStreamStage.topBarFocusTargetId = binding.multiStreamModeTwo.id
            binding.multiStreamModeTwo.nextFocusDownId = tiles[0].id
        }

        // Bind tiles first, then run a single measure+layout pass to verify stage geometry
        // updates compact controls and top-bar margins in the same frame.
        binding.root.layoutDirection = View.LAYOUT_DIRECTION_LTR
        for (i in 0 until MultiStreamMode.FOUR.maxSlots) {
            val slot = state.slots[i]
            val cap = MultiStreamQualityPolicy.effectiveCapHeightPx(
                slot = slot,
                mode = state.mode,
                layoutStyle = state.layoutStyle,
                isPrimaryLarge = state.isSlotPrimaryLarge(i),
                isActiveAudio = i == state.activeAudioSlotIndex,
            )
            val masked = slot.stream?.let {
                MultiStreamSpoilerPolicy.maskStream(it, spoilerRules, hideTitlesPref = true, hideThumbnailsPref = true)
            }
            tiles[i].bind(slot, state, cap, masked, isTv)
        }
        measureAndLayout(binding.root, widthPx, heightPx)
        return binding
    }

    @Test
    fun `portrait phone 2-stream with bottom chat renders cleanly`() {
        val state = MultiStreamUiState(
            mode = MultiStreamMode.TWO,
            layoutStyle = MultiStreamLayoutStyle.GRID,
            isChatVisible = true,
            activeAudioSlotIndex = 0,
            slots = listOf(
                MultiStreamSlot(0, sampleStream(1, "Caedrel", 48200), SlotPlaybackState.PLAYING, effectiveQualityLabel = "720p60"),
                MultiStreamSlot(1, sampleStream(2, "Lirik", 19500), SlotPlaybackState.PLAYING, effectiveQualityLabel = "720p"),
                MultiStreamSlot(2),
                MultiStreamSlot(3),
            ),
        )
        val binding = inflateAndPopulate(baseContext, state, widthPx = 360, heightPx = 800)
        assertEquals(View.VISIBLE, binding.multiStreamChatPane.visibility)
        assertEquals(LinearLayout.VERTICAL, binding.multiStreamBody.orientation)
        assertEquals(2, binding.multiStreamStage.currentBounds.size)
        val tile0 = binding.multiStreamStage.getChildAt(0) as MultiStreamTileView
        val tile1 = binding.multiStreamStage.getChildAt(1) as MultiStreamTileView
        assertTrue(tile0.bottom < tile1.top)
        assertEquals(View.GONE, binding.multiStreamStage.getChildAt(2).visibility)
        UiTestRender.save(binding.root, "multistream-phone-portrait-2up-chat")
    }

    @Test
    fun `portrait phone 4-stream 1-large plus 3-small collapses small tile controls cleanly`() {
        val state = MultiStreamUiState(
            mode = MultiStreamMode.FOUR,
            layoutStyle = MultiStreamLayoutStyle.FOCUS,
            focusedLargeSlotIndex = 0,
            activeAudioSlotIndex = 0,
            isChatVisible = false,
            slots = listOf(
                MultiStreamSlot(0, sampleStream(1, "ESL_CS", 82000), SlotPlaybackState.PLAYING, effectiveQualityLabel = "720p60"),
                MultiStreamSlot(1, sampleStream(2, "ohnePixel", 31400), SlotPlaybackState.PLAYING, effectiveQualityLabel = "360p"),
                MultiStreamSlot(2, sampleStream(3, "PGL", 14000), SlotPlaybackState.PLAYING, effectiveQualityLabel = "360p"),
                MultiStreamSlot(3, null, SlotPlaybackState.EMPTY),
            ),
        )
        val binding = inflateAndPopulate(baseContext, state, widthPx = 360, heightPx = 800)
        val largeTile = binding.multiStreamStage.getChildAt(0) as MultiStreamTileView
        val smallTile = binding.multiStreamStage.getChildAt(1) as MultiStreamTileView

        assertTrue("Large tile width spans stage", largeTile.width >= 350)
        assertTrue("Large tile taller than small strip", largeTile.height > smallTile.height)
        assertEquals("Small phone tile collapses actions into More button", View.VISIBLE, smallTile.binding.tileBtnMore.visibility)
        assertEquals(View.GONE, smallTile.binding.tileBtnSwap.visibility)
        assertEquals("Large tile keeps full action bar", View.VISIBLE, largeTile.binding.tileBtnSwap.visibility)
        assertEquals("Empty slot 3 shows Add stream callout", View.VISIBLE, (binding.multiStreamStage.getChildAt(3) as MultiStreamTileView).binding.tileEmptyContainer.visibility)
        UiTestRender.save(binding.root, "multistream-phone-portrait-4up-focus")
    }

    @Test
    fun `unfolded foldable Magic V5 4-stream 2x2 with side chat and spoiler shield renders cleanly`() {
        val state = MultiStreamUiState(
            mode = MultiStreamMode.FOUR,
            layoutStyle = MultiStreamLayoutStyle.GRID,
            activeAudioSlotIndex = 1,
            isChatVisible = true,
            slots = listOf(
                MultiStreamSlot(0, sampleStream(1, "LCK", 65000), SlotPlaybackState.PLAYING, effectiveQualityLabel = "360p"),
                MultiStreamSlot(1, sampleStream(2, "LEC", 52000), SlotPlaybackState.PLAYING, effectiveQualityLabel = "480p"),
                MultiStreamSlot(2, sampleStream(3, "Caedrel", 41000), SlotPlaybackState.PLAYING, effectiveQualityLabel = "360p"),
                MultiStreamSlot(3, sampleStream(4, "IWDominate", 12000), SlotPlaybackState.PLAYING, effectiveQualityLabel = "360p"),
            ),
        )
        val rules = SpoilerShieldRules(channels = listOf(ProtectedChannel(id = "c1", login = "lck", name = "LCK")))
        val binding = inflateAndPopulate(baseContext, state, widthPx = 800, heightPx = 760, spoilerRules = rules)
        assertEquals(LinearLayout.HORIZONTAL, binding.multiStreamBody.orientation)
        assertEquals(View.VISIBLE, binding.multiStreamChatPane.visibility)

        // Shielded tile hides viewer count and shows generic LIVE badge.
        val shieldedTile = binding.multiStreamStage.getChildAt(0) as MultiStreamTileView
        assertEquals("LIVE", shieldedTile.binding.tileStatusBadge.text.toString())
        UiTestRender.save(binding.root, "multistream-foldable-4up-grid-chat")
    }

    @Test
    fun `Android TV 4-stream focus wires directional focus and renders isolated decoder error fallback`() {
        val state = MultiStreamUiState(
            mode = MultiStreamMode.FOUR,
            layoutStyle = MultiStreamLayoutStyle.FOCUS,
            focusedLargeSlotIndex = 0,
            activeAudioSlotIndex = 0,
            isChatVisible = false,
            slots = listOf(
                MultiStreamSlot(0, sampleStream(1, "Faker", 91000), SlotPlaybackState.PLAYING, effectiveQualityLabel = "720p60"),
                MultiStreamSlot(1, sampleStream(2, "Caps", 22000), SlotPlaybackState.PLAYING, effectiveQualityLabel = "360p"),
                MultiStreamSlot(2, sampleStream(3, "Chovy", 18000), SlotPlaybackState.ERROR, errorKind = SlotErrorKind.DECODER_INIT_FAILED),
                MultiStreamSlot(3, sampleStream(4, "Ruler", 15000), SlotPlaybackState.PLAYING, effectiveQualityLabel = "360p"),
            ),
        )
        val binding = inflateAndPopulate(baseContext, state, widthPx = 960, heightPx = 540, isTv = true)
        val tile0 = binding.multiStreamStage.getChildAt(0) as MultiStreamTileView
        val tile1 = binding.multiStreamStage.getChildAt(1) as MultiStreamTileView
        val tile2 = binding.multiStreamStage.getChildAt(2) as MultiStreamTileView
        val tile3 = binding.multiStreamStage.getChildAt(3) as MultiStreamTileView

        // TV directional focus links move cleanly between hero left tile and right column tiles.
        assertNotEquals(View.NO_ID, tile0.nextFocusRightId)
        assertEquals(tile0.id, tile1.nextFocusLeftId)
        assertEquals(tile2.id, tile1.nextFocusDownId)
        assertEquals(tile3.id, tile2.nextFocusDownId)
        assertEquals(tile1.id, tile2.nextFocusUpId)
        assertEquals("Top-row tile routes D-pad UP to top bar", binding.multiStreamModeTwo.id, tile0.nextFocusUpId)
        assertEquals("Top-row right tile routes D-pad UP to top bar", binding.multiStreamModeTwo.id, tile1.nextFocusUpId)
        assertEquals("Top bar routes D-pad DOWN back to tiles", tile0.id, binding.multiStreamModeTwo.nextFocusDownId)
        val finder = android.view.FocusFinder.getInstance()
        assertEquals(binding.multiStreamModeTwo, finder.findNextFocus(binding.root, tile0, View.FOCUS_UP))
        assertEquals(tile0, finder.findNextFocus(binding.root, binding.multiStreamModeTwo, View.FOCUS_DOWN))
        assertFalse("TV keeps inner overlay buttons non-focusable", tile0.binding.tileAudioBadge.isFocusable)

        // Slot 2 shows isolated decoder error overlay with "Try 160p" fallback button while siblings play.
        assertEquals(View.VISIBLE, tile2.binding.tileErrorContainer.visibility)
        assertTrue(tile2.binding.tileErrorRetry.isVisible)
        assertEquals(View.GONE, tile0.binding.tileErrorContainer.visibility)
        UiTestRender.save(binding.root, "multistream-tv-4up-focus-error")
    }

    @Test
    fun `overlay top bar hide never changes stage geometry and keyboard never flips portrait chat`() {
        val state = MultiStreamUiState(
            mode = MultiStreamMode.TWO,
            layoutStyle = MultiStreamLayoutStyle.GRID,
            activeAudioSlotIndex = 0,
            slots = listOf(
                MultiStreamSlot(0, sampleStream(1, "Alpha", 12000), SlotPlaybackState.PLAYING),
                MultiStreamSlot(1, sampleStream(2, "Beta", 8000), SlotPlaybackState.PLAYING),
                MultiStreamSlot(2),
                MultiStreamSlot(3),
            ),
        )
        // Near-square unfolded foldable (760x800): hiding overlay top bar must keep exact tile bounds.
        val binding = inflateAndPopulate(baseContext, state, widthPx = 760, heightPx = 800)
        val boundsWithBar = binding.multiStreamStage.currentBounds.toList()
        binding.multiStreamTopBar.visibility = View.GONE
        measureAndLayout(binding.root, 760, 800)
        val boundsWithoutBar = binding.multiStreamStage.currentBounds.toList()
        assertEquals("Toggling overlay top bar must never resize or flip tiles", boundsWithBar, boundsWithoutBar)

        // Portrait phone with soft keyboard open (411x731 window shrunk to 411x380 container):
        // passing stable windowWidthDp/windowHeightDp keeps chat in BOTTOM_DRAWER, never SIDE_PANE.
        val chatWithIme = MultiStreamLayoutPolicy.computeChatPlacement(
            containerWidthPx = 411,
            containerHeightPx = 380,
            density = 1f,
            isTv = false,
            isChatVisible = true,
            hasActiveStream = true,
            windowWidthDp = 411,
            windowHeightDp = 731,
        )
        assertEquals(MultiStreamLayoutPolicy.ChatDockMode.BOTTOM_DRAWER, chatWithIme.dockMode)
    }

    @Test
    fun `small error tile at 200 percent font collapses cleanly and RTL mirrors tile order`() {
        val largeFontCtx = ContextThemeWrapper(
            baseContext.createConfigurationContext(
                Configuration(baseContext.resources.configuration).apply { fontScale = 2.0f }
            ),
            R.style.BaseDarkTheme,
        )
        val state = MultiStreamUiState(
            mode = MultiStreamMode.FOUR,
            layoutStyle = MultiStreamLayoutStyle.FOCUS,
            focusedLargeSlotIndex = 0,
            slots = listOf(
                MultiStreamSlot(0, sampleStream(1, "Hero"), SlotPlaybackState.PLAYING),
                MultiStreamSlot(1, sampleStream(2, "SmallErr"), SlotPlaybackState.ERROR, errorKind = SlotErrorKind.DECODER_INIT_FAILED),
                MultiStreamSlot(2),
                MultiStreamSlot(3),
            ),
        )
        val binding = inflateAndPopulate(largeFontCtx, state, widthPx = 360, heightPx = 800)
        val smallErrTile = binding.multiStreamStage.getChildAt(1) as MultiStreamTileView
        assertEquals(View.VISIBLE, smallErrTile.binding.tileErrorRetry.visibility)
        assertEquals(View.VISIBLE, smallErrTile.binding.tileErrorMore.visibility)
        assertEquals(View.GONE, smallErrTile.binding.tileErrorRemove.visibility)

        // RTL mirrors horizontal positions so slot 0 sits on the visual start (right side).
        val rtlStage = MultiStreamStageLayout(baseContext).apply {
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            mode = MultiStreamMode.TWO
            twoStreamArrangement = TwoStreamArrangement.SIDE_BY_SIDE
            addView(MultiStreamTileView(baseContext))
            addView(MultiStreamTileView(baseContext))
        }
        measureAndLayout(rtlStage, 800, 400)
        val b0 = rtlStage.currentBounds.first { it.slotIndex == 0 }
        val b1 = rtlStage.currentBounds.first { it.slotIndex == 1 }
        assertTrue("Slot 0 must be on the right in RTL", b0.left > b1.left)
    }

    @Test
    fun `empty tile click during swap triggers callback and TV error tile focuses Retry`() {
        var addClicked = -1
        val tile = MultiStreamTileView(baseContext).apply {
            configure(2, isTv = true, object : MultiStreamTileView.Callbacks {
                override fun onTileClicked(slotIndex: Int) = Unit
                override fun onTileLongClicked(slotIndex: Int) = Unit
                override fun onAddStreamClicked(slotIndex: Int) { addClicked = slotIndex }
                override fun onAudioBadgeClicked(slotIndex: Int) = Unit
                override fun onQualityClicked(slotIndex: Int) = Unit
                override fun onFocusExpandClicked(slotIndex: Int) = Unit
                override fun onSwapClicked(slotIndex: Int) = Unit
                override fun onPromoteFullPlayerClicked(slotIndex: Int) = Unit
                override fun onRemoveClicked(slotIndex: Int) = Unit
                override fun onRetryClicked(slotIndex: Int, stepDownQuality: Boolean) = Unit
                override fun onMoreActionsClicked(slotIndex: Int) = Unit
            })
        }
        val swapState = MultiStreamUiState(
            mode = MultiStreamMode.FOUR,
            swapSourceSlotIndex = 0,
            slots = listOf(
                MultiStreamSlot(0, sampleStream(1, "A"), SlotPlaybackState.PLAYING),
                MultiStreamSlot(1),
                MultiStreamSlot(2),
                MultiStreamSlot(3),
            ),
        )
        tile.bind(swapState.slots[2], swapState, MultiStreamQualityPolicy.CAP_360P, null, isTv = true)
        tile.binding.tileEmptyContainer.performClick()
        assertEquals(2, addClicked)

        // Error tile focusPrimaryErrorAction focuses the visible Retry / Lower Quality button.
        val errState = swapState.copy(
            swapSourceSlotIndex = null,
            slots = swapState.slots.toMutableList().apply {
                this[2] = MultiStreamSlot(2, sampleStream(3, "C"), SlotPlaybackState.ERROR, errorKind = SlotErrorKind.DECODER_INIT_FAILED)
            }
        )
        measureAndLayout(tile, 400, 300)
        tile.bind(errState.slots[2], errState, MultiStreamQualityPolicy.CAP_360P, null, isTv = true)
        assertTrue(tile.focusPrimaryErrorAction())
    }

    @Test
    fun `layout toggle and rotation update compact controls and top bar insets in the same pass`() {
        val state = MultiStreamUiState(
            mode = MultiStreamMode.FOUR,
            layoutStyle = MultiStreamLayoutStyle.GRID,
            focusedLargeSlotIndex = 0,
            activeAudioSlotIndex = 0,
            isChatVisible = false,
            slots = listOf(
                MultiStreamSlot(0, sampleStream(1, "Hero"), SlotPlaybackState.PLAYING),
                MultiStreamSlot(1, sampleStream(2, "Two"), SlotPlaybackState.PLAYING),
                MultiStreamSlot(2, sampleStream(3, "Three"), SlotPlaybackState.PLAYING),
                MultiStreamSlot(3, sampleStream(4, "Four"), SlotPlaybackState.PLAYING),
            ),
        )
        val binding = inflateAndPopulate(baseContext, state, widthPx = 360, heightPx = 800)
        val tile0 = binding.multiStreamStage.getChildAt(0) as MultiStreamTileView
        val tile1 = binding.multiStreamStage.getChildAt(1) as MultiStreamTileView

        // In 360dp portrait 2x2 grid, tiles are ~178dp wide -> compact chrome (More shown, Swap/Promote hidden).
        assertEquals(View.VISIBLE, tile0.binding.tileBtnMore.visibility)
        assertEquals(View.GONE, tile0.binding.tileBtnSwap.visibility)
        assertTrue(
            "Top-row tile 1 has top bar margin in 2x2 grid",
            (tile1.binding.tileTopOverlay.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin > 0,
        )

        // Toggle to 1+3 FOCUS layout WITHOUT re-binding: tile 0 expands to full width and must
        // show Swap/Promote in the exact same measure+layout pass; tile 1 moves to bottom strip
        // and must drop its top-bar margin immediately.
        binding.multiStreamStage.layoutStyle = MultiStreamLayoutStyle.FOCUS
        measureAndLayout(binding.root, 360, 800)
        assertEquals(View.VISIBLE, tile0.binding.tileBtnSwap.visibility)
        assertEquals(View.VISIBLE, tile0.binding.tileBtnPromote.visibility)
        assertEquals(View.GONE, tile0.binding.tileBtnMore.visibility)
        assertTrue("Promoted tile 0 Swap button has non-zero measured width", tile0.binding.tileBtnSwap.measuredWidth > 0)
        assertEquals(
            "Tile 1 moved out of top row and cleared top-bar margin immediately",
            0,
            (tile1.binding.tileTopOverlay.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin,
        )

        // Rotating 2-stream mode from portrait (preferWide=false) to landscape (preferWide=true)
        // flips stacked -> side-by-side immediately.
        binding.multiStreamStage.mode = MultiStreamMode.TWO
        binding.multiStreamStage.layoutStyle = MultiStreamLayoutStyle.GRID
        binding.multiStreamStage.preferWide = false
        measureAndLayout(binding.root, 360, 800)
        assertTrue("Portrait 2-stream is stacked", tile0.bottom < tile1.top)

        binding.multiStreamStage.preferWide = true
        measureAndLayout(binding.root, 800, 360)
        assertTrue("Landscape 2-stream flips side-by-side", tile0.right < tile1.left)
    }

    @Test
    fun `audio-only buffering hides audio placeholder so channel name never overlaps`() {
        val tile = MultiStreamTileView(baseContext)
        val bufferingState = MultiStreamUiState(
            mode = MultiStreamMode.TWO,
            slots = listOf(
                MultiStreamSlot(0, sampleStream(1, "Pestily"), SlotPlaybackState.BUFFERING, qualityCapHeightPx = MultiStreamQualityPolicy.CAP_AUDIO_ONLY),
                MultiStreamSlot(1),
                MultiStreamSlot(2),
                MultiStreamSlot(3),
            ),
        )
        tile.bind(bufferingState.slots[0], bufferingState, MultiStreamQualityPolicy.CAP_AUDIO_ONLY, null, isTv = false)
        assertEquals(View.VISIBLE, tile.binding.tileLoadingContainer.visibility)
        assertEquals(View.GONE, tile.binding.tileAudioOnlyPlaceholder.visibility)

        val playingState = bufferingState.copy(
            slots = bufferingState.slots.toMutableList().apply {
                this[0] = this[0].copy(playbackState = SlotPlaybackState.PLAYING)
            }
        )
        tile.bind(playingState.slots[0], playingState, MultiStreamQualityPolicy.CAP_AUDIO_ONLY, null, isTv = false)
        assertEquals(View.GONE, tile.binding.tileLoadingContainer.visibility)
        assertEquals(View.VISIBLE, tile.binding.tileAudioOnlyPlaceholder.visibility)
    }

    @Test
    fun `More popup includes Multi-stream action and Italian strings resolve cleanly`() {
        val moreView = LayoutInflater.from(baseContext).inflate(R.layout.player_settings, null)
        val multiAction = moreView.findViewById<TextView>(R.id.menuMultiStream)
        assertTrue(multiAction.text.toString().isNotBlank())

        val itConfig = Configuration(baseContext.resources.configuration).apply { setLocale(Locale.ITALIAN) }
        val itContext = baseContext.createConfigurationContext(itConfig)
        assertEquals("Aggiungi stream", itContext.getString(R.string.multi_stream_add_stream))
        assertEquals("1 grande + 3 piccoli", itContext.getString(R.string.multi_stream_layout_focus))
        assertEquals("Cancella ricerca", itContext.getString(R.string.multi_stream_clear_search))
    }

    private fun measureAndLayout(view: View, widthPx: Int, heightPx: Int) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, widthPx, heightPx)
    }

    private val noopCallbacks = object : MultiStreamTileView.Callbacks {
        override fun onTileClicked(slotIndex: Int) = Unit
        override fun onTileLongClicked(slotIndex: Int) = Unit
        override fun onAddStreamClicked(slotIndex: Int) = Unit
        override fun onAudioBadgeClicked(slotIndex: Int) = Unit
        override fun onQualityClicked(slotIndex: Int) = Unit
        override fun onFocusExpandClicked(slotIndex: Int) = Unit
        override fun onSwapClicked(slotIndex: Int) = Unit
        override fun onPromoteFullPlayerClicked(slotIndex: Int) = Unit
        override fun onRemoveClicked(slotIndex: Int) = Unit
        override fun onRetryClicked(slotIndex: Int, stepDownQuality: Boolean) = Unit
        override fun onMoreActionsClicked(slotIndex: Int) = Unit
    }
}
