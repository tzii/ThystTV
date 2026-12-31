package com.github.andreyasadchy.xtra.repository

import android.content.SharedPreferences
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.util.C

/** A playback source can attest to local saves only for its original viewer and recording. */
internal class VodPositionOwner(
    val accountId: String,
    val videoId: Long,
    private val consent: TwitchVodResumeConsent,
) {
    fun currentFor(id: Long): VodPositionOwner? = takeIf { id == videoId && consent.canRead(accountId) }

    fun remember(id: Long, positionMs: Long) {
        if (id == videoId) consent.rememberSave(accountId, id.toString(), positionMs)
    }
}

/** Store consent beside the account, outside the settings XML that users can import. */
internal class TwitchVodResumeConsent(private val accounts: SharedPreferences) {
    private fun isCurrent(accountId: String): Boolean =
        accountId.isNotBlank() && accounts.getString(C.USER_ID, null) == accountId

    fun canRead(accountId: String): Boolean =
        isCurrent(accountId) && accounts.getString(C.PLAYER_TWITCH_VOD_RESUME, null) == accountId

    fun canWrite(accountId: String): Boolean =
        canRead(accountId) && accounts.getBoolean(C.PLAYER_TWITCH_VOD_RESUME_WRITE, false)

    /**
     * Room's position is shared by all viewers. A session starting ahead of Twitch must
     * have a matching local save from this account. Never grant ownership just by opening
     * a video. Positions already covered by this viewer's read cannot be uploaded again.
     */
    fun ownsStart(accountId: String, videoId: String, startMs: Long?, remoteSeconds: Long?): Boolean {
        if (startMs == null || startMs < 0 || !canRead(accountId)) return false
        if (startMs == 0L || (remoteSeconds != null && startMs / 1000L <= remoteSeconds)) return true
        return "$accountId:$videoId:$startMs" in checkpoints()
    }

    /** Only a session with a verified start can vouch for a later local save. */
    fun rememberSave(accountId: String, videoId: String, positionMs: Long) {
        // This is local evidence only. Uploads still require separate write consent.
        if (!canRead(accountId) || positionMs <= 0L) return
        val prefix = "$accountId:$videoId:"
        val recent = checkpoints().filterNot { it.startsWith(prefix) }.takeLast(ContinueWatchingStore.MAX_ENTRIES - 1)
        accounts.edit { putString(CHECKPOINTS, (recent + "$prefix$positionMs").joinToString("\n")) }
    }

    fun forgetSave(accountId: String, videoId: String) {
        val remaining = checkpoints().filterNot { it.startsWith("$accountId:$videoId:") }
        accounts.edit { putString(CHECKPOINTS, remaining.takeIf { it.isNotEmpty() }?.joinToString("\n")) }
    }

    private fun checkpoints() = accounts.getString(CHECKPOINTS, null)?.lines().orEmpty()

    fun setSync(accountId: String, enabled: Boolean): Boolean {
        if (!isCurrent(accountId)) return false
        accounts.edit {
            putString(C.PLAYER_TWITCH_VOD_RESUME, accountId.takeIf { enabled })
            remove(CHECKPOINTS)
            // Each acceptance of the dialog grants read access only.
            remove(C.PLAYER_TWITCH_VOD_RESUME_WRITE)
        }
        return true
    }

    fun setWrite(accountId: String, enabled: Boolean): Boolean {
        if (!canRead(accountId)) return false
        accounts.edit { putBoolean(C.PLAYER_TWITCH_VOD_RESUME_WRITE, enabled) }
        return true
    }

    companion object {
        const val CHECKPOINTS = "twitch_vod_resume_checkpoints"
    }
}
