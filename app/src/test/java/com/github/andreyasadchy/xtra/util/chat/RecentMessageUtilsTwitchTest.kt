package com.github.andreyasadchy.xtra.util.chat

import android.app.Application
import com.github.andreyasadchy.xtra.graphql.UserRecentMessagesQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [28])
class RecentMessageUtilsTwitchTest {

    @Test
    fun `fragments become the message text, emotes at code point positions and the sum of cheers`() {
        val message = message(
            fragments = listOf(
                text("😀 "),
                emote("Kappa", "25"),
                text(" "),
                cheer("Cheer100", 100),
                text(" "),
                cheer("Cheer50", 50),
            ),
        )

        val parsed = RecentMessageUtils.parseTwitchMessage(message)

        assertEquals("😀 Kappa Cheer100 Cheer50", parsed.message)
        // The emoji is two UTF-16 units but one code point, as in IRC's emotes tag.
        val emote = parsed.emotes!!.single()
        assertEquals("25", emote.id)
        assertEquals(2, emote.begin)
        assertEquals(6, emote.end)
        assertEquals(150, parsed.bits)
    }

    @Test
    fun `sender, badges, color, id and time carry over`() {
        val message = message(
            fragments = listOf(text("hello")),
            badges = listOf(
                UserRecentMessagesQuery.SenderBadge(setID = "subscriber", version = "12"),
                UserRecentMessagesQuery.SenderBadge(setID = "broken", version = null),
            ),
            sentAt = "2026-12-01T10:15:30Z",
        )

        val parsed = RecentMessageUtils.parseTwitchMessage(message)

        assertEquals("msg-1", parsed.id)
        assertEquals("42", parsed.userId)
        assertEquals("viewer", parsed.userLogin)
        assertEquals("Viewer", parsed.userName)
        assertEquals("#9147FF", parsed.color)
        assertEquals(listOf("subscriber" to "12"), parsed.badges!!.map { it.setId to it.version })
        assertEquals(Instant.parse("2026-12-01T10:15:30Z").toEpochMilli(), parsed.timestamp)
        assertTrue(parsed.emotes!!.isEmpty())
        assertNull(parsed.bits)
        assertNull(parsed.reply)
    }

    @Test
    fun `a reply names its thread and the message it answers`() {
        val message = message(
            fragments = listOf(text("@other yes")),
            parent = UserRecentMessagesQuery.ParentMessage(
                content = UserRecentMessagesQuery.Content2(text = "is it live?"),
                sender = UserRecentMessagesQuery.Sender(displayName = "Other", login = "other"),
            ),
            threadParentId = "thread-1",
        )

        val reply = RecentMessageUtils.parseTwitchMessage(message).reply!!

        assertEquals("thread-1", reply.threadParentId)
        assertEquals("other", reply.userLogin)
        assertEquals("Other", reply.userName)
        assertEquals("is it live?", reply.message)
    }

    @Test
    fun `without fragments the plain text is used`() {
        val message = message(fragments = null, plainText = "plain text")

        val parsed = RecentMessageUtils.parseTwitchMessage(message)

        assertEquals("plain text", parsed.message)
        assertTrue(parsed.emotes!!.isEmpty())
        assertNull(parsed.timestamp)
    }

    private fun message(
        fragments: List<UserRecentMessagesQuery.Fragment>?,
        plainText: String? = null,
        badges: List<UserRecentMessagesQuery.SenderBadge>? = null,
        sentAt: String? = null,
        parent: UserRecentMessagesQuery.ParentMessage? = null,
        threadParentId: String? = null,
    ) = UserRecentMessagesQuery.RecentChatMessage(
        content = UserRecentMessagesQuery.Content(fragments = fragments, text = plainText),
        id = "msg-1",
        parentMessage = parent,
        sender = UserRecentMessagesQuery.Sender1(displayName = "Viewer", id = "42", login = "viewer"),
        senderBadges = badges,
        senderChatColor = "#9147FF",
        sentAt = sentAt,
        threadParentMessage = threadParentId?.let { UserRecentMessagesQuery.ThreadParentMessage(id = it) },
    )

    private fun text(text: String) = UserRecentMessagesQuery.Fragment(content = null, text = text)

    private fun emote(text: String, id: String) = UserRecentMessagesQuery.Fragment(
        content = UserRecentMessagesQuery.Content1(__typename = "Emote", onCheermoteToken = null,
            onEmote = UserRecentMessagesQuery.OnEmote(id = id)),
        text = text,
    )

    private fun cheer(text: String, bits: Int) = UserRecentMessagesQuery.Fragment(
        content = UserRecentMessagesQuery.Content1(__typename = "CheermoteToken",
            onCheermoteToken = UserRecentMessagesQuery.OnCheermoteToken(bitsAmount = bits), onEmote = null),
        text = text,
    )
}
