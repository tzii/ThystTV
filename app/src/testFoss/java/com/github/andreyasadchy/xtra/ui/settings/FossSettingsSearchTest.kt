package com.github.andreyasadchy.xtra.ui.settings

import android.app.Application
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.BuildFeatures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [34])
class FossSettingsSearchTest {
    private val context = RuntimeEnvironment.getApplication().apply { setTheme(R.style.BaseDarkTheme) }

    @Test fun `search offers no setting for a feature this build lacks`() {
        val keys = settingsSearchItems(context, settingsSearchScreens(context)).map { it.key }.toSet()
        // The update screen's own rows count too: it leaves search as a whole screen.
        val missing = BuildFeatures.TRANSLATION_KEYS + BuildFeatures.CAST_KEYS + BuildFeatures.UPDATER_KEYS +
            setOf("update_url", "update_check_enabled", "update_check_frequency", "update_use_browser")
        val found = keys intersect missing
        assertTrue("still searchable: $found", found.isEmpty())
    }

    @Test fun `What's new points only at settings this build has`() {
        val available = settingsSearchItems(context, settingsSearchScreens(context)).map { it.key }.toSet()
        assertEquals(emptyList<String>(), NewSettingsRegistry.highlights.map { it.key }.filter { it !in available })
        for (highlight in NewSettingsRegistry.highlights) {
            val text = context.getString(highlight.description)
            assertFalse(text, Regex("cast|translat|updater", RegexOption.IGNORE_CASE).containsMatchIn(text))
        }
    }
}
