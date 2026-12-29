package com.github.andreyasadchy.xtra.repository

import android.app.Application
import android.content.res.Configuration
import androidx.core.content.edit
import com.apollographql.apollo.api.ApolloResponse
import com.github.andreyasadchy.xtra.graphql.VideoQuery
import com.github.andreyasadchy.xtra.model.VideoPosition
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verifyBlocking
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [28])
class ContinueWatchingRepositoryTest {
    private val context = RuntimeEnvironment.getApplication()
    private val accounts = context.tokenPrefs()
    private val store = ContinueWatchingStore(accounts)
    private val positions = MutableStateFlow(emptyList<VideoPosition>())
    private val unavailable = mutableSetOf<String>()

    private val player = mock<PlayerRepository> {
        on { loadVideoPositions() } doAnswer { positions }
        onBlocking { getVideoPosition(any()) } doAnswer { call -> positions.value.find { it.id == call.getArgument(0) } }
        onBlocking { deleteVideoPosition(any()) } doAnswer { call ->
            positions.update { list -> list.filterNot { it.id == call.getArgument(0) } }
        }
    }
    private val graphQL = mock<GraphQLRepository> {
        onBlocking { loadQueryVideo(anyOrNull(), any(), anyOrNull()) } doAnswer { call -> response(call.getArgument(2)) }
    }
    private val repository = ContinueWatchingRepository(context, player, graphQL)

    @Before fun setup() {
        context.prefs().edit { clear().putBoolean(C.UI_CONTINUE_WATCHING, true) }
        accounts.edit { clear() }
        signIn("11")
    }

    private fun signIn(id: String?) = accounts.edit { putString(C.USER_ID, id) }

    private fun response(id: String): ApolloResponse<VideoQuery.Data> {
        val video = if (id in unavailable) null else VideoQuery.Video(
            animatedPreviewURL = null, broadcastType = null, createdAt = null, game = null, id = id, lengthSeconds = 3600,
            owner = null, previewThumbnailURL = "https://example.test/$id.jpg", title = "Video $id",
        )
        return ApolloResponse.Builder(VideoQuery(), UUID.randomUUID()).data(VideoQuery.Data(video)).build()
    }

    private fun save(id: Long, minutes: Int) =
        positions.update { list -> list.filterNot { it.id == id } + VideoPosition(id, minutes * 60_000L) }

    private fun video(id: Long) =
        Video(id = id.toString(), durationSeconds = 3600, thumbnailURL = "https://example.test/$id.jpg")

    private fun open(id: Long, mediaActive: Boolean = false) = repository.onVideoOpened(video(id), mediaActive)

    /** Opens and watches a VoD, waiting for the entry in between as the player does. */
    private fun watch(id: Long, minutes: Int) {
        open(id)
        eventually { store.entries().any { it.videoId == id && it.owner == store.owner } }
        save(id, minutes)
    }

    private fun eventually(condition: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000L
        while (!condition()) {
            assertTrue("timed out", System.nanoTime() < end)
            Thread.sleep(5)
        }
    }

    private fun awaitRow(vararg ids: Long) = runBlocking(Dispatchers.Default) {
        withTimeout(5_000) { repository.items.first { list -> list.map { it.videoId } == ids.toList() } }
    }

    private fun assertRowStaysEmpty() = runBlocking(Dispatchers.Default) {
        assertNull(withTimeoutOrNull(300) { repository.items.first { it.isNotEmpty() } })
    }

    @Test fun `the row lists what was watched with its details and progress`() {
        watch(1, minutes = 15)
        val item = awaitRow(1).single()
        assertEquals("Video 1", item.video.title)
        assertEquals(25, item.progressPercent)
        assertEquals(45 * 60L, item.remainingSeconds)
        assertFalse(item.hideProgress)
    }

    @Test fun `the row is off by default and needs saved positions`() {
        watch(1, minutes = 15)
        context.prefs().edit { remove(C.UI_CONTINUE_WATCHING) }
        assertRowStaysEmpty()
        context.prefs().edit { putBoolean(C.UI_CONTINUE_WATCHING, true).putBoolean(C.PLAYER_USE_VIDEOPOSITIONS, false) }
        assertRowStaysEmpty()
        verifyBlocking(graphQL, never()) { loadQueryVideo(anyOrNull(), any(), anyOrNull()) }
    }

    @Test fun `spoiler-free VoDs hide the progress`() {
        watch(1, minutes = 15)
        context.prefs().edit { putBoolean(C.PLAYER_SPOILER_FREE_VODS, true) }
        assertTrue(awaitRow(1).single().hideProgress)
    }

    @Test fun `positions saved before anyone was recorded belong to nobody`() {
        save(1, minutes = 15)
        assertRowStaysEmpty()
        open(1)
        eventually { store.entries().isNotEmpty() }
        assertRowStaysEmpty()
        save(1, minutes = 16)
        awaitRow(1)
    }

    @Test fun `another account sees nothing until it watched the VoD itself`() {
        watch(1, minutes = 15)
        for (account in listOf("22", null)) {
            signIn(account)
            assertRowStaysEmpty()
        }
        signIn("22")
        open(1)
        eventually { store.entries().any { it.owner == "22" } }
        assertRowStaysEmpty()
        save(1, minutes = 20)
        awaitRow(1)
        signIn("11")
        assertRowStaysEmpty()
    }

    @Test fun `accounts are tracked while the row is switched off`() {
        watch(1, minutes = 15)
        context.prefs().edit { putBoolean(C.UI_CONTINUE_WATCHING, false) }
        signIn("22")
        watch(1, minutes = 50)
        signIn("11")
        context.prefs().edit { putBoolean(C.UI_CONTINUE_WATCHING, true) }
        assertRowStaysEmpty()
    }

    @Test fun `a VoD the former account may still be playing is not handed over`() {
        watch(1, minutes = 15)
        signIn("22")
        open(1, mediaActive = true)
        save(1, minutes = 17)
        assertRowStaysEmpty()
        assertTrue(store.entries().isEmpty())
    }

    @Test fun `live rewind over another account's recording takes it off that account's row`() {
        watch(1, minutes = 15)
        repository.onLiveRewindOpened("1", mediaActive = true)
        awaitRow(1)
        signIn("22")
        repository.onLiveRewindOpened("1", mediaActive = true)
        signIn("11")
        assertRowStaysEmpty()
    }

    @Test fun `dismissing clears the position and stays dismissed while playback goes on`() {
        watch(1, minutes = 15)
        repository.dismiss(1)
        eventually { positions.value.isEmpty() }
        save(1, minutes = 16)
        assertRowStaysEmpty()
        verifyBlocking(player) { deleteVideoPosition(1) }
    }

    @Test fun `another account's VoD can't be dismissed`() {
        watch(1, minutes = 15)
        signIn("22")
        repository.dismiss(1)
        assertEquals(listOf(1L), positions.value.map { it.id })
        signIn("11")
        awaitRow(1)
    }

    @Test fun `a deleted VoD is left out and one that failed returns after a refresh`() {
        unavailable += "1"
        watch(1, minutes = 15)
        assertRowStaysEmpty()
        unavailable.clear()
        repository.refresh()
        awaitRow(1)
    }

    @Test
    fun `Android TV records nothing, as it has its own Resume`() {
        val television = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            uiMode = Configuration.UI_MODE_TYPE_TELEVISION
        })
        ContinueWatchingRepository(television, player, graphQL).onVideoOpened(video(1), false)
        verifyBlocking(player, never()) { getVideoPosition(any()) }
        assertTrue(store.entries().isEmpty())
    }

    @Test
    fun `delayed ownership lookup from an older account cannot overwrite a newer account`() {
        val firstLookupStarted = CompletableDeferred<Unit>()
        val releaseFirstLookup = CompletableDeferred<Unit>()
        var lookupCalls = 0
        val racingPlayer = mock<PlayerRepository> {
            on { loadVideoPositions() } doAnswer { positions }
            onBlocking { getVideoPosition(any()) } doAnswer { call ->
                val callNum = ++lookupCalls
                if (callNum == 1) {
                    firstLookupStarted.complete(Unit)
                    runBlocking { releaseFirstLookup.await() }
                    VideoPosition(call.getArgument(0), 10 * 60_000L)
                } else {
                    VideoPosition(call.getArgument(0), 20 * 60_000L)
                }
            }
        }
        val racingRepo = ContinueWatchingRepository(context, racingPlayer, graphQL)

        // Account 11 opens video 1; its DB lookup suspends.
        signIn("11")
        racingRepo.onVideoOpened(video(1), mediaActive = false)
        runBlocking { withTimeout(5_000) { firstLookupStarted.await() } }

        // Account 22 signs in and opens video 1; its DB lookup completes FIRST.
        signIn("22")
        racingRepo.onVideoOpened(video(1), mediaActive = false)
        eventually { store.entries().any { it.videoId == 1L && it.owner == "22" } }

        // Now account 11's delayed lookup finishes -> must NOT overwrite account 22's ownership!
        releaseFirstLookup.complete(Unit)
        Thread.sleep(100)

        val entries = store.entries().filter { it.videoId == 1L }
        assertEquals(1, entries.size)
        assertEquals("22", entries.single().owner)
        assertEquals(20 * 60_000L, entries.single().unownedPositionMs)
    }
}
