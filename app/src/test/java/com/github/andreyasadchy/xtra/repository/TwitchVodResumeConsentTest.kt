package com.github.andreyasadchy.xtra.repository

import android.app.Application
import android.content.Context
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.settings.PreferencesBackup
import com.github.andreyasadchy.xtra.util.C
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** Whether a session opened at [startMs] may upload, given this viewer's Twitch position. */
internal fun TwitchVodResumeConsent.ownsStart(accountId: String, videoId: String, startMs: Long, remoteSeconds: Long?) =
    canRead(accountId) && TwitchVodResumeConsent.coversOrigin(originOf(accountId, videoId, startMs), remoteSeconds)

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class TwitchVodResumeConsentTest {
    private val context = RuntimeEnvironment.getApplication()
    private val accounts = context.getSharedPreferences("accounts", Context.MODE_PRIVATE)
    private val consent = TwitchVodResumeConsent(accounts)

    @Test fun `re-enabling sync always starts read-only`() {
        accounts.edit().putString(C.USER_ID, "42").apply()
        assertFalse(consent.canRead("42"))
        assertFalse(consent.setWrite("42", true))
        assertTrue(consent.setSync("42", true))
        assertTrue(consent.canRead("42"))
        assertFalse(consent.canWrite("42"))
        assertTrue(consent.setWrite("42", true))
        assertTrue(TwitchVodResumeConsent(accounts).canWrite("42"))
        assertTrue(consent.setSync("42", false))
        assertFalse(consent.canRead("42"))
        assertFalse(consent.canWrite("42"))
        assertTrue(consent.setSync("42", true))
        assertFalse(consent.canWrite("42"))
    }

    @Test fun `signing out or switching accounts invalidates old requests and dialogs`() {
        accounts.edit().putString(C.USER_ID, "42").apply()
        consent.setSync("42", true)
        consent.setWrite("42", true)
        accounts.edit().remove(C.USER_ID).apply()
        assertFalse(consent.canRead("42"))
        assertFalse(consent.canWrite("42"))
        accounts.edit().putString(C.USER_ID, "99").apply()
        assertFalse(consent.canRead("99"))
        assertFalse(consent.canWrite("99"))
        assertFalse(consent.setSync("42", true))
        assertFalse(consent.setWrite("42", true))
        assertTrue(consent.setSync("99", true))
        assertFalse(consent.canWrite("99"))
    }

    @Test fun `only the exact local save of the opening viewer can start ahead of Twitch`() {
        accounts.edit().putString(C.USER_ID, "42").apply()
        consent.setSync("42", true)
        consent.setWrite("42", true)
        assertTrue(consent.ownsStart("42", "12", 0L, null))
        assertTrue(consent.ownsStart("42", "12", 20_999L, 20L))
        assertFalse(consent.ownsStart("42", "12", 900_000L, 20L))
        consent.rememberSave("42", "12", 900_000L)
        assertTrue(TwitchVodResumeConsent(accounts).ownsStart("42", "12", 900_000L, 20L))
        assertFalse(consent.ownsStart("42", "13", 900_000L, 20L))
        assertFalse(consent.ownsStart("42", "12", 900_001L, 20L))
        accounts.edit().putString(C.USER_ID, "99").apply()
        consent.setSync("99", true)
        consent.setWrite("99", true)
        consent.rememberSave("42", "12", 900_000L)
        assertFalse(consent.ownsStart("99", "12", 900_000L, 20L))
        consent.rememberSave("99", "12", 500_000L)
        assertTrue(consent.ownsStart("99", "12", 500_000L, null))
        val store = ContinueWatchingStore(accounts)
        store.add(ContinueWatchingEntry("99", 12L, 123L))
        store.remove("99", 12L)
        assertFalse(consent.ownsStart("99", "12", 500_000L, null))
        consent.rememberSave("99", "12", 500_000L)
        store.clear()
        assertFalse(consent.ownsStart("99", "12", 500_000L, null))
    }

    @Test fun `a local checkpoint survives background playback while uploads are disabled`() {
        accounts.edit().putString(C.USER_ID, "42").apply()
        consent.setSync("42", true)
        consent.setWrite("42", true)
        consent.rememberSave("42", "12", 35_000L)
        consent.setWrite("42", false)
        consent.rememberSave("42", "12", 95_137L)
        assertFalse(consent.canWrite("42"))
        assertTrue(consent.ownsStart("42", "12", 95_137L, 35L))
        assertFalse(consent.ownsStart("42", "12", 95_138L, 35L))
        consent.setSync("42", false)
        consent.rememberSave("42", "12", 100_000L)
        consent.setSync("42", true)
        assertFalse(consent.ownsStart("42", "12", 100_000L, 35L))
    }

    @Test fun `saves made before Twitch answered keep the origin a later read must cover`() {
        accounts.edit().putString(C.USER_ID, "42").apply()
        consent.setSync("42", true)
        // Opened at 35 s and played on while the read never finished.
        VodPositionOwner("42", 12L, consent, consent.originOf("42", "12", 35_000L)).remember(12L, 95_000L)
        assertFalse(consent.ownsStart("42", "12", 95_000L, null))
        assertFalse(consent.ownsStart("42", "12", 95_000L, 34L))
        assertTrue(consent.ownsStart("42", "12", 95_000L, 35L))
        // A second offline session continues the same chain instead of starting a new claim.
        VodPositionOwner("42", 12L, consent, consent.originOf("42", "12", 95_000L)).remember(12L, 150_000L)
        assertFalse(consent.ownsStart("42", "12", 150_000L, 34L))
        assertTrue(consent.ownsStart("42", "12", 150_000L, 35L))
        // Another viewer finds the shared position but inherits nothing from it.
        accounts.edit().putString(C.USER_ID, "99").apply()
        consent.setSync("99", true)
        assertFalse(consent.ownsStart("99", "12", 150_000L, 35L))
    }

    @Test fun `importing enabled settings does not grant consent or check either switch`() {
        accounts.edit().putString(C.USER_ID, "42").apply()
        val keys = listOf(C.PLAYER_TWITCH_VOD_RESUME, C.PLAYER_TWITCH_VOD_RESUME_WRITE)
        assertTrue(PreferencesBackup.restore(PreferenceManager.getDefaultSharedPreferences(context), keys.associateWith { true }, accounts))
        val player = PreferenceManager(context).inflateFromResource(context, R.xml.player_preferences, null)
        for (key in keys) {
            val preference = requireNotNull(player.findPreference<SwitchPreferenceCompat>(key))
            assertFalse(preference.isPersistent)
            assertFalse(preference.isChecked)
        }
        assertFalse(consent.canRead("42"))
        assertFalse(consent.canWrite("42"))
    }
}
