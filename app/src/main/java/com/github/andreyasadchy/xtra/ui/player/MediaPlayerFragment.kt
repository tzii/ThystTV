package com.github.andreyasadchy.xtra.ui.player

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.text.format.DateUtils
import android.util.Base64
import android.view.SurfaceHolder
import android.view.View
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.isPortraitVariant
import com.github.andreyasadchy.xtra.util.isSkippedUnavailableReason
import com.github.andreyasadchy.xtra.util.parsePlaylistQualities
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.model.ui.Clip
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.ui.download.DownloadDialog
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONException

@OptIn(UnstableApi::class)
@AndroidEntryPoint
class MediaPlayerFragment : PlayerFragment() {

    private var playbackService: MediaPlayerService? = null
    private var serviceConnection: ServiceConnection? = null
    private val player: MediaPlayer?
        get() = playbackService?.player
    private var surfaceHolderCallback: SurfaceHolder.Callback? = null
    private var surfaceCreated = false
    private var tvScreenOffVideoDisabled = false
    private val updateProgressAction = Runnable { if (view != null) updateProgress() }

    override fun onStart() {
        super.onStart()
        val callback = object : SurfaceHolder.Callback {
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceCreated = true
                if (viewModel.started && binding.playerSurface.isVisible) {
                    player?.setDisplay(binding.playerSurface.holder)
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceCreated = false
            }
        }
        binding.playerSurface.holder.addCallback(callback)
        surfaceHolderCallback = callback
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (view != null) {
                    val binder = service as MediaPlayerService.ServiceBinder
                    playbackService = binder.getService()
                    if (surfaceCreated && binding.playerSurface.isVisible) {
                        player?.setDisplay(binding.playerSurface.holder)
                    }
                    playbackService?.preparedListener = MediaPlayer.OnPreparedListener { player ->
                        markLiveRewindReady()
                        val duration = player.duration.takeIf { it != -1 }?.toLong() ?: 0
                        binding.playerControls.progressBar.setDuration(duration)
                        binding.playerControls.duration.text = DateUtils.formatElapsedTime(duration / 1000)
                        updatePlayingState()
                        chatFragment?.startReplayChatLoad()
                    }
                    playbackService?.seekCompleteListener = MediaPlayer.OnSeekCompleteListener {
                        updatePlayingState()
                        player?.currentPosition?.toLong()?.let { chatFragment?.updatePosition(it) }
                    }
                    playbackService?.completionListener = MediaPlayer.OnCompletionListener {
                        updatePlayingState()
                    }
                    playbackService?.infoListener = MediaPlayer.OnInfoListener { _, what, _ ->
                        when (what) {
                            MediaPlayer.MEDIA_INFO_BUFFERING_START -> binding.bufferingIndicator.visibility = View.VISIBLE
                            MediaPlayer.MEDIA_INFO_BUFFERING_END -> binding.bufferingIndicator.visibility = View.GONE
                        }
                        return@OnInfoListener true
                    }
                    playbackService?.videoSizeListener = MediaPlayer.OnVideoSizeChangedListener { _, width, height ->
                        if (width > 0 && height > 0) {
                            val aspectRatio = width.toFloat() / height
                            updateVideoAspectRatio(aspectRatio)
                        }
                    }
                    playbackService?.errorListener = MediaPlayer.OnErrorListener { _, _, _ ->
                        if (handleLiveRewindFailure()) return@OnErrorListener true
                        updatePlayingState()
                        return@OnErrorListener true
                    }
                    playbackService?.pauseListener = {
                        updatePlayingState()
                    }
                    playbackService?.speedListener = { speed ->
                        chatFragment?.updateSpeed(speed)
                    }
                    if (viewModel.restoreQuality) {
                        viewModel.restoreQuality = false
                        changeQuality(viewModel.previousQuality)
                    }
                    val endTime = playbackService?.setSleepTimer(-1)
                    if (endTime != null && endTime > 0L) {
                        val duration = endTime - System.currentTimeMillis()
                        if (duration > 0L) {
                            (activity as? MainActivity)?.setSleepTimer(duration)
                        } else {
                            suppressRemoteResumeOnClose = true
                            minimize()
                            (activity as? MainActivity)?.closePlayer(this@MediaPlayerFragment)
                        }
                    }
                    if (viewModel.resume) {
                        viewModel.resume = false
                        player?.start()
                    }
                    player?.let { player ->
                        if (viewModel.loaded.value && player.trackInfo.isEmpty()) {
                            viewModel.started = false
                        }
                        if (viewModel.started && player.duration != -1) {
                            markLiveRewindReady()
                            chatFragment?.startReplayChatLoad()
                        }
                        if (!requireContext().prefs().getBoolean(C.PLAYER_KEEP_SCREEN_ON_WHEN_PAUSED, false) && canEnterPictureInPicture()) {
                            requireView().keepScreenOn = player.isPlaying
                        }
                        updateProgress()
                        onPlaybackPlayingChanged(player.isPlaying)
                        if (!player.isPlaying) {
                            binding.playerControls.playPause.setImageResource(R.drawable.baseline_play_arrow_black_48)
                            binding.playerControls.playPause.visibility = View.VISIBLE
                        } else {
                            binding.playerControls.playPause.setImageResource(R.drawable.baseline_pause_black_48)
                            if (videoType == STREAM && !requireContext().prefs().getBoolean(C.PLAYER_PAUSE, false)) {
                                binding.playerControls.playPause.visibility = View.GONE
                            }
                        }
                    }
                    if ((isInitialized || !enableNetworkCheck) && !viewModel.started) {
                        startPlayer()
                    }
                    player?.let { player ->
                        setPipActions(player.isPlaying)
                    }
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                playbackService = null
            }
        }
        serviceConnection = connection
        val intent = Intent(requireContext(), MediaPlayerService::class.java)
        requireContext().startService(intent)
        requireContext().bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    private fun updatePlayingState() {
        player?.let { player ->
            val isPlaying = player.isPlaying
            if (!isPlaying) {
                binding.playerControls.playPause.setImageResource(R.drawable.baseline_play_arrow_black_48)
                binding.playerControls.playPause.visibility = View.VISIBLE
            } else {
                binding.playerControls.playPause.setImageResource(R.drawable.baseline_pause_black_48)
                if (videoType == STREAM && !requireContext().prefs().getBoolean(C.PLAYER_PAUSE, false)) {
                    binding.playerControls.playPause.visibility = View.GONE
                }
            }
            setPipActions(isPlaying)
            onPlaybackPlayingChanged(isPlaying)
            controllerAutoHide = isPlaying
            if (videoType != STREAM && useController) {
                showController()
            }
            updateProgress()
            if (!requireContext().prefs().getBoolean(C.PLAYER_KEEP_SCREEN_ON_WHEN_PAUSED, false) && canEnterPictureInPicture()) {
                requireView().keepScreenOn = isPlaying
            }
        }
    }

    override fun initialize() {
        if (player != null && !viewModel.started) {
            startPlayer()
        }
        super.initialize()
    }

    override fun isLiveRewindPlaybackReady(): Boolean =
        playbackService?.videoId?.toString() == arguments?.getString(KEY_VIDEO_ID) &&
            runCatching { player?.duration?.let { it > 0 } == true }.getOrDefault(false)

    override fun startStream(url: String?) {
        player?.let { player ->
            if (url != null) {
                viewLifecycleOwner.lifecycleScope.launch {
                    playbackService?.videoId = null
                    playbackService?.offlineVideoId = null
                    playbackService?.title = playbackTitle()
                    playbackService?.channelName = requireArguments().getString(KEY_CHANNEL_NAME)
                    playbackService?.channelLogo = requireArguments().getString(KEY_CHANNEL_IMAGE)
                    val response = viewModel.loadPlaylist(
                        url = url,
                        networkLibrary = requireContext().prefs().getString(C.NETWORK_LIBRARY, "OkHttp"),
                        proxyMultivariantPlaylist = requireContext().prefs().getBoolean(C.PROXY_MULTIVARIANT_PLAYLIST, false),
                        proxyHost = requireContext().prefs().getString(C.PROXY_HOST, null),
                        proxyPort = requireContext().prefs().getString(C.PROXY_PORT, null)?.toIntOrNull(),
                        proxyUser = requireContext().prefs().getString(C.PROXY_USER, null),
                        proxyPassword = requireContext().prefs().getString(C.PROXY_PASSWORD, null),
                    )
                    val playlist = response?.first
                    val responseCode = response?.second
                    val connectivityManager = requireContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                    val networkCapabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
                    val isNetworkAvailable = networkCapabilities != null
                            && networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            && networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    if (responseCode != null && isNetworkAvailable) {
                        when {
                            responseCode == 404 -> {
                                onStreamEnded()
                                Toast.makeText(requireContext(), R.string.stream_ended, Toast.LENGTH_LONG).show()
                            }
                            viewModel.useCustomProxy && responseCode >= 400 -> {
                                Toast.makeText(requireContext(), R.string.proxy_error, Toast.LENGTH_LONG).show()
                                viewModel.useCustomProxy = false
                                viewLifecycleOwner.lifecycleScope.launch {
                                    delay(1500L)
                                    try {
                                        restartPlayer()
                                    } catch (e: Exception) {
                                    }
                                }
                            }
                            else -> {
                                Toast.makeText(requireContext(), R.string.player_error, Toast.LENGTH_SHORT).show()
                                viewLifecycleOwner.lifecycleScope.launch {
                                    delay(1500L)
                                    try {
                                        restartPlayer()
                                    } catch (e: Exception) {
                                    }
                                }
                            }
                        }
                    }
                    if (!playlist.isNullOrBlank()) {
                        val parsedQualities = parsePlaylistQualities(playlist, url)
                        val list = parsedQualities
                        viewModel.qualities = list
                            .sortedByDescending {
                                it.name?.substringAfter("p", "")?.takeWhile { it.isDigit() }?.toIntOrNull()
                            }
                            .sortedByDescending {
                                it.name?.substringBefore("p", "")?.takeWhile { it.isDigit() }?.toIntOrNull()
                            }
                            .sortedByDescending {
                                it.name == "source"
                            }
                            .toMutableList().apply {
                                if (find { it.name == AUDIO_ONLY_QUALITY } == null) {
                                    add(VideoQuality(AUDIO_ONLY_QUALITY))
                                }
                                add(VideoQuality(CHAT_ONLY_QUALITY))
                            }
                        setDefaultQuality()
                        viewModel.quality?.url?.let { url ->
                            player.reset()
                            player.setDataSource(url)
                            val volume = requireContext().prefs().getInt(C.PLAYER_VOLUME, 100) / 100f
                            player.setVolume(volume, volume)
                            val params = PlaybackParams()
                            params.speed = 1f
                            player.playbackParams = params
                            player.prepareAsync()
                            viewModel.loaded.value = true
                        }
                    }
                }
            }
        }
    }

    override fun startVideo(url: String?, playbackPosition: Long?, multivariantPlaylist: Boolean) {
        player?.let { player ->
            if (url != null) {
                if (multivariantPlaylist) {
                    // Recording startup errors return to live; any other error keeps its old behavior.
                    viewLifecycleOwner.lifecycleScope.launch(CoroutineExceptionHandler { _, error -> if (!handleLiveRewindFailure()) throw error }) {
                        if (surfaceCreated) {
                            player.setDisplay(binding.playerSurface.holder)
                        }
                        binding.playerSurface.visibility = View.VISIBLE
                        val newId = requireArguments().getString(KEY_VIDEO_ID)?.toLongOrNull()
                        val position = if (playbackService?.videoId == newId && player.duration != -1) {
                            player.currentPosition.toLong().takeIf { it > 0 } ?: playbackPosition ?: 0
                        } else {
                            playbackPosition ?: 0
                        }
                        playbackService?.videoId = newId
                        playbackService?.offlineVideoId = null
                        playbackService?.title = playbackTitle()
                        playbackService?.channelName = requireArguments().getString(KEY_CHANNEL_NAME)
                        playbackService?.channelLogo = requireArguments().getString(KEY_CHANNEL_IMAGE)
                        val response = viewModel.loadPlaylist(url, requireContext().prefs().getString(C.NETWORK_LIBRARY, "OkHttp"))
                        val playlist = response?.first
                        val responseCode = response?.second
                        if ((responseCode != null || playlist.isNullOrBlank()) && handleLiveRewindFailure()) return@launch
                        val connectivityManager = requireContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                        val networkCapabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
                        val isNetworkAvailable = networkCapabilities != null
                                && networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                                && networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                        if (responseCode != null && isNetworkAvailable) {
                            val skipAccessToken = requireContext().prefs().getString(C.TOKEN_SKIP_VIDEO_ACCESS_TOKEN, "2")?.toIntOrNull() ?: 2
                            when {
                                skipAccessToken == 1 && viewModel.shouldRetry && responseCode != 0 -> {
                                    viewModel.shouldRetry = false
                                    playVideo(false, player.currentPosition.toLong())
                                }
                                skipAccessToken == 2 && viewModel.shouldRetry && responseCode != 0 -> {
                                    viewModel.shouldRetry = false
                                    playVideo(true, player.currentPosition.toLong())
                                }
                                responseCode == 403 -> {
                                    Toast.makeText(requireContext(), R.string.video_subscribers_only, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                        if (!playlist.isNullOrBlank()) {
                            val parsedQualities = parsePlaylistQualities(playlist, url).toMutableList()
                            val urls = parsedQualities.mapNotNull { it.url }.toMutableList()
                            playlist.lines().filter { it.startsWith("#EXT-X-SESSION-DATA") }.let { list ->
                                if (list.isNotEmpty()) {
                                    val url = urls.firstOrNull()?.takeIf { it.contains("/index-") }
                                    val variantId = Regex("STABLE-VARIANT-ID=\"(.+?)\"").find(playlist)?.groups?.get(1)?.value
                                    if (url != null && variantId != null) {
                                        list.forEach { line ->
                                            val id = Regex("DATA-ID=\"(.+?)\"").find(line)?.groups?.get(1)?.value
                                            if (id == "com.amazon.ivs.unavailable-media") {
                                                val value = Regex("VALUE=\"(.+?)\"").find(line)?.groups?.get(1)?.value
                                                if (value != null) {
                                                    val bytes = try {
                                                        Base64.decode(value, Base64.DEFAULT)
                                                    } catch (e: IllegalArgumentException) {
                                                        null
                                                    }
                                                    if (bytes != null) {
                                                        val string = String(bytes)
                                                        val array = try {
                                                            JSONArray(string)
                                                        } catch (e: JSONException) {
                                                            null
                                                        }
                                                        if (array != null) {
                                                            for (i in 0 until array.length()) {
                                                                val obj = array.optJSONObject(i)
                                                                if (obj != null) {
                                                                    var skip = false
                                                                    val filterReasons = obj.optJSONArray("FILTER_REASONS")
                                                                    if (filterReasons != null) {
                                                                        for (filterIndex in 0 until filterReasons.length()) {
                                                                            val filter = filterReasons.optString(filterIndex)
                                                                            if (isSkippedUnavailableReason(filter)) {
                                                                                skip = true
                                                                                break
                                                                            }
                                                                        }
                                                                    }
                                                                    if (!skip) {
                                                                        val name = obj.optString("IVS_NAME")
                                                                        val codec = obj.optString("CODECS")
                                                                        val newVariantId = obj.optString("STABLE-VARIANT-ID")
                                                                        if (!name.isNullOrBlank() && !newVariantId.isNullOrBlank() && !isPortraitVariant(newVariantId)) {
                                                                            val newUrl = url.replace(
                                                                                "$variantId/index-",
                                                                                if (urls.find { it.contains("chunked/index-") } == null && newVariantId != "audio_only") {
                                                                                    "chunked/index-"
                                                                                } else {
                                                                                    "$newVariantId/index-"
                                                                                }
                                                                            )
                                                                            urls.add(newUrl)
                                                                            parsedQualities.add(VideoQuality(name, codec.takeIf { it.isNotBlank() }, newUrl, obj.optInt("BANDWIDTH").takeIf { it > 0 }))
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            val list = parsedQualities
                            viewModel.qualities = list
                                .sortedByDescending {
                                    it.name?.substringAfter("p", "")?.takeWhile { it.isDigit() }?.toIntOrNull()
                                }
                                .sortedByDescending {
                                    it.name?.substringBefore("p", "")?.takeWhile { it.isDigit() }?.toIntOrNull()
                                }
                                .sortedByDescending {
                                    it.name == "source"
                                }
                                .toMutableList().apply {
                                    if (find { it.name == AUDIO_ONLY_QUALITY } == null) {
                                        add(VideoQuality(AUDIO_ONLY_QUALITY))
                                    }
                                }
                            setDefaultQuality()
                            changePlayerMode()
                            viewModel.quality?.url?.let { url ->
                                player.reset()
                                player.setDataSource(url)
                                val volume = requireContext().prefs().getInt(C.PLAYER_VOLUME, 100) / 100f
                                player.setVolume(volume, volume)
                                val params = PlaybackParams()
                                params.speed = requireContext().prefs().getFloat(C.PLAYER_SPEED, 1f)
                                player.playbackParams = params
                                playbackService?.seekPosition = position
                                player.prepareAsync()
                                viewModel.loaded.value = true
                            }
                        }
                    }
                } else {
                    if (surfaceCreated) {
                        player.setDisplay(binding.playerSurface.holder)
                    }
                    binding.playerSurface.visibility = View.VISIBLE
                    val newId = requireArguments().getString(KEY_VIDEO_ID)?.toLongOrNull()
                    val position = if (playbackService?.videoId == newId && player.duration != -1) {
                        player.currentPosition.toLong().takeIf { it > 0 } ?: playbackPosition ?: 0
                    } else {
                        playbackPosition ?: 0
                    }
                    playbackService?.videoId = newId
                    playbackService?.offlineVideoId = null
                    playbackService?.title = playbackTitle()
                    playbackService?.channelName = requireArguments().getString(KEY_CHANNEL_NAME)
                    playbackService?.channelLogo = requireArguments().getString(KEY_CHANNEL_IMAGE)
                    player.reset()
                    player.setDataSource(url)
                    val volume = requireContext().prefs().getInt(C.PLAYER_VOLUME, 100) / 100f
                    player.setVolume(volume, volume)
                    val params = PlaybackParams()
                    params.speed = requireContext().prefs().getFloat(C.PLAYER_SPEED, 1f)
                    player.playbackParams = params
                    playbackService?.seekPosition = position
                    player.prepareAsync()
                    viewModel.loaded.value = true
                }
            }
        }
    }

    override fun startClip(url: String?) {
        player?.let { player ->
            if (url != null) {
                if (viewModel.quality?.name == AUDIO_ONLY_QUALITY) {
                    player.setDisplay(null)
                    binding.playerSurface.visibility = View.GONE
                } else {
                    if (surfaceCreated) {
                        player.setDisplay(binding.playerSurface.holder)
                    }
                    binding.playerSurface.visibility = View.VISIBLE
                }
                playbackService?.videoId = null
                playbackService?.offlineVideoId = null
                playbackService?.title = playbackTitle()
                playbackService?.channelName = requireArguments().getString(KEY_CHANNEL_NAME)
                playbackService?.channelLogo = requireArguments().getString(KEY_CHANNEL_IMAGE)
                player.reset()
                player.setDataSource(url)
                val volume = requireContext().prefs().getInt(C.PLAYER_VOLUME, 100) / 100f
                player.setVolume(volume, volume)
                val params = PlaybackParams()
                params.speed = requireContext().prefs().getFloat(C.PLAYER_SPEED, 1f)
                player.playbackParams = params
                player.prepareAsync()
                viewModel.loaded.value = true
            }
        }
    }

    override fun startOfflineVideo(url: String?, position: Long) {
        player?.let { player ->
            if (url != null) {
                if (viewModel.quality?.name == AUDIO_ONLY_QUALITY) {
                    player.setDisplay(null)
                    binding.playerSurface.visibility = View.GONE
                } else {
                    if (surfaceCreated) {
                        player.setDisplay(binding.playerSurface.holder)
                    }
                    binding.playerSurface.visibility = View.VISIBLE
                }
                val newId = requireArguments().getInt(KEY_OFFLINE_VIDEO_ID).takeIf { it != 0 }
                val position = if (playbackService?.offlineVideoId == newId && player.duration != -1) {
                    player.currentPosition.toLong().takeIf { it > 0 } ?: position
                } else {
                    position
                }
                playbackService?.videoId = null
                playbackService?.offlineVideoId = newId
                playbackService?.title = playbackTitle()
                playbackService?.channelName = requireArguments().getString(KEY_CHANNEL_NAME)
                playbackService?.channelLogo = requireArguments().getString(KEY_CHANNEL_IMAGE)
                player.reset()
                player.setDataSource(requireContext(), url.toUri())
                val volume = requireContext().prefs().getInt(C.PLAYER_VOLUME, 100) / 100f
                player.setVolume(volume, volume)
                val params = PlaybackParams()
                params.speed = requireContext().prefs().getFloat(C.PLAYER_SPEED, 1f)
                player.playbackParams = params
                playbackService?.seekPosition = position
                player.prepareAsync()
                viewModel.loaded.value = true
            }
        }
    }

    override fun isCurrentlyPlaying(): Boolean = runCatching { player?.isPlaying == true }.getOrDefault(false)

    override fun setTvScreenOffVideoDisabled(disabled: Boolean) {
        if (tvScreenOffVideoDisabled == disabled) return
        tvScreenOffVideoDisabled = disabled
        val suppress = disabled || viewModel.quality?.name == AUDIO_ONLY_QUALITY
        if (suppress) {
            player?.setDisplay(null)
            setPlayerSurfaceVisible(false)
        } else {
            if (surfaceCreated && view != null) player?.setDisplay(binding.playerSurface.holder)
            setPlayerSurfaceVisible(true)
        }
    }

    override fun getCurrentPosition(): Long? = player?.currentPosition?.toLong()

    override fun getDuration() = player?.duration?.toLong() ?: 0L

    override fun getCurrentSpeed(): Float {
        return if (videoType == STREAM) {
            1f
        } else {
            runCatching { player?.playbackParams?.speed?.takeIf { it > 0f } }.getOrNull()
                ?: requireContext().prefs().getFloat(C.PLAYER_SPEED, 1f)
        }
    }

    override fun getCurrentVolume(): Float = requireContext().prefs().getInt(C.PLAYER_VOLUME, 100) / 100f

    override fun playPause() {
        player?.let { player ->
            if (player.isPlaying) {
                player.pause()
                onUserPausedVoD()
            } else {
                player.start()
            }
            playbackService?.updatePlayingState()
            updatePlayingState()
        }
    }

    override fun rewind() {
        player?.let { player ->
            val rewindMs = requireContext().prefs().getString(C.PLAYER_REWIND, "10000")?.toLongOrNull() ?: 10000
            val position = player.currentPosition - rewindMs
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                player.seekTo(position, MediaPlayer.SEEK_CLOSEST)
            } else {
                player.seekTo(position.toInt())
            }
            onPlaybackSeek()
        }
    }

    override fun fastForward() {
        player?.let { player ->
            val fastForwardMs = requireContext().prefs().getString(C.PLAYER_FORWARD, "10000")?.toLongOrNull() ?: 10000
            val position = player.currentPosition + fastForwardMs
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                player.seekTo(position, MediaPlayer.SEEK_CLOSEST)
            } else {
                player.seekTo(position.toInt())
            }
            onPlaybackSeek()
        }
    }

    override fun seek(position: Long) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            player?.seekTo(position, MediaPlayer.SEEK_CLOSEST)
        } else {
            player?.seekTo(position.toInt())
        }
        onPlaybackSeek()
    }

    override fun setPlaybackSpeed(speed: Float) {
        val params = PlaybackParams()
        params.speed = speed
        player?.playbackParams = params
        chatFragment?.updateSpeed(speed)
        onPlaybackSpeedChanged(speed)
        updatePlaybackSpeedUi(speed)
    }

    override fun changeVolume(volume: Float) {
        player?.setVolume(volume, volume)
    }

    override fun updateProgress() {
        checkLiveRewindCatchUp()
        with(binding.playerControls) {
            if (root.isVisible && !progressBar.isPressed) {
                val currentPosition = player?.currentPosition?.toLong() ?: 0
                position.text = DateUtils.formatElapsedTime(currentPosition / 1000)
                progressBar.setPosition(currentPosition)
                root.removeCallbacks(updateProgressAction)
                player?.let { player ->
                    if (player.isPlaying) {
                        val speed = player.playbackParams.speed
                        val delay = if (speed > 0f) {
                            (progressBar.preferredUpdateDelay / speed).toLong().coerceIn(200L..1000L)
                        } else {
                            1000
                        }
                        root.postDelayed(updateProgressAction, delay)
                    }
                }
            }
        }
    }

    override fun toggleAudioCompressor() {
        val enabled = playbackService?.toggleDynamicsProcessing()
        if (enabled == true) {
            binding.playerControls.audioCompressor.setImageResource(R.drawable.baseline_audio_compressor_on_24dp)
        } else {
            binding.playerControls.audioCompressor.setImageResource(R.drawable.baseline_audio_compressor_off_24dp)
        }
    }

    override fun changeQuality(selectedQuality: VideoQuality?) {
        viewModel.previousQuality = viewModel.quality
        viewModel.quality = selectedQuality
        viewModel.quality?.let { quality ->
            player?.let { player ->
                if (quality.name == CHAT_ONLY_QUALITY) {
                    player.stop()
                    playbackService?.updatePlayingState()
                    updatePlayingState()
                } else {
                    if (quality.name == AUDIO_ONLY_QUALITY) {
                        player.setDisplay(null)
                        binding.playerSurface.visibility = View.GONE
                    }
                    quality.url?.let { url ->
                        // Chat only stops (or never prepares) the live source. It has no pause or seek state.
                        val leavingChatOnly = viewModel.previousQuality?.name == CHAT_ONLY_QUALITY
                        val shouldStart = leavingChatOnly || player.isPlaying
                        val position = if (leavingChatOnly) null else player.currentPosition.toLong()
                        player.reset()
                        if (playbackService?.offlineVideoId != null) {
                            player.setDataSource(requireContext(), url.toUri())
                        } else {
                            player.setDataSource(url)
                        }
                        playbackService?.seekPosition = position
                        playbackService?.startOnPrepared = shouldStart
                        player.prepareAsync()
                    }
                    if (quality.name != AUDIO_ONLY_QUALITY) {
                        if (surfaceCreated) {
                            player.setDisplay(binding.playerSurface.holder)
                        }
                        binding.playerSurface.visibility = View.VISIBLE
                    }
                }
                val connectivityManager = requireContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val networkCapabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
                val profile = PlayerQualityNetworkProfile.from(networkCapabilities)
                if (shouldPersistQualitySelection(profile)) {
                    PlayerQualityPreferences.save(requireContext().prefs(), quality)
                }
            }
        }
    }

    override fun startAudioOnly(): Boolean {
        markExplicitAudioOnlyFromPip()
        player?.let { player ->
            if (playbackService != null) {
                savePosition()
                if (viewModel.quality?.name != AUDIO_ONLY_QUALITY) {
                    viewModel.restoreQuality = true
                    viewModel.previousQuality = viewModel.quality
                    viewModel.quality = viewModel.qualities?.find { it.name == AUDIO_ONLY_QUALITY }
                    viewModel.quality?.let { quality ->
                        if (requireContext().prefs().getBoolean(C.PLAYER_DISABLE_BACKGROUND_VIDEO, true)) {
                            player.setDisplay(null)
                            binding.playerSurface.visibility = View.GONE
                        }
                        if (requireContext().prefs().getBoolean(C.PLAYER_USE_BACKGROUND_AUDIO_TRACK, false)) {
                            quality.url?.let { url ->
                                val position = player.currentPosition.toLong()
                                player.reset()
                                if (playbackService?.offlineVideoId != null) {
                                    player.setDataSource(requireContext(), url.toUri())
                                } else {
                                    player.setDataSource(url)
                                }
                                playbackService?.seekPosition = position
                                player.prepareAsync()
                            }
                        }
                    }
                }
                playbackService?.setSleepTimer((activity as? MainActivity)?.getSleepTimerTimeLeft() ?: 0)
            }
        }
        playbackService?.preparedListener = null
        playbackService?.seekCompleteListener = null
        playbackService?.completionListener = null
        playbackService?.infoListener = null
        playbackService?.videoSizeListener = null
        playbackService?.errorListener = null
        playbackService?.pauseListener = null
        playbackService?.speedListener = null
        surfaceHolderCallback?.let { binding.playerSurface.holder.removeCallback(it) }
        surfaceHolderCallback = null
        serviceConnection?.let { requireContext().unbindService(it) }
        serviceConnection = null
        playbackService = null
        return true
    }

    override fun downloadVideo() {
        val totalDuration = player?.duration?.toLong()
        val qualities = viewModel.qualities?.filter { !it.url.isNullOrBlank() }
        DownloadDialog.newVideoInstance(
            id = requireArguments().getString(KEY_VIDEO_ID),
            channelId = requireArguments().getString(KEY_CHANNEL_ID),
            channelLogin = requireArguments().getString(KEY_CHANNEL_LOGIN),
            channelName = requireArguments().getString(KEY_CHANNEL_NAME),
            channelImage = requireArguments().getString(KEY_CHANNEL_IMAGE),
            gameId = requireArguments().getString(KEY_GAME_ID),
            gameSlug = requireArguments().getString(KEY_GAME_SLUG),
            gameName = requireArguments().getString(KEY_GAME_NAME),
            title = requireArguments().getString(KEY_TITLE),
            thumbnail = requireArguments().getString(KEY_THUMBNAIL),
            createdAt = requireArguments().getString(KEY_CREATED_AT),
            durationSeconds = requireArguments().getInt(KEY_DURATION_SECONDS),
            type = requireArguments().getString(KEY_VIDEO_TYPE),
            animatedPreviewUrl = requireArguments().getString(KEY_VIDEO_ANIMATED_PREVIEW),
            totalDuration = totalDuration,
            currentPosition = getCurrentPosition(),
            qualityNames = qualities?.map { it.name.toString() }?.toTypedArray(),
            qualityCodecs = qualities?.map { it.codecs.toString() }?.toTypedArray(),
            qualityUrls = qualities?.map { it.url.toString() }?.toTypedArray(),
            qualityBitrates = qualities?.map { it.bitrate ?: -1 }?.toIntArray(),
        ).show(childFragmentManager, null)
    }

    override fun close() {
        playbackService?.markShuttingDown()
        savePosition()
        player?.pause()
        playbackService?.updatePlayingState()
        if (view != null) {
            updatePlayingState()
        }
        playbackService?.preparedListener = null
        playbackService?.seekCompleteListener = null
        playbackService?.completionListener = null
        playbackService?.infoListener = null
        playbackService?.videoSizeListener = null
        playbackService?.errorListener = null
        playbackService?.pauseListener = null
        playbackService?.speedListener = null
        if (view != null) {
            surfaceHolderCallback?.let { binding.playerSurface.holder.removeCallback(it) }
        }
        surfaceHolderCallback = null
        serviceConnection?.let { runCatching { requireContext().unbindService(it) } }
        serviceConnection = null
        playbackService?.stopSelf()
        playbackService = null
    }

    override fun onStop() {
        super.onStop()
        val isInPIPMode = resolveIsInPipOnStop()
        if (dismissPlayerIfPipClosed(isInPIPMode)) {
            binding.playerControls.root.removeCallbacks(updateProgressAction)
            return
        }
        player?.let { player ->
            if (playbackService != null) {
                savePosition()
                val isInteractive = (requireContext().getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
                if ((!isInPIPMode && isInteractive && requireContext().prefs().getBoolean(C.PLAYER_BACKGROUND_AUDIO, true))
                    || (!isInPIPMode && !isInteractive && requireContext().prefs().getBoolean(C.PLAYER_BACKGROUND_AUDIO_LOCKED, true))
                    || (isInPIPMode && isInteractive && requireContext().prefs().getBoolean(C.PLAYER_BACKGROUND_AUDIO_PIP_CLOSED, false))
                    || (isInPIPMode && !isInteractive && requireContext().prefs().getBoolean(C.PLAYER_BACKGROUND_AUDIO_PIP_LOCKED, true))) {
                    if (player.isPlaying && viewModel.quality?.name != AUDIO_ONLY_QUALITY) {
                        viewModel.restoreQuality = true
                        viewModel.previousQuality = viewModel.quality
                        viewModel.quality = viewModel.qualities?.find { it.name == AUDIO_ONLY_QUALITY }
                        viewModel.quality?.let { quality ->
                            if (requireContext().prefs().getBoolean(C.PLAYER_DISABLE_BACKGROUND_VIDEO, true)) {
                                player.setDisplay(null)
                                binding.playerSurface.visibility = View.GONE
                            }
                            if (requireContext().prefs().getBoolean(C.PLAYER_USE_BACKGROUND_AUDIO_TRACK, false)) {
                                quality.url?.let { url ->
                                    val position = player.currentPosition.toLong()
                                    player.reset()
                                    if (playbackService?.offlineVideoId != null) {
                                        player.setDataSource(requireContext(), url.toUri())
                                    } else {
                                        player.setDataSource(url)
                                    }
                                    playbackService?.seekPosition = position
                                    player.prepareAsync()
                                }
                            }
                        }
                    }
                } else {
                    viewModel.resume = player.isPlaying
                    player.pause()
                    playbackService?.updatePlayingState()
                    updatePlayingState()
                }
                playbackService?.setSleepTimer((activity as? MainActivity)?.getSleepTimerTimeLeft() ?: 0)
            }
        }
        binding.playerControls.root.removeCallbacks(updateProgressAction)
        playbackService?.preparedListener = null
        playbackService?.seekCompleteListener = null
        playbackService?.completionListener = null
        playbackService?.infoListener = null
        playbackService?.videoSizeListener = null
        playbackService?.errorListener = null
        playbackService?.pauseListener = null
        playbackService?.speedListener = null
        surfaceHolderCallback?.let { binding.playerSurface.holder.removeCallback(it) }
        surfaceHolderCallback = null
        serviceConnection?.let { runCatching { requireContext().unbindService(it) } }
        serviceConnection = null
    }

    override fun onNetworkRestored() {
        if (isResumed) {
            if (videoType == STREAM) {
                restartPlayer()
            } else if (videoType != OFFLINE_VIDEO && !isLocalReplay()) {
                val position = player?.currentPosition?.toLong()
                playbackService?.seekPosition = position
                player?.prepareAsync()
            }
        }
    }

    override fun onNetworkLost() {
        if (videoType != STREAM && videoType != OFFLINE_VIDEO && isResumed && !isLocalReplay()) {
            player?.stop()
            playbackService?.updatePlayingState()
            updatePlayingState()
        }
    }

    companion object {
        fun newInstance(item: Stream): MediaPlayerFragment {
            return MediaPlayerFragment().apply {
                arguments = getStreamArguments(item)
            }
        }

        fun newInstance(item: Video, offset: Long?, ignoreSavedPosition: Boolean): MediaPlayerFragment {
            return MediaPlayerFragment().apply {
                arguments = getVideoArguments(item, offset, ignoreSavedPosition)
            }
        }

        fun newInstance(item: Clip): MediaPlayerFragment {
            return MediaPlayerFragment().apply {
                arguments = getClipArguments(item)
            }
        }

        fun newInstance(item: OfflineVideo): MediaPlayerFragment {
            return MediaPlayerFragment().apply {
                arguments = getOfflineVideoArguments(item)
            }
        }
    }
}
