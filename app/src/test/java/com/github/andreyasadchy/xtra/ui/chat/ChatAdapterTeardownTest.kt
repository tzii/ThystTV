package com.github.andreyasadchy.xtra.ui.chat

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.util.ReflectionHelpers

/** A fragment on the back stack outlives its view; an adapter it keeps would hold on to that view. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [28])
class ChatAdapterTeardownTest {
    private val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup()
    private val context = ContextThemeWrapper(activity.get(), R.style.BaseDarkTheme)
    private val messages = listOf(ChatMessage(id = "1", userLogin = "viewer", message = "hello"))

    @After fun teardown() {
        activity.pause().stop().destroy()
    }

    @Test fun `chat releases its adapter with each view`() {
        val fragment = ChatFragment()
        ReflectionHelpers.setField(fragment, "viewModel\$delegate", lazyOf(mock<ChatViewModel>()))
        repeat(2) { assertReleased(fragment, chatAdapter()) }
    }

    @Test fun `message and reply dialogs release their adapters`() {
        assertReleased(MessageClickedDialog(), chatAdapter().createMessageClickedChatAdapter())
        assertReleased(ReplyClickedDialog(), chatAdapter().createReplyClickedChatAdapter())
    }

    private fun assertReleased(fragment: Fragment, adapter: RecyclerView.Adapter<*>) {
        val root = fragment.onCreateView(LayoutInflater.from(context), null, null)!!
        val list = root.findViewById<RecyclerView>(R.id.recyclerView)
        list.layoutManager = LinearLayoutManager(context)
        list.adapter = adapter
        ReflectionHelpers.setField(fragment, "adapter", adapter)
        root.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 400, 800)
        assertTrue(adapter.hasObservers())

        fragment.onDestroyView()

        assertNull(list.adapter)
        assertFalse("the adapter still refers to the closed list", adapter.hasObservers())
        assertNull(ReflectionHelpers.getField<Any?>(fragment, "adapter"))
        assertNull(ReflectionHelpers.getField<Any?>(fragment, "_binding"))
    }

    private fun chatAdapter() = ChatAdapter(
        messages = messages, isAlternateRow = { false }, localTwitchEmotes = emptyList(), thirdPartyEmotes = EmoteNameIndex(),
        globalBadges = emptyList(), channelBadges = emptyList(), cheerEmotes = emptyList(),
        namePaints = emptyList(), stvBadges = emptyList(), personalEmoteSets = emptyMap(), stvUsers = emptyMap(),
        enableTimestamps = false, timestampFormat = null, firstMsgVisibility = 1, firstChatMsg = "",
        redeemedChatMsg = "", redeemedNoMsg = "", rewardChatMsg = "", replyMessage = "",
        useRandomColors = false, useReadableColors = true, isLightTheme = false, nameDisplay = null,
        useBoldNames = false, showNamePaints = false, showStvBadges = false, showPersonalEmotes = false,
        showSystemMessageEmotes = false, chatUrl = null, getEmoteBytes = null, messageTextSize = 14f,
        emoteSize = 24, badgeSize = 18, emoteQuality = "1", animateGifs = true, enableOverlayEmotes = false,
        translateMessage = { _, _ -> }, showLanguageDownloadDialog = { _, _ -> }, channelId = null,
        loggedInUser = null, messageClickListener = null, replyClickListener = null, imageClickListener = null,
    )
}
