package com.github.andreyasadchy.xtra.util

import android.app.Application
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.R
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
@Config(application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class FossNetworkLibraryFallbackTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun `the F-Droid build has no Cronet provider, so a saved Cronet choice becomes OkHttp at start`() {
        assertFalse(NetworkLibraryFallback.cronetBundled(context))
        context.prefs().edit(commit = true) { putString(C.NETWORK_LIBRARY, "Cronet") }
        assertTrue(NetworkLibraryFallback.applyAtStartup(context))
        assertEquals("OkHttp", context.prefs().getString(C.NETWORK_LIBRARY, null))
    }

    @Test fun `a restored Cronet choice becomes OkHttp on the F-Droid build`() {
        assertFalse(NetworkLibraryFallback.cronetAvailable(context))
        context.prefs().edit(commit = true) { putString(C.NETWORK_LIBRARY, "Cronet") }
        assertTrue(NetworkLibraryFallback.applyAfterRestore(context))
        assertEquals("OkHttp", context.prefs().getString(C.NETWORK_LIBRARY, null))
    }

    @Test fun `the F-Droid About text doesn't promise an in-app updater`() {
        val about = context.getString(R.string.about_thysttv_message, "1.0")
        assertFalse(about, about.contains("update", ignoreCase = true))
    }
}
