package com.github.andreyasadchy.xtra.ui.multistream

import android.content.Context
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.VideoQuality

/**
 * Smart quality-cap and decoder-fallback policy for concurrent Media3 playback on Android.
 *
 * Android devices enforce strict hardware MediaCodec instance and macroblocks-per-second budgets.
 * Defaulting secondary and 4-up tiles to lower caps (480p / 360p at <=30fps) while preferring
 * 720p on primary/2-up tiles keeps 4 concurrent ExoPlayer instances smooth without OOM or
 * decoder exhaustion, while remaining user-overridable per tile.
 */
object MultiStreamQualityPolicy {

    /** Auto with no resolution cap (Source / highest variant). */
    const val CAP_UNCAPPED = 0

    /** Audio-only mode (video track disabled; uses zero video hardware decoders). */
    const val CAP_AUDIO_ONLY = -1

    const val CAP_1080P = 1080
    const val CAP_720P = 720
    const val CAP_480P = 480
    const val CAP_360P = 360
    const val CAP_160P = 160

    /** Height presets offered in the per-tile quality selector. */
    val PRESET_CAPS: List<Int?> = listOf(
        null, // Smart default
        CAP_UNCAPPED,
        CAP_1080P,
        CAP_720P,
        CAP_480P,
        CAP_360P,
        CAP_160P,
        CAP_AUDIO_ONLY,
    )

    private val STEP_DOWN_LADDER = listOf(CAP_720P, CAP_480P, CAP_360P, CAP_160P, CAP_AUDIO_ONLY)

    /**
     * Computes the smart default height cap for a tile based on concurrent slot count,
     * layout focus role, audio focus, and any decoder fallback steps taken after codec errors.
     */
    fun smartDefaultCapHeightPx(
        mode: MultiStreamMode,
        layoutStyle: MultiStreamLayoutStyle,
        isPrimaryLarge: Boolean,
        isActiveAudio: Boolean,
        decoderFallbackStep: Int = 0,
        availableQualities: List<VideoQuality> = emptyList(),
    ): Int {
        val baseCap = when (mode) {
            MultiStreamMode.TWO -> when {
                layoutStyle == MultiStreamLayoutStyle.FOCUS && !isPrimaryLarge -> CAP_480P
                else -> CAP_720P
            }
            MultiStreamMode.FOUR -> when {
                layoutStyle == MultiStreamLayoutStyle.FOCUS && isPrimaryLarge -> CAP_720P
                layoutStyle == MultiStreamLayoutStyle.FOCUS -> CAP_360P
                isActiveAudio -> CAP_480P
                else -> CAP_360P
            }
        }
        return applyDecoderStepDown(baseCap, decoderFallbackStep, availableQualities)
    }

    /**
     * Resolves the effective cap height for [slot]: explicit user override wins, otherwise
     * [smartDefaultCapHeightPx] applies.
     */
    fun effectiveCapHeightPx(
        slot: MultiStreamSlot,
        mode: MultiStreamMode,
        layoutStyle: MultiStreamLayoutStyle,
        isPrimaryLarge: Boolean,
        isActiveAudio: Boolean,
    ): Int {
        val explicit = slot.qualityCapHeightPx
        if (explicit != null) {
            return if (slot.decoderFallbackStep > 0) {
                applyDecoderStepDown(explicit, slot.decoderFallbackStep, slot.availableQualities)
            } else {
                explicit
            }
        }
        val overrideQuality = slot.userOverrideQuality
        if (overrideQuality != null) {
            if (overrideQuality.name.equals("audio_only", ignoreCase = true)) {
                return CAP_AUDIO_ONLY
            }
            val res = overrideQuality.resolution
            if (res != null && res > 0) {
                return if (slot.decoderFallbackStep > 0) {
                    applyDecoderStepDown(res, slot.decoderFallbackStep, slot.availableQualities)
                } else {
                    res
                }
            }
            return CAP_UNCAPPED
        }
        return smartDefaultCapHeightPx(
            mode = mode,
            layoutStyle = layoutStyle,
            isPrimaryLarge = isPrimaryLarge,
            isActiveAudio = isActiveAudio,
            decoderFallbackStep = slot.decoderFallbackStep,
            availableQualities = slot.availableQualities,
        )
    }

    /**
     * Caps frame rate to 30fps on small/480p-or-below tiles to cut hardware decoder throughput
     * roughly in half on 4-up grids while allowing 60fps on 720p+ and uncapped tiles.
     */
    fun maxFrameRateForCap(capHeightPx: Int): Int {
        return when {
            capHeightPx <= 0 -> Int.MAX_VALUE
            capHeightPx <= CAP_480P -> 30
            else -> Int.MAX_VALUE
        }
    }

    /**
     * Steps down to the next lower decoder-friendly quality cap.
     *
     * When [availableQualities] is known and contains no video rendition strictly below
     * [currentCapPx] (e.g. a source-only channel without transcodes), jumps directly to
     * [CAP_AUDIO_ONLY] instead of futilely reloading the same source.
     */
    fun nextLowerCap(
        currentCapPx: Int,
        availableQualities: List<VideoQuality> = emptyList(),
    ): Int {
        if (currentCapPx == CAP_AUDIO_ONLY) return CAP_AUDIO_ONLY
        val videoHeights = availableQualities
            .mapNotNull { q ->
                if (q.name.equals("audio_only", ignoreCase = true) ||
                    q.name.equals("chat_only", ignoreCase = true) ||
                    q.name.equals("auto", ignoreCase = true)
                ) null else q.resolution?.takeIf { it > 0 }
            }
            .distinct()
            .sortedDescending()

        if (videoHeights.isNotEmpty()) {
            val upper = if (currentCapPx == CAP_UNCAPPED) videoHeights.first() else currentCapPx
            val lowerAvailable = videoHeights.firstOrNull { it < upper }
            return lowerAvailable ?: CAP_AUDIO_ONLY
        }

        if (currentCapPx == CAP_UNCAPPED || currentCapPx > CAP_720P) return CAP_720P
        val next = STEP_DOWN_LADDER.firstOrNull { it != CAP_AUDIO_ONLY && it < currentCapPx }
        return next ?: CAP_AUDIO_ONLY
    }

    private fun applyDecoderStepDown(
        baseCap: Int,
        steps: Int,
        availableQualities: List<VideoQuality>,
    ): Int {
        var cap = baseCap
        repeat(steps.coerceAtLeast(0)) {
            cap = nextLowerCap(cap, availableQualities)
        }
        return cap
    }

    /**
     * Picks the best matching rendition from [qualities] for display or direct variant playback
     * (including audio-only HLS variant lookup so audio-only mode avoids downloading video).
     */
    fun pickBestMatchingQuality(qualities: List<VideoQuality>, capHeightPx: Int): VideoQuality? {
        if (qualities.isEmpty()) return null
        if (capHeightPx == CAP_AUDIO_ONLY) {
            return qualities.firstOrNull { it.name.equals("audio_only", ignoreCase = true) }
        }
        val videoQualities = qualities.filter {
            !it.name.equals("audio_only", ignoreCase = true) &&
                !it.name.equals("chat_only", ignoreCase = true) &&
                !it.name.equals("auto", ignoreCase = true)
        }
        if (videoQualities.isEmpty()) return qualities.firstOrNull()
        if (capHeightPx == CAP_UNCAPPED) {
            return videoQualities.maxWithOrNull(
                compareBy<VideoQuality>({ it.resolution ?: 0 }, { it.frameRate ?: 0f }, { it.bitrate ?: 0 })
            )
        }
        val withinCap = videoQualities.filter { (it.resolution ?: Int.MAX_VALUE) <= capHeightPx }
        if (withinCap.isNotEmpty()) {
            val maxFps = maxFrameRateForCap(capHeightPx)
            val fpsPreferred = withinCap.filter { (it.frameRate ?: 30f) <= maxFps + 1f }
            val candidates = fpsPreferred.ifEmpty { withinCap }
            return candidates.maxWithOrNull(
                compareBy<VideoQuality>({ it.resolution ?: 0 }, { it.frameRate ?: 0f }, { it.bitrate ?: 0 })
            )
        }
        return videoQualities.minByOrNull { it.resolution ?: Int.MAX_VALUE }
    }

    /**
     * Classifies a Media3 [PlaybackException] into a user-actionable [SlotErrorKind] so decoder
     * failures surface a dedicated lower-quality fallback without crashing other tiles.
     */
    fun classifyPlaybackError(error: PlaybackException): SlotErrorKind =
        classifyPlaybackError(error.errorCode, error.cause)

    internal fun classifyPlaybackError(errorCode: Int, initialCause: Throwable?): SlotErrorKind {
        when (errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            -> return SlotErrorKind.DECODER_INIT_FAILED
        }
        var cause: Throwable? = initialCause
        var depth = 0
        while (cause != null && depth < 6) {
            if (cause is HttpDataSource.InvalidResponseCodeException && cause.responseCode == 404) {
                return SlotErrorKind.OFFLINE
            }
            val name = cause.javaClass.name
            val msg = cause.message.orEmpty()
            if (name.contains("DecoderInitializationException", ignoreCase = true) ||
                name.contains("MediaCodec", ignoreCase = true) ||
                msg.contains("MediaCodec", ignoreCase = true) ||
                msg.contains("Decoder init failed", ignoreCase = true)
            ) {
                return SlotErrorKind.DECODER_INIT_FAILED
            }
            cause = cause.cause
            depth++
        }
        return when (errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
            -> SlotErrorKind.NETWORK_ERROR
            else -> SlotErrorKind.PLAYBACK_ERROR
        }
    }

    /**
     * Target ExoPlayer buffer budget in bytes per tile so 4 concurrent streams stay memory-safe.
     */
    fun targetBufferBytesPerPlayer(mode: MultiStreamMode): Int = when (mode) {
        MultiStreamMode.TWO -> 8 * 1024 * 1024
        MultiStreamMode.FOUR -> 4 * 1024 * 1024
    }

    fun shortCapBadge(capHeightPx: Int): String = when (capHeightPx) {
        CAP_AUDIO_ONLY -> "Audio"
        CAP_UNCAPPED -> "Auto"
        else -> "${capHeightPx}p"
    }

    fun localizedCapBadge(context: Context, capHeightPx: Int): String = when (capHeightPx) {
        CAP_AUDIO_ONLY -> context.getString(R.string.audio_only)
        CAP_UNCAPPED -> context.getString(R.string.auto)
        else -> "${capHeightPx}p"
    }
}
