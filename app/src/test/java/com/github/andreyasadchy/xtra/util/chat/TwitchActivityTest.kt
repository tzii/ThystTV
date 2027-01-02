package com.github.andreyasadchy.xtra.util.chat

import android.app.Application
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.chat.TwitchActivity
import com.github.andreyasadchy.xtra.ui.chat.ChatModeration
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [33])
class TwitchActivityTest {
    private val notice = "@id=one;user-id=42;room-id=88;login=viewer;msg-id=viewermilestone;" +
        "msg-param-category=watch-streak;msg-param-value=5 :tmi.twitch.tv USERNOTICE #channel"

    @Test @Config(qualifiers = "en")
    fun chatAndPlayerUseTheMatchingUnitForOneOrMany() {
        val resources = RuntimeEnvironment.getApplication().resources
        assertEquals("Cheered 1 Bit", resources.getQuantityString(R.plurals.twitch_cheer, 1, 1))
        assertEquals("Cheered 12 Bits", resources.getQuantityString(R.plurals.twitch_cheer, 12, 12))
        assertEquals("Your last Cheer in this chat · 1 Bit", resources.getQuantityString(R.plurals.twitch_recent_cheer, 1, 1))
        assertEquals("Your last shared streak in this chat · 2 streams", resources.getQuantityString(R.plurals.twitch_recent_streak, 2, 2))
        assertEquals("Sam shared a watch streak of 1 stream", resources.getQuantityString(R.plurals.twitch_watch_streak, 1, "Sam", 1))
    }

    @Test fun sharedMilestoneWithOrWithoutABodyRetainsTheServerIdentifiers() {
        val empty = ChatUtils.parseChatMessage(notice, true)
        val typed = ChatUtils.parseChatMessage("$notice :hello", true)
        val history = RecentMessageUtils.parseChatMessage(notice, true)
        for (row in listOf(empty, typed, history)) {
            assertEquals("one", row.id)
            assertEquals("viewermilestone", row.msgId)
            assertEquals(5, row.watchStreak)
        }
        assertNull(empty.message)
        assertNull(empty.systemMsg)
        assertEquals("hello", typed.message)
        assertNull(TwitchActivity.recent(listOf(history), "42", "88"))
        assertNull(ChatUtils.parseChatMessage(notice.replace("watch-streak", "other"), true).watchStreak)
        assertNull(ChatUtils.parseChatMessage(notice.replace("value=5", "value=0"), true).watchStreak)
    }

    @Test fun onlyTheCurrentViewerAndSourceChannelCountAndTheLatestCheerIsNeverAddedTwice() {
        fun cheer(bits: String, extra: String = "") = ChatUtils.parseChatMessage(
            "@id=cheer$bits;user-id=42;room-id=88;${extra}bits=$bits :viewer!viewer PRIVMSG #channel :Cheer900",
            false,
        )
        val rows = listOf(ChatUtils.parseChatMessage(notice, true), cheer("5"), cheer("30"), cheer("30"),
            cheer("500", "source-room-id=99;"), cheer("-1"), cheer("99999999999"))
        assertEquals(TwitchActivity(5, 30), TwitchActivity.recent(rows, "42", "88"))
        val moderation = ChatModeration()
        moderation.delete("cheer30")
        assertEquals(TwitchActivity(5, 5), TwitchActivity.recent(rows, "42", "88", moderation::removed))
        moderation.clear(com.github.andreyasadchy.xtra.model.chat.ChatMessage(userId = "42", timestamp = 100))
        assertNull(TwitchActivity.recent(rows, "42", "88", moderation::removed))
        assertNull(TwitchActivity.recent(rows, null, "88"))
        assertNull(TwitchActivity.recent(rows, "11", "88"))
        assertNull(TwitchActivity.recent(rows, "42", "77"))
    }

    @Test fun eventSubReadsAuthoritativeAmountsAndPreservesBodylessMilestones() {
        val event = JSONObject("""{"broadcaster_user_id":"88","chatter_user_id":"42","message_id":"one",
            "notice_type":"watch_streak","watch_streak":{"streak_count":7,"channel_points_awarded":450}}""")
        val row = EventSubUtils.parseUserNotice(event, null)
        assertEquals("one", row.id)
        assertEquals("watch_streak", row.msgId)
        assertNull(row.bits)
        event.put("message", JSONObject("""{"text":"hello"}"""))
        assertEquals("hello", EventSubUtils.parseUserNotice(event, null).message)
        event.put("notice_type", "sub")
        assertNull(EventSubUtils.parseUserNotice(event, null).watchStreak)
        val cheer = JSONObject("""{"broadcaster_user_id":"88","chatter_user_id":"42","message_id":"two",
            "message":{"text":"Cheer100","fragments":[{"type":"text","text":"Cheer100"}]},"cheer":{"bits":100}}""")
        val rows = listOf(row, EventSubUtils.parseChatMessage(cheer, null))
        assertEquals(TwitchActivity(7, 100), TwitchActivity.recent(rows, "42", "88"))
        cheer.getJSONObject("message").remove("fragments")
        assertEquals("Cheer100", EventSubUtils.parseChatMessage(cheer, null).message)
        cheer.put("source_broadcaster_user_id", "55")
        assertNull(TwitchActivity.recent(listOf(EventSubUtils.parseChatMessage(cheer, null)), "42", "88"))
    }
}
