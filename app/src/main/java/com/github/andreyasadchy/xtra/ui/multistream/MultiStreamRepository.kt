package com.github.andreyasadchy.xtra.ui.multistream

import android.content.Context
import androidx.paging.PagingSource
import com.github.andreyasadchy.xtra.graphql.type.StreamSort
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.HelixRepository
import com.github.andreyasadchy.xtra.repository.LocalFollowChannelRepository
import com.github.andreyasadchy.xtra.repository.PlayerRepository
import com.github.andreyasadchy.xtra.repository.datasource.FollowedStreamsDataSource
import com.github.andreyasadchy.xtra.repository.datasource.SearchStreamsDataSource
import com.github.andreyasadchy.xtra.repository.datasource.StreamsDataSource
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Abstraction over ThystTV's existing live-stream resolution, followed-live listing, and channel
 * search repositories so [MultiStreamViewModel] can be thoroughly unit-tested without network I/O.
 */
interface MultiStreamStreamResolver {
    suspend fun resolveLivePlaylistUrl(channelLogin: String, bypassCustomProxy: Boolean = false): Result<String>
    suspend fun loadFollowedLiveStreams(): Result<List<Stream>>
    suspend fun loadPopularLiveStreams(): Result<List<Stream>>
    suspend fun searchLiveStreams(query: String): Result<List<Stream>>
}

@Singleton
class DefaultMultiStreamStreamResolver @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val playerRepository: PlayerRepository,
    private val graphQLRepository: GraphQLRepository,
    private val helixRepository: HelixRepository,
    private val localFollowsChannel: LocalFollowChannelRepository,
) : MultiStreamStreamResolver {

    override suspend fun resolveLivePlaylistUrl(channelLogin: String, bypassCustomProxy: Boolean): Result<String> {
        val cleanLogin = channelLogin.trim()
        if (cleanLogin.isEmpty()) {
            return Result.failure(IllegalArgumentException("Blank channel login"))
        }
        val prefs = context.prefs()
        val useCustomProxy = !bypassCustomProxy && prefs.getBoolean(C.PLAYER_STREAM_PROXY, false)
        val proxyUrl = prefs.getString(C.PLAYER_PROXY_URL, "")
        if (useCustomProxy && !proxyUrl.isNullOrBlank()) {
            return Result.success(proxyUrl.replace("\$channel", cleanLogin))
        }
        return try {
            val url = playerRepository.loadStreamPlaylistUrl(
                networkLibrary = prefs.getString(C.NETWORK_LIBRARY, "OkHttp"),
                gqlHeaders = TwitchApiHelper.getGQLHeaders(
                    context,
                    prefs.getBoolean(C.TOKEN_INCLUDE_TOKEN_STREAM, true),
                ),
                channelLogin = cleanLogin,
                randomDeviceId = prefs.getBoolean(C.TOKEN_RANDOM_DEVICEID, true),
                xDeviceId = prefs.getString(C.TOKEN_XDEVICEID, "twitch-web-wall-mason"),
                playerType = prefs.getString(C.TOKEN_PLAYERTYPE, "site"),
                supportedCodecs = prefs.getString(C.TOKEN_SUPPORTED_CODECS, "av1,h265,h264"),
                proxyPlaybackAccessToken = prefs.getBoolean(C.PROXY_PLAYBACK_ACCESS_TOKEN, false),
                proxyHost = prefs.getString(C.PROXY_HOST, null),
                proxyPort = prefs.getString(C.PROXY_PORT, null)?.toIntOrNull(),
                proxyUser = prefs.getString(C.PROXY_USER, null),
                proxyPassword = prefs.getString(C.PROXY_PASSWORD, null),
                enableIntegrity = prefs.getBoolean(C.ENABLE_INTEGRITY, false),
            )
            Result.success(url)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun loadFollowedLiveStreams(): Result<List<Stream>> {
        val prefs = context.prefs()
        val apiPref = parseApiPref(prefs.getString(C.API_PREFS_FOLLOWED_STREAMS, null), C.DEFAULT_API_PREFS_FOLLOWED_STREAMS)
        val dataSource = FollowedStreamsDataSource(
            userId = context.tokenPrefs().getString(C.USER_ID, null),
            localFollowsChannel = localFollowsChannel,
            gqlHeaders = TwitchApiHelper.getGQLHeaders(context, true),
            graphQLRepository = graphQLRepository,
            helixHeaders = TwitchApiHelper.getHelixHeaders(context),
            helixRepository = helixRepository,
            enableIntegrity = prefs.getBoolean(C.ENABLE_INTEGRITY, false),
            apiPref = apiPref,
            networkLibrary = prefs.getString(C.NETWORK_LIBRARY, "OkHttp"),
            failOnAllApiErrors = true,
        )
        return loadPages(dataSource, maxPages = 3, pageSize = 100)
    }

    override suspend fun loadPopularLiveStreams(): Result<List<Stream>> {
        val prefs = context.prefs()
        val apiPref = parseApiPref(prefs.getString(C.API_PREFS_STREAMS, null), C.DEFAULT_API_PREFS_STREAMS)
        val dataSource = StreamsDataSource(
            gqlQueryLanguages = null,
            gqlQuerySort = StreamSort.VIEWER_COUNT,
            gqlLanguages = null,
            gqlSort = "VIEWER_COUNT",
            tags = null,
            gqlHeaders = TwitchApiHelper.getGQLHeaders(context),
            graphQLRepository = graphQLRepository,
            helixHeaders = TwitchApiHelper.getHelixHeaders(context),
            helixRepository = helixRepository,
            enableIntegrity = prefs.getBoolean(C.ENABLE_INTEGRITY, false),
            apiPref = apiPref,
            networkLibrary = prefs.getString(C.NETWORK_LIBRARY, "OkHttp"),
        )
        return loadPages(dataSource, maxPages = 1, pageSize = 30)
    }

    override suspend fun searchLiveStreams(query: String): Result<List<Stream>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return Result.success(emptyList())
        val prefs = context.prefs()
        val apiPref = parseApiPref(prefs.getString(C.API_PREFS_SEARCH_STREAMS, null), C.DEFAULT_API_PREFS_SEARCH_STREAMS)
        val dataSource = SearchStreamsDataSource(
            query = trimmed,
            gqlHeaders = TwitchApiHelper.getGQLHeaders(context),
            graphQLRepository = graphQLRepository,
            helixHeaders = TwitchApiHelper.getHelixHeaders(context),
            helixRepository = helixRepository,
            enableIntegrity = prefs.getBoolean(C.ENABLE_INTEGRITY, false),
            apiPref = apiPref,
            networkLibrary = prefs.getString(C.NETWORK_LIBRARY, "OkHttp"),
        )
        return loadPages(dataSource, maxPages = 1, pageSize = 30)
    }

    private suspend fun loadPages(
        dataSource: PagingSource<Int, Stream>,
        maxPages: Int,
        pageSize: Int,
    ): Result<List<Stream>> {
        return try {
            val allStreams = mutableListOf<Stream>()
            var nextKey: Int? = null
            var pagesLoaded = 0
            do {
                val params: PagingSource.LoadParams<Int> = if (nextKey == null) {
                    PagingSource.LoadParams.Refresh(key = null, loadSize = pageSize, placeholdersEnabled = false)
                } else {
                    PagingSource.LoadParams.Append(key = nextKey, loadSize = pageSize, placeholdersEnabled = false)
                }
                when (val result = dataSource.load(params)) {
                    is PagingSource.LoadResult.Page -> {
                        allStreams.addAll(result.data)
                        nextKey = result.nextKey
                    }
                    is PagingSource.LoadResult.Error -> {
                        // DataSources catch Exception broadly; never swallow coroutine cancellation.
                        if (result.throwable is CancellationException) throw result.throwable
                        if (allStreams.isEmpty()) return Result.failure(result.throwable)
                        break
                    }
                    is PagingSource.LoadResult.Invalid -> break
                }
                pagesLoaded++
            } while (nextKey != null && pagesLoaded < maxPages)
            Result.success(allStreams.distinctBy { it.channelIdentityKey() })
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun parseApiPref(raw: String?, defaultRaw: String): List<String> {
        return (raw ?: defaultRaw).split(',').mapNotNull { entry ->
            val split = entry.split(':')
            val key = split.getOrNull(0)
            val enabled = split.getOrNull(1) != "0"
            if (enabled && !key.isNullOrBlank()) key else null
        }
    }
}
