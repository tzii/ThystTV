package com.github.andreyasadchy.xtra.ui.multistream

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.http.HttpEngine
import android.os.Build
import android.os.ext.SdkExtensions
import android.util.Log
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C as Media3C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.DefaultHlsDataSourceFactory
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.player.lowlatency.CronetDataSource
import com.github.andreyasadchy.xtra.player.lowlatency.HttpEngineDataSource
import com.github.andreyasadchy.xtra.player.lowlatency.OkHttpDataSource
import com.github.andreyasadchy.xtra.ui.player.PlaybackService
import com.github.andreyasadchy.xtra.ui.player.toReadableQualityName
import com.github.andreyasadchy.xtra.ui.player.toSelectableQualities
import com.github.andreyasadchy.xtra.ui.player.toVideoQuality
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import dagger.Lazy
import okhttp3.Credentials
import okhttp3.OkHttpClient
import org.chromium.net.CronetEngine
import org.json.JSONObject
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.ExecutorService
import kotlin.math.roundToInt

/**
 * Thin player seam so [MultiStreamPlayerPool] lifecycle, swap reuse, audio focus, ducking,
 * becoming-noisy, audio-only variant switching, and TrackSelectionParameters caps can be
 * exhaustively unit-tested without native MediaCodec hardware.
 */
internal interface MultiStreamSlotPlayer {
    var volume: Float
    fun setTextureView(textureView: TextureView?)
    fun clearTextureView(textureView: TextureView?)
    fun applyQualitySelection(capHeightPx: Int, overrideQuality: VideoQuality?)
    fun loadSource(url: String)
    fun seekToLiveEdgeAndPrepare()
    fun stopAndRelease()
}

internal interface MultiStreamAudioFocusController {
    fun requestFocus(listener: AudioManager.OnAudioFocusChangeListener): Boolean
    fun abandonFocus(listener: AudioManager.OnAudioFocusChangeListener)
}

/**
 * Owns up to 4 concurrent Media3 [ExoPlayer] instances for Multi-Stream Split View.
 *
 * Key Android stability guarantees:
 * - Players are keyed by [MultiStreamSlot.runtimeKey] (`channelKey#reloadToken`), so swapping tiles
 *   or shrinking 4->2 transfers the live player and its `TextureView` in place with zero rebuffering.
 * - Single shared [AudioManager] focus request owned by the pool; individual players disable
 *   internal audio focus so concurrent tiles never steal focus from each other.
 * - Transient audio focus loss (`LOSS_TRANSIENT`) and ducking (`LOSS_TRANSIENT_CAN_DUCK`) are
 *   tracked separately from the viewer's mute state and restored cleanly on `AUDIOFOCUS_GAIN`.
 * - Single `ACTION_AUDIO_BECOMING_NOISY` receiver mutes all tiles when headphones unplug (honoring
 *   [C.PLAYER_HANDLE_AUDIO_BECOMING_NOISY], default true).
 * - Audio-only mode switches to the discovered `audio_only` HLS rendition URL when available (saving
 *   both hardware video decoder AND video bandwidth).
 * - Auto (uncapped) clears BOTH max and min video size constraints so streams can adapt down cleanly.
 */
@OptIn(UnstableApi::class)
internal class MultiStreamPlayerPool internal constructor(
    private val context: Context,
    private val callbacks: Callbacks,
    private val playerFactory: (mode: MultiStreamMode, listenerProvider: () -> Player.Listener) -> MultiStreamSlotPlayer,
    private val audioFocusController: MultiStreamAudioFocusController,
    private val shouldRequestAudioFocus: () -> Boolean,
    private val shouldHandleNoisyAudio: () -> Boolean,
    private val masterVolumeProvider: () -> Float,
    private val registerNoisyReceiver: (BroadcastReceiver) -> Unit,
    private val unregisterNoisyReceiver: (BroadcastReceiver) -> Unit,
) {
    constructor(
        context: Context,
        httpEngine: Lazy<HttpEngine>?,
        cronetEngine: Lazy<CronetEngine>?,
        cronetExecutor: ExecutorService,
        okHttpClient: OkHttpClient,
        callbacks: Callbacks,
    ) : this(
        context = context,
        callbacks = callbacks,
        playerFactory = { mode, listenerProvider ->
            ExoSlotPlayer(
                context = context,
                mode = mode,
                httpEngine = httpEngine,
                cronetEngine = cronetEngine,
                cronetExecutor = cronetExecutor,
                okHttpClient = okHttpClient,
                listener = listenerProvider(),
            )
        },
        audioFocusController = PlatformAudioFocusController(
            context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        ),
        // Match PlaybackService.kt:193 default (false).
        shouldRequestAudioFocus = { context.prefs().getBoolean(C.PLAYER_AUDIO_FOCUS, false) },
        shouldHandleNoisyAudio = { context.prefs().getBoolean(C.PLAYER_HANDLE_AUDIO_BECOMING_NOISY, true) },
        masterVolumeProvider = {
            val saved = context.prefs().getInt(C.PLAYER_VOLUME, 100).coerceIn(0, 100)
            // When user explicitly unmutes in Multi-Stream after single-player mute (0), use audible 1.0f.
            if (saved > 0) saved / 100f else 1f
        },
        registerNoisyReceiver = { receiver ->
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        },
        unregisterNoisyReceiver = { receiver ->
            try {
                context.unregisterReceiver(receiver)
            } catch (_: Exception) {
            }
        },
    )

    interface Callbacks {
        fun onPlaybackStateChanged(slotIndex: Int, state: SlotPlaybackState)
        fun onQualitiesAvailable(slotIndex: Int, qualities: List<VideoQuality>)
        fun onEffectiveQualityChanged(slotIndex: Int, label: String?)
        fun onVideoSizeChanged(slotIndex: Int, aspectRatio: Float)
        fun onSlotError(slotIndex: Int, errorKind: SlotErrorKind, detail: String?)
        fun onPermanentAudioFocusLost()
        fun onAudioBecomingNoisy()
    }

    private data class SlotRuntime(
        val runtimeKey: String,
        val player: MultiStreamSlotPlayer,
        var currentSlotIndex: Int,
        var loadedMediaUrl: String,
        var isDirectAudioRendition: Boolean,
        var appliedCapHeightPx: Int,
        var appliedExactQuality: VideoQuality?,
        var boundTextureView: TextureView? = null,
        var behindLiveRetries: Int = 0,
    )

    private val runtimesByKey = LinkedHashMap<String, SlotRuntime>(MultiStreamMode.FOUR.maxSlots)
    private var lastSyncedState: MultiStreamUiState? = null
    private var activePool = false
    private var hasAudioFocus = false
    private var transientFocusSuppressed = false
    private var transientDucked = false
    private var noisyReceiverRegistered = false

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && shouldHandleNoisyAudio()) {
                callbacks.onAudioBecomingNoisy()
            }
        }
    }

    internal val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                abandonAudioFocus()
                transientFocusSuppressed = true
                transientDucked = false
                applyHardwareVolumes()
                callbacks.onPermanentAudioFocusLost()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                // Keep the focus request alive so the system sends AUDIOFOCUS_GAIN when the interruption ends.
                transientFocusSuppressed = true
                transientDucked = false
                applyHardwareVolumes()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                transientDucked = true
                applyHardwareVolumes()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                transientFocusSuppressed = false
                transientDucked = false
                applyHardwareVolumes()
            }
        }
    }

    fun start() {
        activePool = true
        if (!noisyReceiverRegistered) {
            runCatching {
                registerNoisyReceiver(noisyReceiver)
                noisyReceiverRegistered = true
            }
        }
    }

    /**
     * Reconciles all live players with [state] and attached [TextureView]s.
     *
     * Existing players are matched by [MultiStreamSlot.runtimeKey], so swaps and 4->2 shrinks keep
     * playing smoothly without tearing down decoders or rebuffering.
     */
    fun sync(
        state: MultiStreamUiState,
        textureViews: (Int) -> TextureView?,
    ) {
        lastSyncedState = state
        if (!activePool) return
        val visibleCount = state.mode.maxSlots
        val desiredKeys = HashSet<String>(visibleCount)

        // Pass 1: Identify desired keys and release any runtimes no longer needed FIRST to free codecs.
        for (slotIndex in 0 until visibleCount) {
            val slot = state.slots.getOrNull(slotIndex) ?: continue
            val key = slot.runtimeKey ?: continue
            if (slot.isPopulated &&
                slot.playbackState != SlotPlaybackState.ERROR &&
                !slot.resolvedPlaylistUrl.isNullOrBlank()
            ) {
                desiredKeys.add(key)
            }
        }
        val toRelease = runtimesByKey.keys.filter { it !in desiredKeys }
        for (staleKey in toRelease) {
            releaseRuntimeByKey(staleKey)
        }

        // Pass 2: Detach TextureViews from any runtime that moved to a different TextureView so two
        // players never hold the same TextureView simultaneously during a swap.
        for (slotIndex in 0 until visibleCount) {
            val slot = state.slots.getOrNull(slotIndex) ?: continue
            val key = slot.runtimeKey ?: continue
            val rt = runtimesByKey[key] ?: continue
            val targetView = textureViews(slotIndex)
            if (rt.boundTextureView !== targetView && rt.boundTextureView != null) {
                rt.player.clearTextureView(rt.boundTextureView)
                rt.boundTextureView = null
            }
        }

        // Pass 3: Create missing runtimes and reconcile slot index, TextureView, source URL, and quality cap.
        for (slotIndex in 0 until visibleCount) {
            val slot = state.slots.getOrNull(slotIndex) ?: continue
            val key = slot.runtimeKey ?: continue
            if (key !in desiredKeys) continue
            val masterUrl = slot.resolvedPlaylistUrl ?: continue

            val effectiveCap = MultiStreamQualityPolicy.effectiveCapHeightPx(
                slot = slot,
                mode = state.mode,
                layoutStyle = state.layoutStyle,
                isPrimaryLarge = state.isSlotPrimaryLarge(slotIndex),
                isActiveAudio = slotIndex == state.activeAudioSlotIndex,
            )

            // For audio-only mode, switch to the discovered audio_only HLS rendition URL so the tile
            // saves video bandwidth in addition to freeing the hardware video decoder.
            val targetMediaUrl = if (effectiveCap == MultiStreamQualityPolicy.CAP_AUDIO_ONLY) {
                MultiStreamQualityPolicy.pickBestMatchingQuality(
                    slot.availableQualities,
                    MultiStreamQualityPolicy.CAP_AUDIO_ONLY,
                )?.url?.takeIf { it.isNotBlank() } ?: masterUrl
            } else {
                masterUrl
            }
            val isDirectAudioRendition = effectiveCap == MultiStreamQualityPolicy.CAP_AUDIO_ONLY &&
                targetMediaUrl != masterUrl

            val targetTexture = if (effectiveCap == MultiStreamQualityPolicy.CAP_AUDIO_ONLY) {
                null
            } else {
                textureViews(slotIndex)
            }

            val existing = runtimesByKey[key]
            if (existing == null) {
                createAndStartRuntime(
                    runtimeKey = key,
                    slotIndex = slotIndex,
                    mode = state.mode,
                    mediaUrl = targetMediaUrl,
                    isDirectAudioRendition = isDirectAudioRendition,
                    capHeightPx = effectiveCap,
                    overrideQuality = slot.userOverrideQuality,
                    textureView = targetTexture,
                )
            } else {
                existing.currentSlotIndex = slotIndex
                if (existing.boundTextureView !== targetTexture) {
                    existing.boundTextureView?.let { existing.player.clearTextureView(it) }
                    existing.boundTextureView = targetTexture
                    if (targetTexture != null) {
                        existing.player.setTextureView(targetTexture)
                    }
                }
                if (existing.loadedMediaUrl != targetMediaUrl) {
                    existing.loadedMediaUrl = targetMediaUrl
                    existing.isDirectAudioRendition = isDirectAudioRendition
                    existing.player.applyQualitySelection(effectiveCap, slot.userOverrideQuality)
                    existing.appliedCapHeightPx = effectiveCap
                    existing.appliedExactQuality = slot.userOverrideQuality
                    existing.player.loadSource(targetMediaUrl)
                } else if (existing.appliedCapHeightPx != effectiveCap || existing.appliedExactQuality != slot.userOverrideQuality) {
                    existing.isDirectAudioRendition = isDirectAudioRendition
                    existing.player.applyQualitySelection(effectiveCap, slot.userOverrideQuality)
                    existing.appliedCapHeightPx = effectiveCap
                    existing.appliedExactQuality = slot.userOverrideQuality
                }
            }
        }

        // Pass 4: Enforce strict single-active-audio hardware volume and focus ownership.
        val userWantsAudio = (0 until visibleCount).any { state.isSlotAudible(it) }
        if (userWantsAudio) {
            if (!transientFocusSuppressed) {
                requestAudioFocusIfNeeded()
            }
        } else {
            transientFocusSuppressed = false
            transientDucked = false
            abandonAudioFocus()
        }
        applyHardwareVolumes()
    }

    fun releaseAll() {
        activePool = false
        if (noisyReceiverRegistered) {
            noisyReceiverRegistered = false
            unregisterNoisyReceiver(noisyReceiver)
        }
        val keys = runtimesByKey.keys.toList()
        for (key in keys) {
            releaseRuntimeByKey(key)
        }
        transientFocusSuppressed = false
        transientDucked = false
        abandonAudioFocus()
    }

    internal fun activeRuntimeCount(): Int = runtimesByKey.size

    private fun applyHardwareVolumes() {
        val state = lastSyncedState
        val baseVolume = masterVolumeProvider()
        for (rt in runtimesByKey.values) {
            val isUserAudible = state != null && state.isSlotAudible(rt.currentSlotIndex)
            val vol = when {
                !isUserAudible -> 0f
                transientFocusSuppressed -> 0f
                transientDucked -> baseVolume * 0.25f
                else -> baseVolume
            }
            rt.player.volume = vol
        }
    }

    private fun createAndStartRuntime(
        runtimeKey: String,
        slotIndex: Int,
        mode: MultiStreamMode,
        mediaUrl: String,
        isDirectAudioRendition: Boolean,
        capHeightPx: Int,
        overrideQuality: VideoQuality?,
        textureView: TextureView?,
    ) {
        lateinit var runtimeRef: SlotRuntime
        val player = playerFactory(mode) {
            object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    val idx = runtimeRef.currentSlotIndex
                    when (playbackState) {
                        Player.STATE_BUFFERING -> callbacks.onPlaybackStateChanged(idx, SlotPlaybackState.BUFFERING)
                        Player.STATE_READY -> {
                            runtimeRef.behindLiveRetries = 0
                            callbacks.onPlaybackStateChanged(idx, SlotPlaybackState.PLAYING)
                        }
                        Player.STATE_ENDED -> callbacks.onSlotError(idx, SlotErrorKind.OFFLINE, null)
                        Player.STATE_IDLE -> Unit
                    }
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (videoSize != VideoSize.UNKNOWN && videoSize.width > 0 && videoSize.height > 0) {
                        val ratio = (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height
                        if (ratio.isFinite() && ratio > 0f) {
                            callbacks.onVideoSizeChanged(runtimeRef.currentSlotIndex, ratio)
                        }
                    }
                }

                override fun onTracksChanged(tracks: Tracks) {
                    val idx = runtimeRef.currentSlotIndex
                    val activeVideo = tracks.groups
                        .firstOrNull { it.type == Media3C.TRACK_TYPE_VIDEO && it.isSelected }
                    val label = if (activeVideo != null) {
                        val selectedIndex = (0 until activeVideo.length).firstOrNull { activeVideo.isTrackSelected(it) }
                        val format = selectedIndex?.let { activeVideo.getTrackFormat(it) }
                        format?.let { f ->
                            val height = f.height
                            if (height > 0) {
                                val fps = f.frameRate.takeIf { it > 0f }?.roundToInt()
                                if (fps != null && fps > 35) "${height}p$fps" else "${height}p"
                            } else null
                        }
                    } else if (runtimeRef.appliedCapHeightPx == MultiStreamQualityPolicy.CAP_AUDIO_ONLY) {
                        MultiStreamQualityPolicy.localizedCapBadge(context, MultiStreamQualityPolicy.CAP_AUDIO_ONLY)
                    } else null
                    if (label != null) {
                        callbacks.onEffectiveQualityChanged(idx, label)
                    }
                }

                override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                    if (runtimeRef.isDirectAudioRendition) return
                    val exo = (runtimeRef.player as? ExoSlotPlayer)?.exoPlayer ?: return
                    val manifest = exo.currentManifest as? HlsManifest ?: return
                    val playlist = manifest.multivariantPlaylist
                    if (playlist.variants.isEmpty()) return
                    val qualities = playlist.variants.mapIndexedNotNull { index, variant ->
                        val videoName = playlist.videos.find { it.groupId == variant.videoGroupId }?.name
                        val name = variant.format.toReadableQualityName(videoName, variant.url.toString(), index.toString())
                        variant.format.toVideoQuality(name, variant.url.toString())
                    }.toSelectableQualities(includeChatOnly = false)
                    if (qualities.isNotEmpty()) {
                        callbacks.onQualitiesAvailable(runtimeRef.currentSlotIndex, qualities)
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    val idx = runtimeRef.currentSlotIndex
                    Log.w(TAG, "Multi-stream slot $idx playback error (${error.errorCodeName})", error)
                    if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
                        runtimeRef.behindLiveRetries < MAX_BEHIND_LIVE_RETRIES
                    ) {
                        runtimeRef.behindLiveRetries++
                        runtimeRef.player.seekToLiveEdgeAndPrepare()
                        return
                    }
                    val kind = MultiStreamQualityPolicy.classifyPlaybackError(error)
                    if (kind == SlotErrorKind.DECODER_INIT_FAILED) {
                        // Immediately release this tile's codec slot without disturbing sibling tiles.
                        releaseRuntimeByKey(runtimeKey)
                    }
                    callbacks.onSlotError(idx, kind, error.errorCodeName)
                }
            }
        }

        runtimeRef = SlotRuntime(
            runtimeKey = runtimeKey,
            player = player,
            currentSlotIndex = slotIndex,
            loadedMediaUrl = mediaUrl,
            isDirectAudioRendition = isDirectAudioRendition,
            appliedCapHeightPx = capHeightPx,
            appliedExactQuality = overrideQuality,
            boundTextureView = textureView,
        )
        runtimesByKey[runtimeKey] = runtimeRef

        player.volume = 0f
        player.applyQualitySelection(capHeightPx, overrideQuality)
        if (textureView != null) {
            player.setTextureView(textureView)
        }
        player.loadSource(mediaUrl)
    }

    private fun releaseRuntimeByKey(runtimeKey: String) {
        val rt = runtimesByKey.remove(runtimeKey) ?: return
        try {
            rt.boundTextureView?.let { rt.player.clearTextureView(it) }
            rt.player.stopAndRelease()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing player for key $runtimeKey", e)
        }
    }

    private fun requestAudioFocusIfNeeded() {
        if (hasAudioFocus) return
        if (!shouldRequestAudioFocus()) return
        hasAudioFocus = audioFocusController.requestFocus(audioFocusListener)
    }

    private fun abandonAudioFocus() {
        if (!hasAudioFocus && !transientFocusSuppressed) return
        audioFocusController.abandonFocus(audioFocusListener)
        hasAudioFocus = false
    }

    private class PlatformAudioFocusController(
        private val audioManager: AudioManager,
    ) : MultiStreamAudioFocusController {
        private var audioFocusRequest: AudioFocusRequest? = null

        override fun requestFocus(listener: AudioManager.OnAudioFocusChangeListener): Boolean {
            val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        PlatformAudioAttributes.Builder()
                            .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                            .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MOVIE)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(listener)
                    .build()
                    .also { audioFocusRequest = it }
                audioManager.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    listener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN,
                )
            }
            return granted == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        override fun abandonFocus(listener: AudioManager.OnAudioFocusChangeListener) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(listener)
            }
        }
    }

    @OptIn(UnstableApi::class)
    private class ExoSlotPlayer(
        private val context: Context,
        mode: MultiStreamMode,
        private val httpEngine: Lazy<HttpEngine>?,
        private val cronetEngine: Lazy<CronetEngine>?,
        private val cronetExecutor: ExecutorService,
        private val okHttpClient: OkHttpClient,
        private val listener: Player.Listener,
    ) : MultiStreamSlotPlayer {

        val exoPlayer: ExoPlayer = run {
            val renderersFactory = DefaultRenderersFactory(context)
                .setEnableDecoderFallback(true)
            val loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(4_000, 10_000, 1_500, 2_000)
                .setTargetBufferBytes(MultiStreamQualityPolicy.targetBufferBytesPerPlayer(mode))
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()
            ExoPlayer.Builder(context, renderersFactory)
                .setLoadControl(loadControl)
                .setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus = */ false)
                .setHandleAudioBecomingNoisy(false)
                .build()
                .also { it.addListener(listener) }
        }

        override var volume: Float
            get() = exoPlayer.volume
            set(value) {
                exoPlayer.volume = value
            }

        override fun setTextureView(textureView: TextureView?) {
            exoPlayer.setVideoTextureView(textureView)
        }

        override fun clearTextureView(textureView: TextureView?) {
            exoPlayer.clearVideoTextureView(textureView)
        }

        override fun applyQualitySelection(capHeightPx: Int, overrideQuality: VideoQuality?) {
            exoPlayer.trackSelectionParameters = buildTrackSelectionParameters(
                current = exoPlayer.trackSelectionParameters,
                capHeightPx = capHeightPx,
                overrideQuality = overrideQuality,
            )
        }

        override fun loadSource(url: String) {
            exoPlayer.setMediaSource(buildHlsMediaSource(url))
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
        }

        override fun seekToLiveEdgeAndPrepare() {
            exoPlayer.seekToDefaultPosition()
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
        }

        override fun stopAndRelease() {
            exoPlayer.removeListener(listener)
            exoPlayer.stop()
            exoPlayer.release()
        }

        private fun buildHlsMediaSource(url: String): HlsMediaSource {
            val prefs = context.prefs()
            val proxyHost = prefs.getString(C.PROXY_HOST, null)
            val proxyPort = prefs.getString(C.PROXY_PORT, null)?.toIntOrNull()
            val proxyUser = prefs.getString(C.PROXY_USER, null)
            val proxyPassword = prefs.getString(C.PROXY_PASSWORD, null)

            val multivariantProxyClient = if (
                prefs.getBoolean(C.PROXY_MULTIVARIANT_PLAYLIST, false) &&
                !proxyHost.isNullOrBlank() &&
                proxyPort != null
            ) {
                buildProxyClient(PlaybackService.MULTIVARIANT_PLAYLIST_REGEX, proxyHost, proxyPort, proxyUser, proxyPassword)
            } else null

            val networkLibrary = prefs.getString(C.NETWORK_LIBRARY, "OkHttp")
            val httpFactory = when {
                networkLibrary == "HttpEngine" &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 7 &&
                    httpEngine != null -> {
                    HttpEngineDataSource.Factory(httpEngine.get(), cronetExecutor, multivariantProxyClient, null) { false }
                }
                networkLibrary == "Cronet" && cronetEngine != null -> {
                    CronetDataSource.Factory(cronetEngine.get(), cronetExecutor, multivariantProxyClient, null) { false }
                }
                else -> {
                    OkHttpDataSource.Factory(multivariantProxyClient ?: okHttpClient, null) { false }
                }
            }

            prefs.getString(C.PLAYER_STREAM_HEADERS, null)?.let { raw ->
                runCatching {
                    val json = JSONObject(raw)
                    hashMapOf<String, String>().apply {
                        json.keys().forEach { key -> put(key, json.optString(key)) }
                    }
                }.getOrNull()?.let { httpFactory.setDefaultRequestProperties(it) }
            }

            val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)
            val liveConfig = MediaItem.LiveConfiguration.Builder().apply {
                prefs.getString(C.PLAYER_LIVE_MIN_SPEED, "")?.toFloatOrNull()?.let { setMinPlaybackSpeed(it) }
                prefs.getString(C.PLAYER_LIVE_MAX_SPEED, "")?.toFloatOrNull()?.let { setMaxPlaybackSpeed(it) }
                prefs.getString(C.PLAYER_LIVE_TARGET_OFFSET, "2000")?.toLongOrNull()?.let { setTargetOffsetMs(it) }
            }.build()

            val mediaItem = MediaItem.Builder()
                .setUri(url.toUri())
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                .setLiveConfiguration(liveConfig)
                .build()

            return HlsMediaSource.Factory(DefaultHlsDataSourceFactory(dataSourceFactory))
                .setPlaylistParserFactory(PlaybackService.CustomHlsPlaylistParserFactory())
                .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(4))
                .createMediaSource(mediaItem)
        }

        private fun buildProxyClient(
            hostRegex: String,
            proxyHost: String,
            proxyPort: Int,
            proxyUser: String?,
            proxyPassword: String?,
        ): OkHttpClient {
            val pattern = Regex(hostRegex)
            return okHttpClient.newBuilder().apply {
                proxySelector(object : ProxySelector() {
                    override fun select(u: URI): List<Proxy> {
                        val host = u.host.orEmpty()
                        return if (pattern.matches(host)) {
                            listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxyHost, proxyPort)), Proxy.NO_PROXY)
                        } else {
                            listOf(Proxy.NO_PROXY)
                        }
                    }

                    override fun connectFailed(u: URI, sa: SocketAddress, e: IOException) = Unit
                })
                if (!proxyUser.isNullOrBlank() && !proxyPassword.isNullOrBlank()) {
                    proxyAuthenticator { _, response ->
                        response.request.newBuilder()
                            .header("Proxy-Authorization", Credentials.basic(proxyUser, proxyPassword))
                            .build()
                    }
                }
            }.build()
        }
    }

    internal companion object {
        const val TAG = "MultiStreamPool"
        const val MAX_BEHIND_LIVE_RETRIES = 2

        /**
         * Pure helper for [androidx.media3.common.TrackSelectionParameters] updates so tests can
         * assert exact->Auto clears BOTH max and min video size constraints.
         */
        fun buildTrackSelectionParameters(
            current: androidx.media3.common.TrackSelectionParameters,
            capHeightPx: Int,
            overrideQuality: VideoQuality?,
        ): androidx.media3.common.TrackSelectionParameters {
            val builder = current.buildUpon()
            if (capHeightPx == MultiStreamQualityPolicy.CAP_AUDIO_ONLY) {
                builder.setTrackTypeDisabled(Media3C.TRACK_TYPE_VIDEO, true)
            } else {
                builder.setTrackTypeDisabled(Media3C.TRACK_TYPE_VIDEO, false)
                if (capHeightPx == MultiStreamQualityPolicy.CAP_UNCAPPED) {
                    builder.clearVideoSizeConstraints()
                    builder.setMinVideoSize(0, 0)
                    builder.setMaxVideoFrameRate(Int.MAX_VALUE)
                    builder.setMinVideoFrameRate(0)
                } else {
                    val exactRes = overrideQuality?.resolution?.takeIf { it > 0 && it == capHeightPx }
                    if (exactRes != null) {
                        builder.setMinVideoSize(0, (exactRes - 16).coerceAtLeast(0))
                        builder.setMaxVideoSize(Int.MAX_VALUE, exactRes + 16)
                        val targetFps = overrideQuality.frameRate?.roundToInt()?.takeIf { it > 0 }
                        builder.setMaxVideoFrameRate(targetFps?.plus(5) ?: Int.MAX_VALUE)
                    } else {
                        builder.setMinVideoSize(0, 0)
                        builder.setMaxVideoSize(Int.MAX_VALUE, capHeightPx)
                        builder.setMaxVideoFrameRate(MultiStreamQualityPolicy.maxFrameRateForCap(capHeightPx))
                    }
                }
            }
            return builder.build()
        }
    }
}
