package com.github.andreyasadchy.xtra.ui.player.vodheatmap

import com.apollographql.apollo.api.ApolloResponse
import com.apollographql.apollo.api.Error
import com.github.andreyasadchy.xtra.graphql.VideoMomentsQuery
import com.github.andreyasadchy.xtra.model.gql.video.VideoGamesResponse
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.model.ui.VodChapter
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.OfflineRepository
import com.github.andreyasadchy.xtra.ui.player.PlayerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.IOException
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class VodChaptersTest {
    private val chess = VodChapter("1", "Chess", 0)
    private val racing = VodChapter("2", "Racing \"GP\"", 3_600_000)
    private val cooking = VodChapter("3", "料理", 7_200_000)
    private val all = listOf(chess, racing, cooking)

    private val twitch: GraphQLRepository = mock(defaultAnswer = Mockito.CALLS_REAL_METHODS)
    private val downloads = mock<OfflineRepository>()

    @Before fun setup() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun names(startMs: Long?, durationMs: Long?, chapters: List<VodChapter> = all) =
        VodChapters.during(chapters, startMs, durationMs).map { it.id }

    @Test fun `saved chapters read back, and no answer differs from no chapters`() {
        assertEquals(all, VodChapters.decode(VodChapters.encode(all)))
        assertEquals(emptyList<VodChapter>(), VodChapters.decode(VodChapters.encode(emptyList())))
        for (broken in listOf(null, "", "null?", "{}", "[{\"id\":")) assertNull("$broken", VodChapters.decode(broken))
    }

    @Test fun `a partial download goes through the chapters it has chat from`() {
        assertEquals(listOf("1", "2", "3"), names(0, 9_000_000))
        assertEquals(listOf("2"), names(4_000_000, 1_000_000))
        assertEquals("Ends as the next one starts", listOf("1", "2"), names(1_000_000, 2_600_000))
        assertEquals("Chat from just before the start", listOf("1", "2"), names(3_610_000, 60_000))
        assertEquals(listOf("2"), names(3_621_000, 60_000))
        assertEquals("The last one has no end", listOf("3"), names(90_000_000, 60_000))
        assertEquals("In any order", listOf("2"), names(4_000_000, 1_000_000, all.reversed()))
    }

    @Test fun `a download whose place in the VoD is unknown counts every chapter`() {
        for ((start, duration) in listOf(null to 60_000L, -1L to 60_000L, 0L to null, 0L to 0L)) {
            assertEquals(listOf("1", "2", "3"), names(start, duration))
        }
        assertEquals(2, names(4_000_000, 60_000, listOf(chess, VodChapter("2", "Racing"))).size)
    }

    private fun moments(edges: List<VideoMomentsQuery.Edge?>?, more: Boolean = false) =
        ApolloResponse.Builder(VideoMomentsQuery(), UUID.randomUUID())
            .data(VideoMomentsQuery.Data(VideoMomentsQuery.Video(VideoMomentsQuery.Moments(edges?.map { it!! }, VideoMomentsQuery.PageInfo(more))))).build()

    private fun edge(chapter: VodChapter) = VideoMomentsQuery.Edge(null, VideoMomentsQuery.Node(
        VideoMomentsQuery.Details("GameChangeMomentDetails", VideoMomentsQuery.OnGameChangeMomentDetails(VideoMomentsQuery.Game(null, chapter.name, chapter.id))),
        60_000, chapter.startMs!!.toInt(),
    ))

    private suspend fun answer(response: ApolloResponse<VideoMomentsQuery.Data>?) {
        doAnswer { response ?: throw IOException() }.whenever(twitch).loadQueryVideoMoments(anyOrNull(), any(), anyOrNull())
    }

    private suspend fun answerFallback(body: String?) {
        doAnswer { body?.let { Json.decodeFromString<VideoGamesResponse>(it) } ?: throw IOException() }
            .whenever(twitch).loadVideoGames(anyOrNull(), any(), anyOrNull())
    }

    private val vod = OfflineVideo(videoId = "123", status = OfflineVideo.STATUS_DOWNLOADED, sourceStartPosition = 4_000_000, duration = 60_000)

    private suspend fun fetch(video: OfflineVideo = vod) = VodChapters.fetch(video, twitch, null, emptyMap())

    @Test fun `only a complete list counts as an answer`() = runTest {
        answerFallback(null)
        answer(moments(all.map(::edge)))
        assertEquals(all, fetch())
        answer(moments(emptyList()))
        assertEquals(emptyList<VodChapter>(), fetch())
        answer(moments(all.map(::edge), more = true))
        assertNull(fetch())
        val partial = moments(listOf(edge(chess))).newBuilder().errors(listOf(Error.Builder("service error").build())).build()
        for (failure in listOf(null, moments(null), partial)) {
            answer(failure)
            assertNull(fetch())
        }
        answerFallback("""{"data":{"video":{"moments":{"edges":[{"node":{"positionMilliseconds":0,"details":{"game":{"id":"1","displayName":"Chess"}}}}]}}}}""")
        assertEquals(listOf(chess), fetch())
        answerFallback("""{"errors":[{"message":"service error"}],"data":{"video":{"moments":{"edges":[]}}}}""")
        assertNull(fetch())
    }

    @Test fun `clips, stream recordings and downloads without a VoD ask nothing`() = runTest {
        for (video in listOf(OfflineVideo(videoId = "1", clipId = "c"), OfflineVideo(videoId = "1", live = true), OfflineVideo(), OfflineVideo(videoId = " "))) {
            assertNull(fetch(video))
        }
        verify(twitch, never()).loadQueryVideoMoments(anyOrNull(), any(), anyOrNull())
    }

    private suspend fun open(video: OfflineVideo?): PlayerViewModel {
        doReturn(video).whenever(downloads).getVideoById(7)
        return PlayerViewModel(twitch, mock(), mock(), mock(), mock(), mock(), null, null, mock(), mock(), mock(), mock(), downloads)
            .also { it.loadDownloadChapters(7, null, emptyMap()) }
    }

    @Test fun `an older download asks once and keeps the whole answer`() = runTest {
        answer(moments(all.map(::edge)))
        val player = open(vod)
        assertEquals(listOf(racing), player.spoilerChapters.value)
        verify(downloads).updateVideoChapters(7, VodChapters.encode(all))
        player.loadDownloadChapters(7, null, emptyMap())
        verify(twitch).loadQueryVideoMoments(anyOrNull(), any(), anyOrNull())
    }

    @Test fun `saved chapters need no connection`() = runTest {
        val player = open(OfflineVideo(videoId = "123", chapters = VodChapters.encode(all), sourceStartPosition = 0, duration = 60_000))
        assertEquals(listOf(chess), player.spoilerChapters.value)
        verify(twitch, never()).loadQueryVideoMoments(anyOrNull(), any(), anyOrNull())
        verify(downloads, never()).updateVideoChapters(any(), any())
    }

    @Test fun `a failed answer isn't saved and can be asked again`() = runTest {
        answer(null)
        answerFallback(null)
        val player = open(vod)
        assertNull(player.spoilerChapters.value)
        verify(downloads, never()).updateVideoChapters(any(), any())
        answer(moments(emptyList()))
        player.loadDownloadChapters(7, null, emptyMap())
        assertEquals(emptyList<VodChapter>(), player.spoilerChapters.value)
        verify(downloads).updateVideoChapters(eq(7), eq("[]"))
    }

    @Test fun `an unfinished or missing download stays unknown`() = runTest {
        for (video in listOf(null, OfflineVideo(videoId = "123", status = OfflineVideo.STATUS_DOWNLOADING))) {
            assertNull(open(video).spoilerChapters.value)
        }
        verify(twitch, never()).loadQueryVideoMoments(anyOrNull(), any(), anyOrNull())
        verify(downloads, times(2)).getVideoById(7)
    }
}
