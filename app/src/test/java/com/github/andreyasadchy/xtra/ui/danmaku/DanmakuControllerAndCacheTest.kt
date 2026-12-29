package com.github.andreyasadchy.xtra.ui.danmaku

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import com.github.andreyasadchy.xtra.ui.UiTestRender
import com.github.andreyasadchy.xtra.ui.chat.ChatMessageStore
import com.github.andreyasadchy.xtra.util.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34], qualifiers = "w800dp-h450dp-mdpi")
class DanmakuControllerAndCacheTest {

    private class FakeChatSource : DanmakuChatSource {
        override val chatUrl: String? = null
        var listener: ((List<ChatMessageStore.Change>) -> Unit)? = null
        var attachCount = 0

        override fun setMessageListener(listener: ((List<ChatMessageStore.Change>) -> Unit)?) {
            this.listener = listener
            if (listener != null) attachCount++
        }

        override fun lookupLocalTwitchEmotes(): Map<String, TwitchEmote> = emptyMap()
        override fun lookupThirdPartyEmote(word: String): Emote? = null
        override fun lookupPersonalEmote(userId: String, word: String): Emote? = null
        override fun getLocalEmoteBytes(chatUrl: String, localData: Pair<Long, Int>): ByteArray? = null

        fun emit(vararg changes: ChatMessageStore.Change) {
            listener?.invoke(changes.toList())
        }
    }

    private fun newPrefs(name: String) =
        RuntimeEnvironment.getApplication().getSharedPreferences(name, Context.MODE_PRIVATE).also {
            it.edit { clear() }
        }

    private fun measuredOverlay(width: Int = 800, height: Int = 450): DanmakuOverlayView {
        val context = RuntimeEnvironment.getApplication()
        return DanmakuOverlayView(context).apply {
            measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, width, height)
        }
    }

    @Test
    fun `eligibility gates disable rendering for every suppressed state`() {
        val active = DanmakuEligibility(
            settingEnabled = true,
            chatDisabled = false,
            hasChat = true,
            screenVisible = true,
            minimized = false,
            inPictureInPicture = false,
            audioOrChatOnly = false,
            remotePlayback = false,
            spoilerProtected = false,
        )
        assertTrue(active.shouldRender)
        assertTrue(active.toggleAvailable)

        assertFalse(active.copy(settingEnabled = false).shouldRender)
        assertFalse(active.copy(chatDisabled = true).shouldRender)
        assertFalse(active.copy(hasChat = false).shouldRender)
        assertFalse(active.copy(screenVisible = false).shouldRender)
        assertFalse(active.copy(minimized = true).shouldRender)
        assertFalse(active.copy(inPictureInPicture = true).shouldRender)
        assertFalse(active.copy(audioOrChatOnly = true).shouldRender)
        assertFalse(active.copy(remotePlayback = true).shouldRender)
        assertFalse(active.copy(spoilerProtected = true).shouldRender)
    }

    @Test
    fun `batch router ignores prepends, suppresses live rewind backfill after clear, and caps bursts`() {
        val prepended = ChatMessageStore.Change.Prepended(listOf(ChatMessage(message = "old")))
        val routedPrepend = DanmakuBatchRouter.route(listOf(prepended))
        assertFalse(routedPrepend.shouldClear)
        assertTrue(routedPrepend.messagesToEnqueue.isEmpty())

        // LiveChatReplay emits Clear + 50 historical messages in the same drain batch on seek.
        val backfill = List(50) { ChatMessage(message = "history-$it") }
        val routedBackfill = DanmakuBatchRouter.route(
            listOf(ChatMessageStore.Change.Cleared(10), ChatMessageStore.Change.Appended(backfill, 0, 0)),
        )
        assertTrue(routedBackfill.shouldClear)
        assertTrue(routedBackfill.messagesToEnqueue.isEmpty())

        // Normal burst is capped to the newest maxBatchIntake messages.
        val burst = List(40) { ChatMessage(message = "msg-$it") }
        val routedBurst = DanmakuBatchRouter.route(
            listOf(ChatMessageStore.Change.Appended(burst, 0, 0)),
            maxBatchIntake = 12,
        )
        assertFalse(routedBurst.shouldClear)
        assertEquals(12, routedBurst.messagesToEnqueue.size)
        assertEquals("msg-28", routedBurst.messagesToEnqueue.first().message)
        assertEquals("msg-39", routedBurst.messagesToEnqueue.last().message)
    }

    @Test
    fun `disabled by default attaches zero listeners and allocates zero overlay state`() {
        val prefs = newPrefs("danmaku_off_test")
        val overlay = measuredOverlay()
        val source = FakeChatSource()
        val controller = DanmakuController(overlay, prefs)

        controller.bindChat(source, "stream:1")
        controller.setScreenVisible(true)

        assertFalse(controller.isEnabled())
        assertEquals(View.GONE, overlay.visibility)
        assertNull(source.listener)
        assertEquals(0, source.attachCount)
        assertEquals(0, overlay.activeCommentCount)
        assertEquals(0, overlay.commentBitmapUsedBytes)

        controller.release()
    }

    @Test
    fun `controller lifecycle handles enable, filter, pause, seek, stream switch, pip, minimize, spoiler shield, and release`() {
        val prefs = newPrefs("danmaku_lifecycle_test")
        prefs.edit {
            putString(C.CHAT_FILTER_USERS, "blockeduser")
            putString(C.CHAT_FILTER_PHRASES, "badword")
        }
        val overlay = measuredOverlay()
        val source = FakeChatSource()
        val controller = DanmakuController(overlay, prefs)

        controller.bindChat(source, "stream:A")
        controller.setScreenVisible(true)
        assertTrue(controller.toggleEnabled())
        assertEquals(View.VISIBLE, overlay.visibility)
        assertNotNull(source.listener)

        // Filtered messages are dropped; clean messages render and consume tracked bitmap memory.
        source.emit(
            ChatMessageStore.Change.Appended(
                listOf(
                    ChatMessage(userLogin = "blockeduser", message = "should be hidden"),
                    ChatMessage(userLogin = "okuser", message = "contains badword here"),
                    ChatMessage(userLogin = "okuser", message = "Hello ThystTV!"),
                    ChatMessage(userLogin = "viewer2", message = "Nice clutch!"),
                ),
                removedFromHead = 0,
                insertedAt = 0,
            ),
        )
        assertEquals(2, overlay.activeCommentCount)
        assertTrue(overlay.commentBitmapUsedBytes > 0)

        // Advance virtual time so the scrolling messages enter the middle of the frame,
        // then render a real preview bitmap and verify visible pixels were drawn.
        overlay.advanceForTest(2_000L)
        val previewHost = FrameLayout(RuntimeEnvironment.getApplication()).apply {
            setBackgroundColor(Color.rgb(22, 26, 36))
            addView(overlay)
            measure(
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(450, View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, 800, 450)
        }
        val rendered = createBitmap(800, 450, Bitmap.Config.ARGB_8888)
        previewHost.draw(android.graphics.Canvas(rendered))
        UiTestRender.save(previewHost, "danmaku-overlay-sample")
        var brightPixels = 0
        for (y in 0 until rendered.height / 2) {
            for (x in 0 until rendered.width) {
                if (Color.red(rendered.getPixel(x, y)) > 200) brightPixels++
            }
        }
        rendered.recycle()
        assertTrue("Expected bright danmaku text pixels on canvas, got $brightPixels", brightPixels > 100)

        // Seek clears immediately and frees comment bitmap budget.
        controller.onSeek()
        assertEquals(0, overlay.activeCommentCount)
        assertEquals(0, overlay.commentBitmapUsedBytes)

        // Pause prevents new items from spawning; resume restores intake.
        controller.setPlaybackPlaying(false)
        source.emit(ChatMessageStore.Change.Appended(listOf(ChatMessage(userLogin = "u", message = "paused msg")), 0, 0))
        assertEquals(0, overlay.activeCommentCount)

        controller.setPlaybackPlaying(true)
        source.emit(ChatMessageStore.Change.Appended(listOf(ChatMessage(userLogin = "u", message = "resumed msg")), 0, 0))
        assertEquals(1, overlay.activeCommentCount)

        // Stream switch clears previous comments.
        controller.bindChat(source, "stream:B")
        assertEquals(0, overlay.activeCommentCount)

        // PiP hides and unsubscribes.
        source.emit(ChatMessageStore.Change.Appended(listOf(ChatMessage(userLogin = "u", message = "before pip")), 0, 0))
        assertEquals(1, overlay.activeCommentCount)
        controller.setInPictureInPicture(true)
        assertEquals(View.GONE, overlay.visibility)
        assertEquals(0, overlay.activeCommentCount)
        assertNull(source.listener)

        controller.setInPictureInPicture(false)
        assertEquals(View.VISIBLE, overlay.visibility)
        assertNotNull(source.listener)

        // Minimize hides and clears.
        controller.setMinimized(true)
        assertEquals(View.GONE, overlay.visibility)
        controller.setMinimized(false)
        assertEquals(View.VISIBLE, overlay.visibility)

        // Spoiler Shield hides and clears.
        controller.setSpoilerProtected(true)
        assertEquals(View.GONE, overlay.visibility)
        assertNull(source.listener)
        controller.setSpoilerProtected(false)
        assertEquals(View.VISIBLE, overlay.visibility)

        // Release tears down cleanly.
        controller.release()
        assertEquals(View.GONE, overlay.visibility)
        assertNull(source.listener)
        assertEquals(0, overlay.activeCommentCount)
        assertEquals(0, overlay.commentBitmapUsedBytes)
    }

    @Test
    fun `emote cache and comment bitmap budget strictly enforce memory caps`() {
        // 32x32 ARGB_8888 = 4096 bytes each. Cap at 10_000 bytes => at most 2 bitmaps retained.
        val cache = DanmakuEmoteCache(maxBytes = 10_000)
        repeat(10) { i ->
            val bmp = createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            assertTrue(cache.put("emote-$i", bmp))
            assertTrue("cache exceeded maxBytes: ${cache.currentBytes}", cache.currentBytes <= cache.maxBytes)
        }
        assertEquals(2, cache.entryCount)

        // Oversized single bitmap is rejected cleanly.
        val huge = createBitmap(128, 128, Bitmap.Config.ARGB_8888) // 65536 bytes > 10_000
        assertFalse(cache.put("huge", huge))
        cache.clear()
        assertEquals(0, cache.currentBytes)
        assertEquals(0, cache.entryCount)

        // Comment bitmap budget enforces exact accounting.
        val budget = DanmakuCommentBitmapBudget(maxBytes = 10_000)
        assertTrue(budget.tryAcquire(6_000))
        assertFalse(budget.tryAcquire(5_000))
        assertEquals(6_000, budget.usedBytes)
        budget.release(6_000)
        assertEquals(0, budget.usedBytes)
        assertTrue(budget.tryAcquire(10_000))
        budget.reset()
        assertEquals(0, budget.usedBytes)
    }
}
