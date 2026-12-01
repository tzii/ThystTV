package com.github.andreyasadchy.xtra.ui.login

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.LayoutRes
import androidx.core.view.children
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.CircularProgressIndicator

/**
 * Re-colors the sign-in screen for the activity's current theme without recreating it (#118).
 *
 * The screen handles `uiMode` itself, so a system dark mode switch keeps the Twitch web session
 * and 2FA progress. Views take their colors from the theme only when inflated, so after the
 * theme changes this inflates a twin of the layout and copies its theme-derived colors onto the
 * live views, matched by id. The twin's WebViews are plain views: the live ones stay, and no
 * extra Chromium instance starts.
 */
internal object LoginThemeRefresh {

    /**
     * [context] is the activity, so the twin is inflated with its current theme and AppCompat's
     * view factory (a `<Button>` becomes the same `MaterialButton` as on screen). The clone keeps
     * that factory, and setting [PlaceholderWebViews] on a clone merges the two instead of
     * throwing "A factory has already been set", so the placeholder runs first.
     */
    fun apply(context: Context, @LayoutRes layout: Int, root: View) {
        val inflater = LayoutInflater.from(context).cloneInContext(context).apply { factory2 = PlaceholderWebViews }
        copy(inflater.inflate(layout, null, false), root)
    }

    /** Copies colors from each view in [twin] to the view with the same id and class in [live]. */
    fun copy(twin: View, live: View) {
        twin.forEachInTree { from ->
            if (from.id == View.NO_ID) return@forEachInTree
            val to = live.findViewById<View>(from.id)?.takeIf { it.javaClass == from.javaClass } ?: return@forEachInTree
            copyColors(from, to)
        }
    }

    /**
     * Matches [WebView]'s dark setting to the theme on Android 12 and older: on for a dark
     * theme, back to the default for a light one. From Android 13, with target SDK 33 or newer,
     * WebView follows the theme's `isLightTheme` itself and ignores this setting.
     */
    @Suppress("DEPRECATION")
    fun applyDarkMode(webView: WebView, isLightTheme: Boolean) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
            WebSettingsCompat.setForceDark(
                webView.settings,
                if (isLightTheme) WebSettingsCompat.FORCE_DARK_AUTO else WebSettingsCompat.FORCE_DARK_ON,
            )
        }
        if (!isLightTheme && WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY)) {
            WebSettingsCompat.setForceDarkStrategy(webView.settings, WebSettingsCompat.DARK_STRATEGY_WEB_THEME_DARKENING_ONLY)
        }
    }

    private fun copyColors(from: View, to: View) {
        if (from is MaterialButton) {
            // Its background is a shape drawable it owns and tints; only the colors move.
            to as MaterialButton
            to.backgroundTintList = from.backgroundTintList
            to.rippleColor = from.rippleColor
            to.strokeColor = from.strokeColor
            to.iconTint = from.iconTint
        } else {
            from.background?.let { background ->
                from.background = null
                // A background with padding would replace the view's own.
                val padding = intArrayOf(to.paddingStart, to.paddingTop, to.paddingEnd, to.paddingBottom)
                to.background = background
                to.setPaddingRelative(padding[0], padding[1], padding[2], padding[3])
            }
        }
        if (from is TextView) {
            to as TextView
            to.setTextColor(from.textColors)
            to.setHintTextColor(from.hintTextColors)
            to.setLinkTextColor(from.linkTextColors)
            to.highlightColor = from.highlightColor
        }
        if (from is ImageView) (to as ImageView).imageTintList = from.imageTintList
        if (from is CircularProgressIndicator) {
            to as CircularProgressIndicator
            to.setIndicatorColor(*from.indicatorColor)
            to.trackColor = from.trackColor
        }
    }

    private fun View.forEachInTree(action: (View) -> Unit) {
        action(this)
        if (this is ViewGroup) children.forEach { it.forEachInTree(action) }
    }

    private object PlaceholderWebViews : LayoutInflater.Factory2 {
        override fun onCreateView(parent: View?, name: String, context: Context, attrs: AttributeSet): View? =
            if (name == "WebView" || name == WebView::class.java.name) View(context, attrs) else null

        override fun onCreateView(name: String, context: Context, attrs: AttributeSet): View? =
            onCreateView(null, name, context, attrs)
    }
}
