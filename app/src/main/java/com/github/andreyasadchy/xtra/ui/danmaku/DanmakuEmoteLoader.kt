package com.github.andreyasadchy.xtra.ui.danmaku

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.core.graphics.createBitmap
import coil3.asDrawable
import coil3.imageLoader
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Scale
import com.github.andreyasadchy.xtra.BuildConfig
import kotlin.math.roundToInt

/**
 * Loads Danmaku emotes through ThystTV's shared Coil 3 [coil3.ImageLoader] (and offline local
 * emote bytes when replaying downloaded VOD chat), rasterizing each emote once into a compact
 * software [Bitmap] stored in [DanmakuEmoteCache].
 *
 * Works identically across both `full` and `foss` flavors and cancels all in-flight requests
 * cleanly on [cancelAll].
 */
internal class DanmakuEmoteLoader(
    context: Context,
    private val cache: DanmakuEmoteCache,
    private val getLocalEmoteBytes: ((String, Pair<Long, Int>) -> ByteArray?)? = null,
) {
    private val appContext = context.applicationContext
    private val inFlight = LinkedHashMap<String, Disposable>()
    private val waiters = HashMap<String, MutableList<() -> Unit>>()
    private var released = false

    fun getOrLoad(
        ref: DanmakuEmoteRef,
        targetHeightPx: Int,
        onLoaded: () -> Unit,
    ): Bitmap? {
        if (released || targetHeightPx <= 0) return null
        cache.get(ref.key)?.let { return it }

        val data: Any = when {
            ref.localData != null && !ref.localChatUrl.isNullOrBlank() && getLocalEmoteBytes != null -> {
                getLocalEmoteBytes.invoke(ref.localChatUrl, ref.localData) ?: ref.url ?: return null
            }
            !ref.url.isNullOrBlank() -> ref.url
            else -> return null
        }

        val list = waiters.getOrPut(ref.key) { mutableListOf() }
        if (list.size < MAX_WAITERS_PER_KEY) {
            list.add(onLoaded)
        }
        if (inFlight.containsKey(ref.key)) return null
        if (inFlight.size >= MAX_CONCURRENT_LOADS) return null

        val maxWidthPx = (targetHeightPx * MAX_EMOTE_ASPECT_RATIO).roundToInt().coerceAtLeast(targetHeightPx)
        var completedSynchronously = false
        val request = ImageRequest.Builder(appContext)
            .data(data)
            .allowHardware(false)
            .size(maxWidthPx, targetHeightPx)
            .scale(Scale.FIT)
            .apply {
                if (ref.isThirdParty && data is String) {
                    httpHeaders(
                        NetworkHeaders.Builder()
                            .add("User-Agent", "ThystTV/${BuildConfig.VERSION_NAME}")
                            .build(),
                    )
                }
            }
            .target(
                onSuccess = { image ->
                    completedSynchronously = true
                    inFlight.remove(ref.key)
                    val callbacks = waiters.remove(ref.key)
                    if (released) return@target
                    val bitmap = rasterizeStaticEmote(image.asDrawable(appContext.resources), targetHeightPx, maxWidthPx)
                    if (bitmap != null && cache.put(ref.key, bitmap)) {
                        callbacks?.forEach { it.invoke() }
                    }
                },
                onError = {
                    completedSynchronously = true
                    inFlight.remove(ref.key)
                    waiters.remove(ref.key)
                },
            )
            .build()

        val disposable = appContext.imageLoader.enqueue(request)
        if (!completedSynchronously && !disposable.isDisposed && !released) {
            inFlight[ref.key] = disposable
        }
        return cache.get(ref.key)
    }

    fun cancelAll() {
        for (disposable in inFlight.values) {
            disposable.dispose()
        }
        inFlight.clear()
        waiters.clear()
    }

    fun release() {
        released = true
        cancelAll()
        cache.clear()
    }

    private fun rasterizeStaticEmote(
        drawable: android.graphics.drawable.Drawable,
        targetHeightPx: Int,
        maxWidthPx: Int,
    ): Bitmap? {
        val intrinsicW = drawable.intrinsicWidth
        val intrinsicH = drawable.intrinsicHeight
        val ratio = if (intrinsicW > 0 && intrinsicH > 0) {
            (intrinsicW.toFloat() / intrinsicH.toFloat()).coerceIn(0.4f, MAX_EMOTE_ASPECT_RATIO)
        } else {
            1f
        }
        val height = targetHeightPx.coerceIn(1, MAX_EMOTE_HEIGHT_PX)
        val width = (height * ratio).roundToInt().coerceIn(1, maxWidthPx.coerceAtLeast(1))
        return try {
            val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, width, height)
            drawable.draw(canvas)
            bitmap
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    companion object {
        private const val MAX_EMOTE_ASPECT_RATIO = 4.0f
        private const val MAX_EMOTE_HEIGHT_PX = 160
        private const val MAX_CONCURRENT_LOADS = 48
        private const val MAX_WAITERS_PER_KEY = 16
    }
}
