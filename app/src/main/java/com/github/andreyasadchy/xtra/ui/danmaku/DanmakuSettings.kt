package com.github.andreyasadchy.xtra.ui.danmaku

import android.content.SharedPreferences
import com.github.andreyasadchy.xtra.util.C

internal enum class DanmakuTextSize(val prefValue: String, val baseSp: Float) {
    SMALL("s", 16f),
    MEDIUM("m", 20f),
    LARGE("l", 24f),
    EXTRA_LARGE("xl", 28f);

    companion object {
        fun fromPrefValue(value: String?): DanmakuTextSize =
            entries.firstOrNull { it.prefValue == value } ?: MEDIUM
    }
}

internal enum class DanmakuArea(val prefValue: String, val fraction: Float) {
    QUARTER("25", 0.25f),
    HALF("50", 0.50f),
    THREE_QUARTERS("75", 0.75f),
    FULL("100", 1.0f);

    companion object {
        fun fromPrefValue(value: String?): DanmakuArea =
            entries.firstOrNull { it.prefValue == value } ?: HALF
    }
}

internal enum class DanmakuSpeed(val prefValue: String, val multiplier: Float) {
    SLOW("0.75", 0.75f),
    NORMAL("1.0", 1.0f),
    FAST("1.35", 1.35f),
    VERY_FAST("1.75", 1.75f);

    companion object {
        fun fromPrefValue(value: String?): DanmakuSpeed =
            entries.firstOrNull { it.prefValue == value } ?: NORMAL
    }
}

/**
 * Snapshot of all user-configurable Danmaku overlay preferences.
 * Off by default so standard docked and floating chat have zero overhead unless opted in.
 */
internal data class DanmakuSettings(
    val enabled: Boolean = DEFAULT_ENABLED,
    val opacityPercent: Int = DEFAULT_OPACITY,
    val speed: DanmakuSpeed = DanmakuSpeed.NORMAL,
    val area: DanmakuArea = DanmakuArea.HALF,
    val maxLanes: Int = DEFAULT_MAX_LANES,
    val textSize: DanmakuTextSize = DanmakuTextSize.MEDIUM,
    val showEmotes: Boolean = DEFAULT_SHOW_EMOTES,
    val showUsernames: Boolean = DEFAULT_SHOW_USERNAMES,
) {
    /** 0..255 alpha applied when drawing Danmaku items. */
    val alphaInt: Int
        get() = ((opacityPercent.coerceIn(MIN_OPACITY, MAX_OPACITY) * 255) + 50) / 100

    companion object {
        const val DEFAULT_ENABLED = false
        const val DEFAULT_OPACITY = 85
        const val MIN_OPACITY = 20
        const val MAX_OPACITY = 100
        const val DEFAULT_MAX_LANES = 8
        const val MIN_MAX_LANES = 2
        const val MAX_MAX_LANES = 16
        const val DEFAULT_SHOW_EMOTES = true
        const val DEFAULT_SHOW_USERNAMES = false

        val SETTINGS_KEYS = setOf(
            C.DANMAKU_ENABLED,
            C.DANMAKU_OPACITY,
            C.DANMAKU_SPEED,
            C.DANMAKU_AREA,
            C.DANMAKU_MAX_LANES,
            C.DANMAKU_TEXT_SIZE,
            C.DANMAKU_SHOW_EMOTES,
            C.DANMAKU_SHOW_USERNAMES,
        )

        fun read(prefs: SharedPreferences): DanmakuSettings = DanmakuSettings(
            enabled = prefs.getBoolean(C.DANMAKU_ENABLED, DEFAULT_ENABLED),
            opacityPercent = prefs.getInt(C.DANMAKU_OPACITY, DEFAULT_OPACITY).coerceIn(MIN_OPACITY, MAX_OPACITY),
            speed = DanmakuSpeed.fromPrefValue(prefs.getString(C.DANMAKU_SPEED, null)),
            area = DanmakuArea.fromPrefValue(prefs.getString(C.DANMAKU_AREA, null)),
            maxLanes = prefs.getInt(C.DANMAKU_MAX_LANES, DEFAULT_MAX_LANES).coerceIn(MIN_MAX_LANES, MAX_MAX_LANES),
            textSize = DanmakuTextSize.fromPrefValue(prefs.getString(C.DANMAKU_TEXT_SIZE, null)),
            showEmotes = prefs.getBoolean(C.DANMAKU_SHOW_EMOTES, DEFAULT_SHOW_EMOTES),
            showUsernames = prefs.getBoolean(C.DANMAKU_SHOW_USERNAMES, DEFAULT_SHOW_USERNAMES),
        )
    }
}
