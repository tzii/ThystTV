package com.github.andreyasadchy.xtra.ui.danmaku

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import com.github.andreyasadchy.xtra.ui.chat.ChatDisplayFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmakuMessageConverterTest {

    @Test
    fun `skips reply headers, system messages, blank text, and filtered users or phrases`() {
        val filter = ChatDisplayFilter(usernames = "@trolluser, spammer", phrases = "spoiler, gg ez")

        assertNull(DanmakuMessageConverter.convert(ChatMessage(message = "quoted", isReply = true), filter))
        assertNull(DanmakuMessageConverter.convert(ChatMessage(message = "subbed!", systemMsg = "User subscribed"), filter))
        assertNull(DanmakuMessageConverter.convert(ChatMessage(message = "   \n\t  "), filter))
        assertNull(DanmakuMessageConverter.convert(ChatMessage(userLogin = "TrollUser", message = "hello"), filter))
        assertNull(DanmakuMessageConverter.convert(ChatMessage(userLogin = "viewer", message = "huge SPOILER ahead"), filter))
        assertNull(DanmakuMessageConverter.convert(ChatMessage(userLogin = "viewer", message = "gg ez match"), filter))

        val allowed = DanmakuMessageConverter.convert(ChatMessage(userLogin = "viewer", message = "nice play!"), filter)
        assertNotNull(allowed)
        assertEquals(listOf(DanmakuSegment.Text("nice play!")), allowed!!.segments)
    }

    @Test
    fun `resolves twitch emotes with surrogate-pair code points and third-party emotes`() {
        // "🔥 Kappa POGGERS" -> 🔥 is 1 code point (2 UTF-16 chars), space is cp 1, Kappa is cp 2..6
        val kappa = TwitchEmote(
            id = "25",
            begin = 2,
            end = 6,
            url1x = "https://cdn/kappa/1x",
            url2x = "https://cdn/kappa/2x",
            url4x = "https://cdn/kappa/4x",
        )
        val poggers = Emote(
            name = "POGGERS",
            url1x = "https://7tv/poggers/1x",
            url4x = "https://7tv/poggers/4x",
            source = Emote.CHANNEL_STV,
        )
        val msg = ChatMessage(
            id = "m1",
            userId = "u1",
            userName = "Alice",
            color = "#3366FF",
            message = "\uD83D\uDD25 Kappa POGGERS",
            emotes = listOf(kappa),
        )

        val converted = DanmakuMessageConverter.convert(
            message = msg,
            showEmotes = true,
            showUsernames = true,
            emoteQuality = "4",
            thirdPartyEmoteLookup = { if (it == "POGGERS") poggers else null },
        )

        assertNotNull(converted)
        assertEquals("Alice: ", converted!!.authorPrefix)
        assertEquals(4, converted.segments.size)
        assertEquals(DanmakuSegment.Text("\uD83D\uDD25 "), converted.segments[0])
        val firstEmote = converted.segments[1] as DanmakuSegment.Emote
        assertEquals("https://cdn/kappa/4x", firstEmote.ref.url)
        assertEquals("Kappa", firstEmote.fallbackText)
        assertEquals(DanmakuSegment.Text(" "), converted.segments[2])
        val secondEmote = converted.segments[3] as DanmakuSegment.Emote
        assertEquals("https://7tv/poggers/4x", secondEmote.ref.url)
        assertTrue(secondEmote.ref.isThirdParty)
    }

    @Test
    fun `respects showEmotes false, emote cap, and text truncation`() {
        val spamEmote = Emote(name = "KEKW", url1x = "https://7tv/kekw", source = Emote.GLOBAL_STV)
        val twentyEmotes = List(20) { "KEKW" }.joinToString(" ")
        val msg = ChatMessage(id = "spam", message = twentyEmotes)

        val withEmotes = DanmakuMessageConverter.convert(
            message = msg,
            showEmotes = true,
            thirdPartyEmoteLookup = { if (it == "KEKW") spamEmote else null },
        )!!
        assertEquals(DanmakuMessageConverter.MAX_EMOTES_PER_MESSAGE, withEmotes.emoteRefs.size)

        val withoutEmotes = DanmakuMessageConverter.convert(
            message = msg,
            showEmotes = false,
            thirdPartyEmoteLookup = { if (it == "KEKW") spamEmote else null },
        )!!
        assertTrue(withoutEmotes.emoteRefs.isEmpty())

        val longText = "a".repeat(DanmakuMessageConverter.MAX_TEXT_CODE_POINTS + 50)
        val truncated = DanmakuMessageConverter.convert(ChatMessage(message = longText))!!
        val rendered = (truncated.segments.single() as DanmakuSegment.Text).text
        assertTrue(rendered.endsWith("\u2026"))
        assertEquals(DanmakuMessageConverter.MAX_TEXT_CODE_POINTS + 1, rendered.length)
    }
}
