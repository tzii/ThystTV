package com.github.andreyasadchy.xtra.repository

import android.content.Context
import com.github.andreyasadchy.xtra.graphql.VideoQuery
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.ui.player.SpoilerFreeVideos
import com.github.andreyasadchy.xtra.ui.player.VodResumePolicy
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.changes
import com.github.andreyasadchy.xtra.util.isTelevision
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** @param hideProgress the viewer hides VoD lengths everywhere (Spoiler-free VoDs) */
internal data class ContinueWatchingItem(val video: Video, val positionMs: Long, val hideProgress: Boolean) {
    val videoId: Long get() = video.id!!.toLong()

    /** Null when the length isn't known, or the recording has outgrown it. */
    val remainingSeconds: Long?
        get() = video.durationSeconds?.let { it - positionMs / 1000L }?.takeIf { it > 0L }

    val progressPercent: Int?
        get() = video.durationSeconds?.takeIf { it > 0 }?.let { (positionMs / (it * 10L)).toInt().coerceIn(0, 100) }
}

/**
 * The unfinished VoDs of the signed-in account, for the row in Following → Videos. Android TV
 * has its own Resume shortcut, so nothing is recorded or shown there.
 */
@Singleton
class ContinueWatchingRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val playerRepository: PlayerRepository,
    private val graphQLRepository: GraphQLRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = ContinueWatchingStore(context.tokenPrefs())

    /** Kept in memory only. A null video failed to load, or no longer exists. */
    private val videos = MutableStateFlow<Map<Long, Video?>>(emptyMap())

    /**
     * Call when a VoD's player opens. This runs even with the row switched off, so that turning
     * it on can't show progress another account made in the meantime.
     *
     * @param mediaActive whether a player was open before this one
     */
    fun onVideoOpened(video: Video, mediaActive: Boolean) {
        val id = video.id?.toLongOrNull() ?: return
        if (!recordsPositions()) return
        val owner = store.owner
        val now = System.currentTimeMillis()
        val duration = video.durationSeconds?.takeIf { it > 0 && !VodResumePolicy.isProcessingVoD(video.thumbnailURL) }
        if (store.reopen(owner, id, duration, now)) return
        val generation = store.releaseAndNextGeneration(owner, id, mediaActive) ?: return
        scope.launch {
            val found = playerRepository.getVideoPosition(id)?.position
            store.addIfCurrent(ContinueWatchingEntry(owner, id, now, duration, found), generation)
        }
    }

    /** Live rewind saves a position for the recording too, but isn't a VoD someone chose to watch. */
    fun onLiveRewindOpened(videoId: String?, mediaActive: Boolean) {
        val id = videoId?.toLongOrNull() ?: return
        if (recordsPositions()) store.release(store.owner, id, mediaActive)
    }

    private fun recordsPositions() =
        !context.isTelevision() && context.prefs().getBoolean(C.PLAYER_USE_VIDEOPOSITIONS, true)

    /** Takes the VoD off the row and forgets where the account left off. */
    fun dismiss(videoId: Long) {
        if (store.remove(store.owner, videoId)) {
            scope.launch { playerRepository.deleteVideoPosition(videoId) }
        }
    }

    /** Looks up again what failed before, and recordings that may have grown. */
    fun refresh() = videos.update { known ->
        known.filterValues { it != null && !VodResumePolicy.isProcessingVoD(it.thumbnailURL) }
    }

    private data class Settings(val owner: String, val enabled: Boolean, val hideProgress: Boolean)

    @OptIn(ExperimentalCoroutinesApi::class)
    internal val items: Flow<List<ContinueWatchingItem>> = combine(
        context.tokenPrefs().changes(C.USER_ID),
        context.prefs().changes(C.UI_CONTINUE_WATCHING, C.PLAYER_USE_VIDEOPOSITIONS, C.PLAYER_SPOILER_FREE_VODS),
    ) { _, _ ->
        val prefs = context.prefs()
        Settings(
            owner = store.owner,
            enabled = recordsPositions() && prefs.getBoolean(C.UI_CONTINUE_WATCHING, false),
            hideProgress = SpoilerFreeVideos.hideListSpoilers(prefs.getBoolean(C.PLAYER_SPOILER_FREE_VODS, false)),
        )
    }.distinctUntilChanged().flatMapLatest { settings ->
        if (settings.enabled) itemsFor(settings) else flowOf(emptyList())
    }.distinctUntilChanged()

    private fun itemsFor(settings: Settings): Flow<List<ContinueWatchingItem>> = channelFlow {
        val unfinished = MutableStateFlow<List<VideoProgress>?>(null)
        launch {
            combine(context.tokenPrefs().changes(ContinueWatchingStore.KEY), playerRepository.loadVideoPositions()) { _, positions ->
                unfinishedVideos(store.entries(), positions, settings.owner, MAX_ITEMS)
            }.collect { unfinished.value = it }
        }
        launch {
            // Positions change every two seconds during playback, so only new IDs start a lookup.
            combine(unfinished, videos) { list, known -> list.orEmpty().map { it.videoId }.filterNot(known::containsKey) }
                .distinctUntilChanged()
                .collect { missing -> if (missing.isNotEmpty()) load(missing) }
        }
        combine(unfinished, videos) { list, known ->
            list?.mapNotNull { progress ->
                val video = known[progress.videoId] ?: return@mapNotNull null
                val growing = VodResumePolicy.isProcessingVoD(video.thumbnailURL)
                if (!growing && isVideoFinished(progress.positionMs, video.durationSeconds)) return@mapNotNull null
                ContinueWatchingItem(video, progress.positionMs, settings.hideProgress)
            }
        }.collect { if (it != null) send(it) }
    }

    private suspend fun load(ids: List<Long>) {
        val loaded = coroutineScope {
            ids.map { id ->
                async {
                    id to try {
                        graphQLRepository.loadQueryVideo(
                            context.prefs().getString(C.NETWORK_LIBRARY, "OkHttp"),
                            TwitchApiHelper.getGQLHeaders(context),
                            id.toString(),
                        ).data?.toVideo()?.takeIf { it.id == id.toString() }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
            }.awaitAll()
        }
        videos.update { it + loaded }
    }

    private companion object {
        const val MAX_ITEMS = 20
    }
}

internal fun VideoQuery.Data.toVideo(): Video? =
    video?.let {
        Video(
            id = it.id,
            channelId = it.owner?.id,
            channelLogin = it.owner?.login,
            channelName = it.owner?.displayName,
            channelImageURL = it.owner?.profileImageURL,
            gameId = it.game?.id,
            gameName = it.game?.displayName,
            title = it.title,
            thumbnailURL = it.previewThumbnailURL,
            createdAt = it.createdAt?.toString(),
            durationSeconds = it.lengthSeconds,
            type = it.broadcastType?.toString(),
            animatedPreviewURL = it.animatedPreviewURL,
        )
    }
