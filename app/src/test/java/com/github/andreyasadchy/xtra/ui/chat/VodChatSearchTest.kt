package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.Reply
import com.github.andreyasadchy.xtra.model.chat.VideoChatMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class VodChatSearchTest {
    private val noFilter = ChatDisplayFilter(null, null)

    private fun line(id: Int, seconds: Int, text: String?, login: String = "rowan", name: String? = null) =
        ChatMessage(id = "$id", userId = login, userLogin = login, userName = name ?: login, message = text, timestamp = seconds * 1000L)

    private fun find(
        archive: VodChatArchive,
        query: String,
        filter: ChatDisplayFilter = noFilter,
        durationMs: Long = 0,
        throughMs: Long? = null,
        limit: Int = VodChatArchive.MAX_HITS,
    ): VodChatHits {
        lateinit var result: VodChatHits
        runTest { result = archive.search(query, filter, durationMs, throughMs, Dispatchers.Unconfined, limit) }
        return result
    }

    @Test fun `text and canonical logins match without regard to case`() {
        val archive = VodChatArchive(listOf(
            line(1, 1, "What a Comeback"),
            line(2, 2, "nothing", login = "comeback_kid", name = "こんにちは"),
            line(3, 3, "@comeback_kid hi"),
            line(4, 4, "unrelated"),
        ), 0)
        assertEquals(listOf(1_000L, 2_000L, 3_000L), find(archive, " COMEBACK ").hits.map { it.positionMs })
        assertEquals(listOf(2_000L, 3_000L), find(archive, "@Comeback_Kid").hits.map { it.positionMs })
        assertEquals("こんにちは (comeback_kid)", find(archive, "nothing").hits.single().sender)
        assertEquals("rowan", find(archive, "unrelated").hits.single().sender)
        for (blank in listOf("", "  ", "@")) assertTrue(find(archive, blank).hits.isEmpty())
        assertTrue(find(archive, ".*").hits.isEmpty())
    }

    @Test fun `hidden users and words, moderated lines, quotes and notices never match`() {
        val reply = line(5, 5, "map answer")
        val archive = VodChatArchive(listOf(
            line(1, 1, "map one", login = "hidden"),
            line(2, 2, "map blocked word"),
            line(3, 3, "map removed"),
            ChatMessage(isReply = true, replyParent = reply, reply = Reply(message = "map quoted"), message = "map quoted", timestamp = 5000),
            reply,
            ChatMessage(systemMsg = "rowan: map deleted", userLogin = "map", timestamp = 6000),
            ChatMessage(systemMsg = "map fan subscribed", userLogin = "sub", message = "map hype", timestamp = 7000),
            ChatMessage(systemMsg = "map fan subscribed", userLogin = "hidden", message = "map hype", timestamp = 8000),
            ChatMessage(id = "9", userLogin = "rowan", message = "map without time"),
            line(10, 10, "  "),
        ), 0, removedIds = setOf("3"))
        val hits = find(archive, "map", ChatDisplayFilter("hidden", "blocked")).hits
        assertEquals(listOf("map answer", "map hype"), hits.map { it.text })
    }

    @Test fun `a partial recording subtracts its start once and stays within its length`() {
        // Twenty minutes cut from 1:00:00 of the VoD.
        val archive = VodChatArchive(listOf(
            line(1, 3000, "goal long before"),
            line(2, 3590, "goal just before"),
            line(3, 3600, "goal at the start"),
            line(4, 4200, "goal ten minutes in"),
            line(5, 4800, "goal at the end"),
            line(6, 4801, "goal after"),
        ), startTimeMs = 3_600_000)
        assertEquals(listOf(0L, 0L, 600_000L, 1_200_000L), find(archive, "goal", durationMs = 1_200_000).hits.map { it.positionMs })
        // The length can be unknown while the player connects.
        assertEquals(1_201_000L, find(archive, "after", durationMs = -1).hits.single().positionMs)
    }

    @Test fun `a stream recording with clock times uses the same single conversion`() {
        val start = 1_767_225_600_000
        val archive = VodChatArchive(listOf(ChatMessage(id = "1", userLogin = "a", message = "clock", timestamp = start + 90_500)), start)
        assertEquals(90_500L, find(archive, "clock", durationMs = 600_000).hits.single().positionMs)
        runTest { assertEquals(1, archive.activity(noFilter).count(90)) }
    }

    @Test fun `results are capped and say so`() {
        val archive = VodChatArchive(List(1000) { line(it, it, "pog") }, 0)
        find(archive, "pog", limit = 50).let {
            assertEquals(50, it.hits.size)
            assertTrue(it.hasMore)
            assertEquals(49_000L, it.hits.last().positionMs)
        }
        assertFalse(find(archive, "pog", limit = 1000).hasMore)
    }

    @Test fun `with a spoiler limit nothing later is returned or hinted at`() {
        val archive = VodChatArchive(List(100) { line(it, it, "pog") }, 0)
        find(archive, "pog", throughMs = 9_999, limit = 10).let {
            assertEquals(10, it.hits.size)
            assertEquals(9_000L, it.hits.last().positionMs)
            assertFalse("More matches later must not show", it.hasMore)
        }
    }

    @Test fun `an empty chat finds nothing and has no activity`() {
        val archive = VodChatArchive(emptyList(), 0)
        assertEquals(VodChatHits(emptyList(), false), find(archive, "x"))
        runTest { assertEquals(0, archive.activity(noFilter).endSecond) }
    }

    /** Runs each task when told to, to catch a scan in the middle. */
    private class CountingDispatcher(private val inner: CoroutineDispatcher) : CoroutineDispatcher() {
        var scans = 0
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            scans++
            inner.dispatch(context, block)
        }
    }

    private class Fixture(scope: TestScope, rows: List<ChatMessage>) {
        val dispatcher = CountingDispatcher(StandardTestDispatcher(scope.testScheduler))
        var filter = ChatDisplayFilter(null, null)
        var limit: Long? = null
        val search = VodChatSearch(scope.backgroundScope, { filter }, dispatcher).also {
            it.spoilerLimitMs = { limit }
            it.durationMs = { 1_000_000 }
            it.setArchive(VodChatArchive(rows, 0))
        }
        val texts get() = search.state.value.hits.map { it.text }
    }

    @Test fun `fast typing scans once, for the last query`() = runTest {
        val f = Fixture(this, listOf(line(1, 1, "go"), line(2, 2, "goal"), line(3, 3, "goalie")))
        for (query in listOf("g", "go", "goa", "goal", "goali")) {
            f.search.setQuery(query)
            advanceTimeBy(50)
        }
        assertTrue(f.search.state.value.searching)
        assertEquals(0, f.dispatcher.scans)
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        assertEquals(1, f.dispatcher.scans)
        assertEquals(VodChatSearch.State("goali", f.search.state.value.hits), f.search.state.value)
        assertEquals(listOf("goalie"), f.texts)
    }

    @Test fun `clearing the query drops a scan that is under way`() = runTest {
        val f = Fixture(this, listOf(line(1, 1, "goal")))
        f.search.setQuery("goal")
        advanceTimeBy(200)
        f.search.setQuery("")
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        assertEquals(VodChatSearch.State(), f.search.state.value)
    }

    @Test fun `a cancelled search stops inside the scan`() =
        assertStopsWhenCancelled { it.search("zzz", noFilter, 0, null, Dispatchers.Default) }

    @Test fun `a cancelled scan over nothing but hidden chat stops too`() {
        val hidden = ChatDisplayFilter("rowan", null)
        assertStopsWhenCancelled { it.search("zzz", hidden, 0, null, Dispatchers.Default) }
        assertStopsWhenCancelled { withContext(Dispatchers.Default) { it.activity(hidden) } }
        assertStopsWhenCancelled { withContext(Dispatchers.Default) { it.activity(noFilter) } }
    }

    private fun assertStopsWhenCancelled(scan: suspend (VodChatArchive) -> Unit) = runTest {
        var visited = 0
        lateinit var job: Job
        val rows = object : AbstractList<ChatMessage>() {
            override val size = 1_000_000
            override fun get(index: Int): ChatMessage {
                if (++visited == 2_000) job.cancel()
                return line(index, 1, "x")
            }
        }
        val search = async { scan(VodChatArchive(rows, 0)) }
        job = search
        try {
            search.await()
            org.junit.Assert.fail("The search should have been cancelled")
        } catch (_: CancellationException) {
        }
        job.join()
        assertTrue("Visited $visited rows", visited < 3_000)
    }

    @Test fun `protection follows playback, hides later lines at once after a seek back and blocks their taps`() = runTest {
        val f = Fixture(this, List(100) { line(it, it, "pog $it") })
        fun settle() { testScheduler.advanceTimeBy(1_000); testScheduler.runCurrent() }
        f.limit = 10_000
        f.search.setQuery("pog")
        settle()
        assertEquals("pog 10", f.texts.last())
        assertTrue(f.search.state.value.stopsAtPosition)
        f.limit = 12_000
        f.search.onPositionTick()
        settle()
        assertEquals("A scan isn't worth it for two seconds", "pog 10", f.texts.last())
        f.limit = 20_000
        f.search.onPositionTick()
        assertFalse("Results stay up while the next ones load", f.search.state.value.searching)
        settle()
        assertEquals("pog 20", f.texts.last())
        f.limit = 5_000
        f.search.onPositionTick()
        assertEquals("pog 5", f.texts.last())
        assertTrue(f.search.canSeekTo(5_000))
        assertFalse(f.search.canSeekTo(5_001))
        f.limit = null
        f.search.onPositionTick()
        settle()
        assertEquals(100, f.texts.size)
        assertFalse(f.search.state.value.stopsAtPosition)
        assertTrue(f.search.canSeekTo(99_000))
        f.limit = 1_000
        f.search.onPositionTick()
        assertEquals(listOf("pog 0", "pog 1"), f.texts)
    }

    @Test fun `a tighter limit doesn't hint at later matches`() = runTest {
        // One more than fits, all but eight of them after the seek target.
        val f = Fixture(this, List(VodChatArchive.MAX_HITS + 1) { line(it, it, "pog $it") })
        fun settle() { testScheduler.advanceTimeBy(1_000); testScheduler.runCurrent() }
        f.limit = 900_000
        f.search.setQuery("pog")
        settle()
        assertTrue(f.search.state.value.hasMore)
        f.limit = 950_000
        f.search.onPositionTick()
        assertTrue("Still true further on", f.search.state.value.hasMore)
        f.limit = 7_000
        f.search.onPositionTick()
        assertEquals(8, f.texts.size)
        assertFalse(f.search.state.value.hasMore)
        settle()
        assertEquals(8, f.texts.size)
        assertFalse(f.search.state.value.hasMore)
    }

    @Test fun `the empty prompt follows protection too`() = runTest {
        val f = Fixture(this, listOf(line(1, 1, "pog")))
        assertFalse(f.search.state.value.stopsAtPosition)
        f.limit = 5_000
        f.search.onPositionTick()
        assertTrue(f.search.state.value.stopsAtPosition)
    }

    @Test fun `a seek back during a scan trims its result`() = runTest {
        val f = Fixture(this, List(100) { line(it, it, "pog $it") })
        f.limit = 50_000
        f.search.setQuery("pog")
        f.limit = 3_000
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        assertEquals("pog 3", f.texts.last())
    }

    @Test fun `without a player view nothing is shown`() = runTest {
        val search = VodChatSearch(backgroundScope, { noFilter }, StandardTestDispatcher(testScheduler))
        search.setArchive(VodChatArchive(listOf(line(1, 60, "pog")), 0))
        search.setQuery("pog")
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        assertTrue(search.state.value.hits.isEmpty())
    }

    @Test fun `a filter change searches and counts a downloaded chat again`() = runTest {
        var filter = noFilter
        val chat = VodChatInsights(backgroundScope, StandardTestDispatcher(testScheduler)) { filter }
        fun settle() { testScheduler.advanceTimeBy(1_000); testScheduler.runCurrent() }
        chat.search.spoilerLimitMs = { null }
        chat.onFileRead(listOf(line(1, 1, "pog"), line(2, 1, "pog", login = "loud")), 0, emptySet())
        chat.search.setQuery("pog")
        settle()
        assertEquals(2, chat.search.state.value.hits.size)
        assertEquals(2, chat.updates.value!!.activity.count(1))
        filter = ChatDisplayFilter("loud", null)
        chat.onFilterChanged()
        assertTrue("Nothing found under the old filter stays up", chat.search.state.value.hits.isEmpty())
        assertTrue(chat.search.state.value.searching)
        assertNull(chat.updates.value)
        settle()
        assertEquals("rowan", chat.search.state.value.hits.single().sender)
        assertEquals(1, chat.updates.value!!.activity.count(1))
    }

    @Test fun `online pages add up, repeat safely and keep hidden chat out`() = runTest {
        var filter = ChatDisplayFilter("hidden", null)
        fun message(id: String, second: Int?, text: String?, login: String = "rowan") =
            VideoChatMessage(id, second, login, login, login, text, null, null, null, null)
        val chat = VodChatInsights(backgroundScope, StandardTestDispatcher(testScheduler)) { filter }
        chat.onPage(emptyList(), 0)
        assertNull(chat.updates.value)
        val page = listOf(message("a", 100, "hi"), message("b", 110, "hi", "hidden"), message("c", 120, null), message("d", null, "hi"))
        chat.onPage(page, 0)
        val first = chat.updates.value!!
        assertEquals(1, first.activity.count(100))
        assertEquals(0, first.activity.count(110))
        assertTrue(first.activity.isLoaded(115))
        assertFalse(first.activity.isLoaded(121))
        chat.onPage(page + message("e", 130, "later"), 0)
        assertTrue("Listeners hear about the same activity growing", chat.updates.value != first)
        assertEquals(1, chat.updates.value!!.activity.count(100))
        assertEquals(1, chat.updates.value!!.activity.count(130))
        assertNull("Only a downloaded chat can be searched", chat.search.archive.value)
        filter = ChatDisplayFilter("rowan", null)
        chat.onFilterChanged()
        assertNull("A burst from a user who is now hidden is no highlight", chat.updates.value)
        chat.onPage(page, 0)
        assertEquals(0, chat.updates.value!!.activity.count(100))
        assertEquals(1, chat.updates.value!!.activity.count(110))
    }
}
