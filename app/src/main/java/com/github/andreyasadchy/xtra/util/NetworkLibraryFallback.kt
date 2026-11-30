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
     * Replaces a saved Cronet choice with OkHttp when [cronetAvailable] reports no provider. The
     * check runs only when Cronet is saved. Returns whether the value changed.
     */
    fun apply(preferences: SharedPreferences, cronetAvailable: () -> Boolean): Boolean {
        if (preferences.getString(C.NETWORK_LIBRARY, OK_HTTP) != CRONET || cronetAvailable()) return false
        // Written at once: a database restore ends the process right after the settings.
        preferences.edit(commit = true) { putString(C.NETWORK_LIBRARY, OK_HTTP) }
        return true
    }

    /**
     * At app start, on the main thread: resets Cronet only when this build ships no provider
     * (F-Droid's). Asking Play services whether its provider is enabled loads its Cronet module,
     * about 140 ms of disk reads on an emulator's cold start, so that waits for the engine itself.
     */
    fun applyAtStartup(context: Context): Boolean = apply(context.prefs()) { cronetBundled(context) }

    /** After a settings restore, off the main thread: also resets Cronet when no provider is enabled. */
    fun applyAfterRestore(context: Context): Boolean = apply(context.prefs()) { cronetAvailable(context) }

    /** Whether this build has a Cronet provider at all. Only looks classes up. */
    fun cronetBundled(context: Context): Boolean =
        runCatching { CronetProvider.getAllProviders(context).isNotEmpty() }.getOrDefault(false)

    /**
     * The same check `providesCronetEngine` uses before it builds an engine. A lookup that throws
     * counts as unavailable: such an engine couldn't be built anyway.
     */
    fun cronetAvailable(context: Context): Boolean =
        runCatching { CronetProvider.getAllProviders(context).any { it.isEnabled } }.getOrDefault(false)
}
