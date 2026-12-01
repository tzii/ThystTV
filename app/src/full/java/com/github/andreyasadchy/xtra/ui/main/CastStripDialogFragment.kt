package com.github.andreyasadchy.xtra.ui.main

import android.content.Context
import android.os.Bundle
import android.view.View
import androidx.mediarouter.app.MediaRouteControllerDialog
import androidx.mediarouter.app.MediaRouteControllerDialogFragment
import com.github.andreyasadchy.xtra.ui.player.PlaybackSessionOwner
import com.google.android.gms.cast.framework.CastContext

/**
 * The Cast dialog the strip opens. MediaRouter's own Stop casting and Disconnect only unselect
 * the route: with no player open, the playback service still owns the stream, and Media3 hands
 * it back to the phone, which plays it with no screen (Disconnect also leaves the TV playing).
 * Here both stop the way the strip's Stop does: the TV stops and nothing plays on the phone.
 */
internal class CastStripDialogFragment : MediaRouteControllerDialogFragment() {
    override fun onCreateControllerDialog(context: Context, savedInstanceState: Bundle?): MediaRouteControllerDialog =
        object : MediaRouteControllerDialog(context) {
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                // MediaRouteControllerDialog's Stop casting (button1) and Disconnect (button2).
                for (id in intArrayOf(android.R.id.button1, android.R.id.button2)) {
                    findViewById<View>(id)?.setOnClickListener {
                        stopCasting()
                        dismiss()
                    }
                }
            }
        }

    private fun stopCasting() {
        if (PlaybackSessionOwner.stopCasting()) return
        // No playback service: only the session is left to end.
        try {
            @Suppress("DEPRECATION")
            CastContext.getSharedInstance()?.sessionManager?.endCurrentSession(true)
        } catch (_: RuntimeException) {
        }
    }
}
