package com.github.andreyasadchy.xtra.repository

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.model.VideoPosition
import com.github.andreyasadchy.xtra.util.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [28])
class ContinueWatchingStoreTest {
    private val accounts = RuntimeEnvironment.getApplication().getSharedPreferences("continueWatching", Context.MODE_PRIVATE)
    private val store = ContinueWatchingStore(accounts)

    private fun entry(id: Long, openedAt: Long, owner: String = "11", duration: Int? = 3600, unowned: Long? = null) =
        ContinueWatchingEntry(owner, id, openedAt, duration, unowned)

    private fun unfinished(entries: List<ContinueWatchingEntry>, vararg positions: Pair<Long, Long>, limit: Int = 20) =
        unfinishedVideos(entries, positions.map { VideoPosition(it.first, it.second) }, "11", limit).map { it.videoId }

    @Test fun `the last opened comes first and the limit keeps the newest`() {
        val entries = listOf(entry(1, openedAt = 10), entry(2, openedAt = 30), entry(3, openedAt = 20))
        val positions = arrayOf(1L to 60_000L, 2L to 60_000L, 3L to 60_000L)
        assertEquals(listOf(2L, 3L, 1L), unfinished(entries, *positions))
        assertEquals(listOf(2L, 3L), unfinished(entries, *positions, limit = 2))
    }

    @Test fun `only the owner's started and unfinished VoDs count`() {
        val entries = listOf(
            entry(1, 9), entry(2, 8), entry(3, 7), entry(4, 6), entry(5, 5, owner = "22"),
            entry(6, 4, unowned = 60_000L), entry(7, 3, duration = null),
        )
        val shown = unfinished(
            entries, 1L to 60_000L, 2L to 0L, 4L to 3_590_000L, 5L to 60_000L, 6L to 60_000L, 7L to 9_000_000L, 8L to 60_000L,
        )
        assertEquals("3 has no position and 8 no owner", listOf(1L, 7L), shown)
    }

    @Test fun `the last seconds count as finished, except where that is the whole video`() {
        assertFalse(isVideoFinished(3_584_999L, 3600))
        assertTrue(isVideoFinished(3_585_000L, 3600))
        assertFalse(isVideoFinished(5_000L, 10))
        assertTrue(isVideoFinished(10_000L, 10))
        assertFalse(isVideoFinished(5_000L, null))
    }

    @Test fun `reopening moves a VoD up and keeps what it knows about older progress`() {
        store.add(entry(1, 10, unowned = 5_000L))
        store.add(entry(2, 20))
        assertTrue(store.reopen("11", 1, 7200, now = 30))
        assertFalse(store.reopen("22", 1, 7200, now = 40))
        assertEquals(listOf(entry(1, 30, duration = 7200, unowned = 5_000L), entry(2, 20)), store.entries())
    }

    @Test fun `a VoD has one owner at a time`() {
        store.add(entry(1, 10))
        store.add(entry(1, 20, owner = "22"))
        assertEquals(listOf("22"), store.entries().map { it.owner })
        assertTrue(store.release("22", 1, mediaActive = true))
        assertEquals("its own entry stays", 1, store.entries().size)
        store.add(entry(2, 30, owner = "33"))
        assertTrue("an older VoD can't be the one still playing", store.release("11", 1, mediaActive = true))
        assertFalse(store.release("11", 2, mediaActive = true))
        assertTrue(store.entries().isEmpty())
    }

    @Test fun `the stored list is bounded and survives damage`() {
        repeat(ContinueWatchingStore.MAX_ENTRIES + 5) { store.add(entry(it + 1L, openedAt = it.toLong())) }
        assertEquals(ContinueWatchingStore.MAX_ENTRIES, store.entries().size)
        assertFalse(store.entries().any { it.videoId <= 5L })
        accounts.edit { putString(ContinueWatchingStore.KEY, "[{") }
        assertTrue(store.entries().isEmpty())
        store.add(entry(1, 1))
        store.clear()
        assertTrue(store.entries().isEmpty())
    }

    @Test fun `signed out is an owner of its own`() {
        assertEquals(ContinueWatchingStore.GUEST, store.owner)
        accounts.edit { putString(C.USER_ID, "11") }
        assertEquals("11", store.owner)
    }

    @Test fun `stale per-video generations cannot overwrite newer ownership or clear`() {
        val gen1 = store.releaseAndNextGeneration("11", 1L, mediaActive = false)!!
        val gen2 = store.releaseAndNextGeneration("22", 1L, mediaActive = false)!!

        // Newer open finishes first and records account 22.
        assertTrue(store.addIfCurrent(entry(1L, openedAt = 20, owner = "22"), gen2))
        // Delayed older open for account 11 must be rejected.
        assertFalse(store.addIfCurrent(entry(1L, openedAt = 10, owner = "11"), gen1))
        assertEquals(listOf("22"), store.entries().map { it.owner })

        // Clearing invalidates any still-pending generation too.
        val gen3 = store.releaseAndNextGeneration("33", 2L, mediaActive = false)!!
        store.clear()
        assertFalse(store.addIfCurrent(entry(2L, openedAt = 30, owner = "33"), gen3))
        assertTrue(store.entries().isEmpty())
    }
}
