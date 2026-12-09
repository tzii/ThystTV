package com.github.andreyasadchy.xtra.util.chat

import com.github.andreyasadchy.xtra.model.chat.CheerEmote
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.Reader
import java.util.Base64

class CheerEmoteMatcherTest {

    private val unorderedTiers = listOf(
        CheerEmote(name = "Cheer", minBits = 1000, color = "#32c3a6"),
        CheerEmote(name = "Cheer", minBits = 1, color = "#979797"),
        CheerEmote(name = "Cheer", minBits = 100, color = "#9c3ee8"),
        CheerEmote(name = "Pog", minBits = 1, color = "#979797"),
    )

    @Test fun `matchCheerEmote picks highest qualifying tier regardless of list order`() {
        val (parsed, emote) = matchCheerEmote("cheer250", unorderedTiers)!!
        assertEquals("cheer", parsed.prefix)
        assertEquals("250", parsed.bitsText)
        assertEquals(250, parsed.bitsCount)
        assertEquals(100, emote.minBits)

        val (_, topTier) = matchCheerEmote("CHEER5000", unorderedTiers)!!
        assertEquals(1000, topTier.minBits)
    }

    @Test fun `parseCheerToken rejects overflow, zero, digits-only, and prefix-only tokens`() {
        assertNull(parseCheerToken("cheer99999999999"))
        assertNull(parseCheerToken("cheer0"))
        assertNull(parseCheerToken("cheer00"))
        assertNull(parseCheerToken("100"))
        assertNull(parseCheerToken("cheer"))
        assertNull(parseCheerToken(""))
        assertNull(matchCheerEmote("cheer99999999999", unorderedTiers))
    }

    @Test fun `cheerEmoteCacheKey normalizes prefix case and distinguishes tiers`() {
        assertEquals("cheer:100", cheerEmoteCacheKey("Cheer", 100))
        assertEquals("cheer:100", cheerEmoteCacheKey("CHEER", 100))
        assertEquals("cheer:1000", cheerEmoteCacheKey("cheer", 1000))
    }

    @Test fun `readBase64EmoteSlice handles short skips and chunked reads`() {
        val expected = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
        val encoded = Base64.getEncoder().withoutPadding().encodeToString(expected)
        val payload = "{\"prefix\":\"ignored\",\"data\":\"$encoded\"}"
        val offset = payload.indexOf(encoded).toLong()

        val chunkedReader = object : Reader() {
            private var pos = 0
            override fun skip(n: Long): Long {
                if (pos >= payload.length) return 0L
                val step = minOf(n, 2L, (payload.length - pos).toLong())
                pos += step.toInt()
                return step
            }

            override fun read(cbuf: CharArray, off: Int, len: Int): Int {
                if (pos >= payload.length) return -1
                val step = minOf(len, 3, payload.length - pos)
                for (i in 0 until step) {
                    cbuf[off + i] = payload[pos + i]
                }
                pos += step
                return step
            }

            override fun close() {}
        }

        val actual = readBase64EmoteSlice(chunkedReader, offset, encoded.length) {
            Base64.getDecoder().decode(it)
        }
        assertArrayEquals(expected, actual)
    }

    @Test fun `readBase64EmoteSlice returns null on premature EOF or invalid base64`() {
        assertNull(readBase64EmoteSlice("short".reader(), 10L, 4) { Base64.getDecoder().decode(it) })
        assertNull(readBase64EmoteSlice("short".reader(), 2L, 10) { Base64.getDecoder().decode(it) })
        assertNull(readBase64EmoteSlice("!!!not-base64!!!".reader(), 0L, 8) { Base64.getDecoder().decode(it) })
        assertNull(readBase64EmoteSlice("abc".reader(), -1L, 2) { Base64.getDecoder().decode(it) })
        assertNull(readBase64EmoteSlice("abc".reader(), 0L, 0) { Base64.getDecoder().decode(it) })
    }

    @Test fun `jsonSerializedStringCharLength matches JSON escaping for tabs, quotes, and control chars`() {
        assertEquals(7L, jsonSerializedStringCharLength("hello")) // "hello"
        assertEquals(9L, jsonSerializedStringCharLength("a\tb\nc")) // "a\tb\nc"
        assertEquals(9L, jsonSerializedStringCharLength("a\"b\\c")) // "a\"b\\c"
        assertEquals(8L, jsonSerializedStringCharLength("\u0007")) // "\u0007"
        assertEquals(8L, jsonSerializedStringCharLength("\u2028")) // "\u2028"
    }
}
