package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import java.util.WeakHashMap

/** One chat session. The transcript deliberately keeps deleted rows, even with notices off. */
internal class ChatModeration(
    // Local file replay has a finite index and can seek back to any row in it.
    private val liveStore: ChatMessageStore? = null,
    private val recentLimit: Int = 4096,
) {
    private val deleted = linkedSetOf<String>()
    private val cleared = linkedMapOf<String?, Long>()

    // Keep a recent window for delayed and overlapping history. Never forget a moderation
    // decision for a row that can still appear in the transcript or its next batch.
    private fun compact() {
        val store = liveStore ?: return
        val threshold = 2 * (recentLimit + store.limit)
        if (deleted.size <= threshold && cleared.size <= threshold) return
        val rows = store.retainedAndQueued()
        if (deleted.size > threshold) {
            val keep = deleted.toList().takeLast(recentLimit).toMutableSet()
            rows.mapNotNullTo(keep) { it.id }
            deleted.retainAll(keep)
        }
        if (cleared.size > threshold) {
            val keep = cleared.keys.toList().takeLast(recentLimit).toMutableSet()
            keep.add(null) // room-wide cutoff
            for (row in rows) {
                row.userId?.let { keep.add("id:$it") }
                row.userLogin?.let { keep.add(it.lowercase()) }
            }
            cleared.keys.retainAll(keep)
        }
    }

    fun delete(id: String) {
        deleted.add(id)
        compact()
    }

    fun clear(notice: ChatMessage) {
        val until = notice.timestamp ?: System.currentTimeMillis()
        val keys = listOfNotNull(notice.userId?.let { "id:$it" }, notice.userLogin?.lowercase())
        for (key in keys.ifEmpty { listOf(null) }) {
            cleared[key] = maxOf(cleared.remove(key) ?: Long.MIN_VALUE, until)
        }
        compact()
    }

    fun removed(row: ChatMessage): Boolean {
        if (row.id in deleted) return true
        if (cleared.isEmpty()) return false
        val time = row.timestamp ?: Long.MIN_VALUE
        return cleared[null]?.let { time <= it } == true ||
            cleared[row.userLogin?.lowercase()]?.let { time <= it } == true ||
            cleared["id:${row.userId}"]?.let { time <= it } == true
    }
}

/** A projection of the current store, never of the socket, delay queue or live rewind log. */
internal class MissedChat {
    data class Match(val row: ChatMessage, val before: ChatMessage?, val after: ChatMessage?)

    // The store can change many times a second. Only run phrase regexes on new rows.
    private val matches = WeakHashMap<ChatMessage, Boolean>()

    fun invalidate() = matches.clear()

    // A viewer's own row can already be in the transcript ahead of the rewind clock.
    // Rebuild only when a tick crosses a row boundary or the clock disappears/returns.
    private var hasTime = false
    private var lastVisible = Long.MIN_VALUE
    private var firstFuture = Long.MAX_VALUE

    fun needsRewindUpdate(now: Long?): Boolean =
        if (now == null) hasTime else !hasTime || now < lastVisible || now >= firstFuture

    fun collectRewind(
        retained: List<ChatMessage>,
        moderation: ChatModeration,
        through: Long?,
        matchesRule: (ChatMessage) -> Boolean,
    ): List<Match> {
        hasTime = through != null
        if (through == null) return emptyList()
        lastVisible = Long.MIN_VALUE
        firstFuture = Long.MAX_VALUE
        for (row in retained) {
            val time = row.timestamp ?: continue
            if (time <= through) lastVisible = maxOf(lastVisible, time)
            else firstFuture = minOf(firstFuture, time)
        }
        return collect(retained, moderation, through, matchesRule)
    }

    fun collect(
        retained: List<ChatMessage>,
        moderation: ChatModeration,
        through: Long? = null,
        matchesRule: (ChatMessage) -> Boolean,
    ): List<Match> {
        val seen = HashSet<String>()
        val lines = retained.filter { row ->
            row.isViewerLine() && !moderation.removed(row) &&
                (through == null || (row.timestamp != null && row.timestamp <= through)) &&
                (row.id.isNullOrBlank() || seen.add(row.id))
        }
        return lines.mapIndexedNotNull { index, row ->
            if (matches.getOrPut(row) { matchesRule(row) }) {
                Match(row, lines.getOrNull(index - 1), lines.getOrNull(index + 1))
            } else null
        }
    }
}
