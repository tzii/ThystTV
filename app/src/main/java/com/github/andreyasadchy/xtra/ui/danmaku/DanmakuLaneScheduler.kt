package com.github.andreyasadchy.xtra.ui.danmaku

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Pure-Kotlin lane scheduler, collision avoidance engine, and virtual clock for scrolling Danmaku.
 *
 * All motion is parameterized over [virtualTimeMs], which advances only while unpaused and scales
 * with video playback speed. Collision checks are exact across the entire lifetime of two items
 * in the same lane using linear endpoint clearance (entry clearance at spawn + exit clearance at
 * departure), preventing both entry overlap and fast-comment catch-up overlap.
 *
 * Memory is strictly bounded by [maxActiveItems] and [maxPendingItems].
 */
internal class DanmakuLaneScheduler<T>(
    private val maxActiveItems: Int = DEFAULT_MAX_ACTIVE_ITEMS,
    private val maxPendingItems: Int = DEFAULT_MAX_PENDING_ITEMS,
    private val maxPendingAgeMs: Long = DEFAULT_MAX_PENDING_AGE_MS,
) {
    data class ViewportConfig(
        val widthPx: Float,
        val heightPx: Float,
        val laneHeightPx: Float,
        val topMarginPx: Float = 0f,
        val horizontalGapPx: Float = 24f,
        val displayAreaFraction: Float = 0.5f,
        val maxLanes: Int = DanmakuSettings.DEFAULT_MAX_LANES,
        val speedMultiplier: Float = 1.0f,
    ) {
        val usableHeightPx: Float
            get() = max(0f, (heightPx - topMarginPx) * displayAreaFraction.coerceIn(0.1f, 1.0f))

        val laneCount: Int
            get() {
                if (widthPx <= 0f || heightPx <= 0f || laneHeightPx <= 0f) return 0
                val fitting = floor(usableHeightPx / laneHeightPx).toInt().coerceAtLeast(1)
                return min(maxLanes.coerceAtLeast(1), fitting)
            }
    }

    class ActiveItem<T>(
        val payload: T,
        val lane: Int,
        val startTimeMs: Long,
        val endTimeMs: Long,
        val startX: Float,
        val speedPxPerMs: Float,
        val widthPx: Float,
        val heightPx: Float,
        var yPx: Float,
    ) {
        fun xAt(nowMs: Long): Float = startX - speedPxPerMs * (nowMs - startTimeMs)
        fun rightAt(nowMs: Long): Float = xAt(nowMs) + widthPx
    }

    internal class PendingItem<T>(
        val payload: T,
        var widthPx: Float,
        var heightPx: Float,
        val enqueuedAtMs: Long,
    )

    var virtualTimeMs: Long = 0L
        private set

    var isPaused: Boolean = false
        private set

    var config: ViewportConfig = ViewportConfig(widthPx = 0f, heightPx = 0f, laneHeightPx = 1f)
        private set

    private val active = ArrayList<ActiveItem<T>>(maxActiveItems.coerceAtLeast(1))
    private val pending = ArrayDeque<PendingItem<T>>(maxPendingItems.coerceAtLeast(1))

    val activeCount: Int get() = active.size
    val pendingCount: Int get() = pending.size
    val laneCount: Int get() = config.laneCount

    init {
        require(maxActiveItems > 0) { "maxActiveItems must be positive: $maxActiveItems" }
        require(maxPendingItems >= 0) { "maxPendingItems must be non-negative: $maxPendingItems" }
        require(maxPendingAgeMs >= 0L) { "maxPendingAgeMs must be non-negative: $maxPendingAgeMs" }
    }

    fun setPaused(paused: Boolean) {
        isPaused = paused
    }

    /**
     * Updates viewport geometry and display policy. Any active item whose lane now exceeds
     * the new lane count is immediately evicted via [onEvict].
     */
    fun updateConfig(
        newConfig: ViewportConfig,
        onEvict: ((T) -> Unit)? = null,
    ) {
        config = newConfig
        val lanes = newConfig.laneCount
        val iterator = active.iterator()
        while (iterator.hasNext()) {
            val item = iterator.next()
            if (item.lane >= lanes) {
                iterator.remove()
                onEvict?.invoke(item.payload)
            } else {
                item.yPx = laneTopY(item.lane, newConfig)
            }
        }
    }

    /**
     * Attempts to place a new item immediately in the topmost collision-free lane.
     * If no lane is currently free (or the active pool is full), buffers the item in the
     * bounded pending queue (evicting the oldest pending item if full) so micro-bursts
     * drain smoothly without overlap or unbounded memory growth.
     *
     * Returns true if placed immediately or buffered, false if dropped immediately
     * (e.g. viewport unmeasured, paused, or zero pending capacity when full).
     */
    fun enqueue(
        payload: T,
        widthPx: Float,
        heightPx: Float,
        onEvict: ((T) -> Unit)? = null,
        onDropPending: ((T) -> Unit)? = null,
    ): Boolean {
        if (isPaused || config.laneCount <= 0 || widthPx <= 0f || heightPx <= 0f) {
            onDropPending?.invoke(payload)
            return false
        }
        evictExpired(onEvict)

        if (tryPlace(payload, widthPx, heightPx) != null) {
            return true
        }

        if (maxPendingItems == 0) {
            onDropPending?.invoke(payload)
            return false
        }
        while (pending.size >= maxPendingItems) {
            val dropped = pending.removeFirst()
            onDropPending?.invoke(dropped.payload)
        }
        pending.addLast(PendingItem(payload, widthPx, heightPx, virtualTimeMs))
        return true
    }

    /**
     * Advances the virtual clock by [frameDeltaMs] * [playbackSpeed] (unless paused),
     * evicts finished comments, drops expired pending comments, and promotes waiting
     * comments into any newly cleared lanes.
     */
    fun step(
        frameDeltaMs: Long,
        playbackSpeed: Float = 1.0f,
        onEvict: ((T) -> Unit)? = null,
        onDropPending: ((T) -> Unit)? = null,
    ) {
        if (isPaused) return
        if (frameDeltaMs > 0L) {
            val clampedDelta = frameDeltaMs.coerceAtMost(MAX_FRAME_DELTA_MS)
            val clampedSpeed = playbackSpeed.coerceIn(MIN_PLAYBACK_SPEED, MAX_PLAYBACK_SPEED)
            val advance = (clampedDelta * clampedSpeed).roundToLong().coerceAtLeast(1L)
            virtualTimeMs += advance
        }
        evictExpired(onEvict)
        drainPending(onDropPending)
    }

    /** Clears all active and pending items immediately (e.g. on seek, stream switch, hide, destroy). */
    fun clear(
        onEvict: ((T) -> Unit)? = null,
        onDropPending: ((T) -> Unit)? = null,
    ) {
        for (i in 0 until active.size) {
            onEvict?.invoke(active[i].payload)
        }
        active.clear()
        while (pending.isNotEmpty()) {
            val dropped = pending.removeFirst()
            onDropPending?.invoke(dropped.payload)
        }
    }

    /** Zero-allocation iteration over active scrolling items. */
    inline fun forEachActive(block: (ActiveItem<T>) -> Unit) {
        val items = activeSnapshotInternal()
        var i = 0
        while (i < items.size) {
            block(items[i])
            i++
        }
    }

    /** Zero-allocation iteration over queued (pending) items waiting for a free lane. */
    inline fun forEachPending(block: (PendingItem<T>) -> Unit) {
        val items = pendingSnapshotInternal()
        var i = 0
        while (i < items.size) {
            block(items[i])
            i++
        }
    }

    @PublishedApi
    internal fun activeSnapshotInternal(): List<ActiveItem<T>> = active

    @PublishedApi
    internal fun pendingSnapshotInternal(): ArrayDeque<PendingItem<T>> = pending

    fun hasWork(): Boolean = active.isNotEmpty() || pending.isNotEmpty()

    /** Transit duration in ms for a comment across the current viewport width. */
    fun transitDurationMs(cfg: ViewportConfig = config): Long {
        val widthFactor = (cfg.widthPx / BASE_REFERENCE_WIDTH_PX).coerceIn(0.65f, 1.35f)
        val speed = cfg.speedMultiplier.coerceIn(0.5f, 3.0f)
        return (BASE_TRANSIT_DURATION_MS * widthFactor / speed)
            .roundToLong()
            .coerceIn(MIN_TRANSIT_DURATION_MS, MAX_TRANSIT_DURATION_MS)
    }

    private fun evictExpired(onEvict: ((T) -> Unit)?) {
        var i = active.size - 1
        while (i >= 0) {
            val item = active[i]
            if (virtualTimeMs >= item.endTimeMs) {
                active.removeAt(i)
                onEvict?.invoke(item.payload)
            }
            i--
        }
    }

    private fun drainPending(onDropPending: ((T) -> Unit)?) {
        while (pending.isNotEmpty()) {
            val head = pending.first()
            if (virtualTimeMs - head.enqueuedAtMs > maxPendingAgeMs) {
                pending.removeFirst()
                onDropPending?.invoke(head.payload)
                continue
            }
            if (tryPlace(head.payload, head.widthPx, head.heightPx) != null) {
                pending.removeFirst()
            } else {
                break
            }
        }
    }

    private fun tryPlace(payload: T, widthPx: Float, heightPx: Float): ActiveItem<T>? {
        if (active.size >= maxActiveItems) return null
        val lanes = config.laneCount
        if (lanes <= 0) return null

        val durationMs = transitDurationMs(config)
        val startX = config.widthPx
        val speedPxPerMs = (startX + widthPx) / durationMs.toFloat()
        val endTimeMs = virtualTimeMs + durationMs

        for (lane in 0 until lanes) {
            if (isLaneFree(lane, virtualTimeMs, endTimeMs, startX, speedPxPerMs, config.horizontalGapPx)) {
                val item = ActiveItem(
                    payload = payload,
                    lane = lane,
                    startTimeMs = virtualTimeMs,
                    endTimeMs = endTimeMs,
                    startX = startX,
                    speedPxPerMs = speedPxPerMs,
                    widthPx = widthPx,
                    heightPx = heightPx,
                    yPx = laneTopY(lane, config),
                )
                active.add(item)
                return item
            }
        }
        return null
    }

    private fun isLaneFree(
        lane: Int,
        newStartMs: Long,
        newEndMs: Long,
        newStartX: Float,
        newSpeedPxPerMs: Float,
        gapPx: Float,
    ): Boolean {
        for (i in 0 until active.size) {
            val existing = active[i]
            if (existing.lane != lane) continue
            if (willCollide(
                    existingStartMs = existing.startTimeMs,
                    existingEndMs = existing.endTimeMs,
                    existingStartX = existing.startX,
                    existingSpeedPxPerMs = existing.speedPxPerMs,
                    existingWidthPx = existing.widthPx,
                    newStartMs = newStartMs,
                    newEndMs = newEndMs,
                    newStartX = newStartX,
                    newSpeedPxPerMs = newSpeedPxPerMs,
                    gapPx = gapPx,
                )
            ) {
                return false
            }
        }
        return true
    }

    private fun laneTopY(lane: Int, cfg: ViewportConfig): Float =
        cfg.topMarginPx + lane * cfg.laneHeightPx

    companion object {
        const val DEFAULT_MAX_ACTIVE_ITEMS = 64
        const val DEFAULT_MAX_PENDING_ITEMS = 32
        const val DEFAULT_MAX_PENDING_AGE_MS = 1500L
        const val BASE_TRANSIT_DURATION_MS = 7000L
        const val MIN_TRANSIT_DURATION_MS = 2500L
        const val MAX_TRANSIT_DURATION_MS = 14000L
        const val BASE_REFERENCE_WIDTH_PX = 1280f
        const val MAX_FRAME_DELTA_MS = 100L
        const val MIN_PLAYBACK_SPEED = 0.25f
        const val MAX_PLAYBACK_SPEED = 3.0f

        /**
         * Exact analytic collision predicate for two linear right-to-left scrolling items in the
         * same lane over [newStartMs, min(existingEndMs, newEndMs)].
         *
         * Because separation S(t) = x_new(t) - (x_existing(t) + existingWidthPx + gapPx) is linear
         * in t, S(t) >= 0 holds for all t in the overlap window iff it holds at both endpoints.
         */
        fun willCollide(
            existingStartMs: Long,
            existingEndMs: Long,
            existingStartX: Float,
            existingSpeedPxPerMs: Float,
            existingWidthPx: Float,
            newStartMs: Long,
            newEndMs: Long,
            newStartX: Float,
            newSpeedPxPerMs: Float,
            gapPx: Float,
        ): Boolean {
            val windowEnd = min(existingEndMs, newEndMs)
            if (windowEnd <= newStartMs) return false

            // Endpoint 1: t = newStartMs (entry clearance)
            val existingRightAtStart =
                existingStartX - existingSpeedPxPerMs * (newStartMs - existingStartMs) + existingWidthPx
            if (existingRightAtStart + gapPx > newStartX) return true

            // Endpoint 2: t = windowEnd (catch-up clearance before existing exits)
            val existingRightAtEnd =
                existingStartX - existingSpeedPxPerMs * (windowEnd - existingStartMs) + existingWidthPx
            val newLeftAtEnd = newStartX - newSpeedPxPerMs * (windowEnd - newStartMs)
            return existingRightAtEnd + gapPx > newLeftAtEnd
        }
    }
}
