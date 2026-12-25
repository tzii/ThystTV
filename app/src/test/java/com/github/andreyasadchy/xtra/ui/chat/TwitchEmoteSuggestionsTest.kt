package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import org.junit.Assert.*
import org.junit.Test

class TwitchEmoteSuggestionsTest {
    @Test fun `Twitch entries populate suggestions without any third-party emotes`() {
        val target = mutableListOf<Any?>()
        replaceTwitchSuggestions(target, twitchEmoteSuggestions(listOf(TwitchEmote("25", "Kappa")), "channel"))
        val emote = target.single() as Emote
        assertEquals("Kappa", emote.name)
        assertEquals(":Kappa", emote.toString())
        assertFalse(emote.thirdParty)
    }

    @Test fun `conversion preserves all image variants and prioritizes current channel`() {
        val suggestions = twitchEmoteSuggestions(listOf(
            TwitchEmote("1", "Other", ownerId = "other"),
            TwitchEmote("2", "Channel", url1x = "one", url2x = "two", url3x = "three",
                url4x = "four", format = "png", ownerId = "channel"),
        ), "channel")
        assertEquals(listOf("Channel", "Other"), suggestions.map { it.name })
        with(suggestions.first()) {
            assertEquals("one", url1x)
            assertEquals("two", url2x)
            assertEquals("three", url3x)
            assertEquals("four", url4x)
            assertEquals("png", format)
        }
    }

    @Test fun `duplicates and blank names do not enter autocomplete`() {
        val target = mutableListOf<Any?>()
        val suggestions = twitchEmoteSuggestions(listOf(
            TwitchEmote("1", "Kappa"), TwitchEmote("2", "Kappa"),
            TwitchEmote("3", null), TwitchEmote("4", "  "),
        ), null)
        repeat(3) { replaceTwitchSuggestions(target, suggestions) }
        assertEquals(listOf("Kappa"), target.filterIsInstance<Emote>().map { it.name })
    }

    @Test fun `third-party precedence and chatter entries survive refresh`() {
        val thirdParty = Emote(name = "Shared", source = Emote.CHANNEL_STV)
        val chatter = Any()
        val target = mutableListOf<Any?>(thirdParty, chatter)
        replaceTwitchSuggestions(target, twitchEmoteSuggestions(listOf(
            TwitchEmote("1", "Shared"), TwitchEmote("2", "Kappa"),
        ), "channel"))
        assertSame(thirdParty, target.first())
        assertTrue(target.contains(chatter))
        assertEquals(listOf("Shared", "Kappa"), target.filterIsInstance<Emote>().map { it.name })
    }

    @Test fun `new Twitch snapshot replaces stale suggestions and refreshes image metadata`() {
        val target = mutableListOf<Any?>()
        replaceTwitchSuggestions(target, twitchEmoteSuggestions(listOf(
            TwitchEmote("1", "OldSub"), TwitchEmote("2", "Kappa", url1x = "cached"),
        ), "old-channel"))
        replaceTwitchSuggestions(target, twitchEmoteSuggestions(listOf(
            TwitchEmote("2", "Kappa", url1x = "fresh"), TwitchEmote("3", "NewSub"),
        ), "new-channel"))
        val emotes = target.filterIsInstance<Emote>()
        assertEquals(listOf("Kappa", "NewSub"), emotes.map { it.name })
        assertEquals("fresh", emotes.first().url1x)
    }

    @Test fun `empty snapshot removes only Twitch entries`() {
        val thirdParty = Emote(name = "Party", source = Emote.GLOBAL_BTTV)
        val target = mutableListOf<Any?>(thirdParty, "chatter", Emote(name = "OldSub"))
        replaceTwitchSuggestions(target, emptyList())
        assertEquals(listOf(thirdParty, "chatter"), target)
    }

    @Test fun `channel Twitch emotes are marked channel-owned without becoming third-party`() {
        val suggestions = twitchEmoteSuggestions(listOf(
            TwitchEmote("1", "GlobalEmote", ownerId = "other"),
            TwitchEmote("2", "SubEmote", ownerId = "channel"),
        ), "channel")
        assertTrue(suggestions[0].isChannelEmote)
        assertFalse(suggestions[0].thirdParty)
        assertFalse(suggestions[1].isChannelEmote)
        assertFalse(suggestions[1].thirdParty)
    }

    @Test fun `channel tab aggregates channel Twitch and third-party emotes without globals or duplicates`() {
        val userEmotes = twitchEmoteSuggestions(listOf(
            TwitchEmote("1", "SubOne", ownerId = "chan"),
            TwitchEmote("2", "GlobalTwitch", ownerId = "0"),
            TwitchEmote("3", "SharedName", ownerId = "chan"),
        ), "chan")
        val thirdPartyEmotes = listOf(
            Emote(name = "PersonalStv", source = Emote.PERSONAL_STV),
            Emote(name = "SharedName", source = Emote.CHANNEL_STV),
            Emote(name = "ChanStv", source = Emote.CHANNEL_STV),
            Emote(name = "ChanBttv", source = Emote.CHANNEL_BTTV),
            Emote(name = "ChanFfz", source = Emote.CHANNEL_FFZ),
            Emote(name = "GlobalStv", source = Emote.GLOBAL_STV),
            Emote(name = "GlobalBttv", source = Emote.GLOBAL_BTTV),
            Emote(name = "GlobalFfz", source = Emote.GLOBAL_FFZ),
        )
        val tab = channelEmotesForTab(userEmotes, thirdPartyEmotes)
        assertEquals(listOf("SubOne", "SharedName", "ChanStv", "ChanBttv", "ChanFfz"), tab.map { it.name })
        assertFalse(tab.find { it.name == "SharedName" }!!.thirdParty)
    }

    @Test fun `channel third-party emote upgrades earlier global emote with same name`() {
        val globalWave = Emote(name = "Wave", url1x = "global", source = Emote.GLOBAL_STV)
        val channelWave = Emote(name = "Wave", url1x = "channel", source = Emote.CHANNEL_STV)
        val target = mutableListOf<Any?>(globalWave)
        mergeThirdPartySuggestions(target, listOf(channelWave))
        val stored = target.single() as Emote
        assertEquals("channel", stored.url1x)
        assertTrue(stored.isChannelEmote)
        // A later global reload must not downgrade the channel emote.
        mergeThirdPartySuggestions(target, listOf(globalWave))
        assertEquals("channel", (target.single() as Emote).url1x)
    }

    @Test fun `merging keeps the order and upgrades every later copy in place`() {
        val chatter = Any()
        val target = mutableListOf<Any?>(chatter, Emote(name = "Kappa"), Emote(name = "Wave", source = Emote.GLOBAL_FFZ))
        mergeThirdPartySuggestions(target, listOf(
            Emote(name = "New", url1x = "global", source = Emote.GLOBAL_BTTV),
            Emote(name = "Wave", source = Emote.CHANNEL_FFZ),
            Emote(name = " ", source = Emote.CHANNEL_STV),
            // The same name twice in one batch: the better source wins, wherever it comes.
            Emote(name = "New", url1x = "channel", source = Emote.CHANNEL_BTTV),
            Emote(name = "Wave", source = Emote.GLOBAL_STV),
        ))
        assertSame(chatter, target[0])
        assertEquals(listOf("Kappa", "Wave", "New"), target.filterIsInstance<Emote>().map { it.name })
        assertEquals(Emote.CHANNEL_FFZ, (target[2] as Emote).source)
        assertEquals("channel", (target[3] as Emote).url1x)
    }
}
