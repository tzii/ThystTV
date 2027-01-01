package com.github.andreyasadchy.xtra.repository

import android.content.SharedPreferences
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.util.C

/**
 * A playback source can attest to local saves only for its original viewer and recording.
 * [originMs] is where this viewer's own playback began, or zero once that start is verified.
 * An unverified owner still records its saves, so a Twitch read that finishes after the screen
 * or process is gone can be replaced by the next one.
 */
internal class VodPositionOwner(
    val accountId: String,
    val videoId: Long,
    private val consent: TwitchVodResumeConsent,
    val originMs: Long = 0L,
) {
    val verified: Boolean get() = originMs == 0L

    fun currentFor(id: Long): VodPositionOwner? = takeIf { id == videoId && consent.canRead(accountId) }

    fun remember(id: Long, positionMs: Long) {
        if (id == videoId) consent.rememberSave(accountId, id.toString(), positionMs, originMs)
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
     * a video.
     *
     * Returns where this viewer's playback leading up to [startMs] began. Zero means verified.
     * Without a matching save it is [startMs] itself, which proves nothing on its own.
     */
    fun originOf(accountId: String, videoId: String, startMs: Long): Long {
        val prefix = "$accountId:$videoId:$startMs:"
        return checkpoints().firstOrNull { it.startsWith(prefix) }?.substringAfterLast(':')?.toLongOrNull() ?: startMs
    }

    /** A save vouches for itself only once Twitch's history for this viewer covers its [originMs]. */
    fun rememberSave(accountId: String, videoId: String, positionMs: Long, originMs: Long = 0L) {
        // This is local evidence only. Uploads still require separate write consent.
        if (!canRead(accountId) || positionMs <= 0L) return
        val prefix = "$accountId:$videoId:"
        val recent = checkpoints().filterNot { it.startsWith(prefix) }.takeLast(ContinueWatchingStore.MAX_ENTRIES - 1)
        accounts.edit { putString(CHECKPOINTS, (recent + "$prefix$positionMs:$originMs").joinToString("\n")) }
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
        /** Positions already covered by this viewer's Twitch history cannot be uploaded again. */
        fun coversOrigin(originMs: Long, remoteSeconds: Long?): Boolean =
            originMs == 0L || (remoteSeconds != null && originMs / 1000L <= remoteSeconds)

        const val CHECKPOINTS = "twitch_vod_resume_checkpoints"
    }
}
