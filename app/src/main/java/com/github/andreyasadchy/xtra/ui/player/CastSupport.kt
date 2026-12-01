package com.github.andreyasadchy.xtra.ui.player

import androidx.media3.common.MediaItem
import androidx.media3.common.Player

// Shared Cast seams. Only CastSdk and the classes it creates use the Google Cast SDK.

/** A route change between the phone and a receiver, as Media3's Cast player reports it. */
internal fun interface CastTransfer {
    fun transferState(source: Player, target: Player)
}

/** Loads an item on the receiver; see [CastReceiverLoad.start]. Returns a cancel action. */
internal typealias ReceiverLoader = (Player, MediaItem, () -> Boolean, () -> Unit, () -> Unit) -> (() -> Unit)

/** The player's Cast button and the route dialog it owns. */
internal interface CastButton {
    fun dismissDialog()
    fun setVisible(visible: Boolean)
    fun dispose()
}

/** "Casting to <device>" above the bottom navigation; see CastStripController in the full build. */
internal interface CastStrip {
    /** Shown only while this is true (no player screen is open) and a Cast session exists. */
    fun setAllowed(allowed: Boolean)
}

/** The Settings row that stops an existing Cast session. */
internal interface CastSessionControl {
    fun start()
    fun stop()
}
