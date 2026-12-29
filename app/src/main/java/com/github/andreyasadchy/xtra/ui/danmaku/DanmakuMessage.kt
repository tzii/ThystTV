package com.github.andreyasadchy.xtra.ui.danmaku

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import com.github.andreyasadchy.xtra.ui.chat.ChatDisplayFilter

internal data class DanmakuEmoteRef(
    val key: String,
    val url: String?,
    val localChatUrl: String? = null,
    val localData: Pair<Long, Int>? = null,
    val isThirdParty: Boolean = false,
)

internal sealed interface DanmakuSegment {
    data class Text(val text: String) : DanmakuSegment
    data class Emote(val ref: DanmakuEmoteRef, val fallbackText: String) : DanmakuSegment
}

internal data class DanmakuMessage(
    val id: String,
    val authorPrefix: String?,
    val authorColorHex: String?,
    val segments: List<DanmakuSegment>,
) {
    val emoteRefs: List<DanmakuEmoteRef>
        get() = segments.mapNotNull { (it as? DanmakuSegment.Emote)?.ref }
}

/**
 * Converts a [ChatMessage] into a render-ready [DanmakuMessage], applying [ChatDisplayFilter]
 * and resolving Twitch and third-party (7TV/BTTV/FFZ) emotes with strict bounds.
 */
internal object DanmakuMessageConverter {
    const val MAX_TEXT_CODE_POINTS = 180
    const val MAX_EMOTES_PER_MESSAGE = 12

    private data class IndexedEmote(
        val startCp: Int,
        val endCpInclusive: Int,
        val ref: DanmakuEmoteRef,
    )

    fun convert(
        message: ChatMessage,
        filter: ChatDisplayFilter? = null,
        showEmotes: Boolean = true,
        showUsernames: Boolean = false,
        emoteQuality: String = "4",
        localTwitchEmotesById: Map<String, TwitchEmote> = emptyMap(),
        thirdPartyEmoteLookup: (String) -> Emote? = { null },
        personalEmoteLookup: (userId: String, word: String) -> Emote? = { _, _ -> null },
        chatUrl: String? = null,
    ): DanmakuMessage? {
        if (message.isReply) return null
        if (!message.systemMsg.isNullOrBlank()) return null
        if (filter?.hides(message) == true) return null

        val rawText = message.message?.trim()
        if (rawText.isNullOrEmpty()) return null

        // Normalize whitespace/newlines into single spaces so Danmaku stays single-line.
        val normalized = normalizeSingleLine(rawText)
        if (normalized.isEmpty()) return null

        val totalCp = normalized.codePointCount(0, normalized.length)
        val truncated = totalCp > MAX_TEXT_CODE_POINTS
        val text = if (truncated) {
            val endIndex = normalized.offsetByCodePoints(0, MAX_TEXT_CODE_POINTS)
            normalized.substring(0, endIndex).trimEnd() + "\u2026"
        } else {
            normalized
        }
        val cpLength = text.codePointCount(0, text.length)
        if (cpLength == 0) return null

        val segments = if (showEmotes) {
            val emotes = resolveEmotes(
                rawText = message.message,
                displayText = text,
                displayCpLength = cpLength,
                canUseRawTwitchOffsets = (rawText == message.message && normalized == rawText),
                messageEmotes = message.emotes,
                userId = message.userId,
                emoteQuality = emoteQuality,
                localTwitchEmotesById = localTwitchEmotesById,
                thirdPartyEmoteLookup = thirdPartyEmoteLookup,
                personalEmoteLookup = personalEmoteLookup,
                chatUrl = chatUrl,
            )
            segmentText(text, emotes)
        } else {
            listOf(DanmakuSegment.Text(text))
        }

        if (segments.isEmpty()) return null

        val authorPrefix = if (showUsernames) {
            val display = message.userName?.takeIf { it.isNotBlank() }
                ?: message.userLogin?.takeIf { it.isNotBlank() }
            display?.let { "$it: " }
        } else {
            null
        }

        return DanmakuMessage(
            id = message.id ?: "${message.timestamp ?: 0L}:${text.hashCode()}",
            authorPrefix = authorPrefix,
            authorColorHex = message.color?.takeIf { it.isNotBlank() },
            segments = segments,
        )
    }

    private fun normalizeSingleLine(input: String): String {
        val sb = StringBuilder(input.length)
        var prevSpace = false
        for (ch in input) {
            if (ch == '\n' || ch == '\r' || ch == '\t') {
                if (!prevSpace && sb.isNotEmpty()) {
                    sb.append(' ')
                    prevSpace = true
                }
            } else {
                sb.append(ch)
                prevSpace = ch == ' '
            }
        }
        return sb.toString().trim()
    }

    private fun resolveEmotes(
        rawText: String,
        displayText: String,
        displayCpLength: Int,
        canUseRawTwitchOffsets: Boolean,
        messageEmotes: List<TwitchEmote>?,
        userId: String?,
        emoteQuality: String,
        localTwitchEmotesById: Map<String, TwitchEmote>,
        thirdPartyEmoteLookup: (String) -> Emote?,
        personalEmoteLookup: (userId: String, word: String) -> Emote?,
        chatUrl: String?,
    ): List<IndexedEmote> {
        val resolved = ArrayList<IndexedEmote>()

        // 1. Native Twitch emotes (positions are code-point indices into the original message text).
        if (canUseRawTwitchOffsets && !messageEmotes.isNullOrEmpty()) {
            val sortedTwitch = messageEmotes.sortedBy { it.begin }
            for (emote in sortedTwitch) {
                if (resolved.size >= MAX_EMOTES_PER_MESSAGE) break
                val id = emote.id?.takeIf { it.isNotBlank() } ?: continue
                val start = emote.begin
                val end = emote.end
                if (start < 0 || end < start || end >= displayCpLength) continue
                if (resolved.any { overlaps(start, end, it.startCp, it.endCpInclusive) }) continue

                val local = localTwitchEmotesById[id]
                val localData = emote.localData ?: local?.localData
                val url = selectUrl(
                    quality = emoteQuality,
                    url1x = emote.url1x ?: local?.url1x,
                    url2x = emote.url2x ?: local?.url2x,
                    url3x = emote.url3x ?: local?.url3x,
                    url4x = emote.url4x ?: local?.url4x,
                )
                if (url == null && (localData == null || chatUrl.isNullOrBlank())) continue
                resolved.add(
                    IndexedEmote(
                        startCp = start,
                        endCpInclusive = end,
                        ref = DanmakuEmoteRef(
                            key = "twitch:$id:$emoteQuality",
                            url = url,
                            localChatUrl = if (localData != null) chatUrl else null,
                            localData = localData,
                            isThirdParty = false,
                        ),
                    ),
                )
            }
        }

        // 2. Third-party (7TV / BTTV / FFZ) and personal 7TV emotes matched by space-delimited token.
        if (resolved.size < MAX_EMOTES_PER_MESSAGE) {
            var utf16Offset = 0
            var cpOffset = 0
            while (utf16Offset <= displayText.length && resolved.size < MAX_EMOTES_PER_MESSAGE) {
                val space = displayText.indexOf(' ', utf16Offset)
                val wordEnd = if (space == -1) displayText.length else space
                val wordCp = displayText.codePointCount(utf16Offset, wordEnd)
                if (wordCp > 0) {
                    val word = displayText.substring(utf16Offset, wordEnd)
                    val startCp = cpOffset
                    val endCp = cpOffset + wordCp - 1
                    val occupied = resolved.any { overlaps(startCp, endCp, it.startCp, it.endCpInclusive) }
                    if (!occupied) {
                        val emote = userId?.let { personalEmoteLookup(it, word) } ?: thirdPartyEmoteLookup(word)
                        if (emote != null) {
                            val url = selectUrl(
                                quality = emoteQuality,
                                url1x = emote.url1x,
                                url2x = emote.url2x,
                                url3x = emote.url3x,
                                url4x = emote.url4x,
                            )
                            val localData = emote.localData
                            if (url != null || (localData != null && !chatUrl.isNullOrBlank())) {
                                resolved.add(
                                    IndexedEmote(
                                        startCp = startCp,
                                        endCpInclusive = endCp,
                                        ref = DanmakuEmoteRef(
                                            key = thirdPartyKey(emote, emoteQuality),
                                            url = url,
                                            localChatUrl = if (localData != null) chatUrl else null,
                                            localData = localData,
                                            isThirdParty = emote.thirdParty,
                                        ),
                                    ),
                                )
                            }
                        }
                    }
                }
                if (space == -1) break
                cpOffset += wordCp + 1
                utf16Offset = space + 1
            }
        }

        if (resolved.size > 1) {
            resolved.sortBy { it.startCp }
        }
        return resolved
    }

    private fun segmentText(text: String, emotes: List<IndexedEmote>): List<DanmakuSegment> {
        if (emotes.isEmpty()) return listOf(DanmakuSegment.Text(text))
        val segments = ArrayList<DanmakuSegment>(emotes.size * 2 + 1)
        var currentCp = 0
        var currentUtf16 = 0
        for (emote in emotes) {
            if (emote.startCp > currentCp) {
                val emoteStartUtf16 = text.offsetByCodePoints(currentUtf16, emote.startCp - currentCp)
                if (emoteStartUtf16 > currentUtf16) {
                    segments.add(DanmakuSegment.Text(text.substring(currentUtf16, emoteStartUtf16)))
                }
                currentUtf16 = emoteStartUtf16
                currentCp = emote.startCp
            }
            val emoteCpCount = emote.endCpInclusive - emote.startCp + 1
            val emoteEndUtf16 = text.offsetByCodePoints(currentUtf16, emoteCpCount)
            val fallback = text.substring(currentUtf16, emoteEndUtf16)
            segments.add(DanmakuSegment.Emote(emote.ref, fallback))
            currentUtf16 = emoteEndUtf16
            currentCp = emote.endCpInclusive + 1
        }
        if (currentUtf16 < text.length) {
            segments.add(DanmakuSegment.Text(text.substring(currentUtf16)))
        }
        return segments
    }

    private fun selectUrl(
        quality: String,
        url1x: String?,
        url2x: String?,
        url3x: String?,
        url4x: String?,
    ): String? {
        val candidates = when (quality) {
            "4" -> listOf(url4x, url3x, url2x, url1x)
            "3" -> listOf(url3x, url2x, url1x)
            "2" -> listOf(url2x, url1x)
            else -> listOf(url1x, url2x, url3x, url4x)
        }
        return candidates.firstOrNull { !it.isNullOrBlank() }
    }

    private fun thirdPartyKey(emote: Emote, quality: String): String {
        val prefix = when (emote.source) {
            Emote.PERSONAL_STV, Emote.CHANNEL_STV, Emote.GLOBAL_STV -> "7tv"
            Emote.CHANNEL_BTTV, Emote.GLOBAL_BTTV -> "bttv"
            Emote.CHANNEL_FFZ, Emote.GLOBAL_FFZ -> "ffz"
            else -> "emote"
        }
        return "$prefix:${emote.name}:$quality"
    }

    private fun overlaps(aStart: Int, aEnd: Int, bStart: Int, bEnd: Int): Boolean =
        aStart <= bEnd && bStart <= aEnd
}
