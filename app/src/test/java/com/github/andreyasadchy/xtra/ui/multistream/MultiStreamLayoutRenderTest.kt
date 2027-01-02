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
            containerHeightPx = (heightPx - 48).coerceAtLeast(100),
            density = context.resources.displayMetrics.density,
            isTv = isTv,
            isChatVisible = state.isChatVisible,
            hasActiveStream = state.activeSlot != null,
        )
        val showChat = placement.dockMode != MultiStreamLayoutPolicy.ChatDockMode.NONE
        binding.multiStreamBody.orientation =
            if (placement.dockMode == MultiStreamLayoutPolicy.ChatDockMode.SIDE_PANE) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        binding.multiStreamChatPane.visibility = if (showChat) View.VISIBLE else View.GONE
        val stageLp = binding.multiStreamStage.layoutParams as LinearLayout.LayoutParams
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
        binding.multiStreamStage.layoutParams = stageLp
        binding.multiStreamChatPane.layoutParams = chatLp

        // Measure + layout first so tiles get actual size for compact chrome calculation.
        binding.root.layoutDirection = View.LAYOUT_DIRECTION_LTR
        measureAndLayout(binding.root, widthPx, heightPx)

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
        assertFalse("TV keeps inner overlay buttons non-focusable", tile0.binding.tileAudioBadge.isFocusable)

        // Slot 2 shows isolated decoder error overlay with "Try 160p" fallback button while siblings play.
        assertEquals(View.VISIBLE, tile2.binding.tileErrorContainer.visibility)
        assertEquals(View.VISIBLE, tile2.binding.tileErrorLowerQuality.visibility)
        assertTrue(tile2.binding.tileErrorLowerQuality.text.toString().contains("160p"))
        assertEquals(View.GONE, tile0.binding.tileErrorContainer.visibility)
        UiTestRender.save(binding.root, "multistream-tv-4up-focus-error")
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
