package com.github.andreyasadchy.xtra.ui.player.vodheatmap

import com.github.andreyasadchy.xtra.ui.chat.ChatDisplayFilter
import com.github.andreyasadchy.xtra.ui.common.ProtectedCategory
import com.github.andreyasadchy.xtra.ui.common.ProtectedChannel
import com.github.andreyasadchy.xtra.ui.common.SpoilerShieldRules
import com.github.andreyasadchy.xtra.ui.common.SpoilerSubject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VodHeatmapTest {
    private val noFilter = ChatDisplayFilter(null, null)
    private val activity = VodChatActivity()
    private var nextId = 0

    private fun chat(second: Int, count: Int = 1, text: String = "hello there") = repeat(count) {
        activity.add(second * 1000L + 250, "id${nextId++}", "viewer", "Viewer", text)
    }

    /** One message every 5 seconds, all of it loaded, as in a downloaded chat. */
    private fun quietChat(seconds: Int) {
        for (second in 0 until seconds step 5) chat(second)
        activity.markLoaded(0, seconds)
    }

    @Test fun `levels follow where chat is and reach 1 at the busiest part`() {
        quietChat(1000)
        chat(600, 50)
        val levels = VodHeatmap.levels(activity, 1_000_000)!!
        assertEquals(VodHeatmap.MAX_BUCKETS, levels.size)
        assertEquals(1f, levels.max(), 0f)
        assertEquals(600 * levels.size / 1000, levels.indices.maxBy { levels[it] })
        assertTrue(levels.all { it in 0f..1f })
        assertTrue(levels[10] < 0.2f)
    }

    @Test fun `chat that has not loaded is a gap and silence that has loaded is zero`() {
        chat(100, 5)
        activity.markLoaded(100, 200)
        val levels = VodHeatmap.levels(activity, 1_600_000)!! // 10 seconds each
        assertTrue(levels[9].isNaN())
        assertEquals(1f, levels[10], 0f)
        assertEquals(0f, levels[15], 0f)
        assertTrue(levels[21].isNaN())
    }

    @Test fun `empty, unknown-length and very short recordings have no heatmap or highlights`() {
        assertNull(VodHeatmap.levels(activity, 600_000))
        assertTrue(VodHeatmap.peaks(activity, 600_000, noFilter).isEmpty())
        activity.markLoaded(0, 600)
        assertNull(VodHeatmap.levels(activity, 600_000))
        chat(3, 40)
        for (duration in listOf(0L, -9_223_372_036_854_775_807L, 12_000L)) {
            assertNull(VodHeatmap.levels(activity, duration))
            assertTrue(VodHeatmap.peaks(activity, duration, noFilter).isEmpty())
        }
        assertEquals(6, VodHeatmap.levels(activity, 30_000)!!.size)
    }

    @Test fun `messages past the end of the recording are left out`() {
        quietChat(300)
        chat(900, 80)
        assertTrue(VodHeatmap.peaks(activity, 300_000, noFilter).isEmpty())
        assertEquals(1f, VodHeatmap.levels(activity, 300_000)!!.max(), 0f)
        chat(5000)
        assertNull(VodHeatmap.levels(VodChatActivity().apply { add(400_000, "x", "a", "A", "late") }, 300_000))
    }

    @Test fun `separate bursts become highlights in time order with their relative intensity`() {
        quietChat(3600)
        chat(900, 20, "first big play")
        chat(2400, 41, "what a finish that was")
        val peaks = VodHeatmap.peaks(activity, 3_600_000, noFilter)
        assertEquals(2, peaks.size)
        assertTrue(peaks[0].positionMs in 898_000..900_000)
        assertTrue(peaks[1].positionMs in 2_398_000..2_400_000)
        assertEquals(100, peaks[1].intensityPercent)
        assertTrue(peaks[0].intensityPercent in 45..55)
        assertEquals("what a finish that was", peaks[1].sample)
        assertEquals("Viewer", peaks[1].sender)
        assertEquals(peaks[1].positionMs - VodHeatmap.LEAD_IN_MS, peaks[1].seekMs)
    }

    @Test fun `even chat has no highlight, and the slope of one burst is not a second one`() {
        for (second in 0 until 1800) chat(second, 3)
        assertTrue(VodHeatmap.peaks(activity, 1_800_000, noFilter).isEmpty())
        for (offset in -40..40) chat(900 + offset, 60 - kotlin.math.abs(offset))
        val peak = VodHeatmap.peaks(activity, 1_800_000, noFilter).single()
        assertTrue("${peak.positionMs}", peak.positionMs in 890_000..905_000)
    }

    @Test fun `highlights are capped to the busiest ones`() {
        quietChat(7200)
        for (i in 1..15) chat(i * 450, 10 + i)
        val peaks = VodHeatmap.peaks(activity, 7_200_000, noFilter)
        assertEquals(VodHeatmap.MAX_PEAKS, peaks.size)
        assertTrue(peaks.first().positionMs > 5 * 450_000)
        assertEquals(peaks.sortedBy { it.positionMs }, peaks)
    }

    @Test fun `the lead-in stays inside the recording`() {
        assertEquals(0L, VodHeatmap.seekTarget(3_000, 60_000))
        assertEquals(0L, VodHeatmap.seekTarget(8_000, 60_000))
        assertEquals(22_000L, VodHeatmap.seekTarget(30_000, 60_000))
        assertEquals(60_000L, VodHeatmap.seekTarget(90_000, 60_000))
        assertEquals(0L, VodHeatmap.seekTarget(90_000, 0))
        quietChat(600)
        chat(1, 30)
        assertEquals(0L, VodHeatmap.peaks(activity, 600_000, noFilter).first().seekMs)
    }

    @Test fun `a page loaded again after a seek is counted once`() {
        repeat(2) { for (id in 0 until 5000) activity.add(60_000, "same$id", "a", "A", "hi") }
        assertEquals(5000, activity.count(60))
        activity.add(60_000, null, "a", "A", "hi")
        assertEquals(5001, activity.count(60))
    }

    @Test fun `broken times are ignored`() {
        assertFalse(activity.add(-1, "a", "a", "A", "hi"))
        assertFalse(activity.add(1_767_000_000_000, "b", "a", "A", "hi"))
        assertEquals(0, activity.endSecond)
    }

    @Test fun `a filter changed later still keeps its words and users out of sample lines`() {
        quietChat(600)
        activity.add(300_000, "s1", "spoiler_bot", "SpoilerBot", "the longest and therefore best line of this moment")
        chat(300, 20, "nice round")
        assertEquals("SpoilerBot", VodHeatmap.peaks(activity, 600_000, noFilter).single().sender)
        for (filter in listOf(ChatDisplayFilter("spoiler_bot", null), ChatDisplayFilter(null, "longest"))) {
            assertTrue(VodHeatmap.peaks(activity, 600_000, filter).single().sample != "the longest and therefore best line of this moment")
        }
    }

    @Test fun `samples prefer a readable line over commands, links and walls of text`() {
        val lines = listOf("!drops claim now please", "https://example.com/a/long/link", "x".repeat(400), "gg", "that was incredible")
        assertEquals("that was incredible", lines.maxBy(VodChatActivity::sampleScore))
    }

    private val chess = SpoilerSubject(key = "player", channelId = "c1", gameId = "g1", gameName = "Chess")
    private val racing = chess.copy(gameId = "g2", gameName = "Racing")
    private val channelRule = SpoilerShieldRules(channels = listOf(ProtectedChannel(id = "c1")))
    private val racingRule = SpoilerShieldRules(categories = listOf(ProtectedCategory(id = "g2", name = "Racing")))

    private fun isProtected(
        rules: SpoilerShieldRules = SpoilerShieldRules(),
        subjects: List<SpoilerSubject> = listOf(chess),
        chaptersUnknown: Boolean = false,
        spoilerFree: Boolean = false,
    ) = VodChatSpoilerGate.isProtected(rules, subjects, chaptersUnknown, spoilerFree)

    @Test fun `a protected channel, category or chapter and spoiler-free videos protect the whole recording`() {
        assertFalse(isProtected())
        assertTrue(isProtected(channelRule))
        assertFalse(isProtected(racingRule))
        assertTrue(isProtected(racingRule, subjects = listOf(chess, chess, racing)))
        assertTrue(isProtected(spoilerFree = true))
    }

    @Test fun `unknown chapters only matter when a category is protected`() {
        assertFalse(isProtected(chaptersUnknown = true))
        assertTrue(isProtected(racingRule, chaptersUnknown = true))
    }
}
