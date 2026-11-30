package com.github.andreyasadchy.xtra.util

import android.app.Application
import androidx.core.content.edit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** The GitHub build ships Play services' Cronet provider, so app start keeps a Cronet choice. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class FullNetworkLibraryFallbackTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun `app start keeps Cronet on the full build`() {
        assertTrue(NetworkLibraryFallback.cronetBundled(context))
        context.prefs().edit(commit = true) { putString(C.NETWORK_LIBRARY, "Cronet") }
        assertFalse(NetworkLibraryFallback.applyAtStartup(context))
        assertEquals("Cronet", context.prefs().getString(C.NETWORK_LIBRARY, null))
    }
}
