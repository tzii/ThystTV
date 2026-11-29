package com.github.andreyasadchy.xtra.ui.player

import androidx.annotation.OptIn
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.cast.MediaItemConverter
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.cast.MediaQueueItem
import org.json.JSONObject

/** Keeps the local identity in contentId/customData while the receiver loads [CastReceiverUri]. */
@OptIn(UnstableApi::class)
internal class CastReceiverMediaItemConverter(
    private val delegate: MediaItemConverter = DefaultMediaItemConverter(),
) : MediaItemConverter {
    override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
        val queueItem = delegate.toMediaQueueItem(mediaItem)
        val receiver = mediaItem.localConfiguration?.tag as? CastReceiverUri ?: return queueItem
        // MediaInfo.Writer is @KeepForSdk, but it ships in the APK with play-services-cast;
        // CastReceiverMediaItemConverterTest catches a removal when that library is upgraded.
        queueItem.media?.writer?.setContentUrl(receiver.uri.toString())
        receiver.loadRequest?.let { request ->
            val media = queueItem.media
            media?.writer?.setCustomData(JSONObject(media.customData?.toString() ?: "{}").put(CAST_LOAD_REQUEST, request))
        }
        return queueItem
    }

    override fun toMediaItem(mediaQueueItem: MediaQueueItem): MediaItem = delegate.toMediaItem(mediaQueueItem)
}
