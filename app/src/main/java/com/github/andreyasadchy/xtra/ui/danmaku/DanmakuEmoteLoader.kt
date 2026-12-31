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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Loads Danmaku emotes through ThystTV's shared Coil 3 [coil3.ImageLoader] (and offline local
 * emote bytes decoded off the UI thread when replaying downloaded VOD chat), rasterizing each
 * emote once into a compact software [Bitmap] stored in [DanmakuEmoteCache].
 *
 * Works identically across both `full` and `foss` flavors and cancels all in-flight requests
 * cleanly on [cancelAll].
 */
internal class DanmakuEmoteLoader(
    context: Context,
    private val cache: DanmakuEmoteCache,
    private val getLocalEmoteBytes: ((String, Pair<Long, Int>) -> ByteArray?)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val enqueueRequest: ((ImageRequest) -> Disposable)? = null,
) {
    private class InFlightHandle {
        var job: Job? = null
        var disposable: Disposable? = null
        var cancelled: Boolean = false

        fun cancel() {
            cancelled = true
            job?.cancel()
            job = null
            disposable?.dispose()
            disposable = null
        }
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val inFlight = LinkedHashMap<String, InFlightHandle>()
    private val waiters = HashMap<String, () -> Unit>()
    private var released = false

    internal val inFlightCount: Int get() = inFlight.size
    internal val waiterKeyCount: Int get() = waiters.size

    fun getOrLoad(
        ref: DanmakuEmoteRef,
        targetHeightPx: Int,
        onLoaded: () -> Unit,
    ): Bitmap? {
        if (released || targetHeightPx <= 0) return null
        cache.get(ref.key)?.let { return it }

        val localChatUrl = ref.localChatUrl
        val localData = ref.localData
        val hasLocal = localData != null && !localChatUrl.isNullOrBlank() && getLocalEmoteBytes != null
        val remoteUrl = ref.url?.takeIf { it.isNotBlank() }
        if (!hasLocal && remoteUrl == null) return null

        // Deduplicate against already in-flight loads before admitting new keys or reading local files.
        // Coalesce callbacks per emote key so multiple comments sharing an emote trigger one overlay
        // re-rasterization pass instead of fanning out per waiter.
        if (inFlight.containsKey(ref.key)) {
            if (!waiters.containsKey(ref.key)) {
                waiters[ref.key] = onLoaded
            }
            return null
        }
        // Strictly bound both concurrent requests and waiter map keys to MAX_CONCURRENT_LOADS.
        if (inFlight.size >= MAX_CONCURRENT_LOADS) return null

        val handle = InFlightHandle()
        inFlight[ref.key] = handle
        waiters[ref.key] = onLoaded

        if (hasLocal) {
            val localReader = getLocalEmoteBytes
            handle.job = scope.launch(ioDispatcher) {
                val bytes = runCatching {
                    localReader.invoke(localChatUrl, localData)
                }.getOrNull()
                withContext(mainDispatcher) {
                    if (released || handle.cancelled || inFlight[ref.key] !== handle) return@withContext
                    val data: Any? = bytes ?: remoteUrl
                    if (data == null) {
                        inFlight.remove(ref.key)
                        waiters.remove(ref.key)
                        return@withContext
                    }
                    startImageRequest(ref, data, targetHeightPx, handle)
                }
            }
            return null
        }

        startImageRequest(ref, remoteUrl!!, targetHeightPx, handle)
        return cache.get(ref.key)
    }

    private fun startImageRequest(
        ref: DanmakuEmoteRef,
        data: Any,
        targetHeightPx: Int,
        handle: InFlightHandle,
    ) {
        val maxWidthPx = maxEmoteWidthPx(targetHeightPx)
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
                    if (inFlight[ref.key] === handle) inFlight.remove(ref.key)
                    val callback = waiters.remove(ref.key)
                    if (released || handle.cancelled) return@target
                    val bitmap = rasterizeStaticEmote(image.asDrawable(appContext.resources), targetHeightPx, maxWidthPx)
                    if (bitmap != null && cache.put(ref.key, bitmap)) {
                        callback?.invoke()
                    }
                },
                onError = {
                    completedSynchronously = true
                    if (inFlight[ref.key] === handle) inFlight.remove(ref.key)
                    waiters.remove(ref.key)
                },
            )
            .build()

        val disposable = enqueueRequest?.invoke(request) ?: appContext.imageLoader.enqueue(request)
        if (completedSynchronously || disposable.isDisposed || released || handle.cancelled) {
            if (inFlight[ref.key] === handle) {
                inFlight.remove(ref.key)
                waiters.remove(ref.key)
            }
        } else {
            handle.disposable = disposable
        }
    }

    fun cancelAll() {
        for (handle in inFlight.values) {
            handle.cancel()
        }
        inFlight.clear()
        waiters.clear()
    }

    fun release() {
        released = true
        cancelAll()
        scope.cancel()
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
        internal const val MAX_CONCURRENT_LOADS = 48

        fun maxEmoteWidthPx(targetHeightPx: Int): Int =
            (targetHeightPx.coerceAtMost(MAX_EMOTE_HEIGHT_PX) * MAX_EMOTE_ASPECT_RATIO).roundToInt()
    }
}
