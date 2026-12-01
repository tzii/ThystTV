package com.github.andreyasadchy.xtra.ui.main

import android.content.Context
import android.view.View
import android.view.ViewStub
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.mediarouter.app.MediaRouteButton
import androidx.mediarouter.app.MediaRouteChooserDialogFragment
import androidx.mediarouter.app.MediaRouteControllerDialogFragment
import androidx.mediarouter.app.MediaRouteDialogFactory
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.player.CastStrip
import com.github.andreyasadchy.xtra.ui.player.PlaybackSessionOwner
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManager
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient

/**
 * "Casting to <device>" above the bottom navigation while a Cast session is alive and no player
 * screen is open: after Keep casting after closing the app, or after Cancel on a VoD offer. The
 * player covers every other case with its minimized "Playing on your Cast device". Stop ends the
 * session the way Settings does; tapping the strip opens the Cast controller dialog, whose own
 * stop buttons do the same ([CastStripDialogFragment]).
 *
 * It watches an existing session only, from start to stop of the activity; it never initializes
 * Cast, so nothing is inflated for users who don't cast.
 */
internal class CastStripController(
    private val activity: FragmentActivity,
    private val stub: ViewStub,
    private val existingManager: () -> SessionManager? = {
        @Suppress("DEPRECATION")
        CastContext.getSharedInstance()?.sessionManager
    },
    private val stopCasting: () -> Boolean = PlaybackSessionOwner::stopCasting,
    private val setUpButton: (Context, MediaRouteButton) -> Unit = CastButtonFactory::setUpMediaRouteButton,
) : CastStrip, DefaultLifecycleObserver {
    private var strip: View? = null
    private var manager: SessionManager? = null
    private var session: CastSession? = null
    private var allowed = false
    private var dialog: DialogFragment? = null

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, id: String) = refresh()
        override fun onSessionResumed(session: CastSession, suspended: Boolean) = refresh()
        override fun onSessionSuspended(session: CastSession, reason: Int) = refresh()
        override fun onSessionStarting(session: CastSession) = Unit
        override fun onSessionResuming(session: CastSession, id: String) = Unit
        override fun onSessionEnding(session: CastSession) = Unit
        override fun onSessionEnded(session: CastSession, error: Int) = refresh()
        override fun onSessionStartFailed(session: CastSession, error: Int) = refresh()
        override fun onSessionResumeFailed(session: CastSession, error: Int) = refresh()
    }

    private val mediaCallback = object : RemoteMediaClient.Callback() {
        override fun onMetadataUpdated() = refresh()
        override fun onStatusUpdated() = refresh()
    }

    init {
        activity.lifecycle.addObserver(this)
    }

    override fun setAllowed(allowed: Boolean) {
        if (this.allowed == allowed) return
        this.allowed = allowed
        refresh()
    }

    override fun onStart(owner: LifecycleOwner) {
        manager = try { existingManager() } catch (_: RuntimeException) { null }
        manager?.addSessionManagerListener(sessionListener, CastSession::class.java)
        refresh()
    }

    override fun onStop(owner: LifecycleOwner) {
        dismissDialog()
        manager?.removeSessionManagerListener(sessionListener, CastSession::class.java)
        manager = null
        watch(null)
    }

    private fun refresh() {
        val current = manager?.currentCastSession?.takeIf { it.isConnected }
        watch(current)
        if (current == null || !allowed) {
            dismissDialog()
            strip?.isVisible = false
            return
        }
        val view = strip ?: inflate() ?: return
        val device = current.castDevice?.friendlyName?.takeIf { it.isNotBlank() }
        view.findViewById<TextView>(R.id.castStripDevice).text =
            device?.let { activity.getString(R.string.cast_strip_device, it) } ?: activity.getString(R.string.cast_strip_device_unknown)
        val metadata = current.remoteMediaClient?.mediaInfo?.metadata
        val media = listOfNotNull(metadata?.getString(MediaMetadata.KEY_ARTIST), metadata?.getString(MediaMetadata.KEY_TITLE))
            .filter { it.isNotBlank() }.joinToString(" · ")
        view.findViewById<TextView>(R.id.castStripMedia).apply {
            text = media
            isVisible = media.isNotEmpty()
        }
        view.isVisible = true
    }

    /** Follows the receiver's media for the second line. */
    private fun watch(newSession: CastSession?) {
        if (newSession === session) return
        session?.remoteMediaClient?.unregisterCallback(mediaCallback)
        session = newSession
        newSession?.remoteMediaClient?.registerCallback(mediaCallback)
    }

    private fun inflate(): View? {
        val view = try { stub.inflate() } catch (_: RuntimeException) { return null }
        strip = view
        val button = view.findViewById<MediaRouteButton>(R.id.castStripButton)
        try {
            setUpButton(activity, button)
        } catch (_: RuntimeException) {
            // The session's Cast context exists, so this is not expected; the strip still stops.
        }
        val factory = button.dialogFactory
        button.dialogFactory = object : MediaRouteDialogFactory() {
            override fun onCreateChooserDialogFragment(): MediaRouteChooserDialogFragment =
                factory.onCreateChooserDialogFragment().also { dialog = it }
            override fun onCreateControllerDialogFragment(): MediaRouteControllerDialogFragment =
                CastStripDialogFragment().also { dialog = it }
        }
        // The whole strip opens the same dialog as its Cast icon.
        view.setOnClickListener { button.performClick() }
        view.findViewById<View>(R.id.castStripStop).setOnClickListener {
            dismissDialog()
            // The playback service clears the receiver before the session ends; without one,
            // only the session is left to end.
            if (!stopCasting()) manager?.endCurrentSession(true)
            view.isVisible = false
        }
        // The activity's insets listener gives the strip the navigation bar's side margins.
        ViewCompat.requestApplyInsets(view.rootView)
        return view
    }

    private fun dismissDialog() {
        dialog?.dismissAllowingStateLoss()
        dialog = null
        // One the fragment manager restored when the activity was recreated (not on rotation,
        // which MainActivity handles itself); the player's own Cast dialog is a different class.
        activity.supportFragmentManager.fragments.filterIsInstance<CastStripDialogFragment>()
            .forEach { it.dismissAllowingStateLoss() }
    }
}
