package com.github.andreyasadchy.xtra.ui.player.vodheatmap

import com.github.andreyasadchy.xtra.ui.common.SpoilerShieldRules
import com.github.andreyasadchy.xtra.ui.common.SpoilerSubject

/**
 * Whether what chat did later in a recording must stay hidden: the heatmap and highlights
 * disappear, and chat search stops at the viewer's position.
 *
 * This is stricter than hiding a title. It applies even if the viewer turned title hiding off, and
 * one protected chapter protects the whole recording, because a spike outside it can give it away.
 */
internal object VodChatSpoilerGate {
    fun isProtected(
        rules: SpoilerShieldRules,
        /** The recording as listed, then each chapter in it. */
        subjects: List<SpoilerSubject>,
        /** Chapters can still turn out to be in a protected category, so wait for them. */
        chaptersUnknown: Boolean,
        spoilerFreeVideos: Boolean,
    ): Boolean = spoilerFreeVideos ||
        (chaptersUnknown && rules.categories.isNotEmpty()) ||
        subjects.any(rules::protects)
}
