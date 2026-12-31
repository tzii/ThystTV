package com.github.andreyasadchy.xtra.ui.danmaku

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import androidx.core.view.isVisible
import kotlin.math.min

/**
 * Hardware-accelerated scrolling Danmaku overlay view.
 *
 * Non-interactive (`clickable = false`, `focusable = false`), so it never intercepts player
 * touch gestures, D-pad focus, or accessibility traversal.
 *
 * When inactive, paused, or empty, its [Choreographer] loop stops completely (0% CPU).
 * When active, each scrolling comment is pre-rendered once into a memory-bounded bitmap and
 * drawn with a single `canvas.drawBitmap` call per frame.
 */
class DanmakuOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    internal class RenderItem(
        val message: DanmakuMessage,
        // Active comments keep the style used to schedule their width and exit time.
        var rasterizer: DanmakuRasterizer,
        var bitmap: Bitmap?,
        var bitmapBytes: Int,
        val emoteKeys: Set<String>,
    )

    private val density = resources.displayMetrics.density
    private val shortScreenSidePx: Int
        get() = min(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)

    private var settings: DanmakuSettings = DanmakuSettings()
    private var playbackSpeed: Float = 1.0f
    private var topInsetPx: Float = 0f

    // Lazy initialization so standard/floating chat pays zero allocation cost while Danmaku is off.
    private var scheduler: DanmakuLaneScheduler<RenderItem>? = null
    private var rasterizer: DanmakuRasterizer? = null
    private var emoteCache: DanmakuEmoteCache? = null
    private var bitmapBudget: DanmakuCommentBitmapBudget? = null
    private var emoteLoader: DanmakuEmoteLoader? = null

    private val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var frameCallbackPosted = false
    private var lastFrameTimeNanos = 0L

    private val frameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        frameCallbackPosted = false
        val sched = scheduler ?: return@FrameCallback
        if (!isAttachedToWindow || visibility != VISIBLE || sched.isPaused) {
            lastFrameTimeNanos = 0L
            return@FrameCallback
        }
        val deltaMs = if (lastFrameTimeNanos > 0L && frameTimeNanos > lastFrameTimeNanos) {
            (frameTimeNanos - lastFrameTimeNanos) / 1_000_000L
        } else {
            16L
        }
        lastFrameTimeNanos = frameTimeNanos
        sched.step(
            frameDeltaMs = deltaMs,
            playbackSpeed = playbackSpeed,
            onEvict = ::releaseItemBitmap,
            onDropPending = ::releaseItemBitmap,
        )
        invalidate()
        if (sched.hasWork() && !sched.isPaused) {
            scheduleNextFrame()
        } else {
            lastFrameTimeNanos = 0L
        }
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    internal fun configure(
        newSettings: DanmakuSettings,
        getLocalEmoteBytes: ((String, Pair<Long, Int>) -> ByteArray?)? = null,
    ) {
        val prevTextSize = settings.textSize
        val prevShowEmotes = settings.showEmotes
        settings = newSettings
        drawPaint.alpha = newSettings.alphaInt

        if (scheduler == null) {
            if (!newSettings.enabled) return
            ensureInitialized(getLocalEmoteBytes)
        }

        val needsRasterRefresh = prevTextSize != newSettings.textSize || prevShowEmotes != newSettings.showEmotes
        updateViewportConfig(refreshStyle = needsRasterRefresh)
        invalidate()
    }

    internal fun setLocalEmoteBytesProvider(provider: ((String, Pair<Long, Int>) -> ByteArray?)?) {
        val cache = emoteCache ?: return
        emoteLoader?.cancelAll()
        emoteLoader = DanmakuEmoteLoader(context, cache, provider)
    }

    internal fun setTopInsetPx(insetPx: Int) {
        val clamped = insetPx.coerceAtLeast(0).toFloat()
        if (topInsetPx == clamped) return
        topInsetPx = clamped
        updateViewportConfig()
    }

    internal fun setPlaybackPaused(paused: Boolean) {
        val sched = scheduler ?: return
        if (sched.isPaused == paused) return
        sched.setPaused(paused)
        if (paused) {
            stopFrameLoop()
        } else if (isVisible && isAttachedToWindow && sched.hasWork()) {
            scheduleNextFrame()
        }
    }

    internal fun setPlaybackSpeed(speed: Float) {
        playbackSpeed = speed.coerceIn(
            DanmakuLaneScheduler.MIN_PLAYBACK_SPEED,
            DanmakuLaneScheduler.MAX_PLAYBACK_SPEED,
        )
    }

    internal fun enqueueMessage(message: DanmakuMessage) {
        if (visibility != VISIBLE || width <= 0 || height <= 0) return
        ensureInitialized(null)
        val sched = scheduler ?: return
        val rast = rasterizer ?: return
        val cache = emoteCache ?: return
        val budget = bitmapBudget ?: return
        if (sched.isPaused) return

        val measured = rast.measure(message, cache)
        val bitmap = rast.rasterize(message, measured, cache, budget)
        val bytes = bitmap?.allocationByteCount ?: 0
        val emoteRefs = message.emoteRefs
        val emoteKeys = if (emoteRefs.isEmpty()) emptySet() else emoteRefs.mapTo(HashSet(emoteRefs.size)) { it.key }

        val item = RenderItem(
            message = message,
            rasterizer = rast,
            bitmap = bitmap,
            bitmapBytes = bytes,
            emoteKeys = emoteKeys,
        )
        val accepted = sched.enqueue(
            payload = item,
            widthPx = measured.widthPx,
            heightPx = measured.heightPx,
            onEvict = ::releaseItemBitmap,
            onDropPending = ::releaseItemBitmap,
        )
        if (!accepted) {
            releaseItemBitmap(item)
            return
        }

        // Kick off non-blocking emote loads for any uncached emotes in this comment.
        val loader = emoteLoader
        if (loader != null && emoteRefs.isNotEmpty()) {
            val emoteHeight = rast.metrics.emoteHeightPx
            for (ref in emoteRefs) {
                if (cache.get(ref.key) == null) {
                    loader.getOrLoad(ref, emoteHeight) {
                        onEmoteLoaded(ref.key)
                    }
                }
            }
        }

        if (isAttachedToWindow && !sched.isPaused) {
            scheduleNextFrame()
        }
    }

    internal fun clear() {
        stopFrameLoop()
        scheduler?.clear(
            onEvict = ::releaseItemBitmap,
            onDropPending = ::releaseItemBitmap,
        )
        emoteLoader?.cancelAll()
        bitmapBudget?.reset()
        invalidate()
    }

    internal fun release() {
        clear()
        emoteLoader?.release()
        emoteLoader = null
        emoteCache?.clear()
        emoteCache = null
        bitmapBudget?.reset()
        bitmapBudget = null
        scheduler = null
        rasterizer = null
    }

    internal val activeCommentCount: Int
        get() = scheduler?.activeCount ?: 0

    internal val pendingCommentCount: Int
        get() = scheduler?.pendingCount ?: 0

    internal val commentBitmapUsedBytes: Int
        get() = bitmapBudget?.usedBytes ?: 0

    internal val emoteCacheBytes: Int
        get() = emoteCache?.currentBytes ?: 0

    internal val isOverlayInitialized: Boolean
        get() = scheduler != null

    internal fun putCachedEmoteForTest(key: String, bitmap: Bitmap): Boolean {
        val cache = emoteCache ?: return false
        return cache.put(key, bitmap)
    }

    internal fun notifyEmoteLoadedForTest(key: String) {
        onEmoteLoaded(key)
    }

    internal fun pendingBitmapsForTest(): List<Bitmap?> {
        val sched = scheduler ?: return emptyList()
        val list = ArrayList<Bitmap?>()
        sched.forEachPending { list.add(it.payload.bitmap) }
        return list
    }

    internal fun advanceForTest(deltaMs: Long) {
        val sched = scheduler ?: return
        var remaining = deltaMs
        while (remaining > 0L) {
            val chunk = min(remaining, DanmakuLaneScheduler.MAX_FRAME_DELTA_MS)
            sched.step(
                frameDeltaMs = chunk,
                playbackSpeed = playbackSpeed,
                onEvict = ::releaseItemBitmap,
                onDropPending = ::releaseItemBitmap,
            )
            remaining -= chunk
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (scheduler != null && w > 0 && h > 0) {
            updateViewportConfig(refreshStyle = oldh != h)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val sched = scheduler
        if (sched != null && isVisible && !sched.isPaused && sched.hasWork()) {
            scheduleNextFrame()
        }
    }

    override fun onDetachedFromWindow() {
        stopFrameLoop()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            stopFrameLoop()
        } else {
            val sched = scheduler
            if (sched != null && isAttachedToWindow && !sched.isPaused && sched.hasWork()) {
                scheduleNextFrame()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val sched = scheduler ?: return
        if (sched.activeCount == 0) return
        val rast = rasterizer ?: return
        val cache = emoteCache ?: return
        val nowMs = sched.virtualTimeMs
        val alpha = drawPaint.alpha

        sched.forEachActive { active ->
            val x = active.xAt(nowMs)
            if (x + active.widthPx < 0f || x > width.toFloat()) return@forEachActive
            val payload = active.payload
            val bmp = payload.bitmap
            val scale = min(1f, rast.metrics.lineHeightPx / active.heightPx)
            val save = if (scale < 1f || bmp == null) canvas.save() else -1
            if (scale < 1f) canvas.scale(scale, scale, x, active.yPx)
            if (bmp != null) {
                canvas.drawBitmap(bmp, x, active.yPx, drawPaint)
            } else {
                // Cache eviction can replace a cached image with longer fallback text.
                canvas.clipRect(x, active.yPx, x + active.widthPx, active.yPx + active.heightPx)
                payload.rasterizer.drawDirect(canvas, payload.message, x, active.yPx, alpha, cache)
            }
            if (save >= 0) canvas.restoreToCount(save)
        }
    }

    private fun ensureInitialized(getLocalEmoteBytes: ((String, Pair<Long, Int>) -> ByteArray?)?) {
        if (scheduler != null) return
        val cache = DanmakuEmoteCache()
        emoteCache = cache
        bitmapBudget = DanmakuCommentBitmapBudget()
        scheduler = DanmakuLaneScheduler()
        emoteLoader = DanmakuEmoteLoader(context, cache, getLocalEmoteBytes)
        drawPaint.alpha = settings.alphaInt
        updateViewportConfig()
    }

    private fun updateViewportConfig(refreshStyle: Boolean = false) {
        val sched = scheduler ?: return
        if (width <= 0 || height <= 0) return

        if (refreshStyle || rasterizer == null) {
            rasterizer = DanmakuRasterizer(resources.displayMetrics).apply {
                updateStyle(settings.textSize, height, shortScreenSidePx)
            }
            rerasterizePending()
        }
        val rast = rasterizer ?: return
        val topMargin = topInsetPx + (TOP_MARGIN_DP * density)
        val gapPx = HORIZONTAL_GAP_DP * density
        sched.updateConfig(
            newConfig = DanmakuLaneScheduler.ViewportConfig(
                widthPx = width.toFloat(),
                heightPx = height.toFloat(),
                laneHeightPx = rast.metrics.laneHeightPx,
                topMarginPx = topMargin,
                horizontalGapPx = gapPx,
                displayAreaFraction = settings.area.fraction,
                maxLanes = settings.maxLanes,
                speedMultiplier = settings.speed.multiplier,
            ),
            onEvict = ::releaseItemBitmap,
        )
    }

    private fun onEmoteLoaded(key: String) {
        val sched = scheduler ?: return
        val rast = rasterizer ?: return
        val cache = emoteCache ?: return
        val budget = bitmapBudget ?: return
        var updated = false
        sched.forEachActive { active ->
            val payload = active.payload
            if (key in payload.emoteKeys) {
                releaseItemBitmap(payload)
                val measured = DanmakuRasterizer.MeasuredComment(active.widthPx, active.heightPx)
                val newBmp = payload.rasterizer.rasterize(payload.message, measured, cache, budget)
                payload.bitmap = newBmp
                payload.bitmapBytes = newBmp?.allocationByteCount ?: 0
                updated = true
            }
        }
        sched.forEachPending { pending ->
            val payload = pending.payload
            if (key in payload.emoteKeys) {
                releaseItemBitmap(payload)
                val measured = rast.measure(payload.message, cache)
                val newBmp = rast.rasterize(payload.message, measured, cache, budget)
                payload.bitmap = newBmp
                payload.bitmapBytes = newBmp?.allocationByteCount ?: 0
                pending.widthPx = measured.widthPx
                pending.heightPx = measured.heightPx
                updated = true
            }
        }
        if (updated) invalidate()
    }

    private fun rerasterizePending() {
        val sched = scheduler ?: return
        val rast = rasterizer ?: return
        val cache = emoteCache ?: return
        val budget = bitmapBudget ?: return
        sched.forEachPending { pending ->
            val payload = pending.payload
            payload.rasterizer = rast
            releaseItemBitmap(payload)
            val measured = rast.measure(payload.message, cache)
            val newBmp = rast.rasterize(payload.message, measured, cache, budget)
            payload.bitmap = newBmp
            payload.bitmapBytes = newBmp?.allocationByteCount ?: 0
            pending.widthPx = measured.widthPx
            pending.heightPx = measured.heightPx
        }
    }

    private fun releaseItemBitmap(item: RenderItem) {
        if (item.bitmapBytes > 0) {
            bitmapBudget?.release(item.bitmapBytes)
            item.bitmapBytes = 0
        }
        item.bitmap = null
    }

    private fun scheduleNextFrame() {
        if (frameCallbackPosted) return
        frameCallbackPosted = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopFrameLoop() {
        if (frameCallbackPosted) {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            frameCallbackPosted = false
        }
        lastFrameTimeNanos = 0L
    }

    companion object {
        private const val TOP_MARGIN_DP = 8f
        private const val HORIZONTAL_GAP_DP = 24f
    }
}
