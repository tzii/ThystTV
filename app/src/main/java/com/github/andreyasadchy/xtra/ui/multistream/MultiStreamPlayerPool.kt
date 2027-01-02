package com.github.andreyasadchy.xtra.ui.multistream

import android.content.Context
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.http.HttpEngine
import android.os.Build
import android.os.ext.SdkExtensions
import android.util.Log
import android.view.TextureView
import androidx.annotation.OptIn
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
 * Owns up to 4 concurrent Media3 [ExoPlayer] instances for Multi-Stream Split View.
 *
 * Key Android stability guarantees:
 * - Single shared [AudioManager] focus request owned by the pool; individual players disable
 *   internal audio focus so concurrent tiles never steal focus from each other.
 * - Strict single-active-audio volume enforcement across all slots on every sync.
 * - Decoder fallback enabled (`setEnableDecoderFallback(true)`) + memory-bounded `DefaultLoadControl`.
 * - Smart quality height & frame-rate caps applied in-place via `TrackSelectionParameters`.
 * - Per-slot error isolation: a `MediaCodec` failure releases only that slot's player without
 *   affecting sibling tiles.
 * - Clean full release of players, surfaces, listeners, and audio focus on stop/destroy.
 */
@OptIn(UnstableApi::class)
internal class MultiStreamPlayerPool(
    private val context: Context,
    private val httpEngine: Lazy<HttpEngine>?,
    private val cronetEngine: Lazy<CronetEngine>?,
    private val cronetExecutor: ExecutorService,
    private val okHttpClient: OkHttpClient,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun onPlaybackStateChanged(slotIndex: Int, state: SlotPlaybackState)
        fun onQualitiesAvailable(slotIndex: Int, qualities: List<VideoQuality>)
        fun onEffectiveQualityChanged(slotIndex: Int, label: String?)
        fun onVideoSizeChanged(slotIndex: Int, aspectRatio: Float)
        fun onSlotError(slotIndex: Int, errorKind: SlotErrorKind, detail: String?)
        fun onAudioFocusLost()
    }

    private data class SlotRuntime(
        val player: ExoPlayer,
        val listener: Player.Listener,
        var sourceUrl: String,
        var reloadToken: Long,
        var appliedCapHeightPx: Int,
        var appliedExactQuality: VideoQuality?,
        var boundTextureView: TextureView? = null,
    )

    private val runtimes = arrayOfNulls<SlotRuntime>(MultiStreamMode.FOUR.maxSlots)
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var activePool = false

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            -> {
                hasAudioFocus = false
                callbacks.onAudioFocusLost()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                runtimes.forEach { rt ->
                    if (rt != null && rt.player.volume > 0f) {
                        rt.player.volume = (masterVolume() * 0.25f)
                    }
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
            }
        }
    }

    fun start() {
        activePool = true
    }

    /**
     * Reconciles all 4 player slots with the latest [MultiStreamUiState] and attached [TextureView]s.
     */
    fun sync(
        state: MultiStreamUiState,
        textureViews: (Int) -> TextureView?,
    ) {
        if (!activePool) return
        val visibleCount = state.mode.maxSlots
        var anyAudible = false

        for (slotIndex in 0 until MultiStreamMode.FOUR.maxSlots) {
            val slot = state.slots.getOrNull(slotIndex)
            if (slotIndex >= visibleCount || slot == null || slot.isEmpty || slot.playbackState == SlotPlaybackState.ERROR) {
                releaseSlot(slotIndex)
                continue
            }

            val url = slot.resolvedPlaylistUrl
            if (url.isNullOrBlank()) {
                // Still resolving playlist URL; ensure no stale previous stream keeps playing.
                releaseSlot(slotIndex)
                continue
            }

            val effectiveCap = MultiStreamQualityPolicy.effectiveCapHeightPx(
                slot = slot,
                mode = state.mode,
                layoutStyle = state.layoutStyle,
                isPrimaryLarge = state.isSlotPrimaryLarge(slotIndex),
                isActiveAudio = slotIndex == state.activeAudioSlotIndex,
            )

            val existing = runtimes[slotIndex]
            val needsFreshSource = existing == null ||
                existing.sourceUrl != url ||
                existing.reloadToken != slot.reloadToken

            val runtime = if (needsFreshSource) {
                releaseSlot(slotIndex)
                createAndStartSlot(
                    slotIndex = slotIndex,
                    mode = state.mode,
                    url = url,
                    reloadToken = slot.reloadToken,
                    capHeightPx = effectiveCap,
                    overrideQuality = slot.userOverrideQuality,
                    textureView = textureViews(slotIndex),
                )
            } else {
                existing.also { rt ->
                    val targetTexture = textureViews(slotIndex)
                    if (rt.boundTextureView !== targetTexture) {
                        rt.boundTextureView?.let { oldView -> rt.player.clearVideoTextureView(oldView) }
                        rt.boundTextureView = targetTexture
                        if (targetTexture != null && effectiveCap != MultiStreamQualityPolicy.CAP_AUDIO_ONLY) {
                            rt.player.setVideoTextureView(targetTexture)
                        }
                    }
                    if (rt.appliedCapHeightPx != effectiveCap || rt.appliedExactQuality != slot.userOverrideQuality) {
                        applyTrackSelection(rt.player, effectiveCap, slot.userOverrideQuality)
                        rt.appliedCapHeightPx = effectiveCap
                        rt.appliedExactQuality = slot.userOverrideQuality
                        if (effectiveCap == MultiStreamQualityPolicy.CAP_AUDIO_ONLY) {
                            rt.boundTextureView?.let { rt.player.clearVideoTextureView(it) }
                        } else {
                            rt.boundTextureView?.let { rt.player.setVideoTextureView(it) }
                        }
                    }
                }
            }

            val audible = state.isSlotAudible(slotIndex)
            if (audible) anyAudible = true
            runtime.player.volume = if (audible) masterVolume() else 0f
        }

        if (anyAudible) {
            requestAudioFocusIfNeeded()
        } else {
            abandonAudioFocus()
        }
    }

    /** Re-enforces strict single-active-audio volume without touching sources. */
    fun syncAudioOnly(state: MultiStreamUiState) {
        if (!activePool) return
        var anyAudible = false
        for (slotIndex in 0 until MultiStreamMode.FOUR.maxSlots) {
            val rt = runtimes[slotIndex] ?: continue
            val audible = state.isSlotAudible(slotIndex)
            if (audible) anyAudible = true
            rt.player.volume = if (audible) masterVolume() else 0f
        }
        if (anyAudible) requestAudioFocusIfNeeded() else abandonAudioFocus()
    }

    fun releaseSlot(slotIndex: Int) {
        if (slotIndex !in runtimes.indices) return
        val rt = runtimes[slotIndex] ?: return
        runtimes[slotIndex] = null
        try {
            rt.player.removeListener(rt.listener)
            rt.boundTextureView?.let { rt.player.clearVideoTextureView(it) }
            rt.player.stop()
            rt.player.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing player for slot $slotIndex", e)
        }
    }

    fun releaseAll() {
        activePool = false
        for (slotIndex in runtimes.indices) {
            releaseSlot(slotIndex)
        }
        abandonAudioFocus()
    }

    private fun createAndStartSlot(
        slotIndex: Int,
        mode: MultiStreamMode,
        url: String,
        reloadToken: Long,
        capHeightPx: Int,
        overrideQuality: VideoQuality?,
        textureView: TextureView?,
    ): SlotRuntime {
        val renderersFactory = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                4_000,
                10_000,
                1_500,
                2_000,
            )
            .setTargetBufferBytes(MultiStreamQualityPolicy.targetBufferBytesPerPlayer(mode))
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()

        val player = ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            // Pool owns a single shared AudioManager focus request so tiles never fight over focus.
            .setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus = */ false)
            .setHandleAudioBecomingNoisy(false)
            .build()

        player.volume = 0f
        applyTrackSelection(player, capHeightPx, overrideQuality)
        if (textureView != null && capHeightPx != MultiStreamQualityPolicy.CAP_AUDIO_ONLY) {
            player.setVideoTextureView(textureView)
        }

        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> callbacks.onPlaybackStateChanged(slotIndex, SlotPlaybackState.BUFFERING)
                    Player.STATE_READY -> callbacks.onPlaybackStateChanged(slotIndex, SlotPlaybackState.PLAYING)
                    Player.STATE_ENDED -> callbacks.onSlotError(slotIndex, SlotErrorKind.OFFLINE, null)
                    Player.STATE_IDLE -> Unit
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize != VideoSize.UNKNOWN && videoSize.width > 0 && videoSize.height > 0) {
                    val ratio = (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height
                    if (ratio.isFinite() && ratio > 0f) {
                        callbacks.onVideoSizeChanged(slotIndex, ratio)
                    }
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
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
                } else {
                    val currentCap = runtimes[slotIndex]?.appliedCapHeightPx
                    if (currentCap == MultiStreamQualityPolicy.CAP_AUDIO_ONLY) "Audio" else null
                }
                if (label != null) {
                    callbacks.onEffectiveQualityChanged(slotIndex, label)
                }
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                val manifest = player.currentManifest as? HlsManifest ?: return
                val playlist = manifest.multivariantPlaylist
                val qualities = playlist.variants.mapIndexedNotNull { index, variant ->
                    val videoName = playlist.videos.find { it.groupId == variant.videoGroupId }?.name
                    val name = variant.format.toReadableQualityName(videoName, variant.url.toString(), index.toString())
                    variant.format.toVideoQuality(name, variant.url.toString())
                }.toSelectableQualities(includeChatOnly = false)
                if (qualities.isNotEmpty()) {
                    callbacks.onQualitiesAvailable(slotIndex, qualities)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "Multi-stream slot $slotIndex playback error (${error.errorCodeName})", error)
                val kind = MultiStreamQualityPolicy.classifyPlaybackError(error)
                if (kind == SlotErrorKind.DECODER_INIT_FAILED) {
                    // Immediately free this tile's hardware decoder slot without disturbing sibling tiles.
                    releaseSlot(slotIndex)
                }
                callbacks.onSlotError(slotIndex, kind, error.errorCodeName)
            }
        }
        player.addListener(listener)

        val mediaSource = buildHlsMediaSource(url)
        player.setMediaSource(mediaSource)
        player.prepare()
        player.playWhenReady = true

        return SlotRuntime(
            player = player,
            listener = listener,
            sourceUrl = url,
            reloadToken = reloadToken,
            appliedCapHeightPx = capHeightPx,
            appliedExactQuality = overrideQuality,
            boundTextureView = textureView,
        ).also { runtimes[slotIndex] = it }
    }

    private fun applyTrackSelection(
        player: ExoPlayer,
        capHeightPx: Int,
        overrideQuality: VideoQuality?,
    ) {
        val builder = player.trackSelectionParameters.buildUpon()
        if (capHeightPx == MultiStreamQualityPolicy.CAP_AUDIO_ONLY) {
            builder.setTrackTypeDisabled(Media3C.TRACK_TYPE_VIDEO, true)
        } else {
            builder.setTrackTypeDisabled(Media3C.TRACK_TYPE_VIDEO, false)
            if (capHeightPx == MultiStreamQualityPolicy.CAP_UNCAPPED) {
                builder.clearVideoSizeConstraints()
                builder.setMaxVideoFrameRate(Int.MAX_VALUE)
                builder.setMinVideoFrameRate(0)
            } else {
                val exactRes = overrideQuality?.resolution?.takeIf { it > 0 && it == capHeightPx }
                if (exactRes != null) {
                    builder.setMinVideoSize(0, (exactRes - 16).coerceAtLeast(0))
                    builder.setMaxVideoSize(Int.MAX_VALUE, exactRes + 16)
                    val targetFps = overrideQuality.frameRate?.roundToInt()?.takeIf { it > 0 }
                    if (targetFps != null) {
                        builder.setMaxVideoFrameRate(targetFps + 5)
                    } else {
                        builder.setMaxVideoFrameRate(Int.MAX_VALUE)
                    }
                } else {
                    builder.setMinVideoSize(0, 0)
                    builder.setMaxVideoSize(Int.MAX_VALUE, capHeightPx)
                    builder.setMaxVideoFrameRate(MultiStreamQualityPolicy.maxFrameRateForCap(capHeightPx))
                }
            }
        }
        player.trackSelectionParameters = builder.build()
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

        val mediaProxyClient = if (
            prefs.getBoolean(C.PROXY_MEDIA_PLAYLIST, true) &&
            !proxyHost.isNullOrBlank() &&
            proxyPort != null
        ) {
            buildProxyClient(PlaybackService.MEDIA_PLAYLIST_REGEX, proxyHost, proxyPort, proxyUser, proxyPassword)
        } else null

        val networkLibrary = prefs.getString(C.NETWORK_LIBRARY, "OkHttp")
        val httpFactory = when {
            networkLibrary == "HttpEngine" &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 7 &&
                httpEngine != null -> {
                HttpEngineDataSource.Factory(httpEngine.get(), cronetExecutor, multivariantProxyClient, mediaProxyClient) { false }
            }
            networkLibrary == "Cronet" && cronetEngine != null -> {
                CronetDataSource.Factory(cronetEngine.get(), cronetExecutor, multivariantProxyClient, mediaProxyClient) { false }
            }
            else -> {
                OkHttpDataSource.Factory(multivariantProxyClient ?: okHttpClient, mediaProxyClient) { false }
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

    private fun masterVolume(): Float =
        (context.prefs().getInt(C.PLAYER_VOLUME, 100).coerceIn(0, 100)) / 100f

    private fun requestAudioFocusIfNeeded() {
        if (hasAudioFocus) return
        if (!context.prefs().getBoolean(C.PLAYER_AUDIO_FOCUS, true)) return
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    PlatformAudioAttributes.Builder()
                        .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                        .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .setOnAudioFocusChangeListener(audioFocusListener)
                .build()
                .also { audioFocusRequest = it }
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                audioFocusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN,
            )
        }
        hasAudioFocus = granted == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        if (!hasAudioFocus && audioFocusRequest == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(audioFocusListener)
        }
        hasAudioFocus = false
    }

    private companion object {
        const val TAG = "MultiStreamPool"
    }
}
