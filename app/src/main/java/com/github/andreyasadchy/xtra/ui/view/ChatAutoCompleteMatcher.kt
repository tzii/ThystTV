package com.github.andreyasadchy.xtra.ui.view

import com.github.andreyasadchy.xtra.model.chat.Chatter
import com.github.andreyasadchy.xtra.model.chat.Emote
import java.util.Locale

private const val TIER_EXACT = 0
private const val TIER_PREFIX = 1
private const val TIER_CONTAINS = 2
private const val TIER_SUBSEQUENCE = 3

/**
 * Ranks chat autocomplete items (`:emote` and `@chatter`) in linear time per candidate without
 * backtracking regexes.
 *
 * Match tiers:
 * 0. Exact case-insensitive match
 * 1. Prefix match
 * 2. Substring match
 * 3. Ordered subsequence match
 *
 * Within a tier, channel emotes rank ahead of global/personal emotes, followed by shorter names
 * and then original insertion order.
 */
internal fun <T> filterAutoCompleteSuggestions(items: List<T?>, constraint: CharSequence?): MutableList<T?> {
    if (constraint.isNullOrBlank()) return mutableListOf()
    val raw = constraint.toString()
    val emoteMode = raw.startsWith(':')
    val chatterMode = raw.startsWith('@')
    val query = if (emoteMode || chatterMode) {
        raw.substring(1).lowercase(Locale.ROOT)
    } else {
        raw.lowercase(Locale.ROOT)
    }

    data class RankedItem<T>(
        val item: T?,
        val tier: Int,
        val channelPriority: Int,
        val nameLength: Int,
        val index: Int,
    )

    val matched = ArrayList<RankedItem<T>>()
    for (index in items.indices) {
        val item = items[index] ?: continue
        val candidateName: String
        val channelPriority: Int
        when {
            emoteMode -> {
                if (item !is Emote) continue
                val name = item.name?.takeIf { it.isNotBlank() } ?: continue
                candidateName = name
                channelPriority = if (item.isChannelEmote) 0 else 1
            }
            chatterMode -> {
                if (item !is Chatter) continue
                val name = item.name?.takeIf { it.isNotBlank() } ?: continue
                candidateName = name
                channelPriority = 1
            }
            else -> {
                val text = item.toString()
                if (text.isBlank()) continue
                candidateName = text
                channelPriority = if (item is Emote && item.isChannelEmote) 0 else 1
            }
        }

        val tier = matchTier(candidateName.lowercase(Locale.ROOT), query)
        if (tier >= 0) {
            matched.add(RankedItem(item, tier, channelPriority, candidateName.length, index))
        }
    }

    matched.sortWith(
        compareBy<RankedItem<T>> { it.tier }
            .thenBy { it.channelPriority }
            .thenBy { it.nameLength }
            .thenBy { it.index }
    )
    return matched.mapTo(ArrayList(matched.size)) { it.item }
}

private fun matchTier(candidateLower: String, queryLower: String): Int {
    if (queryLower.isEmpty()) return TIER_PREFIX
    if (candidateLower == queryLower) return TIER_EXACT
    if (candidateLower.startsWith(queryLower)) return TIER_PREFIX
    if (candidateLower.contains(queryLower)) return TIER_CONTAINS
    if (isSubsequence(candidateLower, queryLower)) return TIER_SUBSEQUENCE
    return -1
}

private fun isSubsequence(candidate: String, query: String): Boolean {
    var q = 0
    for (i in candidate.indices) {
        if (candidate[i] == query[q]) {
            q++
            if (q == query.length) return true
        }
    }
    return false
}
