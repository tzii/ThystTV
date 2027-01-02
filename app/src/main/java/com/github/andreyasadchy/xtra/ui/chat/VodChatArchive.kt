package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.ui.player.vodheatmap.VodChatActivity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A chat line and where it was written in the downloaded file. */
internal data class VodChatHit(val positionMs: Long, val sender: String, val text: String)

internal data class VodChatHits(val hits: List<VodChatHit>, val hasMore: Boolean)

/**
 * The parsed chat of a downloaded recording. The file's times count from the original broadcast or
 * VoD, and [startTimeMs] is where this recording starts in it. Nothing else may subtract it again.
 */
internal class VodChatArchive(
    private val messages: List<ChatMessage>,
    private val startTimeMs: Long,
    private val removedIds: Set<String> = emptySet(),
) {
    /** Calls [visit] for each line a viewer wrote that is neither hidden by the user nor moderated. */
    private suspend inline fun forEachLine(filter: ChatDisplayFilter, visit: (ChatMessage, String, Long) -> Unit) {
        val context = currentCoroutineContext()
        for ((index, row) in messages.withIndex()) {
            // Before any filtering, so a scan over nothing but hidden chat stops too.
            if (index % CANCEL_CHECK_ROWS == 0) context.ensureActive()
            // The quoted line above a reply is in the list as its own row too.
            if (row.isReply || row.timestamp == null || row.message.isNullOrBlank() || row.id in removedIds) continue
            val line = filter.visibleLine(row) ?: continue
            val text = line.message?.takeIf(String::isNotBlank) ?: continue
            val position = row.timestamp - startTimeMs
            // Replay also shows up to 20 seconds of chat from before its start.
            if (position >= -CHAT_BEFORE_START_MS) visit(line, text, position.coerceAtLeast(0))
        }
    }

    /**
     * Lines whose text or sender contains [query], oldest first. [durationMs] of 0 or less means
     * unknown. With [throughMs], nothing later is returned or counted. The work happens on
     * [dispatcher] and stops soon after the caller is cancelled.
     */
    suspend fun search(
        query: String,
        filter: ChatDisplayFilter,
        durationMs: Long,
        throughMs: Long?,
        dispatcher: CoroutineDispatcher,
        limit: Int = MAX_HITS,
    ): VodChatHits = withContext(dispatcher) {
        val text = query.trim()
        val login = text.removePrefix("@")
        if (login.isEmpty()) return@withContext VodChatHits(emptyList(), false)
        val last = minOf(durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE, throughMs ?: Long.MAX_VALUE)
        val hits = mutableListOf<VodChatHit>()
        fun result(hasMore: Boolean) = VodChatHits(hits.sortedBy { it.positionMs }, hasMore)
        forEachLine(filter) { row, body, position ->
            if (position <= last && (body.contains(text, ignoreCase = true) ||
                    row.userLogin?.contains(login, ignoreCase = true) == true ||
                    row.userName?.contains(login, ignoreCase = true) == true)
            ) {
                // The file is in order apart from lines sent in the same moment, so the first ones found do.
                if (hits.size == limit) return@withContext result(hasMore = true)
                hits += VodChatHit(position, row.senderLabel(), body)
            }
        }
        result(hasMore = false)
    }

    /** Stops soon after the caller is cancelled. */
    suspend fun activity(filter: ChatDisplayFilter): VodChatActivity = VodChatActivity().also { activity ->
        forEachLine(filter) { row, text, position ->
            activity.add(position, row.id, row.userLogin, row.userName, text)
        }
        // The whole file is here, so silence in it is real.
        if (activity.endSecond > 0) activity.markLoaded(0, VodChatActivity.MAX_SECONDS - 1)
    }

    /** The login as well when the display name is another spelling or script, since search finds both. */
    private fun ChatMessage.senderLabel(): String {
        val name = userName?.takeIf(String::isNotBlank) ?: return userLogin.orEmpty()
        return if (userLogin.isNullOrBlank() || userLogin.equals(name, ignoreCase = true)) name else "$name ($userLogin)"
    }

    companion object {
        const val MAX_HITS = 200
        private const val CHAT_BEFORE_START_MS = 20_000L
        private const val CANCEL_CHECK_ROWS = 512
    }
}
