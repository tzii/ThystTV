package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.VideoChatMessage
import com.github.andreyasadchy.xtra.ui.player.vodheatmap.VodChatActivity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What a recording's replay chat is good for besides being shown: the activity behind the seek-bar
 * heatmap and highlights, and search of a downloaded chat. Main thread only.
 */
internal class VodChatInsights(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val filter: () -> ChatDisplayFilter,
) {
    /** [revision] sets updates apart, as online chat keeps adding to one [activity]. */
    data class Update(val activity: VodChatActivity, val filter: ChatDisplayFilter, val revision: Int)

    private val _updates = MutableStateFlow<Update?>(null)
    val updates: StateFlow<Update?> = _updates

    val search = VodChatSearch(scope, filter, dispatcher)

    private var online: VodChatActivity? = null
    private var buildJob: Job? = null
    private var revision = 0

    /** The file is read again each time the player returns from the background. */
    fun onFileRead(messages: List<ChatMessage>, startTimeMs: Long, removedIds: Set<String>) {
        search.setArchive(VodChatArchive(messages, startTimeMs, removedIds))
        countArchive()
    }

    /** One page of online replay chat. Pages come from around the viewer's position, and repeat after seeks. */
    fun onPage(messages: List<VideoChatMessage>, startTimeMs: Long) {
        val offsets = messages.mapNotNull { it.offsetSeconds }
        if (offsets.isEmpty()) return
        val activity = online ?: VodChatActivity().also { online = it }
        val filter = filter()
        val startSecond = (startTimeMs / 1000).toInt()
        activity.markLoaded(offsets.min() - startSecond, offsets.max() - startSecond)
        for (message in messages) {
            val offset = message.offsetSeconds ?: continue
            val text = message.message?.takeIf(String::isNotBlank) ?: continue
            if (filter.hidesContent(message.userLogin, text)) continue
            activity.add(offset * 1000L - startTimeMs, message.id, message.userLogin, message.userName, text)
        }
        publish(activity, filter)
    }

    /**
     * A downloaded chat is counted again. Online messages aren't kept, so those already counted
     * stay in the curve, but no sample line gets past the new filter.
     */
    fun onFilterChanged() {
        if (search.archive.value != null) {
            search.refresh()
            countArchive()
        } else {
            online?.let { publish(it, filter()) }
        }
    }

    private fun countArchive() {
        val archive = search.archive.value ?: return
        val filter = filter()
        buildJob?.cancel()
        buildJob = scope.launch {
            publish(withContext(dispatcher) { archive.activity(filter) }, filter)
        }
    }

    private fun publish(activity: VodChatActivity, filter: ChatDisplayFilter) {
        if (activity.endSecond > 0) _updates.value = Update(activity, filter, ++revision) else _updates.value = null
    }
}
