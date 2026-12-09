package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.model.ui.Stream

internal object TvChannelSwitcherPolicy {

    /**
     * Checks whether [stream] represents the channel currently being played.
     * Matches by non-blank channel ID first, falling back to case-insensitive login.
     */
    fun isCurrentChannel(
        stream: Stream,
        currentChannelId: String?,
        currentChannelLogin: String?,
    ): Boolean {
        val streamId = stream.channelId?.takeIf { it.isNotBlank() }
        val activeId = currentChannelId?.takeIf { it.isNotBlank() }
        if (streamId != null && activeId != null) {
            return streamId == activeId
        }
        val streamLogin = stream.channelLogin?.takeIf { it.isNotBlank() }
        val activeLogin = currentChannelLogin?.takeIf { it.isNotBlank() }
        return streamLogin != null && activeLogin != null && streamLogin.equals(activeLogin, ignoreCase = true)
    }

    /**
     * Deduplicates live followed channels by channel ID / login and orders them by viewer count
     * descending (ties broken by display name / login for stable D-pad ordering).
     */
    fun prepareChannels(streams: List<Stream>): List<Stream> {
        val seen = HashSet<String>()
        val deduped = ArrayList<Stream>(streams.size)
        for (stream in streams) {
            val key = stream.channelId?.takeIf { it.isNotBlank() }
                ?: stream.channelLogin?.takeIf { it.isNotBlank() }?.lowercase()
                ?: continue
            if (seen.add(key)) {
                deduped.add(stream)
            }
        }
        deduped.sortWith(
            compareByDescending<Stream> { it.viewerCount ?: -1 }
                .thenBy { (it.channelName ?: it.channelLogin).orEmpty().lowercase() }
        )
        return deduped
    }

    /**
     * Picks the initial row to focus when opening the switcher:
     * - If the user opened with Channel Up/Down, focus the next/previous channel relative to current.
     * - Otherwise focus the currently watching channel (or index 0 if not in the list).
     */
    fun initialFocusIndex(
        streams: List<Stream>,
        currentChannelId: String?,
        currentChannelLogin: String?,
        stepDelta: Int = 0,
    ): Int {
        if (streams.isEmpty()) return -1
        val currentIndex = streams.indexOfFirst { isCurrentChannel(it, currentChannelId, currentChannelLogin) }
        if (currentIndex < 0) return 0
        if (stepDelta == 0) return currentIndex
        val size = streams.size
        return ((currentIndex + stepDelta) % size + size) % size
    }
}
