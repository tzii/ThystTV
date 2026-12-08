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

/** Replace only Twitch entries; preserve chatters and third-party emote precedence. */
internal fun replaceTwitchSuggestions(target: MutableList<Any?>, emotes: List<Emote>) {
    synchronized(target) {
        target.removeAll { it is Emote && !it.thirdParty }
        for (emote in emotes) {
            if (!emote.name.isNullOrBlank() && emote !in target) {
                target.add(emote)
            }
        }
    }
}
