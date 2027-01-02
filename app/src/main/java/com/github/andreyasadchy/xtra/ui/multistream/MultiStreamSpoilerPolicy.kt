package com.github.andreyasadchy.xtra.ui.multistream

import android.content.SharedPreferences
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.common.SpoilerShield
import com.github.andreyasadchy.xtra.ui.common.SpoilerShieldRules
import com.github.andreyasadchy.xtra.ui.common.spoilerSubject
import com.github.andreyasadchy.xtra.util.C

/**
 * Pure Spoiler Shield masking rules for Multi-Stream tiles and stream picker rows.
 *
 * When a channel or category is protected by Spoiler Shield, titles and categories (plus
 * thumbnails in the stream picker when thumbnail hiding is enabled) are masked while keeping
 * channel names visible so the viewer still knows which stream is in each slot.
 */
object MultiStreamSpoilerPolicy {

    data class MaskedStreamDisplay(
        val channelName: String,
        val title: String?,
        val category: String?,
        val viewerCount: Int?,
        val isShielded: Boolean,
        val hideTitle: Boolean,
        val hideCategory: Boolean,
        val hideThumbnail: Boolean,
    )

    internal fun maskStream(
        stream: Stream,
        rules: SpoilerShieldRules,
        hideTitlesPref: Boolean,
        hideThumbnailsPref: Boolean,
    ): MaskedStreamDisplay {
        val subject = stream.spoilerSubject()
        val protected = rules.protects(subject)
        val hideTitle = protected && hideTitlesPref
        val hideCategory = protected && hideTitlesPref
        val hideThumbnail = protected && hideThumbnailsPref
        return MaskedStreamDisplay(
            channelName = stream.channelName?.takeIf { it.isNotBlank() }
                ?: stream.channelLogin.orEmpty(),
            title = if (hideTitle) null else stream.title?.takeIf { it.isNotBlank() },
            category = if (hideCategory) null else stream.gameName?.takeIf { it.isNotBlank() },
            viewerCount = if (protected) null else stream.viewerCount,
            isShielded = protected,
            hideTitle = hideTitle,
            hideCategory = hideCategory,
            hideThumbnail = hideThumbnail,
        )
    }

    fun maskStream(stream: Stream, prefs: SharedPreferences, nowMs: Long = System.currentTimeMillis()): MaskedStreamDisplay {
        return maskStream(
            stream = stream,
            rules = SpoilerShield.rules(prefs, nowMs),
            hideTitlesPref = prefs.getBoolean(C.SPOILER_SHIELD_HIDE_TITLES, true),
            hideThumbnailsPref = prefs.getBoolean(C.SPOILER_SHIELD_HIDE_THUMBNAILS, true),
        )
    }
}
