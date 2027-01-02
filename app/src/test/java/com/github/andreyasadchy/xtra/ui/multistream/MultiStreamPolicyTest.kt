package com.github.andreyasadchy.xtra.ui.multistream

import android.view.KeyEvent
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.common.ProtectedCategory
import com.github.andreyasadchy.xtra.ui.common.ProtectedChannel
import com.github.andreyasadchy.xtra.ui.common.SpoilerShieldRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiStreamPolicyTest {

    // ---- Layout policy tests across all form factors ----

    @Test
    fun `portrait phone 2-stream stacks vertically and docks chat at bottom`() {
        val chat = MultiStreamLayoutPolicy.computeChatPlacement(
            containerWidthPx = 1080,
            containerHeightPx = 2100,
            density = 3f,
            isTv = false,
            isChatVisible = true,
            hasActiveStream = true,
        )
        assertEquals(MultiStreamLayoutPolicy.ChatDockMode.BOTTOM_DRAWER, chat.dockMode)
        assertEquals(1080, chat.stageWidthPx)
        assertTrue(chat.chatHeightPx > 0)
        assertEquals(2100, chat.stageHeightPx + chat.chatHeightPx)

        val bounds = MultiStreamLayoutPolicy.computeTileBounds(
            stageWidthPx = chat.stageWidthPx,
            stageHeightPx = chat.stageHeightPx,
            mode = MultiStreamMode.TWO,
            layoutStyle = MultiStreamLayoutStyle.GRID,
            twoStreamArrangement = TwoStreamArrangement.AUTO,
            largeSlotIndex = 0,
            gapPx = 8,
        )
        assertEquals(2, bounds.size)
        assertEquals(0, bounds[0].top)
        assertEquals(bounds[0].bottom + 8, bounds[1].top)
        assertEquals(chat.stageWidthPx, bounds[0].width)
        assertEquals(chat.stageWidthPx, bounds[1].width)
    }

    @Test
    fun `portrait phone 4-stream focus places 1 large on top and 3 small tiles horizontally below`() {
        val bounds = MultiStreamLayoutPolicy.computeTileBounds(
            stageWidthPx = 1080,
            stageHeightPx = 1920,
            mode = MultiStreamMode.FOUR,
            layoutStyle = MultiStreamLayoutStyle.FOCUS,
            twoStreamArrangement = TwoStreamArrangement.AUTO,
            largeSlotIndex = 2,
            gapPx = 6,
        )
        assertEquals(4, bounds.size)
        val large = bounds.first { it.slotIndex == 2 }
        assertTrue(large.isPrimaryLarge)
        assertEquals(0, large.left)
        assertEquals(0, large.top)
        assertEquals(1080, large.width)
        assertTrue("Hero tile gets majority of portrait height", large.height > 1100)

        val smalls = bounds.filterNot { it.slotIndex == 2 }.sortedBy { it.left }
        assertEquals(3, smalls.size)
        smalls.forEach { small ->
            assertFalse(small.isPrimaryLarge)
            assertEquals(large.bottom + 6, small.top)
            assertEquals(1920, small.bottom)
            assertTrue(small.width > 300)
        }
        assertNoOverlap(bounds)
    }

    @Test
    fun `landscape phone unfolded foldable tablet and TV use side chat and 1+3 side column`() {
        // HONOR Magic V5 unfolded (~800x760dp -> 2400x2280 @3x)
        assertTrue(MultiStreamLayoutPolicy.isWideFormFactor(widthDp = 800, heightDp = 760, isTv = false))
        // Portrait phone (~360x800dp)
        assertFalse(MultiStreamLayoutPolicy.isWideFormFactor(widthDp = 360, heightDp = 800, isTv = false))
        // Landscape phone (~800x360dp)
        assertTrue(MultiStreamLayoutPolicy.isWideFormFactor(widthDp = 800, heightDp = 360, isTv = false))
        // Android TV
        assertTrue(MultiStreamLayoutPolicy.isWideFormFactor(widthDp = 960, heightDp = 540, isTv = true))

        val tvChat = MultiStreamLayoutPolicy.computeChatPlacement(
            containerWidthPx = 1920,
            containerHeightPx = 1080,
            density = 2f,
            isTv = true,
            isChatVisible = true,
            hasActiveStream = true,
        )
        assertEquals(MultiStreamLayoutPolicy.ChatDockMode.SIDE_PANE, tvChat.dockMode)
        assertEquals(1920, tvChat.stageWidthPx + tvChat.chatWidthPx)

        val tvFocus = MultiStreamLayoutPolicy.computeTileBounds(
            stageWidthPx = tvChat.stageWidthPx,
            stageHeightPx = tvChat.stageHeightPx,
            mode = MultiStreamMode.FOUR,
            layoutStyle = MultiStreamLayoutStyle.FOCUS,
            twoStreamArrangement = TwoStreamArrangement.AUTO,
            largeSlotIndex = 0,
            gapPx = 8,
        )
        val large = tvFocus.first { it.slotIndex == 0 }
        assertTrue(large.isPrimaryLarge)
        assertEquals(0, large.left)
        assertEquals(tvChat.stageHeightPx, large.height)
        val rightColumn = tvFocus.filter { it.slotIndex != 0 }.sortedBy { it.top }
        assertEquals(3, rightColumn.size)
        rightColumn.forEach { small ->
            assertEquals(large.right + 8, small.left)
            assertEquals(tvChat.stageWidthPx, small.right)
        }
        assertNoOverlap(tvFocus)
    }

    @Test
    fun `2-stream arrangement toggle switches between side-by-side and stacked on wide screens`() {
        val sideBySide = MultiStreamLayoutPolicy.computeTileBounds(
            stageWidthPx = 1600,
            stageHeightPx = 900,
            mode = MultiStreamMode.TWO,
            layoutStyle = MultiStreamLayoutStyle.GRID,
            twoStreamArrangement = TwoStreamArrangement.SIDE_BY_SIDE,
            largeSlotIndex = 0,
            gapPx = 8,
        )
        assertEquals(0, sideBySide[0].top)
        assertEquals(0, sideBySide[1].top)
        assertTrue(sideBySide[1].left > sideBySide[0].right)

        val stacked = MultiStreamLayoutPolicy.computeTileBounds(
            stageWidthPx = 1600,
            stageHeightPx = 900,
            mode = MultiStreamMode.TWO,
            layoutStyle = MultiStreamLayoutStyle.GRID,
            twoStreamArrangement = TwoStreamArrangement.STACKED,
            largeSlotIndex = 0,
            gapPx = 8,
        )
        assertEquals(0, stacked[0].left)
        assertEquals(0, stacked[1].left)
        assertTrue(stacked[1].top > stacked[0].bottom)
    }

    // ---- Quality & Decoder Error Policy Tests ----

    @Test
    fun `quality policy enforces 30fps cap on small resolutions and steps down ladder cleanly`() {
        assertEquals(30, MultiStreamQualityPolicy.maxFrameRateForCap(MultiStreamQualityPolicy.CAP_480P))
        assertEquals(30, MultiStreamQualityPolicy.maxFrameRateForCap(MultiStreamQualityPolicy.CAP_360P))
        assertEquals(Int.MAX_VALUE, MultiStreamQualityPolicy.maxFrameRateForCap(MultiStreamQualityPolicy.CAP_720P))
        assertEquals(Int.MAX_VALUE, MultiStreamQualityPolicy.maxFrameRateForCap(MultiStreamQualityPolicy.CAP_UNCAPPED))

        assertEquals(720, MultiStreamQualityPolicy.nextLowerCap(MultiStreamQualityPolicy.CAP_UNCAPPED))
        assertEquals(720, MultiStreamQualityPolicy.nextLowerCap(1080))
        assertEquals(480, MultiStreamQualityPolicy.nextLowerCap(720))
        assertEquals(360, MultiStreamQualityPolicy.nextLowerCap(480))
        assertEquals(160, MultiStreamQualityPolicy.nextLowerCap(360))
        assertEquals(MultiStreamQualityPolicy.CAP_AUDIO_ONLY, MultiStreamQualityPolicy.nextLowerCap(160))
        assertEquals(MultiStreamQualityPolicy.CAP_AUDIO_ONLY, MultiStreamQualityPolicy.nextLowerCap(MultiStreamQualityPolicy.CAP_AUDIO_ONLY))
    }

    @Test
    fun `quality policy picks best matching rendition for cap and classifies MediaCodec vs HTTP 404`() {
        val list = listOf(
            VideoQuality("1080p60", "avc1", "u1", 6000, 1080, 60f),
            VideoQuality("720p60", "avc1", "u2", 3500, 720, 60f),
            VideoQuality("480p", "avc1", "u3", 1500, 480, 30f),
            VideoQuality("360p", "avc1", "u4", 800, 360, 30f),
            VideoQuality("audio_only", "mp4a", "u5", 128, null, null),
        )
        assertEquals("720p60", MultiStreamQualityPolicy.pickBestMatchingQuality(list, 720)?.name)
        assertEquals("480p", MultiStreamQualityPolicy.pickBestMatchingQuality(list, 480)?.name)
        assertEquals("360p", MultiStreamQualityPolicy.pickBestMatchingQuality(list, 360)?.name)
        assertEquals("1080p60", MultiStreamQualityPolicy.pickBestMatchingQuality(list, MultiStreamQualityPolicy.CAP_UNCAPPED)?.name)
        assertEquals("audio_only", MultiStreamQualityPolicy.pickBestMatchingQuality(list, MultiStreamQualityPolicy.CAP_AUDIO_ONLY)?.name)

        assertEquals(
            SlotErrorKind.DECODER_INIT_FAILED,
            MultiStreamQualityPolicy.classifyPlaybackError(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, null),
        )

        assertEquals(
            SlotErrorKind.DECODER_INIT_FAILED,
            MultiStreamQualityPolicy.classifyPlaybackError(
                PlaybackException.ERROR_CODE_UNSPECIFIED,
                RuntimeException("MediaCodecVideoRenderer Decoder init failed"),
            ),
        )

        val http404Cause = HttpDataSource.InvalidResponseCodeException(
            404,
            "Not Found",
            null,
            emptyMap(),
            DataSpec(org.mockito.Mockito.mock(android.net.Uri::class.java)),
            ByteArray(0),
        )
        assertEquals(
            SlotErrorKind.OFFLINE,
            MultiStreamQualityPolicy.classifyPlaybackError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, http404Cause),
        )

        assertEquals(
            SlotErrorKind.NETWORK_ERROR,
            MultiStreamQualityPolicy.classifyPlaybackError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, null),
        )
    }

    // ---- Spoiler Shield Masking Tests ----

    @Test
    fun `spoiler policy masks title category viewers and thumbnail for protected channels and categories`() {
        val esportsStream = Stream(
            id = "s1",
            channelId = "100",
            channelLogin = "esl_cs",
            channelName = "ESL_CS",
            gameId = "g1",
            gameName = "Counter-Strike",
            title = "GRAND FINAL MAP 5 OT!",
            thumbnailURL = "https://img/thumb.jpg",
            viewerCount = 95000,
        )
        val unshielded = MultiStreamSpoilerPolicy.maskStream(
            stream = esportsStream,
            rules = SpoilerShieldRules(),
            hideTitlesPref = true,
            hideThumbnailsPref = true,
        )
        assertFalse(unshielded.isShielded)
        assertEquals("ESL_CS", unshielded.channelName)
        assertEquals("GRAND FINAL MAP 5 OT!", unshielded.title)
        assertEquals("Counter-Strike", unshielded.category)
        assertEquals(95000, unshielded.viewerCount)
        assertFalse(unshielded.hideThumbnail)

        val channelRules = SpoilerShieldRules(
            channels = listOf(ProtectedChannel(id = "100", login = "esl_cs", name = "ESL_CS"))
        )
        val maskedByChannel = MultiStreamSpoilerPolicy.maskStream(
            stream = esportsStream,
            rules = channelRules,
            hideTitlesPref = true,
            hideThumbnailsPref = true,
        )
        assertTrue(maskedByChannel.isShielded)
        assertEquals("ESL_CS", maskedByChannel.channelName)
        assertNull(maskedByChannel.title)
        assertNull(maskedByChannel.category)
        assertNull(maskedByChannel.viewerCount)
        assertTrue(maskedByChannel.hideThumbnail)

        val categoryRules = SpoilerShieldRules(
            categories = listOf(ProtectedCategory(id = "g1", name = "Counter-Strike"))
        )
        val maskedByCategory = MultiStreamSpoilerPolicy.maskStream(
            stream = esportsStream,
            rules = categoryRules,
            hideTitlesPref = true,
            hideThumbnailsPref = false,
        )
        assertTrue(maskedByCategory.isShielded)
        assertNull(maskedByCategory.title)
        assertNull(maskedByCategory.category)
        assertFalse(maskedByCategory.hideThumbnail)
    }

    // ---- Android TV Remote Policy Tests ----

    @Test
    fun `TV remote policy maps Menu Info Mute and Back cleanly without trapping focus`() {
        assertEquals(
            MultiStreamTvPolicy.RemoteAction.OPEN_TILE_MENU,
            MultiStreamTvPolicy.handleKeyDown(KeyEvent.KEYCODE_MENU, 0, false, false, false),
        )
        assertEquals(
            MultiStreamTvPolicy.RemoteAction.TOGGLE_OVERLAYS,
            MultiStreamTvPolicy.handleKeyDown(KeyEvent.KEYCODE_INFO, 0, false, false, false),
        )
        assertEquals(
            MultiStreamTvPolicy.RemoteAction.TOGGLE_MUTE_ALL,
            MultiStreamTvPolicy.handleKeyDown(KeyEvent.KEYCODE_VOLUME_MUTE, 0, false, false, false),
        )
        assertEquals(
            MultiStreamTvPolicy.RemoteAction.CANCEL_SWAP,
            MultiStreamTvPolicy.handleKeyDown(KeyEvent.KEYCODE_BACK, 0, isSwapActive = true, isChatVisible = false, isChatFocused = false),
        )
        assertEquals(
            MultiStreamTvPolicy.RemoteAction.CLOSE_CHAT_AND_FOCUS_TILE,
            MultiStreamTvPolicy.handleKeyDown(KeyEvent.KEYCODE_BACK, 0, isSwapActive = false, isChatVisible = true, isChatFocused = true),
        )
        assertEquals(
            MultiStreamTvPolicy.RemoteAction.EXIT_MULTI_STREAM,
            MultiStreamTvPolicy.handleKeyDown(KeyEvent.KEYCODE_BACK, 0, isSwapActive = false, isChatVisible = true, isChatFocused = false),
        )
        assertEquals(
            MultiStreamTvPolicy.RemoteAction.NONE,
            MultiStreamTvPolicy.handleKeyDown(KeyEvent.KEYCODE_MENU, repeatCount = 1, false, false, false),
        )
    }

    private fun assertNoOverlap(bounds: List<MultiStreamLayoutPolicy.TileBounds>) {
        for (i in bounds.indices) {
            for (j in i + 1 until bounds.size) {
                val a = bounds[i]
                val b = bounds[j]
                val overlapsX = a.left < b.right && b.left < a.right
                val overlapsY = a.top < b.bottom && b.top < a.bottom
                assertFalse("Tiles ${a.slotIndex} and ${b.slotIndex} overlap", overlapsX && overlapsY)
            }
        }
    }
}
