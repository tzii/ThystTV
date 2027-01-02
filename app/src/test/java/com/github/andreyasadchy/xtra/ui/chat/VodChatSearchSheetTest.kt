package com.github.andreyasadchy.xtra.ui.chat

import android.app.Application
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentChatBinding
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.ui.UiTestRender
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [34], qualifiers = "w360dp-mdpi")
class VodChatSearchSheetTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var limit: Long? = null
    private val search = VodChatSearch(scope, { ChatDisplayFilter(null, null) }, Dispatchers.Main).apply {
        spoilerLimitMs = { limit }
        durationMs = { 7_200_000 }
        setArchive(VodChatArchive(listOf(
            ChatMessage(id = "1", userLogin = "rowan", userName = "Rowan", message = "That clutch was unreal", timestamp = 754_000),
            ChatMessage(id = "2", userLogin = "lee", message = "clutch or kick", timestamp = 3_753_000),
            ChatMessage(id = "3", userLogin = "river", message = "hello", timestamp = 4_000_000),
        ), 0))
    }
    private val backStack = mutableListOf<String>()
    private val dispatcher = OnBackPressedDispatcher { backStack += "activity" }.apply {
        addCallback(object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { backStack += "player" }
        })
    }
    private val seeks = mutableListOf<Long>()

    private fun createChat(theme: Int = R.style.BaseDarkTheme): Pair<FragmentChatBinding, VodChatSearchSheet> {
        val chat = FragmentChatBinding.inflate(LayoutInflater.from(ContextThemeWrapper(RuntimeEnvironment.getApplication(), theme)))
        MissedChatSheet(chat)
        val sheet = VodChatSearchSheet(chat, search, dispatcher::addCallback) { seeks.add(it) }
        scope.launch { search.state.collect(sheet::render) }
        chat.vodChatSearch.visibility = View.VISIBLE
        return chat to sheet
    }

    private fun settle(chat: FragmentChatBinding, width: Int = 360, height: Int = 480) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        chat.root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        chat.root.layout(0, 0, width, height)
    }

    private val FragmentChatBinding.rows get() = vodChatSearchSheet.chatSearchResults
    private val FragmentChatBinding.status get() = vodChatSearchSheet.chatSearchStatus.text.toString()

    @After fun tearDown() = scope.cancel()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `searching and tapping a match seeks, and the list stays for the next one`() {
        for ((theme, name) in listOf(R.style.BaseDarkTheme to "dark", R.style.BaseLightTheme to "light")) {
            val (chat, sheet) = createChat(theme)
            settle(chat)
            UiTestRender.save(chat.root, "vod-search-button-$name")
            chat.vodChatSearch.performClick()
            assertEquals(View.INVISIBLE, chat.chatContentColumn.visibility)
            chat.vodChatSearchSheet.chatSearchQuery.setText("Clutch")
            for ((width, height) in listOf(360 to 480, 300 to 320, 600 to 250)) {
                settle(chat, width, height)
                assertEquals(2, chat.rows.childCount)
                assertTrue(chat.vodChatSearchSheet.chatSearchClose.right <= width)
                UiTestRender.save(chat.root, "vod-search-$name-$width")
            }
            assertEquals("2 messages", chat.status)
            assertEquals("1:02:33", chat.rows.getChildAt(1).findViewById<TextView>(R.id.momentTime).text.toString())
            seeks.clear()
            for (row in listOf(1, 0, 0)) chat.rows.getChildAt(row).performClick()
            assertEquals(listOf(3_753_000L, 754_000L, 754_000L), seeks)
            assertTrue(search.isOpen.value)
            sheet.close()
        }
    }

    @Test fun `Back closes the open sheet first and only while it is visible`() {
        val (chat, sheet) = createChat()
        dispatcher.onBackPressed()
        assertEquals(listOf("player"), backStack)
        sheet.open()
        dispatcher.onBackPressed()
        assertEquals("The sheet took this press", listOf("player"), backStack)
        assertFalse(search.isOpen.value)
        assertEquals(View.VISIBLE, chat.chatContentColumn.visibility)
        dispatcher.onBackPressed()
        sheet.open()
        // Minimized or hidden: the chat fragment stays started, and Back is no longer the sheet's.
        chat.root.onChatHidden?.invoke()
        dispatcher.onBackPressed()
        assertEquals(listOf("player", "player", "player"), backStack)
        sheet.close()
        assertFalse(sheet.back.isEnabled)
    }

    @Test fun `hiding chat still closes the Missed sheet`() {
        val (chat, _) = createChat()
        chat.missed.performClick()
        assertEquals(View.VISIBLE, chat.missedSheet.root.visibility)
        chat.root.onChatHidden?.invoke()
        assertEquals(View.GONE, chat.missedSheet.root.visibility)
    }

    @Test fun `a recreated view keeps the query but does not open over hidden chat`() {
        val (_, sheet) = createChat()
        sheet.open()
        search.setQuery("clutch")
        val (next, _) = createChat()
        settle(next)
        assertEquals("clutch", next.vodChatSearchSheet.chatSearchQuery.text.toString())
        // Not attached to a window, so not shown either.
        assertEquals(View.GONE, next.vodChatSearchSheet.root.visibility)
        assertFalse(search.isOpen.value)
        next.vodChatSearch.performClick()
        settle(next)
        assertEquals(2, next.rows.childCount)
    }

    @Test fun `spoiler protection shows no later match and explains why`() {
        limit = 1_000_000
        val (chat, sheet) = createChat()
        sheet.open()
        settle(chat)
        assertEquals(chat.root.context.getString(R.string.vod_chat_search_prompt_spoilers), chat.status)
        search.setQuery("clutch")
        settle(chat)
        assertEquals(1, chat.rows.childCount)
        assertEquals("1 message", chat.status)
        // Playback went back after the row was drawn.
        limit = 500_000
        chat.rows.getChildAt(0).performClick()
        assertTrue(seeks.isEmpty())
        // What a seek does. The very next frame must not have the row, with no time for a list diff.
        sheet.onLimitChanged()
        assertEquals(0, chat.rows.adapter!!.itemCount)
        assertEquals(chat.root.context.getString(R.string.vod_chat_search_none_spoilers), chat.status)
        settle(chat)
        assertEquals(0, chat.rows.childCount)
        assertEquals(chat.root.context.getString(R.string.vod_chat_search_none_spoilers), chat.status)
    }
}
