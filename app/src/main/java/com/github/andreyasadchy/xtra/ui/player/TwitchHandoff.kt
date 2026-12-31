package com.github.andreyasadchy.xtra.ui.player

/** Construct public links from identifiers only. Never copy a playlist or signed request URL. */
internal object TwitchHandoff {
    private val login = Regex("[A-Za-z0-9_]{1,25}")
    private val video = Regex("[1-9][0-9]{0,18}")

    fun live(channel: String?): String? =
        channel?.takeIf(login::matches)?.let { "https://www.twitch.tv/$it" }

    fun recording(id: String?, positionMs: Long?, hidden: Boolean): String? {
        if (hidden || id == null || !video.matches(id) || id.toLongOrNull() == null) return null
        // Explicit zero matters when the receiving player has a saved position.
        val timestamp = positionMs?.takeIf { it in 0L..604_800_000L }?.let { "?t=${it / 1000}s" }.orEmpty()
        return "https://www.twitch.tv/videos/$id$timestamp"
    }
}
