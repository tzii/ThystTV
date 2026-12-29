package com.github.andreyasadchy.xtra.ui.settings

import androidx.annotation.StringRes
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.R

/**
 * A setting worth pointing out after an update.
 *
 * @param key the preference's key in its settings XML, which also provides its title and screen
 * @param version the release that added the setting, or last gave it something new
 * @param added false for an older setting that only gained something, which gets no "New" pill
 * @param title the feature's name, where the setting's own title doesn't say it
 */
internal data class SettingHighlight(
    val key: String,
    val version: String,
    @StringRes val description: Int,
    val added: Boolean = true,
    @StringRes val title: Int? = null,
)

/**
 * The one list behind Settings → What's new and the "New" pills. When a release adds a setting
 * people should find, add a line here. Nothing needs removing for a release: pills go away and
 * entries move to "Earlier highlights" once their version is [RECENT_MINOR_VERSIONS] behind.
 */
internal object NewSettingsRegistry {
    /** The installed minor version and the one before it, so 1.9.x marks settings from 1.8 and 1.9. */
    private const val RECENT_MINOR_VERSIONS = 2

    /** Newest first, in the order What's new lists them. */
    val highlights = listOf(
        SettingHighlight("danmaku_enabled", "1.9.2", R.string.whats_new_danmaku),
        SettingHighlight("player_hold_speed_2x", "1.9.2", R.string.whats_new_hold_speed_2x),
        SettingHighlight("ui_continue_watching", "1.9.2", R.string.whats_new_continue_watching),
        SettingHighlight("chat_highlight_users", "1.9.2", R.string.whats_new_chat_highlight_users),
        SettingHighlight("chat_highlight_phrases", "1.9.2", R.string.whats_new_chat_highlight_phrases),
        SettingHighlight("player_live_dvr", "1.9.0", R.string.whats_new_rewind_buffer, added = false),
        SettingHighlight("chat_delay", "1.9.0", R.string.whats_new_chat_delay),
        SettingHighlight("chat_filter_users", "1.9.0", R.string.whats_new_chat_filter_users),
        SettingHighlight("chat_filter_phrases", "1.9.0", R.string.whats_new_chat_filter_phrases),
        SettingHighlight("ui_reverse_portrait", "1.9.0", R.string.whats_new_reverse_portrait),
        SettingHighlight("chat_alternating_backgrounds", "1.8.2", R.string.whats_new_alternating_backgrounds),
        SettingHighlight("player_twitch_vod_resume", "1.8.0", R.string.whats_new_vod_sync),
        SettingHighlight("player_auto_switch_network_quality", "1.8.0", R.string.whats_new_network_quality),
        SettingHighlight("spoiler_shield_manage", "1.6.0", R.string.whats_new_spoiler_shield, title = R.string.spoiler_shield),
    )

    /** Keys of the settings that show a "New" pill in [installedVersion]. */
    fun newKeys(
        installedVersion: String = BuildConfig.VERSION_NAME,
        highlights: List<SettingHighlight> = this.highlights,
    ): Set<String> = highlights.filter { it.added && isRecent(it.version, installedVersion) }.mapTo(mutableSetOf()) { it.key }

    /** [highlights] by "major.minor", newest first; the null group at the end holds the older ones. */
    fun groups(
        installedVersion: String = BuildConfig.VERSION_NAME,
        highlights: List<SettingHighlight> = this.highlights,
    ): Map<String?, List<SettingHighlight>> {
        val (recent, earlier) = highlights.partition { isRecent(it.version, installedVersion) }
        return buildMap {
            putAll(recent.groupBy { highlight -> minorVersion(highlight.version).let { "${it.first}.${it.second}" } })
            if (earlier.isNotEmpty()) put(null, earlier)
        }
    }

    /** Also true for a version still in development, whose settings merge before the version bump. */
    fun isRecent(version: String, installedVersion: String): Boolean {
        val (major, minor) = minorVersion(version)
        val (installedMajor, installedMinor) = minorVersion(installedVersion)
        return major > installedMajor || (major == installedMajor && installedMinor - minor < RECENT_MINOR_VERSIONS)
    }

    /** "1.9.1-DEBUG" is 1 to 9. */
    private fun minorVersion(version: String): Pair<Int, Int> {
        val parts = version.substringBefore('-').split('.')
        return (parts.getOrNull(0)?.toIntOrNull() ?: 0) to (parts.getOrNull(1)?.toIntOrNull() ?: 0)
    }
}
