package com.github.andreyasadchy.xtra.ui.danmaku

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import coil3.asImage
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.ImageResult
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import com.github.andreyasadchy.xtra.ui.UiTestRender
import com.github.andreyasadchy.xtra.ui.chat.ChatMessageStore
import com.github.andreyasadchy.xtra.util.C
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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

    @Test
    fun `emote loader decodes offline local bytes off UI thread behind deduplication and bounds waiter map to 48`() {
        val context = RuntimeEnvironment.getApplication()
        val cache = DanmakuEmoteCache()
        val localReadCount = AtomicInteger(0)
        val localReadThread = AtomicReference<Thread?>(null)
        val localReadDone = CompletableDeferred<Unit>()
        val enqueuedCount = AtomicInteger(0)

        val neverCompletingDisposable = object : Disposable {
            override var isDisposed: Boolean = false
            override val job: Deferred<ImageResult>
                get() = CompletableDeferred()
            override fun dispose() {
                isDisposed = true
            }
        }

        val loader = DanmakuEmoteLoader(
            context = context,
            cache = cache,
            getLocalEmoteBytes = { _, _ ->
                localReadThread.set(Thread.currentThread())
                localReadCount.incrementAndGet()
                localReadDone.complete(Unit)
                byteArrayOf(1, 2, 3, 4)
            },
            ioDispatcher = Dispatchers.IO,
            mainDispatcher = Dispatchers.Default,
            enqueueRequest = {
                enqueuedCount.incrementAndGet()
                neverCompletingDisposable
            },
        )

        val localRef = DanmakuEmoteRef(
            key = "local-1",
            url = null,
            localData = 10L to 20,
            localChatUrl = "/tmp/offline-chat.json",
            isThirdParty = false,
        )
        // Duplicate calls for the same local emote must deduplicate before reading the file again.
        assertNull(loader.getOrLoad(localRef, 32) {})
        assertNull(loader.getOrLoad(localRef, 32) {})
        runBlocking { withTimeout(5_000) { localReadDone.await() } }
        assertNotNull(localReadThread.get())
        assertTrue(
            "Local emote file I/O must run off the main thread",
            localReadThread.get() !== Looper.getMainLooper().thread,
        )
        assertEquals(1, localReadCount.get())

        // Fill up past the 48-request cap with unique remote and local keys.
        for (i in 1..80) {
            val remoteRef = DanmakuEmoteRef(
                key = "remote-$i",
                url = "https://example.test/emote-$i.png",
                isThirdParty = false,
            )
            loader.getOrLoad(remoteRef, 32) {}
        }
        assertEquals(DanmakuEmoteLoader.MAX_CONCURRENT_LOADS, loader.inFlightCount)
        assertEquals(
            "Waiter map keys must be strictly bounded to MAX_CONCURRENT_LOADS",
            DanmakuEmoteLoader.MAX_CONCURRENT_LOADS,
            loader.waiterKeyCount,
        )

        // Additional local emote past the 48 cap must NOT trigger file I/O or grow waiter map.
        val cappedLocalRef = DanmakuEmoteRef(
            key = "local-capped",
            url = null,
            localData = 30L to 40,
            localChatUrl = "/tmp/offline-chat.json",
            isThirdParty = false,
        )
        loader.getOrLoad(cappedLocalRef, 32) {}
        Thread.sleep(50)
        assertEquals(1, localReadCount.get())
        assertEquals(DanmakuEmoteLoader.MAX_CONCURRENT_LOADS, loader.waiterKeyCount)

        loader.release()
        assertEquals(0, loader.inFlightCount)
        assertEquals(0, loader.waiterKeyCount)
    }

    @Test
    fun `a wide late emote keeps its lane clear of a following comment until it exits`() {
        val overlay = measuredOverlay(width = 800, height = 450)
        overlay.configure(DanmakuSettings(enabled = true, maxLanes = 1, opacityPercent = 100))
        val ref = DanmakuEmoteRef(key = "wide", url = null)
        overlay.enqueueMessage(DanmakuMessage("first", null, null, listOf(DanmakuSegment.Emote(ref, "i"))))
        // The narrow fallback alone would already allow the next comment to enter.
        overlay.advanceForTest(400)
        overlay.enqueueMessage(DanmakuMessage("next", null, null, listOf(DanmakuSegment.Text("Hi"))))
        assertEquals(1, overlay.pendingCommentCount)
        val height = DanmakuRasterizer(overlay.resources.displayMetrics).metrics.emoteHeightPx
        val emote = createBitmap(height * 4, height).apply { eraseColor(Color.GREEN) }
        assertTrue(overlay.putCachedEmoteForTest(ref.key, emote))
        overlay.notifyEmoteLoadedForTest(ref.key)

        overlay.advanceForTest(1_000)
        assertEquals(2, overlay.activeCommentCount)
        val frame = createBitmap(800, 450)
        overlay.draw(android.graphics.Canvas(frame))
        var left = frame.width
        var right = -1
        var follower = frame.width
        for (y in 0 until 100) {
            for (x in 0 until frame.width) {
                val color = frame.getPixel(x, y)
                if (Color.green(color) > 200 && Color.red(color) < 50) {
                    left = minOf(left, x)
                    right = maxOf(right, x)
                } else if (Color.red(color) > 200) {
                    follower = minOf(follower, x)
                }
            }
        }
        assertTrue("The whole emote must fit", right - left + 1 >= emote.width - 1)
        assertTrue("The next comment must be visible after the gap", follower in (right + 24) until frame.width)
        // At this viewport the transit takes 4,550 ms. Just before expiry only the tail remains.
        overlay.advanceForTest(3_100)
        frame.eraseColor(Color.TRANSPARENT)
        overlay.draw(android.graphics.Canvas(frame))
        assertTrue("The emote must scroll off the left edge", (0 until 100).any { y -> frame.getPixel(0, y) == Color.GREEN })
        overlay.advanceForTest(100)
        assertEquals(1, overlay.activeCommentCount)
        overlay.release()
    }

    @Test
    fun `a height increase keeps two moving comments inside their original pixel bounds`() {
        val overlay = measuredOverlay(width = 800, height = 220)
        overlay.configure(DanmakuSettings(enabled = true, maxLanes = 1, opacityPercent = 100))
        val ref = DanmakuEmoteRef(key = "resize", url = null)
        overlay.enqueueMessage(DanmakuMessage("first", null, null, listOf(
            DanmakuSegment.Text("A long message in motion"), DanmakuSegment.Emote(ref, "i"),
        )))
        overlay.advanceForTest(1_500)
        overlay.enqueueMessage(DanmakuMessage("second", null, null, listOf(DanmakuSegment.Text("Following message"))))
        overlay.advanceForTest(500)
        assertEquals(2, overlay.activeCommentCount)

        fun frame(): Bitmap = createBitmap(800, 220).also { overlay.draw(android.graphics.Canvas(it)) }
        val before = frame()
        assertTrue((0 until before.width).any { x -> (0 until 70).any { y -> before.getPixel(x, y) != 0 } })
        overlay.layout(0, 0, 800, 450)
        assertTrue("Active text must keep its scheduled geometry", before.sameAs(frame()))
        val emote = createBitmap(44, 16).apply { eraseColor(Color.GREEN) }
        assertTrue(overlay.putCachedEmoteForTest(ref.key, emote))
        overlay.notifyEmoteLoadedForTest(ref.key)
        val loaded = frame()
        val right = (0 until loaded.width).last { x -> (0 until 70).any { y -> loaded.getPixel(x, y) == Color.GREEN } }
        val follower = ((right + 1) until loaded.width).first { x ->
            (0 until 70).any { y -> Color.red(loaded.getPixel(x, y)) > 200 }
        }
        assertTrue("Delayed emote and follower retain a full gap", follower - right >= 24)
        overlay.advanceForTest(2_550)
        assertEquals(1, overlay.activeCommentCount)
        overlay.release()
    }

    @Test
    fun `queued pending comments re-rasterize with loaded emotes instead of staying raw text`() {
        val overlay = measuredOverlay(width = 800, height = 450)
        overlay.visibility = View.VISIBLE
        overlay.configure(DanmakuSettings(enabled = true, maxLanes = 1))

        // First comment occupies the only lane.
        overlay.enqueueMessage(
            DanmakuMessage(
                id = "m1",
                authorPrefix = "u1: ",
                authorColorHex = null,
                segments = listOf(DanmakuSegment.Text("blocking lane zero right now")),
            ),
        )
        assertEquals(1, overlay.activeCommentCount)

        // Second comment contains an uncached emote and is queued in pending while lane 0 is busy.
        val emoteRef = DanmakuEmoteRef(key = "twitch:25", url = null, isThirdParty = false)
        overlay.enqueueMessage(
            DanmakuMessage(
                id = "m2",
                authorPrefix = null,
                authorColorHex = null,
                segments = listOf(DanmakuSegment.Emote(ref = emoteRef, fallbackText = "Kappa")),
            ),
        )
        assertEquals(1, overlay.pendingCommentCount)
        val beforeBitmap = overlay.pendingBitmapsForTest().single()
        assertNotNull(beforeBitmap)

        // Emote finishes loading while comment is still pending -> pending comment must be re-rasterized!
        val emoteBitmap = createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        assertTrue(overlay.putCachedEmoteForTest(emoteRef.key, emoteBitmap))
        overlay.notifyEmoteLoadedForTest(emoteRef.key)

        val afterBitmap = overlay.pendingBitmapsForTest().single()
        assertNotNull(afterBitmap)
        assertNotSame("Pending comment bitmap must be regenerated when emote finishes loading", beforeBitmap, afterBitmap)

        // Verify the regenerated pending bitmap actually drew the green emote pixels.
        var greenPixels = 0
        for (y in 0 until afterBitmap!!.height) {
            for (x in 0 until afterBitmap.width) {
                val px = afterBitmap.getPixel(x, y)
                if (Color.green(px) > 200 && Color.red(px) < 50) greenPixels++
            }
        }
        assertTrue("Expected loaded emote pixels in re-rasterized queued comment, got $greenPixels", greenPixels > 50)
        overlay.release()
    }

    @Test
    fun `toggling danmaku off releases emote cache and active comment bitmaps cleanly`() {
        val prefs = newPrefs("danmaku_toggle_off_release_test")
        val overlay = measuredOverlay()
        val source = FakeChatSource()
        val controller = DanmakuController(overlay, prefs)

        controller.bindChat(source, "stream:1")
        controller.setScreenVisible(true)
        assertTrue(controller.toggleEnabled())

        source.emit(
            ChatMessageStore.Change.Appended(
                listOf(ChatMessage(userLogin = "viewer", message = "Hello cache test")),
                removedFromHead = 0,
                insertedAt = 0,
            ),
        )
        val cachedEmote = createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        assertTrue(overlay.putCachedEmoteForTest("emote-cached", cachedEmote))
        assertEquals(1, overlay.activeCommentCount)
        assertTrue(overlay.commentBitmapUsedBytes > 0)
        assertTrue(overlay.emoteCacheBytes > 0)
        assertTrue(overlay.isOverlayInitialized)

        // Toggle Danmaku OFF -> must clear active comments AND release emote cache completely.
        assertFalse(controller.toggleEnabled())
        assertEquals(View.GONE, overlay.visibility)
        assertNull(source.listener)
        assertEquals(0, overlay.activeCommentCount)
        assertEquals(0, overlay.commentBitmapUsedBytes)
        assertEquals(0, overlay.emoteCacheBytes)
        assertFalse(overlay.isOverlayInitialized)

        // Toggling back ON re-initializes cleanly and renders new comments.
        assertTrue(controller.toggleEnabled())
        assertEquals(View.VISIBLE, overlay.visibility)
        source.emit(
            ChatMessageStore.Change.Appended(
                listOf(ChatMessage(userLogin = "viewer", message = "Back on!")),
                removedFromHead = 0,
                insertedAt = 0,
            ),
        )
        assertEquals(1, overlay.activeCommentCount)
        controller.release()
    }

    @Test
    fun `multiple queued comments sharing one emote key coalesce into a single refresh callback`() {
        val context = RuntimeEnvironment.getApplication()
        val cache = DanmakuEmoteCache()
        val enqueuedRequests = mutableListOf<ImageRequest>()
        val refreshCount = AtomicInteger(0)

        val pendingDisposable = object : Disposable {
            override var isDisposed: Boolean = false
            override val job: Deferred<ImageResult>
                get() = CompletableDeferred()
            override fun dispose() {
                isDisposed = true
            }
        }

        val loader = DanmakuEmoteLoader(
            context = context,
            cache = cache,
            ioDispatcher = Dispatchers.Unconfined,
            mainDispatcher = Dispatchers.Unconfined,
            enqueueRequest = { request ->
                enqueuedRequests.add(request)
                pendingDisposable
            },
        )

        val sharedEmote = DanmakuEmoteRef(
            key = "twitch:shared-kappa",
            url = "https://example.test/kappa.png",
            isThirdParty = false,
        )
        repeat(16) {
            assertNull(loader.getOrLoad(sharedEmote, 32) { refreshCount.incrementAndGet() })
        }

        assertEquals(1, enqueuedRequests.size)
        assertEquals(1, loader.inFlightCount)
        assertEquals(1, loader.waiterKeyCount)

        val loadedBitmap = createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        enqueuedRequests.single().target?.onSuccess(loadedBitmap.asImage())

        assertEquals(
            "16 comments sharing one emote key must coalesce into exactly 1 refresh callback",
            1,
            refreshCount.get(),
        )
        assertNotNull(cache.get(sharedEmote.key))
        assertEquals(0, loader.inFlightCount)
        assertEquals(0, loader.waiterKeyCount)

        loader.release()
    }
}
