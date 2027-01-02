package com.github.andreyasadchy.xtra.ui.player

import android.content.SharedPreferences
import androidx.annotation.MainThread
import androidx.core.content.edit
import androidx.media3.common.DeviceInfo
import androidx.media3.common.Player
import com.github.andreyasadchy.xtra.repository.VodPositionOwner
import com.github.andreyasadchy.xtra.util.C
import java.lang.ref.WeakReference

/** The service owns this reference; it survives activity/fragment recreation. */
@MainThread
internal object PlaybackSessionOwner {
    private var owner: WeakReference<Player>? = null
    private var bridge: WeakReference<PlayerCastBridge>? = null
    private var castStopper: (() -> Unit)? = null
    private var confirmOwner: ((String, VodPositionOwner) -> Unit)? = null
    private var offeredOwner: Pair<String, VodPositionOwner>? = null
    private var stoppedRequest: String? = null
    @Volatile
    private var taskRemoved: Boolean = false

    fun register(
        player: Player,
        castBridge: PlayerCastBridge? = null,
        stopCasting: (() -> Unit)? = null,
        confirmVodOwner: ((String, VodPositionOwner) -> Unit)? = null,
    ) {
        owner = WeakReference(player)
        bridge = castBridge?.let(::WeakReference)
        castStopper = stopCasting
        confirmOwner = confirmVodOwner
    }

    fun unregister(player: Player) {
        if (owner?.get() === player) {
            owner = null
            bridge = null
            castStopper = null
            confirmOwner = null
        }
    }

    /**
     * Leaves the viewer for the service to collect when it accepts [request]. The screen can stop
     * before that result returns, and background playback must still know whose position it saves.
     */
    fun offerVodOwner(request: String, owner: VodPositionOwner?) {
        offeredOwner = owner?.let { request to it }
    }

    fun takeVodOwner(request: String?): VodPositionOwner? {
        val offered = offeredOwner?.takeIf { it.first == request } ?: return null
        offeredOwner = null
        return offered.second
    }

    /** In-process only. Never put the account identity into public MediaSession metadata. */
    fun confirmVodOwner(request: String, verified: VodPositionOwner) {
        confirmOwner?.invoke(request, verified)
    }

    fun markTaskRemoved() {
        taskRemoved = true
    }

    fun clearTaskRemoved() {
        taskRemoved = false
    }

    val wasTaskRemoved: Boolean
        get() = taskRemoved

    fun consumeTaskRemovedIfStale(hasLiveService: Boolean): Boolean {
        val removed = taskRemoved
        if (removed && !hasLiveService) {
            taskRemoved = false
        }
        return removed
    }

    fun hasMedia(): Boolean = owner?.get()?.let {
        it.currentMediaItem != null || bridge?.get()?.handoff?.hasPendingSource == true
    } == true

    fun hasRemoteMedia(): Boolean = owner?.get()?.let {
        hasMedia() && it.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
    } == true

    fun retainCurrentReceiver() {
        if (hasRemoteMedia()) bridge?.get()?.handoff?.retainReceiverOnly()
    }

    /**
     * Stops casting from outside the player (Settings): the playback service clears the receiver
     * and its own media before the session ends. False when no service runs.
     */
    fun stopCasting(): Boolean = castStopper?.let { it(); true } == true

    /**
     * The service stopped [request] because the user stopped casting outside the player. It is
     * kept in [prefs] too: a screen restored after process death still has its request.
     */
    fun sourceStopped(request: String, prefs: SharedPreferences? = null) {
        stoppedRequest = request
        prefs?.edit { putString(C.CAST_STOPPED_SOURCE, request) }
    }

    /** A screen whose source was stopped this way closes instead of restarting it. */
    fun wasStopped(request: String?, prefs: SharedPreferences? = null): Boolean = request != null &&
        (request == stoppedRequest || request == prefs?.getString(C.CAST_STOPPED_SOURCE, null))
}
