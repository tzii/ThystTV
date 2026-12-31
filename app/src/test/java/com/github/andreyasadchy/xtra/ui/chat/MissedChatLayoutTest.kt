package com.github.andreyasadchy.xtra.ui.chat

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentChatBinding
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.ui.UiTestRender
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [34], qualifiers = "w360dp-mdpi")
class MissedChatLayoutTest {
    private val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.BaseDarkTheme)
    private val inflater = LayoutInflater.from(context)

    private fun View.sizeTo(w: Int, h: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        layout(0, 0, w, h)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `sheet follows phone landscape and folded chat bounds and updates expanded context`() {
        val chat = FragmentChatBinding.inflate(inflater)
        val sheet = MissedChatSheet(chat)
        val match = MissedChat.Match(
            ChatMessage(id = "2", userLogin = "rowan", userName = "Rowan", message = "Which map is next, @viewer?"),
            ChatMessage(id = "1", userLogin = "lee", message = "Good round!"),
            ChatMessage(id = "3", userLogin = "river", message = "Looks like the forest."),
        )
        sheet.update(listOf(match))
        chat.root.sizeTo(360, 480)
        assertEquals(View.VISIBLE, chat.missed.visibility)
        chat.missed.performClick()
        val list = chat.missedSheet.matches
        chat.root.sizeTo(360, 480)
        val row = list.getChildAt(0)
        assertEquals(View.GONE, row.findViewById<TextView>(R.id.before).visibility)
        row.performClick()
        for ((w, h) in listOf(360 to 480, 300 to 320, 600 to 250)) {
            chat.root.sizeTo(w, h)
            assertEquals(w, list.width)
            assertTrue(list.height > 100)
            assertTrue(chat.missedSheet.close.right <= w)
            assertEquals("lee: Good round!", list.getChildAt(0).findViewById<TextView>(R.id.before).text.toString())
            assertEquals(View.VISIBLE, list.getChildAt(0).findViewById<TextView>(R.id.after).visibility)
            UiTestRender.save(chat.root, "missed-$w")
        }
        sheet.update(listOf(match.copy(before = null)))
        chat.root.sizeTo(360, 480)
        assertEquals(View.GONE, list.getChildAt(0).findViewById<TextView>(R.id.before).visibility)
        sheet.update(emptyList())
        assertEquals(0, list.adapter?.itemCount)
        assertEquals(View.VISIBLE, chat.missedSheet.empty.visibility)
        sheet.close()
        assertEquals(View.GONE, chat.missed.visibility)
    }
}
