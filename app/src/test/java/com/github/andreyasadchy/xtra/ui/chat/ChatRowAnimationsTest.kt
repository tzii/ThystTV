package com.github.andreyasadchy.xtra.ui.chat

import android.app.Activity
import android.app.Application
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.SuccessResult
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.Emote
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@OptIn(DelicateCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ChatRowAnimationsTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup()
    private val context = ContextThemeWrapper(activity.get(), R.style.BaseDarkTheme)
    private val messages = mutableListOf<ChatMessage>()
    /** Emotes finish loading when the test says so. */
    private val loads = mutableMapOf<String, CompletableDeferred<FakeEmote>>()

    @Before fun setup() {
        SingletonImageLoader.setUnsafe(
            ImageLoader.Builder(context)
                .coroutineContext(Dispatchers.Main.immediate)
                .components {
                    add(Interceptor { chain ->
                        SuccessResult(load(chain.request.data as String).await().asImage(), chain.request, DataSource.NETWORK)
                    })
                }.build()
        )
    }

    @After fun teardown() {
        SingletonImageLoader.reset()
        activity.pause().stop().destroy()
    }

    private fun load(name: String) = loads.getOrPut(name) { CompletableDeferred() }

    private fun finish(name: String) = FakeEmote().also {
        load(name).complete(it)
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun list(vararg texts: String): Pair<RecyclerView, ChatAdapter> {
        texts.mapTo(messages) { ChatMessage(message = it) }
        val adapter = adapter()
        val list = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            itemAnimator = null
            this.adapter = adapter
        }
        activity.get().setContentView(list)
        layout(list)
        return list to adapter
    }

    private fun layout(list: RecyclerView) {
        idle()
        list.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
        list.layout(0, 0, 400, 400)
        idle()
    }

    @Test fun `an emote on screen animates once it loads`() {
        list("one")
        assertTrue(finish("one").isRunning)
    }

    @Test fun `an emote that loads after its message was evicted never starts`() {
        val (list, adapter) = list("one", "two")
        messages.removeAt(0)
        adapter.notifyItemRemoved(0)
        layout(list)

        assertEquals(0, finish("one").starts)
        assertTrue(finish("two").isRunning)
    }

    @Test fun `an emote stops when its message is evicted`() {
        val (list, adapter) = list("one", "two")
        val one = finish("one")
        val two = finish("two")
        messages.removeAt(0)
        adapter.notifyItemRemoved(0)
        layout(list)

        assertFalse(one.isRunning)
        assertTrue(two.isRunning)
        assertEquals("rows that stay are not restarted", 1, two.starts)
    }

    @Test fun `a row that changes message in place stops the old emote`() {
        val (list, adapter) = list("one")
        val one = finish("one")
        messages[0] = ChatMessage(message = "two")
        adapter.onBindViewHolder(list.findViewHolderForAdapterPosition(0) as ChatAdapter.ViewHolder, 0)

        assertFalse(one.isRunning)
        assertTrue(finish("two").isRunning)
    }

    @Test fun `a row bound off screen waits until it is attached`() {
        messages += ChatMessage(message = "one")
        val adapter = adapter()
        val holder = adapter.onCreateViewHolder(RecyclerView(context).apply { layoutManager = LinearLayoutManager(context) }, 0)
        val emote = FakeEmote().also { load("one").complete(it) }
        adapter.onBindViewHolder(holder, 0)
        idle()
        assertEquals(0, emote.starts)

        activity.get().setContentView(holder.textView)
        adapter.onViewAttachedToWindow(holder)
        assertTrue(emote.isRunning)
        adapter.onViewDetachedFromWindow(holder)
        assertFalse(emote.isRunning)
    }

    @Test fun `emotes loading while the chat is paused start when it resumes`() {
        val (list, adapter) = list("one")
        adapter.setAnimationsPaused(list, true)
        val one = finish("one")
        assertEquals(0, one.starts)
        adapter.setAnimationsPaused(list, false)
        assertTrue(one.isRunning)
    }

    @Test fun `every layer of a stacked emote follows its row`() {
        val (list, _) = list("one two")
        val one = finish("one")
        val two = finish("two")
        assertTrue(one.isRunning && two.isRunning)
        list.adapter = null
        assertFalse(one.isRunning || two.isRunning)
    }

    private class FakeEmote : Drawable(), Animatable {
        var starts = 0
        private var running = false
        override fun start() { starts++; running = true }
        override fun stop() { running = false }
        override fun isRunning() = running
        override fun getIntrinsicWidth() = 24
        override fun getIntrinsicHeight() = 24
        override fun draw(canvas: Canvas) = Unit
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private fun adapter() = ChatAdapter(
        messages = messages, isAlternateRow = { false }, localTwitchEmotes = emptyList(),
        thirdPartyEmotes = EmoteNameIndex().apply {
            rebuild(listOf(Emote(name = "one", url1x = "one", isAnimated = true), Emote(name = "two", url1x = "two", isAnimated = true, isOverlayEmote = true)))
        },
        globalBadges = emptyList(), channelBadges = emptyList(), cheerEmotes = emptyList(),
        namePaints = emptyList(), stvBadges = emptyList(), personalEmoteSets = emptyMap(), stvUsers = emptyMap(),
        enableTimestamps = false, timestampFormat = null, firstMsgVisibility = 1, firstChatMsg = "",
        redeemedChatMsg = "", redeemedNoMsg = "", rewardChatMsg = "", replyMessage = "",
        useRandomColors = false, useReadableColors = true, isLightTheme = false, nameDisplay = null,
        useBoldNames = false, showNamePaints = false, showStvBadges = false, showPersonalEmotes = false,
        showSystemMessageEmotes = false, chatUrl = null, getEmoteBytes = null, messageTextSize = 14f,
        emoteSize = 24, badgeSize = 18, emoteQuality = "1", animateGifs = true, enableOverlayEmotes = true,
        translateMessage = { _, _ -> }, showLanguageDownloadDialog = { _, _ -> }, channelId = null,
        loggedInUser = null, messageClickListener = null, replyClickListener = null, imageClickListener = null,
    )
}
