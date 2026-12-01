package com.github.andreyasadchy.xtra.ui.player

import android.content.Context
import android.view.ViewStub
import androidx.fragment.app.FragmentActivity
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.preference.PreferenceScreen

/**
 * This build has no Google Cast SDK. [AVAILABLE] is false, so the player never enables Cast and
 * Settings hides its rows. The methods stay safe if something reaches them anyway.
 */
internal object CastSdk {
    const val AVAILABLE = false

    fun endCurrentSession() = Unit

    // PlayerCastBridge treats a failure here as "Cast unavailable" and keeps the local player.
    fun createPlayer(context: Context, local: ExoPlayer, transfer: CastTransfer): Player =
        throw UnsupportedOperationException("This build has no Google Cast")

    fun receiverLoader(): ReceiverLoader = { _, _, _, _, _ -> {} }

    fun createButton(stub: ViewStub): CastButton = object : CastButton {
        override fun dismissDialog() = Unit
        override fun setVisible(visible: Boolean) = Unit
        override fun dispose() = Unit
    }

    fun attachStopPreference(screen: PreferenceScreen): CastSessionControl = object : CastSessionControl {
        override fun start() = Unit
        override fun stop() = Unit
    }

    fun createStrip(activity: FragmentActivity, stub: ViewStub): CastStrip = object : CastStrip {
        override fun setAllowed(allowed: Boolean) = Unit
    }
}
