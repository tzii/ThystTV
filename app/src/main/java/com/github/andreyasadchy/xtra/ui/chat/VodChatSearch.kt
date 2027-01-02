package com.github.andreyasadchy.xtra.ui.chat

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The search over one downloaded chat. It lives in the chat's view model, so the query and the
 * open sheet survive a recreated view. Main thread only, apart from the scan itself.
 */
internal class VodChatSearch(
    private val scope: CoroutineScope,
    private val filter: () -> ChatDisplayFilter,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    data class State(
        val query: String = "",
        val hits: List<VodChatHit> = emptyList(),
        val hasMore: Boolean = false,
        val searching: Boolean = false,
        /** Spoiler protection is on, so only chat up to the viewer's position was searched. */
        val stopsAtPosition: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** Null until the chat file is read, and for good when it has no usable chat. */
    val archive = MutableStateFlow<VodChatArchive?>(null)
    val isOpen = MutableStateFlow(false)

    /** Set while the player's view exists. A position here means nothing later may be shown. */
    var spoilerLimitMs: () -> Long? = { 0L }
    var durationMs: () -> Long = { 0L }

    private var job: Job? = null
    private var searchedLimit: Long? = null

    fun setArchive(next: VodChatArchive) {
        archive.value = next
        refresh()
    }

    fun setQuery(query: String) {
        if (query == _state.value.query) return
        run(query, TYPING_DELAY_MS)
    }

    /** The chat or the spoiler rules changed under the same query. */
    fun refresh() = run(_state.value.query, 0)

    /** Nothing found under the old filter may stay up while the next scan runs. */
    fun onFilterChanged() {
        _state.update { it.copy(hits = emptyList(), hasMore = false, searching = it.query.isNotBlank() && archive.value != null) }
        refresh()
    }

    /**
     * With spoiler protection the limit follows playback. Called after a seek or a protection
     * change, and about once a second while the sheet is open.
     */
    fun onPositionTick() {
        val limit = spoilerLimitMs()
        if (_state.value.query.isBlank()) {
            if ((limit != null) != _state.value.stopsAtPosition) refresh()
            return
        }
        val searched = searchedLimit
        when {
            limit == searched -> return
            // After a seek back, later lines go at once and not when the next scan ends.
            limit == null || searched == null || limit < searched -> refresh()
            limit - searched >= LIMIT_STEP_MS -> refresh()
        }
    }

    /** Checked again on tap, since playback may have moved since the list was drawn. */
    fun canSeekTo(positionMs: Long): Boolean = spoilerLimitMs()?.let { positionMs <= it } != false

    private fun run(query: String, delayMs: Long) {
        job?.cancel()
        val limit = spoilerLimitMs()
        val previous = searchedLimit
        searchedLimit = limit
        val archive = archive.value
        if (query.isBlank() || archive == null) {
            _state.value = State(query = query, stopsAtPosition = limit != null)
            return
        }
        _state.update {
            // Repeating a search as playback goes on shouldn't replace "No matches" with "Searching" each time.
            it.copy(query = query, searching = it.searching || it.query != query, stopsAtPosition = limit != null).upTo(limit, previous)
        }
        job = scope.launch {
            delay(delayMs)
            val found = archive.search(query, filter(), durationMs(), limit, dispatcher)
            _state.value = State(query, found.hits, found.hasMore, false, limit != null).upTo(spoilerLimitMs(), limit)
        }
    }

    /** [searched] is the limit these results came from. "There are more" would be about later chat if it was further on. */
    private fun State.upTo(limit: Long?, searched: Long?) = if (limit == null) this else copy(
        hits = hits.filter { it.positionMs <= limit },
        hasMore = hasMore && searched != null && searched <= limit,
    )

    private companion object {
        const val TYPING_DELAY_MS = 200L
        const val LIMIT_STEP_MS = 5_000L
    }
}
