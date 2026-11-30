package com.github.andreyasadchy.xtra.util

import android.app.Application
import android.content.SharedPreferences
import androidx.core.content.edit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class NetworkLibraryFallbackTest {
    private lateinit var preferences: SharedPreferences

    @Before fun setUp() {
        preferences = RuntimeEnvironment.getApplication().prefs()
        preferences.edit(commit = true) { clear() }
    }

    private fun save(value: String) = preferences.edit(commit = true) { putString(C.NETWORK_LIBRARY, value) }

    private val saved get() = preferences.getString(C.NETWORK_LIBRARY, null)

    @Test fun `a saved Cronet choice falls back to OkHttp without a Cronet provider`() {
        save("Cronet")
        assertTrue(NetworkLibraryFallback.apply(preferences) { false })
        assertEquals("OkHttp", saved)
    }

    @Test fun `a saved Cronet choice stays when a provider is enabled`() {
        save("Cronet")
        assertFalse(NetworkLibraryFallback.apply(preferences) { true })
        assertEquals("Cronet", saved)
    }

    @Test fun `other choices stay and never look up Cronet providers`() {
        val lookUp = { throw AssertionError("Cronet providers were looked up") }
        for (value in listOf("OkHttp", "HttpEngine")) {
            save(value)
            assertFalse(NetworkLibraryFallback.apply(preferences, lookUp))
            assertEquals(value, saved)
        }
        preferences.edit(commit = true) { clear() }
        assertFalse(NetworkLibraryFallback.apply(preferences, lookUp))
        assertNull(saved)
    }
}
