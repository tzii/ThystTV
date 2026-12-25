package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote

internal fun twitchEmoteSuggestions(emotes: List<TwitchEmote>, channelId: String?): List<Emote> =
    emotes.sortedByDescending { !channelId.isNullOrBlank() && it.ownerId == channelId }.map { emote ->
        Emote(
            name = emote.name,
            url1x = emote.url1x,
            url2x = emote.url2x,
            url3x = emote.url3x,
            url4x = emote.url4x,
            format = emote.format,
            source = if (!channelId.isNullOrBlank() && emote.ownerId == channelId) Emote.CHANNEL_TWITCH else null,
        )
    }

/**
 * Aggregate the current channel's Twitch and third-party (7TV, BTTV, FFZ) emotes for the
 * dedicated Channel picker tab, keeping channel Twitch emotes first and deduplicating by name.
 */
internal fun channelEmotesForTab(userEmotes: List<Emote>, thirdPartyEmotes: List<Emote>): List<Emote> {
    val seen = HashSet<String>()
    val result = ArrayList<Emote>()
    fun addChannelEmotes(source: List<Emote>) {
        for (emote in source) {
            val name = emote.name
            if (emote.isChannelEmote && !name.isNullOrBlank() && seen.add(name)) {
                result.add(emote)
            }
        }
    }
    addChannelEmotes(userEmotes)
    addChannelEmotes(thirdPartyEmotes)
    return result
}

/**
 * Merges third-party emotes into [target] under the shared producer lock, upgrading an existing
 * same-named emote when the incoming one has higher deterministic source precedence (e.g.,
 * personal/channel emotes arriving after global emotes).
 */
internal fun mergeThirdPartySuggestions(target: MutableList<Any?>, emotes: List<Emote>) {
    synchronized(target) {
        // This runs on the main thread while a chat opens, with thousands of emotes on both
        // sides, so names are looked up instead of scanning the list for each emote.
        val indexByName = HashMap<String, Int>()
        target.forEachIndexed { index, item ->
            val name = (item as? Emote)?.name
            if (name != null && !indexByName.containsKey(name)) indexByName[name] = index
        }
        for (emote in emotes) {
            val name = emote.name
            if (name.isNullOrBlank()) continue
            val existingIndex = indexByName[name]
            if (existingIndex == null) {
                indexByName[name] = target.size
                target.add(emote)
            } else {
                val existing = target[existingIndex] as Emote
                if (emotePrecedence(emote) < emotePrecedence(existing)) {
                    target[existingIndex] = emote
                }
            }
        }
    }
}

private fun emotePrecedence(emote: Emote): Int = when (emote.source) {
    Emote.PERSONAL_STV -> 0
    Emote.CHANNEL_STV -> 1
    Emote.CHANNEL_BTTV -> 2
    Emote.CHANNEL_FFZ -> 3
    Emote.CHANNEL_TWITCH -> 4
    Emote.GLOBAL_STV -> 5
    Emote.GLOBAL_BTTV -> 6
    Emote.GLOBAL_FFZ -> 7
    else -> 8
}

/** Replace only Twitch entries; preserve chatters and third-party emote precedence. */
internal fun replaceTwitchSuggestions(target: MutableList<Any?>, emotes: List<Emote>) {
    synchronized(target) {
        target.removeAll { it is Emote && !it.thirdParty }
        val names = target.mapNotNullTo(HashSet()) { (it as? Emote)?.name }
        for (emote in emotes) {
            val name = emote.name
            if (!name.isNullOrBlank() && names.add(name)) {
                target.add(emote)
            }
        }
    }
}
