package com.github.andreyasadchy.xtra.ui.danmaku

import android.content.SharedPreferences
import android.view.View
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import com.github.andreyasadchy.xtra.ui.chat.ChatDisplayFilter
import com.github.andreyasadchy.xtra.ui.chat.ChatMessageStore
import com.github.andreyasadchy.xtra.util.C

/**
 * Pure visibility/activation policy for the scrolling Danmaku overlay.
 *
 * Every gate is explicit so the overlay stays completely dormant when disabled, minimized,
 * in PiP, audio/chat-only, casting remotely, backgrounded, or when Spoiler Shield protects
 * the active channel/category.
 */
internal data class DanmakuEligibility(
    val settingEnabled: Boolean = false,
    val chatDisabled: Boolean = false,
    val hasChat: Boolean = false,
    val screenVisible: Boolean = false,
    val minimized: Boolean = false,
    val inPictureInPicture: Boolean = false,
    val audioOrChatOnly: Boolean = false,
    val remotePlayback: Boolean = false,
    val spoilerProtected: Boolean = false,
) {
    val shouldRender: Boolean
        get() = settingEnabled &&
            !chatDisabled &&
            hasChat &&
            screenVisible &&
            !minimized &&
            !inPictureInPicture &&
            !audioOrChatOnly &&
            !remotePlayback &&
            !spoilerProtected

    /** Whether quick toggle controls (More menu / player bar) should be offered. */
    val toggleAvailable: Boolean
        get() = !chatDisabled && hasChat && !audioOrChatOnly && !remotePlayback
}

/**
 * Pure batch processor for [ChatMessageStore.Change] updates feeding Danmaku.
 *
 * - [ChatMessageStore.Change.Prepended] (historical recent chat loaded on join) is ignored.
 * - [ChatMessageStore.Change.Cleared] clears active scrolling comments and suppresses an
 *   immediate same-batch backfill append (such as [LiveChatReplay]'s 50-message seek history).
 * - [ChatMessageStore.Change.Appended] caps single-batch intake to [maxBatchIntake] newest items
 *   so VOD seek catch-up bursts never flood the screen.
 */
internal object DanmakuBatchRouter {
    const val DEFAULT_MAX_BATCH_INTAKE = 16

    data class BatchAction(
        val shouldClear: Boolean,
        val messagesToEnqueue: List<ChatMessage>,
    )

    fun route(
        changes: List<ChatMessageStore.Change>,
        maxBatchIntake: Int = DEFAULT_MAX_BATCH_INTAKE,
    ): BatchAction {
        if (changes.isEmpty()) return BatchAction(shouldClear = false, messagesToEnqueue = emptyList())
        var cleared = false
        var suppressNextAppend = false
        val collected = ArrayList<ChatMessage>()
        for (change in changes) {
            when (change) {
                is ChatMessageStore.Change.Cleared -> {
                    cleared = true
                    suppressNextAppend = true
                    collected.clear()
                }
                is ChatMessageStore.Change.Prepended -> {
                    // Historical backfill prepended above the visible list; never scroll as live Danmaku.
                }
                is ChatMessageStore.Change.Appended -> {
                    if (suppressNextAppend) {
                        // A same-batch append right after Clear is a replay history backfill (e.g. LiveChatReplay).
                        suppressNextAppend = false
                    } else {
                        collected.addAll(change.messages)
                    }
                }
            }
        }
        val capped = if (collected.size > maxBatchIntake) {
            collected.subList(collected.size - maxBatchIntake, collected.size)
        } else {
            collected
        }
        return BatchAction(shouldClear = cleared, messagesToEnqueue = capped)
    }
}

/**
 * Read-only emote lookup bridge supplied by [com.github.andreyasadchy.xtra.ui.chat.ChatFragment]
 * only while Danmaku is actively rendering.
 */
internal interface DanmakuChatSource {
    val chatUrl: String?
    fun setMessageListener(listener: ((List<ChatMessageStore.Change>) -> Unit)?)
    fun lookupLocalTwitchEmotes(): Map<String, TwitchEmote>
    fun lookupThirdPartyEmote(word: String): Emote?
    fun lookupPersonalEmote(userId: String, word: String): Emote?
    fun getLocalEmoteBytes(chatUrl: String, localData: Pair<Long, Int>): ByteArray?
}

/**
 * Owns Danmaku overlay lifecycle, preference observation, chat subscription, and playback sync.
 *
 * When Danmaku is disabled (the default), no message listener is attached to chat and the overlay
 * view stays [View.GONE] with zero allocations.
 */
internal class DanmakuController(
    private val overlayView: DanmakuOverlayView,
    private val prefs: SharedPreferences,
    private val onStateChanged: (UiState) -> Unit = {},
) {
    data class UiState(
        val toggleAvailable: Boolean,
        val enabled: Boolean,
        val rendering: Boolean,
        val spoilerProtected: Boolean,
    )

    private var settings: DanmakuSettings = DanmakuSettings.read(prefs)
    private var filter: ChatDisplayFilter = readFilter()
    private var emoteQuality: String = prefs.getString(C.CHAT_IMAGE_QUALITY, "4") ?: "4"

    private var eligibility = DanmakuEligibility(
        settingEnabled = settings.enabled,
        chatDisabled = prefs.getBoolean(C.CHAT_DISABLE, false),
    )

    private var chatSource: DanmakuChatSource? = null
    private var currentStreamKey: String? = null
    private var subscribedSource: DanmakuChatSource? = null
    private var playbackPlaying: Boolean = true
    private var playbackSpeed: Float = 1.0f
    private var renderingActive: Boolean = false
    private var released: Boolean = false
    private var lastUiState: UiState? = null

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (released) return@OnSharedPreferenceChangeListener
        if (key == null || key in DanmakuSettings.SETTINGS_KEYS) {
            settings = DanmakuSettings.read(prefs)
            eligibility = eligibility.copy(settingEnabled = settings.enabled)
            if (renderingActive && settings.enabled) {
                overlayView.configure(settings)
            }
            syncState()
        }
        if (key == null || key == C.CHAT_DISABLE) {
            eligibility = eligibility.copy(chatDisabled = prefs.getBoolean(C.CHAT_DISABLE, false))
            syncState()
        }
        if (key == null || key == C.CHAT_FILTER_USERS || key == C.CHAT_FILTER_PHRASES) {
            filter = readFilter()
        }
        if (key == null || key == C.CHAT_IMAGE_QUALITY) {
            emoteQuality = prefs.getString(C.CHAT_IMAGE_QUALITY, "4") ?: "4"
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        overlayView.visibility = View.GONE
        syncState()
    }

    fun isEnabled(): Boolean = settings.enabled

    fun isToggleAvailable(): Boolean = eligibility.toggleAvailable

    fun isSpoilerProtected(): Boolean = eligibility.spoilerProtected

    fun toggleEnabled(): Boolean {
        if (released) return false
        val next = !settings.enabled
        prefs.edit { putBoolean(C.DANMAKU_ENABLED, next) }
        // Apply immediately in case listener dispatch is synchronous or tests inspect right away.
        if (settings.enabled != next) {
            settings = settings.copy(enabled = next)
            eligibility = eligibility.copy(settingEnabled = next)
            syncState()
        }
        return next
    }

    fun bindChat(source: DanmakuChatSource?, streamKey: String?) {
        if (released) return
        val streamChanged = currentStreamKey != null && streamKey != null && currentStreamKey != streamKey
        val sourceChanged = chatSource !== source
        if (sourceChanged) {
            unsubscribeChat()
        }
        chatSource = source
        currentStreamKey = streamKey
        eligibility = eligibility.copy(hasChat = source != null)
        if (streamChanged) {
            overlayView.clear()
        }
        if (renderingActive && source != null) {
            overlayView.setLocalEmoteBytesProvider(source::getLocalEmoteBytes)
        }
        syncState()
    }

    fun setScreenVisible(visible: Boolean) {
        if (released || eligibility.screenVisible == visible) return
        eligibility = eligibility.copy(screenVisible = visible)
        syncState()
    }

    fun setMinimized(minimized: Boolean) {
        if (released || eligibility.minimized == minimized) return
        eligibility = eligibility.copy(minimized = minimized)
        syncState()
    }

    fun setInPictureInPicture(inPip: Boolean) {
        if (released || eligibility.inPictureInPicture == inPip) return
        eligibility = eligibility.copy(inPictureInPicture = inPip)
        syncState()
    }

    fun setAudioOrChatOnly(audioOrChatOnly: Boolean) {
        if (released || eligibility.audioOrChatOnly == audioOrChatOnly) return
        eligibility = eligibility.copy(audioOrChatOnly = audioOrChatOnly)
        syncState()
    }

    fun setRemotePlayback(remote: Boolean) {
        if (released || eligibility.remotePlayback == remote) return
        eligibility = eligibility.copy(remotePlayback = remote)
        syncState()
    }

    fun setSpoilerProtected(protected: Boolean) {
        if (released || eligibility.spoilerProtected == protected) return
        eligibility = eligibility.copy(spoilerProtected = protected)
        syncState()
    }

    fun setTopInsetPx(insetPx: Int) {
        if (released) return
        overlayView.setTopInsetPx(insetPx)
    }

    fun setPlaybackPlaying(playing: Boolean) {
        if (released || playbackPlaying == playing) return
        playbackPlaying = playing
        if (renderingActive) {
            overlayView.setPlaybackPaused(!playing)
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        if (released) return
        playbackSpeed = speed
        if (renderingActive) {
            overlayView.setPlaybackSpeed(speed)
        }
    }

    fun onSeek() {
        if (released) return
        if (renderingActive) {
            overlayView.clear()
        }
    }

    fun clear() {
        if (released) return
        overlayView.clear()
    }

    fun release() {
        if (released) return
        released = true
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        unsubscribeChat()
        chatSource = null
        renderingActive = false
        overlayView.visibility = View.GONE
        overlayView.release()
    }

    private fun syncState() {
        if (released) return
        val shouldRender = eligibility.shouldRender
        if (shouldRender) {
            if (!renderingActive) {
                renderingActive = true
                overlayView.visibility = View.VISIBLE
                overlayView.configure(settings, chatSource?.let { src -> src::getLocalEmoteBytes })
                overlayView.setPlaybackSpeed(playbackSpeed)
                overlayView.setPlaybackPaused(!playbackPlaying)
            }
            subscribeChat()
        } else {
            unsubscribeChat()
            if (!settings.enabled) {
                // Toggled off: release emote cache, loader, scheduler, and active/pending bitmaps.
                renderingActive = false
                overlayView.visibility = View.GONE
                if (overlayView.isOverlayInitialized) {
                    overlayView.release()
                }
            } else if (renderingActive) {
                renderingActive = false
                overlayView.clear()
                overlayView.visibility = View.GONE
            }
        }

        val state = UiState(
            toggleAvailable = eligibility.toggleAvailable,
            enabled = settings.enabled,
            rendering = renderingActive,
            spoilerProtected = eligibility.spoilerProtected,
        )
        if (state != lastUiState) {
            lastUiState = state
            onStateChanged(state)
        }
    }

    private fun subscribeChat() {
        val source = chatSource ?: return
        if (subscribedSource === source) return
        unsubscribeChat()
        source.setMessageListener(::onChatChanges)
        subscribedSource = source
    }

    private fun unsubscribeChat() {
        subscribedSource?.setMessageListener(null)
        subscribedSource = null
    }

    internal fun onChatChanges(changes: List<ChatMessageStore.Change>) {
        if (released || !renderingActive) return
        val source = chatSource ?: return
        val action = DanmakuBatchRouter.route(changes)
        if (action.shouldClear) {
            overlayView.clear()
        }
        if (action.messagesToEnqueue.isEmpty() || !playbackPlaying) return

        val showEmotes = settings.showEmotes
        val localTwitch = if (showEmotes) source.lookupLocalTwitchEmotes() else emptyMap()
        val currentFilter = filter
        val currentQuality = emoteQuality
        val showUsernames = settings.showUsernames
        val chatUrl = source.chatUrl

        for (chatMessage in action.messagesToEnqueue) {
            val danmaku = DanmakuMessageConverter.convert(
                message = chatMessage,
                filter = currentFilter,
                showEmotes = showEmotes,
                showUsernames = showUsernames,
                emoteQuality = currentQuality,
                localTwitchEmotesById = localTwitch,
                thirdPartyEmoteLookup = source::lookupThirdPartyEmote,
                personalEmoteLookup = source::lookupPersonalEmote,
                chatUrl = chatUrl,
            ) ?: continue
            overlayView.enqueueMessage(danmaku)
        }
    }

    private fun readFilter(): ChatDisplayFilter = ChatDisplayFilter(
        prefs.getString(C.CHAT_FILTER_USERS, null),
        prefs.getString(C.CHAT_FILTER_PHRASES, null),
    )
}
