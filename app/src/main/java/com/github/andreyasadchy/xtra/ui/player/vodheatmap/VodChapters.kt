package com.github.andreyasadchy.xtra.ui.player.vodheatmap

import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.model.ui.VodChapter
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.ui.chat.VodChatArchive
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** The chapters saved with a downloaded VoD, so Spoiler Shield knows its categories offline too. */
internal object VodChapters {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(chapters: List<VodChapter>): String = json.encodeToString(chapters)

    /** Null when they aren't known. An empty list is an answer: the VoD never changed category. */
    fun decode(raw: String?): List<VodChapter>? = try {
        raw?.let { json.decodeFromString<List<VodChapter>>(it) }
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Asks Twitch, and returns null when there is no answer or nothing to ask about. */
    suspend fun fetch(
        video: OfflineVideo,
        repository: GraphQLRepository,
        networkLibrary: String?,
        gqlHeaders: Map<String, String>,
    ): List<VodChapter>? {
        // A clip has one category, and a recorded stream doesn't know which VoD it became.
        val videoId = video.videoId?.takeIf { it.isNotBlank() && video.clipId.isNullOrBlank() && !video.live } ?: return null
        return try {
            repository.loadVideoChapters(networkLibrary, gqlHeaders, videoId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * The chapters a download from [startMs] of its VoD has chat from. All of them when it can't
     * be told, because leaving one out could show what it was meant to hide.
     */
    fun during(chapters: List<VodChapter>, startMs: Long?, durationMs: Long?): List<VodChapter> {
        if (startMs == null || startMs < 0 || durationMs == null || durationMs <= 0) return chapters
        if (chapters.any { it.startMs == null }) return chapters
        val sorted = chapters.sortedBy { it.startMs }
        // Chat files start on a whole second, and keep a little chat from before it.
        val from = startMs / 1000 * 1000 - VodChatArchive.CHAT_BEFORE_START_MS
        val to = startMs + durationMs
        return sorted.filterIndexed { index, chapter ->
            chapter.startMs!! <= to && (sorted.getOrNull(index + 1)?.startMs ?: Long.MAX_VALUE) > from
        }
    }
}
