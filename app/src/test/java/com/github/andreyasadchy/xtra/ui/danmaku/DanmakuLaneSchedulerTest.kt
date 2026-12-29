package com.github.andreyasadchy.xtra.ui.danmaku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmakuLaneSchedulerTest {

    private fun defaultConfig(
        widthPx: Float = 1280f,
        heightPx: Float = 720f,
        laneHeightPx: Float = 60f,
        topMarginPx: Float = 0f,
        horizontalGapPx: Float = 24f,
        displayAreaFraction: Float = 0.5f,
        maxLanes: Int = 8,
        speedMultiplier: Float = 1.0f,
    ) = DanmakuLaneScheduler.ViewportConfig(
        widthPx = widthPx,
        heightPx = heightPx,
        laneHeightPx = laneHeightPx,
        topMarginPx = topMarginPx,
        horizontalGapPx = horizontalGapPx,
        displayAreaFraction = displayAreaFraction,
        maxLanes = maxLanes,
        speedMultiplier = speedMultiplier,
    )

    @Test
    fun `places concurrent messages in distinct top-to-bottom lanes without overlap`() {
        val scheduler = DanmakuLaneScheduler<String>()
        scheduler.updateConfig(defaultConfig(heightPx = 720f, laneHeightPx = 60f, displayAreaFraction = 0.5f, maxLanes = 8))
        // 720 * 0.5 / 60 = 6 lanes
        assertEquals(6, scheduler.laneCount)

        for (i in 0 until 6) {
            assertTrue(scheduler.enqueue("msg-$i", widthPx = 220f, heightPx = 48f))
        }
        assertEquals(6, scheduler.activeCount)
        assertEquals(0, scheduler.pendingCount)

        val lanes = mutableListOf<Int>()
        scheduler.forEachActive { lanes.add(it.lane) }
        assertEquals(listOf(0, 1, 2, 3, 4, 5), lanes)
    }

    @Test
    fun `prevents fast long comment from catching up to slow short comment in same lane`() {
        val scheduler = DanmakuLaneScheduler<String>()
        scheduler.updateConfig(defaultConfig(widthPx = 1000f, heightPx = 200f, laneHeightPx = 60f, displayAreaFraction = 1.0f, maxLanes = 2))

        // Place a short comment in lane 0 (slow speed).
        assertTrue(scheduler.enqueue("short", widthPx = 80f, heightPx = 40f))
        // Advance just enough that the short comment's right edge has entered the screen with > 24px gap.
        scheduler.step(frameDeltaMs = 100L)
        scheduler.step(frameDeltaMs = 100L)
        scheduler.step(frameDeltaMs = 100L)
        scheduler.step(frameDeltaMs = 100L)
        scheduler.step(frameDeltaMs = 100L)
        scheduler.step(frameDeltaMs = 100L)
        scheduler.step(frameDeltaMs = 100L)
        scheduler.step(frameDeltaMs = 100L)
        scheduler.step(frameDeltaMs = 100L)

        // Now enqueue a very wide (much faster) comment. Even though lane 0 has entry clearance,
        // the wide comment would overtake the short one before exit, so it MUST take lane 1.
        assertTrue(scheduler.enqueue("very-long-fast-comment", widthPx = 900f, heightPx = 40f))

        val byPayload = mutableMapOf<String, DanmakuLaneScheduler.ActiveItem<String>>()
        scheduler.forEachActive { byPayload[it.payload] = it }
        assertEquals(0, byPayload["short"]!!.lane)
        assertEquals(1, byPayload["very-long-fast-comment"]!!.lane)
    }

    @Test
    fun `same-lane items never overlap at any point during their shared lifetime`() {
        val scheduler = DanmakuLaneScheduler<Int>(maxActiveItems = 64, maxPendingItems = 32)
        val cfg = defaultConfig(widthPx = 1280f, heightPx = 360f, laneHeightPx = 60f, displayAreaFraction = 1.0f, maxLanes = 4)
        scheduler.updateConfig(cfg)

        var id = 0
        repeat(240) { tick ->
            // Inject mixed short and wide comments every 100ms.
            if (tick % 2 == 0) {
                val width = if (id % 3 == 0) 640f else if (id % 3 == 1) 120f else 310f
                scheduler.enqueue(id++, widthPx = width, heightPx = 44f)
            }
            scheduler.step(frameDeltaMs = 50L)

            val active = scheduler.activeSnapshotInternal()
            val now = scheduler.virtualTimeMs
            for (i in active.indices) {
                for (j in i + 1 until active.size) {
                    val a = active[i]
                    val b = active[j]
                    if (a.lane == b.lane) {
                        val first = if (a.startTimeMs <= b.startTimeMs) a else b
                        val second = if (a.startTimeMs <= b.startTimeMs) b else a
                        val sep = second.xAt(now) - first.rightAt(now)
                        assertTrue(
                            "Overlap in lane ${a.lane} at t=$now: sep=$sep (first=${first.payload}, second=${second.payload})",
                            sep >= cfg.horizontalGapPx - 0.5f,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `pause freezes virtual clock and rejects intake while resume continues smoothly`() {
        val scheduler = DanmakuLaneScheduler<String>()
        scheduler.updateConfig(defaultConfig())

        assertTrue(scheduler.enqueue("hello", widthPx = 200f, heightPx = 40f))
        scheduler.step(frameDeltaMs = 100L)
        val pausedTime = scheduler.virtualTimeMs
        val xBeforePause = scheduler.activeSnapshotInternal().single().xAt(pausedTime)

        scheduler.setPaused(true)
        scheduler.step(frameDeltaMs = 100L)
        scheduler.step(frameDeltaMs = 100L)
        assertEquals(pausedTime, scheduler.virtualTimeMs)
        assertEquals(xBeforePause, scheduler.activeSnapshotInternal().single().xAt(scheduler.virtualTimeMs), 0.001f)

        var dropped = false
        assertFalse(scheduler.enqueue("while-paused", widthPx = 150f, heightPx = 40f, onDropPending = { dropped = true }))
        assertTrue(dropped)
        assertEquals(1, scheduler.activeCount)

        scheduler.setPaused(false)
        scheduler.step(frameDeltaMs = 100L)
        assertEquals(pausedTime + 100L, scheduler.virtualTimeMs)
        assertTrue(scheduler.activeSnapshotInternal().single().xAt(scheduler.virtualTimeMs) < xBeforePause)
    }

    @Test
    fun `playback speed and speed multiplier control transit pace`() {
        val slow = DanmakuLaneScheduler<String>()
        slow.updateConfig(defaultConfig(speedMultiplier = DanmakuSpeed.SLOW.multiplier))
        val fast = DanmakuLaneScheduler<String>()
        fast.updateConfig(defaultConfig(speedMultiplier = DanmakuSpeed.VERY_FAST.multiplier))

        assertTrue(fast.transitDurationMs() < slow.transitDurationMs())

        // Video at 2x playback speed advances virtual time twice as fast.
        slow.enqueue("vod", widthPx = 200f, heightPx = 40f)
        slow.step(frameDeltaMs = 50L, playbackSpeed = 2.0f)
        assertEquals(100L, slow.virtualTimeMs)

        // Large GC stalls are clamped so comments do not teleport off-screen.
        slow.step(frameDeltaMs = 5_000L, playbackSpeed = 1.0f)
        assertEquals(100L + DanmakuLaneScheduler.MAX_FRAME_DELTA_MS, slow.virtualTimeMs)
    }

    @Test
    fun `display area and max lanes shrink evicts out-of-range lanes with callback`() {
        val scheduler = DanmakuLaneScheduler<String>()
        scheduler.updateConfig(defaultConfig(heightPx = 720f, laneHeightPx = 60f, displayAreaFraction = 1.0f, maxLanes = 8))
        repeat(8) { i -> scheduler.enqueue("lane-$i", widthPx = 200f, heightPx = 40f) }
        assertEquals(8, scheduler.activeCount)

        val evicted = mutableListOf<String>()
        scheduler.updateConfig(
            defaultConfig(heightPx = 720f, laneHeightPx = 60f, displayAreaFraction = 0.25f, maxLanes = 8),
            onEvict = { evicted.add(it) },
        )
        // 720 * 0.25 / 60 = 3 lanes -> lanes 3..7 evicted.
        assertEquals(3, scheduler.laneCount)
        assertEquals(3, scheduler.activeCount)
        assertEquals(listOf("lane-3", "lane-4", "lane-5", "lane-6", "lane-7"), evicted)
    }

    @Test
    fun `clear and burst stress respect strict active and pending memory caps`() {
        val scheduler = DanmakuLaneScheduler<Int>(maxActiveItems = 12, maxPendingItems = 10, maxPendingAgeMs = 500L)
        scheduler.updateConfig(defaultConfig(heightPx = 720f, laneHeightPx = 60f, displayAreaFraction = 1.0f, maxLanes = 12))

        var droppedCount = 0
        var evictedCount = 0
        repeat(500) { i ->
            scheduler.enqueue(
                payload = i,
                widthPx = 300f,
                heightPx = 40f,
                onEvict = { evictedCount++ },
                onDropPending = { droppedCount++ },
            )
            assertTrue("active cap breached", scheduler.activeCount <= 12)
            assertTrue("pending cap breached", scheduler.pendingCount <= 10)
        }
        assertTrue(droppedCount > 0)

        // Advancing past maxPendingAgeMs drops stale pending items.
        repeat(10) {
            scheduler.step(
                frameDeltaMs = 100L,
                onEvict = { evictedCount++ },
                onDropPending = { droppedCount++ },
            )
        }

        // Clearing releases every remaining active and pending item.
        val beforeClear = scheduler.activeCount + scheduler.pendingCount
        var clearedTotal = 0
        scheduler.clear(
            onEvict = { clearedTotal++ },
            onDropPending = { clearedTotal++ },
        )
        assertEquals(beforeClear, clearedTotal)
        assertEquals(0, scheduler.activeCount)
        assertEquals(0, scheduler.pendingCount)
        assertFalse(scheduler.hasWork())
    }
}
