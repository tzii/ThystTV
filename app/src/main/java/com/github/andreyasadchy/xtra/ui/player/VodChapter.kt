package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.model.ui.Game

/** Descriptions may arrive out of order. Unlabelled chapters must not inherit the previous link. */
internal fun vodChapterAt(chapters: List<Game>, positionMs: Long): Game? {
    var found: Game? = null
    var start = -1L
    for (chapter in chapters) {
        val at = chapter.vodPosition?.toLong() ?: continue
        if (at >= 0 && at <= positionMs && at > start) {
            found = chapter
            start = at
        }
    }
    if (found?.name.isNullOrBlank()) return null
    val duration = found?.vodDuration?.takeIf { it > 0 }
    return if (duration != null && positionMs - start >= duration) null else found
}
