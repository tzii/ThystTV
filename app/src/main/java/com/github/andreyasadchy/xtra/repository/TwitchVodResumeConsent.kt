package com.github.andreyasadchy.xtra.repository

import android.content.SharedPreferences
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.util.C

/** Store consent beside the account, outside the settings XML that users can import. */
internal class TwitchVodResumeConsent(private val accounts: SharedPreferences) {
    private fun isCurrent(accountId: String): Boolean =
        accountId.isNotBlank() && accounts.getString(C.USER_ID, null) == accountId

    fun canRead(accountId: String): Boolean =
        isCurrent(accountId) && accounts.getString(C.PLAYER_TWITCH_VOD_RESUME, null) == accountId

    fun canWrite(accountId: String): Boolean =
        canRead(accountId) && accounts.getBoolean(C.PLAYER_TWITCH_VOD_RESUME_WRITE, false)

    fun setSync(accountId: String, enabled: Boolean): Boolean {
        if (!isCurrent(accountId)) return false
        accounts.edit {
            putString(C.PLAYER_TWITCH_VOD_RESUME, accountId.takeIf { enabled })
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
}
