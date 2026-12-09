package com.github.andreyasadchy.xtra.util.chat

import com.github.andreyasadchy.xtra.model.chat.CheerEmote
import java.io.Reader
import java.util.Locale

internal data class ParsedCheerToken(
    val prefix: String,
    val bitsText: String,
    val bitsCount: Int,
)

/**
 * Parses a Twitch cheer token such as `Cheer100` or `BibleThump5000`.
 * Returns null if the token lacks a non-empty prefix, lacks trailing ASCII digits,
 * overflows 32-bit Int, or has a non-positive bit amount.
 */
internal fun parseCheerToken(token: String): ParsedCheerToken? {
    if (token.isEmpty()) return null
    val bitsText = token.takeLastWhile { it in '0'..'9' }
    if (bitsText.isEmpty()) return null
    val prefix = token.dropLast(bitsText.length)
    if (prefix.isEmpty()) return null
    val bitsCount = bitsText.toIntOrNull()?.takeIf { it > 0 } ?: return null
    return ParsedCheerToken(prefix = prefix, bitsText = bitsText, bitsCount = bitsCount)
}

/**
 * Finds the highest qualifying [CheerEmote] tier for [token] regardless of the ordering of
 * [cheerEmotes]. Case-insensitive on the prefix.
 */
internal fun matchCheerEmote(
    token: String,
    cheerEmotes: List<CheerEmote>,
): Pair<ParsedCheerToken, CheerEmote>? {
    val parsed = parseCheerToken(token) ?: return null
    var best: CheerEmote? = null
    for (emote in cheerEmotes) {
        if (emote.name.equals(parsed.prefix, ignoreCase = true) && emote.minBits <= parsed.bitsCount) {
            if (best == null || emote.minBits >= best.minBits) {
                best = emote
            }
        }
    }
    return best?.let { parsed to it }
}

internal fun cheerEmoteCacheKey(name: String, minBits: Int): String =
    "${name.lowercase(Locale.ROOT)}:$minBits"

internal fun cheerEmoteCacheKey(emote: CheerEmote): String =
    cheerEmoteCacheKey(emote.name, emote.minBits)

/**
 * Reads an exact Base64 character slice from [reader], looping across short `skip` and `read`
 * calls (common on Android SAF `content://` streams) and returning null on premature EOF or
 * invalid Base64 instead of throwing.
 */
internal fun readBase64EmoteSlice(
    reader: Reader,
    offset: Long,
    length: Int,
    decode: (String) -> ByteArray,
): ByteArray? {
    if (offset < 0L || length <= 0) return null
    var remainingSkip = offset
    while (remainingSkip > 0L) {
        val skipped = reader.skip(remainingSkip)
        if (skipped > 0L) {
            remainingSkip -= skipped
        } else {
            if (reader.read() == -1) return null
            remainingSkip -= 1L
        }
    }
    val buffer = CharArray(length)
    var readTotal = 0
    while (readTotal < length) {
        val count = reader.read(buffer, readTotal, length - readTotal)
        if (count == -1) return null
        readTotal += count
    }
    return runCatching { decode(String(buffer)) }.getOrNull()
}

/**
 * Returns the exact number of UTF-16 characters `android.util.JsonWriter` emits for a JSON string
 * literal (including surrounding quotes and escape sequences such as `\t`, `\n`, `\r`, `\"`, `\\`,
 * and `\uXXXX` for remaining control characters and line/paragraph separators).
 */
internal fun jsonSerializedStringCharLength(value: String): Long {
    var len = 2L // opening and closing quotes
    for (c in value) {
        len += when (c) {
            '"', '\\', '\t', '\b', '\n', '\r', '\u000C' -> 2L
            '\u2028', '\u2029' -> 6L
            else -> if (c.code < 0x20) 6L else 1L
        }
    }
    return len
}
