package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMessageMatcherTest {
    private val matcher = ChatMessageMatcher(" @Friend ,", "gg\ngood game")

    private fun matches(login: String?, text: String?) = matcher.matchesChatLine(ChatMessage(userLogin = login, message = text))

    @Test fun `usernames and whole phrases match in any case`() {
        assertTrue(matches("FRIEND", "hi"))
        assertTrue(matches("other", "GG!"))
        assertTrue(matches(null, "what a Good Game"))
        assertFalse(matches("friendly", "eggs, good games"))
    }

    @Test fun `only lines a viewer wrote match`() {
        assertFalse(matches("friend", null))
        assertFalse(matches("friend", " "))
        assertFalse(matcher.matchesChatLine(ChatMessage(userLogin = "friend", message = "gg", systemMsg = "Subscribed")))
        assertFalse(matcher.matchesChatLine(ChatMessage(userLogin = "friend", message = "gg", isReply = true)))
    }

    @Test fun `canonical login is independent of localized display name and ignores unusable senders`() {
        assertEquals("mixed_1", ChatMessage(userLogin = "MiXeD_1", userName = "名前", message = "hi").highlightLogin())
        for (row in listOf(
            ChatMessage(userLogin = "friend", systemMsg = "subscribed", message = "hi"),
            ChatMessage(userLogin = "friend", msgId = "sub", message = "hi"),
            ChatMessage(userLogin = "friend", isReply = true, message = "hi"),
            ChatMessage(userLogin = "untrusted,login", message = "hi"),
            ChatMessage(userName = "display name", message = "hi"),
        )) assertEquals(null, row.highlightLogin())
    }

    @Test fun `undo removes only that login including at-prefixed duplicates`() {
        val original = "One, two\n@Third"
        val added = ChatMessageMatcher(original, "friend").toggleSender("friend")
        val rules = ChatMessageMatcher(added, "friend")
        assertTrue(rules.hasSender("FRIEND"))
        assertEquals(original, rules.toggleSender("friend"))
        val duplicates = ChatMessageMatcher("@FRIEND, One, Friend\n two, friendly\nfriend", "friend")
        val remaining = ChatMessageMatcher(duplicates.toggleSender("friend"), "friend")
        assertFalse(remaining.hasSender("friend"))
        assertTrue(listOf("one", "two", "friendly").all(remaining::hasSender))
        assertTrue(remaining.matches("friend", "friend"))
        assertEquals("friend", ChatMessageMatcher(null, null).toggleSender("friend"))
    }

    @Test fun `empty settings match nothing`() {
        for (empty in listOf(null, "", " , \n", "@")) {
            assertFalse(ChatMessageMatcher(empty, null).matches("friend", "gg"))
        }
        assertFalse(ChatMessageMatcher(null, " ,\n").matches("friend", "gg"))
    }

    @Test fun `matchers with the same settings are equal, so an unchanged setting redraws nothing`() {
        assertEquals(ChatMessageMatcher("a", "b"), ChatMessageMatcher("a", "b"))
        assertNotEquals(ChatMessageMatcher("a", "b"), ChatMessageMatcher("a", "c"))
    }
}
