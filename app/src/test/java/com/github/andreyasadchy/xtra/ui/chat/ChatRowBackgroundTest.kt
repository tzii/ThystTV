package com.github.andreyasadchy.xtra.ui.chat

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.chat.ChannelPointReward
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.ui.UiTestRender
import com.google.android.material.color.MaterialColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
@Config(application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ChatRowBackgroundTest {
    private val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.BaseDarkTheme)
    private val store = ChatMessageStore().apply {
        append(ChatMessage(message = "first"))
        append(ChatMessage(userName = "Chatter", color = "#3366CC", message = "second"))
        drain()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = [34], qualifiers = "w360dp-mdpi")
    fun `portrait chat keeps the same layout with alternating backgrounds`() {
        store.clear()
        store.append(ChatMessage(userName = "Alice", color = "#CC5577", message = "Which map is next?"))
        store.append(ChatMessage(userName = "Rowan", color = "#3366CC", message = "That last round was so close, I had to go back and watch it again."))
        store.append(ChatMessage(userName = "Lee", color = "#319774", message = "Two seconds left!"))
        store.append(ChatMessage(userName = "Alice", color = "#CC5577", message = "What a finish"))
        store.drain()
        for ((name, theme) in listOf("light" to R.style.BaseLightTheme, "dark" to R.style.BaseDarkTheme)) {
            val adapter = adapter(name == "light")
            val rows = LinearLayout(ContextThemeWrapper(context, theme)).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(MaterialColors.getColor(this, android.R.attr.colorBackground))
            }
            val holders = List(adapter.itemCount) { adapter.onCreateViewHolder(rows, 0).also { rows.addView(it.itemView) } }
            fun render(enabled: Boolean): Int {
                adapter.alternatingBackgrounds = enabled
                holders.forEachIndexed { index, holder -> adapter.onBindViewHolder(holder, index) }
                rows.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                rows.layout(0, 0, 360, rows.measuredHeight)
                UiTestRender.save(rows, "chat-$name-alternating-$enabled")
                return rows.height
            }
            assertEquals(render(false), render(true))
        }
    }

    @Test fun `recycled rows clear shading and floating chat keeps its own surface`() {
        for (light in listOf(false, true)) {
            val adapter = adapter(light)
            val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
            fun background(row: Int): Int? {
                adapter.onBindViewHolder(holder, row)
                return (holder.textView.background as? ColorDrawable)?.color
            }
            assertNull(background(1))
            val original = holder.textView.text.toString()
            fun usernameColor() = (holder.textView.text as Spanned)
                .getSpans(0, 1, ForegroundColorSpan::class.java).single().foregroundColor
            val originalColor = usernameColor()
            adapter.alternatingBackgrounds = true
            val shade = if (light) 0x0D000000 else 0x10FFFFFF
            assertEquals(shade, background(1))
            assertEquals(original, holder.textView.text.toString())
            assertEquals(originalColor, usernameColor())
            assertNull(background(0))
            adapter.setOverlayStyle(ChatOverlayStyle(ChatOverlayStyle.Treatment.HALO, false, 1f, false), true)
            assertNull(background(1))
            adapter.setOverlayStyle(null, true)
            assertEquals(shade, background(1))
            adapter.alternatingBackgrounds = false
            assertNull(background(1))
        }
    }

    @Test fun `missed shares the mention and sender rules and a toggle rebinds retained rows`() {
        val adapter = adapter(false)
        fun mentions(text: String, login: String = "other") =
            adapter.matchesMissed(ChatMessage(userId = "1", userLogin = login, message = text))
        assertTrue(mentions("hi @VIEWER!"))
        assertTrue(mentions("Viewer, welcome!"))
        assertTrue(mentions("@viewer_2,@ViEwEr!"))
        assertFalse(mentions("@viewer_2"))
        assertFalse(mentions("@otherVIEWER"))
        assertFalse(mentions("viewers"))
        assertFalse(mentions("reviewer"))
        assertFalse(mentions("@viewer", "vIeWeR"))
        assertFalse(mentions("@viewer", "Viewer"))
        assertFalse(mentions("https://example.com/viewer"))
        var changed = 0
        adapter.registerAdapterDataObserver(object : androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) { changed += itemCount }
        })
        adapter.highlights = ChatMessageMatcher("Other", null)
        assertTrue(mentions("hi"))
        adapter.highlights = null
        assertFalse(mentions("hi"))
        assertEquals(2 * store.messages.size, changed)
    }

    @Test fun `message highlights win over the alternating background`() {
        val adapter = adapter(false).apply { alternatingBackgrounds = true }
        val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
        for ((message, color) in listOf(
            ChatMessage(message = "hello", isFirst = true) to R.color.chatMessageFirst,
            ChatMessage(message = "hello", reward = ChannelPointReward(id = "1")) to R.color.chatMessageReward,
            ChatMessage(message = "hello", systemMsg = "notice") to R.color.chatMessageNotice,
            ChatMessage(message = "@viewer", userId = "1", userLogin = "other") to R.color.chatMessageMention,
        )) {
            store.messages[1] = message
            adapter.onBindViewHolder(holder, 1)
            assertEquals(context.getColor(color), (holder.textView.background as ColorDrawable).color)
        }
    }

    @Test fun `highlighted chat stands out and clears again on reuse`() {
        val adapter = adapter(false).apply { alternatingBackgrounds = true }
        val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
        fun background(message: ChatMessage): Drawable? {
            store.messages[1] = message
            adapter.onBindViewHolder(holder, 1)
            return holder.textView.background
        }
        val byUser = ChatMessage(userLogin = "Friend", message = "hi")
        val byPhrase = ChatMessage(userLogin = "other", message = "GOOD game!")
        assertTrue("off by default", background(byUser) is ColorDrawable)

        adapter.highlights = ChatMessageMatcher("@friend", "good game")
        val padding = holder.textView.paddingLeft
        assertTrue(background(byUser) is ChatHighlightBackground)
        assertTrue(background(byPhrase) is ChatHighlightBackground)
        assertEquals("the bar must not move the text", padding, holder.textView.paddingLeft)
        assertEquals("other rows keep their shading", 0x10FFFFFF, (background(ChatMessage(userLogin = "other", message = "goodness")) as ColorDrawable).color)
        assertFalse("notices are not chat", background(ChatMessage(userLogin = "friend", systemMsg = "Subscribed")) is ChatHighlightBackground)

        val themeAccent = (background(byUser) as ChatHighlightBackground).accent
        adapter.setOverlayStyle(ChatOverlayStyle(ChatOverlayStyle.Treatment.HALO, false, 1f, false), true)
        assertNotEquals(themeAccent, (background(byUser) as ChatHighlightBackground).accent)
        adapter.setOverlayStyle(null, true)
        adapter.highlights = null
        assertTrue(background(byUser) is ColorDrawable)
    }

    @Test fun `mentions, first messages, rewards and notices win over a highlight`() {
        val adapter = adapter(false).apply { highlights = ChatMessageMatcher(null, "hello") }
        val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
        for ((message, color) in listOf(
            ChatMessage(message = "hello", isFirst = true) to R.color.chatMessageFirst,
            ChatMessage(message = "hello", reward = ChannelPointReward(id = "1")) to R.color.chatMessageReward,
            ChatMessage(message = "hello", systemMsg = "notice") to R.color.chatMessageNotice,
            ChatMessage(message = "hello @viewer", userId = "1", userLogin = "other") to R.color.chatMessageMention,
        )) {
            store.messages[1] = message
            adapter.onBindViewHolder(holder, 1)
            assertEquals(context.getColor(color), (holder.textView.background as ColorDrawable).color)
        }
    }

    @Test
    @Config(sdk = [34])
    fun `highlights are visible and readable in every theme`() {
        for ((name, rows) in highlightedChats()) {
            val surface = (rows.background as ColorDrawable).color
            val row = rows.getChildAt(1) as TextView
            val accent = (row.background as ChatHighlightBackground).accent
            val tinted = ColorUtils.compositeColors(ChatHighlightBackground.tint(accent), surface)
            val text = ColorUtils.compositeColors(row.currentTextColor, tinted)
            assertTrue("$name text", ColorUtils.calculateContrast(text, tinted) >= 4.5)
            assertTrue("$name bar", ColorUtils.calculateContrast(accent, surface) >= 3)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = [34], qualifiers = "w360dp-mdpi")
    fun `the highlight bar is drawn at the start edge in every theme`() {
        for ((name, rows) in highlightedChats()) {
            rows.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            rows.layout(0, 0, 360, rows.measuredHeight)
            UiTestRender.save(rows, "chat-highlight-$name")
            val row = rows.getChildAt(1)
            val accent = (row.background as ChatHighlightBackground).accent
            val bitmap = Bitmap.createBitmap(rows.width, rows.height, Bitmap.Config.ARGB_8888)
            rows.draw(Canvas(bitmap))
            val middle = (row.top + row.bottom) / 2
            assertEquals(name, accent, bitmap.getPixel(1, middle))
            assertNotEquals(name, accent, bitmap.getPixel(4, middle))
        }
    }

    private fun highlightedChats(): Map<String, LinearLayout> {
        store.clear()
        store.append(ChatMessage(userName = "Alice", color = "#CC5577", message = "Which map is next?"))
        store.append(ChatMessage(userName = "Friend", userLogin = "friend", color = "#3366CC", message = "That last round was so close, I had to go back and watch it again."))
        store.append(ChatMessage(userName = "Lee", color = "#319774", message = "Two seconds left!"))
        store.drain()
        return mapOf(
            "dark" to R.style.BaseDarkTheme, "light" to R.style.BaseLightTheme,
            "amoled" to R.style.BaseAmoledTheme, "blue" to R.style.BaseBlueTheme,
            "dark-m2" to R.style.AppCompatDarkTheme, "light-m2" to R.style.AppCompatLightTheme,
            "amoled-m2" to R.style.AppCompatAmoledTheme, "blue-m2" to R.style.AppCompatBlueTheme,
        ).mapValues { (name, theme) ->
            val adapter = adapter(name.startsWith("light")).apply {
                alternatingBackgrounds = true
                highlights = ChatMessageMatcher("friend", null)
            }
            LinearLayout(ContextThemeWrapper(RuntimeEnvironment.getApplication(), theme)).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(MaterialColors.getColor(this, android.R.attr.colorBackground))
                repeat(adapter.itemCount) { row ->
                    adapter.onCreateViewHolder(this, 0).also { addView(it.itemView); adapter.onBindViewHolder(it, row) }
                }
            }
        }
    }

    private fun adapter(light: Boolean) = ChatAdapter(
        messages = store.messages, isAlternateRow = store::isAlternateRow,
        localTwitchEmotes = emptyList(), thirdPartyEmotes = EmoteNameIndex(),
        globalBadges = emptyList(), channelBadges = emptyList(), cheerEmotes = emptyList(),
        namePaints = emptyList(), stvBadges = emptyList(), personalEmoteSets = emptyMap(), stvUsers = emptyMap(),
        enableTimestamps = false, timestampFormat = null, firstMsgVisibility = 1, firstChatMsg = "",
        redeemedChatMsg = "", redeemedNoMsg = "", rewardChatMsg = "", replyMessage = "",
        useRandomColors = false, useReadableColors = true, isLightTheme = light, nameDisplay = null,
        useBoldNames = false, showNamePaints = false, showStvBadges = false, showPersonalEmotes = false,
        showSystemMessageEmotes = false, chatUrl = null, getEmoteBytes = null, messageTextSize = 14f,
        emoteSize = 24, badgeSize = 18, emoteQuality = "1", animateGifs = false, enableOverlayEmotes = false,
        translateMessage = { _, _ -> }, showLanguageDownloadDialog = { _, _ -> }, channelId = null,
        loggedInUser = "viewer", messageClickListener = null, replyClickListener = null, imageClickListener = null,
    )
}
