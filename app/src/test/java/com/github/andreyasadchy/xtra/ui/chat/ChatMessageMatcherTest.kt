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
