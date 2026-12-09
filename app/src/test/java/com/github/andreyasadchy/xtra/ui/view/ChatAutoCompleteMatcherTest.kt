package com.github.andreyasadchy.xtra.ui.view

import com.github.andreyasadchy.xtra.model.chat.Chatter
import com.github.andreyasadchy.xtra.model.chat.Emote
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatAutoCompleteMatcherTest {

    @Test fun `colon query matches only emotes and ranks exact, prefix, contains, then subsequence`() {
        val items: List<Any?> = listOf(
            Chatter("kekw_user"),
            Emote("K_E_K_W_subseq", source = Emote.GLOBAL_STV),
            Emote("SuperKEKW", source = Emote.GLOBAL_STV),
            Emote("KEKWing", source = Emote.GLOBAL_STV),
            Emote("KEKW", source = Emote.GLOBAL_STV),
        )
        val result = filterAutoCompleteSuggestions(items, ":kekw")
            .filterIsInstance<Emote>()
            .map { it.name }
        assertEquals(listOf("KEKW", "KEKWing", "SuperKEKW", "K_E_K_W_subseq"), result)
    }

    @Test fun `channel emotes outrank global emotes within the same match tier`() {
        val items: List<Any?> = listOf(
            Emote("PogChamp", source = null),
            Emote("PogGlobal", source = Emote.GLOBAL_STV),
            Emote("PogChannelStv", source = Emote.CHANNEL_STV),
            Emote("PogChannelSub", source = Emote.CHANNEL_TWITCH),
        )
        val result = filterAutoCompleteSuggestions(items, ":pog")
            .filterIsInstance<Emote>()
            .map { it.name }
        assertEquals(
            listOf("PogChannelStv", "PogChannelSub", "PogChamp", "PogGlobal"),
            result,
        )
    }

    @Test fun `at query matches only chatters and ranks prefix ahead of substring`() {
        val items: List<Any?> = listOf(
            Emote("aliceEmote", source = Emote.CHANNEL_STV),
            Chatter("not_alice"),
            Chatter("alice_tv"),
            Chatter("alice"),
        )
        val result = filterAutoCompleteSuggestions(items, "@ali")
            .filterIsInstance<Chatter>()
            .map { it.name }
        assertEquals(listOf("alice", "alice_tv", "not_alice"), result)
    }

    @Test fun `colon alone prioritizes channel emotes over global emotes`() {
        val items: List<Any?> = listOf(
            Chatter("viewer"),
            Emote("Kappa", source = null),
            Emote("ChanWave", source = Emote.CHANNEL_BTTV),
        )
        val result = filterAutoCompleteSuggestions(items, ":")
            .filterIsInstance<Emote>()
            .map { it.name }
        assertEquals(listOf("ChanWave", "Kappa"), result)
    }

    @Test fun `ordinary unprefixed chat text never triggers emote or chatter suggestions`() {
        val items: List<Any?> = listOf(
            Emote("Kappa", source = null),
            Emote("KEKW", source = Emote.CHANNEL_STV),
            Chatter("katie"),
        )
        assertEquals(emptyList<Any?>(), filterAutoCompleteSuggestions(items, "k"))
        assertEquals(emptyList<Any?>(), filterAutoCompleteSuggestions(items, "kappa"))
        assertEquals(emptyList<Any?>(), filterAutoCompleteSuggestions(items, "katie"))
        assertEquals(emptyList<Any?>(), filterAutoCompleteSuggestions(items, "hello"))
    }

    @Test fun `blank constraint returns empty list`() {
        val items: List<Any?> = listOf(Emote("Kappa"), Chatter("alice"))
        assertEquals(emptyList<Any?>(), filterAutoCompleteSuggestions(items, ""))
        assertEquals(emptyList<Any?>(), filterAutoCompleteSuggestions(items, "   "))
        assertEquals(emptyList<Any?>(), filterAutoCompleteSuggestions(items, null))
    }
}
