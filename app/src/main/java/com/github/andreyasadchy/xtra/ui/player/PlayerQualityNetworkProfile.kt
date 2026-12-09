package com.github.andreyasadchy.xtra.ui.player

import android.content.SharedPreferences
import android.net.NetworkCapabilities
import androidx.annotation.StringRes
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.util.C

internal enum class PlayerQualityNetworkProfile {
    WIFI,
    METERED_WIFI,
    CELLULAR;

    @StringRes
    fun displayNameRes(): Int = when (this) {
        WIFI -> R.string.network_profile_wifi
        METERED_WIFI -> R.string.network_profile_metered_wifi
        CELLULAR -> R.string.network_profile_mobile_data
    }

    fun qualityPreference(preferences: SharedPreferences): String? = when (this) {
        WIFI -> preferences.getString(C.PLAYER_DEFAULTQUALITY, "saved")
        CELLULAR -> preferences.getString(C.PLAYER_DEFAULT_CELLULAR_QUALITY, "saved")
        METERED_WIFI -> {
            val meteredWifiQuality = preferences.getString(
                C.PLAYER_DEFAULT_METERED_WIFI_QUALITY,
                USE_MOBILE_DATA_QUALITY,
            )
            if (meteredWifiQuality == USE_MOBILE_DATA_QUALITY) {
                preferences.getString(C.PLAYER_DEFAULT_CELLULAR_QUALITY, "saved")
            } else {
                meteredWifiQuality
            }
        }
    }

    companion object {
        const val USE_MOBILE_DATA_QUALITY = "mobile_data"

        fun from(networkCapabilities: NetworkCapabilities?): PlayerQualityNetworkProfile = when {
            networkCapabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> CELLULAR
            networkCapabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                !networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> METERED_WIFI
            else -> WIFI
        }
    }
}

/**
 * Resolve the configured quality for [profile] against [qualities]. If a profile requests
 * `chat_only` on a VoD where chat-only is unavailable, fall back to `audio_only` before picking
 * the default video rung so metered connections don't silently jump to source/auto video.
 */
internal fun resolveNetworkDefaultQuality(
    profile: PlayerQualityNetworkProfile,
    preferences: SharedPreferences,
    qualities: List<VideoQuality>,
): VideoQuality? {
    val configured = profile.qualityPreference(preferences)?.substringBefore(" ")
    return if (configured == "saved") {
        PlayerQualityPreferences.resolve(preferences, qualities)
    } else {
        selectPreferredQuality(qualities, configured)
            ?: configured?.takeIf { it.equals("chat_only", ignoreCase = true) }
                ?.let { qualities.find { quality -> quality.name == "audio_only" } }
    } ?: qualities.firstOrNull()
}

/**
 * Apply automatic network policy while playback quality is still automatic for live streams and
 * online VoDs (clips and offline recordings are excluded). Audio-only and chat-only chosen by a
 * network default stay automatic, so returning to Wi-Fi restores video. Manual quality and
 * audio-only toggles set [userChangedQuality].
 */
internal fun shouldReapplyNetworkQuality(
    videoType: String?,
    userChangedQuality: Boolean,
    autoSwitchEnabled: Boolean = true,
    isLocalReplay: Boolean = false,
): Boolean =
    autoSwitchEnabled &&
        !isLocalReplay &&
        (videoType == PlayerFragment.STREAM || videoType == PlayerFragment.VIDEO) &&
        !userChangedQuality

/** Never strip video out of an active PiP window on a background network handoff. */
internal fun shouldAllowNetworkQualityTarget(
    target: VideoQuality,
    inPipMode: Boolean,
): Boolean = !inPipMode || (target.name != "audio_only" && target.name != "chat_only")
