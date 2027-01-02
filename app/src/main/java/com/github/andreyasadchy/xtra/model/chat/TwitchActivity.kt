package com.github.andreyasadchy.xtra.model.chat

/** Positive Twitch event fields only. An ordinary message such as "Cheer500" is not a Cheer. */
internal fun String?.eventCount(): Int? =
    this?.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toIntOrNull()?.takeIf { it > 0 }

internal fun Map<String, String?>.watchStreak(userNotice: Boolean): Int? =
    if (userNotice && this["msg-id"] == "viewermilestone" && this["msg-param-category"] == "watch-streak") {
        this["msg-param-value"].eventCount()
    } else null

/** Last evidence still in the live chat window. Never a wallet balance or a daily watch counter. */
internal data class TwitchActivity(val streak: Int?, val cheer: Int?) {
    companion object {
        private val twitchId = Regex("[1-9][0-9]{0,31}")

        fun recent(
            messages: List<ChatMessage>,
            viewer: String?,
            channel: String?,
            removed: (ChatMessage) -> Boolean = { false },
        ): TwitchActivity? {
            if (viewer == null || channel == null || !twitchId.matches(viewer) || !twitchId.matches(channel)) return null
            var streak: Int? = null
            var cheer: Int? = null
            for (row in messages.asReversed()) {
                if (row.userId != viewer || row.activityChannelId != channel || row.id.isNullOrBlank() || removed(row)) continue
                streak = streak ?: row.watchStreak
                cheer = cheer ?: row.bits
                if (streak != null && cheer != null) break
            }
            return if (streak == null && cheer == null) null else TwitchActivity(streak, cheer)
        }
    }
}
