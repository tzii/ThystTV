package com.github.andreyasadchy.xtra.util

import android.os.Build
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.ui.chat.translation.ChatTranslation
import com.github.andreyasadchy.xtra.ui.chat.translation.chatTranslationBackend
import com.github.andreyasadchy.xtra.ui.player.CastSdk

/**
 * Features that only some builds ship. The GitHub build has all of them; F-Droid's build has
 * none. Settings restored from another build must not switch on a feature this one lacks.
 */
internal object BuildFeatures {
    /** The in-app APK updater, which installs releases from GitHub. */
    val selfUpdater: Boolean get() = BuildConfig.SELF_UPDATER

    /** Experimental Google Cast. */
    val cast: Boolean get() = CastSdk.AVAILABLE

    /** Null without a translation library, or on a device it can't run on (arm64 only). */
    val chatTranslation: ChatTranslation?
        get() = chatTranslationBackend?.takeIf { Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "arm64-v8a" }

    /** Settings rows for features this build or device lacks, hidden from screens and search. */
    fun hiddenPreferenceKeys(
        translation: Boolean = chatTranslation != null,
        cast: Boolean = this.cast,
        selfUpdater: Boolean = this.selfUpdater,
        debug: Boolean = BuildConfig.DEBUG,
    ): Set<String> = buildSet {
        if (!translation) addAll(TRANSLATION_KEYS)
        if (!cast) addAll(CAST_KEYS)
        if (!selfUpdater) addAll(UPDATER_KEYS)
        if (!debug) addAll(DEBUG_BUILD_KEYS)
    }

    val TRANSLATION_KEYS = setOf("chat_translate", "downloaded_languages", "chat_translate_target")
    val CAST_KEYS = setOf("player_cast", "player_cast_keep_on_exit")
    val UPDATER_KEYS = setOf("new_version_available", "check_updates", "update_settings")
    /** Experiments that exist only in debug builds. */
    val DEBUG_BUILD_KEYS = setOf("debug_twitch_resume_probe")
}
