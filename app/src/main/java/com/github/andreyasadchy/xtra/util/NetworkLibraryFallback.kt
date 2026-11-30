package com.github.andreyasadchy.xtra.util

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import org.chromium.net.CronetProvider

/**
 * Keeps the saved network library usable on this build and device.
 *
 * Cronet needs an enabled provider: the GitHub build gets one from Google Play services, and
 * F-Droid's build has none. Every Cronet request path checks only that its injected
 * `Lazy<CronetEngine>` exists, which is always true, so a "Cronet" choice restored from a backup
 * or kept from another build would fail every request. It falls back to OkHttp, the default.
 */
internal object NetworkLibraryFallback {
    const val CRONET = "Cronet"
    const val OK_HTTP = "OkHttp"

    /**
     * Replaces a saved Cronet choice with OkHttp when [cronetAvailable] reports no enabled
     * provider. The check runs only when Cronet is saved. Returns whether the value changed.
     */
    fun apply(preferences: SharedPreferences, cronetAvailable: () -> Boolean): Boolean {
        if (preferences.getString(C.NETWORK_LIBRARY, OK_HTTP) != CRONET || cronetAvailable()) return false
        preferences.edit { putString(C.NETWORK_LIBRARY, OK_HTTP) }
        return true
    }

    fun apply(context: Context): Boolean = apply(context.prefs()) { cronetAvailable(context) }

    /** The same check `providesCronetEngine` uses before it builds an engine. */
    fun cronetAvailable(context: Context): Boolean =
        CronetProvider.getAllProviders(context).any { it.isEnabled }
}
