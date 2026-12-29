package com.github.andreyasadchy.xtra.ui.danmaku

import android.graphics.Bitmap
import android.util.LruCache

/**
 * Byte-bounded LRU cache for decoded static Danmaku emotes.
 *
 * Uses Android's [LruCache] sized in bytes so memory consumption stays strictly under
 * [maxBytes] regardless of how many unique emotes appear in an active channel.
 * Evicted bitmaps are left for GC instead of calling recycle() to prevent races with
 * in-flight Canvas draws across API 23-36.
 */
internal class DanmakuEmoteCache(
    val maxBytes: Int = DEFAULT_MAX_BYTES,
) {
    init {
        require(maxBytes > 0) { "maxBytes must be positive: $maxBytes" }
    }

    private val cache = object : LruCache<String, Bitmap>(maxBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            value.allocationByteCount.coerceAtLeast(1)
    }

    val currentBytes: Int get() = cache.size()
    val entryCount: Int get() = cache.snapshot().size

    fun get(key: String): Bitmap? = cache.get(key)

    fun put(key: String, bitmap: Bitmap): Boolean {
        val bytes = bitmap.allocationByteCount
        if (bytes <= 0 || bytes > maxBytes) return false
        cache.put(key, bitmap)
        return true
    }

    fun clear() {
        cache.evictAll()
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 4 * 1024 * 1024 // 4 MB
    }
}

/**
 * Tracks total memory held by currently active pre-rendered Danmaku comment bitmaps.
 *
 * Guarantees that active comment bitmaps never exceed [maxBytes]; if the budget is
 * temporarily exhausted, callers fall back to direct Canvas drawing without OOM risk.
 */
internal class DanmakuCommentBitmapBudget(
    val maxBytes: Int = DEFAULT_MAX_BYTES,
) {
    init {
        require(maxBytes > 0) { "maxBytes must be positive: $maxBytes" }
    }

    var usedBytes: Int = 0
        private set

    fun tryAcquire(bytes: Int): Boolean {
        if (bytes <= 0) return false
        if (usedBytes + bytes > maxBytes) return false
        usedBytes += bytes
        return true
    }

    fun release(bytes: Int) {
        if (bytes <= 0) return
        usedBytes = (usedBytes - bytes).coerceAtLeast(0)
    }

    fun reset() {
        usedBytes = 0
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 8 * 1024 * 1024 // 8 MB
    }
}
