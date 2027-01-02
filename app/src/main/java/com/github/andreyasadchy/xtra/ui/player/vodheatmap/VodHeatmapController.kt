package com.github.andreyasadchy.xtra.ui.player.vodheatmap

import com.github.andreyasadchy.xtra.ui.chat.VodChatInsights
import com.github.andreyasadchy.xtra.ui.view.VodTimeBar

/** Connects one player view's seek bar to the chat loaded for its recording. */
internal class VodHeatmapController(
    private val bar: VodTimeBar,
    private val isProtected: () -> Boolean,
) {
    private var chat: VodChatInsights.Update? = null

    init {
        bar.onDurationChanged = ::refresh
    }

    fun onChatLoaded(update: VodChatInsights.Update?) {
        chat = update
        refresh()
    }

    /** Also after a Spoiler Shield change, which can hide or bring back the curve. */
    fun refresh() {
        val activity = chat?.activity
        bar.setChatActivity(
            if (activity == null || isProtected()) null else VodHeatmap.levels(activity, bar.durationMs)
        )
    }

    /** Null when highlights must not be offered at all: no chat yet, or Spoiler Shield hides them. */
    fun peaks(): List<ChatPeak>? {
        val chat = chat ?: return null
        if (isProtected()) return null
        return VodHeatmap.peaks(chat.activity, bar.durationMs, chat.filter)
    }

    fun hasHighlights(): Boolean = chat != null && !isProtected()

    fun release() {
        bar.onDurationChanged = null
        chat = null
    }
}
