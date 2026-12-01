package com.github.andreyasadchy.xtra.ui.player

import android.content.Context
import android.view.ViewStub
import androidx.fragment.app.FragmentActivity
import androidx.annotation.OptIn
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.RemoteCastPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.preference.PreferenceScreen
import com.github.andreyasadchy.xtra.ui.main.CastStripController
import com.github.andreyasadchy.xtra.ui.settings.CastSessionPreference
import com.google.android.gms.cast.framework.CastContext

/**
 * Every Google Cast SDK entry point the shared player and settings code uses. Builds without
 * Cast provide a version of this object with [AVAILABLE] false. There, [endCurrentSession] and
 * [receiverLoader] still run for every local playback session (PlayerCastBridge calls them when
 * it is created and closed), so they must be no-ops, not errors. The other methods are reached
 * only when [AVAILABLE] is true.
 */
@OptIn(UnstableApi::class)
internal object CastSdk {
    const val AVAILABLE = true

    fun endCurrentSession() {
        // This accessor does not initialize Cast for default-off playback.
        @Suppress("DEPRECATION")
        CastContext.getSharedInstance()?.sessionManager?.endCurrentSession(true)
    }

    fun createPlayer(context: Context, local: ExoPlayer, transfer: CastTransfer): Player =
        CastPlayer.Builder(context).setLocalPlayer(local)
            .setRemotePlayer(RemoteCastPlayer.Builder(context)
                .setMediaItemConverter(CastReceiverMediaItemConverter())
                .setSeekBackIncrementMs(local.seekBackIncrement)
                .setSeekForwardIncrementMs(local.seekForwardIncrement).build())
            .setTransferCallback { source, target -> transfer.transferState(source, target) }.build()

    fun receiverLoader(): ReceiverLoader = CastReceiverLoad(client = {
        @Suppress("DEPRECATION")
        CastContext.getSharedInstance()?.sessionManager?.currentCastSession?.remoteMediaClient
    })::start

    fun createButton(stub: ViewStub): CastButton = PlayerCastUi(stub)

    fun attachStopPreference(screen: PreferenceScreen): CastSessionControl = CastSessionPreference.attach(screen)

    fun createStrip(activity: FragmentActivity, stub: ViewStub): CastStrip = CastStripController(activity, stub)
}
