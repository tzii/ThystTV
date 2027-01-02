package com.github.andreyasadchy.xtra.util.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatUtilsCommandTest {
    @Test fun `the command is read from its own place and not from what a viewer typed`() {
        val tail = ":tmi.twitch.tv CLEARMSG #channel :PRIVMSG USERNOTICE"
        assertEquals("CLEARMSG", ChatUtils.parseCommand("@login=a;target-msg-id=b $tail"))
        assertEquals("CLEARMSG", ChatUtils.parseCommand(tail))
        assertEquals("PRIVMSG", ChatUtils.parseCommand("@id=1 :a!a@a.tmi.twitch.tv PRIVMSG #channel :CLEARCHAT"))
        assertEquals("PING", ChatUtils.parseCommand("PING"))
        for (broken in listOf("", "@", ":", "@id=1")) ChatUtils.parseCommand(broken)
    }
}
