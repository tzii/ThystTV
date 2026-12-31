package com.github.andreyasadchy.xtra.repository

import android.content.SharedPreferences
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.model.VideoPosition
import com.github.andreyasadchy.xtra.ui.player.VodResumePolicy
import com.github.andreyasadchy.xtra.util.C
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Who last opened a VoD, never its title, thumbnail or progress.
 *
 * @param durationSeconds null while Twitch is still processing the recording, as it can grow
 * @param unownedPositionMs the saved position found when [owner] first opened the VoD. It may be
 * another account's, so it doesn't count as this account's progress.
 */
@Serializable
internal data class ContinueWatchingEntry(
    val owner: String,
    val videoId: Long,
    val openedAt: Long,
    val durationSeconds: Int? = null,
    val unownedPositionMs: Long? = null,
)

internal data class VideoProgress(val videoId: Long, val positionMs: Long)

/**
 * The video_positions table is shared by every account on the device. This records which
 * account each VoD's position belongs to: the one that opened it last. It lives in the account
 * storage, outside settings backups, and rows saved before it existed belong to nobody.
 */
internal class ContinueWatchingStore(private val accounts: SharedPreferences) {

    val owner: String
        get() = accounts.getString(C.USER_ID, null)?.takeIf { it.isNotBlank() } ?: GUEST

    fun entries(): List<ContinueWatchingEntry> = try {
        accounts.getString(KEY, null)?.let { json.decodeFromString<List<ContinueWatchingEntry>>(it) }.orEmpty()
    } catch (_: SerializationException) {
        emptyList()
    } catch (_: IllegalArgumentException) {
        emptyList()
    }

    /** Refreshes the current account's own entry; false if it has none for [videoId]. */
    fun reopen(owner: String, videoId: Long, durationSeconds: Int?, now: Long): Boolean = synchronized(lock) {
        val entries = entries()
        val own = entries.find { it.videoId == videoId && it.owner == owner } ?: return false
        bumpGenerationLocked(videoId)
        write(entries - own + own.copy(openedAt = now, durationSeconds = durationSeconds))
        true
    }

    fun add(entry: ContinueWatchingEntry) = synchronized(lock) {
        bumpGenerationLocked(entry.videoId)
        write(entries().filterNot { it.videoId == entry.videoId } + entry)
    }

    /**
     * Writes [entry] only if no newer open/release/dismiss/clear has happened for [entry.videoId]
     * since [generation] was reserved by [releaseAndNextGeneration].
     */
    fun addIfCurrent(entry: ContinueWatchingEntry, generation: Long): Boolean = synchronized(lock) {
        if (currentGenerationLocked(entry.videoId) != generation) return false
        write(entries().filterNot { it.videoId == entry.videoId } + entry)
        true
    }

    /**
     * Another account is about to overwrite this VoD's position, so its former owner loses it.
     * Returns false when that owner's player may still be running and could save once more.
     */
    fun release(owner: String, videoId: Long, mediaActive: Boolean): Boolean = synchronized(lock) {
        releaseLocked(owner, videoId, mediaActive)
    }

    /**
     * Atomically releases any foreign owner for [videoId] and reserves a monotonic per-video
     * generation token for a subsequent async [addIfCurrent], or returns null if ownership
     * cannot be claimed right now (still bumping the generation so older async writes abort).
     */
    fun releaseAndNextGeneration(owner: String, videoId: Long, mediaActive: Boolean): Long? = synchronized(lock) {
        val allowed = releaseLocked(owner, videoId, mediaActive)
        val next = bumpGenerationLocked(videoId)
        if (allowed) next else null
    }

    private fun releaseLocked(owner: String, videoId: Long, mediaActive: Boolean): Boolean {
        bumpGenerationLocked(videoId)
        val entries = entries()
        val foreign = entries.find { it.videoId == videoId && it.owner != owner } ?: return true
        write(entries - foreign)
        return !(mediaActive && entries.maxOf { it.openedAt } == foreign.openedAt)
    }

    fun remove(owner: String, videoId: Long): Boolean = synchronized(lock) {
        val entries = entries()
        val own = entries.find { it.videoId == videoId && it.owner == owner } ?: return false
        bumpGenerationLocked(videoId)
        write(entries - own)
        TwitchVodResumeConsent(accounts).forgetSave(owner, videoId.toString())
        true
    }

    /** [now] is needed before the process is killed, as after a database restore. */
    fun clear(now: Boolean = false) = synchronized(lock) {
        val maxKnown = generations.values.maxOrNull() ?: clearGeneration
        clearGeneration = maxOf(clearGeneration, maxKnown) + 1L
        generations.clear()
        accounts.edit(commit = now) {
            remove(KEY)
            remove(TwitchVodResumeConsent.CHECKPOINTS)
        }
    }

    private fun write(entries: List<ContinueWatchingEntry>) {
        val kept = entries.sortedByDescending { it.openedAt }.take(MAX_ENTRIES)
        accounts.edit { putString(KEY, json.encodeToString(kept)) }
    }

    companion object {
        const val KEY = "continue_watching"
        const val GUEST = "guest"
        const val MAX_ENTRIES = 200

        /** Shared by every instance, as they all edit the same stored list. */
        private val lock = Any()
        private val generations = HashMap<Long, Long>()
        private var clearGeneration = 0L
        private val json = Json { ignoreUnknownKeys = true }

        private fun currentGenerationLocked(videoId: Long): Long = generations[videoId] ?: clearGeneration

        private fun bumpGenerationLocked(videoId: Long): Long {
            val next = maxOf(currentGenerationLocked(videoId), clearGeneration) + 1L
            generations[videoId] = next
            return next
        }
    }
}

/** [owner]'s unfinished VoDs, the last opened first. */
internal fun unfinishedVideos(
    entries: List<ContinueWatchingEntry>,
    positions: List<VideoPosition>,
    owner: String,
    limit: Int,
): List<VideoProgress> {
    val savedPositions = positions.associate { it.id to it.position }
    return entries.filter { it.owner == owner }
        .sortedByDescending { it.openedAt }
        .mapNotNull { entry ->
            val position = savedPositions[entry.videoId] ?: return@mapNotNull null
            VideoProgress(entry.videoId, position).takeIf {
                position > 0L && position != entry.unownedPositionMs && !isVideoFinished(position, entry.durationSeconds)
            }
        }
        .take(limit)
}

/** Closing a VoD during its last seconds counts as finishing it. */
internal fun isVideoFinished(positionMs: Long, durationSeconds: Int?): Boolean {
    val durationMs = (durationSeconds ?: return false) * 1000L
    if (durationMs <= 0L) return false
    val margin = VodResumePolicy.NEAR_END_CLAMP_MARGIN_MS.takeIf { durationMs > it } ?: 0L
    return positionMs >= durationMs - margin
}
